"""Inject exact wraps and timed adapter traffic while a real settings erase stalls the emulated CPU."""
import sys
from pathlib import Path

from bus_test import PRESS, RELEASE, blocks, diag, mark
from rig import DMA, ready, standalone
from run_profile import StallMachine


class EraseTraffic(StallMachine):
    injected = 0

    def _erase(self, address):
        super()._erase(address)
        if self.regs.get('dma4') and self.usart2_peer_baud == 921600:
            # TC remains asserted across all wraps until firmware can service it.
            ring = self.regs['dma4']
            if self.wraps:
                size = ring * self.wraps
                self._stall(size * 10000 / self.usart2_peer_baud)
                self.bus(b'\x24' * size, idle=True)
            else:
                size = self.usart2_peer_baud * self.duration_us // 10000000
                pair = PRESS + RELEASE
                payload = (pair * (size // len(pair) + 1))[:size]
                before = self.regs[DMA + 0x48]
                self._stall(self.duration_us / 1000)
                self.bus(payload, idle=True)
                left = self.regs[DMA + 0x48]
                assert (before - left - size) % ring == 0
                raw = bytes(self.uc.mem_read(self.regs[DMA + 0x50], ring))
                assert (raw[ring - left:] + raw[:ring - left]).endswith(payload[-ring:])
                self.received = size
                self.overwritten = max(0, size - ring)
            self.injected += 1


def exercise(app, wraps, duration_us=0):
    m = ready(EraseTraffic(standalone(app, bytes(1024))))
    m.wraps = wraps
    m.duration_us = duration_us
    m.send(0x67, 14, 16, 0)
    m.run(150)
    m.usart2_peer_baud = 921600
    m.send(0x0B, 3, 42)
    start = mark(m)
    for _ in range(120):
        m.run(100)
        if m.injected:
            break
    assert m.injected == 1, m.injected
    m.run(100)
    assert not blocks(m, start), 'uncertain bytes forwarded'
    assert int.from_bytes(diag(m)[35:37], 'big') >= 1, 'missing overrun'
    start = mark(m)
    m.bus(PRESS, idle=True)
    m.run(30)
    assert blocks(m, start) == [PRESS], blocks(m, start)
    if wraps:
        print(f'{wraps} wraps discarded and reception resumed', flush=True)
    else:
        print(f'{duration_us} us: {m.received} received, {m.overwritten} overwritten, '
              f'{m.received - m.overwritten} discarded, reception resumed', flush=True)


if __name__ == '__main__':
    image = Path(sys.argv[1]).read_bytes()
    for count in (1, 2, 3, 10):
        exercise(image, count)
    for duration in (5000, 5567, 30000):
        exercise(image, 0, duration)
