"""Check that a built image answers every host command it advertises.

    python3 commands_test.py openfyt.bin

Runs the application alone in the machine model and sends one request from each
of F1 to F6. A compiler that drops the high-opcode dispatcher fails here even
when the image still links. Features left out with build.py --without are
advertised as absent in F4 02 and are expected not to answer.
"""
import sys
from pathlib import Path

from rig import Machine, ready, standalone

app = Path(sys.argv[1]).read_bytes()
m = ready(Machine(standalone(app), uart_rate=11.5, tim6_per_slice=8))


def ask(request, wait=400):
    m.take()
    m.send(*request)
    m.run(wait)
    return m.take()


def has_reply(frames, prefix):
    return any(f.startswith(prefix) for f in frames)


features = ask((0xF4, 0x02))
mask = next((int.from_bytes(f[2:6], 'big') for f in features if f.startswith(b'\xf4\x02')), None)
assert mask is not None, 'no F4 02 reply: %r' % (features,)

if '--full-dsp' in sys.argv:
    assert mask == 0x01FFFFBF, 'incomplete DSP build: 0x%08X' % mask
if mask & (1 << 24):
    assert has_reply(ask((0xF1, 0x7D, 2, 0xFF)), b'\xf1\x7d\x02'), 'missing DSP status'

# The image and the live reply must agree, even when version tags pass byte 64.
version = app[0x280:0x300].split(b'\0', 1)[0]
assert any(f.startswith(b'\xf4\x02') and f[6:] == version for f in features), (features, version)
if '--stock-default' in sys.argv or '--stock-tv' in sys.argv:
    suffix = b'+F60000' if '--stock-tv' in sys.argv else b'+F60001'
    assert mask == 0x00FFFFBF and version.endswith(suffix), (hex(mask), version)
    assert not has_reply(ask((0xF1, 0x7D, 2, 0xFF)), b'\xf1\x7d\x02'), 'unexpected DSP heartbeat'
tag = version.rpartition(b'+F')
if tag[1] and len(tag[2]) == 5 and all(c in b'0123456789ABCDEF' for c in tag[2]):
    excluded = int(tag[2], 16)
    if mask & (1 << 18):
        for bit, request in ((1, (8, 0)), (2, (1, 0)), (5, (3, 1)), (6, (3, 2))):
            replies = ask((0xF5, *request))
            expected = 0xFF if excluded & (1 << bit) else request[0]
            assert has_reply(replies, bytes([0xF5, expected])), (bit, request, replies)
    if mask & (1 << 23):
        caps = next(frame for frame in ask((0xF6, 0)) if frame[:2] == b'\xf6\x00')
        for bit, flag in ((12, 128), (13, 2)):
            assert bool(caps[8] & flag) == (not excluded & (1 << bit)), (caps, bit)

# One command for each high opcode, with the feature bit that enables it.
# F1..F4 are always present; F5 and F6 follow the trimmed build.
CHECKS = [
    ('F1', (0xF1, 0x00), b'\xf1\x00', True),
    ('F2', (0xF2, 0x01), b'\xf2\x01', True),
    ('F3', (0xF3, 0x01), b'\xf3\x01', True),
    ('F4', (0xF4, 0x05), b'\xf4\x05', True),
    ('F5', (0xF5, 0x00), b'\xf5\x00', bool(mask & (1 << 18))),
    ('F6', (0xF6, 0x00), b'\xf6\x00', bool(mask & (1 << 23))),
]
for name, request, reply, expected in CHECKS:
    frames = ask(request)
    got = has_reply(frames, reply)
    assert got == expected, '%s expected=%s got=%s reply=%r' % (name, expected, got, frames)

from audio_conformance_test import conformance

print('F1-F6 replies ok, features=0x%08X' % mask)
print('audio conformance ok:', conformance(app))
