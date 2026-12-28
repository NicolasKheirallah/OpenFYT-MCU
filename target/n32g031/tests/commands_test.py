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
