import struct
import unittest

from decoder_layout import build_banner, inspect_layout


class LayoutTests(unittest.TestCase):
    def test_embedded_elf32_with_bss(self):
        ident = b'\x7fELF\1\1\1' + bytes(9)
        header = struct.pack('<HHIIIIIHHHHHH', 2, 40, 1, 0x8000001, 52, 0, 0, 52, 32, 1, 0, 0, 0)
        segment = struct.pack('<IIIIIIII', 1, 84, 0x8000000, 0x8000000, 4, 12, 5, 4)
        blob = b'abc' + ident + header + segment + b'code'
        elf, = inspect_layout(blob)['elf_images']
        self.assertEqual((elf['offset'], elf['architecture'], elf['entry']), (3, 'Arm', '0x8000001'))
        self.assertEqual(elf['segments'][0]['file_offset'], 87)
        self.assertEqual(elf['segments'][0]['memory_bytes'], 12)
        for end in (7, 23, 55, 86, len(blob) - 1):
            self.assertEqual(inspect_layout(blob[:end])['elf_images'], [])

    def test_big_endian_elf64(self):
        ident = b'\x7fELF\2\2\1' + bytes(9)
        header = struct.pack('>HHIQQQIHHHHHH', 2, 183, 1, 0x100000000, 64, 0, 0, 64, 56, 1, 0, 0, 0)
        segment = struct.pack('>IIQQQQQQ', 1, 5, 120, 0x100000000, 0, 4, 4, 4)
        elf, = inspect_layout(ident + header + segment + b'code')['elf_images']
        self.assertEqual((elf['format'], elf['architecture'], elf['entry']), ('ELF64', 'AArch64', '0x100000000'))

    def test_mz_needs_in_bounds_signature(self):
        blob = b'MZ' + bytes(58) + struct.pack('<I', 64) + b'PE\0\0'
        self.assertEqual(inspect_layout(blob)['pe_signatures'], [0])
        self.assertEqual(inspect_layout(blob[:-1])['rejected_mz'], 1)
        self.assertEqual(inspect_layout(blob[:60] + b'\xff'*4)['rejected_mz'], 1)

    def test_banner_requires_matching_label_and_valid_unique_timestamp(self):
        app = {"offset": 0, "build_label": "X V1.02.003ABC"}
        block = (b"X V1.02.003ABC\0* LIB 1.10.000 *\0LIN BUS BOARD\0"
                 b"Build:%s %s  *\r\n\0\0Jun  1 2023\x0018:29:19\0")
        image = bytes(272) + block
        self.assertEqual(build_banner(image, app), {
            "offset": 272, "timestamp": "2023-06-01T18:29:19",
            "library": "1.10.000", "board_text": "LIN BUS BOARD"})
        for bad in (image.replace(b"Jun  1", b"Jun 31"), image.replace(b"ABC", b"DEF"),
                    image[:-1], image + block):
            self.assertFalse(build_banner(bad, app))

    def test_public_bin_label_layout(self):
        blob = struct.pack("<60I", 0x20002000, 0x08000111, *([0x08000115] * 57), 0x9600)
        blob += bytes([255]) * 12 + b"Example 1.0".ljust(20, b"\0") + bytes(32)
        candidate, = inspect_layout(blob)["cortex_m_candidates"]
        self.assertEqual(candidate["handler_words"], 58)
        self.assertEqual(candidate["build_label"], "Example 1.0")
        self.assertNotIn("iap_label", candidate)
        self.assertEqual(candidate["word_at_ec"], "0x9600")

    def test_vector_candidate_and_false_positives(self):
        table = struct.pack('<4I', 0x20001000, 0x8010101, 0x8010105, 0x8010109) + bytes(48)
        self.assertEqual(inspect_layout(b'abc' + table)['cortex_m_candidates'][0]['offset'], 3)
        for bad in (table[:4] + b'\x00' + table[5:], table[:28] + b'x' + table[29:], table[:-1]):
            self.assertEqual(inspect_layout(bad)['cortex_m_candidates'], [])
