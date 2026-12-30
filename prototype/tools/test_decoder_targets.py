import struct
import unittest

from decoder_targets import annotate_rate, target_checks


def fixture(wide):
    data = bytearray(256)

    def literal(at, reg, address):
        delta = address - ((at + 4) & ~3)
        if wide:
            struct.pack_into("<HH", data, at, 0xf8df, reg << 12 | delta)
        else:
            struct.pack_into("<H", data, at, 0x4800 | reg << 8 | delta // 4)

    literal(0, 0, 128)
    mask = 14 if wide else 8
    literal(mask - (4 if wide else 2), 2, 132)
    data[mask:mask+14] = bytes.fromhex("4860 00f07f43 1268 8a60 b3f1a06f")
    data[mask+14:mask+16] = bytes.fromhex("06d1" if wide else "08d1")
    project = 48 if wide else 46
    data[project:project+4] = bytes.fromhex("b0f1806f")
    struct.pack_into("<II", data, 128, 0x1ffff7f0, 0xe0042000)
    pairs = [(30, 5), (54, 3)] if wide else [(24, 5), (30, 4), (52, 3), (58, 1)]
    for i, (offset, suffix) in enumerate(pairs):
        addr = 136 + i * 4
        literal(offset, 0, addr)
        struct.pack_into("<I", data, addr, 0x700301c0 + suffix)
        struct.pack_into("<H", data, offset + (4 if wide else 2), 0x4282)
    return data


class TargetTests(unittest.TestCase):
    def test_project_and_pid(self):
        for wide, count in [(True, 2), (False, 4)]:
            data = fixture(wide)
            checks, = target_checks(data)
            parts = checks["compared_targets"]
            self.assertEqual(len(parts), count)
            self.assertEqual(parts[0]["part"], "AT32F415CBT7")
            self.assertEqual(parts[0]["sram_options_kib"], [32])
            self.assertEqual(parts[-1]["sram_options_kib"], [16, 32, 64])
            self.assertTrue(all(t["flash_kib"] == 128 for t in parts))
            self.assertFalse(target_checks(data[:138]))
            data[128] = 0
            self.assertFalse(target_checks(data))

    def test_ambiguous_pid_without_project(self):
        data = fixture(True)
        struct.pack_into("<I", data, 140, 0x700301c5)
        self.assertFalse(target_checks(data))
        self.assertFalse(target_checks(data[128:]))

    def test_baud_needs_reference(self):
        data = bytearray(400)
        app = dict(offset=0, assumed_base="0x8000000", handler_words=58)
        struct.pack_into("<I", data, 236, 38400)
        annotate_rate(data, app)
        self.assertNotIn("serial_baud_setting", app)
        struct.pack_into("<HH", data, 280, 0xf8df, 36)
        data[284:292] = bytes.fromhex("0468 01e0 4ff4e134")
        struct.pack_into("<I", data, 320, 0x080000ec)
        annotate_rate(data, app)
        self.assertEqual(app["serial_baud_setting"], 38400)


class PeripheralTests(unittest.TestCase):
    def test_bl_targets(self):
        from decoder_targets import _thumb_call
        self.assertEqual(_thumb_call(bytes.fromhex("00f0 01f8 0000 0000"), 0), 6)
        self.assertEqual(_thumb_call(bytes.fromhex("0000 0000 fff7 fcff"), 4), 0)
        self.assertIsNone(_thumb_call(bytes.fromhex("00f0 01f8"), 0))
        self.assertIsNone(_thumb_call(bytes(8), 0))

    def test_can_requires_gpio_and_controller_references(self):
        from decoder_targets import peripheral_evidence
        data = bytearray(512)
        def put(offset, words):
            code = bytes.fromhex(words)
            data[offset:offset+len(code)] = code
        put(0, "dff8 8c51")
        put(20, "4ff48070 adf80000 4820")
        put(36, "00f0 82f8")
        put(40, "4ff40070 adf80000 00a9 1820")
        put(58, "00f0 77f8")
        put(212, "00f0 14f8")
        put(258, "dff8 9020 1368 23f00203 43f00103 1360")
        struct.pack_into("<II", data, 400, 0x40010c00, 0x40006400)
        can, = peripheral_evidence(data, 0)
        self.assertEqual((can["peripheral"], can["rx"], can["tx"]), ("CAN1", "PB8", "PB9"))
        for index in (212, 400, 404):
            changed = data.copy()
            changed[index] ^= 1
            self.assertFalse(peripheral_evidence(changed, 0))

    def test_lin_enable_and_baud_divider_required(self):
        from decoder_targets import peripheral_evidence
        data = bytearray(512)
        def put(offset, words):
            code = bytes.fromhex(words)
            data[offset:offset+len(code)] = code
        put(0, "4ff41650 0190 0020 0290")
        put(26, "dff8 7441 01a9 2046 00f0 2df8")
        put(46, "0121 2046 00f0 65f8")
        put(212, "b0fb f1f0")
        put(248, "2081")
        put(256, "0029 018a 03d0 41f48041 0182 7047")
        struct.pack_into("<I", data, 400, 0x40004400)
        lin, = peripheral_evidence(data, 0)
        self.assertEqual((lin["mode"], lin["baud_setting"]), ("LIN", 9600))
        self.assertNotIn("break_detection_bits", lin)
        for index in (212, 248, 262, 400):
            changed = data.copy()
            changed[index] ^= 1
            self.assertFalse(peripheral_evidence(changed, 0))


class CanTimingTests(unittest.TestCase):
    def test_controller_timing_requires_register_write(self):
        from decoder_targets import _can_timing
        data = bytearray(512)
        data[14:32] = bytes.fromhex("0320 8df80c00 8df80d00 0820 adf80e00 01a8")
        data[222:242] = bytes.fromhex("037a 41ea0341 437a 41ea0351 4089 401e 0843 d061")
        path, = _can_timing(data, 0, 32, 64)
        self.assertEqual(path["clock_cycles_per_bit"], 72)
        self.assertNotIn("nominal_bps", path)
        data[240] = 0
        self.assertFalse(_can_timing(data, 0, 32, 64))

    def test_shared_timing_requires_same_state(self):
        from decoder_targets import _can_timing
        data = bytearray(768)
        data[0:4] = bytes.fromhex("dff8 fc40")
        data[190:216] = bytes.fromhex("94f84600 8df80c00 94f84700 8df80d00 94f84800 adf80e00 01a8")
        data[486:506] = bytes.fromhex("037a 41ea0341 437a 4089 41ea0351 401e 0843 d061")
        data[64:68] = bytes.fromhex("dff8 c0c0")
        data[74:86] = bytes.fromhex("8cf84610 8cf84720 8cf84830")
        data[20:34] = bytes.fromhex("0320 0090 2023 0322 0146 00f0 0ff8")
        data[40:56] = bytes.fromhex("0a20 0090 0321 3023 0322 0846 00f0 04f8")
        struct.pack_into("<II", data, 256, 0x20000000, 0x20000000)
        paths = _can_timing(data, 0, 216, 320)
        self.assertEqual([x["clock_cycles_per_bit"] for x in paths], [288, 432])
        data[260] = 4
        self.assertFalse(_can_timing(data, 0, 216, 320))

    def test_clock_requires_pll_and_prescaler_targets(self):
        from decoder_targets import _can_clock
        data = bytearray(640)
        def put(at, pattern):
            blob = bytes.fromhex(pattern)
            data[at:at+len(blob)] = blob
        put(24, "0020")
        put(64, "4ff4e011 4ff48030")
        put(36, "4ff48060")
        put(88, "0028 fad0 0220")
        put(102, "0828 fbd1")
        for pc, dest, reg in [(26, 128, 1), (40, 160, 1), (72, 192, 2), (94, 224, 1)]:
            struct.pack_into("<HH", data, pc, 0xf000, 0xf800 | ((dest - pc - 4) // 2))
            struct.pack_into("<H", data, dest, 0x4800 | (reg << 8) | ((256 - dest - 4) // 4))
        put(130, "0a68 22f0f002")
        put(162, "0a68 22f4e062")
        put(194, "1368 23f47c13 1843 0843 1060")
        struct.pack_into("<III", data, 256, 0x40021004, 4000000, 8000000)
        self.assertEqual(_can_clock(data, 0)["nominal_apb1_hz"], 36000000)
        for index in (26, 36, 64, 94, 256, 264):
            broken = data.copy()
            broken[index] ^= 1
            self.assertIsNone(_can_clock(broken, 0))
