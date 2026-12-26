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


def main(app):
    busy = [(4 * i, PRESS if i == 20 else RELEASE if i == 45 else OTHER) for i in range(120)]
    single = [(0, PRESS), (90, RELEASE), (300, PRESS), (308, RELEASE)]
    for name, events in (('single keys', single), ('busy line', busy)):
        for fault, flag in (('clean', 0), ('noise', 4), ('framing', 2), ('overrun', 8)):
            print('%s, %s: at most %.1f ms late' % (name, fault, deliver(app, events, flag)), flush=True)


if __name__ == '__main__':
    main(Path(sys.argv[1]).read_bytes())
