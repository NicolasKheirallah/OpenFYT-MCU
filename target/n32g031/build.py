"""Build the replacement application and its update file. Flashes nothing.

Outputs openfyt.elf, openfyt.bin (application bytes from 0x08002000) and
Stm32ud.bin (the same bytes plus the checksum byte the resident updater expects).
"""
import argparse
import os
import shutil
import struct
import subprocess
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
APP = HERE / 'app'
RUNTIME = HERE.parents[1] / 'prototype' / 'runtime'
BASE, LIMIT = 0x08002000, 0x0800E000
MAGIC, CHECK_AT, CHECK_END = b'OFCK', 0x304, 0x310     # image_check in app/image.c.


def linker():
    if os.environ.get('OPENFYT_LD'):
        return os.environ['OPENFYT_LD']
    if shutil.which('ld.lld'):
        return 'ld.lld'
    sdk = Path(os.environ.get('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
    options = sorted(sdk.glob('ndk/*/toolchains/llvm/prebuilt/*/bin/ld.lld'))
    if options:
        return str(options[-1])
    raise SystemExit('Install ld.lld or set OPENFYT_LD')


def flatten(elf):
    """Return the loadable bytes of an ELF file as one block starting at BASE."""
    data = elf.read_bytes()
    offset, count = struct.unpack_from('<I', data, 28)[0], struct.unpack_from('<H', data, 44)[0]
    image = bytearray()
    for index in range(count):
        kind, start, _, address, size = struct.unpack_from('<5I', data, offset + index * 32)
        if kind != 1 or not size:
            continue
        if not BASE <= address or address + size > LIMIT:
            raise SystemExit('segment outside the application region: %#x' % address)
        end = address - BASE + size
        image.extend(b'\xff' * (end - len(image)))
        image[address - BASE:end] = data[start:start + size]
    return bytes(image)


def crc_of(image):
    """CRC-32 of everything but the word that stores it."""
    return zlib.crc32(image[:CHECK_END - 4] + image[CHECK_END:])


def seal(image):
    """Store magic, length and CRC for the check at start-up."""
    if len(image) < CHECK_END:
        raise ValueError('image shorter than check header')
    image = bytearray(image.ljust(len(image) + 3 & ~3, b'\xff'))
    image[CHECK_AT:CHECK_AT + 8] = MAGIC + len(image).to_bytes(4, 'little')
    image[CHECK_END - 4:CHECK_END] = crc_of(image).to_bytes(4, 'little')
    return bytes(image)


def wrap(image):
    return image + bytes([~sum(image) & 0xFF])


def build(out, define=()):
    out.mkdir(parents=True, exist_ok=True)
    objects = []
    for source in [APP / 'start.S', *(APP / (n + '.c') for n in ('board', 'core', 'audio', 'store', 'image', 'integrity', 'trial', 'import', 'lib')),
                   RUNTIME / 'crc.c']:
        target = out / (source.stem + '.o')
        flags = [] if source.suffix == '.S' else [
            '-std=c17', '-Wall', '-Wextra', '-Werror', '-Wshadow', '-ffreestanding', '-fno-builtin', '-Oz',
            '-ffunction-sections', '-fdata-sections', *('-D' + item for item in define)]
        subprocess.run([os.environ.get('OPENFYT_CLANG', 'clang'), '--target=arm-none-eabi',
                        '-mcpu=cortex-m0', '-mthumb', *flags, '-I', APP, '-I', RUNTIME,
                        '-c', source, '-o', target], check=True)
        objects.append(target)
    elf = out / 'openfyt.elf'
    subprocess.run([linker(), '-T', APP / 'memory.ld', '--nmagic', '--gc-sections', '--fatal-warnings',
                    '--no-undefined', '-Map=' + str(out / 'openfyt.map'), *objects, '-o', elf],
                   check=True)
    image = seal(flatten(elf))
    if len(image) > 0xC000:
        raise SystemExit('application exceeds 48 KiB budget (%d bytes)' % len(image))
    (out / 'openfyt.bin').write_bytes(image)
    (out / 'Stm32ud.bin').write_bytes(wrap(image))
    return image


def variant_defines(variant='NOR', e60=False, custom_version=None):
    """Build C preprocessor defines for a given FYT MCU branch (NOR, SHTU, YIN, AYI, ...)."""
    branch = variant.upper()
    if not branch or len(branch) > 16 or not all(c.isalnum() or c == '_' for c in branch):
        raise ValueError('variant must be 1 to 16 alphanumeric/underscore characters')
    fam_tag = '*' if branch == 'NOR' else branch
    family = 'N32G031.Page0_5K.Flash64K.FYT.%s.*' % fam_tag
    if custom_version is not None:
        version = custom_version
    else:
        suffix = '_E60' if e60 else ''
        version = '2026.12.26 00:00:00 %s_53_L7870_N32P48F64_3G%s_V:0.4_OpenFYT' % (branch, suffix)
    return ('IMAGE_FAMILY="%s"' % family, 'VERSION_TEXT="%s"' % version)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out', type=Path)
    parser.add_argument('--variant', default='NOR', help='FYT MCU branch: NOR (default), SHTU, YIN, AYI, or custom')
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--e60', action='store_true', help='include E60 (360-camera) tag in VERSION_TEXT')
    group.add_argument('--version', help='custom VERSION_TEXT string (printable ASCII, < 128 bytes)')
    args = parser.parse_args()
    if args.version is not None:
        if not args.version or len(args.version.encode('ascii', 'replace')) >= 128:
            parser.error('--version must be 1 to 127 ASCII characters')
        if any(ord(ch) < 32 or ord(ch) > 126 or ch in '"\\' for ch in args.version):
            parser.error('--version must contain printable ASCII without quotes or backslashes')
    try:
        defines = variant_defines(args.variant, e60=args.e60, custom_version=args.version)
    except ValueError as err:
        parser.error(str(err))
    print('%d bytes of application' % len(build(args.out, define=defines)))
