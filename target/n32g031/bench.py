"""Read-only verification helpers for the single-unit bench runbook (Stages 0-6).

    python3 bench.py inspect-update Stm32ud.bin [--usb-dir /Volumes/USB]
    python3 bench.py stamp-variant openfyt_Stm32ud.bin (--variant SHTU | --match-stock stock_Stm32ud.bin) -o Stm32ud.bin
    python3 bench.py inspect-capture [--host host_tx.bin] [--mcu mcu_tx.bin] [--hex]
    python3 bench.py inspect-dump dump1.bin [dump2.bin]
    python3 bench.py inspect-apk com.syu.ms.apk
    python3 bench.py adb-check [--serial ID] [--pull-apk com.syu.ms.apk]

Pure Python standard library (no emulator packages needed). Never opens serial
ports or writes to hardware. See docs/single-unit-runbook.md.
"""
import argparse
import hashlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

BLOCK = 256
FAMILY = b'N32G031.Page0_5K.Flash64K.FYT.'
MAGIC, CHECK_AT, CHECK_END = b'OFCK', 0x304, 0x310
STORAGE = ('empty', 'ok', 'failed', 'other version kept', 'imported from original')

FORBIDDEN_USB_FILES = {
    'allappupdatea13.bin': '2000x1200 app package risks breaking 1280x720 LVDS display scaling',
    'config.txt': 'panel/config overrides from a 2000x1200 pack risk breaking 1280x720 LVDS init',
    'rebootaftermcuupdate.txt': 'causes the vendor updater to loop instead of returning',
}

HOST_COMMANDS = {
    b'\x01\xaa\x60': 'host up (01 AA 60)',
    b'\x01\xaa\x56': 'host up alt (01 AA 56)',
    b'\x01\x00\x00': 'request full state (01 00 00)',
    b'\x01\x00\x01': 'soft off',
    b'\x01\xaa\x5f': 'suspend agreed',
    b'\x01\xaa\x61': 'suspend confirmed',
    b'\x01\xaa\x62': 'suspend finished',
    b'\xeb\x00\x01': 'bootloader handover request',
    b'\xeb\x00\x00': 'leave bootloader / start app',
    b'\xf0': 'OpenFYT health report request',
}

MCU_EVENTS = {
    b'\x01\0\0\x31': 'ignition on', b'\x01\0\0\x32': 'ignition off',
    b'\x01\0\x23\x03': 'reverse on', b'\x01\0\x23\x02': 'reverse off',
    b'\x01\0\0\x02': 'muted', b'\x01\0\0\x03': 'sound on',
    b'\x01\0\x12\0': 'panel line off', b'\x01\0\x89\x53': 'asks the host to suspend',
}


class BenchError(Exception):
    pass


def frame(payload):
    body = len(payload).to_bytes(2, 'big') + bytes(payload)
    check = 0
    for value in body:
        check ^= value
    return b'\x88\x55' + body + bytes([check])


def frames(data):
    """Split a byte stream into (payloads, leftover bytes)."""
    out, junk, at = [], bytearray(), 0
    while at < len(data):
        if data[at:at + 2] == b'\x88\x55' and at + 5 <= len(data):
            end = at + 5 + int.from_bytes(data[at + 2:at + 4], 'big')
            if end <= len(data) and frame(data[at + 4:end - 1]) == data[at:end]:
                out.append(bytes(data[at + 4:end - 1]))
                at = end
                continue
        junk.append(data[at])
        at += 1
    return out, bytes(junk)


def cstr(data, offset, size):
    chunk = data[offset:offset + size].split(b'\x00', 1)[0].split(b'\xff', 1)[0]
    return chunk.decode('ascii', 'replace')


def validate_update_bytes(data, limit=0xD000):
    """Validate an N32G031 Stm32ud.bin update image and return its block count."""
    if not data or (sum(data) & 0xFF) != 0xFF:
        raise BenchError('checksum mismatch (byte sum does not end in 0xFF)')
    image = data[:-1]
    if len(image) < 0x340 or image[0x200:0x200 + len(FAMILY)] != FAMILY:
        raise BenchError('not an application for this controller family')
    if len(image) > limit:
        raise BenchError('application does not fit (%d > %d bytes)' % (len(image), limit))
    stack, entry = (int.from_bytes(image[i:i + 4], 'little') for i in (0, 4))
    if not (0x20000000 < stack <= 0x20002000 and entry & 1 and 0x080020C0 <= entry < 0x08002000 + len(image)):
        raise BenchError('bad stack or entry address')
    has_magic = image[CHECK_AT:CHECK_AT + 4] == MAGIC
    if has_magic or image[0x280:0x300].startswith(b'OpenFYT'):
        if len(image) > 0xC000:
            raise BenchError('OpenFYT image exceeds 48 KiB limit (%d bytes)' % len(image))
        length = int.from_bytes(image[CHECK_AT + 4:CHECK_AT + 8], 'little')
        stored = int.from_bytes(image[CHECK_END - 4:CHECK_END], 'little')
        calc = zlib.crc32(image[:CHECK_END - 4] + image[CHECK_END:])
        if not has_magic or length != len(image) or stored != calc:
            raise BenchError('damaged OpenFYT image: length or CRC-32 mismatch')
    return (len(image) + BLOCK - 1) // BLOCK


def family_variant(family):
    """Extract branch name from 'N32G031.Page0_5K.Flash64K.FYT.<BRANCH>.*'."""
    parts = family.split('.')
    if len(parts) >= 5:
        return 'NOR' if parts[4] == '*' else parts[4]
    return 'unknown'


def stamp_variant(openfyt_path, out_path, variant=None, match_stock=None, e60=False):
    """Retarget a built OpenFYT Stm32ud.bin to any N32G031 FYT variant without recompiling."""
    data = Path(openfyt_path).read_bytes()
    validate_update_bytes(data)
    image = bytearray(data[:-1])
    if image[CHECK_AT:CHECK_AT + 4] != MAGIC:
        raise BenchError('input is not an OpenFYT image (missing OFCK metadata)')
    if match_stock is not None:
        stock_data = Path(match_stock).read_bytes()
        validate_update_bytes(stock_data)
        family_str = cstr(stock_data, 0x200, 64)
        product_str = cstr(stock_data, 0x240, 64)
        stock_ver = cstr(stock_data, 0x280, 128)
        branch = family_variant(family_str)
        use_e60 = e60 or ('E60' in stock_ver)
    else:
        branch = (variant or 'NOR').upper()
        if not branch or len(branch) > 16 or not all(c.isalnum() or c == '_' for c in branch):
            raise BenchError('variant must be 1 to 16 alphanumeric/underscore characters')
        fam_tag = '*' if branch == 'NOR' else branch
        family_str = 'N32G031.Page0_5K.Flash64K.FYT.%s.*' % fam_tag
        product_str = cstr(image, 0x240, 64) or 'FYT-3000'
        use_e60 = e60
    version_str = '2026.12.26 00:00:00 %s_53_L7870_N32P48F64_3G%s_V:0.4_OpenFYT' % (branch, '_E60' if use_e60 else '')
    fam_b = family_str.encode('ascii')
    prod_b = product_str.encode('ascii')
    ver_b = version_str.encode('ascii')
    if len(fam_b) >= 64 or len(prod_b) >= 64 or len(ver_b) >= 128:
        raise BenchError('header string exceeds field capacity')
    image[0x200:0x240] = fam_b.ljust(64, b'\x00')
    image[0x240:0x280] = prod_b.ljust(64, b'\x00')
    image[0x280:0x300] = ver_b.ljust(128, b'\x00')
    image[CHECK_AT:CHECK_AT + 8] = MAGIC + len(image).to_bytes(4, 'little')
    crc = zlib.crc32(image[:CHECK_END - 4] + image[CHECK_END:])
    image[CHECK_END - 4:CHECK_END] = crc.to_bytes(4, 'little')
    stamped = bytes(image) + bytes([~sum(image) & 0xFF])
    validate_update_bytes(stamped)
    Path(out_path).parent.mkdir(parents=True, exist_ok=True)
    Path(out_path).write_bytes(stamped)
    return inspect_update(out_path)


def inspect_update(path, usb_dir=None):
    """Validate a Stm32ud.bin file and optionally check a FAT32 USB root directory."""
    data = Path(path).read_bytes()
    block_count = validate_update_bytes(data)
    version = cstr(data, 0x280, 128)
    family = cstr(data, 0x200, 64)
    product = cstr(data, 0x240, 64)
    warnings = []
    if '_L7870_' not in version:
        warnings.append('version text lacks _L7870_ tag required by lsec6318update')
    if '_3G_' in version:
        warnings.append('version text contains _3G_ tag (absent from unit 2023.10.19 NOR build)')
    if 'E60' not in version and not version.startswith('OpenFYT'):
        warnings.append('version text lacks E60 tag')
    usb_issues = []
    if usb_dir is not None:
        root = Path(usb_dir)
        if not root.is_dir():
            usb_issues.append('USB directory does not exist: %s' % root)
        else:
            entries = {p.name.lower(): p for p in root.iterdir()}
            if 'lsec6318update' not in entries:
                usb_issues.append('missing lsec6318update in USB root')
            if 'stm32ud.bin' not in entries:
                usb_issues.append('missing Stm32ud.bin in USB root')
            elif entries['stm32ud.bin'].read_bytes() != data:
                usb_issues.append('Stm32ud.bin in USB root does not match inspected file')
            for bad, reason in FORBIDDEN_USB_FILES.items():
                if bad in entries:
                    usb_issues.append('FORBIDDEN file present (%s): %s' % (entries[bad].name, reason))
            for p in root.iterdir():
                if p.is_dir() and not p.name.startswith('.'):
                    usb_issues.append('unexpected folder in USB root: %s (updater expects root files)' % p.name)
    return {
        'path': str(path),
        'size': len(data),
        'app_size': len(data) - 1,
        'blocks': block_count,
        'sha256': hashlib.sha256(data).hexdigest(),
        'checksum_byte_sum': sum(data) & 0xFF,
        'family': family,
        'variant': family_variant(family),
        'product': product,
        'version': version,
        'has_l7870': '_L7870_' in version,
        'warnings': warnings,
        'usb_issues': usb_issues,
    }


def _read_stream(path, is_hex=False):
    raw = Path(path).read_bytes()
    if not is_hex:
        return raw
    out = bytearray()
    for token in raw.decode('ascii', 'ignore').replace(',', ' ').split():
        if re.fullmatch(r'(?:0[xX])?[0-9a-fA-F]{2}', token):
            out.append(int(token, 16))
    return bytes(out)


def describe_host(payload):
    text = HOST_COMMANDS.get(payload)
    if not text and payload[:1] == b'\xec' and len(payload) >= 5:
        idx = int.from_bytes(payload[1:3], 'big')
        total = int.from_bytes(payload[3:5], 'big')
        text = 'update block %d of %d (%d bytes)' % (idx, total, len(payload) - 5)
    return payload.hex(' ') + ('   ' + text if text else '')


def describe_mcu(payload):
    text = MCU_EVENTS.get(payload)
    if payload[:1] == b'\xe0' and len(payload) > 1:
        ver = payload[1:].split(b'\x00', 1)[0].decode('ascii', 'replace')
        text = 'MCU version: %s' % ver
    elif payload[:1] == b'\xea' and len(payload) == 3:
        text = 'bootloader status %04X' % int.from_bytes(payload[1:], 'big')
    elif payload[:2] == b'\xf0\x01' and len(payload) in (19, 23):
        storage = STORAGE[payload[3]] if payload[3] < len(STORAGE) else str(payload[3])
        uptime = int.from_bytes(payload[11:15], 'big')
        text = 'OpenFYT health: up %d s, storage %s' % (uptime, storage)
        if len(payload) >= 23:
            state, spent, limit, fallbacks = payload[19:23]
            if (state & 0x7F) == 1:
                text += ', image confirmed'
            else:
                text += ', trial %d/%d slices (%d hand-overs)' % (spent, limit, fallbacks)
    elif payload[:1] == b'\xe9':
        text = 'vehicle adapter: ' + payload[1:].hex(' ')
    return payload.hex(' ') + ('   ' + text if text else '')


def inspect_capture(host_path=None, mcu_path=None, is_hex=False):
    """Analyze passive receive-only UART captures from PA10 (host->MCU) and PA9 (MCU->host)."""
    host_frames, host_tail = ([], b'')
    mcu_frames, mcu_tail = ([], b'')
    if host_path:
        host_frames, host_tail = frames(_read_stream(host_path, is_hex))
    if mcu_path:
        mcu_frames, mcu_tail = frames(_read_stream(mcu_path, is_hex))

    saw_up = any(p in (b'\x01\xaa\x60', b'\x01\xaa\x56') for p in host_frames)
    saw_init = any(p == b'\x01\x00\x00' for p in host_frames)
    saw_handover = any(p == b'\xeb\x00\x01' for p in host_frames)
    ec_blocks = [int.from_bytes(p[1:3], 'big') for p in host_frames if p[:1] == b'\xec' and len(p) >= 5]

    mcu_versions = []
    ea_statuses = []
    trial_confirmed = False
    for p in mcu_frames:
        if p[:1] == b'\xe0' and len(p) > 1:
            ver = p[1:].split(b'\x00', 1)[0].decode('ascii', 'replace')
            if ver not in mcu_versions:
                mcu_versions.append(ver)
        elif p[:1] == b'\xea' and len(p) == 3:
            ea_statuses.append(int.from_bytes(p[1:], 'big'))
        elif p[:2] == b'\xf0\x01' and len(p) >= 23 and (p[19] & 0x7F) == 1:
            trial_confirmed = True

    return {
        'host_frames': host_frames,
        'mcu_frames': mcu_frames,
        'host_trailing_bytes': len(host_tail),
        'mcu_trailing_bytes': len(mcu_tail),
        'saw_up': saw_up,
        'saw_init': saw_init,
        'trial_prereq_ok': saw_up and saw_init,
        'saw_handover': saw_handover,
        'ec_block_count': len(ec_blocks),
        'mcu_versions': mcu_versions,
        'ea_statuses': ea_statuses,
        'update_succeeded': 0xF005 in ea_statuses,
        'trial_confirmed': trial_confirmed,
    }


def _vec_ok(data, base, region_start, region_end):
    if len(data) < base + 8:
        return False, 0, 0
    sp = int.from_bytes(data[base:base + 4], 'little')
    pc = int.from_bytes(data[base + 4:base + 8], 'little')
    ok = (0x20000000 < sp <= 0x20002000) and bool(pc & 1) and (region_start <= pc < region_end)
    return ok, sp, pc


def inspect_dump(dump1_path, dump2_path=None):
    """Verify Stage 3 64 KiB SWD flash dump(s)."""
    d1 = Path(dump1_path).read_bytes()
    identical = None
    if dump2_path is not None:
        d2 = Path(dump2_path).read_bytes()
        identical = (d1 == d2)
    size_ok = len(d1) == 65536
    bl_ok, bl_sp, bl_pc = _vec_ok(d1, 0x0000, 0x08000000, 0x08002000)
    app_ok, app_sp, app_pc = _vec_ok(d1, 0x2000, 0x080020C0, 0x0800E000)
    family = cstr(d1, 0x2200, 64) if len(d1) >= 0x2240 else ''
    version = cstr(d1, 0x2280, 128) if len(d1) >= 0x2300 else ''
    family_ok = len(d1) >= 0x2200 + len(FAMILY) and d1[0x2200:0x2200 + len(FAMILY)] == FAMILY

    stock_pages = []
    if len(d1) >= 0x10000:
        for page in range(8):
            off = 0xF000 + page * 512
            w0 = int.from_bytes(d1[off:off + 4], 'little')
            w1 = int.from_bytes(d1[off + 4:off + 8], 'little')
            if w0 == 0x0000EEEE:
                stock_pages.append((page, 'active' if w1 == 0 else 'filling'))

    return {
        'size': len(d1),
        'size_ok': size_ok,
        'sha256': hashlib.sha256(d1).hexdigest(),
        'identical': identical,
        'bootloader_ok': bl_ok,
        'bootloader_vectors': (bl_sp, bl_pc),
        'app_ok': app_ok,
        'app_vectors': (app_sp, app_pc),
        'family_ok': family_ok,
        'family': family,
        'version': version,
        'stock_settings_pages': stock_pages,
        'go': size_ok and bl_ok and app_ok and family_ok and (identical is not False),
    }


def inspect_apk(apk_path):
    """Static read-only check of a pulled FYT com.syu.ms APK (no UART adapter needed)."""
    path = Path(apk_path)
    raw = path.read_bytes()
    with zipfile.ZipFile(path) as zf:
        dex_names = sorted(n for n in zf.namelist() if n.endswith('.dex'))
        if not dex_names:
            raise BenchError('no classes*.dex found in %s' % path)
        blob = b''.join(zf.read(n) for n in dex_names)
    markers = {
        'ttyS2': blob.count(b'/dev/ttyS2'),
        'ro_fyt_platform': blob.count(b'ro.fyt.platform'),
        'ro_fyt_mcu_type': blob.count(b'ro.fyt.mcu_type'),
        'e60_tag': blob.count(b'E60'),
        'host_up_60': blob.count(b'\x01\xaa\x60'),
        'host_up_56': blob.count(b'\x01\xaa\x56'),
        'handover_eb0001': blob.count(b'\xeb\x00\x01'),
    }
    return {
        'path': str(path),
        'size': len(raw),
        'sha256': hashlib.sha256(raw).hexdigest(),
        'dex_files': dex_names,
        'markers': markers,
        'has_host_up': bool(markers['host_up_60'] or markers['host_up_56']),
        'has_handover': bool(markers['handover_eb0001']),
    }


def find_adb():
    found = shutil.which('adb')
    if found:
        return found
    for candidate in (
        Path.home() / 'Library/Android/sdk/platform-tools/adb',
        Path.home() / 'Android/Sdk/platform-tools/adb',
    ):
        if candidate.is_file():
            return str(candidate)
    raise BenchError('adb not found in PATH or Android SDK platform-tools')


def _adb_run(adb_bin, serial, *args, timeout=15):
    cmd = [adb_bin]
    if serial:
        cmd += ['-s', serial]
    cmd += list(args)
    res = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    return res.returncode, res.stdout.strip(), res.stderr.strip()


def adb_check(serial=None, pull_apk=None, adb_bin=None):
    """Run Stage 1 ADB checks and inspect the unit's live com.syu.ms APK (read-only)."""
    adb = adb_bin or find_adb()
    code, out, err = _adb_run(adb, serial, 'get-state')
    if code != 0 or out != 'device':
        raise BenchError('no ADB device ready (%s). Connect USB or run: adb connect <unit-ip>:5555' % (err or out))
    props = {}
    for prop in ('ro.fyt.platform', 'ro.fyt.mcu_type', 'ro.build.fingerprint', 'ro.build.display.id', 'ro.product.model'):
        _, val, _ = _adb_run(adb, serial, 'shell', 'getprop', prop)
        props[prop] = val
    _, tty, _ = _adb_run(adb, serial, 'shell', 'ls', '-l', '/dev/ttyS2')
    _, pkg_out, _ = _adb_run(adb, serial, 'shell', 'pm', 'path', 'com.syu.ms')
    apk_remote = None
    for line in pkg_out.splitlines():
        if line.startswith('package:'):
            apk_remote = line.split('package:', 1)[1].strip()
            break
    rc_su, su_out, _ = _adb_run(adb, serial, 'shell', 'su', '-c', 'id')
    has_root = rc_su == 0 and 'uid=0' in su_out
    apk_info = None
    if apk_remote:
        if pull_apk is not None:
            dest = Path(pull_apk)
            dest.parent.mkdir(parents=True, exist_ok=True)
            rc_pull, _, err_pull = _adb_run(adb, serial, 'pull', apk_remote, str(dest), timeout=60)
            if rc_pull != 0:
                raise BenchError('failed to pull %s: %s' % (apk_remote, err_pull))
            apk_info = inspect_apk(dest)
        else:
            with tempfile.TemporaryDirectory() as td:
                dest = Path(td) / 'com.syu.ms.apk'
                rc_pull, _, _ = _adb_run(adb, serial, 'pull', apk_remote, str(dest), timeout=60)
                if rc_pull == 0 and dest.is_file():
                    apk_info = inspect_apk(dest)
                    apk_info['path'] = apk_remote
    return {
        'props': props,
        'ttyS2': tty,
        'apk_remote': apk_remote,
        'has_root': has_root,
        'apk_info': apk_info,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='cmd', required=True)

    u = sub.add_parser('inspect-update', help='verify a Stm32ud.bin file (Stage 0 / Stage 5)')
    u.add_argument('file', type=Path)
    u.add_argument('--usb-dir', type=Path, help='optional FAT32 USB root directory to check')

    sv = sub.add_parser('stamp-variant', help='retarget an OpenFYT Stm32ud.bin to any variant (SHTU, YIN, AYI, or --match-stock)')
    sv.add_argument('file', type=Path, help='built OpenFYT Stm32ud.bin')
    sv_src = sv.add_mutually_exclusive_group(required=True)
    sv_src.add_argument('--variant', help='target branch name (e.g. NOR, SHTU, YIN, AYI)')
    sv_src.add_argument('--match-stock', type=Path, help='copy family, product, and E60 tag from a stock Stm32ud.bin')
    sv.add_argument('--e60', action='store_true', help='force E60 (360-camera) tag in VERSION_TEXT')
    sv.add_argument('-o', '--output', type=Path, required=True, help='output Stm32ud.bin path')

    c = sub.add_parser('inspect-capture', help='analyze passive UART capture files (Stage 2 / 4 / 6)')
    c.add_argument('--host', type=Path, help='capture of SoC->MCU line (PA10)')
    c.add_argument('--mcu', type=Path, help='capture of MCU->SoC line (PA9)')
    c.add_argument('--hex', action='store_true', help='treat input files as whitespace-separated hex bytes')
    c.add_argument('--frames', action='store_true', help='print every decoded frame')

    d = sub.add_parser('inspect-dump', help='verify 64 KiB SWD flash dump(s) (Stage 3)')
    d.add_argument('dump1', type=Path)
    d.add_argument('dump2', type=Path, nargs='?')

    a = sub.add_parser('inspect-apk', help='inspect a pulled com.syu.ms APK for handshake markers (no UART needed)')
    a.add_argument('apk', type=Path)

    adb_p = sub.add_parser('adb-check', help='run Stage 1 ADB checks and inspect live com.syu.ms APK (read-only)')
    adb_p.add_argument('--serial', help='optional ADB device serial or ip:port')
    adb_p.add_argument('--pull-apk', type=Path, help='save pulled com.syu.ms APK to this path')

    args = parser.parse_args(argv)
    if args.cmd == 'inspect-update':
        try:
            info = inspect_update(args.file, args.usb_dir)
        except (OSError, BenchError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        print('File:     %s' % info['path'])
        print('Size:     %d bytes (%d B app, %d blocks)' % (info['size'], info['app_size'], info['blocks']))
        print('SHA-256:  %s' % info['sha256'])
        print('Byte sum: 0x%02X (ok)' % info['checksum_byte_sum'])
        print('Variant:  %s' % info['variant'])
        print('Family:   %s' % info['family'])
        print('Product:  %s' % info['product'])
        print('Version:  %s' % info['version'])
        for w in info['warnings']:
            print('WARNING:  %s' % w)
        for issue in info['usb_issues']:
            print('USB FAIL: %s' % issue)
        return 1 if info['usb_issues'] or not info['has_l7870'] else 0

    if args.cmd == 'stamp-variant':
        try:
            info = stamp_variant(args.file, args.output, variant=args.variant, match_stock=args.match_stock, e60=args.e60)
        except (OSError, BenchError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        print('Stamped:  %s' % info['path'])
        print('Variant:  %s' % info['variant'])
        print('Family:   %s' % info['family'])
        print('Version:  %s' % info['version'])
        print('SHA-256:  %s' % info['sha256'])
        print('Byte sum: 0x%02X (ok)' % info['checksum_byte_sum'])
        return 0

    if args.cmd == 'inspect-capture':
        if not args.host and not args.mcu:
            parser.error('provide at least one of --host or --mcu')
        try:
            res = inspect_capture(args.host, args.mcu, args.hex)
        except OSError as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        if args.frames:
            for p in res['host_frames']:
                print('HOST->MCU  %s' % describe_host(p))
            for p in res['mcu_frames']:
                print('MCU->HOST  %s' % describe_mcu(p))
        print('Host frames:       %d (%d trailing bytes)' % (len(res['host_frames']), res['host_trailing_bytes']))
        print('MCU frames:        %d (%d trailing bytes)' % (len(res['mcu_frames']), res['mcu_trailing_bytes']))
        print('Host up (60/56):   %s' % ('yes' if res['saw_up'] else 'NO'))
        print('State req (00 00): %s' % ('yes' if res['saw_init'] else 'NO'))
        print('Trial prereq:      %s' % ('PASS' if res['trial_prereq_ok'] else 'INCOMPLETE'))
        print('MCU versions:      %s' % (', '.join(res['mcu_versions']) if res['mcu_versions'] else 'none seen'))
        if res['saw_handover'] or res['ec_block_count'] or res['ea_statuses']:
            print('Handover EB 00 01: %s' % ('yes' if res['saw_handover'] else 'no'))
            print('Update EC blocks:  %d' % res['ec_block_count'])
            print('Bootloader EA:     %s' % (' '.join('%04X' % s for s in res['ea_statuses']) or 'none'))
            print('Update succeeded:  %s' % ('yes (EA F0 05)' if res['update_succeeded'] else 'no'))
        if res['trial_confirmed']:
            print('Trial report:      CONFIRMED')
        return 0 if (res['host_frames'] or res['mcu_frames']) else 1

    if args.cmd == 'inspect-apk':
        try:
            info = inspect_apk(args.apk)
        except (OSError, zipfile.BadZipFile, BenchError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        m = info['markers']
        print('APK:          %s (%d bytes)' % (info['path'], info['size']))
        print('SHA-256:      %s' % info['sha256'])
        print('DEX files:    %s' % ', '.join(info['dex_files']))
        print('/dev/ttyS2:   %d refs' % m['ttyS2'])
        print('FYT props:    ro.fyt.platform=%d, ro.fyt.mcu_type=%d, E60=%d' % (
            m['ro_fyt_platform'], m['ro_fyt_mcu_type'], m['e60_tag']))
        print('Host up:      01 AA 60=%d, 01 AA 56=%d' % (m['host_up_60'], m['host_up_56']))
        print('Handover:     EB 00 01=%d' % m['handover_eb0001'])
        return 0 if info['has_host_up'] else 1

    if args.cmd == 'adb-check':
        try:
            res = adb_check(serial=args.serial, pull_apk=args.pull_apk)
        except (OSError, zipfile.BadZipFile, subprocess.SubprocessError, BenchError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        for k, v in res['props'].items():
            print('%-22s %s' % (k + ':', v or '(empty)'))
        print('%-22s %s' % ('/dev/ttyS2:', res['ttyS2'] or '(missing)'))
        print('%-22s %s' % ('com.syu.ms:', res['apk_remote'] or '(not found)'))
        print('%-22s %s' % ('Root (su):', 'yes' if res['has_root'] else 'no'))
        if res['apk_info']:
            m = res['apk_info']['markers']
            print('APK SHA-256:           %s' % res['apk_info']['sha256'])
            print('APK handshake:         01 AA 60=%d, 01 AA 56=%d, EB 00 01=%d, E60=%d' % (
                m['host_up_60'], m['host_up_56'], m['handover_eb0001'], m['e60_tag']))
        return 0

    try:
        res = inspect_dump(args.dump1, args.dump2)
    except OSError as err:
        print('FAIL: %s' % err, file=sys.stderr)
        return 1
    print('Size:       %d bytes (%s)' % (res['size'], 'ok' if res['size_ok'] else 'EXPECTED 65536'))
    print('SHA-256:    %s' % res['sha256'])
    if res['identical'] is not None:
        print('Two dumps:  %s' % ('IDENTICAL' if res['identical'] else 'MISMATCH'))
    print('Bootloader: %s (SP=%#010x PC=%#010x)' % ('ok' if res['bootloader_ok'] else 'BAD', *res['bootloader_vectors']))
    print('App vector: %s (SP=%#010x PC=%#010x)' % ('ok' if res['app_ok'] else 'BAD', *res['app_vectors']))
    print('Family:     %s (%s)' % (res['family'], 'ok' if res['family_ok'] else 'MISMATCH'))
    print('Version:    %s' % res['version'])
    print('Stock cfg:  %s' % (', '.join('page %d (%s)' % p for p in res['stock_settings_pages']) or 'none found'))
    print('Stage 3:    %s' % ('GO' if res['go'] else 'NO-GO'))
    return 0 if res['go'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
