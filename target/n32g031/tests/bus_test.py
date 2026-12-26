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


def deliver(app, events, flag=0):
    m = Machine(standalone(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    ready(m)
    start = m.now
    queue, free = [], 0.0
    ends = []
    for at, data in events:
        for value in data:
            free = max(free, at) + BYTE_MS
            queue.append((free, value))
        ends.append(free)
    count = 0
    while queue or m.now < start + free + 60:
        while queue and queue[0][0] <= m.now - start:
            count += 1
            m.bus(bytes([queue.pop(0)[1]]), err=flag if (flag and count % 4 == 0) else 0)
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
    m = Machine(standalone(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    # Before 10 s (with no 0xE9 TX yet), PA14 stays on SWCLK (AF0).
    assert m.regs.get(0x40010824, 0) == 0x10000440
    m.send(1, 0xAA, 0x60)
    m.run(500)
    m.send(1, 0, 0)
    m.run(5000)
    # After 10 s, PA14 switches to USART2_TX (AF1) with pull-up.
    assert m.regs.get(0x40010824, 0) == 0x11000440
    assert (m.regs.get(0x4001080C, 0) >> 28) == 0x5
    # Rate-limited TX burst exercises TXDEIE interrupt in bus_handler (IRQ 17 = exception 33).
    m.log.clear()
    before_irqs = m.interrupts.get(33, 0)
    payload = bytes(range(64))
    m.send(0xE9, *payload)
    m.run(40)
    tx2 = bytes(rest[0] for _, k, *rest in m.log if k == 'tx2')
    assert tx2 == payload, (len(tx2), tx2[:16])
    assert m.interrupts.get(33, 0) > before_irqs, 'TXDEIE ISR did not fire'
    # A 28-byte 0x2E frame (continuous, no idle gap) is delivered intact in one 0xE9 packet.
    long_frame = adapter(0x41, *range(24))
    assert len(long_frame) == 28
    m.log.clear()
    t0 = m.now
    m.bus(long_frame)
    m.run(20)
    e9 = [bytes.fromhex(text[2:]) for _, text in heard(m, t0) if text.startswith('e9')]
    assert e9 == [long_frame], e9
    # Single-byte 0xFF ACK followed immediately by 0x2E flushes both cleanly.
    m.log.clear()
    t0 = m.now
    m.bus(b'\xFF' + PRESS)
    m.run(20)
    e9 = [bytes.fromhex(text[2:]) for _, text in heard(m, t0) if text.startswith('e9')]
    assert e9 == [b'\xFF', PRESS], e9
    # Bytes of no known format leave after 6 ms, as with the original, and not at the first pause.
    m.log.clear()
    t0 = m.now
    m.bus(b'\x01\xBB', idle=True)
    m.run(3)
    assert not [text for _, text in heard(m, t0) if text.startswith('e9')]
    m.run(7)
    e9 = [bytes.fromhex(text[2:]) for _, text in heard(m, t0) if text.startswith('e9')]
    assert e9 == [b'\x01\xBB'], e9
    # Baud change while TX burst is in flight waits for TX drain + TXC before switching BRCF.
    m.log.clear()
    burst = bytes(range(30))
    m.send(0xE9, *burst)
    m.run(2)
    m.send(0x67, 0, 0xE1, 0)  # 57600 baud
    m.run(40)
    tx2 = bytes(rest[0] for _, k, *rest in m.log if k == 'tx2')
    assert tx2 == burst, (len(tx2), tx2)
    assert m.regs[USART2 + 8] == round(48000000 / 57600)
    print('tx/pa14/long_frame/idle/baud: ok', flush=True)


def confirmed(app):
    """Flash contents in which trial mode has already accepted this image."""
    flash, ident = bytearray(standalone(app)), int.from_bytes(app[0x30C:0x310], 'little')
    words = (0x314C5254, ident, ident ^ 0xFFFFFFFF, 1, 0x434F4E46)
    flash[0xE800:0xE800 + 4 * len(words)] = b''.join(w.to_bytes(4, 'little') for w in words)
    return bytes(flash)


def blocks(m, since):
    return [bytes.fromhex(text[2:]) for _, text in heard(m, since) if text.startswith('e9')]


def diag(m):
    m.take()
    m.send(0xF2)
    m.run(20)
    return next(p for p in m.take() if p[:2] == b'\xf2\x01')


def mark(m):
    m.log.clear()
    return m.now


def test_gaps_stalls_and_overflow(app):
    m = Machine(standalone(app), uart_rate=11.52, uart2_rate=3.84)
    m.analog[1] = 110 << 4
    ready(m)
    # A pause after every byte must not turn each one into a block of its own.
    start = mark(m)
    for value in PRESS + RELEASE:
        m.bus(bytes([value]), idle=True)
        m.run(1.5)
    m.run(10)
    assert blocks(m, start) == [PRESS, RELEASE], blocks(m, start)
    # While flash is written the CPU stands still and DMA goes on, so a stall arrives as one lump.
    # It fills almost the whole ring, from different places in it, and nothing is lost.
    for size in (500, 505, 511, 12, 500):
        frames = b''.join(adapter(0x24, i & 0xFF, i >> 8) for i in range(size // 6)) + b'\xff' * (size % 6)
        start = mark(m)
        m.bus(frames, idle=True)
        m.run(120)
        assert b''.join(blocks(m, start)) == frames, size
    counts = diag(m)
    assert counts[26] == 0 and counts[35:37] == b'\0\0', 'an overflow that did not happen'
    # Byte by byte over many turns of the ring, still no false overflow.
    start, sent = mark(m), b''
    for i in range(400):
        piece = adapter(0x24, i & 0xFF, i >> 8)
        sent += piece
        m.bus(piece)
        m.run(2)
    m.run(20)
    assert b''.join(blocks(m, start)) == sent
    assert diag(m)[35:37] == b'\0\0'
    # A real overflow is counted once, and the next frame arrives intact.
    m.bus(bytes([0x24]) * 600)
    m.run(50)
    start = mark(m)
    m.bus(PRESS, idle=True)
    m.run(10)
    assert blocks(m, start) == [PRESS], blocks(m, start)
    assert diag(m)[35:37] == b'\0\1'
    m.send(0xF4, 3)
    m.run(20)
    assert diag(m)[29:55] == bytes(26)
    print('gaps/stalls/overflow: ok', flush=True)


def test_baud_under_traffic(app):
    """A change of speed is not put off by data that keeps coming, and splits it at the right byte."""
    m = Machine(confirmed(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    ready(m)
    before, after = bytes(i & 0xFF for i in range(290)), bytes(0xFF - (i & 0xFF) for i in range(200))
    m.send(0xE9, *before)
    m.send(0x67, 0, 0xE1, 0)
    for at in range(0, len(after), 20):
        m.send(0xE9, *after[at:at + 20])
        m.run(4)
        if m.regs[USART2 + 8] == 1250:
            assert bytes(m.sent2) == before[:len(m.sent2)], 'data for the new speed left at the old one'
    m.run(200)
    assert bytes(m.sent2) == before + after and m.regs[USART2 + 8] == round(48000000 / 57600)
    print('baud under traffic: ok', flush=True)


def test_early_tx_and_sleep_with_can_traffic(app):
    early = bytes([0xFF, 0x2E, 0x81, 0x01, 0x01, 0x7C])
    # An image that is not confirmed yet leaves PA14 to the debug probe for 10 s.
    m = Machine(standalone(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    m.send(0xE9, *early)
    m.run(3000)
    assert m.regs.get(0x40010824, 0) == 0x10000440 and not m.sent2
    m.run(2500)
    m.send(0xE9, *early)
    m.run(20)
    assert m.regs.get(0x40010824, 0) == 0x11000440 and bytes(m.sent2) == early
    # A confirmed one switches PA14 at its first byte, so that nothing is lost.
    m = Machine(confirmed(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    assert m.regs.get(0x40010824, 0) == 0x10000440
    m.send(1, 0xAA, 0x60)
    m.run(200)
    m.log.clear()
    m.send(0xE9, *early)
    m.run(20)
    assert m.regs.get(0x40010824, 0) == 0x11000440, 'PA14 did not switch on early 0xE9 TX'
    tx2 = bytes(rest[0] for _, k, *rest in m.log if k == 'tx2')
    assert tx2 == early, tx2
    # Continuous CANbus RX traffic must NOT block entering PWR_SLEEP (slow_down).
    m.send(1, 0, 0)
    m.run(500)
    m.set_input('B', 12, 1)
    end = m.now + 45000
    while m.now < end and (m.regs.get(0x40021004, 0) & 3) != 0:
        m.bus(PRESS, idle=True)
        m.run(50)
        for p in m.take():
            if p[:3] == b'\x01\x00\x89' and 0x53 <= p[3] <= 0x55:
                m.send(1, 0xAA, {0x53: 0x5F, 0x54: 0x61, 0x55: 0x62}[p[3]])
    assert (m.regs.get(0x40021004, 0) & 3) == 0, 'CANbus RX blocked slow_down()'
    print('early_tx/sleep_under_can_rx: ok', flush=True)


def main(app):
    busy = [(4 * i, PRESS if i == 20 else RELEASE if i == 45 else OTHER) for i in range(120)]
    single = [(0, PRESS), (90, RELEASE), (300, PRESS), (308, RELEASE)]
    for name, events in (('single keys', single), ('busy line', busy)):
        for fault, flag in (('clean', 0), ('noise', 4), ('framing', 2), ('overrun', 8)):
            print('%s, %s: at most %.1f ms late' % (name, fault, deliver(app, events, flag)), flush=True)
    test_tx_pa14_and_long_frame(app)
    test_early_tx_and_sleep_with_can_traffic(app)
    test_gaps_stalls_and_overflow(app)
    test_baud_under_traffic(app)


if __name__ == '__main__':
    main(Path(sys.argv[1]).read_bytes())
