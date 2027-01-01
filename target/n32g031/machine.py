"""N32G031 machine model for running whole firmware images offline.

Register addresses and bit meanings come from the public vendor manual and
device header. The model is behavioral: time advances in fixed slices with a
configurable instruction budget, interrupts do not preempt each other, and no
analog or electrical behavior is represented. It has not been compared with
silicon. Images are supplied by the caller; none are included here.
"""
import collections
import ctypes
import struct

from unicorn import (Uc, UcError, UC_ARCH_ARM, UC_HOOK_MEM_INVALID,
                     UC_HOOK_MEM_READ, UC_HOOK_MEM_WRITE, UC_MODE_MCLASS, UC_MODE_THUMB,
                     UC_PROT_ALL, UC_PROT_READ, UC_PROT_WRITE)
from unicorn.arm_const import (UC_ARM_REG_LR, UC_ARM_REG_MSP, UC_ARM_REG_PC,
                               UC_ARM_REG_PRIMASK, UC_ARM_REG_R0, UC_ARM_REG_R1,
                               UC_ARM_REG_R2, UC_ARM_REG_R3, UC_ARM_REG_R12,
                               UC_ARM_REG_SP, UC_ARM_REG_XPSR,
                               UC_CPU_ARM_CORTEX_M0)

FLASH, FLASH_SIZE, PAGE = 0x08000000, 0x10000, 512
RAM, RAM_SIZE = 0x20000000, 0x2000
RETURN = 0x1FFF0000
PORTS = {0x40010800: 'A', 0x40010C00: 'B', 0x40011000: 'C', 0x40011C00: 'F'}
RCC, FMC, USART1, USART2 = 0x40021000, 0x40022000, 0x40013800, 0x40004400
DMA, ADC, IWDG, TIM1, TIM6, PWR = 0x40020000, 0x40020800, 0x40003000, 0x40012C00, 0x40001000, 0x40007000
LPTIM = 0x40000C00
EXTI, AFIO, REMAP = 0x40010400, 0x40010000, 0x40024C30
SYSTICK, NVIC, SCB = 0xE000E010, 0xE000E100, 0xE000ED00
STACKED = (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3,
           UC_ARM_REG_R12, UC_ARM_REG_LR, UC_ARM_REG_PC, UC_ARM_REG_XPSR)


class Fault(Exception):
    pass


class PowerCut(Exception):
    pass


def frame(payload):
    body = len(payload).to_bytes(2, 'big') + bytes(payload)
    check = 0
    for value in body:
        check ^= value
    return b'\x88\x55' + body + bytes([check])


def frames(data):
    """Split a byte stream into (payloads, leftover bytes)."""
    out, junk, at = [], bytearray(), 0
    while at < len(data):
        if data[at:at + 2] == b'\x88\x55' and at + 5 <= len(data):
            end = at + 5 + int.from_bytes(data[at + 2:at + 4], 'big')
            if end <= len(data) and frame(data[at + 4:end - 1]) == data[at:end]:
                out.append(bytes(data[at + 4:end - 1]))
                at = end
                continue
        junk.append(data[at])
        at += 1
    return out, bytes(junk)


class Machine:
    def __init__(self, image, instructions_per_ms=6000, slices=2, tim6_per_slice=1, lsi=30000, uart_rate=None, uart2_rate=None):
        if len(image) > FLASH_SIZE:
            raise ValueError('image exceeds flash')
        self.flash = ctypes.create_string_buffer(
            bytes(image).ljust(FLASH_SIZE, b'\xff'), FLASH_SIZE)
        self.budget, self.slices = instructions_per_ms // slices, slices
        self.tim6_per_slice, self.lsi = tim6_per_slice, lsi
        # Host / adapter UART bytes per millisecond, or None for transmitters that are always ready.
        self.uart_rate, self.uart2_rate = uart_rate, uart2_rate
        self.inputs = {name: 0xFFFF for name in 'ABCF'}
        self.analog = [4095] * 16
        self.adc_dead = False           # Single conversions never finish.
        self.adc_samples = collections.deque(maxlen=8)      # When the last ones were read.
        self.supply_samples = collections.deque(maxlen=8)   # PA1 single-shot read times.
        self.now = 0.0
        self.log, self.sent, self.sent2 = [], bytearray(), bytearray()
        self.flash_ops, self.cut_after = 0, None
        self.store_reads = 0             # Data reads from the two settings pages (0x0800E800..EBFF).
        self.pvd_low, self.flash_fail, self.erase_ms = False, False, 0.0
        self.erases = [0] * (FLASH_SIZE // PAGE)
        self.resets, self.reset_cause = [], 'power'
        self.interrupts = {}
        self.power_on()

    # -- lifecycle --------------------------------------------------------
    def power_on(self):
        self.ram = ctypes.create_string_buffer(b'\xa5' * RAM_SIZE, RAM_SIZE)
        self.reset('power')

    def reset(self, cause):
        self.reset_cause = cause
        self.resets.append((self.now, cause))
        self.failure = self.reset_request = None
        self.reset_flags = 8 | {'power': 0x10, 'software': 0x20, 'watchdog': 0x40}[cause]
        self.regs, self.enabled, self.pending = {}, 0, 0
        self.systick_pending = False
        self.ports = {name: {'mode': 0xFFFFFFFF, 'out': 0} for name in 'ABCF'}
        self.rx, self.rx2 = bytearray(), bytearray()
        self.dma_sts = 0
        self.usart2_err, self.usart2_idle, self.usart2_sts_read = 0, False, False
        self.usart1_idle, self.usart1_sts_read = False, False
        self.usart2_rxdne_hold, self.usart2_peer_baud = False, None
        self.watchdog = None
        self.iwdg_busy = {}
        self.tx_credit, self.tx2_credit = 0.0, 2.0
        self.unlocked, self.key = False, 0
        self.flash_status = 0
        self.failed_program = None
        self.tick_due = self.tim1_ref = self.now
        self.tim6_due = self.now
        self.sleeping = False
        self.stack_low = RAM + RAM_SIZE
        uc = self.uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
        uc.ctl_set_cpu_model(UC_CPU_ARM_CORTEX_M0)
        # Both ranges alias one buffer, as main flash does at address zero.
        address = ctypes.addressof(self.flash)
        uc.mem_map_ptr(FLASH, FLASH_SIZE, UC_PROT_ALL, address)
        uc.mem_map_ptr(0, FLASH_SIZE, UC_PROT_ALL, address)
        uc.mem_map_ptr(RAM, RAM_SIZE, UC_PROT_ALL, ctypes.addressof(self.ram))
        uc.mem_map(RETURN, 0x1000, UC_PROT_ALL)
        uc.mem_write(RETURN, b'\xfe\xe7' * 8)
        uc.mmio_map(0x40000000, 0x26000, self._read, 0x40000000, self._write, 0x40000000)
        uc.mmio_map(0xE000E000, 0x1000, self._read, 0xE000E000, self._write, 0xE000E000)
        uc.hook_add(UC_HOOK_MEM_WRITE, self._flash_write, begin=FLASH, end=FLASH + FLASH_SIZE - 1)
        uc.hook_add(UC_HOOK_MEM_WRITE, self._flash_write, begin=0, end=FLASH_SIZE - 1)
        uc.hook_add(UC_HOOK_MEM_READ, self._store_read, begin=FLASH + 0xE800, end=FLASH + 0xEBFF)
        uc.hook_add(UC_HOOK_MEM_INVALID, self._invalid)
        sp, pc = struct.unpack('<II', self.flash[:8])
        uc.reg_write(UC_ARM_REG_MSP, sp)
        self.pc = pc

    # -- memory hooks -----------------------------------------------------
    def _fail(self, text):
        if self.failure is None:
            self.failure = '%s (pc=%#x, t=%.1f ms)' % (
                text, self.uc.reg_read(UC_ARM_REG_PC), self.now)
        self.uc.emu_stop()

    def _invalid(self, uc, access, address, size, value, data):
        self._fail('invalid memory access %#x' % address)
        return False

    def _store_read(self, uc, access, address, size, value, data):
        self.store_reads += 1

    def _operation(self):
        self.flash_ops += 1
        if self.cut_after is not None and self.flash_ops > self.cut_after:
            self.failure = 'power cut'
            self.uc.emu_stop()
            return False
        return True

    def _flash_write(self, uc, access, address, size, value, data):
        offset = address % FLASH_SIZE
        control = self.regs.get(FMC + 0x10, 0)
        if self.failure:
            return
        if not self.unlocked or not control & 1:
            self._fail('flash write without unlock/PG at %#x' % address)
        elif size != 4 or address & 3:
            self._fail('flash write is not an aligned word at %#x' % address)
        elif self.flash[offset:offset + 4] != b'\xff\xff\xff\xff':
            self._fail('programmed word written twice at %#x' % address)
        else:
            self.log.append((self.now, 'program', offset))
            if not self._operation() or self.flash_fail:
                # Unicorn commits a mapped store even after emu_stop in its
                # pre-write hook. Undo it before polling FMC or leaving the slice.
                self.failed_program = offset
                self.flash_status |= 0x10
            else:
                self.flash_status |= 0x20

    def _undo_failed_program(self):
        if self.failed_program is not None:
            offset = self.failed_program
            self.flash[offset:offset + 4] = b'\xff' * 4
            self.failed_program = None

    def _erase(self, address):
        offset = (address % FLASH_SIZE) & ~(PAGE - 1)
        if not self._operation():
            return
        self.log.append((self.now, 'erase', offset))
        if self.flash_fail:
            self.flash_status |= 0x10
        else:
            self.flash[offset:offset + PAGE] = b'\xff' * PAGE
            self.erases[offset // PAGE] += 1
            self.flash_status |= 0x20
        if self.erase_ms > 0:
            self.now += self.erase_ms
            if self.watchdog is not None:
                self.watchdog += self.erase_ms
        self.uc.ctl_flush_tb()

    def pin(self, port, number):
        return self._levels(port) >> number & 1

    def driven(self, port, number):
        return self.ports[port]['mode'] >> number * 2 & 3 == 1

    def _levels(self, name):
        port, level = self.ports[name], self.inputs[name]
        for index in range(16):
            if port['mode'] >> index * 2 & 3 == 1:
                level = level & ~(1 << index) | port['out'] & 1 << index
        return level

    def _drive(self, name, out=None, mode=None):
        port, before = self.ports[name], self._levels(name)
        was = port['mode']
        if out is not None:
            port['out'] = out & 0xFFFF
        if mode is not None:
            port['mode'] = mode
        after = self._levels(name)
        for index in range(16):
            driven = port['mode'] >> index * 2 & 3 == 1
            if driven and (before ^ after) >> index & 1 or driven != (was >> index * 2 & 3 == 1):
                self.log.append((self.now, 'pin', '%s%d' % (name, index),
                                 after >> index & 1 if driven else None))

    def _read(self, uc, offset, size, base):
        address = base + offset
        word, regs = address & ~3, self.regs
        value = regs.get(word, 0)
        block = address & ~0x3FF
        reg = word - block
        if block in PORTS:
            name = PORTS[block]
            value = {0: self.ports[name]['mode'], 0x10: self._levels(name),
                     0x14: self.ports[name]['out']}.get(reg, value)
        elif word == RCC:
            value = value & ~0x02020002 | (value & 1 or 1) << 1 | (value >> 24 & 1) << 25 | (value >> 16 & 1) << 17
        elif word == RCC + 4:
            value = value & ~0xC008 | (value & 1) << 3 | (value >> 1 & 3) << 14
        elif word == RCC + 0x20:
            value |= (value & 5) << 1
        elif word == FMC + 0xC:
            self._undo_failed_program()
            value = self.flash_status
        elif word == FMC + 0x10:
            value = value & ~0x80 | (0 if self.unlocked else 0x80)
        elif block == USART1:
            value = self._usart_read(reg, value, self.rx)
            if reg == 0:
                if self.usart1_idle:
                    value |= 0x10
                    self.usart1_sts_read = True
                if self.uart_rate and self.tx_credit < 1:
                    value &= ~0xC0
            elif reg == 4 and self.usart1_sts_read:
                self.usart1_idle = False
                self.usart1_sts_read = False
        elif block == USART2:
            value = self._usart2_read(reg, value)
        elif word == DMA:
            value = self.dma_sts
        elif word == ADC:
            value = 0x20 if self.adc_dead else 0x22
        elif word == ADC + 0x50:
            ch = regs.get(ADC + 0x38, 0) & 0x1F
            self.adc_samples.append(self.now)
            if ch == 1:
                self.supply_samples.append(self.now)
            value = self.analog[ch % 10] & 0xFFF
        elif word == ADC + 0x54:
            # On real N32G031 silicon, ADC_CTRL3 resets to 0x00000000: RDY (bit 5) is 1
            # only while ADC_CTRL2.ON=1, and PDRDY (bit 6) is 0 at cold reset.
            value = value & ~0x60 | (0x20 if regs.get(ADC + 8, 0) & 1 else 0)
        elif word == RCC + 0x24:
            value = self.reset_flags
        elif block == TIM1 and reg == 0x24:
            value = self._tim1_count()
        elif block == NVIC & ~0x3FF and word == NVIC:
            value = self.enabled
        elif word == SYSTICK and value & 1:
            pass
        elif word == IWDG + 0xC:
            value = self._iwdg_status()
        elif word == PWR + 4:
            value = 4 if (self.pvd_low and (regs.get(PWR, 0) & 0x10)) else 0
        return value >> (address & 3) * 8 & (1 << size * 8) - 1

    def _iwdg_status(self):
        """IWDG_SR: PVU/RVU/OVU update-pending bits clear when the register change completes."""
        status = self.regs.get(IWDG + 0xC, 0)
        for bit, until in list(self.iwdg_busy.items()):
            if self.now >= until:
                del self.iwdg_busy[bit]
                status &= ~(1 << bit)
            else:
                status |= 1 << bit
        return status

    @staticmethod
    def _usart_read(reg, value, queue):
        if reg == 0:
            return 0xC0 | (0x20 if queue else 0)
        if reg == 4:
            return queue.pop(0) if queue else 0
        return value

    def _usart2_read(self, reg, value):
        if reg == 0:
            self.usart2_sts_read = True
            txde = 0x80 if (not self.uart2_rate or self.tx2_credit >= 1.0) else 0
            txc = 0x40 if (not self.uart2_rate or self.tx2_credit >= 2.0) else 0
            rxdne = 0x20 if (self.rx2 or self.usart2_rxdne_hold) else 0
            return txde | txc | rxdne | (0x10 if self.usart2_idle else 0) | (self.usart2_err & 0x0E)
        if reg == 4:
            if self.usart2_sts_read:
                self.usart2_idle = False
                self.usart2_err = 0
                self.usart2_sts_read = False
            self.usart2_rxdne_hold = False
            return self.rx2.pop(0) if self.rx2 else 0
        return value

    def _tim1_count(self):
        prescale = self.regs.get(TIM1 + 0x28, 0) + 1
        return int((self.now - self.tim1_ref) * 48000 / prescale) & 0xFFFF

    def _write(self, uc, offset, size, value, base):
        address = base + offset
        word, regs = address & ~3, self.regs
        shift = (address & 3) * 8
        mask = ((1 << size * 8) - 1) << shift
        value = (value << shift & mask) | regs.get(word, 0) & ~mask
        raw = value & mask
        block = address & ~0x3FF
        reg = word - block
        if block in PORTS:
            name, out = PORTS[block], self.ports[PORTS[block]]['out']
            if reg == 0:
                self._drive(name, mode=value)
            elif reg == 0x14:
                self._drive(name, out=value)
            elif reg == 0x18:
                self._drive(name, out=out & ~(raw >> 16) | raw & 0xFFFF)
            elif reg == 0x28:
                self._drive(name, out=out & ~raw)
            else:
                regs[word] = value
        elif word == RCC + 0x24:
            if raw & 1:
                self.reset_flags = 0
        elif word == FMC + 4:
            if raw == 0xCDEF89AB and self.key == 0x45670123:
                self.unlocked = True
            self.key = raw
        elif word == FMC + 0xC:
            self.flash_status &= ~raw
        elif word == FMC + 0x10:
            regs[word] = value & ~0x40
            if value & 0x80:
                self.unlocked = False
            if value & 0x42 == 0x42:
                if self.unlocked:
                    self._erase(regs.get(FMC + 0x14, 0))
                else:
                    self._fail('flash erase while locked')
        elif word == IWDG + 4 and regs.get(IWDG, 0) == 0x5555 and raw != regs.get(word, 0):
            regs[word] = value
            self.iwdg_busy[0] = self.now + 2.0      # PVU
        elif word == IWDG + 8 and regs.get(IWDG, 0) == 0x5555 and raw != regs.get(word, 0):
            regs[word] = value
            self.iwdg_busy[1] = self.now + 2.0      # RVU
        elif word == IWDG:
            if raw == 0xCCCC and self.watchdog is None:
                self.watchdog = 0.0
            if raw == 0xAAAA and self.watchdog is not None:
                self.watchdog = 0.0
        elif word == USART1 + 4:
            if self.uart_rate:
                if self.tx_credit < 1:
                    self._fail('host UART written while full')
                self.tx_credit -= 1
            self.sent.append(raw & 0xFF)
            self.log.append((self.now, 'tx', raw & 0xFF))
        elif word == USART2 + 4:
            if self.uart2_rate:
                if self.tx2_credit < 1.0:
                    self._fail('USART2 written while TXDE=0')
                self.tx2_credit = max(0.0, self.tx2_credit - 1.0)
            ctrl1 = regs.get(USART2 + 0xC, 0)
            pa14_af1 = (self.ports['A']['mode'] >> 28 & 3) == 2 and (regs.get(0x40010824, 0) >> 24 & 0xF) == 1
            if (ctrl1 & 0x2008) == 0x2008 and pa14_af1:
                self.sent2.append(raw & 0xFF)
                self.log.append((self.now, 'tx2', raw & 0xFF))
        elif word == USART2 + 8:
            if not (regs.get(USART2 + 0xC, 0) & 0x2000):
                regs[word] = value       # Real silicon ignores USART_BRCF writes while UEN=1.
        elif word == DMA + 4:
            self.dma_sts &= ~raw
        elif block == TIM1 and reg in (0x10, 0x24):
            if reg == 0x10:
                regs[word] = regs.get(word, 0) & raw
        elif word == TIM6 + 0x10:
            regs[word] = regs.get(word, 0) & raw
        elif word == LPTIM + 4:
            regs[LPTIM] = regs.get(LPTIM, 0) & ~raw
        elif word == EXTI + 0x14:
            regs[word] = regs.get(word, 0) & ~raw
        elif word == NVIC:
            self.enabled |= raw
        elif word == NVIC + 0x80:
            self.enabled &= ~raw
        elif word in (NVIC + 0x100, NVIC + 0x180):
            self.pending = self.pending | raw if word == NVIC + 0x100 else self.pending & ~raw
        elif word == SCB + 0xC:
            if raw >> 16 == 0x5FA and raw & 4:
                self.reset_request = 'software'
                uc.emu_stop()
        else:
            if word in (DMA + 0xC, DMA + 0x10, DMA + 0x14, DMA + 0x18) and regs.get(DMA + 8, 0) & 1:
                return                       # Real silicon ignores DMA CH1 config writes while CHEN=1.
            if word in (DMA + 0x48, DMA + 0x4C, DMA + 0x50, DMA + 0x54) and regs.get(DMA + 0x44, 0) & 1:
                return                       # Real silicon ignores DMA CH4 config writes while CHEN=1.
            if word in (DMA + 0x5C, DMA + 0x60, DMA + 0x64, DMA + 0x68) and regs.get(DMA + 0x58, 0) & 1:
                return                       # Real silicon ignores DMA CH5 config writes while CHEN=1.
            if word == DMA + 0x48:
                regs['dma4'] = value         # Reload value for circular mode.
            if word == DMA + 0x5C:
                regs['dma5'] = value         # Reload value for circular mode.
            if word == TIM1 and value & 1 and not regs.get(word, 0) & 1:
                self.tim1_ref = self.now
            regs[word] = value

    # -- external stimulus ------------------------------------------------
    def set_input(self, port, number, level):
        mask = 1 << number
        before = self.inputs[port] & mask
        self.inputs[port] = self.inputs[port] & ~mask | (mask if level else 0)
        if bool(before) != bool(level):
            self.log.append((self.now, 'input', '%s%d' % (port, number), int(level)))
            code = self.regs.get(AFIO + 8 + number // 4 * 4, 0) >> number % 4 * 8 & 7
            if 'ABCDEF'[min(code, 5)] == port and self.regs.get(EXTI, 0) & mask:
                edge = self.regs.get(EXTI + (8 if level else 0xC), 0)
                if edge & mask:
                    self.regs[EXTI + 0x14] = self.regs.get(EXTI + 0x14, 0) | mask

    def host(self, data):
        """Deliver bytes to the host UART receiver."""
        for value in data:
            channel = DMA + 0x58
            if (self.regs.get(channel, 0) & 1 and self.regs.get(USART1 + 0x14, 0) & 0x40):
                total = self.regs.get('dma5', 0)
                left = self.regs.get(channel + 4, 0)
                if left:
                    self.uc.mem_write(self.regs[channel + 12] + total - left, bytes([value]))
                    left -= 1
                    if not left and self.regs[channel] & 0x20:
                        left = total
                    self.regs[channel + 4] = left
            else:
                self.rx.append(value)
        if data:
            self.usart1_idle = True
            self.usart1_sts_read = False

    def send(self, *payload):
        self.host(frame(bytes(payload)))

    def bus(self, data, err=0, idle=False, rxdne_hold=False):
        """Deliver bytes to USART2 (DMA CH4 if enabled, else RX FIFO) and optionally assert error/IDLE."""
        brcf = self.regs.get(USART2 + 8, 0)
        if self.usart2_peer_baud and brcf:
            hw_baud = 48000000.0 / brcf
            if abs(hw_baud - self.usart2_peer_baud) / self.usart2_peer_baud > 0.05:
                err |= 0x02
                data = bytes((b ^ 0x55) for b in data)
        for value in data:
            channel = DMA + 0x44
            if (self.regs.get(channel, 0) & 1 and self.regs.get(channel + 0x10, 0) == 4
                    and self.regs.get(USART2 + 0x14, 0) & 0x40):
                total = self.regs.get('dma4', 0)
                left = self.regs.get(channel + 4, 0)
                if left:
                    self.uc.mem_write(self.regs[channel + 12] + total - left, bytes([value]))
                    left -= 1
                    if total >= 2 and left == total // 2:
                        self.dma_sts |= 0x4000
                    if not left and self.regs[channel] & 0x20:
                        left = total
                        self.dma_sts |= 0x2000
                    self.regs[channel + 4] = left
            else:
                self.rx2.append(value)
        if rxdne_hold:
            self.usart2_rxdne_hold = True
        if err:
            self.usart2_err |= err & 0x0E
            self.usart2_sts_read = False
        if idle:
            self.usart2_idle = True
            self.usart2_sts_read = False

    # -- execution --------------------------------------------------------
    def _run(self, pc, until, count):
        try:
            self.uc.emu_start(pc | 1, until, count=count)
        except UcError as error:
            if self.failure is None:
                self._fail(str(error))
        if self.failed_program is not None:
            self._undo_failed_program()
        self.stack_low = min(self.stack_low, self.uc.reg_read(UC_ARM_REG_SP))
        if self.failure == 'power cut':
            raise PowerCut
        if self.failure:
            raise Fault(self.failure)
        return self.uc.reg_read(UC_ARM_REG_PC)

    def _exception(self, number):
        uc = self.uc
        uc.reg_write(UC_ARM_REG_PC, self.pc | 1)
        context = [uc.reg_read(register) for register in STACKED]
        sp = uc.reg_read(UC_ARM_REG_SP)
        base = self.regs.get(REMAP, 0)
        base = base & 0x7FFFFFFF if base >> 31 else FLASH
        vector = struct.unpack('<I', uc.mem_read(base + number * 4, 4))[0]
        if not vector & 1:
            raise Fault('exception %d has no Thumb vector' % number)
        aligned = sp - 32 & ~7
        uc.mem_write(aligned, struct.pack('<8I', *(v & 0xFFFFFFFF for v in context)))
        uc.reg_write(UC_ARM_REG_SP, aligned)
        uc.reg_write(UC_ARM_REG_LR, RETURN | 1)
        end = self._run(vector, RETURN, 60000)
        if self.reset_request:
            return
        if end != RETURN and self.watchdog is not None and self._hung():
            return
        if end != RETURN:
            raise Fault('exception %d did not return (pc=%#x)' % (number, end))
        self.interrupts[number] = self.interrupts.get(number, 0) + 1
        for register, value in zip(STACKED, struct.unpack('<8I', uc.mem_read(aligned, 32))):
            uc.reg_write(register, value)
        uc.reg_write(UC_ARM_REG_SP, sp)
        self.sleeping = False

    def _hung(self):
        """A handler that never returns blocks everything until the watchdog fires."""
        limit = self._watchdog_limit()
        if self.uc.reg_read(UC_ARM_REG_PC) != self._run(self.uc.reg_read(UC_ARM_REG_PC), RETURN, 60000):
            return False
        self.now += limit
        self.reset_request = 'watchdog'
        return True

    def _watchdog_limit(self):
        return ((self.regs.get(IWDG + 8, 0xFFF) + 1) *
                (4 << self.regs.get(IWDG + 4, 0)) * 1000.0 / self.lsi)

    def _dma_adc(self):
        channel, regs = DMA + 8, self.regs
        if regs.get(channel, 0) & 1 and regs.get(ADC + 8, 0) & 1:
            width = 4 if regs[channel] >> 10 & 3 == 2 else 2
            count = regs.get(channel + 4, 0)
            data = b''.join((self.analog[i % 10] & 0xFFF).to_bytes(width, 'little')
                            for i in range(count))
            if data:
                self.uc.mem_write(regs[channel + 12], data)

    def _sources(self, step):
        """Return exception numbers due in this slice."""
        due, regs = [], self.regs
        control = regs.get(SYSTICK, 0)
        if self.systick_pending:
            self.systick_pending = False
            due.append(15)
        if control & 1:
            clock = 48000 if regs.get(RCC + 4, 0) & 3 == 2 else 8000
            period = (regs.get(SYSTICK + 4, 0) + 1) / clock
            while self.tick_due <= self.now:
                self.tick_due += period
                if control & 2:
                    due.append(15)
        else:
            self.tick_due = self.now
        irqs = self.pending
        self.pending = 0
        if regs.get(TIM1, 0) & 1:
            count = self._tim1_count()
            before = regs.get('tim1', count)
            passed = (count - before) & 0xFFFF
            regs['tim1'] = count
            status = regs.get(TIM1 + 0x10, 0)
            for index in range(4):
                target = regs.get(TIM1 + 0x34 + index * 4, 0)
                if 0 < ((target - before) & 0xFFFF) <= passed:
                    status |= 2 << index
            regs[TIM1 + 0x10] = status
            if status & regs.get(TIM1 + 0xC, 0) & 0x1E:
                irqs |= 1 << 14
        if regs.get(TIM6, 0) & 1:
            if self.tim6_due <= self.now:
                regs[TIM6 + 0x10] = regs.get(TIM6 + 0x10, 0) | 1
        else:
            self.tim6_due = self.now
        if regs.get(EXTI + 0x14, 0) & regs.get(EXTI, 0) & 0xFFF0:
            irqs |= 1 << 8
        dma4_cfg = regs.get(DMA + 0x44, 0)
        if ((dma4_cfg & 2) and (self.dma_sts & 0x2000)) or ((dma4_cfg & 4) and (self.dma_sts & 0x4000)):
            irqs |= 1 << 10
        if self.usart1_idle and (regs.get(USART1 + 0xC, 0) & 0x10):
            irqs |= 1 << 16
        ctrl1 = regs.get(USART2 + 0xC, 0)
        ctrl3 = regs.get(USART2 + 0x14, 0)
        if ((self.rx2 and (ctrl1 & 0x20))
                or (self.usart2_idle and (ctrl1 & 0x10))
                or (self.usart2_err and ((ctrl1 & 0x20) or ((ctrl3 & 0x41) == 0x41)))
                or ((ctrl1 & 0x80) and (not self.uart2_rate or self.tx2_credit >= 1.0))):
            irqs |= 1 << 17
        irqs &= self.enabled
        due += [16 + index for index in range(32) if irqs >> index & 1]
        if self.enabled >> 20 & 1:
            if regs.get(TIM6 + 0x10, 0) & regs.get(TIM6 + 0xC, 0) & 1:
                due.append(36)
            elif regs.get(LPTIM + 0x10, 0) & 1 and regs.get(LPTIM + 8, 0) & 2:
                # Periods below one slice are thinned to one event per slice.
                due.append(36)
        return due

    def _timer_events(self):
        """Run the shared TIM6 and LPTIM interrupt, at TIM6 due times where they can be kept."""
        regs, now = self.regs, self.now
        if regs.get(LPTIM + 0x10, 0) & 1:
            regs[LPTIM] = regs.get(LPTIM, 0) | 2
        if not regs.get(TIM6, 0) & regs.get(TIM6 + 0xC, 0) & 1:
            self._exception(36)
            return
        for _ in range(self.tim6_per_slice):
            self.now = max(self.tim6_due, now - 1.0 / self.slices)
            regs[TIM6 + 0x10] = 1
            self._exception(36)
            period = (regs.get(TIM6 + 0x28, 0) + 1) * (regs.get(TIM6 + 0x2C, 0) + 1) / 48000
            self.tim6_due += period
            if self.reset_request or not regs.get(TIM6, 0) & 1 or self.tim6_due > now:
                break
        else:
            self.tim6_due = now      # Faster than the slice allows: thin the events.
        self.now = now

    def step(self):
        step = 1.0 / self.slices
        self.now += step
        if self.watchdog is not None:
            self.watchdog += step
            if self.watchdog > self._watchdog_limit():
                self.reset('watchdog')
                return
        if self.uart_rate:
            self.tx_credit = min(self.tx_credit + self.uart_rate * step, 2.0 + self.uart_rate * step)
        if self.uart2_rate:
            self.tx2_credit = min(self.tx2_credit + self.uart2_rate * step, 2.0)
        self._dma_adc()
        due = self._sources(step)
        if due and (self.uc.reg_read(UC_ARM_REG_PRIMASK) & 1) and self.uc.mem_read(self.pc & ~1, 2) == b'\x62\xb6':
            self.pc = self._run(self.pc, RETURN + 8, 1)
        if not self.uc.reg_read(UC_ARM_REG_PRIMASK) & 1:
            for number in due:
                if number == 36:
                    self._timer_events()
                else:
                    self._exception(number)
                if self.reset_request:
                    break
        elif due:
            for number in due:
                if number == 15:
                    self.systick_pending = True
                elif number >= 16:
                    self.pending |= 1 << number - 16
        if not self.reset_request:
            self.pc = self._run(self.pc, RETURN + 8, self.budget)
        if self.reset_request:
            self.reset(self.reset_request)

    def run(self, milliseconds):
        end = self.now + milliseconds
        while self.now < end - 1e-9:
            self.step()

    def take(self):
        """Return complete host frames sent since the previous call. One still arriving stays for the next."""
        out, junk = frames(self.sent)
        at = junk.rfind(b'\x88')
        rest = junk[at:] if at >= 0 else b''
        arriving = (rest[:2] in (b'\x88', b'\x88\x55') and self.sent.endswith(rest) and
                    (len(rest) < 4 or len(rest) < 5 + int.from_bytes(rest[2:4], 'big')))
        self.sent[:] = rest if arriving else b''
        self.junk = junk[:at] if arriving else junk
        return out


class VirtualCanBox:
    """Behavioral peer emulating a Raise (0x2E) or Hiworld (5A A5) CAN-box with 100 ms ACK retries."""

    def __init__(self, machine, ack_timeout_ms=100.0, max_retries=4):
        self.machine = machine
        self.ack_timeout_ms = ack_timeout_ms
        self.max_retries = max_retries
        self.pending = None
        self.sent_at = 0.0
        self.attempts = 0
        self.tx_cursor = len(machine.sent2)
        self.acks_seen = 0
        self.retransmits = 0

    def send_frame(self, payload):
        self.pending = bytes(payload)
        self.sent_at = self.machine.now
        self.attempts = 1
        self.machine.bus(self.pending, idle=True)

    def poll(self):
        if len(self.machine.sent2) > self.tx_cursor:
            chunk = bytes(self.machine.sent2[self.tx_cursor:])
            self.tx_cursor = len(self.machine.sent2)
            if 0xFF in chunk:
                self.acks_seen += chunk.count(0xFF)
                self.pending = None
        if self.pending and (self.machine.now - self.sent_at) >= self.ack_timeout_ms:
            if self.attempts < self.max_retries:
                self.attempts += 1
                self.retransmits += 1
                self.sent_at = self.machine.now
                self.machine.bus(self.pending, idle=True)
            else:
                self.pending = None
