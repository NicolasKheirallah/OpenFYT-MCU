import unittest

import struct
import tempfile
import zipfile
from pathlib import Path

from decoder_image import (anchors, matches, read_reference, describe, inspect_pair,
                           candidate_evidence, prefix_comparison, release_token)


class DecoderImageTests(unittest.TestCase):
    def setUp(self):
        self.image = bytes(range(64)) + b'\xfb' * 8200 + bytes(range(64, 128))
        self.samples = list(anchors(self.image))

    def test_archive_name_does_not_prove_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "download"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("example.UPDE", self.image)
            data, meta = read_reference(path)
            self.assertEqual(data, self.image)
            self.assertIn("zip_crc32", meta)
            info = describe(data)
            self.assertNotIn("candidate", info)
            self.assertEqual(info["compatibility"], "unverified")
            self.assertEqual(info["uniform_runs"], [{"offset": 64, "bytes": 4032, "value": "fb"}])
            with zipfile.ZipFile(path, "a") as archive:
                archive.writestr("other.UPDE", b"other")
            with self.assertRaises(ValueError):
                read_reference(path)

    def test_prefix_reads_require_matching_region_and_copy_calls(self):
        data = bytearray(1600)
        struct.pack_into("<4I", data, 0, 0x20001000, 0x08000041, 0x08000045, 0x08000049)
        struct.pack_into("<16I", data, 1152, 0x20001400, 0x08000501, *([0x08000505]*14))
        data[1276:1280] = bytes.fromhex("4022 00a9")
        data[1326:1378] = bytes.fromhex(
            "4022 017b 84f8b810 417b 84f8b910 817b 84f8ba10 c17b 84f8bb10 "
            "017c 84f8bc10 417c 84f8bd10 817c c07c 84f8be10 84f8bf00 00a9")
        for pc, pool in [(1280, 1536), (1378, 1540)]:
            struct.pack_into("<4H", data, pc, 0xf8df, pool-((pc+4)&~3),
                             0xf000, 0xf800 | ((1500-pc-8)//2))
        data[1500:1518] = bytes.fromhex("5208 05d0 30f8023b 21f8023b 521e f9d1 7047")
        struct.pack_into("<II", data, 1536, 0x08000080, 0x080002c0)
        update = bytes(len(data)-128)
        data[64:88] = bytes.fromhex("084c 00f0 01f8 00f0 01f8 2068 10f1010f 04bf e088 b0f5005f")
        struct.pack_into("<I", data, 100, 0x0800047c)
        tail = inspect_pair(update, data)["prefix_tail_read"]
        self.assertEqual((tail["prefix_offset"], tail["observed"]), (1020, 0))
        data[76] ^= 1
        self.assertNotIn("prefix_tail_read", inspect_pair(update, data))
        reads = inspect_pair(update, data)["prefix_reads"]
        self.assertEqual([(r["prefix_offset"], r["width"]) for r in reads], [(0, 64), (576, 64)])
        for index in (128, 1276, 1326, 1384, 1500, 1540):
            changed = data.copy()
            changed[index] ^= 1
            self.assertNotIn("prefix_reads", inspect_pair(update, changed))

    def test_paired_bin_archive(self):
        boot = struct.pack("<4I", 0x20001000, 0x08000041, 0x08000045, 0x08000049) + bytes(112)
        prefix = bytes(range(64))
        app = struct.pack("<16I", 0x20001400, 0x08000101, *([0x08000105] * 14)) + bytes(64)
        update = prefix + bytes(128)
        binary = boot + prefix + app
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "pair.zip"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("a.BIN", binary)
                archive.writestr("a.upde", update)
            data, meta = read_reference(path)
        self.assertEqual(data, update)
        pair = meta["paired_bin"]
        self.assertEqual(pair["matching_prefix_offset"], 128)
        self.assertEqual(pair["inferred_prefix_bytes"], 64)
        self.assertEqual(pair["layout"]["cortex_m_candidates"][1]["reset_file_offset"], 256)
        other = inspect_pair(bytes(len(update)), binary)
        self.assertNotIn("matching_prefix_offset", other)
        self.assertNotIn("startup_sha256", other)

    def test_mismatched_names(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "mismatch.zip"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("a.BIN", self.image)
                archive.writestr("b.UPDE", self.image)
            with self.assertRaises(ValueError):
                read_reference(path)

    def test_prefix_comparison(self):
        self.assertEqual(prefix_comparison(b"", bytes(1024)), {"status": "too_short"})
        self.assertTrue(prefix_comparison(bytes(1025), bytes(1024) + b"x")["equal"])
        result = prefix_comparison(bytes(1024), bytes(256) + b"abc" + bytes(765))
        self.assertEqual(result["changed_ranges_half_open"], [[256, 259]])
        self.assertEqual(result["changed_bytes"], 3)
        result = prefix_comparison(bytes(1024), b"a\0" * 512)
        self.assertEqual(result["omitted_ranges"], 480)

    def test_candidate_checks_are_independent(self):
        boot = struct.pack("<4I", 0x20001000, 0x08000041, 0x08000045, 0x08000049) + bytes(112)
        prefix = bytes(range(256)) * 4
        app = struct.pack("<60I", 0x20002000, 0x08000591, *([0x08000595] * 57), 38400)
        app += bytes(12) + b"AB V2.00.100BYPS".ljust(20, b"\0") + bytes(32)
        binary = boot + prefix + app
        update = prefix + bytes(len(app))
        label = "AB_V2.00.100BYPS_240101.UPDE"
        hit = candidate_evidence(update, label, binary)
        self.assertTrue(hit["size_agrees"] and hit["version_agrees"] and hit["prefix_agrees"])
        self.assertEqual(hit["compatibility"], "unverified")
        miss = candidate_evidence(update, "AB_V2.00.101BYPS.UPDE", binary)
        self.assertFalse(miss["version_agrees"])
        self.assertTrue(miss["prefix_agrees"])
        self.assertIsNone(candidate_evidence(update, "unknown", binary)["version_agrees"])
        self.assertIsNone(release_token("V1.01.102XYZ_D2.02.103XYZ"))
        self.assertEqual(candidate_evidence(update, label, boot)["status"], "unrecognized_layout")

    def test_release_date_independent_of_version(self):
        boot = struct.pack("<4I", 0x20001000, 0x08000041, 0x08000045, 0x08000049) + bytes(220)
        boot += b"SS-V2.08".ljust(20, b"\0")
        app = struct.pack("<60I", 0x20002000, 0x08000611, *([0x08000615] * 57), 38400)
        label = b"AB V2.00.100BYPS"
        app += bytes(12) + label.ljust(20, b"\0") + bytes(64)
        app += label + b"\0Build:%s %s  *\r\n\0Apr 20 2026\x0012:00:00\0"
        binary = boot + bytes(1024) + app
        for suffix, expected in [("_260420", True), ("_260421", False), ("", None),
                                 ("_260420_260421", None)]:
            check = candidate_evidence(bytes(1024 + len(app)), "AB_V2.00.100BYPS" + suffix + ".UPDE", binary)
            self.assertTrue(check["version_agrees"])
            self.assertEqual(check["startup_label"], "SS-V2.08")
            self.assertIs(check["date_agrees"], expected)
            self.assertEqual(check["compatibility"], "unverified")

    def test_unaligned_exact(self):
        self.assertEqual(matches(b'x' * 13 + self.image + b'y', self.image, self.samples),
                         {"exact_offset": 13})

    def test_missing_header(self):
        self.assertEqual(matches(self.image[64:], self.image, self.samples),
                         {"partial_only": {len(self.image) - 48: len(self.image) - 112}})

    def test_constant_padding(self):
        self.assertEqual([offset for offset, _ in self.samples], [0, len(self.image) - 48])
        self.assertIsNone(matches(b'\xfb' * 10000, self.image, self.samples))

    def test_repeated_header(self):
        self.assertEqual(list(anchors(self.image * 2)), [])


if __name__ == "__main__":
    unittest.main()
