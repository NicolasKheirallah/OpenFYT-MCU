#!/usr/bin/env python3
"""Check unpacked FYT files for a known decoder image, without modifying them."""

import argparse
import hashlib
import json
import mmap
import re
import zipfile
from pathlib import Path

if __package__:
    from .decoder_layout import inspect_layout
    from .decoder_targets import prefix_reads, prefix_tail_read
else:
    from decoder_layout import inspect_layout
    from decoder_targets import prefix_reads, prefix_tail_read


def read_reference(path):
    if not zipfile.is_zipfile(path):
        return path.read_bytes(), {}
    with zipfile.ZipFile(path) as archive:
        members = [m for m in archive.infolist() if not m.is_dir()]
        updates = [m for m in members if m.filename.lower().endswith(".upde")]
        if len(updates) != 1 or len(members) > 2:
            raise ValueError("expected one UPDE and optionally its same-stem BIN")
        member = updates[0]
        if any(m.file_size > 64 * 1024 * 1024 for m in members):
            raise ValueError("reference ZIP member exceeds 64 MiB inspection limit")
        image = archive.read(member)
        metadata = {"member": member.filename, "zip_crc32": f"{member.CRC:08x}"}
        if len(members) == 2:
            other = next(m for m in members if m is not member)
            if other.filename.casefold() != member.filename[:-5].casefold() + ".bin":
                raise ValueError("BIN and UPDE names do not match")
            metadata["paired_bin"] = inspect_pair(image, archive.read(other))
        return image, metadata


def inspect_pair(update, binary):
    layout = inspect_layout(binary)
    result = dict(bytes=len(binary), sha256=hashlib.sha256(binary).hexdigest(),
                  size_delta=len(binary) - len(update), layout=layout)
    vectors = layout["cortex_m_candidates"]
    if len(vectors) == 2 and vectors[0]["offset"] == 0:
        second = vectors[1]["offset"]
        span = len(update) - (len(binary) - second)
        # This is length arithmetic, even if the two files have no common prefix.
        if 0 < span < len(update):
            result["inferred_prefix_bytes"] = span
        if 64 <= span <= second and binary[second-span:second] == update[:span]:
            result["matching_prefix_offset"] = second - span
            if span == 1024:
                reads = prefix_reads(binary, second-span)
                tail = prefix_tail_read(binary, second-span)
                if tail:
                    result["prefix_tail_read"] = tail
                if reads:
                    result["prefix_reads"] = reads
            result["startup_sha256"] = hashlib.sha256(binary[:second-span]).hexdigest()
    return result


def prefix_comparison(reference, candidate):
    """Compare the observed 1 KiB region without assigning field meanings."""
    if min(len(reference), len(candidate)) < 1024:
        return {"status": "too_short"}
    changed = bytes(a != b for a, b in zip(reference[:1024], candidate[:1024]))
    runs = [[m.start(), m.end()] for m in re.finditer(rb"\x01+", changed)]
    return dict(equal=not runs, changed_bytes=sum(changed),
                changed_ranges_half_open=runs[:32], omitted_ranges=max(0, len(runs) - 32))


def release_token(label):
    tokens = re.findall(r"[VD]\d+\.\d+\.\d+[A-Z][A-Z0-9]*", label.upper())
    return tokens[0] if len(tokens) == 1 else None


def candidate_evidence(reference, label, binary):
    """Check a separate BIN against observed layouts, without deciding fitment."""
    info = inspect_layout(binary)
    tables = info["cortex_m_candidates"]
    result = dict(bin_sha256=hashlib.sha256(binary).hexdigest(), bin_bytes=len(binary),
                  reference_filename_token=release_token(label), compatibility="unverified")
    if len(tables) != 2 or tables[0]["offset"] != 0 or "handler_words" not in tables[1]:
        result["status"] = "unrecognized_layout"
        return result
    app = tables[1]
    result["application_offset"] = app["offset"]
    result["peripheral_evidence"] = info.get("peripheral_evidence", [])
    result["mcu_checks"] = info.get("mcu_checks", [])
    result["build_label"] = app.get("build_label")
    result["startup_label"] = tables[0].get("startup_label")
    result["build_banner"] = app.get("build_banner")
    timestamp = app.get("build_banner", {}).get("timestamp")
    dates = re.findall(r"_(\d{6})(?!\d)", Path(label).name)
    result["filename_date_token"] = dates[0] if len(dates) == 1 else None
    result["date_agrees"] = (timestamp[2:10].replace("-", "") == dates[0]
                             if timestamp and len(dates) == 1 else None)
    token = release_token(app.get("build_label", ""))
    expected = result["reference_filename_token"]
    result["version_agrees"] = token == expected if token and expected else None
    # In all four published pairs the length following the app vector
    # equals the UPDE length less 1024. This is a sample-based hypothesis.
    delta = app["offset"] - 1024
    if delta < 0 or len(reference) < 1024:
        result["status"] = "insufficient_prefix"
        return result
    result["expected_bin_bytes_under_layout"] = len(reference) + delta
    result["size_agrees"] = len(binary) == len(reference) + delta
    result["prefix_agrees"] = reference[:1024] == binary[delta:app["offset"]]
    result["status"] = "compared"
    return result


def describe(image):
    digest = hashlib.sha256(image).hexdigest()
    result = {"sha256": digest, "bytes": len(image), "xp_sum32": sum(image) & 0xffffffff,
              "xp_chunks": (len(image) + 63) // 64}
    result["layout"] = inspect_layout(image)
    result["compatibility"] = "unverified"
    result["uniform_runs"] = [
        {"offset": match.start(), "bytes": len(match.group()), "value": match.group(1).hex()}
        for match in re.finditer(rb"(.)\1{63,}", image[:4096], re.S)
    ]
    result["prefix_bytes_examined"] = min(len(image), 4096)
    return result


def anchors(image):
    """Sample distinctive spans, avoiding constant runs and repeated headers."""
    width = 48
    offsets = {0, len(image) - width, *(len(image) * i // 8 for i in range(1, 8))}
    for offset in sorted(offsets):
        if 0 <= offset <= len(image) - width:
            sample = image[offset:offset + width]
            if len(set(sample)) >= 8 and image.count(sample) == 1:
                yield offset, sample


def matches(data, image, samples):
    pos = data.find(image)
    if pos >= 0:
        return {"exact_offset": pos}
    fragments = {}
    for offset, sample in samples:
        pos = data.find(sample)
        if pos >= 0:
            fragments[offset] = pos
    if fragments:
        return {"partial_only": fragments}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("paths", type=Path, nargs="*")
    parser.add_argument("--compare", type=Path, nargs="+", help="compare additional packages by member digest")
    parser.add_argument("--candidate-bin", type=Path, nargs="+", help="check standalone raw BIN files against the reference")
    args = parser.parse_args()
    if sum(map(bool, (args.paths, args.compare, args.candidate_bin))) > 1:
        parser.error("choose one of --compare, --candidate-bin or unpacked search paths")
    try:
        image, metadata = read_reference(args.reference)
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as exc:
        parser.error(str(exc))
    if not image:
        parser.error("empty reference")
    samples = list(anchors(image))
    print(json.dumps({**metadata, **describe(image), "sample_offsets": [i for i, _ in samples]}))
    if args.candidate_bin:
        for path in args.candidate_bin:
            try:
                if not path.is_file() or path.stat().st_size > 64 * 1024 * 1024:
                    parser.error(f"expected a regular BIN up to 64 MiB: {path}")
                binary = path.read_bytes()
            except OSError as exc:
                parser.error(str(exc))
            print(json.dumps({"path": str(path), **candidate_evidence(
                image, metadata.get("member", args.reference.name), binary)}))
        return 0
    if args.compare:
        seen = {hashlib.sha256(image).digest()}
        for path in args.compare:
            try:
                payload, info = read_reference(path)
            except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as exc:
                parser.error(f"{path}: {exc}")
            if not payload:
                parser.error(f"empty reference: {path}")
            digest = hashlib.sha256(payload).digest()
            print(json.dumps({"path": str(path), "duplicate_payload": digest in seen,
                              "prefix_vs_reference": prefix_comparison(image, payload),
                              **info, **describe(payload)}))
            seen.add(digest)
        return 0
    if not args.paths:
        return 0
    scanned = errors = 0
    for root in args.paths:
        if not root.exists():
            parser.error(f"missing path {root}")
        for path in root.rglob("*") if root.is_dir() else [root]:
            try:
                if path.is_symlink() or not path.is_file() or not path.stat().st_size:
                    continue
                if path.samefile(args.reference):
                    continue
                with path.open("rb") as stream, mmap.mmap(stream.fileno(), 0, access=mmap.ACCESS_READ) as data:
                    result = matches(data, image, samples)
                scanned += 1
                if result:
                    print(json.dumps({"path": str(path), **result}))
            except OSError as exc:
                errors += 1
                print(json.dumps({"path": str(path), "error": str(exc)}))
    print(json.dumps({"scanned": scanned, "errors": errors}))
    return int(errors > 0)


if __name__ == "__main__":
    raise SystemExit(main())
