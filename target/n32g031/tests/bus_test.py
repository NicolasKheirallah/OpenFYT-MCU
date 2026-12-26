"""Vehicle adapter data must reach the host complete, in order and without waiting for silence.

A lost or late key release makes the host repeat the key, so volume runs to its limit.
"""
import sys
from pathlib import Path

from rig import USART2, Machine, heard, ready, standalone

BYTE_MS = 10 / 38.4


def adapter(kind, *data):
    body = [kind, len(data), *data]
    return bytes([0x2E, *body, ~sum(body) & 0xFF])


PRESS, RELEASE, OTHER = adapter(0x20, 1, 1), adapter(0x20, 1, 0), adapter(0x24, 0, 1, 2, 3)


class Line(Machine):
    """Sets an error flag together with every fourth received byte."""
    flag = count = 0

    def _read(self, uc, offset, size, base):
        value = super()._read(uc, offset, size, base)
        if base + offset == USART2 and value & 0x20:
            self.count += 1
            if self.count % 4 == 0:
                value |= self.flag
        return value


def deliver(app, events, flag=0):
    m = Line(standalone(app))
    m.analog[1] = 110 << 4
    ready(m)
    m.flag, start = flag, m.now
    queue, free = [], 0.0
    ends = []
    for at, data in events:
        for value in data:
            free = max(free, at) + BYTE_MS
            queue.append((free, value))
        ends.append(free)
    while queue or m.now < start + free + 60:
        while queue and queue[0][0] <= m.now - start:
            m.bus(bytes([queue.pop(0)[1]]))
        m.step()
    got, arrivals = b'', []
    for at, text in heard(m, start):
        if text.startswith('e9'):
            part = bytes.fromhex(text[2:])
            assert len(part) <= 21, 'a block of %d bytes' % len(part)
            got += part
            arrivals += [at] * len(part)
    sent = b''.join(data for _, data in events)
    assert got == sent, 'lost or changed bytes: sent %d, got %d' % (len(sent), len(got))
    done, worst = 0, 0
    for end, (_, data) in zip(ends, events):
        done += len(data)
        worst = max(worst, arrivals[done - 1] - end)
    assert worst <= 12, 'a frame arrived %.1f ms late' % worst
    return worst


def test_tx_pa14_and_long_frame(app):
    m = Machine(standalone(app))
    m.analog[1] = 110 << 4
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    # Before 10 s, PA14 stays on SWCLK (AF0).
    assert m.regs.get(0x40010824, 0) == 0x10000440
    m.send(1, 0xAA, 0x60)
    m.run(500)
    m.send(1, 0, 0)
    m.run(5000)
    # After 10 s, PA14 switches to USART2_TX (AF1) with pull-up.
    assert m.regs.get(0x40010824, 0) == 0x11000440
    assert (m.regs.get(0x4001080C, 0) >> 28) == 0x5
    # Host -> CANbox ACK (0xE9 0xFF) reaches USART2 TX.
    m.log.clear()
    m.send(0xE9, 0xFF, 0x2E, 0x81, 0x01, 0x01, 0x7C)
    m.run(20)
    tx2 = bytes(rest[0] for _, k, *rest in m.log if k == 'tx2')
    assert tx2 == bytes([0xFF, 0x2E, 0x81, 0x01, 0x01, 0x7C]), tx2
    # A 28-byte 0x2E frame at 38400 baud (7.3 ms) is delivered intact in one 0xE9 packet.
    long_frame = adapter(0x41, *range(24))
    assert len(long_frame) == 28
    m.log.clear()
    t0 = m.now
    for i, b in enumerate(long_frame):
        while m.now < t0 + i * BYTE_MS:
            m.step()
        m.bus(bytes([b]))
    m.run(20)
    e9 = [bytes.fromhex(text[2:]) for _, text in heard(m, t0) if text.startswith('e9')]
    assert e9 == [long_frame], e9
    print('tx/pa14/long_frame: ok', flush=True)


def main(app):
    busy = [(4 * i, PRESS if i == 20 else RELEASE if i == 45 else OTHER) for i in range(120)]
    single = [(0, PRESS), (90, RELEASE), (300, PRESS), (308, RELEASE)]
    for name, events in (('single keys', single), ('busy line', busy)):
        for fault, flag in (('clean', 0), ('noise', 4), ('framing', 2), ('overrun', 8)):
            print('%s, %s: at most %.1f ms late' % (name, fault, deliver(app, events, flag)), flush=True)
    test_tx_pa14_and_long_frame(app)


if __name__ == '__main__':
    main(Path(sys.argv[1]).read_bytes())
