"""Install the replacement and restore the original through the original bootloader,
in the machine model.

    python3 update_test.py Stm32ud.bin ORIGINAL.hex ORIGINAL_Stm32ud.bin

Both original files are supplied by the person running this and are never stored here.
"""
import sys
import struct
from pathlib import Path

TARGET = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TARGET))

from build import APP_LIMIT, seal, wrap
from update import UpdateError, Updater, frame, blocks_of

SETTINGS = 0xF000


def symbol(name):
    from elftools.elf.elffile import ELFFile
    with open(Path(sys.argv[1]).with_name('openfyt.elf'), 'rb') as stream:
        return ELFFile(stream).get_section_by_name('.symtab').get_symbol_by_name(name)[0]['st_value']


def machine(flash):
    return Machine(flash, uart_rate=11.5, tim6_per_slice=8)


def drive(m, updater, limit=60000):
    end = m.now + limit
    tail = None
    while updater.state not in ('done', 'failed') and m.now < end:
        m.run(5)
        data, m.sent = bytes(m.sent), bytearray()
        reply = updater.feed(data)
        if tail is None and updater.state != 'waiting':
            tail = bytes(m.flash)[0xE800:]
        if reply:
            m.host(reply)
    assert updater.state == 'done', (updater.state, updater.error, updater.sent)
    assert bytes(m.flash)[0xE800:] == tail, 'settings area changed by the update'


def update(m, file, ask=True):
    updater = Updater(file)
    m.sent.clear()
    if ask:
        m.host(updater.start())
    start = m.now
    drive(m, updater)
    host_stayed_on(m, start)
    image = file[:-1]
    assert bytes(m.flash)[APP:APP + len(image)] == image, 'flash differs from the file'
    m.run(3000)
    assert m.pc >= 0x08002000, 'application did not start'


def works(m):
    m.send(1, 0xAA, 0x60)
    m.run(300)
    assert b'\x01\x00\x89\x60' in m.take(), 'no answer from the application'


def host_stayed_on(m, since):
    drops = [x for x in m.log if x[1] == 'pin' and x[0] > since and x[2] in ('B14', 'B3') and x[3] != 1]
    assert not drops, 'host lost power during the update: %s' % drops[:2]


def install_and_restore():
    m = ready(machine(original))
    boot = bytes(m.flash)[:0x1E00]
    update(m, ours)
    kept = bytes(m.flash)[SETTINGS:]
    works(m)
    m.send(0x0B, 3, 77)
    m.run(3000)
    assert bytes(m.flash)[SETTINGS:] == kept, 'replacement touched the original settings'
    update(m, restore)
    works(m)
    assert bytes(m.flash)[:0x1E00] == boot, 'bootloader changed'
    assert bytes(m.flash)[APP:APP + len(restore) - 1] == original[APP:APP + len(restore) - 1]
    return 'original settings and bootloader untouched'


def reinstall_keeps_settings():
    m = ready(machine(original))
    update(m, ours)
    m.send(0x0B, 3, 77)
    m.run(3000)
    update(m, ours)
    m.take()
    m.send(1, 0, 0)
    m.run(800)
    assert bytes([0x0B, 4, 77]) in m.take(), 'own settings lost'


def interrupted(fraction, target, source):
    """Cut power inside the update, then finish it from the bootloader's own request."""
    def run():
        m = machine(original)
        ready(m)
        if source == 'ours':
            update(m, ours)
        file = {'ours': ours, 'original': restore}[target]
        words = (len(file) - 1) // 4
        before = bytes(m.flash)[APP:0xE800]
        m.cut_after = m.flash_ops + int(fraction * words * 1.01) + 1
        updater = Updater(file)
        m.sent.clear()
        m.host(updater.start())
        try:
            drive(m, updater)
        except PowerCut:
            pass
        else:
            raise AssertionError('no cut happened')
        m.cut_after = None
        m.power_on()
        m.run(4000)
        if bytes(m.flash)[APP:0xE800] == before:     # Cut before the first erase.
            if m.pc >= 0x08002000:
                m.set_input('B', 12, 0)
                works(m)
                return 'nothing written, old application runs'
        assert m.pc < 0x08002000, 'started a partly written application'
        assert m.pin('B', 14) and m.pin('B', 3), 'host has no power to retry'
        update(m, file, ask=False)
        works(m)
    return run


def crash_loop(hang):
    """An image that always fails must end in the bootloader and accept a new one."""
    broken = bytearray(ours[:-1])
    if hang:                                     # The main loop never comes back: watchdog.
        at = symbol('core_tick_sampled') - 1 - 0x08002000
        broken[at:at + 2] = b'\xfe\xe7'
    else:                                        # Every tick is taken as a fault.
        broken[0x3C:0x40] = broken[0x0C:0x10]
    m = machine(original)
    ready(m)
    updater = Updater(wrap(seal(broken)))        # A sound file holding a faulty program.
    m.sent.clear()
    m.host(updater.start())
    drive(m, updater)
    m.run(60000 if hang else 4000)
    assert m.pc < 0x08002000, 'still in the broken application'
    update(m, ours, ask=False)
    works(m)
    m.take()
    m.send(0xF0)
    m.run(200)
    report = [p for p in m.take() if p[0] == 0xF0][0]
    return 'report ' + report.hex()


def synthetic():
    import bench

    def image(size, version=b'2026.01.01 NOR_53_L7870_N32P48F64_3G_V:stock'):
        out = bytearray(b'\xff' * size)
        struct.pack_into('<II', out, 0, 0x20002000, 0x08002101)
        out[0x200:0x220] = b'N32G031.Page0_5K.Flash64K.FYT.*'.ljust(0x20, b'\0')
        out[0x280:0x280 + len(version)] = version
        return bytes(out)

    exact = wrap(image(APP_LIMIT))
    assert len(blocks_of(exact)) == APP_LIMIT // 256
    assert bench.validate_update_bytes(exact) == APP_LIMIT // 256
    for size in (APP_LIMIT + 1, 0xD000):
        for name, refused in (('update', blocks_of), ('bench', bench.validate_update_bytes)):
            try:
                refused(wrap(image(size)))
            except (UpdateError, bench.BenchError):
                pass
            else:
                raise AssertionError('%s accepted non-OpenFYT image of %#x bytes' % (name, size))

    suffix = wrap(image(0x1000, b'2026.01.01 TEST_NOR_53_L7870_N32P48F64_V:1_OpenFYT'))
    for refused, error in ((blocks_of, UpdateError), (bench.validate_update_bytes, bench.BenchError)):
        try:
            refused(suffix)
        except error as caught:
            assert 'damaged' in str(caught), caught
        else:
            raise AssertionError('OpenFYT suffix did not require its integrity fields')
    marked = wrap(seal(image(0x1000, b'2026.01.01 TEST_NOR_53_L7870_N32P48F64_V:1_OpenFYT')))
    assert len(blocks_of(marked)) == 16 and bench.validate_update_bytes(marked) == 16

    updater = Updater(exact)
    out = updater.feed(frame(b'\xea\xf0\x06'))
    assert updater.state == 'writing' and out[:2] == b'\x88\x55' and out[4:5] == b'\xec'
    before = (updater.state, updater.sent)
    assert updater.feed(frame(b'\xea\xf0\x07')) == b'' and (updater.state, updater.sent) == before
    assert updater.feed(frame(b'\xea\xf0\x05')) == frame(b'\xeb\x00\x00')
    assert updater.state == 'done'
    for status, message in ((0xF001, 'family'), (0xF002, 'large'), (0xF004, 'write')):
        updater = Updater(exact)
        assert updater._status(status) == b'' and updater.state == 'failed' and message in updater.error
    return 'C800 accepted; C801 and D000 rejected; F007 waits for F005'


def emulated():
    global APP, Machine, PowerCut, forked, heard, read_hex, ready
    global ours, original, restore
    from rig import APP, Machine, PowerCut, forked, heard, read_hex, ready
    ours = Path(sys.argv[1]).read_bytes()
    original, restore = read_hex(sys.argv[2]), Path(sys.argv[3]).read_bytes()
    jobs = [('install, use, restore', install_and_restore), ('reinstall keeps settings', reinstall_keeps_settings),
            ('faulting image recovers', lambda: crash_loop(False)), ('hanging image recovers', lambda: crash_loop(True))]
    for part in (0.0, 0.01, 0.3, 0.7, 0.99):
        jobs.append(('cut at %d%% of install' % (part * 100), interrupted(part, 'ours', 'original')))
    for part in (0.0, 0.5, 0.99):
        jobs.append(('cut at %d%% of restore' % (part * 100), interrupted(part, 'original', 'ours')))
    failures = 0
    for name, text in forked(jobs):
        failures += not text.startswith('ok')
        print(name + ': ' + text)
    return failures


if len(sys.argv) == 1:
    print('synthetic update: ok ' + synthetic())
elif len(sys.argv) == 4:
    raise SystemExit(emulated())
else:
    raise SystemExit('usage: update_test.py [Stm32ud.bin ORIGINAL.hex ORIGINAL_Stm32ud.bin]')
