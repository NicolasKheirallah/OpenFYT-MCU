"""Board-level interrupt, GPIO and updater checks. Pass the built openfyt.bin."""
import struct
import sys
from pathlib import Path

from unicorn import UC_HOOK_CODE

from rig import Machine, TIM6, ready, standalone

APP = Path(sys.argv[1]).read_bytes()


class AudioBoard(Machine):
    def __init__(self, flash=None):
        self.gains = []
        self.handoffs = []
        super().__init__(flash or standalone(APP), tim6_per_slice=8)

    def _drive(self, name, out=None, mode=None):
        super()._drive(name, out, mode)
        if name == 'F':
            # Record each port write, not each changed bit in the per-pin log.
            state = (self.ports[name]['mode'] & 15, self.ports[name]['out'] & 3)
            if not self.gains or state != self.gains[-1]:
                self.gains.append(state)

    def _write(self, uc, offset, size, value, base):
        # The boot flag is written before SWD restoration. Sample immediately
        # before the mode write, even on a chord while PA13 is still SWD.
        if (base + offset == 0x40010800 and value & 0x3C000000 == 0x28000000
                and self.flash[0x1E00:0x1E04] == b'\x01\0\0\0'):
            self.handoffs.append((self.now, self.driven('A', 13), self.pin('A', 13),
                                  self.regs.get(TIM6, 0), [
                                      self.pin(p, n) if self.driven(p, n) else None
                                      for p, n in [('B', 6), ('B', 13), ('A', 12), ('B', 14), ('B', 3)]]))
        super()._write(uc, offset, size, value, base)


def symbol(name):
    """Address of a function in the sibling ELF."""
    data = Path(sys.argv[1]).with_suffix('.elf').read_bytes()
    table, = struct.unpack_from('<I', data, 32)
    size, count = struct.unpack_from('<HH', data, 46)
    sections = [struct.unpack_from('<10I', data, table + i * size) for i in range(count)]
    for kind, start, length, link in ((s[1], s[4], s[5], s[6]) for s in sections):
        for at in range(start, start + length, 16) if kind == 2 else ():
            text, value = struct.unpack_from('<II', data, at)
            text += sections[link][4]
            if data[text:data.index(b'\0', text)] == name.encode():
                return value & ~1
    raise AssertionError('no symbol ' + name)


def check_handoff(m, debug):
    assert m.handoffs, 'missing SWD handover'
    _, driven, mute, timer, levels = m.handoffs[0]
    assert driven != debug and (debug or mute == 1), m.handoffs[0]
    assert not timer and levels == [0, 0, 0, 1, 1], m.handoffs[0]


def handovers():
    for trial in (False, True):
        flash = bytearray(standalone(APP))
        if trial:
            # One remaining 15 s slice. No further handshake to prove the link.
            image_id, = struct.unpack_from('<I', APP, 0x30C)
            struct.pack_into('<23I', flash, 0xEC00, 0x314C5254, image_id, image_id ^ 0xFFFFFFFF,
                             1, *([0xFFFF0000] * 19))
        m = ready(AudioBoard(flash))
        m.send(1, 0, 0x57)
        m.run(4600)
        assert m.pin('B', 6) and m.pin('B', 13)
        if trial:
            m.run(6000)
        else:
            m.send(1, 0, 0x52)
            m.run(10)
            assert m.regs[TIM6] & 1
            m.send(0xEB, 0, 1)
            m.run(50)
        check_handoff(m, False)

    m = AudioBoard()
    m.set_input('B', 12, 0)
    m.run(500)
    m.send(0xF1, 1, 16, 4)
    m.analog[0] = m.analog[2] = 0
    m.run(1750)
    check_handoff(m, True)


def gains():
    m = ready(AudioBoard())
    for source in range(4):
        for target in range(4):
            m.send(0x0B, 5, source)
            m.run(5)
            m.gains.clear()
            m.send(0x0B, 5, target)
            m.run(5)
            # apply() caches Outputs, so an unchanged AVDD step writes nothing.
            if source == target:
                assert not m.gains, m.gains
            else:
                assert all(mode == 5 and value in (source, target) for mode, value in m.gains), m.gains
                assert m.gains[-1] == (5, target), m.gains
    m.send(0xF1, 1, 3, 2)
    m.send(0x0A, 0x40)
    m.run(20)
    m.set_input('B', 12, 1)
    m.run(3200)
    for code, delay in [(0x5F, 100), (0x61, 3100), (0x62, 12000)]:
        m.send(1, 0xAA, code)
        m.run(delay)
    assert m.gains[-1][0] == 0 and not m.driven('B', 13) and not m.driven('B', 7), m.gains
    m.gains.clear()
    m.set_input('B', 12, 0)
    m.run(3500)
    assert m.gains[-1] == (5, 3) and all(mode in (0, 5) for mode, _ in m.gains), m.gains


def buzzer():
    m = ready(AudioBoard())
    if any(b != 0xFF for b in m.flash[0xE800:0xEC00]):
        m.run(10000)
        m.log.clear()

    def edges(pin):
        return [t for t, kind, *args in m.log if kind == 'pin' and args[0] == pin]

    m.send(1, 0, 0x52)
    m.run(40)
    m.send(1, 0, 0x52)
    m.run(80)
    buzz = edges('A12')
    # As in the original, a beep within 0.1 s of the last one does not lengthen it.
    assert 57 <= buzz[-1] - buzz[0] <= 62 and not m.pin('A', 12)
    m.log.clear()
    m.send(0xF1, 1, 20, 20)
    m.send(1, 0, 0x52)
    m.run(10)
    m.send(1, 9, 0)
    m.run(210)
    ir, buzz = edges('A11'), edges('A12')
    assert len(ir) >= 67 and buzz[0] < ir[0] < ir[-1] < buzz[-1]
    assert not any(ir[0] < t < ir[-1] for t in buzz)
    assert 197 <= buzz[-1] - buzz[0] <= 202 and not m.pin('A', 12)
    m.log.clear()
    m.send(1, 0, 0x52)
    m.run(20)
    m.send(1, 0, 0x53)
    m.run(20)
    assert edges('A12') and not m.pin('A', 12) and not m.regs[TIM6] & 1
    # L7870 starts the supply sequence at 210 ms. The host second is
    # therefore at offset 10 ms. Edit five ms before it, as on the bench.
    host_phase = 10
    m.run((host_phase - 5 - int(m.now)) % 1000)
    fifth_boundary = m.now + 4005
    m.log.clear()
    m.send(1, 0, 0x54)
    m.send(0x0B, 5, 1)
    m.run(1950)
    assert not any(kind == 'program' and 0xE800 <= args[0] < 0xEC00 for _, kind, *args in m.log)
    m.log.clear()
    for _ in range(6):
        m.send(1, 0, 0x52)
        m.run(100)
    m.run(2000)
    saves = [t for t, kind, *args in m.log if kind == 'program' and 0xE800 <= args[0] < 0xEC00]
    assert saves and 2040 <= saves[0] - edges('A12')[0] <= 2060, saves
    assert fifth_boundary <= saves[0] <= fifth_boundary + 5, saves[0]
    assert not m.pin('A', 12) and not m.regs[TIM6] & 1


def sequencing():
    def pin_events(names):
        out = []
        for entry in m.log:
            if len(entry) == 4 and entry[1] == 'pin' and entry[2] in names:
                out.append((entry[2], entry[3]))
        return out

    m = ready(AudioBoard())
    m.run(4000)                         # Past PA13's debug window and the stock amp wait.
    m.send(1, 0, 0xA0); m.run(20)       # Drive PA13 low.
    m.send(1, 0, 0x05); m.run(20)       # User mute on: PB6 low.
    m.send(1, 0, 0x56); m.run(20)       # Amplifier off.
    assert not m.pin('B', 6) and not m.pin('B', 13) and not m.pin('A', 13)
    m.take(); m.log.clear()
    m.send(1, 0xAA, 0x56)               # Host up clears user mute.
    m.send(1, 0, 0x57)                  # Amplifier on in the same tick as PB6 release.
    m.run(2)
    assert m.pin('B', 6) and m.pin('B', 13)
    events = pin_events(('B6', 'B13'))
    assert events.index(('B13', 1)) < events.index(('B6', 1)), events

    m.send(1, 0, 0x56); m.run(10)
    m.take(); m.log.clear()
    m.send(1, 0, 0xA2)                  # Host silence asserts PA13.
    m.send(1, 0, 0x57)                  # Enable amplifier in the same tick.
    m.run(2)
    assert m.pin('A', 13) and m.pin('B', 13)
    events = pin_events(('A13', 'B13'))
    assert events.index(('A13', 1)) < events.index(('B13', 1)), events

    m.send(1, 0, 0xA0); m.send(1, 0xAA, 0x56); m.send(1, 0, 0x57); m.run(20)
    assert m.pin('A', 13) == 0 and m.pin('B', 6) and m.pin('B', 13)
    m.take(); m.log.clear()
    m.send(1, 0, 0x05)                  # User mute on.
    m.send(1, 0, 0x56)                  # Amplifier off in the same tick.
    m.run(2)
    assert not m.pin('B', 6) and not m.pin('B', 13)
    events = pin_events(('B6', 'B13'))
    assert events.index(('B6', 0)) < events.index(('B13', 0)), events


def log_after_pins():
    """Each tick drives an amplifier edge before it spends time recording it, and records once."""
    m = AudioBoard()
    for name in ('core_tick_sampled', 'audio_record'):     # Before the first run: translated code misses new hooks.
        at = symbol(name)
        m.uc.hook_add(UC_HOOK_CODE, lambda *_, name=name: m.log.append((m.now, name)), begin=at, end=at)
    ready(m).run(4000)
    for command, level in ((0x57, 1), (0x56, 0), (0x57, 1), (0x56, 0)):
        m.take(); m.log.clear()
        m.send(1, 0, command)
        m.run(20)
        steps = [e[2:] if e[1] == 'pin' else e[1] for e in m.log
                 if e[1] in ('core_tick_sampled', 'audio_record') or e[1:3] == ('pin', 'B13')]
        edge = steps.index(('B13', level))
        assert steps[edge - 1:edge + 2] == ['core_tick_sampled', ('B13', level), 'audio_record'], steps
        del steps[edge]
        ticks = steps[steps.index('core_tick_sampled'):]
        assert len(ticks) >= 38 and ticks[::2] == ['core_tick_sampled'] * len(ticks[::2]), steps
        assert ticks[1::2] == ['audio_record'] * len(ticks[1::2]), steps


for check in (handovers, gains, buzzer, sequencing, log_after_pins):
    check()
    print('ok', check.__name__)
