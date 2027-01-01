"""Check the start-up image check in the machine model.

    python3 integrity_test.py openfyt.bin [ORIGINAL.hex ORIGINAL_Stm32ud.bin] [--quick]

openfyt.elf and the object files of the same build must lie next to openfyt.bin. Without
original files the bootloader is a stand-in: it starts the application unless the boot
flag asks it to wait. Nothing here says how a physical chip behaves.
"""
import collections
import random
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

from elftools.elf.elffile import ELFFile
from unicorn import UC_HOOK_CODE, UC_HOOK_MEM_READ, UcError
from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_MSP, UC_ARM_REG_PC, UC_ARM_REG_R0

from rig import APP, FLASH, Fault, Machine, forked, installed, read_hex, ready
from machine import REMAP, RETURN
import build
import control
from update import Updater, UpdateError, blocks_of

BIN = Path(sys.argv[1])
IMAGE = BIN.read_bytes()
PATHS = [a for a in sys.argv[2:] if a != '--quick']         # --quick leaves out the bit-flip sweeps.
ORIGINAL = read_hex(PATHS[0]) if PATHS else None
STOCK_FILE = Path(PATHS[1]).read_bytes() if PATHS else None
BASE, FLAG = FLASH + APP, 0x1E00
MAGIC_AT, LENGTH_AT, CRC_AT = 0x304, 0x308, 0x30C
STUB = FLASH + 8                                  # The stand-in bootloader's idle loop.


def symbol(name, elf=None):
    with open(elf or BIN.with_name('openfyt.elf'), 'rb') as stream:
        found = ELFFile(stream).get_section_by_name('.symtab').get_symbol_by_name(name)
        return found[0]['st_value'] & ~1, found[0]['st_size']


def word(data, at):
    return struct.unpack_from('<I', data, at)[0]


class Chip(Machine):
    """A fault goes to the vector table in force, as it would on the chip."""
    locked = False

    def reset(self, cause):
        super().reset(cause)
        self.locked = False

    def _watchdog_limit(self):
        """A damaged program writes anything, so keep the registers to their real widths."""
        prescale = min(self.regs.get(0x40003004, 0) & 7, 6)
        return ((self.regs.get(0x40003008, 0xFFF) & 0xFFF) + 1) * (4 << prescale) * 1000.0 / self.lsi

    def step(self):
        if self.locked:                           # Only the watchdog is left.
            self.now += 1.0 / self.slices
            if self.watchdog is not None:
                self.watchdog += 1.0 / self.slices
                if self.watchdog > self._watchdog_limit():
                    self.reset('watchdog')
            return
        try:
            super().step()
        except UcError:                           # The exception could not even be stacked: lockup.
            self.failure, self.locked = None, True
            self.pc = STUB
        except Fault:
            self.failure = None
            table = self.regs.get(REMAP, 0)
            table = table & 0x7FFFFFFF if table >> 31 else FLASH
            vector = word(self.flash.raw, table % 0x10000 + 12)
            if vector & 1:
                self.pc = vector & ~1
            else:
                self.locked = True


class Standin(Chip):
    """The application behind a minimal stand-in bootloader."""

    def __init__(self, image, **options):
        flash = bytearray(b'\xff' * 0x10000)
        flash[:10] = struct.pack('<II', 0x20002000, STUB | 1) + b'\xfe\xe7'
        flash[APP:APP + len(image)] = image
        super().__init__(bytes(flash), **options)

    def reset(self, cause):
        super().reset(cause)
        if word(self.flash.raw, FLAG) != 1:
            stack, entry = struct.unpack_from('<II', self.flash.raw, APP)
            self.uc.reg_write(UC_ARM_REG_MSP, stack)
            self.pc = entry & ~1
            # As the original bootloader does: the application's vectors are in force at its entry.
            self.regs[REMAP] = 0x80000000 | BASE

    def waiting(self):
        return not self.locked and word(self.flash.raw, FLAG) == 1 and self.pc < BASE


def outcome(image, limit=8000):
    """'bootloader', 'runs' (the outputs get driven) or 'stuck'."""
    # A watchdog ten times as fast only shortens the wait: the check needs under 0.1 s.
    m = Standin(image, slices=1, lsi=300000)
    while m.now < limit:
        m.step()
        if m.waiting():
            return 'bootloader'
        if m.pc >= BASE and m.driven('B', 14):
            return 'runs'
        # Nothing left that could restart it.
        quiet = m.now - m.resets[-1][0]
        if quiet > 1500 or m.watchdog is None and quiet > 500:
            break
    return 'stuck'


def flipped(at, bit, image=IMAGE):
    out = bytearray(image)
    out[at] ^= 1 << bit
    return bytes(out)


def classify(flips, parts=48):
    """Outcome of each (offset, bit), in parallel."""
    def job(chunk):
        return lambda: ','.join(outcome(flipped(at, bit))[0] for at, bit in chunk)
    chunks = [flips[i::parts] for i in range(parts)]
    result = {}
    for index, (_, text) in enumerate(forked([(str(i), job(c)) for i, c in enumerate(chunks)])):
        assert text.startswith('ok '), text
        for flip, letter in zip(chunks[index], text[3:].split(',')):
            result[flip] = {'b': 'bootloader', 'r': 'runs', 's': 'stuck'}[letter]
    return result


def in_check(address):
    """True inside the functions that walk the image."""
    with open(BIN.with_name('openfyt.elf'), 'rb') as stream:
        table = ELFFile(stream).get_section_by_name('.symtab')
        # GCC adds a suffix to a function that it has specialized, such as over.isra.0.
        spans = [(s['st_value'] & ~1, s['st_size']) for s in table.iter_symbols()
                 if s['st_info']['type'] == 'STT_FUNC' and s.name.split('.')[0] in ('image_valid', 'over')]
    return any(start <= address < start + size for start, size in spans)


def recovery_bytes():
    """Bytes of the application that a failing start executes or reads, other than as data to check.
    The copy of initialized variables is left out: reading it wrong cannot stop anything."""
    copied = symbol('_load')[0] - BASE
    m = Standin(flipped(len(IMAGE) - 1, 0), slices=1)
    used = set(range(8))                          # Stack and entry words, read by the bootloader.
    walker = {}

    def code(uc, address, length, data):
        used.update(range(address - BASE, address - BASE + length))

    def read(uc, access, address, length, value, data):
        pc = uc.reg_read(UC_ARM_REG_PC)
        if pc not in walker:
            walker[pc] = in_check(pc)
        if not walker[pc] and address - BASE < copied:
            used.update(range(address - BASE, address - BASE + length))

    m.uc.hook_add(UC_HOOK_CODE, code, begin=BASE, end=BASE + len(IMAGE) - 1)
    m.uc.hook_add(UC_HOOK_MEM_READ, read, begin=BASE, end=BASE + len(IMAGE) - 1)
    while not m.waiting():
        m.step()
        assert m.now < 5000, 'a damaged image never reached the bootloader'
    return used


def call(m, address):
    """Run one function of the image alone. Returns (result, instructions)."""
    count = [0]

    def tally(*_):
        count[0] += 1

    hook = m.uc.hook_add(UC_HOOK_CODE, tally)
    m.uc.reg_write(UC_ARM_REG_MSP, 0x20001F00)
    m.uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
    end = m._run(address, RETURN, 0)
    m.uc.hook_del(hook)
    assert end == RETURN
    return m.uc.reg_read(UC_ARM_REG_R0), count[0]


def valid(image):
    return call(Standin(image), symbol('image_valid')[0])


def checks(m):
    """Count the times the check is entered."""
    start, count = symbol('image_valid')[0], [0]

    def seen(*_):
        count[0] += 1

    m.uc.hook_add(UC_HOOK_CODE, seen, begin=start, end=start + 1)
    return count


def bad_reads(m, at, times):
    """The word at this offset reads wrong during the first few checks, then right again."""
    start, left = symbol('image_valid')[0], [times]

    def entered(*_):
        m.flash[APP + at] = bytes([IMAGE[at] ^ (1 if left[0] else 0)])
        left[0] = max(0, left[0] - 1)

    m.uc.hook_add(UC_HOOK_CODE, entered, begin=start, end=start + 1)
    return left


def full_size():
    return build.seal(IMAGE + random.Random(1).randbytes(0xC800 - len(IMAGE)))


# -- Tests ----------------------------------------------------------------
def header():
    assert IMAGE[0x300:0x304] == b'\xf1\xf2\xf3\xf4', 'the bootloader mark moved'
    assert IMAGE[MAGIC_AT:MAGIC_AT + 4] == b'OFCK'
    assert word(IMAGE, LENGTH_AT) == len(IMAGE) and not len(IMAGE) % 4
    assert word(IMAGE, CRC_AT) == zlib.crc32(IMAGE[:CRC_AT] + IMAGE[CRC_AT + 4:])
    assert symbol('image_check')[0] == BASE + MAGIC_AT
    assert BIN.with_name('Stm32ud.bin').read_bytes() == IMAGE + bytes([~sum(IMAGE) & 0xFF])


def builds_and_ids():
    with tempfile.TemporaryDirectory(dir=BIN.parent) as scratch:
        same = build.build(Path(scratch) / 'same')
        other = build.build(Path(scratch) / 'other', ['VERSION_TEXT="OpenFYT test NOR_53_L7870_N32"'])
        assert same == IMAGE, 'the same source gave different bytes'
        assert word(other, CRC_AT) != word(IMAGE, CRC_AT), 'two builds share an id'
        # Linked in on purpose, in case nothing in this image calls it.
        elf = Path(scratch) / 'id.elf'
        subprocess.run([build.linker(), '-T', build.APP / 'memory.ld', '--nmagic', '--gc-sections', '-u', 'image_id',
                        *sorted((Path(scratch) / 'same').glob('*.o')), '-o', elf], check=True)
        linked = build.seal(build.flatten(elf))
        assert call(Standin(linked), symbol('image_id', elf)[0])[0] == word(linked, CRC_AT)


def good_boots():
    m = ready(Standin(IMAGE, uart_rate=11.5, tim6_per_slice=8))
    assert m.pc >= BASE and m.driven('B', 14) and word(m.flash.raw, FLAG) != 1
    assert len(m.resets) == 1
    assert valid(IMAGE)[0] == 1
    m = Standin(IMAGE)
    count = checks(m)
    m.run(3000)
    assert count[0] == 1 and m.driven('B', 14), 'a good image pays for %d checks' % count[0]


def one_bad_read():
    """A read that fails once or twice must not take a good image out of service."""
    for at in (0x240, LENGTH_AT, len(IMAGE) - 8):
        for times in (1, 2):
            m = Standin(IMAGE)
            count, left = checks(m), bad_reads(m, at, times)
            m.run(3000)
            assert not left[0] and count[0] == times + 1, (at, times, count[0])
            assert m.pc >= BASE and m.driven('B', 14) and word(m.flash.raw, FLAG) != 1, (at, times)
            assert len(m.resets) == 1 and not [e for e in m.log if e[1] in ('erase', 'program')], (at, times)


def lasting_failure():
    """Three failures hand over, without a watchdog reset and within a bounded time."""
    lines = []
    for name, image in (('built', IMAGE), ('50 KB', full_size())):
        for lsi in (30000, 60000):
            m = Standin(flipped(0x240, 0, image), lsi=lsi)
            count = checks(m)
            while not m.waiting():
                m.step()
                assert m.now < 2000, 'never handed over'
            assert count[0] == 3 and len(m.resets) == 1 and not m.driven('B', 14), (name, count[0], m.resets)
        lines.append('%s: handed over %.0f ms after entry in the model' % (name, m.now))
    return '; '.join(lines)


def clock_and_deadlines():
    """Wait states before the fast clock, and deadlines that do not move with the size of the image."""
    class Traced(Standin):
        def _write(self, uc, offset, size, value, base):
            if base + offset in (0x40022000, 0x40021004):
                self.writes.append((base + offset, value))
            super()._write(uc, offset, size, value, base)

    Traced.writes = []
    Traced(IMAGE).run(100)
    fast = next(i for i, (a, v) in enumerate(Traced.writes) if a == 0x40021004 and v & 3 == 2)
    assert [v & 7 for a, v in Traced.writes[:fast] if a == 0x40022000][-1] == 2, Traced.writes
    powered = []
    for image in (IMAGE, full_size()):
        m = Standin(image)
        while not (m.driven('B', 3) and m.pin('B', 3)):
            m.step()
            assert m.now < 3000
        powered.append(m.now)
    assert abs(powered[0] - powered[1]) < 5, powered
    return 'host powered %.0f and %.0f ms after entry' % tuple(powered)


def damaged_entry_word():
    """A fault before the check is reached ends in the bootloader after eight tries."""
    for at, bit in ((4, 0), (4, 6), (5, 0), (6, 3)):
        assert outcome(flipped(at, bit)) == 'bootloader', (at, bit)


def cost_and_watchdog():
    lines = []
    for name, image in (('built', IMAGE), ('50 KB', full_size())):
        result, instructions = valid(image)
        assert result == 1
        for lsi in (30000, 60000):                # Nominal, and a fast watchdog clock.
            m = Standin(image, lsi=lsi)
            m.run(3000)
            assert len(m.resets) == 1 and m.driven('B', 14), (name, lsi, m.resets)
        m = Standin(image)
        while not m.driven('B', 14):
            m.step()
        lines.append('%s: %d bytes, %d instructions in the check, outputs first driven at %.1f ms in the model'
                     % (name, len(image), instructions, m.now))
    return '; '.join(lines)


def lengths_and_truncation():
    for length in (0, 4, 0x30C, len(IMAGE) - 4, len(IMAGE) + 4, len(IMAGE) + 2, 0xC800, 0xC804,
                   0xFFFFFFFC, 0xFFFFFFFF):
        stale = bytearray(IMAGE)
        struct.pack_into('<I', stale, LENGTH_AT, length)
        m = Standin(bytes(stale))
        beyond = []
        m.uc.hook_add(UC_HOOK_MEM_READ, lambda uc, a, address, *_: beyond.append(address),
                      begin=BASE + 0xC800, end=FLASH + 0xFFFF)
        assert call(m, symbol('image_valid')[0])[0] == 0, length
        assert not beyond, 'read behind the application region with length %#x' % length
        assert outcome(bytes(stale)) == 'bootloader', length
    # A lost tail, anywhere behind the code that notices it.
    front = max(recovery_bytes()) + 4 & ~3
    assert front < len(IMAGE) // 2, front
    for keep in [*range(front, len(IMAGE), 512), len(IMAGE) - 4]:
        assert outcome(IMAGE[:keep]) == 'bootloader', 'truncated at %d' % keep
    # The CRC of another build.
    assert outcome(IMAGE[:CRC_AT] + b'\0\0\0\0' + IMAGE[CRC_AT + 4:]) == 'bootloader'
    return 'a tail lost from byte %d of %d on is always caught' % (front, len(IMAGE))


def stays_and_recovers():
    m = Standin(flipped(len(IMAGE) // 2, 3))
    for _ in range(4):
        m.run(1000)
        assert m.waiting() and not m.driven('B', 14)
        m.power_on()
    m.flash[APP:APP + len(IMAGE)] = IMAGE         # What an installation leaves behind.
    m.flash[FLAG:FLAG + 4] = b'\x04\0\0\0'
    m.power_on()
    m.run(3000)
    assert m.pc >= BASE and m.driven('B', 14)


def host_checks():
    def wrap(image):
        return build.wrap(bytes(image))

    def refused(file):
        try:
            blocks_of(file)
        except UpdateError as error:
            return str(error)
        return ''

    assert not refused(wrap(IMAGE))
    swapped = bytearray(IMAGE)                    # Same byte sum, so the checksum cannot see it.
    at = next(i for i in range(0x400, len(IMAGE) - 1) if IMAGE[i] != IMAGE[i + 1])
    swapped[at:at + 2] = swapped[at + 1], swapped[at]
    bad = {'swapped bytes': swapped, 'flipped bit': flipped(0x1000, 2), 'truncated': IMAGE[:-512],
           'extended': IMAGE + bytes(4), 'magic damaged': flipped(MAGIC_AT, 0),
           'version damaged': flipped(0x280, 0), 'crc damaged': flipped(CRC_AT, 7)}
    for name, image in bad.items():
        assert 'damaged' in refused(wrap(image)), name
    # A file without the fields, as the original's update file has none.
    plain = bytearray(IMAGE)
    plain[0x280:0x300] = b'other'.ljust(128, b'\0')
    plain[MAGIC_AT:CRC_AT + 4] = bytes(12)
    assert not refused(wrap(plain))
    assert refused(wrap(plain)[:-1] + bytes([wrap(plain)[-1] ^ 1])) == 'checksum mismatch'
    at_limit = plain.ljust(0xC800, b'\xff')
    assert not refused(wrap(at_limit)), 'exactly 0xC800 was refused'
    for length in (0xC801, 0xD000):
        too_large = plain.ljust(length, b'\xff')
        assert 'fit' in refused(wrap(too_large)), 'non-OpenFYT %#x-byte image was accepted' % length
    if STOCK_FILE:
        assert not refused(STOCK_FILE), 'original update file refused'
    with tempfile.TemporaryDirectory(dir=BIN.parent) as scratch:
        damaged, fine = Path(scratch) / 'damaged.bin', Path(scratch) / 'fine.bin'
        damaged.write_bytes(wrap(swapped))
        fine.write_bytes(wrap(IMAGE))
        for new, old in ((damaged, fine), (fine, damaged)):
            code = subprocess.run([sys.executable, control.__file__, '/nonexistent', 'install', new,
                                   '--original', old], capture_output=True, text=True)
            assert code.returncode == 2 and 'damaged' in code.stderr, code.stderr


def through_original_bootloader():
    """Install, damage, recover and restore with the original's bootloader."""
    good = build.wrap(IMAGE)

    def drive(m, updater):
        end = m.now + 60000
        while updater.state not in ('done', 'failed') and m.now < end:
            m.run(5)
            data, m.sent = bytes(m.sent), bytearray()
            reply = updater.feed(data)
            if reply:
                m.host(reply)
        assert updater.state == 'done', (updater.state, updater.error)
        m.run(3000)

    def install(m, file, ask):
        updater = Updater(file)
        m.sent.clear()
        if ask:
            m.host(updater.start())
        drive(m, updater)

    def works(m):
        assert m.pc >= BASE
        m.send(1, 0xAA, 0x60)
        m.run(300)
        assert b'\x01\x00\x89\x60' in m.take()

    def dead(m, label):
        for _ in range(3):
            m.power_on()
            seen = len(m.resets)
            m.run(2500)
            assert m.pc < BASE and m.pin('B', 14) and m.pin('B', 3), label
            assert len(m.resets) == seen, (label, m.resets[seen:])

    m = ready(Machine(ORIGINAL, uart_rate=11.5, tim6_per_slice=8))
    looked = collections.defaultdict(set)         # Bootloader instruction: application addresses it read.
    hook = m.uc.hook_add(UC_HOOK_MEM_READ, lambda uc, a, address, *_: looked[uc.reg_read(UC_ARM_REG_PC)].add(
        address) if uc.reg_read(UC_ARM_REG_PC) < BASE else None, begin=BASE, end=BASE + build.APP_LIMIT - 1)
    install(m, good, True)
    works(m)
    m.uc.hook_del(hook)
    for pc, addresses in looked.items():          # Only as part of reading back everything it wrote.
        if addresses & set(range(BASE + MAGIC_AT, BASE + CRC_AT + 4)):
            assert set(range(BASE, BASE + len(IMAGE), 4)) <= addresses, 'the bootloader picks out the check fields'
    flash = bytearray(m.flash.raw)
    at = next(i for i in range(APP + len(IMAGE) // 2, APP + len(IMAGE)) if flash[i])
    flash[at] &= flash[at] - 1                    # A bit that was lost.
    m = Machine(bytes(flash), uart_rate=11.5, tim6_per_slice=8)
    dead(m, 'damaged flash')
    resets = len(m.resets)
    install(m, good, False)
    works(m)
    assert not [r for r in m.resets[resets:] if r[1] == 'watchdog'], 'watchdog during recovery'
    # A damaged file that the unit's own updater would send: the host check is bypassed here.
    broken = flipped(0x1000, 1)
    updater = Updater(good)
    updater.blocks = [broken[i:i + 256].ljust(256, b'\xff') for i in range(0, len(broken), 256)]
    m.sent.clear()
    m.host(updater.start())
    drive(m, updater)
    dead(m, 'damaged file installed')
    install(m, STOCK_FILE, False)
    works(m)
    assert m.flash.raw[APP:APP + len(STOCK_FILE) - 1] == STOCK_FILE[:-1]
    install(m, good, True)
    works(m)
    # Each damaged bit of the stack and entry words, under the original bootloader.
    seen = collections.defaultdict(list)
    for at in range(8):
        for bit in range(8):
            k = Chip(installed(ORIGINAL, flipped(at, bit)), uart_rate=11.5, tim6_per_slice=8, lsi=300000)
            # A bootloader that refuses the image busy-waits, which is slow to model, so stop early.
            while k.now < 4000 and len(k.resets) < 30 and not (k.now >= 1500 and len(k.resets) == 1 and k.pc < BASE):
                k.run(20)
            refused = k.pc < BASE and len(k.resets) < 30 and k.pin('B', 14) and k.pin('B', 3) and not k.locked
            seen['waits for an update' if refused else 'stuck'].append((at, bit))
            if refused and (at, bit) in ((0, 0), (4, 1), (4, 0), (5, 0)):
                k.lsi = 30000
                install(k, good, False)
                works(k)
    counts = {key: len(value) for key, value in seen.items()}
    return 'stack and entry word bit flips %s%s' % (counts, ''.join(' stuck: %d.%d' % f for f in seen['stuck']))


def every_region_flips():
    """One bit in every word, and every bit of the vector table, information block and check fields."""
    flips = {(at + at // 4 % 4, at // 4 * 3 % 8) for at in range(0, len(IMAGE), 4)}
    for first, last in ((0, 0xC0), (0x200, 0x310), (len(IMAGE) - 16, len(IMAGE))):
        flips |= {(at, bit) for at in range(first, last) for bit in range(8)}
    core = recovery_bytes()
    results = classify(sorted(flips))
    other = {flip: r for flip, r in results.items() if r != 'bootloader'}
    escaped = {flip: r for flip, r in other.items() if flip[0] not in core}
    assert not escaped, sorted(escaped.items())[:12]
    return '%d flips, %d not in the bootloader, all in code needed before or for recovery: %s' % (
        len(results), len(other), dict(collections.Counter(other.values())))


def recovery_code_flips():
    """Every bit of what detection and recovery depend on. Reports what cannot be caught."""
    core = recovery_bytes() | {at for at in range(0, symbol('_load')[0] - BASE, 2) if in_check(BASE + at)}
    core |= {at + 1 for at in core if in_check(BASE + at)}
    results = classify([(at, bit) for at in sorted(core) for bit in range(8)])
    total = collections.Counter(results.values())
    with open(BIN.with_name('openfyt.elf'), 'rb') as stream:
        names = sorted((s['st_value'] & ~1, s.name)
                       for s in ELFFile(stream).get_section_by_name('.symtab').iter_symbols()
                       if s['st_info']['type'] == 'STT_FUNC' or s.name == 'reset_handler')
    where = collections.defaultdict(collections.Counter)
    for (at, _), result in results.items():
        if result != 'bootloader':
            name = 'vectors' if at < 0xC0 else [n for a, n in names if a <= BASE + at][-1]
            where[name][result] += 1
    assert total['bootloader'] > 0.5 * len(results), total
    return '%d bytes, %d flips %s; not in the bootloader by place: %s' % (
        len(core), len(results), dict(total), {k: dict(v) for k, v in sorted(where.items())})


tests = [header, builds_and_ids, good_boots, one_bad_read, lasting_failure, clock_and_deadlines, cost_and_watchdog,
         lengths_and_truncation, damaged_entry_word, stays_and_recovers, host_checks]
if ORIGINAL:
    tests.append(through_original_bootloader)
failures = 0
for name, text in forked([(t.__name__, t) for t in tests], limit=4):
    failures += not text.startswith('ok')
    print(name + ': ' + text, flush=True)
sweeps = [] if '--quick' in sys.argv else [every_region_flips, recovery_code_flips]
for test in sweeps:                                          # These use every core themselves.
    try:
        print('%s: ok %s' % (test.__name__, test()), flush=True)
    except Exception as error:                              # noqa: BLE001 - reported here
        failures += 1
        print('%s: FAILED %s: %s' % (test.__name__, type(error).__name__, str(error)[:600]))
raise SystemExit(bool(failures))
