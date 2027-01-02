"""Trial mode of a new image in the machine model. Builds its own images.

    python3 trial_test.py OUT_DIR [ORIGINAL.hex ORIGINAL_Stm32ud.bin]

Most scenarios use a short trial (a build define); 'real default' runs the shipped value
once. With the original files, the hand-over is also followed into the original
bootloader and back to the original application. Both files are supplied by the person
running this and are never stored here.
"""
import random
import struct
import sys
from pathlib import Path

from rig import APP, Machine, PowerCut, forked, frames, installed, read_hex, ready, standalone
from build import build, wrap
from update import Updater

OUT = Path(sys.argv[1])
TRIAL, DEFAULT = 40000, 300000
SHORT = ('TRIAL_MS=%du' % TRIAL,)
FIRST = build(OUT / 'trial-a', define=SHORT)
SECOND = build(OUT / 'trial-b', define=SHORT + ('VERSION_TEXT="OpenFYT other"',))
SHIPPED = build(OUT / 'trial-default')
BRIEF = build(OUT / 'trial-brief', define=('TRIAL_MS=12000u',))
STOCK = read_hex(sys.argv[2]) if len(sys.argv) > 3 else None
RESTORE = Path(sys.argv[3]).read_bytes() if len(sys.argv) > 3 else None

SETTINGS, PAGES, THEIRS = slice(0xE800, 0xEC00), slice(0xEC00, 0xF000), slice(0xF000, 0x10000)
NEW, PASSED, RETRY, UNSTORED = 0, 1, 2, 0x80
RETRIED = TRIAL * 8 // 20            # Time allowed after each later hand-over.


def machine(flash=None, **options):
    options.setdefault('uart_rate', 11.5)
    return Machine(flash or standalone(FIRST), tim6_per_slice=8, **options)


def ignition(m, on):
    m.set_input('B', 12, 0 if on else 1)


def handed_over(m):
    return any(kind == 'program' and rest[0] == 0x1E00 for _, kind, *rest in m.log)


def until_handover(m, limit, host=None, every=100):
    """Milliseconds until the image hands over, or None."""
    start = m.now
    while m.now - start < limit:
        if host:
            host(m)
        m.run(every)
        if handed_over(m):
            when = next(t for t, k, *r in m.log if k == 'program' and r[0] == 0x1E00)
            return round(when - start)
    return None


def near(value, wanted, slack=1500):
    assert value is not None and abs(value - wanted) <= slack, 'after %s ms, wanted %d' % (value, wanted)


def trial_bytes(m):
    """State, slices spent, slices allowed, hand-overs, from the health report."""
    m.take()
    m.send(0xF0)
    m.run(200)
    return list([p for p in m.take() if p[0] == 0xF0][-1][19:23])


def powered(m):
    """Start with the ignition on. Only hand-overs after this are seen."""
    flash = bytes(m.flash)
    if flash[0x100:0x200] == b'\xff' * 0x100 and flash[0x1E00:0x1E04] == b'\x01\0\0\0':
        m.flash[0x1E00:0x1E04] = b'\xff' * 4         # The stand-in bootloader never clears its flag.
    ignition(m, False)                            # It stays on across a power cycle.
    m.run(100)                                    # The original one writes it while starting.
    ignition(m, True)
    m.log.clear()
    return m


def host_powered_at_handover(m):
    when = next(t for t, k, *r in m.log if k == 'program' and r[0] == 0x1E00)
    for name in ('B14', 'B3'):
        levels = [r[1] for t, k, *r in m.log if k == 'pin' and r[0] == name and t <= when]
        assert levels and levels[-1] == 1, '%s left at %s' % (name, levels[-1:])


def image_id(image):
    return int.from_bytes(image[0x30C:0x310], 'little')


def untouched(m, before):
    assert bytes(m.flash)[SETTINGS] == before[SETTINGS], 'settings written'
    assert bytes(m.flash)[THEIRS] == before[THEIRS], "the original's data written"
    assert not any(m.erases[0xE800 // 512:0xEC00 // 512]) and not any(m.erases[0xF000 // 512:])


class Android:
    """The head unit's service as far as a static reading of it goes: it sends nothing by
    itself here, and answers 01 00 00 21 with 'up' and a state request, at most every 2 s.
    Not observed on a unit."""

    def __init__(self, boot=0, answers=1000):
        self.boot, self.answers, self.rest, self.last = boot, answers, b'', -1e9

    def __call__(self, m):
        payloads, self.rest = frames(self.rest + bytes(m.sent))
        self.rest, m.sent[:] = self.rest[-300:], b''
        self.boot -= 100                              # Called every 100 ms.
        if self.boot <= 0 and self.answers and b'\x01\x00\x00\x21' in payloads and m.now - self.last >= 2000:
            self.answers, self.last = self.answers - 1, m.now
            m.send(1, 0xAA, 0x60)
            m.run(5)
            m.send(1, 0, 0)


def serve(m, ms, host):
    for _ in range(ms // 100):
        host(m)
        m.run(100)


def confirm(m, host=None):
    serve(m, 18000, host or Android())
    assert trial_bytes(m)[0] & 3 == PASSED, trial_bytes(m)


def marked(flash=None):
    """Both areas that must never be written hold recognisable data."""
    flash = bytearray(flash or standalone(FIRST))
    flash[SETTINGS] = bytes([0x5A]) * (SETTINGS.stop - SETTINGS.start)
    flash[THEIRS] = bytes([0xA5]) * 0x1000
    return bytes(flash)


# -- Never confirmed ---------------------------------------------------
def host_silent():
    before = marked()
    m = powered(machine(before))
    near(until_handover(m, 2 * TRIAL), TRIAL)
    host_powered_at_handover(m)
    untouched(m, before)
    end = next(i for i, x in enumerate(m.log) if x[1:] == ('program', 0x1E00))   # The stand-in restarts.
    writes = sum(1 for _, k, *r in m.log[:end] if k == 'program' and 0xEC00 <= r[0] < 0xF000)
    assert writes == 4 + 20 + 1 and not any(m.erases[0xEC00 // 512:0xF000 // 512]), writes
    return '%d words written' % writes


ORDINARY = ((0x0B, 3, 40), (1, 0, 0x76), (0xE3, 0x90, 2, 0x30, 0), (1, 0xAA, 0x60))


class Chatter:
    """Traffic of several kinds that answers nothing: one frame every 'every' ms, until 'until'."""

    def __init__(self, every=4000, until=10 ** 9, kinds=ORDINARY):
        self.every, self.until, self.kinds, self.at = every, until, kinds, 0

    def __call__(self, m):
        if self.at % self.every == 0 and self.at < self.until:
            m.send(*self.kinds[self.at // self.every % len(self.kinds)])
        self.at += 100


def transmit_dead():
    """The controller's UART never becomes ready, so nothing leaves it."""
    m = powered(machine(uart_rate=1e-12))
    near(until_handover(m, 2 * TRIAL, Chatter(2000)), TRIAL, 2500)
    assert not m.sent


def receive_dead():
    """A host that sends at a wrong speed: the controller gets noise."""
    source = random.Random(1)
    m = powered(machine())
    near(until_handover(m, 2 * TRIAL, lambda m: m.host(source.randbytes(64)), 200), TRIAL)


def transmit_wire_dead():
    """Nothing reaches the host. It sends a burst while starting and then waits.

    Only what keeps coming counts, so a start-up burst does not confirm the image.
    """
    m = powered(machine())
    near(until_handover(m, 2 * TRIAL, Chatter(100, until=6000)), TRIAL, 2500)


def deaf_but_chatty_host():
    """The limit of the second rule: a host that never hears us but keeps sending several
    kinds of frames does confirm the image."""
    m = powered(machine())
    assert until_handover(m, 2 * TRIAL, Chatter()) is None
    assert trial_bytes(m)[0] == PASSED
    return 'confirmed: a dead transmit wire behind such a host is not detected'


def ordinary_traffic():
    """The host never answers the prompt as expected but sends its usual frames."""
    m = powered(machine())
    serve(m, 6000, Chatter(1000))
    assert trial_bytes(m)[0] == NEW, 'confirmed on a short burst'
    assert until_handover(m, 2 * TRIAL, Chatter()) is None
    assert trial_bytes(m)[0] == PASSED


def other_app_version():
    """An app that sends neither of the frames that answer a prompt, only other traffic."""
    m = powered(machine())
    assert until_handover(m, 2 * TRIAL, Chatter(kinds=((0x0B, 3, 40), (1, 0, 0x76), (0xE3, 0x90, 2, 0x30, 0)))) is None
    assert trial_bytes(m)[0] == PASSED


def not_evidence():
    """One or two kinds of frames, however long, and our own tool's requests do not confirm."""
    for kinds in ([(1, 0, 0)], [(1, 0xAA, 0x60)], [(0x0B, 3, 40), (1, 0, 0x1C)], [(0x0B, 3, 40), (0x0B, 5, 1), (0x67, 0, 0x96, 0), (0x0C, 3, 1)],
                  [(0xF0,), (1, 0xAA, 0x60), (0xF0,), (0x0B, 3, 40)]):
        m = powered(machine())
        got = until_handover(m, 2 * TRIAL, Chatter(3000, kinds=kinds))
        assert got is not None and got <= TRIAL + 3500, (kinds, got)


def cold_boot():
    """The host takes a while to start and then only ever answers."""
    m = powered(machine())
    assert until_handover(m, 2 * TRIAL, Android(boot=15000)) is None
    assert trial_bytes(m)[0] == PASSED


def polled(payload, every):
    """A host that answers every prompt while a tool keeps the line busy. Such requests
    are no evidence, and they must not hold back the prompts that the host would answer."""
    def run():
        m, host, at = powered(machine()), Android(), 0
        for at in range(0, 2 * TRIAL, 100):
            host(m)
            if at % every == 0:
                m.send(*payload)
            m.run(100)
            assert not handed_over(m), 'a good image went to the bootloader'
            if struct.pack('<I', 0x434F4E46) in bytes(m.flash)[PAGES]:
                break
        assert trial_bytes(m)[0] == PASSED and host.answers <= 998
        return '%d ms' % at
    return run


def slow_host_in_a_retry():
    """Shipped times: after a hand-over, a host that needs 100 of the 120 s is still heard."""
    words = [0x314C5254, image_id(SHIPPED), ~image_id(SHIPPED) & 0xFFFFFFFF, 1] + [0xFFFF0000] * 20 + [0xFFFF5AA5]
    flash = bytearray(standalone(SHIPPED))
    flash[0xEC00:0xEC00 + 4 * len(words)] = struct.pack('<%dI' % len(words), *words)
    m = powered(machine(bytes(flash)))
    assert trial_bytes(m)[0] == RETRY
    assert until_handover(m, 125000, Android(boot=100000)) is None
    assert trial_bytes(m)[0] == PASSED


RCC_CFG, USART1_CTRL1 = 0x40021004, 0x4001380C


def slow(m):
    return not m.regs.get(RCC_CFG, 0) & 3


def fall_asleep(m):
    """Ignition off, with a host that agrees to suspend. Ends with the controller at 8 MHz."""
    ignition(m, False)
    m.run(31200)
    for code, pause in ((0x5F, 100), (0x61, 3100), (0x62, 9500)):
        m.send(1, 0xAA, code)
        m.run(pause)
    assert slow(m) and not m.regs.get(USART1_CTRL1, 0), 'not asleep'


def resume():
    """Sleep in the middle of a trial: that time does not count, and the trial goes on."""
    m = powered(machine())
    assert until_handover(m, TRIAL // 2) is None
    m.analog[3] = 100 << 4  # Isolate ignition resume from the 25 s PA3 wake.
    fall_asleep(m)
    assert until_handover(m, 2 * TRIAL, every=500) is None and slow(m)
    ignition(m, True)
    near(until_handover(m, TRIAL), TRIAL // 2, 3000)


def confirmed_after_sleep():
    m = powered(machine())
    serve(m, 4000, Android(answers=0))
    fall_asleep(m)
    m.take()  # A sleeping host cannot answer a pre-suspend prompt on wake.
    ignition(m, True)
    confirm(m)


def due_on_waking():
    """All time used before the sleep: the hand-over comes on the very tick that wakes, and
    must still find the full clock and the serial port back."""
    words = [0x314C5254, image_id(FIRST), ~image_id(FIRST) & 0xFFFFFFFF, 1] + [0xFFFF0000] * 20
    flash = bytearray(standalone(FIRST))
    flash[0xEC00:0xEC00 + 4 * len(words)] = b''.join(w.to_bytes(4, 'little') for w in words)
    m = machine(bytes(flash))
    at_handover, real = [], m._flash_write

    def watch(uc, access, address, size, value, data):
        if address % 0x10000 == 0x1E00:
            at_handover.append((slow(m), m.regs.get(USART1_CTRL1, 0), m.pin('B', 14), m.pin('B', 3)))
        real(uc, access, address, size, value, data)

    m._flash_write = watch
    m.power_on()                                  # Hooks the watching version.
    m.run(3000)                                   # Ignition off since power-on: nothing counts.
    fall_asleep(m)
    assert not at_handover
    ignition(m, True)
    m.run(2000)
    assert at_handover, 'no hand-over'
    was_slow, serial, supply, power = at_handover[0]
    assert not was_slow and serial and supply and power, at_handover[0]


def split_by_power_cycle():
    """Both answers must come from one powered session of the host."""
    m = powered(machine())
    once = Android(answers=1)
    serve(m, 8000, once)
    assert once.answers == 0
    m.send(1, 0xAA, 0x70)                        # The host asks to be power-cycled.
    m.run(2500)
    assert not m.pin('B', 3), 'restart ignored'
    m.run(9500)
    assert m.pin('B', 3), 'host power did not return'
    m.take()  # The restarted service only sees prompts received after it starts.
    second = Android(answers=1)
    serve(m, 8000, second)
    assert second.answers == 0
    assert trial_bytes(m)[0] == NEW
    confirm(m)


def expiry_during_host_power_cycle():
    """An explicit restart still cuts power and expiry restores it for recovery."""
    m = powered(machine(standalone(BRIEF)))
    m.run(8000)
    m.send(1, 0xAA, 0x70)
    m.run(2500)
    assert not m.pin('B', 3), 'restart ignored'
    near(until_handover(m, 3000, every=5), 1500)
    host_powered_at_handover(m)


# -- Confirmed ---------------------------------------------------------
def confirmed_then_silent():
    before = marked()
    m = ready(machine(before))
    confirm(m)
    writes = m.flash_ops
    assert until_handover(m, 3 * TRIAL, every=1000) is None
    assert m.flash_ops == writes, 'kept writing after confirmation'
    m.power_on()
    powered(m)
    assert until_handover(m, 3 * TRIAL, every=1000) is None
    assert trial_bytes(m)[0] == PASSED and m.flash_ops == writes
    untouched(m, before)


# -- What counts -------------------------------------------------------
def ignition_off():
    m = powered(machine())
    assert until_handover(m, TRIAL // 2) is None
    ignition(m, False)
    assert until_handover(m, 4 * TRIAL, every=500) is None, 'ignition off counted'
    ignition(m, True)
    near(until_handover(m, TRIAL), TRIAL // 2, 2500)


def low_supply():
    m = powered(machine())
    assert until_handover(m, TRIAL // 2) is None
    m.analog[1] = 0x30 << 4
    assert until_handover(m, 4 * TRIAL, every=500) is None, 'low supply counted'
    m.analog[1] = 4095
    near(until_handover(m, TRIAL), TRIAL // 2, 3000)


# -- Power cuts --------------------------------------------------------
def short_cycles(length):
    def run():
        m = machine()
        starts, total = 0, 0
        while starts < 60:
            starts += 1
            powered(m)
            got = until_handover(m, length, every=50)
            if got is not None:
                assert total + got <= TRIAL + 500 and starts <= 21, (starts, total + got)
                return '%d starts, %d ms in all' % (starts, total + got)
            total += length
            m.power_on()
        raise AssertionError('never handed over')
    return run


def cut_every_write():
    """Cut before every trial write, then verify the completed confirmation separately."""
    marker = struct.pack("<I", 0x434F4E46)
    cut = 0
    while True:
        m, host = machine(), Android()
        m.cut_after = cut
        try:
            powered(m)
            confirm(m, host)
        except PowerCut:
            assert m.flash_ops == cut + 1
            last = next(r[0] for _, k, *r in reversed(m.log) if k == 'program')
            assert last in range(PAGES.start, PAGES.stop)
            assert m.flash[last:last + 4] == b'\xff' * 4
            assert marker not in bytes(m.flash)[PAGES], 'interrupted confirmation persisted'
        else:
            assert m.flash_ops == cut and cut >= 9, (m.flash_ops, cut)
            assert marker in bytes(m.flash)[PAGES], 'missing confirmation'
            assert host.answers <= 998, 'confirmed without proof'
            m.cut_after = None
            m.power_on()
            powered(m)
            assert until_handover(m, 2 * TRIAL, every=1000) is None
            return '%d interrupted writes plus committed confirmation' % cut
        m.cut_after = None
        m.power_on()
        powered(m)
        got = until_handover(m, 2 * TRIAL)
        assert got is not None and got <= TRIAL + 500, (cut, got)
        cut += 1


def after_fallback():
    """Power returns after a hand-over: a short chance, then the bootloader again."""
    m = powered(machine())
    near(until_handover(m, 2 * TRIAL, every=10), TRIAL)   # Stop before the stand-in's restart pays.
    for _ in range(2):
        m.power_on()
        powered(m)
        m.run(3000)
        assert trial_bytes(m)[0] == RETRY
        near(until_handover(m, TRIAL, every=10), RETRIED - 3200)
        drops = [t for t, k, *r in m.log if k == 'pin' and r == ['B3', 0]]
        assert not drops, 'a silent host was power-cycled during a retry'
    m.power_on()
    powered(m)
    confirm(m)
    assert until_handover(m, 3 * TRIAL, every=1000) is None


def new_image():
    m = ready(machine(marked()))
    confirm(m)
    flash = bytearray(m.flash)
    flash[APP:0xE800] = SECOND.ljust(0xE800 - APP, b'\xff')
    flash[:8] = SECOND[:8]
    before = bytes(flash)
    m = powered(machine(before))
    m.run(200)
    assert trial_bytes(m)[0] == NEW
    near(until_handover(m, 2 * TRIAL), TRIAL, 2000)
    untouched(m, before)


def legacy_same_image_records():
    """Old trial pages 2/3 at EC00/EE00 are not adopted for the same CRC."""
    flash = bytearray(standalone(FIRST))
    ident = image_id(FIRST)
    old = [0x314C5254, ident + 1, ~(ident + 1) & 0xFFFFFFFF, 1]
    flash[0xE800:0xE810] = struct.pack('<4I', *old)
    for page, sequence in ((0xEC00, 4), (0xEE00, 5)):
        words = [0x314C5254, ident, ~ident & 0xFFFFFFFF, sequence] + [0xFFFF0000] * 124
        words[4] = 0xFFFF5AA5
        if page == 0xEC00:
            words[-1] = 0x434F4E46
        flash[page:page + 0x200] = struct.pack('<128I', *words)
    before_legacy = bytes(flash[0xE800:0xEA00])
    m = powered(machine(bytes(flash)))
    assert bytes(m.flash[0xE800:0xEA00]) != before_legacy
    assert bytes(m.flash[0xE800:0xEA00]) == b'\xff' * 0x200
    assert not any(v == 0x434F4E46 for v in struct.unpack_from('<256I', m.flash, 0xEC00))
    assert m.erases[0xEC00 // 512:0xF000 // 512] == [1, 1]
    assert trial_bytes(m)[0] == NEW
    assert until_handover(m, 1000, every=10) is None


def migration_retry_precedes_settings_save():
    """A lone old marker must survive a failed migration and never become a settings page first."""
    class MarkerFailure(Machine):
        def __init__(self, *args, **kwargs):
            self.fail_marker = False
            self.fail_trial = False
            super().__init__(*args, **kwargs)

        def _erase(self, address):
            previous = self.flash_fail
            page = address % 0x10000
            if (self.fail_marker and page == 0xE800) or (self.fail_trial and page == 0xEC00):
                self.flash_fail = True
            try:
                return super()._erase(address)
            finally:
                self.flash_fail = previous

    flash = bytearray(standalone(FIRST))
    ident = image_id(FIRST)
    legacy = [0x314C5254, ident, ~ident & 0xFFFFFFFF, 1]
    marker = struct.pack('<4I', *legacy)
    flash[0xE800:0xE810] = marker
    words = [legacy[0], ident, ~ident & 0xFFFFFFFF, 1] + [0xFFFFFFFF] * 124
    words[4] = 0xFFFF5AA5
    words[-1] = 0x434F4E46
    flash[0xEC00:0xEE00] = struct.pack('<128I', *words)

    m = MarkerFailure(bytes(flash), uart_rate=11.5, tim6_per_slice=8)
    m.pvd_low = True
    powered(m)
    m.send(0x0B, 3, 77)
    m.run(4500)
    assert bytes(m.flash[0xE800:0xE810]) == marker and 0x434F4E46 in struct.unpack_from(
        '<128I', m.flash, 0xEC00), 'PVD allowed a migration write'

    m.fail_marker = True
    m.pvd_low = False
    m.log.clear()
    m.run(4500)
    assert bytes(m.flash[0xE800:0xE810]) == marker, 'settings save replaced the sole old marker'
    assert not any(kind == 'program' and 0xE800 <= rest[0] < 0xEC00
                   for _, kind, *rest in m.log), 'settings programmed before migration'
    assert all(byte == 0xFF for byte in m.flash[0xEC00:0xEC04]), \
        'failed marker erase should happen after stale trial pages are cleared'

    m.fail_marker = False
    m.run(12000)
    assert bytes(m.flash[0xE800:0xE810]) != marker, 'migration retry did not retire the old marker'
    assert not any(value == 0x434F4E46 for value in struct.unpack_from(
        '<256I', m.flash, 0xEC00)), 'same-image confirmation survived migration'

    m = MarkerFailure(bytes(flash), uart_rate=11.5, tim6_per_slice=8)
    m.fail_trial = True
    powered(m)
    m.send(0x0B, 3, 88)
    near(until_handover(m, 2 * TRIAL, every=10), TRIAL)
    assert bytes(m.flash[0xE800:0xE810]) == marker, \
        'handover settings save replaced the sole old marker'
    assert 0x434F4E46 in struct.unpack_from('<128I', m.flash, 0xEC00), \
        'stale confirmation unexpectedly survived the failed erase'


def unrecognised_pages():
    """Data that is not a trial record stays. The trial then runs from RAM only."""
    flash = bytearray(marked())
    flash[PAGES] = bytes(range(256)) * 4
    before = bytes(flash)
    m = powered(machine(before))
    near(until_handover(m, 2 * TRIAL), TRIAL)
    assert bytes(m.flash)[PAGES] == before[PAGES]
    untouched(m, before)
    m = ready(machine(before))
    confirm(m)
    assert trial_bytes(m)[0] == UNSTORED | PASSED and bytes(m.flash)[PAGES] == before[PAGES]


def real_default():
    m = powered(machine(standalone(SHIPPED)))
    got = until_handover(m, DEFAULT + 30000, every=1000)
    near(got, DEFAULT)
    return '%d ms' % got


# -- With the original bootloader and application ----------------------
def drive(m, updater, limit=90000):
    end = m.now + limit
    while updater.state not in ('done', 'failed') and m.now < end:
        m.run(5)
        data, m.sent = bytes(m.sent), bytearray()
        reply = updater.feed(data)
        if reply:
            m.host(reply)
    assert updater.state == 'done', (updater.state, updater.error, updater.sent)
    m.run(3000)


def update(m, file, ask):
    updater = Updater(file)
    m.sent.clear()
    if ask:
        m.host(updater.start())
    drive(m, updater)


def original_keeps_off_our_pages():
    m = ready(machine(STOCK, uart_rate=None))
    for payload in ((0x0B, 3, 40), (0x32, 3, 2), (0x0A, 0, 0, 0), (0x67, 0, 0x4B, 0), (0x0C, 3, 1),
                    (0x7E, 2, 1, 64), (0xB6, 0, 1, 2, 3), (6, 0x23, 7), (0xC1, 1), (1, 0x10, 1), (1, 0x10, 0)):
        m.send(*payload)
        m.run(1500)
    assert bytes(m.flash)[PAGES] == b'\xff' * 0x400 and not any(m.erases[0xEC00 // 512:0xF000 // 512])


def restore_after_fallback(cycle):
    """Silent host, hand-over to the original bootloader, original application back."""
    def run():
        m = powered(machine(installed(STOCK, FIRST)))
        near(until_handover(m, 2 * TRIAL, every=10), TRIAL)
        m.run(2000)
        assert m.pc < 0x08002000 and m.pin('B', 14) and m.pin('B', 3), 'not waiting in the bootloader'
        if cycle:
            m.power_on()
            powered(m)
            m.run(3000)
            assert m.pc >= 0x08002000, 'the bootloader keeps the unit after a power cut'
            assert until_handover(m, TRIAL, every=10) is not None
            m.run(2000)
            assert m.pc < 0x08002000
        before = bytes(m.flash)
        update(m, RESTORE, ask=False)
        assert bytes(m.flash)[APP:APP + len(RESTORE) - 1] == STOCK[APP:APP + len(RESTORE) - 1]
        assert bytes(m.flash)[PAGES] == before[PAGES]     # The original writes its own area again.
        m.send(1, 0xAA, 0x60)
        m.run(300)
        assert b'\x01\x00\x89\x60' in m.take(), 'the original does not answer'
    return run


def in_place_update():
    """Install and confirm, then install another build while the host keeps running. It has
    sent its state request long ago and does not restart, so it only answers."""
    host = Android()
    m = ready(machine(STOCK))
    update(m, wrap(FIRST), ask=True)
    confirm(m, host)
    update(m, wrap(SECOND), ask=True)
    assert trial_bytes(m)[0] == NEW
    confirm(m, host)
    m.log.clear()
    assert until_handover(m, 2 * TRIAL, every=1000) is None


def reinstall():
    """A confirmed image keeps its record across installs; an unheard one falls back."""
    m = ready(machine(STOCK))
    update(m, wrap(FIRST), ask=True)
    m.set_input('B', 12, 0)
    m.run(3000)
    confirm(m)
    update(m, wrap(SECOND), ask=True)
    assert trial_bytes(m)[0] == NEW
    m.log.clear()
    assert until_handover(m, 2 * TRIAL, every=10) is not None
    m.run(2000)
    assert m.pc < 0x08002000
    update(m, wrap(FIRST), ask=False)
    assert trial_bytes(m)[0] == PASSED, 'a confirmed image lost its record'


jobs = [(f.__name__.replace('_', ' '), f) for f in (
    host_silent, transmit_dead, receive_dead, transmit_wire_dead, deaf_but_chatty_host, ordinary_traffic,
    other_app_version, not_evidence, cold_boot, resume, confirmed_after_sleep,
    due_on_waking, split_by_power_cycle,
    expiry_during_host_power_cycle,
    confirmed_then_silent, ignition_off, low_supply, cut_every_write, after_fallback, new_image,
    legacy_same_image_records, migration_retry_precedes_settings_save,
    unrecognised_pages, real_default, slow_host_in_a_retry)]
jobs += [('polled by a tool: ' + name, polled(payload, every)) for name, payload, every in (
    ('health every 2 s', (0xF0,), 2000), ('temperature every 5 s', (0xF1, 2, 45), 5000))]
jobs += [('power cycled every %d ms' % n, short_cycles(n)) for n in (300, 1900, 2100, 9000)]
if STOCK:
    jobs += [('original keeps off our pages', original_keeps_off_our_pages),
             ('restore after fallback', restore_after_fallback(False)),
             ('restore after fallback and power cut', restore_after_fallback(True)),
             ('in place update', in_place_update),
             ('reinstall', reinstall)]
failures = 0
for name, text in forked(jobs, limit=2):
    failures += not text.startswith('ok')
    print(name + ': ' + text)
raise SystemExit(bool(failures))
