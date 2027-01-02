"""Shared helpers for running application images in the machine model."""
import os
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from machine import ADC, DMA, FLASH, RCC, SYSTICK, TIM6, USART1, USART2, Fault, Machine, PowerCut, frame, frames  # noqa: E402,F401

APP = 0x2000
APP_END = 0xE800
SCAN = ('A6', 'A7', 'B0', 'B1')          # Steering scan pins, busy all the time.


def image_options(app):
    """Decode the version suffix emitted by build.capabilities for L7870 probes."""
    from build import OPTIONS
    version = app[0x280:0x300].split(b'\0', 1)[0]
    _, marker, tag = version.rpartition(b'+F')
    if not marker:
        return 0, ()
    assert len(tag) == 5 and all(c in b'0123456789ABCDEF' for c in tag), version
    bits = int(tag, 16)
    return bits >> 17, tuple(name for i, name in enumerate(OPTIONS) if bits & (1 << i))


def layout_flags(app):
    """Compile the host layout probe with the image's cycle count and exclusions."""
    from build import profile_defines
    cycle, omitted = image_options(app)
    return ['-D' + flag for flag in profile_defines(exclude=omitted, cycle=cycle, tv_ir='tv-ir' not in omitted)]


def standalone(app, settings=b''):
    """Flash contents with a stand-in for the bootloader: it only starts the application."""
    flash = bytearray(b'\xff' * 0x10000)
    flash[:8] = struct.pack('<II', *struct.unpack_from('<II', app))
    flash[APP:APP + len(app)] = app
    flash[APP_END:APP_END + len(settings)] = settings
    return bytes(flash)


def installed(stock, app, confirmed=False):
    """Flash contents after an update: resident bootloader and settings kept, app replaced.
    A confirmed image has passed its trial. Until then it also sends prompts that stock does not."""
    flash = bytearray(bytes(stock).ljust(0x10000, b'\xff'))
    flash[APP:APP_END] = app.ljust(APP_END - APP, b'\xff')
    flash[0x1E00:0x1E04] = b'\x04\0\0\0'
    if confirmed:                                # Trial record: magic, image id, its complement, sequence, CONF.
        image = struct.unpack_from('<I', app, 0x30C)[0]
        struct.pack_into('<5I', flash, 0xEC00, 0x314C5254, image, image ^ 0xFFFFFFFF, 1, 0x434F4E46)
    return bytes(flash)


def read_hex(path):
    """Flat flash image from an Intel HEX or raw file supplied by the caller."""
    data = Path(path).read_bytes()
    if data[:1] != b':':
        return data
    flash, base = bytearray(b'\xff' * 0x10000), 0
    for line in data.split():
        raw = bytes.fromhex(line[1:].decode())
        if sum(raw) & 0xFF:
            raise ValueError('bad HEX checksum')
        count, offset, kind = raw[0], int.from_bytes(raw[1:3], 'big'), raw[3]
        if kind == 4:
            base = int.from_bytes(raw[4:6], 'big') << 16
        elif kind == 2:
            base = int.from_bytes(raw[4:6], 'big') << 4
        elif kind == 0:
            at = base + offset - FLASH
            if at < 0 or at + count > len(flash):
                raise ValueError('data outside flash')
            flash[at:at + count] = raw[4:4 + count]
    return bytes(flash)


def symbol(elf, name):
    """Value and size of a symbol in an ELF file. The value of a function has bit 0 set."""
    from elftools.elf.elffile import ELFFile
    with open(elf, 'rb') as stream:
        found = ELFFile(stream).get_section_by_name('.symtab').get_symbol_by_name(name)
    assert found, 'no symbol ' + name
    return found[0]['st_value'], found[0]['st_size']


def run_to_save(m):
    """Gated edits become due at the fifth second boundary after the edit."""
    phase = int(m.now - m.resets[-1][0]) % 1000
    before = bytes(m.flash)[0xE800:0xEC00]
    m.run(5000 - phase - 1)
    assert bytes(m.flash)[0xE800:0xEC00] == before, 'early settings write'
    m.run(21)  # Include the word writes after the boundary.


def ready(machine):
    """Ignition on, host booted and initialized, panel lines at rest."""
    machine.run(3000)
    machine.set_input('B', 12, 0)
    machine.run(2500)
    machine.send(1, 0xAA, 0x60)
    machine.run(500)
    machine.send(1, 0, 0)
    machine.run(2500)
    machine.take()
    machine.log.clear()
    return machine


def pins(machine, since=0.0, skip=SCAN):
    return [(round(time - since), *rest) for time, kind, *rest in machine.log
            if kind == 'pin' and rest[0] not in skip]


def heard(machine, since):
    """Host frames with the time at which each one ended."""
    data, times = bytearray(), []
    for time, kind, *rest in machine.log:
        if kind == 'tx':
            data.append(rest[0])
            times.append(time)
    out, at = [], 0
    while at + 5 <= len(data):
        end = at + 5 + int.from_bytes(data[at + 2:at + 4], 'big')
        if data[at:at + 2] == b'\x88\x55' and end <= len(data):
            out.append((round(times[end - 1] - since), bytes(data[at + 4:end - 1]).hex()))
            at = end
        else:
            at += 1
    return out


def forked(jobs, limit=None):
    """Run (name, function) jobs in child processes. Yields (name, text) in order."""
    limit = limit or max(1, (os.cpu_count() or 2) - 2)
    waiting, active, done = list(enumerate(jobs)), {}, {}
    while waiting or active:
        while waiting and len(active) < limit:
            index, (name, job) = waiting.pop(0)
            read, write = os.pipe()
            sys.stdout.flush()
            child = os.fork()
            if not child:
                os.close(read)
                try:
                    text = 'ok ' + str(job() or '')
                except BaseException as error:          # noqa: BLE001 - reported by the parent
                    text = 'FAILED %s: %s' % (type(error).__name__, error)
                with os.fdopen(write, 'w') as stream:
                    stream.write(text)
                    stream.flush()
                os._exit(0)
            os.close(write)
            active[index] = (name, read, child)
        index = min(active)
        name, read, child = active.pop(index)
        with os.fdopen(read) as stream:
            done[index] = (name, stream.read() or 'FAILED: no result')
        os.waitpid(child, 0)
    return [done[index] for index in sorted(done)]
