"""Install the replacement and restore the original through the original bootloader,
in the machine model.

    python3 update_test.py Stm32ud.bin ORIGINAL.hex ORIGINAL_Stm32ud.bin

Both original files are supplied by the person running this and are never stored here.
"""
import sys
from pathlib import Path

from elftools.elf.elffile import ELFFile

from rig import APP, Machine, PowerCut, forked, heard, read_hex, ready
from build import seal, wrap
from update import Updater

ours, original, restore = (Path(sys.argv[1]).read_bytes(), read_hex(sys.argv[2]), Path(sys.argv[3]).read_bytes())
SETTINGS = 0xF000


def symbol(name):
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
            tail = bytes(m.flash)[0xE000:]
        if reply:
            m.host(reply)
    assert updater.state == 'done', (updater.state, updater.error, updater.sent)
    assert bytes(m.flash)[0xE000:] == tail, 'settings area changed by the update'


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
        before = bytes(m.flash)[APP:0xE000]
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
        if bytes(m.flash)[APP:0xE000] == before:     # Cut before the first erase.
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
        at = symbol('core_tick') - 1 - 0x08002000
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
raise SystemExit(bool(failures))
