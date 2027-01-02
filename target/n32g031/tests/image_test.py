"""Run the built application alone in the machine model and check its board layer.

    python3 image_test.py openfyt.bin
"""
import sys
import struct
import subprocess
import tempfile
import zlib
from pathlib import Path

from unicorn import UC_HOOK_CODE
from rig import ADC, DMA, RCC, SYSTICK, TIM6, USART1, USART2, Machine, PowerCut, forked, layout_flags, pins, ready, run_to_save, standalone
from build import BUDGET

APP_BYTES = Path(sys.argv[1]).read_bytes()
STORE = range(0xE800, 0xEC00)
APP_DIR = Path(__file__).resolve().parents[1] / 'app'


def elf_symbol(name):
    """Address and size of a static symbol in the sibling ELF."""
    data = Path(sys.argv[1]).with_suffix('.elf').read_bytes()
    assert data[:4] == b'\x7fELF'
    e_shoff, = struct.unpack_from('<I', data, 32)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from('<HHH', data, 46)
    sections = [struct.unpack_from('<10I', data, e_shoff + i * e_shentsize) for i in range(e_shnum)]
    for sh in sections:
        if sh[1] != 2:
            continue
        str_sh = sections[sh[6]]
        strings = data[str_sh[4]:str_sh[4] + str_sh[5]]
        for at in range(sh[4], sh[4] + sh[5], 16):
            st_name, st_value, st_size, _, _, _ = struct.unpack_from('<IIIBBH', data, at)
            if strings[st_name:strings.find(b'\0', st_name)] == name.encode():
                return st_value, st_size
    raise ValueError(name)


def unsigned_division():
    """Exercise the linked EABI quotient and remainder registers, including the zero policy."""
    import random
    from machine import RETURN
    from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_SP

    entry, _ = elf_symbol('__aeabi_uidivmod')
    m = Machine(standalone(APP_BYTES))
    uc = m.uc
    sp = uc.reg_read(UC_ARM_REG_SP)
    edges = {0, 1, 10, 100, 200, 0xffffffff}
    for bit in range(32):
        edges.update(((1 << bit) - 1, 1 << bit, (1 << bit) + 1))
    rng = random.Random(31)
    cases = [(n, 10) for n in range(256)]
    cases.extend((n, d) for n in edges for d in edges)
    cases.extend((rng.getrandbits(32), rng.getrandbits(32)) for _ in range(4096))
    for n, d in cases:
        uc.reg_write(UC_ARM_REG_R0, n)
        uc.reg_write(UC_ARM_REG_R1, d)
        uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
        assert m._run(entry, RETURN, 1024) == RETURN, (n, d)
        result = uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)
        assert result == (divmod(n, d) if d else (0, 0)), (n, d, result)
        assert uc.reg_read(UC_ARM_REG_SP) == sp
    return '%d quotient/remainder pairs' % len(cases)


def settings_crc_word():
    """Compare the linked Thumb word update with independent, byte-oriented zlib."""
    import random
    from machine import RETURN
    from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_SP

    entry, _ = elf_symbol('store_crc_word')
    m = Machine(standalone(APP_BYTES))
    uc = m.uc
    sp = uc.reg_read(UC_ARM_REG_SP)
    mask = 0xffffffff
    rng = random.Random(32)
    edges = [0, mask, 0x01234567, 0x89abcdef, *(1 << n for n in range(32))]
    cases = [(state, word) for state in edges for word in edges]
    cases.extend((rng.getrandbits(32), rng.getrandbits(32)) for _ in range(4096))
    for state, word in cases:
        uc.reg_write(UC_ARM_REG_R0, state)
        uc.reg_write(UC_ARM_REG_R1, word)
        uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
        assert m._run(entry, RETURN, 256) == RETURN
        expected = zlib.crc32(struct.pack('<I', word), state ^ mask) ^ mask
        assert uc.reg_read(UC_ARM_REG_R0) == expected, (state, word)
        assert uc.reg_read(UC_ARM_REG_SP) == sp
    return '%d word updates' % len(cases)


def byte_fill():
    """Check Thumb memset, including high argument bits and unaligned destinations."""
    from machine import RAM, RETURN
    from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2

    entry, _ = elf_symbol('memset')
    m = Machine(standalone(APP_BYTES))
    uc = m.uc
    cases = 0
    for length in (*range(65), 127, 128, 255, 256, 511, 512, 1024):
        for value in (0, 0x12345678, 0xffffffff):
            for dst in range(RAM + 4, RAM + 8):
                uc.mem_write(dst - 1, b'Z' * (length + 2))
                uc.reg_write(UC_ARM_REG_R0, dst)
                uc.reg_write(UC_ARM_REG_R1, value)
                uc.reg_write(UC_ARM_REG_R2, length)
                uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
                case = (length, value, dst)
                assert m._run(entry, RETURN, 8192) == RETURN, case
                assert uc.reg_read(UC_ARM_REG_R0) == dst, case
                expected = b'Z' + bytes([value & 255]) * length + b'Z'
                assert uc.mem_read(dst - 1, length + 2) == expected, case
                cases += 1
    return '%d fills' % cases


def byte_copy():
    """Call the actual Thumb routine with all byte alignments and guard its boundaries."""
    from machine import RAM, RETURN
    from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2

    entry, _ = elf_symbol('memcpy')
    m = Machine(standalone(APP_BYTES))
    uc = m.uc
    for length in (*range(65), 127, 128, 255, 256, 511, 512, 1024):
        payload = bytes((k * 17 + 2) & 255 for k in range(length))
        for src in range(RAM + 4, RAM + 8):
            uc.mem_write(src, payload)
            for dst in range(RAM + 2052, RAM + 2056):
                uc.mem_write(dst - 1, b'Z' * (length + 2))
                uc.reg_write(UC_ARM_REG_R0, dst)
                uc.reg_write(UC_ARM_REG_R1, src)
                uc.reg_write(UC_ARM_REG_R2, length)
                uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
                case = (length, src, dst)
                assert m._run(entry, RETURN, 12000) == RETURN, case
                assert uc.reg_read(UC_ARM_REG_R0) == dst, case
                assert uc.mem_read(src, length) == payload, case
                assert uc.mem_read(dst - 1, length + 2) == b'Z' + payload + b'Z', case


def machine(flash=None):
    return Machine(flash or standalone(APP_BYTES), uart_rate=11.5, tim6_per_slice=8)


def core_symbol(name):
    """Address of a static symbol in the sibling ELF, for fault injection."""
    return elf_symbol(name)[0]


def core_fields():
    """Offsets of Core fields used by fault injection, measured against the real headers."""
    code = ('#include <stddef.h>\n#include <stdio.h>\n#include "core.h"\n'
            'int main(void){printf("%zu %zu %zu %zu\\n", sizeof(Core), offsetof(Core,now),'
            ' offsetof(Core,supply_at), offsetof(Core,pm)+offsetof(PowerState,host_arm_faults));'
            'return 0;}\n')
    for cc in ('clang', 'gcc'):
        with tempfile.TemporaryDirectory() as tmp:
            src, exe = Path(tmp) / 'layout.c', Path(tmp) / 'layout'
            src.write_text(code)
            try:
                subprocess.run([cc, '-std=c17', '-fshort-enums', *layout_flags(APP_BYTES),
                                '-I', str(APP_DIR), str(src), '-o', str(exe)],
                               check=True, capture_output=True)
                size, now, supply, faults = map(int, subprocess.run(
                    [str(exe)], check=True, capture_output=True, text=True).stdout.split())
                assert size == elf_symbol('core')[1], 'Core layout differs from the firmware image'
                return now, supply, faults
            except (OSError, subprocess.CalledProcessError):
                continue
    raise RuntimeError('no C compiler available to measure Core layout')


def core_read(m, addr, size):
    return int.from_bytes(m.uc.mem_read(addr, size), 'little')


def brightness(m):
    m.take()
    m.send(0xF4, 8)
    m.run(100)
    return [p[2 + 185] for p in m.take() if p[:2] == b'\xf4\x08'][-1]


def native_uart():
    m = ready(machine())
    m.take()
    for request in [(0xF0,), (0xF1, 0), (0xF2,), (0xF3, 2), (0xF4, 2),
                    (0xF4, 9), (0xF5, 0), (0xF6, 0)]:
        m.send(0xF7, 79, 70, 1, *request)
        m.run(120)
        replies = [p for p in m.take() if p.startswith(b'\x1fOF\x01')]
        assert len(replies) == 1 and replies[0][4] == request[0], (request, replies)
    m.send(0xF2)
    m.run(120)
    assert any(p.startswith(b'\xf2\x01') for p in m.take()) and not m.junk


def starts():
    m = ready(machine())
    assert not m.junk and m.driven('B', 14) and m.pin('B', 14)
    m.send(0xF0)
    m.run(1200)
    m.take()
    m.send(0xF0)
    m.run(100)
    report = [p for p in m.take() if p[0] == 0xF0][0]
    free = int.from_bytes(report[9:11], 'big')
    assert report[1:3] == b'\x01\x01' and int.from_bytes(report[5:7], 'big') == 1, report.hex()
    assert free > 1536, 'only %d bytes of stack never used' % free   # linker minimum
    return '%d bytes of stack never used' % free


def reset_accounting():
    m = machine()
    # Deliberately keep SRAM across power indications.
    for _ in range(10):
        m.run(150)
        m.reset('power')
    m.run(250)
    for cause, expected in [('power', 0), ('watchdog', 1)]:
        if cause == 'watchdog':
            m.reset(cause)
            m.run(250)
        m.take()
        m.send(0xF0)
        m.run(100)
        report = next(p for p in m.take() if p[0] == 0xF0)
        assert int.from_bytes(report[7:9], 'big') == expected, report.hex()
        assert int.from_bytes(report[5:7], 'big') == 11 + expected, report.hex()
        assert bytes(m.flash[0x1E00:0x1E04]) == bytes([255])*4


def settings_survive():
    m = ready(machine())
    before = bytes(m.flash)
    m.send(0x0B, 3, 77)
    run_to_save(m)
    changed = {i for i, (a, b) in enumerate(zip(before, bytes(m.flash))) if a != b}
    assert changed and changed <= set(STORE), 'flash written outside the settings pages'
    m.power_on()
    ready(m)
    assert brightness(m) == 77
    assert sum(m.erases) == 0, 'erased pages that were blank'


def power_cuts():
    """Stop power at every flash operation of a save that also has to erase."""
    m = ready(machine())
    for value in (10, 20, 30, 40):
        m.send(0x0B, 3, value)
        m.run(10500)              # Further saves are 10 s apart while driving.
    flash, seen, cut = bytes(m.flash), set(), 0
    while True:
        k = machine(flash)
        k.run(2600)
        k.send(0x0B, 3, 50)
        k.cut_after = k.flash_ops + cut
        try:
            k.run(2300)
            break
        except PowerCut:
            k.cut_after = None
            k.power_on()
            k.run(2600)
            seen.add(brightness(k))
            assert seen <= {40, 50}, seen
            cut += 7
    assert 40 in seen and cut > 50, (seen, cut)
    return '%d cuts' % (cut // 7)


def waveforms():
    m = ready(machine())
    m.send(1, 9, 2)
    m.run(120)
    edges = [(t, v) for t, k, *x in m.log if k == 'pin' and x[0] == 'A11' for v in x[1:]]
    edges = edges[1:] if edges[0][1] else edges
    widths = [round((b[0] - a[0]) * 1000) for a, b in zip(edges, edges[1:])]
    assert abs(widths[0] - 9000) < 30 and abs(widths[1] - 4500) < 30, widths[:3]
    bits = [w > 1100 for w in widths[3::2]][:32]
    word = sum(bit << i for i, bit in enumerate(bits))
    assert word.to_bytes(4, 'little') == bytes.fromhex('00bf06f9'), hex(word)
    assert edges[-1][1] == 1, 'line left active'
    m.log.clear()
    m.send(1, 0, 0x52)
    m.run(200)
    tone = [t for t, k, *x in m.log if k == 'pin' and x[0] == 'A12']
    assert 200 < len(tone) < 280 and 50 < tone[-1] - tone[0] < 70, len(tone)
    assert not m.regs[TIM6] & 1 and not m.pin('A', 12), 'buzzer left on'


def busy_link():
    m = ready(machine())
    for _ in range(40):
        for _ in range(4):
            m.send(0x0B, 3, 42)
        m.run(5)
    m.run(300)
    assert m.take().count(b'\x0b\x04\x2a') == 160, 'requests lost'
    m.run(2000)                                  # PA14 belongs to the debug probe for the first 10 s.
    m.send(0xE9, *range(100))
    m.run(300)
    assert bytes(m.sent2) == bytes(range(100))
    m.bus(b'\x01\x02\x03')
    m.run(100)
    assert b'\xe9\x01\x02\x03' in m.take()


def handover():
    m = ready(machine())
    m.send(0x0B, 3, 33)
    m.send(0xEB, 0, 1)
    m.log.clear()
    m.run(8)
    # The stand-in at address zero starts the application again, so stop at the jump.
    assert bytes(m.flash)[0x1E00:0x1E04] == b'\x01\0\0\0'
    kept = [x for x in pins(m) if x[1] in ('B14', 'B3')][:1]
    assert not m.resets[1:], 'a reset would have cut the host supply'
    m.run(6000)
    m.set_input('B', 12, 0)
    assert brightness(m) == 33, 'unsaved setting lost'
    return 'first supply change after the jump: %s' % kept


def debug_port():
    m = machine()
    m.run(9000)
    mode = m.ports['A']['mode']
    assert mode >> 26 & 3 == 2 and mode >> 28 & 3 == 2, 'debug pins taken during start-up'
    assert m.regs[DMA + 0x58] & 1


def size_budget():
    assert len(APP_BYTES) <= BUDGET, 'app image %d B exceeds the limit of %d B' % (len(APP_BYTES), BUDGET)
    return '%d B / 50 KiB (%.1f%%)' % (len(APP_BYTES), 100.0 * len(APP_BYTES) / (50 * 1024))


def backlight_stock():
    """VCOM duty captured from the stock image in the machine model."""
    m = ready(machine())
    for level, duty in ((0, 2), (1, 2), (2, 6), (33, 103), (50, 157), (75, 237), (100, 316)):
        m.send(0x0B, 3, level)
        m.run(20)
        assert m.regs[0x40000434] == duty, (level, m.regs[0x40000434])
    return 'stock VCOM duty'


def pa3_adc_retry():
    """Three consecutive PA3 failures pause arming without permanently disarming PA10."""
    from machine import EXTI
    m = ready(machine())
    m.set_input('B', 12, 1)
    m.run(4000)
    m.send(0x7F, 0, 3)
    m.analog[3] = 114 << 4
    m.run(3200)
    for code, pause in ((0x5F, 100), (0x61, 3100), (0x62, 10500)):
        m.send(1, 0xAA, code)
        m.run(pause)
    assert not m.regs.get(EXTI, 0) & 1024
    m.adc_dead = True
    m.run(1000)                              # Three failures trip the bounded retry window.
    assert not m.regs.get(EXTI, 0) & 1024
    m.adc_dead = False
    m.analog[3] = 113 << 4                       # Low PA3 again: arming should resume.
    m.run(12000)                             # Retry window plus the 4.8 s low-PA3 arming.
    assert m.regs.get(EXTI, 0) & 1024, 'PA10 arming did not recover after PA3 faults'
    return '3 PA3 failures then recoverable arming'


def out_save_guard():
    """Forcing core.out.save during crank or sleep must never erase or program flash."""
    save_at = core_symbol('core') + 16       # offsetof(Outputs,save), -fshort-enums
    m = ready(machine())
    m.analog[1] = 40 << 4
    m.run(20)
    ops = m.flash_ops
    for _ in range(20):
        m.uc.mem_write(save_at, b'\x01')
        m.run(1)
    assert m.flash_ops == ops, 'flash written during crank'
    m.analog[1] = 140 << 4
    m.send(0x0B, 3, 77)
    m.run(50)
    m.set_input('B', 12, 1)
    end = m.now + 180000
    while m.now < end and m.regs[RCC + 4] & 3:
        m.run(100)
    assert not m.regs[RCC + 4] & 3, 'did not enter sleep'
    ops = m.flash_ops
    for _ in range(20):
        m.uc.mem_write(save_at, b'\x01')
        m.run(1)
    m.run(10000)
    assert m.flash_ops == ops, 'flash written during sleep'
    m.set_input('B', 12, 0)
    m.run(6000)
    assert brightness(m) == 77, 'dirty setting was lost before sleep'
    return 'no store_save in crank or 10 s of sleep'


def high_baud_can_rx():
    """The CAN RX drain cap keeps up with 100 kB/s at 921600 baud."""
    # 48 MHz CPU budget: 6000 instr/ms throttles the main loop below the wire rate.
    m = ready(Machine(standalone(APP_BYTES), instructions_per_ms=48000, uart_rate=11.5, tim6_per_slice=8))
    m.send(0x67, 0x0E, 0x10, 0x00)
    m.run(60)
    assert m.regs[USART2 + 8] == round(48000000 / 921600), hex(m.regs[USART2 + 8])
    for step in range(100):
        m.bus(bytes((j * 7 + step) & 0xFF for j in range(100)))
        m.run(1)
    m.take()
    m.send(0xF2)
    m.run(300)
    st = next(p for p in m.take() if p[:2] == b'\xf2\x01')
    assert st[1 + 25] == 0 and int.from_bytes(st[1 + 34:1 + 36], 'big') == 0, st.hex()
    return '10 kB injected, bus_ovf=0'


def pvd_blocks_flash():
    m = ready(machine())
    before = bytes(m.flash)
    m.pvd_low = True
    m.send(0x0B, 3, 77)
    m.run(4500)
    assert bytes(m.flash) == before, 'flash modified while PVD indicated low VDD'
    m.take()
    m.send(0xF4, 5)
    m.run(100)
    st = next(p for p in m.take() if p[:2] == b'\xf4\x05')
    assert len(st) >= 23 and st[20] == 0, st.hex()
    m.pvd_low = False
    m.run(4500)
    m.take()
    m.send(0xF4, 5)
    m.run(100)
    st = next(p for p in m.take() if p[:2] == b'\xf4\x05')
    assert st[20] == 0 and int.from_bytes(st[21:23], 'big') >= 1, st.hex()
    m.power_on()
    ready(m)
    assert brightness(m) == 77
    return 'PVD gated then retried'


def failed_save_backoff():
    m = ready(machine())
    m.set_input('B', 12, 1)
    m.flash_fail = True
    m.log.clear()
    for value in range(40, 75):
        m.send(0x0B, 3, value)
        m.run(100)
    attempts = [t for t, kind, *args in m.log
                if kind == 'program' and 0xE800 <= args[0] < 0xEC00]
    assert 1 <= len(attempts) <= 4, attempts
    assert all(b - a >= 900 for a, b in zip(attempts, attempts[1:])), attempts
    m.take()
    m.send(0xF0)
    m.run(100)
    report = next(p for p in m.take() if p[0] == 0xF0)
    assert report[3] == 2, report.hex()
    assert bytes(m.flash)[0xE800:0xE804] == b'\xff' * 4, 'failed save committed a record'
    return '%d throttled attempts' % len(attempts)


def foreign_save_lockout():
    source = ready(machine())
    for value in (61, 62):
        source.send(0x0B, 3, value)
        run_to_save(source)
    flash = bytearray(source.flash)
    size = int.from_bytes(flash[0xE804:0xE806], 'little')
    flash[0xE806:0xE808] = (2).to_bytes(2, 'little')
    crc = zlib.crc32(flash[0xE804:0xE80C + size])
    flash[0xE80C + size:0xE810 + size] = crc.to_bytes(4, 'little')
    m = ready(machine(bytes(flash)))
    m.log.clear()
    m.send(0x0B, 3, 63)
    run_to_save(m)
    assert not [x for x in m.log if x[1] in ('erase', 'program') and 0xE800 <= x[2] < 0xEC00]
    m.take()
    m.send(0xF0)
    m.run(100)
    assert next(p for p in m.take() if p[0] == 0xF0)[3] == 3, 'foreign no-target status lost'
    for value in range(64, 70):
        m.send(0x0B, 3, value)
        m.run(100)
    assert not [x for x in m.log if x[1] in ('erase', 'program') and 0xE800 <= x[2] < 0xEC00]
    return 'permanent no-target save made zero flash writes'


def erase_latency_rx():
    m = ready(machine())
    for value in (10, 20, 30, 40):
        m.send(0x0B, 3, value)
        m.run(10500)
    m.erase_ms = 30.0
    m.take()
    m.send(0x0B, 3, 55)
    m.run(1990)
    for _ in range(5):
        m.send(0xF0)
    m.run(400)
    replies = [p for p in m.take() if p[:2] == b'\xf0\x01']
    assert len(replies) == 5, 'lost host frames across 30 ms erase stall: got %d' % len(replies)
    assert sum(m.erases) >= 1, 'expected page erase during test'
    return '5/5 replies across 30 ms erase'


def sleeps():
    """Asleep on the slow clock, with nothing lost after the ignition returns."""
    m = ready(machine())
    m.analog[3] = 100 << 4  # Keep PA3 below the parked wake threshold.
    m.send(0x67, 0, 0xE1, 0)
    m.run(300)
    fast = m.regs[RCC + 4] & 3, m.regs[SYSTICK + 4]
    m.set_input('B', 12, 1)
    end = m.now + 170000
    while m.now < end and m.pin('B', 14):
        m.run(100)
        for p in m.take():
            if p[:3] == b'\x01\x00\x89' and 0x53 <= p[3] <= 0x55:
                m.send(1, 0xAA, {0x53: 0x5F, 0x54: 0x61, 0x55: 0x62}[p[3]])
    assert not m.pin('B', 14), 'supply still on'
    assert not m.regs[RCC] >> 24 & 1 and m.regs[RCC + 4] & 3 == 0 and m.regs[SYSTICK + 4] == 7999, (hex(m.regs[RCC]), hex(m.regs[RCC + 4]), m.regs[SYSTICK + 4])
    assert not m.regs[USART1 + 0xC] and not m.regs[ADC + 8], 'peripherals still on'
    assert not (m.regs.get(0x40000400, 0) & 1) and not (m.regs.get(0x40013400, 0) & 1), 'PWM timers still on in sleep'
    slept = m.now
    # Halted for most of each tick, or sleep saves little: 8000 cycles are there, at about 1.8 for an instruction.
    count = [0]
    hook = m.uc.hook_add(UC_HOOK_CODE, lambda *_: count.__setitem__(0, count[0] + 1))
    m.uc.ctl_flush_tb()
    m.run(50)
    m.uc.hook_del(hook)
    m.uc.ctl_flush_tb()
    assert 200 < count[0] / 50 < 2000, 'asleep %d instructions a millisecond' % (count[0] / 50)
    m.set_input('B', 12, 0)
    m.run(6000)
    assert (m.regs[RCC + 4] & 3, m.regs[SYSTICK + 4]) == fast
    assert m.regs[USART2 + 8] == round(48000000 / 57600), 'adapter speed lost'
    m.take()
    m.send(1, 0xAA, 0x60)
    m.run(2000)
    assert m.pin('B', 14) and m.pin('B', 6) and brightness(m) == 50
    return 'supply off after %d s, then %d instructions a millisecond' % (round((slept - end + 170000) / 1000), count[0] / 50)


def host_serial_wake():
    """PA3 gates EXTI10 independently of ignition and the CAN wake setting."""
    from machine import EXTI
    m = ready(machine())
    m.set_input('B', 12, 1)
    m.run(4000)
    m.send(0x7F, 0, 3)
    m.analog[3] = 114 << 4
    m.run(3200)
    for code, pause in ((0x5F, 100), (0x61, 3100), (0x62, 10500)):
        m.send(1, 0xAA, code)
        m.run(pause)
    assert m.take().count(bytes.fromhex('01 fc cf 01')) == 1
    assert m.pin('B', 14) and not m.pin('B', 3)
    def edges(n):
        for _ in range(n):
            m.set_input('A', 10, 0)
            m.run(3)
            m.set_input('A', 10, 1)
            m.run(15)
    assert not m.regs.get(EXTI, 0) & 1024
    edges(7)
    m.analog[3] = 113 << 4
    m.run(4500)
    assert not m.regs.get(EXTI, 0) & 1024
    m.run(500)
    assert m.regs[EXTI] & 1024
    edges(6)
    m.run(600)
    assert not m.pin('B', 3)
    m.log.clear()
    edges(1)
    m.run(1100)
    assert not m.regs[EXTI] & 1024
    assert m.pin('B', 3) and m.pin('C', 14) and m.pin('B', 12)
    assert [v for _, name, v in pins(m) if name == 'B15'][:2] == [0, 1]
    m.take()
    m.send(1, 0xAA, 0x60)
    m.run(100)
    assert bytes.fromhex('01 00 89 60') in m.take(), 'host UART did not recover'
    for code in (0xC7, 0x97, 0, 0x1C, 0x57, 0x63, 0x43):
        m.send(1, 0, code)
        m.run(100)
    replies = m.take()
    for reply in ('01 00 13 00', '01 00 96 01', '01 01 21 01', '01 00 00 10', '01 00 56 01', '01 00 62 01', '01 00 24 01'):
        assert bytes.fromhex(reply) not in replies, replies
    m.send(0x0B, 3, 75)
    m.run(100)
    assert bytes.fromhex('0b 04 4b') in m.take()
    # ACC returns: first ~1.25 s still suppresses 01 00 00/1C and ready-gated commands.
    m.set_input('B', 12, 0)
    m.run(800)
    m.take()
    for code in (0, 0x1C, 0x97, 0xC7):
        m.send(1, 0, code)
        m.run(50)
    replies = m.take()
    for reply in ('01 01 21 01', '01 00 00 10', '01 00 96 01', '01 00 13 00'):
        assert bytes.fromhex(reply) not in replies, replies
    # After power-on settle (~1.25 s total from ACC), 1C/00 resume while 97/C7/57/63/43 wait for 01 00 00.
    m.run(400)
    m.take()
    for code in (0x1C, 0x97, 0xC7, 0x57, 0x63, 0x43):
        m.send(1, 0, code)
        m.run(50)
    replies = m.take()
    assert bytes.fromhex('01 00 00 10') in replies, replies
    for reply in ('01 00 96 01', '01 00 13 00', '01 00 56 01', '01 00 62 01', '01 00 24 01'):
        assert bytes.fromhex(reply) not in replies, replies
    # Once 01 00 00 completes, the remaining commands resume.
    m.send(1, 0, 0)
    m.run(200)
    m.take()
    for code, expected in ((0x97, '01 00 96 01'), (0xC7, '01 00 13 00'), (0x57, '01 00 56 01'),
                           (0x63, '01 00 62 01'), (0x43, '01 00 24 01')):
        m.send(1, 0, code)
        m.run(50)
        assert bytes.fromhex(expected) in m.take(), hex(code)


def battery_guard_asleep():
    """A weak battery, or none that can be measured, takes the host's supply away. One bad sample does not."""
    def asleep():
        m = ready(machine())
        m.analog[3] = 100 << 4  # Keep PA3 below the parked wake threshold.
        m.analog[1] = 140 << 4
        m.run(200)
        for offset, value in ((2, 8), (11, 5)):         # Sampling asleep, every 5 s.
            m.send(0xF6, 2, offset, value)
            m.run(50)
        assert sum(p[:2] == b'\xf6\x02' for p in m.take()) == 2, 'settings refused'
        m.set_input('B', 12, 1)
        end = m.now + 60000
        while m.now < end and m.regs[RCC + 4] & 3:
            m.run(50)
            for p in m.take():
                if p[:3] == b'\x01\x00\x89' and 0x53 <= p[3] <= 0x55:
                    m.send(1, 0xAA, {0x53: 0x5F, 0x54: 0x61, 0x55: 0x62}[p[3]])
        assert m.regs[RCC + 4] & 3 == 0 and m.pin('B', 14), 'not in sleep with the supply on'
        m.run(12000)
        assert m.pin('B', 14), 'a good battery ended sleep'
        return m

    def until_off(m):
        since = m.now
        while m.pin('B', 14) and m.now - since < 12000:
            m.run(100)
        assert not m.pin('B', 14), 'supply still on'
        return m.now - since

    m = asleep()
    since = m.now
    m.analog[1] = 100 << 4                              # One low sample, seen as soon as the recheck is due.
    while not m.supply_samples or m.supply_samples[-1] < since:
        assert m.now - since < 5100, "missing 5 s sleep sample"
        m.run(20)
    m.analog[1] = 140 << 4
    m.run(12000)
    assert m.pin('B', 14), 'one low sample ended sleep'
    m.analog[1] = 100 << 4
    low = until_off(m)
    m = asleep()
    m.adc_dead = True
    dead = until_off(m)
    assert 2000 <= low <= 7600 and 2000 <= dead <= 7600, (low, dead)
    return 'off after %.1f s low, %.1f s without a measurement' % (low / 1000, dead / 1000)


def message_in_two_reads():
    """The emulator must not lose a message that is only half sent when the test looks."""
    whole = bytes.fromhex('88 55 00 04 01 00 89 55 d9')
    for cut in range(1, len(whole)):
        m = machine()
        m.sent += whole + whole[:cut]
        assert m.take() == [b'\x01\x00\x89\x55'] and not m.junk, cut
        m.sent += whole[cut:] + whole
        assert m.take() == [b'\x01\x00\x89\x55'] * 2 and not m.junk and not m.sent, cut
    m.sent += whole[:6] + whole                         # Cut off for good, for example by a reset.
    assert m.take() == [b'\x01\x00\x89\x55'] and m.junk == whole[:6] and not m.sent
    return ''


def light_after_short_sleep():
    """The light itself returns, not only the setting, which did not change while the timers were off."""
    m = ready(machine())
    m.run(3000)
    before = m.regs[0x40000434]
    m.set_input('B', 12, 1)
    m.run(31200)
    for code, pause in ((0x5F, 100), (0x61, 3100), (0x62, 12000)):
        m.send(1, 0xAA, code)
        m.run(pause)
    assert not m.regs.get(0x40000400, 0) & 1, 'did not sleep'
    m.set_input('B', 12, 0)
    m.run(3500)
    m.send(1, 0xAA, 0x60)
    m.run(500)
    m.send(1, 0, 0)
    m.run(6000)
    assert before > 100 and m.regs[0x40000434] == before, (before, m.regs[0x40000434])
    return 'back to %d of 320' % before


def store_survey_cache():
    """Repeated store_save calls reuse the boot survey instead of rescanning the two pages."""
    m = ready(machine())
    m.send(0x0B, 3, 10)
    m.run(10500)                             # Warm up: boot import save and one edit save.
    per_save = []
    for value in (11, 22, 33):
        before, ops = m.store_reads, m.flash_ops
        m.send(0x0B, 3, value)
        m.run(10500)                         # Saves are 10 s apart while driving.
        assert m.flash_ops > ops, 'no save happened'
        per_save.append(m.store_reads - before)
    assert max(per_save) < 250, 'store_save re-surveyed all pages: %s' % per_save
    m.power_on()
    ready(m)
    assert brightness(m) == 33, 'cached survey lost the newest record'
    return 'store reads per save: %s' % per_save


def supply_at_freshness():
    """supply_at tracks awake samples and sleep PA1 samples, and is cleared on slow_down."""
    now_at, supply_at, _ = core_fields()
    core = core_symbol('core')
    m = ready(machine())
    now, at = core_read(m, core + now_at, 4), core_read(m, core + supply_at, 4)
    assert at > 0 and 0 <= now - at <= 3, (now, at)
    m.analog[1] = 140 << 4
    m.run(200)
    for offset, value in ((2, 8), (11, 5)):         # Sampling asleep, every 5 s.
        m.send(0xF6, 2, offset, value)
        m.run(50)
    assert sum(p[:2] == b'\xf6\x02' for p in m.take()) == 2, 'settings refused'
    m.set_input('B', 12, 1)
    end = m.now + 60000
    while m.now < end and m.regs[RCC + 4] & 3:
        m.run(50)
        for p in m.take():
            if p[:3] == b'\x01\x00\x89' and 0x53 <= p[3] <= 0x55:
                m.send(1, 0xAA, {0x53: 0x5F, 0x54: 0x61, 0x55: 0x62}[p[3]])
    assert m.regs[RCC + 4] & 3 == 0 and m.pin('B', 14), 'not in sleep with the supply on'
    assert core_read(m, core + supply_at, 4) == 0, 'supply_at not cleared on slow_down'
    since = m.now
    while not m.supply_samples or m.supply_samples[-1] < since:
        assert m.now - since < 5100, "missing 5 s sleep sample"
        m.run(20)
    now, at = core_read(m, core + now_at, 4), core_read(m, core + supply_at, 4)
    assert 0 < now - at <= 500, (now, at)
    return 'awake and sleep PA1 samples refresh supply_at'


def host_arm_faults():
    """Failed PA3 arming samples are counted in core.pm.host_arm_faults."""
    from machine import EXTI
    class Pa3Dead(Machine):
        dead = False

        def _read(self, uc, offset, size, base):
            value = super()._read(uc, offset, size, base)
            if (base + offset == ADC + 0x54 and self.dead
                    and self.regs.get(ADC + 0x38, 0) & 0x1F == 3):
                return value & ~0x20
            return value

    _, _, faults_at = core_fields()
    core = core_symbol('core')
    m = ready(Pa3Dead(standalone(APP_BYTES), uart_rate=11.5, tim6_per_slice=8))
    m.set_input('B', 12, 1)
    m.run(4000)
    m.send(0x7F, 0, 3)
    m.analog[3] = 114 << 4
    m.run(3200)
    for code, pause in ((0x5F, 100), (0x61, 3100), (0x62, 10500)):
        m.send(1, 0xAA, code)
        m.run(pause)
    assert not m.regs.get(EXTI, 0) & 1024
    before = core_read(m, core + faults_at, 2)
    m.dead = True
    m.run(1000)                              # Three failures trip the bounded retry window.
    after = core_read(m, core + faults_at, 2)
    assert after >= before + 3, (before, after)
    assert not m.regs.get(EXTI, 0) & 1024
    return '%d PA3 arming faults counted' % (after - before)


def trial_host_controls():
    """A slow host can still blank, wake and explicitly restart during trial."""
    m = machine()
    m.set_input('B', 12, 0)
    m.run(16000)
    m.send(1, 0xAA, 0x60)
    m.run(200)
    m.send(1, 0, 0)
    m.run(500)
    for code, level in ((0xC7, 1), (0xC6, 0), (0xC7, 1)):
        m.send(1, 0, code)
        m.run(200)
        assert m.pin('C', 13) == level, (code, m.pin('C', 13))
    m.send(1, 0xAA, 0x70)
    m.run(3000)
    assert not m.pin('B', 14)
    m.run(7000)
    assert m.pin('B', 14) and m.pin('B', 3)


def trial_waits_out_host_silence():
    """Stock power-cycles a silent host; trial recovery stays bounded and keeps its clock."""
    m = machine()
    m.set_input('B', 12, 0)
    m.run(45000)
    b14 = [x[2] for x in pins(m) if x[1] == 'B14']
    assert b14.count(0) >= 3 and b14[-1] == 1, b14
    b3 = [x[2] for x in pins(m) if x[1] == 'B3']
    assert b3.count(1) >= 3 and b3[-1] == 1, b3
    log = struct.unpack_from('<128I', bytes(m.flash), 0xEC00)[4:]
    assert log.count(0xFFFF0000) >= 3 and 0xFFFF5AA5 not in log, 'trial clock or state wrong'


tests = [size_budget, unsigned_division, settings_crc_word, byte_fill, byte_copy, backlight_stock, sleeps, host_serial_wake, pa3_adc_retry, out_save_guard,
         high_baud_can_rx, battery_guard_asleep, message_in_two_reads, light_after_short_sleep,
         native_uart, starts, reset_accounting, settings_survive, pvd_blocks_flash, failed_save_backoff,
         foreign_save_lockout, erase_latency_rx,
         power_cuts, waveforms, busy_link, handover, debug_port,
         store_survey_cache, supply_at_freshness, host_arm_faults, trial_host_controls, trial_waits_out_host_silence]
failures = 0
for name, text in forked([(t.__name__, t) for t in tests if t.__name__ in sys.argv[2:] or not sys.argv[2:]], limit=4):
    failures += not text.startswith('ok')
    print(name + ': ' + text)
raise SystemExit(bool(failures))
