"""Profile a fresh build directory. See docs/runtime-profile.md for model limits."""
import argparse
import collections
import json
import math
import statistics
import subprocess
from pathlib import Path

from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_PRIMASK, UC_ARM_REG_SP

from rig import Machine, ready, standalone
import build


class StallMachine(Machine):
    """Advance peripheral time during single-bank flash stalls, without executing the CPU."""
    program_ms = 0.0
    page_ms = 0.0
    stalled_ms = 0.0

    def _stall(self, duration):
        while duration > 0:
            dt = min(duration, 1 / self.slices)
            duration -= dt
            self.now += dt
            self.stalled_ms += dt
            if self.watchdog is not None:
                self.watchdog += dt
                if self.watchdog > self._watchdog_limit():
                    self.reset_request = 'watchdog'
                    self.uc.emu_stop()
                    return
            self._dma_adc()
            for irq in self._sources(dt):
                if irq == 15:
                    self.systick_pending = True
                else:
                    self.pending |= 1 << (irq - 16)

    def _flash_write(self, *args):
        before = self.flash_ops
        super()._flash_write(*args)
        if self.flash_ops != before and not self.failure:
            self._stall(self.program_ms)

    def _erase(self, address):
        super()._erase(address)
        if not self.failure:
            self._stall(self.page_ms)


def summary(samples):
    ordered = sorted(samples)
    return dict(n=len(samples), mean=statistics.mean(samples),
                p99=ordered[(99 * len(samples) - 1) // 100], maximum=ordered[-1])


def profile(m, symbols, ms, image):
    total = masked = longest = run = waits = 0
    low = symbols['_stack']
    active = []
    loop_start = tick_end = None
    calls = collections.defaultdict(list)
    targets = {a: name for name, a in symbols.items()
               if name.startswith(('__aeabi_', 'memcpy', 'memmove', 'memset',
                                   'service_tick', 'core_tick_sampled', 'apply', 'poll_rx'))}
    wfi = {build.BASE + i for i in range(0, len(image), 2) if image[i:i + 2] == b'\x30\xbf'}

    def instruction(uc, pc, size, data):
        nonlocal total, masked, longest, run, waits, low, loop_start, tick_end
        while active and active[-1][0] == pc:
            _, name, start = active.pop()
            calls[name].append(total - start)
            if name == 'core_tick_sampled':
                tick_end = total
        if pc == symbols.get('apply') and tick_end is not None:
            calls['tick_return_to_apply'].append(total - tick_end)
            tick_end = None
        if pc == symbols.get('poll_rx'):
            if loop_start is not None:
                calls['poll_to_poll'].append(total - loop_start)
            loop_start = total
        if pc in targets:
            ret = uc.reg_read(UC_ARM_REG_LR) & ~1
            # A loop can branch to the first instruction (Clang memcpy).
            if not active or active[-1][:2] != (ret, targets[pc]):
                active.append((ret, targets[pc], total))
        total += 1
        low = min(low, uc.reg_read(UC_ARM_REG_SP))
        if uc.reg_read(UC_ARM_REG_PRIMASK) & 1:
            masked += 1
            run += 1
            longest = max(longest, run)
        else:
            run = 0
        waits += pc in wfi

    handle = m.uc.hook_add(UC_HOOK_CODE, instruction)
    m.uc.ctl_flush_tb()
    start = m.now
    m.run(ms)
    if m.now != start + ms or m.resets and m.resets[-1][0] > start:
        raise RuntimeError('interrupted measurement window')
    m.uc.hook_del(handle)
    m.uc.ctl_flush_tb()
    if len(calls['service_tick']) != ms:
        raise RuntimeError('incomplete service ticks')
    return dict(instructions=total, per_ms=total / ms, stack_bytes=symbols['_stack'] - low,
                masked=masked, longest_masked=longest, wfi=waits,
                inclusive={k: summary(v) for k, v in calls.items()})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--ms', type=int, default=100)
    parser.add_argument('--trace', type=Path)
    parser.add_argument('--save', nargs=2, type=float, metavar=('ERASE_MS', 'PROGRAM_MS'))
    args = parser.parse_args()
    if args.ms < 1 or args.save and any(not math.isfinite(x) or x < 0 for x in args.save):
        parser.error('use a positive window and finite nonnegative stall durations')
    elf = args.directory / 'openfyt.elf'
    image = (args.directory / 'openfyt.bin').read_bytes()
    if build.seal(build.flatten(elf)) != image:
        parser.error('ELF and binary disagree')
    rows = subprocess.check_output(['arm-none-eabi-nm', elf], text=True).splitlines()
    symbols = {name: int(a, 16) for a, _, name in (s.split() for s in rows if len(s.split()) == 3)}
    m = ready(StallMachine(standalone(image), instructions_per_ms=12000))
    report = profile(m, symbols, args.ms, image)
    for req in [(0xf4, 2), (1, 0xaa, 0x55), (0xf2, 1)]:
        m.send(*req)
        m.run(30)
    m.bus(b'\x2e\x7d\x01\x01\x80', idle=True)
    m.set_input('B', 2, 0)
    m.run(30)
    if args.save:
        m.page_ms, m.program_ms = args.save
        report['saves'] = []
        for value in (10, 20, 30, 40, 55, 55):
            ops, erases, stall = m.flash_ops, sum(m.erases), m.stalled_ms
            m.send(0x0b, 3, value)
            m.run(10500)
            report['saves'].append(dict(value=value, operations=m.flash_ops - ops,
                                        erases=sum(m.erases) - erases, stall_ms=m.stalled_ms - stall))
    if args.trace:
        args.trace.write_text(repr((m.sent, m.sent2, m.log, m.erases, m.resets)))
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
