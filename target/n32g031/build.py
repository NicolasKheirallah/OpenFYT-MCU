"""Build the replacement application and its update file. Flashes nothing.

Outputs openfyt.elf, openfyt.bin (application bytes from 0x08002000) and
Stm32ud.bin (the same bytes plus the checksum byte the resident updater expects).
--platform L6315 (UIS7862, TS10) also writes mcuall6315.bin, the file its updater looks for first.
"""
import argparse
import os
import shutil
import struct
import subprocess
import sys
import time
import zlib
from pathlib import Path

import presets

HERE = Path(__file__).resolve().parent
APP = HERE / 'app'
RUNTIME = HERE.parents[1] / 'prototype' / 'runtime'
BASE, LIMIT = 0x08002000, 0x0800E000
COMPILERS = 'clang', 'gcc'
CPU = '-mcpu=cortex-m0', '-mthumb'
BUDGET = 47 * 1024     # The default --max-size. The last 1 KiB is for fixes: raise this only on purpose.
FEATURES = 'power', 'can', 'macros', 'audio-log'     # What --without can leave out. See app/parts.h.
RELEASE = '0.6.1'        # The version number in every image. The date before it tells builds apart.
# The head units this builds for, and what their original version text has after the controller.
PLATFORMS = {'L7870': '_3G', 'L6315': ''}
CONTAINER = 'mcuall6315.bin'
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


def default_compiler():
    """The tests that build images themselves also follow OPENFYT_COMPILER."""
    compiler = os.environ.get('OPENFYT_COMPILER') or 'clang'
    if compiler not in COMPILERS:
        raise SystemExit('OPENFYT_COMPILER must be clang or gcc')
    return compiler


def toolchain(compiler):
    """Return the compiler command, its optimization level, its own C flags and its libraries."""
    if compiler == 'clang':
        # These only save flash, about 1.4 KB. What follows -mllvm is internal to Clang and can change
        # with its version: measure again after an upgrade.
        smaller = ['-fno-jump-tables']
        for option in ('-inline-threshold=-10', '-disable-lsr', '-consthoist-gep', '-split-spill-mode=size',
                       '-join-globalcopies', '-disable-machine-licm', '-sink-common-insts'):
            smaller += ['-mllvm', option]
        return [os.environ.get('OPENFYT_CLANG', 'clang'), '--target=arm-none-eabi', *CPU], '-Oz', smaller, []
    command = [os.environ.get('OPENFYT_GCC', 'arm-none-eabi-gcc'), *CPU]
    if not shutil.which(command[0]):
        raise SystemExit('Install arm-none-eabi-gcc or set OPENFYT_GCC')
    # GCC takes switch tables and similar helpers from libgcc.
    library = subprocess.run([*command, '-print-libgcc-file-name'], check=True, capture_output=True,
                             text=True).stdout.strip()
    # Without this flag GCC may turn the loop inside memcpy in lib.c into a call to memcpy.
    # The others only save flash, about 2 KB. They were picked for GCC 13, which CI uses and which needs
    # the most room: measure again there after an upgrade.
    return command, '-Os', ['-fno-lto', '-fno-tree-loop-distribute-patterns', '-fno-inline-functions-called-once',
                            '-fipa-pta', '-fno-jump-tables', '-fno-if-conversion',
                            '-fno-partial-inlining', '-fno-ipa-cp', '-fno-move-loop-invariants',
                            '-fno-tree-dominator-opts', '-fno-reorder-blocks', '-fno-tree-loop-optimize',
                            '-fno-tree-ccp', '-fno-code-hoisting', '-fno-tree-tail-merge', '-fno-schedule-insns2',
                            '-fno-tree-slsr', '-fno-tree-loop-im', '--param=max-crossjump-edges=1000',
                            '--param=max-completely-peeled-insns=0'], [library]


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


def container(update):
    """Pack an update file into mcuall6315.bin, which can hold one image for each controller type.

    The updater looks for the listed names in the version text of the running controller. Only N32 is
    listed, so it refuses a board with the GD32E230 instead of trying this image there.
    """
    head = bytearray(0x1000)
    head[0:4] = (len(update) - 1).to_bytes(4, 'little')     # Without the checksum byte.
    head[0x100:0x103] = b'NEW'
    head[0x110] = 1                                         # Names that follow, 16 bytes each.
    head[0x120:0x123] = b'N32'
    return bytes(head) + update


def source_time():
    """When the firmware sources last changed, in seconds since 1970.

    That is the commit that last touched them, so every build of a commit has the same date. With
    uncommitted changes or without git it is the newest file. SOURCE_DATE_EPOCH overrides both.
    """
    if os.environ.get('SOURCE_DATE_EPOCH'):
        return int(os.environ['SOURCE_DATE_EPOCH'])
    sources = [APP, HERE / 'build.py', RUNTIME / 'crc.c', RUNTIME / 'crc.h']

    def git(*args):
        return subprocess.run(['git', '-C', HERE, *args, '--', *sources], check=True, capture_output=True, text=True).stdout.strip()
    try:
        if not git('status', '--porcelain'):
            return int(git('log', '-1', '--format=%ct'))
    except (OSError, subprocess.CalledProcessError, ValueError):
        pass
    return int(max(p.stat().st_mtime for s in sources for p in (s.iterdir() if s.is_dir() else [s])))


def version_text(branch='NOR', e60=False, platform='L7870'):
    """The text that the bootloader, Android and the companion read. Keep its length and its tags."""
    date = time.strftime('%Y.%m.%d %H:%M:%S', time.gmtime(source_time()))
    return '%s %s_53_%s_N32P48F64%s%s_V:%s_OpenFYT' % (date, branch, platform, PLATFORMS[platform],
                                                       '_E60' if e60 else '', RELEASE)


def without(names):
    """Preprocessor defines that leave optional parts out. 'all' stands for every one."""
    chosen = {name.strip() for name in names if name.strip()}
    if 'all' in chosen:
        chosen = chosen - {'all'} | set(FEATURES)
    unknown = sorted(chosen - set(FEATURES))
    if unknown:
        raise ValueError('unknown feature %s: choose from %s or all' % (', '.join(unknown), ', '.join(FEATURES)))
    return tuple('FEATURE_%s=0' % name.upper().replace('-', '_') for name in FEATURES if name in chosen)


def build(out, define=(), compiler=None, max_size=BUDGET):
    """Build into out and return the application. Writes no image when it is larger than max_size."""
    for name in 'openfyt.bin', 'Stm32ud.bin', CONTAINER:
        (out / name).unlink(missing_ok=True)     # A failed build must not leave an older image behind.
    out.mkdir(parents=True, exist_ok=True)
    if not any(item.startswith('VERSION_TEXT=') for item in define):
        define = (*define, 'VERSION_TEXT="%s"' % version_text())
    compiler = compiler or default_compiler()
    command, level, extra, libraries = toolchain(compiler)
    objects = []
    for source in [APP / 'start.S', *(APP / (n + '.c') for n in ('board', 'core', 'audio', 'power_mgr', 'store', 'image', 'integrity', 'trial', 'import', 'preset', 'lib')),
                   RUNTIME / 'crc.c']:
        target = out / (source.stem + '.o')
        flags = [] if source.suffix == '.S' else [
            '-std=c17', '-Wall', '-Wextra', '-Werror', '-Wshadow', '-ffreestanding', '-fno-builtin', '-fshort-enums', level, *extra,
            '-ffunction-sections', '-fdata-sections', *('-D' + item for item in define)]
        if compiler == 'clang' and source.stem == 'core':
            flags.append('-fno-jump-tables')  # Smaller dispatch for the sparse command codes on Cortex-M0.
        if compiler == 'gcc' and source.stem == 'image':
            flags.append('-fno-toplevel-reorder')     # The bootloader expects its fields in source order.
        subprocess.run([*command, *flags, '-I', APP, '-I', RUNTIME, '-c', source, '-o', target], check=True)
        objects.append(target)
    elf = out / 'openfyt.elf'
    subprocess.run([linker(), '-T', APP / 'memory.ld', '--nmagic', '--gc-sections', '--fatal-warnings',
                    '--no-undefined', '-Map=' + str(out / 'openfyt.map'), *objects, *libraries, '-o', elf],
                   check=True)
    image = seal(flatten(elf))
    if len(image) > max_size:
        raise SystemExit('application is %d bytes, %d over the limit of %d (flash region: %d). '
                         'Make it smaller or leave a feature out with --without.'
                         % (len(image), len(image) - max_size, max_size, LIMIT - BASE))
    (out / 'openfyt.bin').write_bytes(image)
    (out / 'Stm32ud.bin').write_bytes(wrap(image))
    if 'PLATFORM_L6315=1' in define:
        (out / CONTAINER).write_bytes(container(wrap(image)))
    return image


def variant_defines(variant='NOR', e60=False, custom_version=None, platform='L7870'):
    """Build C preprocessor defines for a given FYT MCU branch (NOR, SHTU, YIN, AYI, ...) and platform."""
    if platform not in PLATFORMS:
        raise ValueError('platform must be one of ' + ', '.join(PLATFORMS))
    branch = variant.upper()
    if not branch or len(branch) > 16 or not all(c.isalnum() or c == '_' for c in branch):
        raise ValueError('variant must be 1 to 16 alphanumeric/underscore characters')
    fam_tag = '*' if branch == 'NOR' else branch
    family = 'N32G031.Page0_5K.Flash64K.FYT.%s.*' % fam_tag
    if custom_version is not None:
        if platform == 'L6315' and 'N32' not in custom_version:
            raise ValueError('an L6315 version text must contain N32: its updater finds the right image by that')
        version = custom_version
    else:
        version = version_text(branch, e60, platform)
    defines = 'IMAGE_FAMILY="%s"' % family, 'VERSION_TEXT="%s"' % version
    return defines + (('PLATFORM_%s=1' % platform,) if platform != 'L7870' else ())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out', type=Path, nargs='?', default=HERE.parents[1] / 'build' / 'firmware',
                        help='output directory (default: build/firmware under the repository root)')
    parser.add_argument('--dsp-gate', action='store_true',
                        help='require MainServer DSP readiness before releasing amplifier mute')
    parser.add_argument('--amp-cycle-max', type=int, default=0, metavar='N',
                        help='opt-in amplifier cycling protection: max ON edges per window (0..4, 0 = off)')
    parser.add_argument('--amp-cycle-window-ms', type=int, default=60000, metavar='MS',
                        help='amplifier cycling window in milliseconds (default 60000)')
    parser.add_argument('--amp-cycle-backoff-ms', type=int, default=30000, metavar='MS',
                        help='extra amplifier off time after the limit in milliseconds (default 30000)')
    parser.add_argument('--platform', type=str.upper, choices=PLATFORMS, default='L7870',
                        help='head unit: L7870 (UIS7870, default) or L6315 (UIS7862 such as TS10, N32G031 boards only)')
    parser.add_argument('--variant', default='NOR', help='FYT MCU branch: NOR (default), SHTU, YIN, AYI, or custom')
    parser.add_argument('--compiler', choices=COMPILERS, default=default_compiler(),
                        help='clang (-Oz, default) or arm-none-eabi-gcc (-Os); OPENFYT_COMPILER sets the default')
    parser.add_argument('--without', metavar='LIST', default='',
                        help='leave optional parts out: %s, or all (comma separated)' % ', '.join(FEATURES))
    parser.add_argument('--settings', type=Path, metavar='FILE',
                        help='put the settings of this file into the image, as in settings.example.json')
    parser.add_argument('--max-size', type=int, default=BUDGET, metavar='BYTES',
                        help='fail if the application is larger (default %d, at most %d)' % (BUDGET, LIMIT - BASE))
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--e60', action='store_true', help='include E60 (360-camera) tag in VERSION_TEXT')
    group.add_argument('--version', help='custom VERSION_TEXT string (printable ASCII, < 128 bytes)')
    args = parser.parse_args()
    if args.version is not None:
        if not args.version or len(args.version.encode('ascii', 'replace')) >= 128:
            parser.error('--version must be 1 to 127 ASCII characters')
        if any(ord(ch) < 32 or ord(ch) > 126 or ch in '"\\' for ch in args.version):
            parser.error('--version must contain printable ASCII without quotes or backslashes')
    if not 0 < args.max_size <= LIMIT - BASE:
        parser.error('--max-size must be 1 to %d' % (LIMIT - BASE))
    if not 0 <= args.amp_cycle_max <= 4:
        parser.error('--amp-cycle-max must be 0 to 4')
    if args.amp_cycle_max and not (1 <= args.amp_cycle_window_ms <= 86400000):
        parser.error('--amp-cycle-window-ms must be 1 to 86400000')
    if args.amp_cycle_max and not (1 <= args.amp_cycle_backoff_ms <= 86400000):
        parser.error('--amp-cycle-backoff-ms must be 1 to 86400000')
    try:
        defines = variant_defines(args.variant, e60=args.e60, custom_version=args.version,
                                  platform=args.platform) + without(args.without.split(','))
        if args.dsp_gate:
            defines += ('OPENFYT_DSP_GATE=1',)
        if args.amp_cycle_max:
            defines += ('OPENFYT_AMP_CYCLE_MAX=%d' % args.amp_cycle_max,
                        'OPENFYT_AMP_CYCLE_WINDOW_MS=%du' % args.amp_cycle_window_ms,
                        'OPENFYT_AMP_CYCLE_BACKOFF_MS=%du' % args.amp_cycle_backoff_ms)
        if args.settings:
            left_out = [name for name in FEATURES if without([name])[0] in defines]
            preset, sections = presets.defines(args.settings, left_out)
            defines += preset
    except (OSError, ValueError) as err:
        parser.error(str(err))
    size = len(build(args.out, define=defines, compiler=args.compiler, max_size=args.max_size))
    if args.settings:
        print('settings from %s: %s' % (args.settings, ', '.join(sections)))
    if args.platform == 'L6315':
        print('L6315 is experimental: not every function of the original is there, and steering keys cannot be '
              'learned with its Android app. See docs/user-guide.md')
    # A compiler can drop the high-opcode dispatcher and still link. Check every F1-F6 reply in the model.
    check = subprocess.run([sys.executable, str(HERE / 'tests' / 'commands_test.py'), str(args.out / 'openfyt.bin')],
                           capture_output=True, text=True)
    if check.returncode:
        raise SystemExit('command check failed: ' + (check.stdout + check.stderr).strip())
    print('%d bytes of application, %d below the limit of %d' % (size, args.max_size - size, args.max_size))
