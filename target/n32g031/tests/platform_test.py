"""Build for the L6315 head unit and check its files, its supply limits and its settings import.

    python3 platform_test.py OUT openfyt.bin

The second argument is the L7870 build, which must not have the upper supply limit.
"""
import subprocess
import sys
from pathlib import Path

from rig import Machine, forked, ready, standalone       # Also adds the folder of bench.py to the path.
import bench

ROOT = Path(__file__).resolve().parent.parent
OUT, L7870 = Path(sys.argv[1]), Path(sys.argv[2]).read_bytes()


def build(*args):
    return subprocess.run([sys.executable, ROOT / 'build.py', OUT, *args], capture_output=True, text=True)


def run(app, supply):
    m = Machine(standalone(app), uart_rate=11.5, tim6_per_slice=8)
    m.analog[1] = supply << 4
    return ready(m)


def files():
    update = (OUT / 'Stm32ud.bin').read_bytes()
    packed = (OUT / 'mcuall6315.bin').read_bytes()
    # What the updater reads: sizes, mark, number of names, names, then a slot of 64 KiB for each image.
    assert packed[:8] == (len(update) - 1).to_bytes(4, 'little') + bytes(4)
    assert packed[0x100:0x104] == b'NEW\0' and packed[0x110:0x114] == b'\1\0\0\0'
    assert packed[0x120:0x130] == b'N32'.ljust(16, b'\0') and packed[0x1000:] == update
    assert len(packed) < 0x11000, 'the updater would look for a second image'
    for name in 'Stm32ud.bin', 'mcuall6315.bin':
        info = bench.inspect_update(OUT / name)
        assert info['platform'] == 'L6315' and info['app_size'] == len(update) - 1, info
        assert '_53_L6315_N32P48F64_V:' in info['version'], info['version']


def supply():
    m = run((OUT / 'openfyt.bin').read_bytes(), 0x90)
    m.run(1500)
    assert m.pin('B', 6), 'no sound at a normal supply'
    m.analog[1] = 0xA7 << 4
    m.run(1000)
    assert m.pin('B', 6), 'cut off too early'
    m.analog[1] = 0xA8 << 4
    m.run(700)
    assert not m.pin('B', 6), 'no cut-off at a high supply'
    m.analog[1] = 0xA3 << 4
    m.run(3000)
    assert not m.pin('B', 6), 'back too early'
    m.analog[1] = 0xA2 << 4
    m.run(3000)
    assert m.pin('B', 6), 'not back after a high supply'


def ignition():
    m = run((OUT / 'openfyt.bin').read_bytes(), 0x90)
    m.set_input('B', 11, 0)
    m.run(300)
    m.send(12, 15, 1)
    m.run(100)

    def pins():
        return tuple(m.pin('C', i) for i in (13, 14, 15))

    assert pins() == (1, 1, 0), pins()
    m.set_input('B', 12, 1)
    for wait, expected in [(500, (1, 1, 0)), (250, (1, 0, 0)), (550, (0, 0, 0))]:
        m.run(wait)
        assert pins() == expected, (wait, pins())


def other_platform():
    m = run(L7870, 0xFF)
    m.run(1500)
    assert m.pin('B', 6), 'the L7870 build must have no upper limit'


if __name__ == '__main__':
    done = build('--platform', 'L6315')
    assert not done.returncode, done.stderr
    refused = subprocess.run([sys.executable, ROOT / 'build.py', OUT / 'refused', '--platform', 'L6315', '--version', 'mine'],
                             capture_output=True, text=True)
    assert refused.returncode and 'N32' in refused.stderr, refused.stderr
    bad = 0
    for name, text in forked([(f.__name__, f) for f in (files, supply, ignition, other_platform)]):
        print('%-15s %s' % (name, text))
        bad += not text.startswith('ok')
    raise SystemExit(bool(bad))
