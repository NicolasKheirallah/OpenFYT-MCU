# Stage 3 read-only SWD backup script for N32G031 (64 KiB flash).
#
# STRICTLY READ-ONLY: never writes flash, never unlocks read protection, never modifies
# option bytes. If reads fail or return all 0x00/0xFF because RDP is active, STOP.
#
# Usage:
#   openocd -f target/n32g031/bench/n32g031-swd.cfg -f target/n32g031/bench/g1-backup.tcl
#   python3 target/n32g031/bench.py inspect-dump dump1.bin dump2.bin

init
reset halt

echo "=== Cortex-M0 CPUID (0xE000ED00, expect 0x410CC200) ==="
mdw 0xE000ED00 1

echo "=== N32G031 Option Bytes (0x1FFFF600, 4 words) ==="
mdw 0x1FFFF600 4

echo "=== Dumping 64 KiB flash (pass 1 -> dump1.bin) ==="
dump_image dump1.bin 0x08000000 0x10000

echo "=== Dumping 64 KiB flash (pass 2 -> dump2.bin) ==="
dump_image dump2.bin 0x08000000 0x10000

echo "=== Done. Verify with: python3 target/n32g031/bench.py inspect-dump dump1.bin dump2.bin ==="
shutdown
