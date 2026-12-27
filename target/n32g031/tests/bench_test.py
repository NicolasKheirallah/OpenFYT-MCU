"""Unit tests for the read-only bench verification helper (target/n32g031/bench.py)."""
import io
import struct
import sys
import tempfile
import zipfile
import zlib
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
import bench  # noqa: E402
from bench import CHECK_AT, CHECK_END, FAMILY, MAGIC, frame  # noqa: E402


def make_stock_update(version=b'2025.06.04 12:00:00 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT'):
    img = bytearray(b'\xff' * 0x1000)
    struct.pack_into('<II', img, 0, 0x20002000, 0x08002101)
    img[0x200:0x200 + len(FAMILY)] = FAMILY
    img[0x240:0x248] = b'FYT-3000'
    img[0x280:0x280 + len(version)] = version
    img[0x280 + len(version)] = 0
    check = (0xFF - (sum(img) & 0xFF)) & 0xFF
    return bytes(img) + bytes([check])


def run_cli(*args):
    out, err = io.StringIO(), io.StringIO()
    with redirect_stdout(out), redirect_stderr(err):
        code = bench.main(list(args))
    return code, out.getvalue(), err.getvalue()


def test_inspect_update_and_usb(tmp):
    good = tmp / 'Stm32ud.bin'
    good.write_bytes(make_stock_update())
    code, out, _ = run_cli('inspect-update', str(good))
    assert code == 0, out
    assert 'NOR_53_L7870_N32P48F64_E60' in out and 'WARNING:' not in out

    # 3G tag produces a warning, still exits 0 when _L7870_ is present.
    tag3g = tmp / 'stock_3g.bin'
    tag3g.write_bytes(make_stock_update(b'2026.07.21 10:00:00 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT'))
    code, out, _ = run_cli('inspect-update', str(tag3g))
    assert code == 0 and '_3G_' in out, out

    # Missing _L7870_ fails.
    no_tag = tmp / 'bad_tag.bin'
    no_tag.write_bytes(make_stock_update(b'2025.06.04 NOR_53_OTHER_N32P48F64'))
    code, out, _ = run_cli('inspect-update', str(no_tag))
    assert code == 1 and '_L7870_' in out, out

    # Bad checksum fails.
    bad = bytearray(good.read_bytes())
    bad[-1] ^= 1
    bad_file = tmp / 'bad_sum.bin'
    bad_file.write_bytes(bytes(bad))
    code, _, err = run_cli('inspect-update', str(bad_file))
    assert code == 1 and 'checksum' in err, err

    # USB root checks: clean vs forbidden files.
    usb = tmp / 'usb'
    usb.mkdir()
    (usb / 'Stm32ud.bin').write_bytes(good.read_bytes())
    (usb / 'lsec6318update').write_bytes(b'updater')
    code, out, _ = run_cli('inspect-update', str(usb / 'Stm32ud.bin'), '--usb-dir', str(usb))
    assert code == 0 and 'USB FAIL' not in out, out

    # USB mismatch detection: different Stm32ud.bin on USB must fail.
    (usb / 'Stm32ud.bin').write_bytes(tag3g.read_bytes())
    code, out, _ = run_cli('inspect-update', str(good), '--usb-dir', str(usb))
    assert code == 1 and 'does not match' in out, out
    (usb / 'Stm32ud.bin').write_bytes(good.read_bytes())

    (usb / 'AllAppUpdateA13.bin').write_bytes(b'x')
    (usb / 'config.txt').write_bytes(b'x')
    (usb / 'rebootaftermcuupdate.txt').write_bytes(b'x')
    code, out, _ = run_cli('inspect-update', str(usb / 'Stm32ud.bin'), '--usb-dir', str(usb))
    assert code == 1 and out.count('FORBIDDEN') == 3, out


def test_inspect_capture(tmp):
    host_stream = (
        frame(b'\x01\xaa\x60')
        + frame(b'\x01\x00\x00')
        + frame(b'\xeb\x00\x01')
        + frame(b'\xec\x00\x00\x00\x02' + b'\xaa' * 256)
    )
    f0_confirmed = bytes([0xF0, 0x01, 0, 4, 2, 0, 1, 0, 0, 0x10, 0, 0, 0, 0, 10, 0, 0, 0, 0, 1, 0, 20, 0])
    mcu_stream = (
        frame(b'\xe02023.10.19 16:26:35 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT\x00')
        + frame(b'\xea\x00\x02')
        + frame(b'\xea\xf0\x05')
        + frame(f0_confirmed)
    )
    hf = tmp / 'host.bin'
    mf = tmp / 'mcu.bin'
    hf.write_bytes(host_stream)
    mf.write_bytes(mcu_stream)
    code, out, _ = run_cli('inspect-capture', '--host', str(hf), '--mcu', str(mf), '--frames')
    assert code == 0, out
    assert 'Trial prereq:      PASS' in out, out
    assert 'Update EC blocks:  1' in out, out
    assert 'Update succeeded:  yes (EA F0 05)' in out, out
    assert 'Trial report:      CONFIRMED' in out, out
    assert '2023.10.19 16:26:35 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT' in out, out

    # Hex input mode.
    hx = tmp / 'host.hex.txt'
    hx.write_text(' '.join('%02x' % b for b in frame(b'\x01\xaa\x56')))
    code, out, _ = run_cli('inspect-capture', '--host', str(hx), '--hex')
    assert code == 0 and 'Host up (60/56):   yes' in out and 'Trial prereq:      INCOMPLETE' in out, out

    # CAN-box 0xE9 capture decoding, ACK count, and stuck-key repeat detection.
    can_host = frame(b'\x67\x00\x96\x00') + frame(b'\x61\x12\x34') + frame(b'\xe9\xff')
    key = bytes([0xE9, 0x2E, 0x20, 0x02, 0x01, 0x01, 0xDB])
    bad = bytes([0xE9, 0x2E, 0x20, 0x02, 0x01, 0x01, 0x00])
    can_mcu = frame(key) * 3 + frame(bad)
    ch, cm = tmp / 'can_host.bin', tmp / 'can_mcu.bin'
    ch.write_bytes(can_host)
    cm.write_bytes(can_mcu)
    code, out, _ = run_cli('inspect-capture', '--host', str(ch), '--mcu', str(cm))
    assert code == 0 and 'crc_ok=3 bad=1' in out and 'acks=1' in out and 'stuck_repeats=1' in out, out
    assert '38400' in out and '1234' in out, out


def test_inspect_dump(tmp):
    dump = bytearray(b'\xff' * 65536)
    struct.pack_into('<II', dump, 0x0000, 0x20002000, 0x08000101)
    app = make_stock_update(b'2023.10.19 16:26:35 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT')[:-1]
    dump[0x2000:0x2000 + len(app)] = app
    struct.pack_into('<II', dump, 0xF000 + 2 * 512, 0x0000EEEE, 0)
    d1, d2 = tmp / 'd1.bin', tmp / 'd2.bin'
    d1.write_bytes(bytes(dump))
    d2.write_bytes(bytes(dump))
    code, out, _ = run_cli('inspect-dump', str(d1), str(d2))
    assert code == 0 and 'IDENTICAL' in out and 'page 2 (active)' in out and 'Stage 3:    GO' in out, out

    dump[0x10] ^= 0xFF
    d2.write_bytes(bytes(dump))
    code, out, _ = run_cli('inspect-dump', str(d1), str(d2))
    assert code == 1 and 'MISMATCH' in out and 'Stage 3:    NO-GO' in out, out


def test_inspect_apk(tmp):
    apk = tmp / 'com.syu.ms.apk'
    dex = b'dex\n035\x00/dev/ttyS2\x00ro.fyt.platform\x00ro.fyt.mcu_type\x00E60\x00\x01\xaa\x60\x01\xaa\x56\xeb\x00\x01'
    with zipfile.ZipFile(apk, 'w') as zf:
        zf.writestr('classes.dex', dex)
    code, out, _ = run_cli('inspect-apk', str(apk))
    assert code == 0 and '01 AA 60=1' in out and 'EB 00 01=1' in out and 'E60=1' in out, out

    empty_apk = tmp / 'empty.apk'
    with zipfile.ZipFile(empty_apk, 'w') as zf:
        zf.writestr('AndroidManifest.xml', b'x')
    code, _, err = run_cli('inspect-apk', str(empty_apk))
    assert code == 1 and 'no classes*.dex' in err, err


def test_stamp_variant(tmp):
    # Synthetic OpenFYT image with valid OFCK CRC-32.
    img = bytearray(b'\xff' * 0x1000)
    struct.pack_into('<II', img, 0, 0x20002000, 0x08002101)
    img[0x200:0x200 + len(FAMILY) + 3] = FAMILY + b'*.*'
    img[0x240:0x248] = b'FYT-3000'
    ver = b'OpenFYT 0.1 NOR_53_L7870_N32'
    img[0x280:0x280 + len(ver) + 1] = ver + b'\x00'
    img[CHECK_AT:CHECK_AT + 8] = MAGIC + len(img).to_bytes(4, 'little')
    crc = zlib.crc32(img[:CHECK_END - 4] + img[CHECK_END:])
    img[CHECK_END - 4:CHECK_END] = crc.to_bytes(4, 'little')
    base = tmp / 'openfyt_nor.bin'
    base.write_bytes(bytes(img) + bytes([~sum(img) & 0xFF]))

    # Explicit --variant SHTU --e60.
    out_shtu = tmp / 'openfyt_shtu.bin'
    code, out, _ = run_cli('stamp-variant', str(base), '--variant', 'SHTU', '--e60', '-o', str(out_shtu))
    assert code == 0 and 'FYT.SHTU.*' in out and 'SHTU_53_L7870_N32P48F64_3G_E60_V:0.4_OpenFYT' in out, out
    code, out, _ = run_cli('inspect-update', str(out_shtu))
    assert code == 0 and 'Variant:  SHTU' in out, out

    # Dynamic --match-stock against a stock SHTU image.
    stock_shtu = tmp / 'stock_shtu.bin'
    s = bytearray(make_stock_update(b'2025.06.16 11:54:57 SHTU_53_L7870_N32P48F64_3G_E60_V:1.0')[:-1])
    s[0x200:0x240] = b'N32G031.Page0_5K.Flash64K.FYT.SHTU.*'.ljust(64, b'\x00')
    stock_shtu.write_bytes(bytes(s) + bytes([~sum(s) & 0xFF]))
    out_match = tmp / 'openfyt_matched.bin'
    code, out, _ = run_cli('stamp-variant', str(base), '--match-stock', str(stock_shtu), '-o', str(out_match))
    assert code == 0 and 'FYT.SHTU.*' in out and 'SHTU_53_L7870_N32P48F64_3G_E60_V:0.4_OpenFYT' in out, out


def main():
    with tempfile.TemporaryDirectory() as d:
        tmp = Path(d)
        test_inspect_update_and_usb(tmp)
        test_inspect_capture(tmp)
        test_inspect_dump(tmp)
        test_inspect_apk(tmp)
        test_stamp_variant(tmp)
    print('bench_test: ok')


if __name__ == '__main__':
    main()
