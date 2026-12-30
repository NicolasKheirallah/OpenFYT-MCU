import struct
import unittest

from decoder_targets import _output_selector, _can_modes, _expand_runs, _initial_output, _lin_selection, _control_pair, _reset_probe, transceiver_diagnostics


def diagnostic(data, pc, label):
    address = len(data)
    delta = address - ((pc + 4) & ~3)
    struct.pack_into("<HH", data, pc, 0xf20f, (delta >> 8) << 12 | (delta & 255))
    data.extend(label.encode("ascii") + b"\0")


class DiagnosticsTest(unittest.TestCase):
    def test_mode_requires_common_selector_and_all_branches(self):
        data = bytearray(160)
        data[:8] = bytes.fromhex("1f49 0870 5528 0cd1")
        data[34:38] = bytes.fromhex("aa28 11d1")
        data[92:100] = bytes.fromhex("0848 0078 5528 08bf")
        data[104:110] = bytes.fromhex("05d0 aa28 0cbf")
        struct.pack_into("<I", data, 128, 0x20002233)
        for pc, label in [(100, "High"), (110, "Fault-tolerant"), (114, "Det...")]:
            diagnostic(data, pc, "CAN: " + label + "\r\n")
        calls = {32: [24, 84], 48: [56]}
        modes = _can_modes(data, 0, calls)
        self.assertEqual([(m["call_offset"], m["label"]) for m in modes],
                         [(24, "High"), (56, "Fault-tolerant"), (84, "Det...")])
        self.assertFalse(_can_modes(data, 0, {32: [24], 48: [56]}))
        data[92] = 9
        self.assertFalse(_can_modes(data, 0, calls))

    def test_reset_switch_requires_referenced_labels(self):
        for switch, first, stride in [("20b1 0128 05d0 0328 06d0 08e0", 24, 6),
                                      ("0028 04d0 0128 07d0 0328 0ad0 0ee0", 26, 10)]:
            data = bytearray(80)
            data[8:12] = bytes.fromhex("00f0 18f8")
            code = bytes.fromhex(switch)
            data[12:12+len(code)] = code
            diagnostic(data, 0, "MCU Reset By: Transcevier ")
            for i, label in enumerate(["POWER ON", "WAKEUP", "NORMAL", "UNKNOW STATE"]):
                diagnostic(data, first+i*stride, label+"\r\n")
            self.assertEqual(transceiver_diagnostics(data, 0)["reset_labels"]["3"], "NORMAL")
            data[first] = 0
            self.assertIsNone(transceiver_diagnostics(data, 0))

    def test_control_pair_follows_register_writers(self):
        data = bytearray(96)
        data[:34] = bytes.fromhex(
            "80b5 4ff40041 dff84800 00f019f8 1021 dff84000 00f016f8 "
            "dff82c00 0121 0170 01bd")
        data[64:72] = bytes.fromhex("0161 7047 4161 7047")
        struct.pack_into("<I", data, 72, 0x20000020)
        struct.pack_into("<II", data, 80, 0x40010800, 0x40010c00)
        self.assertEqual(_control_pair(data, 0)["levels"], {"PA15": 1, "PB4": 0})
        data[68] = 1
        self.assertEqual(_control_pair(data, 0)["levels"], {"PA15": 1, "PB4": 1})
        data[68] = 0
        self.assertIsNone(_control_pair(data, 0))

    def test_reset_probe_requires_same_reader_and_status_byte(self):
        data = bytearray(192)
        gpio = dict(wake_check_offset=8, wake_input="PA7", output_writes=[
            dict(state=3, offset=144, state_address=0x20000020),
            dict(state=2, offset=148, state_address=0x20000020)])
        data[:8] = bytes.fromhex("dff8 7400 0078 7047")
        data[56:60] = bytes.fromhex("dff8 3c40")
        struct.pack_into("<I", data, 120, 0x20000021)
        for pc, dest in [(8, 152), (42, 144), (60, 152), (74, 148), (84, 152)]:
            struct.pack_into("<HH", data, pc, 0xf000, 0xf800 | ((dest-pc-4)//2))
        data[64:74] = bytes.fromhex("0028 02d1 0020 2070 10bd")
        data[88:102] = bytes.fromhex("0028 02d1 0120 2070 10bd 0320 2070")
        result = _reset_probe(data, 0, 0, gpio)
        self.assertEqual(result["reset_codes"], {"low": 0, "high_low": 1, "high_high": 3})
        for offset in (58, 66, 76, 86, 92, 98, 120):
            damaged = data.copy()
            damaged[offset] ^= 1
            self.assertIsNone(_reset_probe(damaged, 0, 0, gpio), offset)

    def test_lin_selection_requires_both_gates_and_output_write(self):
        data = bytearray(960)

        def put(pc, code):
            raw = bytes.fromhex(code)
            data[pc:pc+len(raw)] = raw

        for pc, dest in [(86, 110), (90, 300), (150, 800), (170, 800), (196, 800),
                         (348, 700), (400, 730), (614, 730), (724, 800), (736, 900)]:
            struct.pack_into("<HH", data, pc, 0xf000, 0xf800 | ((dest-pc-4)//2))
        put(174, "2020 adf80000 0320 8df80200 1020 8df80300 00a9 2046")
        put(300, "2021 dff81000 00f0 01b8 0000 0161 7047")
        struct.pack_into("<I", data, 320, 0x40010800)
        put(404, "0028 01d0 fff7 4dff")
        put(618, "0028 03d0")
        diagnostic(data, 622, "*      LIN BUS BOARD!!!!!!!!    *\r\n")
        put(700, "80b5 2020 adf80000 0120 8df80200 4820 8df80300 00a9 0748")
        put(730, "80b5 2021 0448")
        put(740, "401e 8041 c00f 02bd")
        struct.pack_into("<I", data, 752, 0x40010800)
        put(866, "ce78 482e 00d1 0461 521c 082a e6d3 0560")
        put(900, "0022 8068 0842 00d0 0122 1046 7047")
        self.assertEqual(_lin_selection(data, 0, 200)["select_level"], 0)
        for offset in (174, 309, 312, 406, 616, 740, 752, 868, 968):
            damaged = data.copy()
            damaged[offset] ^= 1
            self.assertIsNone(_lin_selection(damaged, 0, 200), offset)

    def test_signed_startup_runs(self):
        self.assertEqual(_expand_runs(bytes.fromhex("80aa ffbb 01ccdd"), 131),
                         b"\xaa"*128 + b"\xbb\xcc\xdd")
        for stream, size in [("ff", 1), ("0100", 2), ("fe01", 1), ("ff01", 2)]:
            self.assertIsNone(_expand_runs(bytes.fromhex(stream), size))

    def test_startup_output_requires_matching_ram_and_exact_length(self):
        data = bytearray(256)
        data[138:152] = bytes.fromhex("07f801bb baf1000f 0ad5 1af1010a e8d1")
        struct.pack_into("<i6I", data, 196, -195, 2, 2, 24, 11, 0x20000000, 12)
        data[232:243] = bytes.fromhex("fc00 07 04000000 00080140")
        self.assertEqual(_initial_output(data, 0, 0x20000004)["initial_pin"], "PA2")
        self.assertIsNone(_initial_output(data, 0, 0x20000000))
        for pos in (138, 196, 212, 220, 235, 240):
            damaged = data.copy()
            damaged[pos] ^= 1
            self.assertIsNone(_initial_output(damaged, 0, 0x20000004))

    def test_paired_output_selector(self):
        data = bytearray(560)

        def put(pc, code):
            raw = bytes.fromhex(code)
            data[pc:pc+len(raw)] = raw

        put(0, "7e4a 0028 03d0 2021 1046")
        put(14, "2021 1046")
        put(114, "2020 adf80000 1020 8df80300 00a9 2046")
        put(328, "80b5 2d48 0078 0128 02d0 0228 07d0 0de0")
        put(344, "0120 fff7 b1ff 0020 bde8 0240 4ce7")
        put(358, "0020 fff7 aaff 0120 bde8 0240 45e7")
        put(372, "0020 fff7 a3ff 0020 bde8 0240 3ee7")
        put(420, "174c 0049 0978 0843 02d0 0220 6071 0ae0")
        put(442, "0978 0843 02d0 0120 6071 01e0 0420 6071")
        struct.pack_into("<III", data, 508, 0x40010c00, 0x20001079, 0x20001074)
        put(520, "0161 7047 4161 7047")
        for pc, dest in [(10, 520), (18, 524), (130, 540)]:
            struct.pack_into("<HH", data, pc, 0xf000, (0xf800 if pc == 130 else 0xb800)
                             | ((dest-pc-4)//2))
        result = _output_selector(data, 0, 192, 540)
        self.assertEqual(result["levels"]["2"], {"selected_output": 0, "PB5": 1})
        for offset in (6, 114, 344, 364, 384, 432, 512, 520):
            damaged = data.copy()
            damaged[offset] ^= 1
            self.assertIsNone(_output_selector(damaged, 0, 192, 540), offset)


class HeaderReadTests(unittest.TestCase):
    def test_application_selectors(self):
        from decoder_targets import header_reads
        data = bytearray(600)
        app = dict(offset=256, assumed_base="0x8000000")
        data[294:300] = bytes.fromhex("6068 0128 16d1")
        data[320:332] = bytes.fromhex("dff8 4c00 1422 2946 00f0 32f8")
        data[346:350] = bytes.fromhex("0928 0fd1")
        data[372:382] = bytes.fromhex("0748 2cc8 04f14c01 2cc1")
        struct.pack_into("<II", data, 400, 0x080001fc, 0x080001f0)
        data[432:450] = bytes.fromhex("5208 05d0 30f8023b 21f8023b 521e f9d1 7047")
        self.assertEqual(header_reads(data, app)["iap_label"]["selector"], 9)
        for i in [296, 324, 346, 374, 400, 404, 432]:
            changed = data.copy()
            changed[i] ^= 1
            self.assertIsNone(header_reads(changed, app))

    def test_startup_copy_uses_same_byte_loop(self):
        from decoder_targets import header_reads
        data = bytearray(600)
        app = dict(offset=256, assumed_base="0x8000000")
        data[66:94] = bytes.fromhex("1422 04f22441 dff83400 00f028f8 dff83000 1422 04f24441 00f021f8")
        struct.pack_into("<II", data, 128, 0x080000ec, 0x080001fc)
        data[160:180] = bytes.fromhex("10b5 0023 03e0 1c5c 5c54 5b1c dbb2 9342 f9db 10bd")
        self.assertEqual(header_reads(data, app)["startup_label"]["width"], 20)
        data[78] ^= 1
        self.assertIsNone(header_reads(data, app))


class StartupTableTests(unittest.TestCase):
    def test_only_single_pin_masks(self):
        from decoder_targets import _single_pin
        for mask, pin in [(1, "PB0"), (0x8000, "PB15"), (0, None), (0xffff, None), (3, None)]:
            self.assertEqual(_single_pin(struct.pack("<II", mask, 0x40010c00), 0), pin)
        self.assertIsNone(_single_pin(struct.pack("<II", 1, 0x40006400), 0))
        self.assertIsNone(_single_pin(bytes(7), 0))

    def test_table_driven_reset(self):
        from decoder_targets import _startup_gpio
        data = bytearray(512)

        def put(pc, code):
            raw = bytes.fromhex(code)
            data[pc:pc+len(raw)] = raw

        put(0, "dff8 f801 90f85100 7047")
        put(16, "0ff2 ac10")
        put(64, "f0b5 81b0 b0e8ee50 dff8 b041 a4e8ee50 203c 2089 10b9")
        put(92, "218a 11b9")
        put(102, "94f84520 2388 8bb9")
        put(146, "012a 05d0 6069 032a 11d1")
        put(196, "2189 e068")
        put(204, "0320 84f85000")
        put(220, "2188 6068")
        put(228, "98b1 218a 6069")
        put(238, "2189 e068")
        put(246, "0220 84f85000")
        put(258, "2188 6068")
        put(266, "20b9 0120 84f85100 01b0 f0bd 0320 84f85100")
        put(320, "8068 0022 0842 18bf 0122 1046 7047 0161 7047 4161 7047")
        for pc, dest in [(20, 64), (192, 334), (200, 338), (224, 320),
                         (234, 338), (242, 338), (262, 320)]:
            struct.pack_into("<HH", data, pc, 0xf000, 0xf800 | ((dest-pc-4)//2))
        struct.pack_into("<6I", data, 448, 1, 0x40010c00, 8192, 0x40011000, 32768, 0x40010800)
        struct.pack_into("<I", data, 508, 0x20000000)
        result = _startup_gpio(data, 0, 0)
        self.assertEqual(result["state_3_levels"], {"PC13": 0, "PA15": 1})
        self.assertEqual(result["status_input"], "PB0")
        for offset in (18, 74, 224, 266, 334, 448, 457):
            changed = data.copy()
            changed[offset] ^= 1
            self.assertIsNone(_startup_gpio(changed, 0, 0))


class PortMaskTests(unittest.TestCase):
    def test_requires_both_driver_halves_and_matching_ports(self):
        from decoder_targets import _port_masks
        data = bytearray(640)
        struct.pack_into("<6I", data, 0, 65535, 0x40010c00, 65535, 0x40011000, 32768, 0x40010800)
        for pc, dest in [(178, 200), (264, 400), (284, 400), (304, 400)]:
            struct.pack_into("<HH", data, pc, 0xf000, 0xf800 | ((dest-pc-4)//2))
        struct.pack_into("<I", data, 320, 0x20000000)
        for pc, raw in [(244, "dff84840"), (248, "2089 adf80000 00a9 1020 8df80300 e068"),
                        (268, "208a adf80000 00a9 1020 8df80300 6069"),
                        (288, "2088 adf80000 00a9 0420 8df80300 6068"),
                        (420, "0c88 e5b2 2db3 d0f800c0"), (440, "0eea0408 f045 15d1"),
                        (492, "521c 082a dfd3 c0f800c0 ff2c 28dd d0f804c0"),
                        (516, "02f10807 05fa07f7 be46 0eea0408 f045 15d1"),
                        (578, "521c 082a ddd3 c0f804c0")]:
            code = bytes.fromhex(raw)
            data[pc:pc+len(code)] = code
        result = _port_masks(data, 0, 32, 0x20000000)
        self.assertEqual((result["control_pin"], result["status_test"]), ("PA15", "any_high"))
        for pos in (0, 12, 16, 246, 288, 440, 516, 578):
            damaged = data.copy()
            damaged[pos] ^= 1
            self.assertIsNone(_port_masks(damaged, 0, 32, 0x20000000))


class TailCounterTests(unittest.TestCase):
    def test_requires_matching_counter_and_both_step_calls(self):
        from decoder_targets import _tail_counter
        data = bytearray(0x1400)
        for pc, raw in [
            (0x1f4, "dff8 c803"), (0x1fc, "0168 08f2fc35 0902 090a 6961"),
            (0x20e, "dff8 b4a3"), (0x21c, "0468 14f1010f 04d1 daf80040 2402 240a 6c61"),
            (0x2a0, "6869 b0f5806f 15d1 dff82003 6862 dff80803 a862"),
            (0x362, "6869 70b9"), (0x39e, "00f0 d4f8"), (0x4b4, "00f0 49f8"),
            (0x4ba, "6b69 73b9"), (0x54a, "686a 4030 6862 a86a 4030 a862 6869 4038 6861 7047")
        ]:
            code = bytes.fromhex(raw)
            data[pc:pc+len(code)] = code
        struct.pack_into("<6I", data, 0x5b8, 0x0801fc00, 0, 0x080013fc,
                         0x0801fffc, 0, 0x08001000)
        result = _tail_counter(data, 0x1000)
        self.assertEqual((result["counter_bits"], result["step_bytes"]), (24, 64))
        for pos in (0x202, 0x224, 0x2a2, 0x362, 0x39e, 0x4b4, 0x558, 0x5c4):
            changed = data.copy()
            changed[pos] ^= 1
            self.assertIsNone(_tail_counter(changed, 0x1000))
