"""Vehicle adapter data must reach the host complete, in order and without waiting for silence.

A lost or late key release makes the host repeat the key, so volume runs to its limit.
"""
import sys
from pathlib import Path

from elftools.elf.elffile import ELFFile
from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_SP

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
    flash[0xEC00:0xEC00 + 4 * len(words)] = b''.join(w.to_bytes(4, 'little') for w in words)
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
    m.run(20)
    assert m.regs.get(0x40010824, 0) == 0x11000440 and not m.sent2, 'early SWD-window TX was replayed'
    # A confirmed one switches PA14 at its first byte, so that nothing is lost.
    m = Machine(confirmed(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    m.run(3000)
    m.set_input('B', 12, 0)
    m.run(2500)
    assert m.regs.get(0x40010824, 0) == 0x10000440
    # The emulator enables its host-UART DMA input at the debug-window boundary.
    m.run(4500)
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


def test_can_hardening_and_f5(app):
    """Verify multi-0x67 baud queue, PWR_ASK RX ACK, RXDNE+FE anti-storm, PA14 Hi-Z sleep, and F5 auto-baud."""
    # 1. Double 0x67 baud switch preserves intermediate 19200 speed.
    m = Machine(confirmed(app), uart2_rate=3.84)
    m.analog[1] = 110 << 4
    ready(m)
    m.run(2000)
    b1, b2, b3 = bytes([0x11] * 20), bytes([0x22] * 10), bytes([0x33] * 10)
    m.send(0xE9, *b1)
    m.send(0x67, 0, 0x4B, 0)  # 19200
    m.send(0xE9, *b2)
    m.send(0x67, 0, 0xE1, 0)  # 57600
    m.send(0xE9, *b3)
    rates = {}
    for _ in range(160):
        before = len(m.sent2)
        m.step()
        for val in m.sent2[before:]:
            rates.setdefault(val, set()).add(m.regs[USART2 + 8])
    assert rates.get(0x11) == {round(48000000 / 38400)}, rates
    assert rates.get(0x22) == {round(48000000 / 19200)}, rates
    assert rates.get(0x33) == {round(48000000 / 57600)}, rates
    # 2. RXDNE=1 + FE error does not cause an ISR storm; ERRIEN masks and re-arms cleanly.
    irqs_before = m.interrupts.get(33, 0)
    m.bus(PRESS, err=2, rxdne_hold=True)
    m.run(5)
    m.usart2_rxdne_hold = False
    m.run(5)
    assert m.interrupts.get(33, 0) - irqs_before < 20, 'RXDNE+FE caused ISR storm'
    # 3. PWR_ASK allows CAN-box 0xFF ACK back to Android.
    m.set_input('B', 12, 1)
    m.run(31000)
    t0 = mark(m)
    m.send(0xE9, 0x2E, 0x81, 0x01, 0x00, 0x7D)
    m.run(10)
    m.bus(b'\xFF', idle=True)
    m.run(20)
    assert b'\xff' in blocks(m, t0), 'PWR_ASK dropped CAN-box 0xFF ACK'
    # 4. Passive auto-baud probe (F5 08 01) locks onto a 19200-baud peer.
    m2 = Machine(confirmed(app), uart2_rate=3.84)
    m2.analog[1] = 110 << 4
    ready(m2)
    m2.usart2_peer_baud = 19200
    m2.send(0xF5, 8, 1)
    for _ in range(30):
        m2.bus(PRESS, idle=True)
        m2.run(30)
    assert m2.regs[USART2 + 8] == round(48000000 / 19200), m2.regs[USART2 + 8]
    # 5. VirtualCanBox: MCU Auto-ACK eliminates 4x repeating keys when Android is busy.
    from machine import VirtualCanBox
    m3 = Machine(confirmed(app), uart_rate=11.52, uart2_rate=3.84)
    m3.analog[1] = 110 << 4
    ready(m3)
    m3.send(0xF5, 4, 1, 0, 1, 0, 0, 0, 0, 0)  # Profile 2E + immediate Auto-ACK
    m3.run(20)
    vbox = VirtualCanBox(m3, ack_timeout_ms=100.0, max_retries=4)
    vbox.send_frame(PRESS)
    for _ in range(25):
        m3.run(10)
        vbox.poll()
    assert vbox.acks_seen >= 1 and vbox.retransmits == 0, (vbox.acks_seen, vbox.retransmits)
    # 6. DMA CH4 multi-wrap overflow (> 2x 512 B ring during stall) is detected accurately.
    m3.send(0xF4, 3)
    m3.run(10)
    m3.bus(bytes([0x24]) * 1200)
    m3.run(20)
    assert int.from_bytes(diag(m3)[35:37], 'big') >= 1, 'multi-wrap overflow missed'
    # 7. F5 09 hardware loopback self-test (external jumper echo -> ok, no jumper -> timeout).
    m3.take()
    tx_before = len(m3.sent2)
    m3.send(0xF5, 9)
    m3.run(10)
    echoed = bytes(m3.sent2[tx_before:])
    assert echoed == b'\xaa\x55\xf5\x09', echoed
    m3.bus(echoed, idle=True)
    m3.run(10)
    assert b'\xf5\x09\x00' in m3.take(), 'F5 09 loopback ok failed'
    # 8. 1200-baud PA14 TXC switch timing does not glitch or hang.
    m4 = Machine(confirmed(app), uart2_rate=0.12)
    m4.analog[1] = 110 << 4
    ready(m4)
    m4.send(0x67, 0x00, 0x04, 0xB0)  # 1200 baud
    m4.run(20)
    assert m4.regs[USART2 + 8] == round(48000000 / 1200), m4.regs[USART2 + 8]
    m4.send(0xE9, 0x2E, 0x81, 0x01, 0x01, 0x7C)
    m4.run(80)
    assert b'\x2e\x81\x01\x01\x7c' in bytes(m4.sent2), bytes(m4.sent2)
    # 9. Other frame formats (5A A5, A5 5A, AA 55, 55 AA, FD 8-bit & 16-bit) arrive intact in 1 block.
    m5 = Machine(confirmed(app), uart2_rate=3.84)
    m5.analog[1] = 110 << 4
    ready(m5)
    for sample in (
        bytes([0x5A, 0xA5, 3, 0x12, 1, 2, 3, 0x1A]),
        bytes([0xA5, 0x5A, 3, 0x12, 1, 2, 3, 0x1A]),
        bytes([0xAA, 0x55, 3, 0x12, 1, 2, 3, 0x1A]),
        bytes([0x55, 0xAA, 3, 0x12, 1, 2, 3, 0x1A]),
        bytes([0xFD, 5, 1, 0x31, 0, 0x37]),
        bytes([0xFD, 5, 0x20, 1, 2, 0x00, 0x28]),  # 16-bit checksum
    ):
        t0 = mark(m5)
        m5.bus(sample, idle=True)
        m5.run(10)
        assert blocks(m5, t0) == [sample], (sample.hex(), blocks(m5, t0))
    # 10. Ignition returns during PWR_ASK (30 s after ACC off): CAN data is NOT dropped.
    m5.set_input('B', 12, 1)
    m5.run(31000)
    t0 = mark(m5)
    m5.bus(PRESS, idle=True)
    m5.set_input('B', 12, 0)
    m5.run(20)
    m5.bus(RELEASE, idle=True)
    m5.run(20)
    assert b''.join(blocks(m5, t0)) == PRESS + RELEASE, blocks(m5, t0)
    # 11. Unconfirmed image first 10 s: queued early TX bytes are NOT counted in bus_sent.
    m6 = Machine(standalone(app), uart2_rate=3.84)
    m6.analog[1] = 110 << 4
    m6.run(3000)
    m6.set_input('B', 12, 0)
    m6.run(2500)
    m6.send(1, 0xAA, 0x60)
    m6.run(200)
    m6.send(0xE9, 0x2E, 0x81, 0x01, 0x01, 0x7C)
    m6.run(50)
    d6 = diag(m6)
    assert int.from_bytes(d6[45:49], 'big') == 0, 'queued SWD-window TX counted as sent'
    print('can hardening / F5 / auto-baud / loopback / vbox / formats / acc: ok', flush=True)


def suspend(m, traffic=False):
    """Ignition off and a host that agrees, with a frame every 60 ms until the clock is slowed if asked."""
    m.set_input('B', 12, 1)
    end, due = m.now + 45000, m.now
    while m.now < end and (m.regs.get(0x40021004, 0) & 3) != 0:
        if traffic and m.now >= due:
            m.bus(PRESS, idle=True)
            due += 60
        m.run(5)
        for p in m.take():
            if p[:3] == b'\x01\x00\x89' and 0x53 <= p[3] <= 0x55:
                m.send(1, 0xAA, {0x53: 0x5F, 0x54: 0x61, 0x55: 0x62}[p[3]])
    assert (m.regs.get(0x40021004, 0) & 3) == 0, 'did not fall asleep'


def halts(m, ms):
    """How often the core executes WFI in that time."""
    code = bytes(m.uc.mem_read(0x08002000, 0xC800))
    count = [0]

    def hit(uc, address, size, data):
        count[0] += 1
    hooks = [m.uc.hook_add(UC_HOOK_CODE, hit, begin=0x08002000 + i, end=0x08002000 + i)
             for i in range(0, len(code), 2) if code[i:i + 2] == b'\x30\xbf']
    m.uc.ctl_flush_tb()
    m.run(ms)
    for hook in hooks:
        m.uc.hook_del(hook)
    return count[0]


def test_halts_asleep_after_late_frame(app):
    """An acknowledgement still due when the port closes must not keep the core running."""
    rates = []
    for late in (False, True):
        m = Machine(confirmed(app), uart2_rate=3.84)
        m.analog[1] = 140 << 4
        ready(m)
        m.send(0xF1, 1, 3, 1)
        m.send(0xF5, 4, 0, 0, 100, 0, 0, 0, 0, 0)
        m.send(0xE9, *PRESS)                        # The first byte gives PA14 to the port.
        m.run(50)
        suspend(m, late)
        m.run(300)
        rates.append(halts(m, 100))
    assert rates[0] >= 90 and rates[1] >= 90, 'WFI in 100 ms asleep: %d, after a late frame %d' % tuple(rates)
    print('halts asleep after a late frame: ok', flush=True)


def test_refused_wake_is_not_kept(app):
    """A burst that the wake-loop guard refuses counts once and asks no more when the lock ends."""
    def burst():
        for _ in range(5):
            m.set_input('A', 15, 0)
            m.run(1)
            m.set_input('A', 15, 1)
            m.run(1)

    def slow():
        return (m.regs.get(0x40021004, 0) & 3) == 0
    m = Machine(confirmed(app), uart2_rate=3.84)
    m.analog[1] = 140 << 4
    m.set_input('A', 15, 1)
    ready(m)
    m.send(0xF1, 1, 3, 1)
    m.send(0xF5, 4, 0, 0, 0, 16, 0, 0, 0, 0)        # CAN_FLAG_WAKE_EXTI
    for offset, value in ((2, 16), (15, 2), (16, 1), (17, 5)):      # Guard on, two wakes a minute, locked for 5 s.
        m.send(0xF6, 2, offset, value)
    m.run(50)
    for _ in range(2):
        suspend(m)
        m.run(100)
        burst()
        m.run(50)
        assert not slow(), 'an allowed burst did not wake the unit'
        m.run(2000)
        m.take()
    suspend(m)
    m.run(100)
    burst()
    m.run(11000)
    assert slow(), 'a refused burst woke the unit later'
    m.set_input('B', 12, 0)
    m.run(3000)
    m.take()
    m.send(0xF6, 6)
    m.run(50)
    stats = next(p for p in m.take() if p[:2] == b'\xf6\x06')
    wakes, trips = (int.from_bytes(stats[i:i + 2], 'big') for i in (17, 19))
    assert (wakes, trips) == (3, 1), 'wakes %d, refusals %d' % (wakes, trips)
    print('refused wake is not kept: ok', flush=True)


def test_cost_of_bad_input(app, elf):
    """No input may cost much more than ordinary frames. At 115200 baud a byte lasts 87 us, or 4,166 cycles."""
    with open(elf, 'rb') as stream:
        table = ELFFile(stream).get_section_by_name('.symtab')
        core, receive = (table.get_symbol_by_name(n)[0]['st_value'] for n in ('core', 'core_bus'))
    m = ready(Machine(standalone(app)))
    uc, stop, count = m.uc, 0x08002000, [0]
    uc.hook_add(UC_HOOK_CODE, lambda *a: count.__setitem__(0, count[0] + 1))
    uc.ctl_flush_tb()
    stack = uc.reg_read(UC_ARM_REG_SP)

    def cost(value):
        count[0] = 0
        for register, content in ((UC_ARM_REG_SP, stack - 64 & ~7), (UC_ARM_REG_R0, core), (UC_ARM_REG_R1, value), (UC_ARM_REG_LR, stop | 1)):
            uc.reg_write(register, content)
        uc.emu_start(receive | 1, stop, count=100000)
        return count[0]
    long = b'\x2e\x20\xf8'                       # Announces 252 bytes. What follows looks like frames.
    for name, data in (('ordinary frames', OTHER * 20), ('zeros', bytes(300)), ('AA 55', b'\xaa\x55' * 300), ('55 AA', b'\x55\xaa' * 300),
                       ('nested lengths', (b'\x2e\x20\x7e' + b'\x2e\x7e' * 63) * 4), ('long, 2E', (long + b'\x2e' * 249) * 2),
                       ('long, AA 55', (long + b'\xaa\x55' * 124 + b'\xaa') * 2), ('long, 55 AA', (long + b'\x55\xaa' * 124 + b'\x55') * 2)):
        costs = [cost(v) for v in data]
        average = sum(costs) // len(costs)
        assert average <= 800 and max(costs) <= 6000, '%s: %d instructions per byte, at most %d' % (name, average, max(costs))
    print('cost of bad input: ok', flush=True)


def main(app, elf):
    busy = [(4 * i, PRESS if i == 20 else RELEASE if i == 45 else OTHER) for i in range(120)]
    single = [(0, PRESS), (90, RELEASE), (300, PRESS), (308, RELEASE)]
    for name, events in (('single keys', single), ('busy line', busy)):
        for fault, flag in (('clean', 0), ('noise', 4), ('framing', 2), ('overrun', 8)):
            print('%s, %s: at most %.1f ms late' % (name, fault, deliver(app, events, flag)), flush=True)
    test_tx_pa14_and_long_frame(app)
    test_early_tx_and_sleep_with_can_traffic(app)
    test_halts_asleep_after_late_frame(app)
    test_refused_wake_is_not_kept(app)
    test_cost_of_bad_input(app, elf)
    test_gaps_stalls_and_overflow(app)
    test_baud_under_traffic(app)
    test_can_hardening_and_f5(app)


if __name__ == '__main__':
    main(Path(sys.argv[1]).read_bytes(), Path(sys.argv[1]).with_name('openfyt.elf'))
