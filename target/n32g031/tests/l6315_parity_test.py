"""Run with openfyt.bin and the two stock mcuall6315.bin containers (2022, 2025).

All tests run on the machine model. Stock vectors stand in for the resident loader.
"""
import hashlib
from pathlib import Path
import sys

from rig import Machine, forked, heard, pins, ready, standalone
import bench

HASHES = ('f32115dc017cc3b3979ef49845b19436c122b2e49323c9b4210a43f7f581d44c',
          '4d26e3d6514d9dd61d92987dad52284dd358134dd15475f79f158dbe3549c860')
GROUPS = (*range(17, 30), *range(128, 139))


def boot(app, stock, data=b''):
    image = standalone(app, data)
    if stock:
        image = app[:512] + image[512:]
    m = Machine(image, uart_rate=11.5, tim6_per_slice=8)
    m.analog[1] = 0x900
    return ready(m)


def level(k, value):
    return bytes((1, 16, k+1 if k < 13 else k+84, value))


def learn(m):
    m.send(1, 16, 1)
    m.run(200)
    assert bytes.fromhex('01108001') in m.take()
    for k, code in enumerate(GROUPS):
        m.analog[6] = 160*(k+1)
        m.run(170)
        m.send(1, code, 1)
        m.run(100)
        frames = m.take()
        assert level(k, 2*k+2) in frames, (k, frames)
        m.analog[6] = 4080
        m.run(120)
    m.send(1, 16, 0)
    m.run(3100)
    m.take()
    listing(m)


def listing(m):
    m.send(1, 16, 2)
    m.run(400)
    frames = m.take()
    for k in range(24):
        assert level(k, 2*k+2) in frames, (k, frames)


RADIO = {5: 0x33, 6: 0x32, 10: 0x23, 11: 0x31, 12: 0x30}


def press(m, k):
    if k in RADIO:
        m.send(1, 0, 0x12)
        m.run(400)
        m.take()
    m.analog[6] = (k+1)*160
    m.run(220)
    m.analog[6] = 4080
    m.run(160)
    frames = m.take()
    if k in RADIO:
        assert bytes((1, 3, 0x82, RADIO[k])) in frames, (k, frames)
    elif k >= 13:
        assert bytes((1, 16, 112, k-12)) in frames, (k, frames)
    else:
        expected = ('01000000', '01001020', '01002109', '01002107', '01002108',
                    '', '', '01000701', '01071001', '01071000', '', '', '')[k]
        assert expected and bytes.fromhex(expected) in frames, (k, frames)
    assert all(f[0] != 0x34 for f in frames)


def wake(m, complete):
    m.set_input('B', 12, 1)
    m.run(31200)
    assert bytes.fromhex('01008953') in m.take()
    if complete:
        for code, delay in [(95, 100), (97, 3100), (98, 12000)]:
            m.send(1, 170, code)
            m.run(delay)
        assert not m.pin('B', 3)
    start = m.now
    m.set_input('B', 12, 0)
    m.run(5500)
    edges = [(t, v) for t, pin, v in pins(m, start) if pin == 'B14' and t >= 0]
    assert [v for _, v in edges] == [0, 1], edges
    assert abs(edges[1][0]-edges[0][0]-(1200 if complete else 5000)) < 100, edges


def migrate(m, ours):
    # Drive stock to flush its RAM cache before handing its flash to OpenFYT.
    m.send(1, 16, 1)
    m.run(200)
    m.analog[6] = 0x400
    m.run(170)
    m.send(1, 138, 1)
    m.run(180)
    m.analog[6] = 4080
    m.run(120)
    m.send(1, 16, 0)
    m.run(400)
    m.send(11, 3, 61)
    m.run(200)
    m.set_input('B', 12, 1)
    m.run(4800)
    data = bytes(m.flash)[0xe800:]
    new = boot(ours, False, data)
    new.send(1, 16, 2)
    new.run(400)
    assert level(23, 12) in new.take()
    new.analog[6] = 0x400
    new.run(250)
    assert bytes.fromhex('0110700b') in new.take()
    new.analog[6] = 4080
    new.run(200)
    new.send(1, 16, 0x20)
    new.run(450)
    assert level(23, 50) in new.take()
    assert bytes(new.flash)[0xf000:] == data[0x800:]


def hold(m, k):
    start = m.now
    m.analog[6] = (k+1)*160
    threshold, action, short = (2000, '01000002', '01002109') if k == 2 else (5000, '01001104', '01000701')
    m.run(threshold + 300)
    m.analog[6] = 4080
    m.run(160)
    frames = [(t, f) for t, f in heard(m, start) if t >= 0 and f in (action, short)]
    assert len(frames) == 1 and frames[0][1] == action, frames
    elapsed = frames[0][0]
    assert threshold <= elapsed < threshold + 300, frames
    return f'{elapsed} ms'


def check(app, stock, ours=None):
    m = boot(app, stock)
    jobs = [('pending', lambda: wake(m, False)), ('sleep', lambda: wake(m, True))]
    if stock and ours:
        jobs.append(('migration', lambda: migrate(m, ours)))

    def wheel():
        learn(m)
        if not stock:
            m.run(3000)
            listing(boot(app, False, bytes(m.flash)[0xe800:]))
        probes = [(k, lambda k=k: press(m, k)) for k in range(24)]
        probes.extend((f'hold {k}', lambda k=k: hold(m, k)) for k in (2, 7))
        results = forked(probes, limit=2)
        assert all(r.startswith('ok') for _, r in results), results
        return str(results[-2:])
    jobs.append(('wheel', wheel))
    results = forked(jobs)
    print(results, flush=True)
    assert all(r.startswith('ok') for _, r in results), results


if __name__ == '__main__':
    ours, *paths = sys.argv[1:]
    assert len(paths) == 2
    for path, digest in zip(paths, HASHES):
        update = bench.read_update(path)
        assert hashlib.sha256(update).hexdigest() == digest
        check(update[:-1], True, Path(ours).read_bytes())
    check(Path(ours).read_bytes(), False)
