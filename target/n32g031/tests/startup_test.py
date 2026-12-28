"""Inject early peripheral failures before the first host power request."""
import sys
from pathlib import Path

from rig import ADC, RCC, Machine, pins, standalone
from machine import IWDG


class Startup(Machine):
    starts = 0
    fault = None
    iwdg_reads = 0

    def _read(self, uc, offset, size, base):
        value = super()._read(uc, offset, size, base)
        address = base + offset
        if address == RCC and self.fault == 'pll':
            return value & ~(1 << 25)
        if address == IWDG + 12 and self.fault == 'watchdog':
            self.iwdg_reads += 1
            return 3
        if address == IWDG + 12 and self.fault == 'watchdog_slow':
            self.iwdg_reads += 1
            if self.iwdg_reads < 5000:
                return 3
        if address == ADC + 0x54 and self.fault == 'adc':
            return value & ~0x20
        return value

    def _write(self, uc, offset, size, value, base):
        if base + offset == ADC + 8 and value & (1 << 22):
            self.starts += 1
        return super()._write(uc, offset, size, value, base)

    def _dma_adc(self):
        if not self.regs.get(ADC + 8, 0) & (1 << 22):
            return
        if self.fault == 'dma' or (self.fault == 'retry' and self.starts == 1):
            return
        super()._dma_adc()


def main(app):
    for fault in ('pll', 'watchdog', 'watchdog_slow', 'adc', 'dma', 'retry', None):
        m = Startup(standalone(app))
        m.fault = fault
        m.set_input('B', 12, 0)
        # A watchdog that never reports ready is a retained fault with bounded retry, not a boot.
        success = fault in ('watchdog_slow', 'retry', None)
        while len(m.resets) == 1 and m.now < (3300 if success else 500):
            m.step()
        high = {pin for _, pin, level in pins(m) if level == 1}
        print(fault, m.starts, m.resets, high, flush=True)
        if success:
            assert len(m.resets) == 1 and {'B14', 'C13'} <= high
            assert m.starts == (2 if fault == 'retry' else 1)
            if fault == 'watchdog_slow':
                assert m.iwdg_reads >= 5000
        else:
            assert m.resets[-1][1] == 'software'
            assert not {'B14', 'C13'} & high
            if fault == 'dma':
                assert m.starts == 2
            if fault == 'watchdog':
                assert m.iwdg_reads >= 48000, 'not-ready watchdog was not waited out'


if __name__ == '__main__':
    main(Path(sys.argv[1]).read_bytes())
