"""Check the builds that leave optional parts out (build.py --without).

    python3 feature_test.py host FULL TRIMMED...    compare the traces of feature_test.c
    python3 feature_test.py image OUT               build small images and run them in the model
"""
import struct
import os
import subprocess
import sys
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build as builder  # noqa: E402

# Stock tuner keys have no native feature bit or request. core_test.c checks the PA11 words.
BITS = {'power': 1 << 23, 'can': 1 << 18 | 1 << 19 | 1 << 21, 'macros': 1 << 14, 'audio-log': 1 << 22, 'tv-ir': 0}
ASK = {'power': b'\xf6\x00', 'can': b'\xf5\x00', 'macros': b'\xf4\x06', 'audio-log': b'\xf4\x0a'}
# Bytes that leaving each part out must free. Far below the measured sizes, and above zero effect.
LEAST = {'power': 3000, 'can': 3500, 'macros': 200, 'audio-log': 700, 'tv-ir': 1}
FULL_BITS = 0x00FFFFBF


def host(full, trimmed):
    def trace(*command):
        done = subprocess.run(command, capture_output=True, text=True, timeout=300)
        assert done.returncode == 0, '%s\n%s' % (command, done.stdout[-2000:] + done.stderr[-2000:])
        return done.stdout.splitlines()

    with ThreadPoolExecutor() as pool:
        runs = {name: pool.submit(trace, name) for name in [full, *trimmed]}
        stored = {part: pool.submit(trace, full, part) for part in ('power', 'can', 'macros')}
    expected = runs[full].result()
    assert len(expected) == 96, len(expected)
    for name in trimmed:
        for want, got in zip(expected, runs[name].result(), strict=True):
            assert want == got, '%s differs from the full build: %s, expected %s' % (Path(name).name, got, want)
    for part, run in stored.items():
        assert run.result() != expected, 'the input does not exercise ' + part
    print('features: %d builds behave like the full one with nothing set' % len(trimmed))


def build_py(out, *arguments):
    return subprocess.run([sys.executable, builder.HERE / 'build.py', out, *arguments], capture_output=True, text=True)


def limits(out):
    """An image over the limit fails the build and leaves nothing to install."""
    assert build_py(out).returncode == 0
    size = (out / 'openfyt.bin').stat().st_size
    assert build_py(out, '--max-size', str(size)).returncode == 0
    done = build_py(out, '--max-size', str(size - 4))
    assert done.returncode and '%d bytes, 4 over the limit' % size in done.stderr, done
    assert not (out / 'openfyt.bin').exists() and not (out / 'Stm32ud.bin').exists()
    for wrong in (['--max-size', '51201'], ['--max-size', '0'], ['--tv-ir', '--without', 'tv-ir'], ['--tv-ir', '--without', 'all'],
                  ['--without', 'powr'], ['--without', 'can,x'],
                  ['--amp-cycle-max', '5'], ['--amp-cycle-max', '3', '--amp-cycle-window-ms', '0'],
                  ['--amp-cycle-max', '3', '--amp-cycle-backoff-ms', '0']):
        done = build_py(out, *wrong)
        assert done.returncode == 2 and any(word in done.stderr for word in (
            '--max-size must', 'unknown feature', '--tv-ir conflicts', '--amp-cycle-max must',
            '--amp-cycle-window-ms must', '--amp-cycle-backoff-ms must')), done
    # The DSP gate and TV infrared are off unless asked for, and only warn about their size.
    for platform in builder.PLATFORMS:
        assert build_py(out, '--platform', platform).returncode == 0
        version = (out / 'openfyt.bin').read_bytes()[0x280:0x300].split(b'\0')[0]
        assert int(version[-5:], 16) & 1 and version[-7:-5] == b'+F', version
    for option in '--tv-ir', '--dsp-gate':
        done = build_py(out, option)
        if done.returncode == builder.NO_FIT:
            assert 'WARNING: no image' in done.stderr and not (out / 'openfyt.bin').exists(), done
        else:
            over = (out / 'openfyt.bin').stat().st_size > builder.BUDGET
            assert not done.returncode and ('WARNING: application is' in done.stderr) == over, done
        done = build_py(out, option, '--max-size', '40000')
        assert done.returncode == builder.NO_FIT and 'WARNING: no image' in done.stderr, done
        assert not (out / 'openfyt.bin').exists() and not (out / 'Stm32ud.bin').exists()
    print('limit: ok')


def run_image(image, left_out):
    from rig import Machine, ready, standalone
    m = ready(Machine(standalone(image), tim6_per_slice=8))

    def ask(request):
        m.take()
        m.send(*request)
        m.run(200)
        return [p for p in m.take() if p[:1] == request[:1]]

    features, = [p for p in ask(b'\xf4\x02') if p[1] == 2]
    mask, = struct.unpack_from('>I', features, 2)
    assert mask == FULL_BITS & ~sum(BITS.get(part, 0) for part in left_out), hex(mask)
    tag = builder.capabilities(builder.without(left_out))
    if tag:
        assert features[6:].endswith(tag.encode()), (features, tag)
    for part, request in ASK.items():
        assert bool(ask(request)) == (part not in left_out), (part, left_out)
    # What stays: health, inputs, events, settings and sound options.
    for request in (b'\xf0', b'\xf1\x00', b'\xf2', b'\xf3', b'\xf4\x05', b'\xf4\x08', b'\xf4\x0b'):
        assert ask(request), request
    assert len(ask(b'\xf2')[0]) == 70
    m.take()
    m.bus(b'\x2e\x20\x02\x01\x01\xdb')
    m.run(100)
    assert b'\xe9\x2e\x20\x02\x01\x01\xdb' in m.take(), 'adapter frame not passed on'
    assert len(m.resets) == 1, m.resets


def image(out):
    limits(out / 'limit')
    parts = tuple(BITS)
    assert set(parts) == set(BITS) == (set(ASK) | {'tv-ir'}) == set(LEAST)
    previous = os.environ.get('OPENFYT_OBJECT_CACHE')
    os.environ.pop('OPENFYT_OBJECT_CACHE', None)
    try:
        direct = builder.build(out / 'uncached', builder.without(()))
        cache = out / 'object-cache'
        os.environ['OPENFYT_OBJECT_CACHE'] = str(cache)
        cached = builder.build(out / 'full', builder.without(()))
        assert direct == cached, 'object-cache image differs from an uncached build'
        assert any(cache.iterdir()), 'object cache was not populated'
        choices = [*((part,) for part in parts), tuple(builder.FEATURES)]
        with ThreadPoolExecutor() as pool:
            images = dict(zip(choices, pool.map(
                lambda left_out: builder.build(out / (left_out[0] if len(left_out) == 1 else 'all'), builder.without(left_out)), choices)))
        images[()] = cached
    finally:
        if previous is None:
            os.environ.pop('OPENFYT_OBJECT_CACHE', None)
        else:
            os.environ['OPENFYT_OBJECT_CACHE'] = previous
    full = len(images[()])
    with ProcessPoolExecutor(3) as pool:
        runs = {left_out: pool.submit(run_image, data, left_out) for left_out, data in images.items()}
        for run in runs.values():
            run.result()
    for left_out, data in images.items():
        saved = full - len(data)
        assert saved >= sum(LEAST.get(part, 0) for part in left_out), (left_out, saved)
        print('%-32s %6d bytes, %5d smaller' % (', '.join(left_out) or 'nothing left out', len(data), saved), flush=True)


if __name__ == '__main__':
    if sys.argv[1] == 'host':
        host(sys.argv[2], sys.argv[3:])
    else:
        image(Path(sys.argv[2]))
