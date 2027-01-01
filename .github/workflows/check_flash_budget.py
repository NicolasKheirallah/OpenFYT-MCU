"""Enforce the N32G031 application flash and RAM budgets on a built image.

    python3 .github/workflows/check_flash_budget.py <openfyt.bin> <openfyt.elf>

Only Python 3 stdlib is used. A violation exits nonzero with a message pointing to
docs/flash-budget.md, which records the authoritative baseline and limits.
"""
import struct
import sys
from pathlib import Path

FLASH_LIMIT = 50 * 1024      # The 50 KiB application slot (0x08002000..0x0800E7FF).
RAM_BASE, STACK_TOP = 0x20000000, 0x20001FE0
RAM_LIMIT = STACK_TOP - RAM_BASE  # memory.ld: _stack is below the 32 B .noinit KEEP region.
MIN_STACK = 1536             # ASSERT(_ebss + 1536 <= _stack) in target/n32g031/app/memory.ld.
DOC = 'docs/flash-budget.md'
SHT_NOBITS = 8
SHF_ALLOC = 2


def elf_sections(path):
    """Return [(name, addr, size, type, flags), ...] for a little-endian ELF32/ELF64 image."""
    data = path.read_bytes()
    if len(data) < 52 or data[:4] != b'\x7fELF' or data[5] != 1:
        raise ValueError('not a little-endian ELF: %s' % path)
    bits = data[4]
    if bits == 2 and len(data) >= 64:
        shoff, = struct.unpack_from('<Q', data, 40)
        shentsize, shnum, shstrndx = struct.unpack_from('<HHH', data, 58)
        word, off_off, size_off = '<Q', 24, 32
    elif bits == 1:
        shoff, = struct.unpack_from('<I', data, 32)
        shentsize, shnum, shstrndx = struct.unpack_from('<HHH', data, 46)
        word, off_off, size_off = '<I', 16, 20
    else:
        raise ValueError('unsupported ELF class %d: %s' % (bits, path))
    if (not shoff or not 0 < shstrndx < shnum or shentsize != (64 if bits == 2 else 40)
            or shoff + shnum * shentsize > len(data)):
        raise ValueError('missing ELF section headers: %s' % path)

    def header(index):
        base = shoff + index * shentsize
        name, kind = struct.unpack_from('<II', data, base)
        addr, = struct.unpack_from(word, data, base + (16 if bits == 2 else 12))
        offset, = struct.unpack_from(word, data, base + off_off)
        size, = struct.unpack_from(word, data, base + size_off)
        flags, = struct.unpack_from(word, data, base + 8)
        if kind != SHT_NOBITS and offset + size > len(data):
            raise ValueError('ELF section outside file')
        return name, addr, size, kind, flags, offset

    str_head = header(shstrndx)
    if str_head[3] != 3:
        raise ValueError("invalid ELF section string table")
    strings = data[str_head[5]:str_head[5] + str_head[2]]
    result = []
    for index in range(shnum):
        name, addr, size, kind, flags, _ = header(index)
        end = strings.find(b'\0', name)
        if end < 0:
            raise ValueError("invalid ELF section name")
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
               if flags & SHF_ALLOC and kind != SHT_NOBITS and 0x08002000 <= addr < 0x0800E800)
    ram_sections = [(name, addr, size, kind, flags) for name, addr, size, kind, flags in sections
                    if flags & SHF_ALLOC and RAM_BASE <= addr < STACK_TOP and size]
    ram_end = max((addr + size for _, addr, size, _, _ in ram_sections), default=RAM_BASE)
    ram_used = ram_end - RAM_BASE
    named = {name: size for name, _, size, _, _ in sections}
    if '.bss' not in named or '.text' not in named:
        raise SystemExit('budget check: %s has no .text/.bss sections; see %s' % (elf, DOC))

    stack_reservation = ram_used + MIN_STACK
    print('flash %d B (margin %d B of %d B; size text %d B); '
          'RAM data+bss span %d B (.data %d B + .bss %d B; excluding %d B .noinit) '
          '+ %d B stack = %d B '
          '(margin %d B of %d B)'
          % (image_size, FLASH_LIMIT - image_size, FLASH_LIMIT, text,
             ram_used, named.get('.data', 0), named.get('.bss', 0), named.get('.noinit', 0),
             MIN_STACK, stack_reservation, RAM_LIMIT - stack_reservation, RAM_LIMIT))

    errors = []
    if image_size > FLASH_LIMIT:
        errors.append('flash: openfyt.bin is %d B, %d B over the %d B release budget '
                      '(50 KiB app slot 0x08002000..0x0800E800)'
                      % (image_size, image_size - FLASH_LIMIT, FLASH_LIMIT))
    if stack_reservation > RAM_LIMIT:
        errors.append('RAM: %d B data+bss span + %d B minimum stack = %d B, %d B over the %d B limit'
                      % (ram_used, MIN_STACK, stack_reservation,
                         stack_reservation - RAM_LIMIT, RAM_LIMIT))
    if int.from_bytes(binary.read_bytes()[:4], 'little') != STACK_TOP:
        errors.append('RAM: vector stack %#x does not equal linker _stack %#x'
                      % (int.from_bytes(binary.read_bytes()[:4], 'little'), STACK_TOP))
    if errors:
        raise SystemExit('N32G031 budget exceeded:\n  ' + '\n  '.join(errors)
                         + '\nSee %s before adding features or raising the budget.' % DOC)
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv))
    except (ValueError, OSError) as exc:
        sys.exit(f"budget check: {exc}")
