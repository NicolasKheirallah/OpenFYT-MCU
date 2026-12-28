"""Enforce the N32G031 application flash and RAM budgets on a built image.

    python3 .github/workflows/check_flash_budget.py <openfyt.bin> <openfyt.elf>

Only Python 3 stdlib is used. A violation exits nonzero with a message pointing to
docs/flash-budget.md, which records the authoritative baseline and limits.
"""
import struct
import sys
from pathlib import Path

FLASH_LIMIT = 47 * 1024      # 48,128 B release budget; 1 KiB of the 48 KiB app slot is held for fixes.
RAM_LIMIT = 8176             # 8 KiB SRAM minus 16 B reserved.
MIN_STACK = 1536             # ASSERT(_ebss + 1536 <= _stack) in target/n32g031/app/memory.ld.
DOC = 'docs/flash-budget.md'
SHT_NOBITS = 8
SHF_ALLOC = 2


def elf_sections(path):
    """Return [(name, addr, size, type, flags), ...] for a little-endian ELF32/ELF64 image."""
    data = path.read_bytes()
    if data[:4] != b'\x7fELF' or data[5] != 1:
        raise ValueError('not a little-endian ELF: %s' % path)
    bits = data[4]
    if bits == 2:
        shoff, = struct.unpack_from('<Q', data, 40)
        shentsize, shnum, shstrndx = struct.unpack_from('<HHH', data, 58)
        word, off_off, size_off = '<Q', 24, 32
    elif bits == 1:
        shoff, = struct.unpack_from('<I', data, 32)
        shentsize, shnum, shstrndx = struct.unpack_from('<HHH', data, 46)
        word, off_off, size_off = '<I', 16, 20
    else:
        raise ValueError('unsupported ELF class %d: %s' % (bits, path))
    if not shoff or not shnum or shstrndx >= shnum or shentsize < size_off + 8:
        raise ValueError('missing ELF section headers: %s' % path)

    def header(index):
        base = shoff + index * shentsize
        name, kind = struct.unpack_from('<II', data, base)
        addr, = struct.unpack_from(word, data, base + (16 if bits == 2 else 12))
        offset, = struct.unpack_from(word, data, base + off_off)
        size, = struct.unpack_from(word, data, base + size_off)
        flags, = struct.unpack_from('<I', data, base + (48 if bits == 2 else 8))
        return name, addr, size, kind, flags, offset

    str_head = header(shstrndx)
    strings = data[str_head[5]:str_head[5] + str_head[2]]
    result = []
    for index in range(shnum):
        name, addr, size, kind, flags, _ = header(index)
        end = strings.find(b'\0', name)
        label = strings[name:end].decode('ascii', 'replace')
        result.append((label, addr, size, kind, flags))
    return result


def main(argv):
    if len(argv) != 3:
        raise SystemExit('usage: check_flash_budget.py <openfyt.bin> <openfyt.elf>')
    binary, elf = Path(argv[1]), Path(argv[2])
    image_size = binary.stat().st_size
    sections = elf_sections(elf)
    # Match the default `size` report: text is allocatable bytes with content, bss is NOBITS.
    text = sum(size for name, addr, size, kind, flags in sections
               if flags & SHF_ALLOC and kind != SHT_NOBITS and 0x08002000 <= addr < 0x0800E000)
    bss = sum(size for _, _, size, kind, flags in sections if flags & SHF_ALLOC and kind == SHT_NOBITS)
    named = {name: size for name, _, size, _, _ in sections}
    if '.bss' not in named or '.text' not in named:
        raise SystemExit('budget check: %s has no .text/.bss sections; see %s' % (elf, DOC))

    ram_used = bss + MIN_STACK
    print('flash %d B (margin %d B of %d B; size text %d B); '
          'NOBITS %d B (.bss %d B + .noinit %d B) + %d B stack = %d B '
          '(margin %d B of %d B)'
          % (image_size, FLASH_LIMIT - image_size, FLASH_LIMIT, text,
             bss, named.get('.bss', 0), named.get('.noinit', 0), MIN_STACK,
             ram_used, RAM_LIMIT - ram_used, RAM_LIMIT))

    errors = []
    if image_size > FLASH_LIMIT:
        errors.append('flash: openfyt.bin is %d B, %d B over the %d B release budget '
                      '(48 KiB app slot 0x08002000..0x0800E000)'
                      % (image_size, image_size - FLASH_LIMIT, FLASH_LIMIT))
    if ram_used > RAM_LIMIT:
        errors.append('RAM: %d B NOBITS + %d B minimum stack = %d B, %d B over the %d B limit'
                      % (bss, MIN_STACK, ram_used, ram_used - RAM_LIMIT, RAM_LIMIT))
    if errors:
        raise SystemExit('N32G031 budget exceeded:\n  ' + '\n  '.join(errors)
                         + '\nSee %s before adding features or raising the budget.' % DOC)
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
