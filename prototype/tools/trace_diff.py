"""Report the first difference between two complete openfyt.trace/1 sessions.

Exit 0 when equal within tolerance, 1 on a difference, 2 when a file cannot be compared.
A tolerance applies to times only. Inputs, phases and counters must match exactly."""
import argparse
import trace_check
import json
import sys
from pathlib import Path

TIMES = ("ms", "remaining_ms")
EXACT = ("seq", "input", "phase", "starts", "wakes")

class Unusable(Exception):
    pass

def load(path):
    try:
        text = path.read_text()
        trace_check.check(text)
        rows = [json.loads(line) for line in text.splitlines()]
        head, body, tail = rows[0], rows[1:-1], rows[-1]
        if head["schema"] != "openfyt.trace/1":
            raise Unusable(f"{path}: unsupported schema {head['schema']}")
        if tail.get("complete") is not True or tail["steps"] != len(body):
            raise Unusable(f"{path}: incomplete trace")
        for number, row in enumerate(body, 1):
            if row["seq"] != number:
                raise Unusable(f"{path}: record {number} has sequence {row['seq']}")
            for key in TIMES + ("starts", "wakes"):
                row[key] = int(row[key])
            for edge in row["edges"]:
                edge["ms"] = int(edge["ms"])
            row["input"], row["phase"]
        return head, body
    except (OSError, ValueError, KeyError, IndexError, TypeError, AttributeError) as error:
        raise Unusable(f"{path}: {type(error).__name__}: {error}") from None

def compare(a, b, tolerance):
    """Return (sequence, field, left, right) for the first difference, or None."""
    for key in ("source", "grace_ms", "sleep_ms"):
        if a[0].get(key) != b[0].get(key):
            return 0, key, a[0].get(key), b[0].get(key)
    for x, y in zip(a[1], b[1]):
        seq = x["seq"]
        if x["input"] != y["input"]:
            return seq, "input", x["input"], y["input"]
        for i, (e, f) in enumerate(zip(x["edges"], y["edges"])):
            if (e["from"], e["to"]) != (f["from"], f["to"]):
                return seq, f"edge {i+1}", f"{e['from']} to {e['to']}", f"{f['from']} to {f['to']}"
            if abs(e["ms"]-f["ms"]) > tolerance:
                return seq, f"edge {i+1} time", e["ms"], f["ms"]
        if len(x["edges"]) != len(y["edges"]):
            return seq, "edge count", len(x["edges"]), len(y["edges"])
        for key in EXACT:
            if x[key] != y[key]:
                return seq, key, x[key], y[key]
        for key in TIMES:
            if abs(x[key]-y[key]) > tolerance:
                return seq, key, x[key], y[key]
    if len(a[1]) != len(b[1]):
        return min(len(a[1]), len(b[1]))+1, "record count", len(a[1]), len(b[1])
    return None

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("left", type=Path)
    parser.add_argument("right", type=Path)
    parser.add_argument("--tolerance-ms", type=int, default=0)
    parser.add_argument("--context", type=int, default=3, help="earlier matching records to show")
    args = parser.parse_args()
    if args.tolerance_ms < 0 or args.context < 0:
        parser.error("values must not be negative")
    try:
        left, right = load(args.left), load(args.right)
    except Unusable as error:
        print(error, file=sys.stderr)
        return 2
    found = compare(left, right, args.tolerance_ms)
    if not found:
        print(f"{len(left[1])} records match within {args.tolerance_ms} ms")
        return 0
    seq, field, x, y = found
    for row in left[1][max(0, seq-1-args.context):max(0, seq-1)]:
        print(f"  {row['seq']}: {row['input']} -> {row['phase']} at {row['ms']} ms")
    where = "header" if seq == 0 else f"record {seq}"
    print(f"First difference at {where}, {field}: {x} != {y}")
    return 1

if __name__ == "__main__":
    sys.exit(main())
