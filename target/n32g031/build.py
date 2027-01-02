"""Build the replacement application and its update file. Flashes nothing.

Outputs openfyt.elf, openfyt.bin (application bytes from 0x08002000) and
Stm32ud.bin (the same bytes plus the checksum byte the resident updater expects).
--platform L6315 (FYT UIS7862) also writes mcuall6315.bin, the file its updater looks for first.
"""
import argparse
import functools
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import zlib
from pathlib import Path

import presets

HERE = Path(__file__).resolve().parent
APP = HERE / 'app'
RUNTIME = HERE.parents[1] / 'prototype' / 'runtime'
BASE, LIMIT = 0x08002000, 0x0800E800
COMPILERS = 'clang', 'gcc'
CPU = '-mcpu=cortex-m0', '-mthumb'
APP_LIMIT = LIMIT - BASE
MIGRATION_SAFE_LIMIT = 0x0800E600 - BASE
BUDGET = MIGRATION_SAFE_LIMIT  # Default builds must leave the old E600 settings page intact.
# Append only. The order of these exclusions is shared with Companion F4 02.
OPTIONS = ('tv-ir', 'can-autobaud', 'can-tap', 'can-inject', 'can-loopback', 'can-rules',
           'can-filters', 'can-pdc', 'touch-ir', 'fixed-ir', 'dvd-keys', 'audio-trace',
           'power-history', 'power-profiles', 'rgb-effects', 'gm-telemetry', 'panel-learning')
FEATURES = ('power', 'can', 'macros', 'audio-log') + OPTIONS
PROFILES = {
    'full': (),
    'daily': ('tv-ir', 'dvd-keys', 'can-loopback', 'can-inject', 'can-autobaud'),
    'dsp': ('tv-ir', 'dvd-keys', 'touch-ir', 'fixed-ir', 'can-loopback', 'can-inject', 'rgb-effects'),
    'diagnostics': ('tv-ir', 'dvd-keys', 'rgb-effects'),
    'minimal': FEATURES,
}
RELEASE = '0.7.0'        # The version number in every image. The date before it tells builds apart.
# The head units this builds for, and what their original version text has after the controller.
PLATFORMS = {'L7870': '_3G', 'L6315': ''}
CONTAINER = 'mcuall6315.bin'
MAGIC, CHECK_AT, CHECK_END = b'OFCK', 0x304, 0x310     # image_check in app/image.c.
NO_FIT = 3              # Exit status when an image with the DSP gate or TV infrared does not fit. CI only warns.


class TooLarge(SystemExit):
    """The application is over its size limit. No image was written."""


def warn(text):
    """Print a warning, as an annotation too when GitHub Actions runs the build."""
    print('WARNING: ' + text, file=sys.stderr)
    if os.environ.get('GITHUB_ACTIONS') == 'true':
        print('::warning title=Firmware size::' + text, file=sys.stderr)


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


def stock_cycle(define):
    return ('PLATFORM_L6315=1' not in define and 'OPENFYT_DSP_GATE=1' not in define
            and 'OPENFYT_AMP_CYCLE_MAX=3' in define)


def default_compiler(define=()):
    """The tests that build images themselves also follow OPENFYT_COMPILER."""
    compiler = os.environ.get('OPENFYT_COMPILER')
    if not compiler:
        # Prefer the measured GCC release only for stock L7870. Older CI
        # toolchains and hosts with only Clang keep their existing builds.
        if stock_cycle(define):
            gcc = shutil.which(os.environ.get('OPENFYT_GCC', 'arm-none-eabi-gcc'))
            if gcc:
                version = subprocess.run([gcc, '-dumpfullversion'], capture_output=True, text=True)
                if version.returncode == 0 and version.stdout.strip() == '16.2.0':
                    return 'gcc'
        return 'clang'
    if compiler not in COMPILERS:
        raise SystemExit('OPENFYT_COMPILER must be clang or gcc')
    return compiler


def toolchain(compiler):
    """Return the compiler command, its optimization level, its own C flags and its libraries."""
    if compiler == 'clang':
        # These only save flash, about 1.4 KB. What follows -mllvm is internal to Clang and can change
        # with its version: measure again after an upgrade.
        smaller = ['-fno-jump-tables', '-fno-unwind-tables',
                   '-fno-asynchronous-unwind-tables']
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
    return command, '-Os', ['-fno-lto', '-fno-unwind-tables', '-fno-asynchronous-unwind-tables',
                            '-fno-tree-loop-distribute-patterns', '-fno-inline-functions-called-once',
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
    return zlib.crc32(image[CHECK_END:], zlib.crc32(image[:CHECK_END - 4]))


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


@functools.lru_cache(maxsize=1)
def _source_time_cached():
    sources = [APP, HERE / 'build.py', RUNTIME / 'crc.c', RUNTIME / 'crc.h']

    def git(*args):
        return subprocess.run(['git', '-C', HERE, *args, '--', *sources], check=True, capture_output=True, text=True).stdout.strip()
    try:
        if not git('status', '--porcelain'):
            return int(git('log', '-1', '--format=%ct'))
    except (OSError, subprocess.CalledProcessError, ValueError):
        pass
    return int(max(p.stat().st_mtime for s in sources for p in (s.iterdir() if s.is_dir() else [s])))


def source_time():
    """When the firmware sources last changed, in seconds since 1970.

    That is the commit that last touched them, so every build of a commit has the same date. With
    uncommitted changes or without git it is the newest file. SOURCE_DATE_EPOCH overrides both.
    """
    if os.environ.get('SOURCE_DATE_EPOCH'):
        return int(os.environ['SOURCE_DATE_EPOCH'])
    return _source_time_cached()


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
    return tuple('OPENFYT_TV_IR=0' if name == 'tv-ir' else 'FEATURE_%s=0' % name.upper().replace('-', '_')
                 for name in FEATURES if name in chosen)


def profile_defines(profile='full', exclude=(), cycle=3, window=60000, backoff=30000, *,
                    dsp_gate=False, tv_ir=False):
    """L7870 defaults: stock host, no tuner, three amplifier starts per minute."""
    omitted = (*PROFILES[profile], *exclude)
    if tv_ir and 'OPENFYT_TV_IR=0' in without(omitted):
        raise ValueError('--tv-ir conflicts with the selected exclusions')
    flags = without(omitted if tv_ir else (*omitted, 'tv-ir'))
    if dsp_gate:
        flags += ('OPENFYT_DSP_GATE=1',)
    if cycle:
        flags += ('OPENFYT_AMP_CYCLE_MAX=%d' % cycle,
                  'OPENFYT_AMP_CYCLE_WINDOW_MS=%du' % window,
                  'OPENFYT_AMP_CYCLE_BACKOFF_MS=%du' % backoff)
    return flags


def capabilities(define):
    """Use the existing image version field, leaving the legacy capability mask intact."""
    missing = {name for name in FEATURES if without([name])[0] in define}
    if 'can' in missing:
        missing.update(name for name in OPTIONS if name.startswith('can-'))
        missing.add('gm-telemetry')
    if 'can-rules' in missing:
        missing.add('can-pdc')
    if 'power' in missing:
        missing.update(('power-history', 'power-profiles'))
    if 'audio-log' in missing:
        missing.add('audio-trace')
    cycle = next((int(item.split('=')[1]) for item in define if item.startswith('OPENFYT_AMP_CYCLE_MAX=')), 0)
    bits = sum(1 << i for i, name in enumerate(OPTIONS) if name in missing)
    return '+F%05X' % (bits | cycle << 17) if bits or cycle else ''


def source_defines(source, define):
    """Only pass variant metadata to translation units that consume it."""
    out = []
    for item in define:
        if item.startswith(('IMAGE_FAMILY=', 'VERSION_TEXT=')) and source.stem != 'image':
            continue
        out.append(item)
    return tuple(out)


@functools.lru_cache(maxsize=1)
def header_digest():
    digest = hashlib.sha256()
    for path in sorted((*APP.glob('*.h'), *RUNTIME.glob('*.h'))):
        digest.update(path.name.encode())
        digest.update(path.read_bytes())
    return digest.digest()


def compile_object(command, flags, source, target):
    cache_root = os.environ.get('OPENFYT_OBJECT_CACHE')
    if cache_root:
        digest = hashlib.sha256()
        compiler = Path(shutil.which(str(command[0])) or command[0])
        try:
            stat = compiler.stat()
            digest.update(('%s:%d:%d' % (compiler, stat.st_size, stat.st_mtime_ns)).encode())
        except OSError:
            digest.update(str(compiler).encode())
        digest.update(header_digest())
        digest.update(source.stem.encode())
        digest.update(source.read_bytes())
        digest.update('\0'.join(str(item) for item in (*command, *flags)).encode())
        cached = Path(cache_root) / (digest.hexdigest() + '.o')
        cached.parent.mkdir(parents=True, exist_ok=True)
        if cached.is_file():
            shutil.copyfile(cached, target)
            return
    subprocess.run([*command, *flags, '-I', APP, '-I', RUNTIME, '-c', source, '-o', target], check=True)
    if cache_root:
        with tempfile.NamedTemporaryFile(dir=cached.parent, delete=False) as temp:
            temp_name = Path(temp.name)
            temp.write(target.read_bytes())
        os.replace(temp_name, cached)


def build(out, define=None, compiler=None, max_size=BUDGET):
    """Build into out and return the application. Writes no image when it is larger than max_size."""
    for name in 'openfyt.bin', 'Stm32ud.bin', CONTAINER:
        (out / name).unlink(missing_ok=True)     # A failed build must not leave an older image behind.
    out.mkdir(parents=True, exist_ok=True)
    if define is None:
        define = profile_defines()
    if not any(item.startswith('VERSION_TEXT=') for item in define):
        define = (*define, 'VERSION_TEXT="%s"' % version_text())
    tag = capabilities(define)
    if tag:
        define = tuple(item[:-1] + tag + '"' if item.startswith('VERSION_TEXT=') else item for item in define)
        if any(len(item) > len('VERSION_TEXT=""') + 127 for item in define if item.startswith('VERSION_TEXT=')):
            raise ValueError('version plus capability suffix exceeds 127 bytes')
    compiler = compiler or default_compiler(define)
    command, level, extra, libraries = toolchain(compiler)
    objects = []
    for source in [APP / 'start.S', *(APP / (n + '.c') for n in ('board', 'core', 'audio', 'power_mgr', 'store', 'image', 'integrity', 'trial', 'import', 'preset', 'lib')),
                   RUNTIME / 'crc.c']:
        target = out / (source.stem + '.o')
        flags = [] if source.suffix == '.S' else [
            '-std=c17', '-Wall', '-Wextra', '-Werror', '-Wshadow', '-ffreestanding', '-fno-builtin', '-fshort-enums', level, *extra,
            '-ffunction-sections', '-fdata-sections', *('-D' + item for item in source_defines(source, define))]
        # Keep the large dispatchers compact without disabling small power helpers.
        if compiler == 'clang' and source.stem in ('core', 'power_mgr', 'board', 'import', 'store', 'trial'):
            thresholds = {'core': -20, 'store': 40, 'trial': 40}
            if 'PLATFORM_L6315=1' in define:
                # Keep the NOR E60 scanner within the migration-safe slot.
                thresholds['import'] = 55
                if source.stem == 'core':
                    flags += ['-mllvm', '-enable-gvn-hoist', '-mllvm', '-disable-constant-hoisting']
            flags += ['-mllvm', '-inline-threshold=' + str(thresholds.get(source.stem, 0))]
        # Share short dispatcher tails instead of duplicating them during block placement.
        if compiler == 'clang' and source.stem == 'core':
            for opt in ('-tail-merge-size=2', '-tail-merge-threshold=1000', '-disable-tail-duplicate', '-disable-block-placement'):
                flags += ['-mllvm', opt]
        if compiler == 'clang' and source.stem == 'power_mgr':
            flags += ['-mllvm', '-sink-common-insts=false', '-mllvm', '-disable-tail-duplicate']
        if compiler == 'clang' and source.stem == 'board':
            flags += ['-mllvm', '-disable-lsr=false']
        if compiler == 'clang' and stock_cycle(define):
            # Keep MMIO addresses local to their users on Thumb-1.
            if source.stem == 'board':
                flags += ['-mllvm', '-consthoist-gep=false']
            if source.stem in ('core', 'power_mgr'):
                flags += ['-mllvm', '-disable-constant-hoisting', '-mllvm', '-disable-machine-cse']
            if source.stem == 'import':
                flags += ['-mllvm', '-disable-machine-cse']
            if source.stem == 'store':
                flags += ['-mllvm', '-disable-lsr=false']
        if compiler == 'clang' and source.stem in ('power_mgr', 'audio'):
            flags += ['-mllvm', '-enable-gvn-hoist']
        if compiler == 'gcc' and source.stem in ('core', 'power_mgr', 'audio'):
            flags.append('-fno-tree-forwprop')
        # Stock L7870 with amplifier cycling, measured with both TV IR settings.
        if compiler == 'gcc' and stock_cycle(define):
            flags += {
                'power_mgr': ['-fno-guess-branch-probability', '-fno-tree-reassoc'],
                'board': ['-fno-ipa-modref', '-fno-thread-jumps'],
                'core': ['-fno-forward-propagate'],
                'import': ['-finline-functions-called-once'],
                'trial': ['-fno-tree-ter'],
                'audio': ['-fno-tree-fre'],
            }.get(source.stem, [])
        # Keep the optional DSP interlock within the physical slot on Arm GCC.
        if compiler == 'gcc' and 'OPENFYT_DSP_GATE=1' in define:
            # Use the stock L7870 power-manager size flags for gated wake sequencing too.
            if source.stem == 'power_mgr' and 'PLATFORM_L6315=1' not in define:
                flags += ['-fno-guess-branch-probability', '-fno-tree-reassoc']
            elif source.stem == 'board':
                flags += ['-fno-thread-jumps', '-fno-tree-forwprop']
            elif source.stem == 'core':
                flags += ['-fno-tree-sink', '-fno-early-inlining', '-fno-tree-dse', '-fno-tree-copy-prop',
                          '-fno-forward-propagate', '-fno-tree-fre', '-fno-ipa-sra', '-fno-shrink-wrap',
                          '-fno-tree-reassoc']
            elif source.stem in ('import', 'trial'):
                flags.append('-finline-functions-called-once')
        if compiler == 'gcc' and source.stem == 'image':
            flags.append('-fno-toplevel-reorder')     # The bootloader expects its fields in source order.
        # Non-stock builds include the DSP interlock and L6315. Keep their
        # size passes local so stock L7870 retains its measured code generation.
        if compiler == 'gcc' and not stock_cycle(define):
            flags += {
                'core': ['-ftree-tail-merge'],
                'import': ['-ftree-loop-optimize'],
                'trial': ['-fno-tree-ter'],
                'power_mgr': ['-fno-tree-reassoc', '-ftree-ccp'],
                'board': ['-fno-ipa-modref', '-fno-expensive-optimizations'],
                'audio': ['-fno-tree-fre', '-ftree-ccp'],
                'store': ['-fno-tree-coalesce-vars']
            }.get(source.stem, [])
        if compiler == 'clang' and not stock_cycle(define):
            for option in {
                'core': ['-disable-constant-hoisting', '-enable-load-pre=false', '-disable-machine-cse'],
                'power_mgr': ['-disable-constant-hoisting'],
                'audio': ['-split-spill-mode=default'],
                'board': ['-consthoist-gep=false'],
                'trial': ['-join-globalcopies=false'],
            }.get(source.stem, []):
                flags += ['-mllvm',option]
        # The full gated TV build has the tightest physical limit. Keep
        # these choices off the migration and ordinary cycling paths.
        if 'OPENFYT_DSP_GATE=1' in define:
            if compiler == 'gcc':
                if source.stem == 'core' and 'OPENFYT_TV_IR=0' not in define:
                    flags += ['-ftree-loop-optimize', '-fno-tree-dce']
                flags += {
                    'audio': ['-fno-forward-propagate'],
                    'power_mgr': ['-fno-forward-propagate'],
                    'trial': ['-fno-tree-pre'],
                    'import': ['-fno-tree-fre'],
                    'board': ['-fno-tree-fre'],
                    'store': ['-fno-expensive-optimizations'],
                }.get(source.stem, [])
            elif compiler == 'clang':
                for option in {
                    'core': ['-hoist-common-insts=true', '-enable-gvn-hoist'],
                    'board': ['-disable-block-placement'],
                    'import': ['-disable-machine-cse'],
                    'store': ['-disable-lsr=false'],
                }.get(source.stem, []):
                    flags += ['-mllvm', option]
        # The Thumb-1 layout and call policy measured on the default L7870 profile. Every build uses it.
        flags.append('-DOPENFYT_STOCK_SIZE=1')
        if compiler == 'clang':
            for option in {
                'core': ['-enable-load-pre=false', '-enable-gvn-hoist', '-hoist-common-insts',
                         '-disable-machine-licm=false', '-inline-threshold=-25', '-enable-ipra',
                         '-phi-node-folding-threshold=0', '-bonus-inst-threshold=0',
                         '-two-entry-phi-node-folding-threshold=1'],
                'power_mgr': ['-enable-load-pre=false', '-join-globalcopies=false',
                              '-inline-threshold=0', '-enable-ipra', '-phi-node-folding-threshold=0',
                              '-two-entry-phi-node-folding-threshold=2', '-disable-machine-licm=false'],
                'board': ['-disable-block-placement', '-enable-load-pre=false', '-enable-gvn-hoist', '-sink-common-insts=false',
                          '-bonus-inst-threshold=0', '-enable-ipra'],
                'audio': ['-split-spill-mode=default', '-disable-block-placement', '-enable-load-pre=false',
                          '-two-entry-phi-node-folding-threshold=0', '-jump-threading-threshold=1'],
                'import': ['-disable-constant-hoisting'],
                'store': ['-consthoist-gep=false'],
                'trial': ['-disable-machine-sink', '-sink-common-insts=false'],
            }.get(source.stem, []):
                flags += ['-mllvm', option]
        else:
            flags += {
                'core': ['-fipa-cp', '-fcode-hoisting', '-ftree-loop-optimize', '-ftree-ccp', '-fschedule-insns2',
                         '-fno-sched-pressure', '-fno-bit-tests', '-fno-ipa-pta', '-fno-ipa-pure-const'],
                'power_mgr': ['-fno-cse-follow-jumps', '-fcode-hoisting', '-fguess-branch-probability', '-ftree-ccp',
                              '-fno-forward-propagate'],
                'board': ['-fno-tree-forwprop', '-ftree-loop-optimize', '-fno-tree-sink', '-fno-expensive-optimizations',
                          '-fcode-hoisting', '-fthread-jumps', '-fno-tree-ter', '--param=uninlined-function-insns=0'],
                'audio': ['-fcode-hoisting', '-fif-conversion', '-fno-forward-propagate'],
                'import': ['-ftree-loop-optimize', '-freorder-blocks', '-fno-tree-fre'],
                'store': ['-freorder-blocks'],
                'trial': ['-finline-functions-called-once', '-fif-conversion', '-fno-tree-pre', '-freorder-blocks'],
            }.get(source.stem, [])
        # DSP interlock and L6315 builds, measured after the shared settings above.
        if not stock_cycle(define):
            if compiler == 'clang':
                for option in {
                    'core': ['-inline-threshold=-15'] if 'PLATFORM_L6315=1' in define else
                            ['-simplifycfg-hoist-cond-stores=false', '-available-load-scan-limit=2'],
                    'power_mgr': ['-disable-machine-cse', '-simplifycfg-hoist-cond-stores=false',
                                  '-bonus-inst-threshold=3', '-jump-threading-threshold=8'],
                    'import': ['-disable-machine-cse'],
                    'trial': ['-join-globalcopies'],
                }.get(source.stem, []):
                    flags += ['-mllvm', option]
            else:
                flags += {
                    'core': ['-fno-forward-propagate', '-fno-tree-tail-merge', '-fira-region=all', '-fno-gcse-lm']
                            if 'PLATFORM_L6315=1' in define else
                            ['-ftree-sink', '-fearly-inlining', '-fira-region=all', '-ftree-reassoc', '-ftree-dse',
                             '-fno-gcse-lm', '-fno-tree-cselim'],
                    'power_mgr': ['-frename-registers'],
                    'audio': ['-freorder-blocks'],
                    'board': ['-fno-code-hoisting', '-frename-registers', '-fno-sched-pressure', '-ftree-loop-im'],
                }.get(source.stem, [])
        compile_object(command, flags, source, target)
        objects.append(target)
    elf = out / 'openfyt.elf'
    # Group input sections by alignment to reduce padding inside each linker-script group.
    link = subprocess.run([linker(), '-T', APP / 'memory.ld', '--sort-section=alignment', '--nmagic', '--gc-sections',
                           '--fatal-warnings', '--no-undefined', '-Map=' + str(out / 'openfyt.map'), *objects, *libraries,
                           '-o', elf], stderr=subprocess.PIPE, text=True)
    sys.stderr.write(link.stderr)
    if link.returncode:
        over = re.findall(r"region 'ROM': overflowed by (\d+) bytes", link.stderr)
        if over:
            raise TooLarge('application is %s bytes over the flash region of %d. '
                           'Make it smaller or leave a feature out with --without.' % (max(over, key=int), APP_LIMIT))
        link.check_returncode()
    image = seal(flatten(elf))
    if len(image) > max_size:
        raise TooLarge('application is %d bytes, %d over the limit of %d (flash region: %d). '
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
    parser.add_argument('--profile', choices=PROFILES, help='select optional feature exclusions')
    gate = parser.add_mutually_exclusive_group()
    gate.add_argument('--dsp-gate', action='store_true', default=None,
                      help='require MainServer DSP readiness before releasing amplifier mute')
    gate.add_argument('--no-dsp-gate', dest='dsp_gate', action='store_false',
                      help='use stock FYT audio sequencing without the OpenFYT heartbeat, even with a profile')
    parser.add_argument('--tv-ir', action='store_true',
                        help='include the TV/tuner infrared encoder (off by default)')
    parser.add_argument('--amp-cycle-max', type=int, default=None, metavar='N',
                        help='max amplifier starts per window (L7870 default 3, 0 disables)')
    parser.add_argument('--amp-cycle-window-ms', type=int, default=60000, metavar='MS',
                        help='amplifier cycling window in milliseconds (default 60000)')
    parser.add_argument('--amp-cycle-backoff-ms', type=int, default=30000, metavar='MS',
                        help='extra amplifier off time after the limit in milliseconds (default 30000)')
    parser.add_argument('--platform', type=str.upper, choices=PLATFORMS, default='L7870',
                        help='head unit: L7870 (UIS7870, default) or L6315 (FYT UIS7862, N32G031 boards only)')
    parser.add_argument('--variant', default='NOR', help='FYT MCU branch: NOR (default), SHTU, YIN, AYI, or custom')
    parser.add_argument('--compiler', choices=COMPILERS,
                        help='override OPENFYT_COMPILER or automatic GCC 16.2 / Clang selection')
    parser.add_argument('--without', metavar='LIST', default='',
                        help='leave optional parts out: %s, or all (comma separated)' % ', '.join(FEATURES))
    parser.add_argument('--settings', type=Path, metavar='FILE',
                        help='put the settings of this file into the image, as in settings.example.json')
    parser.add_argument('--max-size', type=int, metavar='BYTES',
                        help='fail if the application is larger (default %d, or %d with a warning above %d for --dsp-gate '
                             'and --tv-ir; at most %d)' % (BUDGET, APP_LIMIT, BUDGET, APP_LIMIT))
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--e60', action='store_true', help='include E60 (360-camera) tag in VERSION_TEXT')
    group.add_argument('--version', help='custom VERSION_TEXT string (printable ASCII, < 128 bytes)')
    args = parser.parse_args()
    optional = bool(args.dsp_gate or args.tv_ir)
    if args.max_size is None:
        args.max_size = APP_LIMIT if optional else BUDGET
    if args.amp_cycle_max is None:
        args.amp_cycle_max = 3 if args.platform == 'L7870' or args.profile else 0
    if args.profile and not args.amp_cycle_max:
        parser.error('profiles require amplifier cycling (1 to 4)')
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
                                  platform=args.platform)
        defines += profile_defines(args.profile or 'full', args.without.split(','), args.amp_cycle_max,
                                   args.amp_cycle_window_ms, args.amp_cycle_backoff_ms,
                                   dsp_gate=bool(args.dsp_gate), tv_ir=args.tv_ir)
        if args.version and len(args.version) + len(capabilities(defines)) > 127:
            parser.error('version plus capability suffix exceeds 127 bytes')
        if args.settings:
            left_out = [name for name in FEATURES if without([name])[0] in defines]
            preset, sections = presets.defines(args.settings, left_out)
            defines += preset
    except (OSError, ValueError) as err:
        parser.error(str(err))
    try:
        size = len(build(args.out, define=defines, compiler=args.compiler, max_size=args.max_size))
    except TooLarge as error:
        if not optional:
            raise
        warn('no image: with %s the %s' % (' and '.join(
            name for name, on in (('the DSP gate', args.dsp_gate), ('TV infrared', args.tv_ir)) if on), error))
        raise SystemExit(NO_FIT)
    if args.settings:
        print('settings from %s: %s' % (args.settings, ', '.join(sections)))
    if args.platform == 'L6315':
        print('L6315 is experimental and tested only in the emulator. See docs/user-guide.md')
    # A compiler can drop the high-opcode dispatcher and still link. Check every F1-F6 reply in the model.
    command_test = [sys.executable, str(HERE / 'tests' / 'commands_test.py'), str(args.out / 'openfyt.bin')]
    if 'OPENFYT_DSP_GATE=1' in defines and not any(without([name])[0] in defines for name in FEATURES[:4]):
        command_test.append('--full-dsp')
    if (args.platform == 'L7870' and args.profile in (None, 'full') and not args.without
            and not args.dsp_gate and args.amp_cycle_max == 3):
        command_test.append('--stock-tv' if args.tv_ir else '--stock-default')
    check = subprocess.run(command_test,
                           capture_output=True, text=True)
    if check.returncode:
        raise SystemExit('command check failed: ' + (check.stdout + check.stderr).strip())
    if optional and size > MIGRATION_SAFE_LIMIT:
        warn('application is %d bytes, %d over the migration-safe %d. It overwrites the old settings page at 0x0800E600: '
             'do not install it over mcu-v0.6.0 or 0.6.1.' % (size, size - MIGRATION_SAFE_LIMIT, MIGRATION_SAFE_LIMIT))
    print('%d bytes of application, %d below the limit of %d' % (size, args.max_size - size, args.max_size))
