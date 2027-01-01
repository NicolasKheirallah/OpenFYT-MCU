"""Check the one-time import of the original firmware's settings in the machine model.

    python3 import_test.py openfyt.bin [Stm32ud.bin ORIGINAL.hex ORIGINAL_Stm32ud.bin]

Without the original files it starts from synthetic pages built from the layout in
app/import.h. With them it teaches keys to the original, installs the replacement
through the original bootloader, presses the same keys and goes back. The original
files are supplied by the person running this and are never stored here.
"""
import struct
import sys
from pathlib import Path

from rig import Machine, PowerCut, forked, installed, read_hex, ready, run_to_save, standalone
from update import Updater

APP_BYTES = Path(sys.argv[1]).read_bytes()
STOCK, OWN = 0xF000, slice(0xE800, 0xEC00)
STORAGE_EMPTY, STORAGE_OK, STORAGE_IMPORTED = 0, 1, 4


def machine(flash):
    return Machine(flash, uart_rate=11.5, tim6_per_slice=8)


def table():
    """A 248-byte table in the original's layout, with recognisable values."""
    t = bytearray(b'\xff' * 248)
    t[3], t[4], t[5] = 0x40, 0, 0x20
    t[7 + 18 * 2 + 5] = 0x40                     # Steering key 5, third input.
    t[151:154] = 0, 0, 0
    t[154:158] = 2, 0, 0, 255
    t[158], t[159] = 63, 2
    t[160], t[161] = 0x38, 9                     # Panel level and key id.
    t[218:224] = 0, 0, 19, 0, 7, 0
    t[224:242] = bytes(18)
    t[244], t[245] = 0xA9, 0x56                 # As left when an update is requested.
    return t


def pages(t, header=(0xEEEE, 0)):
    """The table as eight pages, held by the third."""
    data = bytearray(b'\xff' * 0x1000)
    words = list(header) + [k << 16 | t[2 * k] << 8 | t[2 * k + 1] for k in range(124)]
    data[0x400:0x400 + len(words) * 4] = struct.pack('<%dI' % len(words), *words)
    return bytes(data)


def built(stock_pages=None):
    flash = bytearray(standalone(APP_BYTES))
    flash[STOCK:] = stock_pages or pages(table())
    return bytes(flash)


def ask(m, payload, command, ms=400):
    m.take()
    m.send(*payload)
    m.run(ms)
    return [p for p in m.take() if p[0] == command]


def storage(m):
    return ask(m, (0xF0,), 0xF0)[0][3]


def brightness(m):
    m.take()
    m.send(0xF4, 8)
    m.run(100)
    return [p[2 + 185] for p in m.take() if p[:2] == b'\xf4\x08'][-1]


def press(m, channels, hold=400):
    """Key reports while the given converter channels are held at the given levels."""
    m.take()
    for channel, level in channels.items():
        m.analog[channel] = level << 4
    m.run(hold)
    for channel in channels:
        m.analog[channel] = 0xFFF
    m.run(500)
    return [p.hex() for p in m.take() if p[0] in (0x34, 0xC4)]


def untouched(m, before):
    assert bytes(m.flash)[STOCK:] == before, 'the original settings changed'
    assert not [x for x in m.log if x[1] in ('erase', 'program') and x[2] >= STOCK]


def imports_once():
    flash = built()
    m = ready(machine(flash))
    assert storage(m) == STORAGE_IMPORTED
    assert brightness(m) == 63 and press(m, {7: 0x40}) == ['340501']
    assert press(m, {0: 0x38}) == ['c4ff00', 'c40901', 'c40900']
    assert bytes(m.flash)[OWN] != flash[OWN], 'not saved'
    m.power_on()
    ready(m)
    assert storage(m) == STORAGE_OK and brightness(m) == 63 and press(m, {7: 0x40}) == ['340501']
    m.send(0x0B, 3, 21)
    m.run(4500)
    m.power_on()
    ready(m)
    assert storage(m) == STORAGE_OK and brightness(m) == 21, 'imported again over a later change'
    untouched(m, flash[STOCK:])
    assert not [r for r in m.resets[1:] if r[1] != 'power']


def nothing_to_import():
    broken = table()
    broken[245] = 0
    for name, stock_pages in (('erased', b'\xff' * 0x1000), ('other version', pages(broken)),
                              ('unfinished', pages(table(), (0xEEEE, 0xFFFFFFFF))),
                              ('noise', bytes((i * 37 + i // 251) & 0xFF for i in range(0x1000)))):
        flash = built(stock_pages)
        m = ready(machine(flash))
        assert storage(m) == STORAGE_EMPTY and brightness(m) == 50, name
        assert bytes(m.flash)[OWN] == flash[OWN], name + ': something was saved'
        untouched(m, flash[STOCK:])


def low_supply():
    flash = built()
    m = machine(flash)
    m.analog[1] = 0x30 << 4
    ready(m)
    assert storage(m) == STORAGE_IMPORTED and brightness(m) == 63
    m.run(4000)
    assert bytes(m.flash)[OWN] == flash[OWN], 'saved while the supply was low'
    m.power_on()                                 # Lost before it could be saved: import again.
    ready(m)
    assert storage(m) == STORAGE_IMPORTED and bytes(m.flash)[OWN] == flash[OWN]
    m.analog[1] = 0xFFF
    m.run(3000)
    assert bytes(m.flash)[OWN] != flash[OWN], 'not saved after the supply recovered'
    m.power_on()
    ready(m)
    assert storage(m) == STORAGE_OK and brightness(m) == 63
    untouched(m, flash[STOCK:])


def legacy_openfyt_log():
    source = ready(machine(standalone(APP_BYTES)))
    source.send(0x0B, 3, 73)
    run_to_save(source)
    saved = bytes(source.flash[0xE800:0xEA00])
    assert int.from_bytes(saved[:4], 'little') == 0x31535946
    flash = bytearray(standalone(APP_BYTES))
    flash[0xE600:0xE800] = saved
    old_id = 0x12345678
    flash[0xE800:0xE810] = struct.pack('<4I', 0x314C5254, old_id, ~old_id & 0xFFFFFFFF, 4)
    flash[0xEA00:0xEA10] = struct.pack('<4I', 0x314C5254, old_id + 1, ~(old_id + 1) & 0xFFFFFFFF, 5)
    ident = int.from_bytes(APP_BYTES[0x30C:0x310], 'little')
    flash[0xEC00:0xEC00 + 20] = struct.pack('<5I', 0x314C5254, ident, ~ident & 0xFFFFFFFF,
                                             6, 0x434F4E46)
    interrupted = machine(bytes(flash))
    interrupted.pvd_low = True
    ready(interrupted)
    assert bytes(interrupted.flash[0xE800:0xE810]) == bytes(flash[0xE800:0xE810])
    assert bytes(interrupted.flash[0xEC00:0xEC00 + 20]) == bytes(flash[0xEC00:0xEC00 + 20])
    interrupted.pvd_low = False
    interrupted.run(1600)
    assert 0x434F4E46 not in struct.unpack_from('<128I', interrupted.flash, 0xEC00)
    assert int.from_bytes(interrupted.flash[0xE800:0xE804], 'little') == 0x31535946
    assert brightness(interrupted) == 73
    before = bytes(flash[0xE600:0xE800])
    m = ready(machine(bytes(flash)))
    assert storage(m) == STORAGE_IMPORTED and brightness(m) == 73
    assert bytes(m.flash[0xE600:0xE800]) == before, 'legacy record changed'
    assert bytes(m.flash[0xE800:0xEC00]) != bytes(flash[0xE800:0xEC00]), 'migrated record not saved'
    m.power_on()
    ready(m)
    assert storage(m) == STORAGE_OK and brightness(m) == 73


def power_cuts():
    """Stop power at every flash operation of the start that imports."""
    flash, cut, seen = built(), 0, []
    while True:
        m = machine(flash)
        m.cut_after = cut
        try:
            m.run(2500)
            break
        except PowerCut:
            pass
        m.cut_after = None
        m.power_on()
        ready(m)
        seen.append(storage(m))
        assert seen[-1] in (STORAGE_IMPORTED, STORAGE_OK), seen
        assert brightness(m) == 63 and press(m, {7: 0x40}) == ['340501'], cut
        m.power_on()
        ready(m)
        assert storage(m) == STORAGE_OK and brightness(m) == 63, cut
        untouched(m, flash[STOCK:])
        cut += 1
    # Head, sequence, 51 words of data, checksum and magic.
    assert STORAGE_IMPORTED in seen and cut >= 55, (cut, seen)
    return '%d cuts' % cut


# -- With the original ------------------------------------------------------
# Converter channels for each steering key that is taught. Each feeds one or two inputs.
STEERING = {0: {7: 0x80}, 1: {8: 0x60}, 2: {6: 0x20, 9: 0xA0}, 4: {6: 0x40}, 17: {9: 0x20}}
PANEL = {9: (0, 0x38), 12: (2, 0x90), 5: (0, 0x70), 0: (2, 0x30)}
# Key: mode. Press, repeat and two kinds of long press.
MODES = {1: 1, 2: 2, 4: 6}


def teach(m):
    for key, channels in STEERING.items():
        m.send(1, 0x10, 1)
        m.run(300)
        for channel, level in channels.items():
            m.analog[channel] = level << 4
        m.run(400)
        m.send(0x35, key)
        m.run(200)
        for channel in channels:
            m.analog[channel] = 0xFFF
        m.run(300)
        m.send(1, 0x10, 0)
        m.run(400)
    for key, (channel, level) in PANEL.items():
        m.send(0xC1, 1)
        m.run(100)
        m.send(0xC2, key)
        m.run(100)
        m.analog[channel] = level << 4
        m.run(400)
        m.analog[channel] = 0xFFF
        m.run(300)
        m.send(0xC1, 2)
        m.run(300)
    for key, mode in MODES.items():
        m.send(0x32, key, mode)
        m.run(100)
    for payload in ((0x0B, 3, 77), (0x0B, 5, 2), (6, 0x23, 21), (6, 0x24, 45), (6, 0x25, 6), (6, 0x26, 30),
                    (0x0A, 0x55, 0, 0), (0x0C, 3, 1), (0x0C, 13, 0), (0x61, 0x12, 0x34),
                    (0x7E, 2, 0x11, 0x40), (0xB6, 0, 0x21, 0x22, 0x23)):
        m.send(*payload)
        m.run(100)
    m.run(10000)                                 # The original saves a few seconds later.


def held_keys():
    """A sparse wheel must keep up with the stock repeat and long-press clocks."""
    t = table()
    for key, channels in STEERING.items():
        for i, channel in enumerate((6, 9, 7, 8, 6, 9)):
            if channel in channels:
                t[7 + 18 * i + key] = channels[channel]
    for key, mode in MODES.items():
        t[224 + key] = mode
    m = ready(machine(built(pages(t))))
    reports = press(m, STEERING[1], 7000)
    assert reports == ['340101'] + ['340102'] * 65, reports
    assert press(m, STEERING[4], 7000) == ['340402']


def keys(m):
    """Every taught key, pressed briefly and held."""
    out = {}
    for key, channels in STEERING.items():
        out['steering %d' % key] = press(m, channels)
        out['steering %d held' % key] = press(m, channels, 7000)
    for key, (channel, level) in PANEL.items():
        out['panel %d' % key] = press(m, {channel: level})
    return out


def differences(a, b):
    """Scenarios with other reports. A held repeating key may end one repeat apart,
    because the release falls on a repeat boundary."""
    return {k: (a[k], b[k]) for k in a
            if a[k] != b[k] and not (set(a[k]) == set(b[k]) and abs(len(a[k]) - len(b[k])) <= 1)}


def state(m):
    """What the controller reports about its stored settings."""
    m.take()
    m.send(1, 0, 0)
    m.run(2500)
    wanted = (b'\x0c', b'\x33', b'\xb5', b'\x7e', b'\x61', b'\x67', b'\x0b', b'\x06')
    out = {p.hex() for p in m.take() if p[:1] in wanted}
    # Stock defers the six-byte C5 request until the next byte. Keep the
    # idle gap so this also catches an incorrect partial-frame timeout.
    for _ in range(4):
        m.send(0xC5)
        m.run(1500)
        table = [p for p in m.take() if p[:1] == b'\xc5']
        if table:
            assert len(table) == 1 and len(table[0]) == 1 + 2 * 14 * 2, table
            return sorted(out | {table[0].hex()})
    raise AssertionError('no panel table')


def values(flash):
    """The original's table as stored, from its page in force."""
    for page in range(STOCK, 0x10000, 512):
        words = struct.unpack_from('<128I', flash, page)
        if words[1] == 0:
            return {w >> 16: w & 0xFFFF for w in words[2:] if w != 0xFFFFFFFF}
    raise AssertionError('no page in force')


def install(m, file):
    """Update through the resident bootloader. Returns the original settings area as it was
    once the running application had handed over."""
    updater = Updater(file)
    m.sent.clear()
    m.host(updater.start())
    end, handed_over = m.now + 60000, None
    while updater.state not in ('done', 'failed') and m.now < end:
        m.run(5)
        data, m.sent = bytes(m.sent), bytearray()
        reply = updater.feed(data)
        if handed_over is None and updater.state != 'waiting':
            handed_over = bytes(m.flash)[STOCK:]
        if reply:
            m.host(reply)
    assert updater.state == 'done', (updater.state, updater.error)
    m.run(100)
    assert bytes(m.flash)[STOCK:] == handed_over, 'the update changed the original settings'
    m.log.clear()
    return handed_over


def restart(flash):
    """A start of the original from the given flash, asked for its state once."""
    m = machine(flash)
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    m.send(1, 0xAA, 0x60)
    m.run(500)
    return m, state(m)


def with_original():
    update_file, original, restore = (Path(sys.argv[2]).read_bytes(), read_hex(sys.argv[3]),
                                      Path(sys.argv[4]).read_bytes())
    body = restore[:-1]
    assert original[0x2000:0x2000 + len(body)] == body, 'the update file is not from the original image'
    m = ready(machine(original))
    teach(m)
    settings = bytes(m.flash)[STOCK:]
    taught = bytes(m.flash)
    _, stored = restart(taught)
    # Compare ordinary imports before either application sees the update marker.
    plain, now = restart(installed(taught, APP_BYTES))
    assert storage(plain) == STORAGE_IMPORTED
    assert set(stored) <= set(now), 'not imported: %s, instead %s' % (set(stored) - set(now), set(now) - set(stored))
    untouched(plain, settings)
    m.power_on()
    ready(m)
    before = keys(m)
    assert all(before.values()), before
    assert bytes(m.flash)[STOCK:] == settings, 'pressing keys changed the original settings'
    handed_over = install(m, update_file)
    # The original itself saves its update flag, value 122, before it hands over.
    old, new = values(taught), values(b'\xff' * STOCK + handed_over)
    assert {k for k in old if old[k] != new[k]} <= {122} and new[122] == 0xA956, 'unexpected change'
    settings = handed_over
    untouched(m, settings)
    ready(m)
    assert storage(m) == STORAGE_IMPORTED
    after = keys(m)
    wrong = differences(before, after)
    assert not wrong, 'different key reports (original, replacement): %s' % wrong
    # Both applications must see the same A956 marker. Stock resets part
    # of the table on that boot, unlike an ordinary import above.
    _, updated = restart(taught[:STOCK] + handed_over)
    now = state(m)
    assert set(updated) <= set(now), 'update import: %s, instead %s' % (set(updated) - set(now), set(now) - set(updated))
    m.power_on()
    ready(m)
    assert storage(m) == STORAGE_OK and not differences(before, keys(m))
    untouched(m, settings)
    install(m, restore)
    untouched(m, settings)
    # After any update the original puts a few options back to their defaults, so compare
    # with the original updating itself from the same taught state.
    control = ready(machine(taught))
    install(control, restore)
    other, expected = restart(bytes(control.flash))
    started, again = restart(bytes(m.flash))
    assert again == expected, 'other settings after the restore: was %s, now %s' % (
        sorted(set(expected) - set(again)), sorted(set(again) - set(expected)))
    # The same goes for what it stores. Value 122, its update flag, is put back at a later save.
    other.run(9000)
    started.run(9000)
    old, new = values(bytes(other.flash)), values(bytes(started.flash))
    differing = {k: (old.get(k), new.get(k)) for k in old.keys() | new.keys() if old.get(k) != new.get(k)}
    assert set(differing) <= {122}, differing
    ready(m)
    assert not differences(before, keys(m))
    return '%d key scenarios equal, %d settings reports equal' % (len(before), len(stored))


jobs = [('imports once', imports_once), ('held keys', held_keys), ('nothing to import', nothing_to_import),
        ('low supply', low_supply), ('legacy OpenFYT log', legacy_openfyt_log), ('power cuts', power_cuts)]
if len(sys.argv) > 2:
    jobs.append(('original to replacement and back', with_original))
failures = 0
for name, text in forked(jobs):
    failures += not text.startswith('ok')
    print(name + ': ' + text)
raise SystemExit(bool(failures))
