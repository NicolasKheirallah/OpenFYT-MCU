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
import json
import hashlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path
from build import APP_LIMIT

BLOCK = 256
FAMILY = b'N32G031.Page0_5K.Flash64K.FYT.'
MAGIC, CHECK_AT, CHECK_END = b'OFCK', 0x304, 0x310
STORAGE = ('empty', 'ok', 'failed', 'other version kept', 'imported from original', 'set by the image')

UPDATERS = {'L7870': 'lsec6318update', 'L6315': 'lsec6315update'}
CONTAINER = 'mcuall6315.bin'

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
    b'\x01\0\0\x02': 'user muted', b'\x01\0\0\x03': 'user mute cleared',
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
            if 5 < end-at <= 305 and end <= len(data) and frame(data[at + 4:end - 1]) == data[at:end]:
                out.append(bytes(data[at + 4:end - 1]))
                at = end
                continue
        junk.append(data[at])
        at += 1
    return out, bytes(junk)


def cstr(data, offset, size):
    chunk = data[offset:offset + size].split(b'\x00', 1)[0].split(b'\xff', 1)[0]
    return chunk.decode('ascii', 'replace')


def crc_of(image):
    """CRC-32 of an image with the stored CRC word omitted."""
    return zlib.crc32(image[CHECK_END:], zlib.crc32(image[:CHECK_END - 4]))


def validate_update_bytes(data, limit=APP_LIMIT):
    """Validate an N32G031 Stm32ud.bin update image and return its block count."""
    if not isinstance(limit, int) or limit <= 0 or limit > APP_LIMIT or limit % BLOCK:
        raise BenchError('invalid application limit')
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
    if has_magic or b'OpenFYT' in image[0x280:0x300]:
        if len(image) > 0xC800:
            raise BenchError('OpenFYT image exceeds 50 KiB limit (%d bytes)' % len(image))
        length = int.from_bytes(image[CHECK_AT + 4:CHECK_AT + 8], 'little')
        stored = int.from_bytes(image[CHECK_END - 4:CHECK_END], 'little')
        calc = crc_of(image)
        if not has_magic or length != len(image) or stored != calc:
            raise BenchError('damaged OpenFYT image: length or CRC-32 mismatch')
    return (len(image) + BLOCK - 1) // BLOCK


def platform_of(version):
    """The platform tag in a version text, or None."""
    return next((name for name in UPDATERS if '_%s_' % name in version), None)


def unpack_update(data):
    """From a raw update or mcuall6315.bin container, return the N32G031 update bytes."""
    if data[0x100:0x104] != b'NEW\0':
        return data
    names = [cstr(data, 0x120 + 16 * i, 16) for i in range(min(int.from_bytes(data[0x110:0x114], 'little'), 32))]
    for index in range(32):
        size = int.from_bytes(data[4 * index:4 * index + 4], 'little')
        start = 0x1000 + index * 0x10000
        if not size or start >= len(data):
            break
        entry = data[start:start + size + 1]
        if entry[0x200:0x200 + len(FAMILY)] == FAMILY:
            if len(entry) != size + 1:
                raise BenchError('the container is cut short')
            if 'N32' not in names or 'N32' not in cstr(entry, 0x280, 128):
                raise BenchError('the updater could not match this container to an N32G031 board')
            return entry
    raise BenchError('no N32G031 image in this container')


def read_update(path):
    """Read an update file. From a mcuall6315.bin container, take the image for the N32G031."""
    return unpack_update(Path(path).read_bytes())


def family_variant(family):
    """Extract branch name from 'N32G031.Page0_5K.Flash64K.FYT.<BRANCH>.*'."""
    parts = family.split('.')
    if len(parts) >= 5:
        return 'NOR' if parts[4] == '*' else parts[4]
    return 'unknown'


def stamp_variant(openfyt_path, out_path, variant=None, match_stock=None, e60=False):
    """Retarget a built OpenFYT Stm32ud.bin to any N32G031 FYT variant without recompiling."""
    data = read_update(openfyt_path)
    validate_update_bytes(data)
    image = bytearray(data[:-1])
    if image[CHECK_AT:CHECK_AT + 4] != MAGIC:
        raise BenchError('input is not an OpenFYT image (missing OFCK metadata)')
    if match_stock is not None:
        stock_data = read_update(match_stock)
        validate_update_bytes(stock_data)
        family_str = cstr(stock_data, 0x200, 64)
        product_str = cstr(stock_data, 0x240, 64)
        stock_ver = cstr(stock_data, 0x280, 128)
        ours, theirs = platform_of(cstr(image, 0x280, 128)), platform_of(stock_ver)
        if ours and theirs and ours != theirs:
            raise BenchError('this build is for %s and the original for %s: use build.py --platform %s' % (ours, theirs, theirs))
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
    # The date and number stay: they identify the build, which is the same code.
    old = re.fullmatch(r'([\d.]+ [\d:]+) \w+?(_53_(?:L7870_N32P48F64_3G|L6315_N32P48F64))(?:_E60)?(_V:.+)', cstr(image, 0x280, 128))
    if not old:
        raise BenchError('the input has a custom version text; build the variant with build.py --version instead')
    version_str = '%s %s%s%s%s' % (old[1], branch, old[2], '_E60' if use_e60 else '', old[3])
    fam_b = family_str.encode('ascii')
    prod_b = product_str.encode('ascii')
    ver_b = version_str.encode('ascii')
    if len(fam_b) >= 64 or len(prod_b) >= 64 or len(ver_b) >= 128:
        raise BenchError('header string exceeds field capacity')
    image[0x200:0x240] = fam_b.ljust(64, b'\x00')
    image[0x240:0x280] = prod_b.ljust(64, b'\x00')
    image[0x280:0x300] = ver_b.ljust(128, b'\x00')
    image[CHECK_AT:CHECK_AT + 8] = MAGIC + len(image).to_bytes(4, 'little')
    crc = crc_of(image)
    image[CHECK_END - 4:CHECK_END] = crc.to_bytes(4, 'little')
    stamped = bytes(image) + bytes([~sum(image) & 0xFF])
    validate_update_bytes(stamped)
    Path(out_path).parent.mkdir(parents=True, exist_ok=True)
    if Path(out_path).name.lower() == CONTAINER:
        if platform_of(version_str) != 'L6315':
            raise BenchError('%s is only for L6315 builds' % CONTAINER)
        from build import container
        stamped = container(stamped)
    Path(out_path).write_bytes(stamped)
    return inspect_update(out_path)


def inspect_update(path, usb_dir=None):
    """Validate a Stm32ud.bin or mcuall6315.bin file and optionally check a FAT32 USB root directory."""
    whole = Path(path).read_bytes()
    data = unpack_update(whole)
    block_count = validate_update_bytes(data)
    version = cstr(data, 0x280, 128)
    family = cstr(data, 0x200, 64)
    product = cstr(data, 0x240, 64)
    warnings = []
    platform = platform_of(version)
    contained = whole != data
    updater = UPDATERS[platform or 'L7870']
    file_name = CONTAINER if contained else 'Stm32ud.bin'
    if not platform:
        warnings.append('version text lacks the _L7870_ tag required by lsec6318update, or _L6315_')
    if contained and platform != 'L6315':
        warnings.append('%s holds an image that is not for L6315' % CONTAINER)
        platform = None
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
            if updater not in entries:
                usb_issues.append('missing %s in USB root' % updater)
            if file_name.lower() not in entries:
                usb_issues.append('missing %s in USB root' % file_name)
            elif entries[file_name.lower()].read_bytes() != whole:
                usb_issues.append('%s in USB root does not match inspected file' % file_name)
            if platform == 'L6315' and not contained and CONTAINER in entries:
                usb_issues.append('%s in USB root: the updater takes it instead of Stm32ud.bin' % CONTAINER)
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
        'sha256': hashlib.sha256(whole).hexdigest(),
        'checksum_byte_sum': sum(data) & 0xFF,
        'family': family,
        'variant': family_variant(family),
        'product': product,
        'version': version,
        'platform': platform,
        'warnings': warnings,
        'usb_issues': usb_issues,
    }


def _read_stream(path, is_hex=False):
    raw = Path(path).read_bytes()
    if not is_hex:
        return raw
    out = bytearray()
    for token in raw.decode('ascii').replace(',', ' ').split():
        if re.fullmatch(r'(?:0[xX])?[0-9a-fA-F]{2}', token):
            out.append(int(token, 16))
        else:
            raise BenchError('Invalid hex byte: ' + token)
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


def decode_can_payload(data):
    """Best-effort decode of a CAN-box or SLCAN payload inside 0xE9."""
    if not data:
        return None
    if len(data) == 1 and data[0] in (0xFF, 0xF0, 0xF1, 0xF2, 0xF3, 0xFC):
        return {'kind': 'ack', 'ok': True, 'code': data[0]}
    if len(data) >= 4 and data[0] == 0x2E and data[2] + 4 == len(data):
        return {'kind': '2E', 'type': data[1], 'ok': data[-1] == (~sum(data[1:-1]) & 0xFF), 'data': data[3:-1]}
    if len(data) >= 5 and data[:2] in (b'\x5a\xa5', b'\xa5\x5a', b'\xaa\x55', b'\x55\xaa'):
        tag = data[:2].hex().upper()
        s = sum(data[2:-1]) & 0xFF
        xr = 0
        for b in data[2:-1]:
            xr ^= b
        if data[2] + 5 == len(data):
            return {'kind': tag, 'type': data[3], 'ok': data[-1] in ((s - 1) & 0xFF, s, xr, (~s) & 0xFF), 'data': data[4:-1]}
        if data[3] + 5 == len(data):
            return {'kind': tag + '_TL', 'type': data[2], 'ok': data[-1] in ((~s) & 0xFF, s, xr, (s - 1) & 0xFF), 'data': data[4:-1]}
    if len(data) >= 4 and data[0] >= 0xFC and data[1] + 1 == len(data):
        s = sum(data[1:-1]) & 0xFF
        xr = 0
        for b in data[1:-1]:
            xr ^= b
        return {'kind': '%02X' % data[0], 'type': data[2], 'ok': data[-1] in ((s - 1) & 0xFF, s, xr, (~s) & 0xFF), 'data': data[3:-1]}
    if len(data) >= 3 and data[0] == 0x02 and data[-1] == 0x03:
        return {'kind': 'STX', 'type': data[1], 'ok': True, 'data': data[2:-1]}
    if len(data) >= 6 and data[-1] == 0x0D and data[0] in (ord('t'), ord('T'), ord('r'), ord('R')):
        return {'kind': 'SLCAN', 'type': data[0], 'ok': True, 'data': data[:-1]}
    return {'kind': 'raw', 'ok': None, 'data': data}


def _ack_rtt_summary(rtts):
    if not rtts:
        return None
    ordered = sorted(rtts)
    n = len(ordered)
    med = ordered[n // 2] if n % 2 else (ordered[n // 2 - 1] + ordered[n // 2]) / 2.0
    p99 = ordered[min(n - 1, int(0.99 * n))]
    return {'count': n, 'min': round(ordered[0], 2), 'median': round(med, 2),
            'max': round(ordered[-1], 2), 'p99': round(p99, 2)}


def inspect_capture(host_path=None, mcu_path=None, is_hex=False, jsonl_path=None):
    """Analyze passive receive-only UART captures from PA10 (host->MCU) and PA9 (MCU->host), or JSONL."""
    host_frames, host_tail = ([], b'')
    mcu_frames, mcu_tail = ([], b'')
    ack_rtt_ms = None
    if jsonl_path:
        import json as _json
        ack_pending = None
        ack_rtts = []
        with Path(jsonl_path).open(encoding='utf-8') as rows:
            for line in rows:
                if not line.strip():
                    continue
                rec = _json.loads(line)
                p = bytes.fromhex(rec['hex']) if 'hex' in rec else bytes(rec.get('payload', []))
                d = rec.get('dir', 'mcu')
                t_val = float(rec.get('time', 0.0))
                t_ms = t_val * 1000.0 if t_val < 1e6 else t_val
                (host_frames if d == 'host' else mcu_frames).append(p)
                if p[:1] == b'\xe9' and len(p) > 1:
                    body = p[1:]
                    if d == 'mcu' and len(body) >= 4:
                        ack_pending = t_ms
                    elif d == 'host' and body == b'\xff' and ack_pending is not None and t_ms >= ack_pending:
                        ack_rtts.append(t_ms - ack_pending)
                        ack_pending = None
        ack_rtt_ms = _ack_rtt_summary(ack_rtts)
    if host_path:
        host_frames, host_tail = frames(_read_stream(host_path, is_hex))
    if mcu_path:
        mcu_frames, mcu_tail = frames(_read_stream(mcu_path, is_hex))

    saw_up = any(p in (b'\x01\xaa\x60', b'\x01\xaa\x56') for p in host_frames)
    saw_init = any(p == b'\x01\x00\x00' for p in host_frames)
    saw_handover = any(p == b'\xeb\x00\x01' for p in host_frames)

    ec_block_count = 0
    can_rx_blocks = can_tx_blocks = can_rx_ok = can_rx_bad = 0
    can_tx_acks = can_stuck_repeats = 0
    can_bauds, can_protocols = [], []
    for p in host_frames:
        if p[:1] == b'\xec' and len(p) >= 5:
            ec_block_count += 1
        if p[:1] == b'\xe9' and len(p) > 1:
            can_tx_blocks += 1
            if p[1:] == b'\xff':
                can_tx_acks += 1
        if p[:1] == b'\x67' and len(p) >= 4:
            can_bauds.append(int.from_bytes(p[1:4], 'big'))
        if p[:1] == b'\x61' and len(p) >= 3:
            can_protocols.append(p[1:3].hex())

    prev_rx = None
    repeat_run = 0
    for p in mcu_frames:
        if p[:1] != b'\xe9' or len(p) <= 1:
            continue
        can_rx_blocks += 1
        blk = p[1:]
        info = decode_can_payload(blk)
        if info and info['ok'] is True:
            can_rx_ok += 1
        elif info and info['ok'] is False:
            can_rx_bad += 1
        if blk == prev_rx and len(blk) >= 4:
            repeat_run += 1
            if repeat_run == 3:
                can_stuck_repeats += 1
        else:
            prev_rx, repeat_run = blk, 1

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
        'ec_block_count': ec_block_count,
        'mcu_versions': mcu_versions,
        'ea_statuses': ea_statuses,
        'update_succeeded': 0xF005 in ea_statuses,
        'trial_confirmed': trial_confirmed,
        'can_rx_blocks': can_rx_blocks,
        'can_tx_blocks': can_tx_blocks,
        'can_rx_ok': can_rx_ok,
        'can_rx_bad': can_rx_bad,
        'can_tx_acks': can_tx_acks,
        'can_stuck_repeats': can_stuck_repeats,
        'can_bauds': can_bauds,
        'can_protocols': can_protocols,
        'can_ack_rtt_ms': ack_rtt_ms,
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
    app_ok, app_sp, app_pc = _vec_ok(d1, 0x2000, 0x080020C0, 0x0800E800)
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
        'can_module': blob.count(b'FinalCanbus') + blob.count(b'canbus'),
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
    u.add_argument('--json', action='store_true')
    u.add_argument('--usb-dir', type=Path, help='optional FAT32 USB root directory to check')

    sv = sub.add_parser('stamp-variant', help='retarget an OpenFYT Stm32ud.bin to any variant (SHTU, YIN, AYI, or --match-stock)')
    sv.add_argument('file', type=Path, help='built OpenFYT Stm32ud.bin')
    sv_src = sv.add_mutually_exclusive_group(required=True)
    sv_src.add_argument('--variant', help='target branch name (e.g. NOR, SHTU, YIN, AYI)')
    sv_src.add_argument('--match-stock', type=Path, help='copy family, product, and E60 tag from a stock Stm32ud.bin')
    sv.add_argument('--e60', action='store_true', help='force E60 (360-camera) tag in VERSION_TEXT')
    sv.add_argument('-o', '--output', type=Path, required=True, help='output Stm32ud.bin path')

    c = sub.add_parser('inspect-capture', help='analyze passive UART capture files (Stage 2 / 4 / 6)')
    c.add_argument('--json', action='store_true')
    c.add_argument('--host', type=Path, help='capture of SoC->MCU line (PA10)')
    c.add_argument('--mcu', type=Path, help='capture of MCU->SoC line (PA9)')
    c.add_argument('--jsonl', type=Path, help='structured JSONL capture file')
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

    sig = sub.add_parser('verify-signature', help='verify detached release signature with a trusted PEM public key')
    sig.add_argument('file', type=Path)
    sig.add_argument('signature', type=Path)
    sig.add_argument('--key', required=True, type=Path)
    args = parser.parse_args(argv)
    if args.cmd == 'verify-signature':
        try:
            inspect_update(args.file)
            return subprocess.run(['openssl', 'dgst', '-sha256', '-verify', str(args.key),
                                   '-signature', str(args.signature), str(args.file.resolve())]).returncode
        except (OSError, BenchError) as err:
            print(str(err), file=sys.stderr)
            return 1
    if args.cmd == 'inspect-update':
        try:
            info = inspect_update(args.file, args.usb_dir)
        except (OSError, BenchError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        if args.json:
            print(json.dumps(info))
            return int(bool(info['usb_issues']) or not info['platform'])
        print('File:     %s' % info['path'])
        print('Size:     %d bytes (%d B app, %d blocks)' % (info['size'], info['app_size'], info['blocks']))
        print('SHA-256:  %s' % info['sha256'])
        print('Byte sum: 0x%02X (ok)' % info['checksum_byte_sum'])
        print('Platform: %s' % (info['platform'] or 'unknown'))
        print('Variant:  %s' % info['variant'])
        print('Family:   %s' % info['family'])
        print('Product:  %s' % info['product'])
        print('Version:  %s' % info['version'])
        for w in info['warnings']:
            print('WARNING:  %s' % w)
        for issue in info['usb_issues']:
            print('USB FAIL: %s' % issue)
        return 1 if info['usb_issues'] or not info['platform'] else 0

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
        if not args.host and not args.mcu and not args.jsonl:
            parser.error('provide at least one of --host, --mcu, or --jsonl')
        try:
            res = inspect_capture(args.host, args.mcu, args.hex, jsonl_path=args.jsonl)
        except (OSError, BenchError, UnicodeError, ValueError) as err:
            print('FAIL: %s' % err, file=sys.stderr)
            return 1
        update = res['saw_handover'] or res['ec_block_count'] or res['ea_statuses']
        failed = (not (res['host_frames'] or res['mcu_frames']) or res['host_trailing_bytes']
                  or res['mcu_trailing_bytes'] or (update and not res['update_succeeded']))
        if args.json:
            print(json.dumps(dict(res, ok=not failed), default=lambda data: data.hex()))
            return int(bool(failed))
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
        if res['can_rx_blocks'] or res['can_tx_blocks'] or res['can_bauds'] or res['can_protocols']:
            print('CAN-box 0xE9:      rx=%d (crc_ok=%d bad=%d) tx=%d (acks=%d) stuck_repeats=%d' % (
                res['can_rx_blocks'], res['can_rx_ok'], res['can_rx_bad'],
                res['can_tx_blocks'], res['can_tx_acks'], res['can_stuck_repeats']))
            if res['can_bauds']:
                print('CAN bauds (0x67):  %s' % ', '.join(str(b) for b in res['can_bauds']))
            if res['can_protocols']:
                print('CAN proto (0x61):  %s' % ', '.join(res['can_protocols']))
        return int(bool(failed))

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
