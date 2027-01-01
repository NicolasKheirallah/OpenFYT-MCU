"""Negative controls for the budget checker, using a fresh ARM ELF32 image."""
import struct
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'workflows'))
from check_flash_budget import elf_sections


def test(path):
    elf_sections(path)
    data = path.read_bytes()
    shoff, = struct.unpack_from('<I', data, 32)
    stride, _, names = struct.unpack_from('<HHH', data, 46)
    with tempfile.TemporaryDirectory() as work:
        bad = Path(work) / 'invalid.elf'
        for offset in (None, 32, shoff + names * stride + 16, shoff + stride):
            sample = bytearray(data)
            if offset is None:
                del sample[48:]
            else:
                struct.pack_into('<I', sample, offset, len(data) + 1)
            bad.write_bytes(sample)
            try:
                elf_sections(bad)
            except ValueError:
                continue
            raise AssertionError(f'accepted damaged ELF at {offset}')


if __name__ == '__main__':
    test(Path(sys.argv[1]))
