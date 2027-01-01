"""Measure DMA retention during an injected 30 ms CPU stall at four peer rates."""
import argparse
import json
from pathlib import Path

from rig import DMA, USART2, ready, standalone
from run_profile import StallMachine


def probe(m, baud, duration_us=30000):
    m.send(0x67, *baud.to_bytes(3, 'big'))
    m.run(150)
    if m.regs[USART2 + 8] != round(48000000 / baud):
        raise RuntimeError(f'baud change to {baud} failed')
    m.usart2_peer_baud = baud
    channel = DMA + 0x44
    size = m.regs['dma4']
    address = m.regs[channel + 12]
    before = m.regs[channel + 4]
    data = bytes((i * 13 + i // 256) & 255 for i in range(baud * duration_us // 10000000))
    for start in range(0, duration_us, 1000):
        end = min(start + 1000, duration_us)
        m._stall((end - start) / 1000)
        m.bus(data[baud * start // 10000000:baud * end // 10000000])
    left = m.regs[channel + 4]
    raw = bytes(m.uc.mem_read(address, size))
    ring = raw[size - left:] + raw[:size - left]
    if (before - left - len(data)) % size or not ring.endswith(data[-size:]):
        raise RuntimeError('unexpected DMA contents')
    m.bus(b'', idle=True)
    m.run(100)
    return dict(baud=baud, received=len(data), overwritten=max(0, len(data) - size))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('binary', type=Path)
    parser.add_argument('--sweep', action='store_true',
                        help='probe 921600 baud around the one-ring retention limit')
    args = parser.parse_args()
    m = ready(StallMachine(standalone(args.binary.read_bytes()), instructions_per_ms=12000))
    if args.sweep:
        print(json.dumps([dict(duration_us=us, **probe(m, 921600, us))
                          for us in (5000, 5555, 5556, 5567, 6000, 30000)]))
        return
    print(json.dumps([probe(m, baud) for baud in (1200, 38400, 115200, 921600)]))


if __name__ == '__main__':
    main()
