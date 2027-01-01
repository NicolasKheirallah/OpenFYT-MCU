"""Small deterministic time checks for the optional profiling model."""
import unittest

from rig import SYSTICK, standalone
from run_profile import StallMachine
from machine import FLASH, FMC


class StallTests(unittest.TestCase):
    def setUp(self):
        self.m = StallMachine(standalone(bytes(8)))

    def test_program_and_erase(self):
        m = self.m
        m.unlocked = True
        m.regs[FMC + 0x10] = 1
        m.regs[SYSTICK] = 3
        m.regs[SYSTICK + 4] = 7999
        m.tick_due = 1
        m.watchdog = 0
        m.program_ms = 0.125
        m.page_ms = 3
        m._flash_write(m.uc, 0, FLASH + 0xe800, 4, 0, None)
        self.assertEqual(m.now, 0.125)
        self.assertFalse(m.systick_pending)
        m._erase(FLASH + 0xe800)
        self.assertEqual((m.now, m.watchdog, m.stalled_ms), (3.125,) * 3)
        self.assertEqual(m.tick_due, 4)
        self.assertTrue(m.systick_pending)
        self.assertEqual((m.flash_ops, sum(m.erases)), (2, 1))

    def test_watchdog(self):
        m = self.m
        m.watchdog = m._watchdog_limit()
        m._stall(1)
        self.assertEqual(m.reset_request, 'watchdog')


if __name__ == '__main__':
    unittest.main()
