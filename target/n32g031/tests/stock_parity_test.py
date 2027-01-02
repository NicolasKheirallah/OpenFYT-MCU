"""Paired stock regression probes. Pass a built app and the 2026.07.21 full HEX.

The original is never distributed. Each probe forks the same idle snapshot.
The short and touch probes deliberately expect different results for truncated
requests. Stock reuses prior payload bytes. OpenFYT rejects the incomplete write.
The machine checks protocol and edge order, not physical timing.
"""
import hashlib
import sys
from pathlib import Path

from compare import PERIODIC
from rig import Machine, forked, frame, heard, image_options, installed, pins, read_hex

STOCK = '625bdcd20b9e549a70a492855b35a48c512de6192fc84ac81347cb7786e89cfb'


def exchange(m, data, ms=50):
    m.take()
    m.log.clear()
    start = m.now
    if data:
        raw = bytearray(frame(bytes.fromhex(data.lstrip('!'))))
        if data.startswith('!'):
            raw[-1] ^= 1
        m.host(raw)
    m.run(ms)
    return [h for _, h in heard(m, start)]


def edges(m, name):
    return [row[3] for row in m.log if row[1:3] == ('pin', name)]


def exercise(m, case, stock, tv_ir=True):
    if case == 'source':
        exchange(m, '', 1700)
        exchange(m, '0100a0', 800)
        for command in ('010012', '01001b', '010017'):
            exchange(m, command, 300)
            assert not edges(m, 'A13'), (command, edges(m, 'A13'))
        exchange(m, '010010', 100)
        assert edges(m, 'A13') == [1]
    elif case == 'retained amplifier':
        from compare import SUSPEND
        # Reach the same settled state as the long line tests.
        exchange(m, '', 1700)
        exchange(m, '0100a0', 800)
        exchange(m, '010057', 700)
        for step in SUSPEND:
            step(m)
        m.run(12000)
        m.set_input('B', 12, 0)
        wake = exchange(m, '', 3500)
        assert wake[:6] == ['01001700', '0a400000', '01000031',
                            '0a400000', '01000031', '01008800'], wake[:8]
        exchange(m, '01aa60', 500)
        start = m.now
        replies = exchange(m, '010000', 7500)
        assert '01002302' not in replies
        # The dump is independent of the ACC clock. The next report
        # arrives about 190 ms after this particular request.
        ticks = [t for t, frame_hex in heard(m, start) if frame_hex == '01000031']
        rises = [t for t, pin, level in pins(m, start) if pin == 'B13' and level == 1]
        assert len(ticks) >= 7 and len(rises) == 1, (ticks, rises)
        assert abs(rises[0] - ticks[6]) <= 10 and abs(rises[0] - 6194) <= 60, (ticks, rises)
    elif case == 'restart':
        start = m.now
        replies = exchange(m, '01aa70', 11000)
        periodic = [x for x in replies if PERIODIC.fullmatch(x)]
        assert periodic == ['0a400000', '01000031', '01008800', '01008800', '01008800',
                            '01000001', '01000001', '01000021', '0a400000', '01000031',
                            '01000001', '01000021', '010005f2', '0100d1ff', '0100d2ff',
                            '01001700', '0a400000', '01000031', '01000001', '01000021',
                            '01000601', '01001700', '0a400000', '01000031', '01000001',
                            '01000021'], periodic
        for pin, value, target in [('B14', 0, 1000), ('B14', 1, 6000), ('B3', 1, 7000), ('A13', 1, 9050)]:
            times = [t for t, name, level in pins(m, start) if name == pin and level == value]
            assert times and abs(times[0] - target) <= 35, (pin, times)
        notice = ['0a400000', '01000031', '01001200', '01008800', '01008800', '01000000', '01008800']
        assert any(replies[i:i+len(notice)] == notice for i in range(len(replies))), replies[:12]
    elif case == 'settled mute':
        exchange(m, '', 1700)
        exchange(m, '0100a0', 800)
        start = m.now
        exchange(m, '01aa71', 100)
        changed = [(pin, level) for _, pin, level in pins(m, start) if pin in ('A13', 'B6')]
        assert changed == [('B6', 0), ('A13', 1)], changed
    elif case == 'mute':
        exchange(m, '01aa71', 100)
        assert edges(m, 'B6') == [0]
        frames = exchange(m, '010000', 100)
        assert '01012101' not in frames and edges(m, 'B6') == [1], (frames, edges(m, 'B6'))
        exchange(m, '', 2000)
        assert edges(m, 'A13') == [1], edges(m, 'A13')
    elif case == 'reports':
        reports = ('01000031', '01000001', '010005f2', '0100d1ff', '0100d2ff', '01000601', '01001700')
        got = [x for x in exchange(m, '', 3000) if x in reports]
        assert got == [reports[i] for i in (6, 0, 2, 3, 4, 6, 0, 5, 6, 0, 1)], got
        m.set_input('B', 12, 1)
        got = exchange(m, '', 4000)
        assert not any(x.startswith('0a') for x in got), got
        assert sum(got[i:i+3] == ['0100d1ff', '01000022', '01000032']
                   for i in range(len(got))) >= 3, got
    elif case == 'periodic touch':
        got = [x for x in exchange(m, 'e600c8000064', 700) if PERIODIC.fullmatch(x)]
        assert got == ['01000031', '010005f2', '0100d1ff', '0100d2ff', '01001700'], got
    elif case == 'periodic shutdown':
        exchange(m, '010057', 4500)
        got = [x for x in exchange(m, '010001', 1200) if PERIODIC.fullmatch(x)]
        assert got == ['01001700', '0a400000', '01000031', '01008800', '01008800',
                       '01008800', '0a400000', '01000031', '01008800'], got
    elif case == 'periodic amplifier restart':
        exchange(m, '010057', 4500)
        got = [x for x in exchange(m, '01aa70', 1200) if PERIODIC.fullmatch(x)]
        assert got[-6:] == ['01008800', '01008800', '01008800',
                            '0a400000', '01000031', '01008800'], got
    elif case == 'periodic loss':
        m.analog[1] = 0x30 << 4
        got = [x for x in exchange(m, '', 1800) if PERIODIC.fullmatch(x)]
        assert got == ['01000020', '01001700', '01000031', '010005f2',
                       '0100d130', '0100d2ff', '01000020', '0a400000',
                       '01000031', '01008800'], got
    elif case == 'player':
        # Raw mode 8 retains the FD byte. Other modes reset it on entry.
        for change, expected in [('740501 74060201 0b0201', 'b4'), ('74030001', '34'),
                                 ('0b0201 74030001', 'b4'), ('74010001', '34')]:
            exchange(m, '010017')
            for payload in change.split():
                exchange(m, payload)
            got = exchange(m, '01001a')
            assert '0100fd' + expected in got, (change, got)
        exchange(m, '010012')
        assert '0100fd82' in exchange(m, '01001a')
    elif case == 'dvd':
        exchange(m, '010010', 40)
        exchange(m, 'e4cc02000000', 40)
        exchange(m, '010012', 40)
        frames = exchange(m, '010010', 400)
        assert '01a1025a' not in frames and '01a15005' in frames, frames
        assert '01a10224' in exchange(m, '010017', 500)
        frames = exchange(m, '010010', 400)
        assert [x for x in frames if x.startswith('01a1')] == ['01a10260', '01a15005'], frames
    elif case == 'adapter':
        m.run(2700)
        data = bytes(range(1, 22))
        exchange(m, 'e9' + data.hex(), 200)
        m.log.clear()
        start = m.now
        m.bus(data, idle=True)
        m.run(200)
        chunks = [h[2:] for _, h in heard(m, start) if h.startswith('e9')]
        assert chunks == [data[:12].hex(), data[12:].hex()], chunks
    elif case == 'camera':
        exchange(m, '0100c4', 350)
        replies = exchange(m, '0100c5', 350)
        observed = [h for h in replies if h.startswith(('010023', '010012'))]
        assert observed[:3] == ['01002303', '01002303', '01001200'], observed
        assert 0 in edges(m, 'A8')
        start = m.now
        replies = exchange(m, '0100c4', 1200)
        assert replies.count('01002302') == 10, replies
        releases = [t for t, frame_hex in heard(m, start) if frame_hex == '01002302']
        assert all(95 <= b - a <= 105 for a, b in zip(releases, releases[1:])), releases
    elif case == 'gate':
        exchange(m, '010001', 1500)
        exchange(m, '01aa63', 100)
        assert '01012101' not in exchange(m, '010000', 200)
        assert '01005601' not in exchange(m, '010057', 200)
    elif case == 'zero':
        m.run(1700)
        exchange(m, '0100a0', 800)
        exchange(m, '7600', 10)
        assert edges(m, 'A13') == [1, 0], edges(m, 'A13')
    elif case == 'fixed':
        for code, reply in [('76', '01007900'), ('77', '01007901')]:
            start = m.now
            exchange(m, '0100' + code, 180)
            marks = [row[0] for row in m.log if row[1:3] == ('pin', 'A11')]
            acks = [t for t, h in heard(m, start) if h == reply]
            assert len(marks) >= 67 and len(acks) == 1, (len(marks), acks)
            assert acks[0] >= round(marks[-1] - start), (marks[-1] - start, acks)
    elif case == 'panel table':
        # A six-byte query needs the next byte before either MCU dispatches it.
        assert not any(p.startswith('c5') for p in exchange(m, 'c5', 1500))
        tables = [p for p in exchange(m, 'c5', 1500) if p.startswith('c5')]
        assert len(tables) == 1 and len(bytes.fromhex(tables[0])) == 57, tables
    elif case == 'tv':
        exchange(m, '010011')
        for mode, expected in [('a0', False), ('a2', tv_ir)]:
            exchange(m, '0102' + mode)
            exchange(m, '010128', 150)
            marks = edges(m, 'A11')
            assert len(marks) >= 67 if expected else not marks, mode
        exchange(m, '010130', 190)
        assert not edges(m, 'A11')
        exchange(m, '', 150)
        marks = edges(m, 'A11')
        assert len(marks) >= 67 if tv_ir else not marks, marks
    elif case == 'touch':
        for data in ('e601000100', 'e601'):
            exchange(m, data, 240)
            assert (len(edges(m, 'A11')) >= 67) == (stock or data != 'e601'), data
    elif case == 'indicators':
        m.run(2500)
        m.set_input('F', 6, 0)
        assert '01001701' in exchange(m, '', 500)
        m.set_input('F', 6, 1)
        assert '01001700' not in exchange(m, '', 1400)
        assert '01001700' in exchange(m, '', 900)
    else:
        for first, last, expected in [('062307', '0624', ['062407']),
                                      ('0c0101', '0c02', ['0c0201']),
                                      ('3200070109', '32020311', ['330203', '331109']),
                                      ('!67040506', '6700', ['67000506'])]:
            exchange(m, first)
            replies = exchange(m, last)
            got = [h for h in replies if h.startswith(expected[0][:2])]
            assert got == (expected if stock else []), (last, got)


def main():
    stock = read_hex(sys.argv[2])
    if hashlib.sha256(stock).hexdigest() != STOCK:
        raise SystemExit('Expected the 2026.07.21 full flash image')
    app = Path(sys.argv[1]).read_bytes()
    failures = 0
    for side, machine in [('stock', Machine(stock)),
                          ('OpenFYT', Machine(installed(stock, app, confirmed=True), uart_rate=11.5, tim6_per_slice=8))]:
        start = machine.now
        cold = exchange(machine, '', 3000)
        fan = [t for t, name, level in pins(machine, start) if name == 'C15' and level == 1]
        assert fan and fan[0] <= 68, (side, fan)  # 8 ms stock plus the existing 60 ms allowance.
        machine.set_input('B', 12, 0)
        machine.run(2500)
        exchange(machine, '01aa60', 500)
        init = exchange(machine, '010000', 2500)
        for label, replies, sequence in [
            ('cold', cold, ['01000061', '0100d1ff', '01000022', '01000032']),
            ('init', init, ['01000001', '01012101', '010005f2', '01000001', '010011dd', '01009600']),
        ]:
            ok = any(replies[i:i+len(sequence)] == sequence for i in range(len(replies)))
            print(side, label, 'ok' if ok else ('FAILED', replies[:12]))
            failures += not ok
        cases = ['short', 'camera', 'gate', 'zero', 'fixed', 'panel table', 'tv', 'touch', 'indicators', 'periodic touch', 'periodic shutdown', 'periodic amplifier restart', 'periodic loss', 'adapter', 'player', 'dvd', 'reports', 'mute', 'source', 'restart', 'settled mute', 'retained amplifier']
        tv_ir = side == 'stock' or 'tv-ir' not in image_options(app)[1]
        jobs = [(name, lambda n=name: exercise(machine, n, side == 'stock', tv_ir)) for name in cases]
        for name, result in forked(jobs, limit=3):
            if name in ('short', 'touch') and result.startswith('ok'):
                result += ' (stock retained bytes)' if side == 'stock' else ' (incomplete request rejected)'
            print(side, name, result)
            failures += not result.startswith('ok')
    return failures


if __name__ == '__main__':
    raise SystemExit(main())
