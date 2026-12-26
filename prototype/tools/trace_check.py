"""Check a trace against specifications/trace-1.schema.json and say what it covers.

    python3 trace_check.py FILE

Shows whether the trace is synthetic, complete or shortened, whatever the file is called.
It does not run the model. Use prototype/tests/trace_test.py for that.
"""
import json
import re
import sys
from pathlib import Path

SCHEMA = json.loads((Path(__file__).resolve().parents[2] / 'specifications' / 'trace-1.schema.json').read_text())
TYPES = {'object': dict, 'array': list, 'string': str, 'integer': int, 'boolean': bool}


def valid(value, rule):
    """The part of JSON Schema that the file uses."""
    if '$ref' in rule:
        return valid(value, SCHEMA['$defs'][rule['$ref'].rsplit('/', 1)[1]])
    if 'oneOf' in rule:
        return sum(valid(value, r) for r in rule['oneOf']) == 1
    if 'enum' in rule and not any(type(value) is type(e) and value == e for e in rule['enum']):
        return False
    if 'type' in rule and type(value) is not TYPES[rule['type']]:
        return False
    if 'pattern' in rule and not re.fullmatch(rule['pattern'].strip('^$'), value, re.ASCII):
        return False
    if value.__class__ is int and value < rule.get('minimum', value):
        return False
    if isinstance(value, list):
        return len(value) <= rule.get('maxItems', len(value)) and all(valid(v, rule['items']) for v in value)
    if isinstance(value, dict):
        fields = rule['properties']
        return all(k in value for k in rule['required']) and all(k in fields and valid(v, fields[k]) for k, v in value.items())
    return True


def unique(pairs):
    if len(dict(pairs)) != len(pairs):
        raise ValueError('repeated field')
    return dict(pairs)


def check(text):
    """Return a description. Raise ValueError with the line that is wrong."""
    rows = []
    for number, line in enumerate(text.splitlines(), 1):
        try:
            row = json.loads(line, object_pairs_hook=unique)
        except ValueError as error:
            raise ValueError('line %d: %s' % (number, error)) from None
        if not valid(row, SCHEMA):
            raise ValueError('line %d: not an openfyt.trace/1 record' % number)
        for v in [*row.values(), *(e['ms'] for e in row.get('edges', []))]:
            if isinstance(v, str) and v.isdigit() and int(v) >= 1 << 64:
                raise ValueError('line %d: number out of range' % number)
        rows.append(row)
    if len(rows) < 2 or 'schema' not in rows[0] or 'complete' not in rows[-1]:
        raise ValueError('header or end record missing')
    body, first = rows[1:-1], 1
    if body and 'checkpoint' in body[0]:
        first = body.pop(0)['checkpoint'] + 1
    if any('seq' not in r for r in body) or [r['seq'] for r in body] != list(range(first, first + len(body))):
        raise ValueError('records missing or out of order')
    end = rows[-1]
    if end['steps'] != first - 1 + len(body) or end.get('dropped', 0) != first - 1:
        raise ValueError('end record does not match')
    return '%s, %d steps, %s' % (rows[0]['source'], end['steps'], 'complete' if end['complete'] else
                                 'first %d dropped%s' % (first - 1, ', interrupted' if end['interrupted'] else ''))


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    try:
        print(check(Path(sys.argv[1]).read_text()))
    except (OSError, ValueError) as problem:
        raise SystemExit('Rejected: %s' % problem)
