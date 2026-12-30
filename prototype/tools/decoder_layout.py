"""Read-only structural checks for directly visible decoder image contents."""

from datetime import datetime
import re
import struct

if __package__:
    from .decoder_targets import annotate_rate, header_reads, peripheral_evidence, target_checks, transceiver_diagnostics
else:
    from decoder_targets import annotate_rate, header_reads, peripheral_evidence, target_checks, transceiver_diagnostics


def build_banner(data, app):
    """Only trust a timestamp adjacent to a repeated, matching application label."""
    if not app.get("build_label"):
        return {}
    label = app["build_label"].encode("ascii") + b"\0"
    marker = b"Build:%s %s"
    matches = []
    for hit in re.compile(marker).finditer(data, app["offset"] + 272):
        start = data.rfind(label, max(app["offset"] + 272, hit.start() - 160), hit.start())
        if start < 0:
            continue
        stamp = re.match(rb"Build:%s %s  \*\r\n\0{1,4}([A-Z][a-z]{2}) ([ 0-9][0-9]) (\d{4})\0(\d{2}):(\d{2}):(\d{2})\0",
                         data[hit.start():hit.start() + 64])
        if not stamp:
            continue
        try:
            month = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split().index(stamp[1].decode()) + 1
            date = datetime(int(stamp[3]), month, int(stamp[2]), *map(int, stamp.groups()[3:]))
        except ValueError:
            continue
        block = data[start:hit.start()]
        record = dict(offset=start, timestamp=date.isoformat())
        library = re.search(rb"\bLIB (\d+\.\d+\.\d+)\b", block)
        if library:
            record["library"] = library[1].decode()
        if b"LIN BUS BOARD" in block:
            record["board_text"] = "LIN BUS BOARD"
        matches.append(record)
        if len(matches) > 1:
            return {}
    return matches[0] if matches else {}


def elf_layout(data, start):
    """Report executable ELF program headers without assuming a flash base."""
    ident = data[start:start + 16]
    if len(ident) != 16 or ident[4] not in (1, 2) or ident[5] not in (1, 2) or ident[6] != 1:
        return None
    endian = "<" if ident[5] == 1 else ">"
    wide = ident[4] == 2
    header = struct.Struct(endian + ("HHIQQQIHHHHHH" if wide else "HHIIIIIHHHHHH"))
    program = struct.Struct(endian + ("IIQQQQQQ" if wide else "IIIIIIII"))
    remaining = len(data) - start
    if remaining < 16 + header.size:
        return None
    kind, machine, version, entry, table, _, _, size, stride, count, *_ = header.unpack_from(data, start + 16)
    if kind not in (2, 3) or version != 1 or size != 16 + header.size or stride != program.size:
        return None
    if table < size or not 1 <= count <= 1024 or table + count * stride > remaining:
        return None
    loads = []
    for i in range(count):
        fields = program.unpack_from(data, start + table + i * stride)
        if wide:
            tag, flags, offset, virtual, physical, stored, memory, align = fields
        else:
            tag, offset, virtual, physical, stored, memory, flags, align = fields
        if tag != 1:
            continue
        if stored > memory or offset + stored > remaining:
            return None
        if align > 1 and (align & (align - 1) or (virtual - offset) % align):
            return None
        loads.append(dict(file_offset=start + offset, virtual=hex(virtual), physical=hex(physical),
                          file_bytes=stored, memory_bytes=memory, flags=flags))
    if not loads:
        return None
    return dict(offset=start, format="ELF64" if wide else "ELF32", machine=machine,
                architecture={40: "Arm", 62: "x86-64", 183: "AArch64", 243: "RISC-V"}.get(machine, "unknown"),
                entry=hex(entry), segments=loads)


def inspect_layout(data):
    """Offsets are file positions. A vector candidate alone cannot identify a chip."""
    result = dict(elf_images=[], pe_signatures=[], rejected_mz=0, cortex_m_candidates=[],
                  zero_run_16=data.find(bytes(16)) >= 0)
    for m in re.finditer(rb'\x7fELF|MZ', data):
        pos = m.start()
        if m.group() == b'MZ':
            if pos + 64 <= len(data):
                delta = struct.unpack_from('<I', data, pos + 60)[0]
                if delta >= 64 and data.startswith(b'PE\0\0', pos + delta):
                    result['pe_signatures'].append(pos)
                    continue
            result['rejected_mz'] += 1
        else:
            layout = elf_layout(data, pos)
            if layout:
                result['elf_images'].append(layout)

    # Common little-endian Cortex-M SRAM region. Search unaligned containers too.
    for m in re.finditer(rb'\x20', data):
        pos = m.start() - 3
        if pos < 0 or pos + 64 > len(data) or data[pos] & 3:
            continue
        sp, reset, nmi, fault = struct.unpack_from('<4I', data, pos)
        if not all(v & 1 and 0x100 <= v < 0x20000000 for v in (reset, nmi, fault)):
            continue
        if max(reset, nmi, fault) - min(reset, nmi, fault) >= len(data) - pos:
            continue
        reserved = struct.unpack_from('<4I', data, pos + 28)
        style = "zero"
        if any(reserved):
            # Some linked applications fill reserved slots with a common handler.
            # Require all 15 vectors to be Thumb pointers inside this raw image.
            vectors = struct.unpack_from('<15I', data, pos + 4)
            if len(set(reserved)) != 1 or not all(v & 1 and pos <= v - 0x08000000 < len(data)
                                                for v in vectors):
                continue
            style = "shared_handler"
        candidate = dict(offset=pos, initial_sp=hex(sp), reset_vector=hex(reset), reserved=style)
        # Test a base hypothesis independently of ZIP names or member sizes.
        file_pc = (reset & ~1) - 0x08000000
        if pos <= file_pc < len(data) - 1 and all(pos <= v - 0x08000000 < len(data) for v in (nmi, fault)):
            candidate.update(assumed_base="0x8000000", reset_file_offset=file_pc)
        # Observed in paired raw BINs. Do not treat arbitrary bytes as a version.
        if style == "shared_handler" and pos + 272 <= len(data):
            entries = struct.unpack_from("<58I", data, pos + 4)
            if all(v & 1 and pos <= v - 0x08000000 < len(data) for v in entries):
                candidate["handler_words"] = len(entries)
                candidate["word_at_ec"] = hex(struct.unpack_from("<I", data, pos + 236)[0])
                for delta, width, name in [(240, 12, "iap_label"), (252, 20, "build_label")]:
                    text = data[pos+delta:pos+delta+width].rstrip(b"\0")
                    if re.fullmatch(rb"[ -~]{4,20}", text):
                        candidate[name] = text.decode("ascii")
        annotate_rate(data, candidate)
        result['cortex_m_candidates'].append(candidate)
    tables = result["cortex_m_candidates"]
    if len(tables) == 2 and tables[0]["offset"] == 0 and "handler_words" in tables[1]:
        reads = header_reads(data, tables[1])
        if reads:
            result["header_reads"] = reads
        diagnostics = transceiver_diagnostics(data, tables[1]["offset"])
        if diagnostics:
            result["transceiver_diagnostics"] = diagnostics
        result["peripheral_evidence"] = peripheral_evidence(data, tables[1]["offset"])
        startup = data[236:256].rstrip(b"\0")
        if re.fullmatch(rb"(?:IAP )?SS-V\d+\.\d+[A-Z]?", startup):
            tables[0]["startup_label"] = startup.decode()
        banner = build_banner(data, tables[1])
        if banner:
            tables[1]["build_banner"] = banner
    if tables:
        result["mcu_checks"] = target_checks(data)
    return result
