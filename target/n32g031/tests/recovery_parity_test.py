"""Offline recovery and timing probes. Supply openfyt.bin and the stock full HEX.

The sibling ELF supplies the Core address. Measure field offsets from the
current headers so a layout change cannot silently move an observation.
"""
import hashlib
import subprocess
import sys
import tempfile
from pathlib import Path

from elftools.elf.elffile import ELFFile
from unicorn import UC_HOOK_MEM_WRITE

from rig import Machine, PowerCut, forked, installed, layout_flags, read_hex, ready
from stock_parity_test import STOCK

FLAG = 0x1E00
STORE = range(0xE800, 0xEC00)


def fields(image):
    with image.with_suffix('.elf').open('rb') as f:
        sym = ELFFile(f).get_section_by_name('.symtab').get_symbol_by_name('core')[0]
        base, size = sym['st_value'], sym['st_size']
    names = ['handshake', 'host_hold_s', 'set.vcom', 'mute_timer', 'player_flags', 'e4_cc']
    source = '#include "core.h"\n#include <stddef.h>\n#include <stdio.h>\nint main(void){'
    source += 'printf("%zu",sizeof(Core));'
    source += ''.join('printf(" %zu",offsetof(Core,' + n + '));' for n in names)
    with tempfile.TemporaryDirectory() as tmp:
        exe = Path(tmp) / 'layout'
        subprocess.run(['cc', '-std=c17', '-fshort-enums', *layout_flags(image.read_bytes()),
                        '-I', Path(__file__).resolve().parents[1] / 'app',
                        '-x', 'c', '-', '-o', exe], input=source + '}', text=True, check=True)
        measured, *offsets = map(int, subprocess.check_output([exe]).split())
    assert measured == size, (measured, size)
    return [base + offset for offset in offsets]


class Probe(Machine):
    fail_at = None
    snapshots = None

    def _operation(self):
        if self.snapshots is not None:
            self.snapshots.append(bytes(self.flash))
        if self.fail_at is not None:
            self.flash_fail = self.flash_ops == self.fail_at
        return super()._operation()


def read(m, addr, size=1):
    return int.from_bytes(m.uc.mem_read(addr, size), 'little')


def marker(m, failure):
    before = bytes(m.flash)
    start = m.flash_ops
    if failure.startswith('cut'):
        m.cut_after = start + int(failure[-1])
    else:
        m.fail_at = start + int(failure[-1])
    m.send(0xEB, 0, 1)
    try:
        m.run(500)
    except PowerCut:
        m.cut_after = None
        assert m.flash[FLAG:FLAG+4] == (before[FLAG:FLAG+4] if failure == 'cut0' else b'\xff'*4)
        m.power_on()
        m.run(2500)
    else:
        assert not failure.startswith('cut')
        assert m.flash[FLAG:FLAG+4] == b'\x02\0\0\0', (m.flash[FLAG:FLAG+4], m.flash_ops-start)
        # App makes three attempts including the fault, then the resident
        # loader erases the flag and writes its own value 2.
        assert m.flash_ops-start == 5, m.flash_ops-start
    for a, b in [(0, FLAG), (0x2000, 0xE800), (0xF000, 0x10000)]:
        assert m.flash[a:b] == before[a:b], ('protected flash', a, b)
    loader = m.pc < 0x08002000
    assert loader == (failure != 'cut0'), (failure, hex(m.pc))
    if loader:
        assert m.pin('B', 14) and m.pin('B', 3), ('host power', m.now, hex(m.pc))
    return 'resident loader' if loader else 'intact app'


def unavailable_flash(m):
    # A controller that refuses both erases cannot request an update.
    # It must leave the previous marker and application intact.
    before = bytes(m.flash)
    m.log.clear()
    m.flash_fail = True
    m.send(0xEB, 0, 1)
    m.run(500)
    erases = [r for r in m.log if r[1:] == ('erase', FLAG)]
    assert len(erases) == 2 and bytes(m.flash) == before, erases
    m.flash_fail = False
    m.power_on()
    m.run(2700)
    m.take()
    m.send(1, 0xAA, 0x60)
    m.run(100)
    assert bytes.fromhex('01008960') in m.take()


def edits(m, vcom):
    m.send(1, 0xAA, 0x63)
    m.run(50)
    for value in (41, 42, 43):
        m.log.clear()
        start = m.now
        m.snapshots = []
        m.send(11, 3, value)
        m.run(450)
        writes = [(r[0] - start, r[1], r[2]) for r in m.log
                  if r[1] in ('program', 'erase') and r[2] in STORE]
        assert writes and writes[-1][2] % 512 == 0, (value, writes[-3:])
        assert len(writes) == len(m.snapshots)
    assert writes[0][1] == 'erase' and writes[-1][1] == 'program'
    # Replay every interrupted erase/program boundary on a fresh machine.
    # A reset before the last word must always load the prior record.
    m.snapshots.append(bytes(m.flash))
    for cut, flash in enumerate(m.snapshots):
        k = Machine(flash)
        k.run(200)
        expected = 42 if cut < len(writes) else 43
        assert read(k, vcom) == expected, (cut, expected, read(k, vcom))
    return f'{len(writes)} cuts plus committed record, commit at {writes[-1][0]} ms'


def timing(m, layout):
    stock = layout is None
    step, hold = (0x20000B8B, 0x20000B8E) if stock else layout[:2]
    changes = []
    def watch(uc, access, addr, size, value, data):
        changes.append((m.now, addr, value))
    m.uc.hook_add(UC_HOOK_MEM_WRITE, watch, begin=min(step, hold), end=max(step, hold)+1)
    for end in (0x11, 0x12):
        for arg, expected in [(0xAA, 1), (0x55, 2), (end, 3)]:
            m.send(1, 0x56, arg)
            m.run(30)
            actual = read(m, step)
            if not stock and read(m, hold, 2):
                actual = 3
            assert actual == expected, (arg, actual)
        m.send(1, 0, 0x57)
        m.run(30)
        assert not read(m, step) and not read(m, hold, 1 if stock else 2)
    for arg in (0x5A, 0x5B):
        m.send(1, 0xAA, arg)
        m.run(30)
    changes.clear()
    start = m.now
    m.send(1, 0xAA, 0x5C)
    m.run(1150)
    if stock:
        times = [(t-start, val) for t, addr, val in changes if addr == hold]
        assert times[0][1] == 1 and times[1][1] == 0 and 0 < times[1][0]-times[0][0] <= 3, times
    edges = {}
    for t, kind, *args in m.log:
        if kind == 'pin' and t >= start and args[0] in ('B6', 'B14', 'B3') and args[1] == 0:
            edges.setdefault(args[0], t-start)
    assert 0 <= edges.get('B6', -1) <= 10, edges
    for pin in ('B3', 'B14'):
        assert 990 <= edges.get(pin, -1) - edges['B6'] <= 1020, edges
    return edges


def player_edges(m, layout):
    # A previous playback report must not mask the first timer edge after
    # switching into the corresponding source. Check the actual RAM timers.
    stock = layout is None
    timer = 0x20000C76 if stock else layout[3]
    for source, payload, addr, mask in (
            (0x1A, (0x74, 5, 1), 0x20000BEC if stock else layout[4], 4),
            (0x10, (0xE4, 0xCC, 2, 0, 0, 0), 0x20000BB0 if stock else layout[5], 2 if stock else 1)):
        m.send(*payload)
        m.run(40)
        assert read(m, addr) & mask
        m.send(1, 0, source)
        m.run(2500)
        assert not read(m, addr) & mask and not read(m, timer), (source, read(m, addr), read(m, timer))
        m.send(*payload)
        m.run(40)
        assert 9 <= read(m, timer) <= 10, (source, read(m, timer))
        m.run(400)
        m.send(*payload)
        m.run(40)
        assert 4 <= read(m, timer) <= 6, (source, read(m, timer))


def interrupted_hold(m, layout):
    stock = layout is None
    addr, width, seed = (0x20000B98, 4, 1199) if stock else (layout[1], 2, 2)

    def start(end):
        for arg in (0xAA, 0x55, end):
            m.send(1, 0x56, arg)
            m.run(30)

    start(0x11)
    m.uc.mem_write(addr, seed.to_bytes(width, 'little'))
    m.send(1, 0x30, 9)
    m.run(1150)
    if stock:
        assert not read(m, 0x20000B8B) and read(m, addr, width) == seed
    else:
        assert not read(m, addr, width)
    start(0x12)
    assert read(m, addr, width) == seed
    m.run(1000)
    assert read(m, addr, width) == (1200 if stock else 1)
    m.run(1000)
    assert not read(m, addr, width)
    start(0x11)
    assert read(m, addr, width) == (0 if stock else 1201)


def deadline(m, layout, shift=0):
    # Exercise the real countdown at its boundary without running for 20 minutes.
    for arg in (0xAA, 0x55, 0x11):
        m.send(1, 0x56, arg)
        m.run(30)
    stock = layout is None
    addr, width, seed = (0x20000B98, 4, 1199) if stock else (layout[1], 2, 2)
    if stock:
        assert read(m, 0x20000B8B) == 3
    else:
        assert read(m, addr, width) in (1200, 1201)
    m.uc.mem_write(addr, seed.to_bytes(width, 'little'))
    start = m.now
    transitions = []
    def changed(uc, access, address, size, value, data):
        transitions.append((m.now-start, value))
    m.uc.hook_add(UC_HOOK_MEM_WRITE, changed, begin=addr, end=addr+width-1)
    # At t=9009.5 ms the stock ISR can set bit 5 after the foreground
    # sampled it but before it clears 0x2a. Count both sides of that transfer.
    pending, delivered = [], []
    def flag(uc, access, address, size, value, data):
        if address == 0x20000C3C and value & 32 and not read(m, address) & 32:
            pending.append(m.now-start)
        if address == 0x20000C30 and value & 4 and not read(m, address) & 4:
            delivered.append(m.now-start)
    if stock:
        for location in (0x20000C3C, 0x20000C30):
            m.uc.hook_add(UC_HOOK_MEM_WRITE, flag, begin=location, end=location)
    m.run(395)
    # Vary only the instruction boundary around the first interrupt.
    budget = m.budget
    try:
        m.budget += shift
        m.run(55)
    finally:
        m.budget = budget
    m.run(2100)
    assert read(m, addr, width) == 0, transitions
    if stock:
        assert read(m, 0x20000B8B) == 0, transitions
        assert [v for _, v in transitions] == [1200, 1201, 0], transitions
        assert pending and 410 <= pending[0] <= 430, pending
        assert len(delivered) >= 2 and all(0 <= t-d <= 3 for (t, _), d in
                                           zip(transitions[:2], delivered)), (delivered, transitions)
        # A late first increment is acceptable only if stock lost the flag.
        if delivered[0] > 430:
            assert not shift and 1410 <= delivered[0] <= 1430, (pending, delivered)
    else:
        assert [v for _, v in transitions] == [1, 0], transitions
        assert 400 <= transitions[0][0] <= 430, transitions
    assert 990 <= transitions[1][0]-transitions[0][0] <= 1010, transitions
    return transitions


def gated(m, stock):
    start = m.now
    m.log.clear()
    m.send(0x0A, 0x55, 0, 0)
    m.run(5100)
    writes = [r[0]-start for r in m.log if r[1] == 'program' and
              (r[2] >= 0xF000 if stock else r[2] in STORE)]
    assert writes and 4000 <= writes[0] <= 5020, writes[:2]
    return writes[0]


def handoff_edit(m, vcom):
    m.send(0x0B, 3, 73)
    m.run(50)
    m.fail_at = m.flash_ops
    m.send(0xEB, 0, 1)
    m.run(500)
    assert m.pc < 0x08002000, hex(m.pc)
    # Start with this same settings log and the normal application boot marker.
    flash = installed(m.flash, m.flash[0x2000:0xE800])
    k = Machine(flash)
    k.run(200)
    assert read(k, vcom) == 73, read(k, vcom)


def brownout(m, vcom):
    m.send(1, 0xAA, 0x63)
    m.run(50)
    before = bytes(m.flash)
    m.pvd_low = True
    m.send(11, 3, 74)
    m.run(650)
    assert read(m, vcom) == 74 and bytes(m.flash) == before
    m.pvd_low = False
    m.run(150)
    m.power_on()
    m.run(200)
    assert read(m, vcom) == 74, read(m, vcom)


def main():
    image = Path(sys.argv[1])
    stock = read_hex(sys.argv[2])
    assert hashlib.sha256(stock).hexdigest() == STOCK
    layout = fields(image)
    m = ready(Probe(installed(stock, image.read_bytes()), uart_rate=11.5, tim6_per_slice=8))
    jobs = [('open handshake', lambda: timing(m, layout)), ('settings', lambda: edits(m, layout[2]))]
    jobs += [(name, lambda n=name: marker(m, n)) for name in ('fail0', 'fail1', 'cut0', 'cut1')]
    jobs.extend([('unavailable flash', lambda: unavailable_flash(m)),
                 ('brownout', lambda: brownout(m, layout[2])),
                 ('deferred save', lambda: gated(m, False)),
                 ('save before handoff', lambda: handoff_edit(m, layout[2])),
                 ('open timeout', lambda: deadline(m, layout))])
    reference = ready(Machine(stock))
    jobs.extend([('stock handshake', lambda: timing(reference, None)),
                 ('stock timeout', lambda: deadline(reference, None)),
                 ('stock deferred save', lambda: gated(reference, True))])
    jobs.extend([('stock resumed hold', lambda: interrupted_hold(reference, None)),
                 ('open resumed hold', lambda: interrupted_hold(m, layout))])
    jobs.extend([('stock playback', lambda: player_edges(reference, None)),
                 ('open playback', lambda: player_edges(m, layout))])
    for shift in (-1, 1):
        jobs.extend([(f'stock IRQ {shift:+d}', lambda n=shift: deadline(reference, None, n)),
                     (f'open IRQ {shift:+d}', lambda n=shift: deadline(m, layout, n))])
    failures = 0
    for name, result in forked(jobs, limit=4):
        print(name, result, flush=True)
        failures += not result.startswith('ok')
    return failures


if __name__ == '__main__':
    raise SystemExit(main())
