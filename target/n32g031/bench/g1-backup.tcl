# Stage 3 read-only SWD backup script for N32G031 (64 KiB flash).
#
# STRICTLY READ-ONLY: never writes flash, never unlocks read protection, never modifies
# option bytes. Refuses to overwrite existing dump files and aborts on unexpected CPUID.
#
# Usage:
#   openocd -f target/n32g031/bench/n32g031-swd.cfg -f target/n32g031/bench/g1-backup.tcl
#   openocd -c "set OUT_PREFIX backup_2026" -f target/n32g031/bench/n32g031-swd.cfg -f target/n32g031/bench/g1-backup.tcl
#   python3 target/n32g031/bench.py inspect-dump dump1.bin dump2.bin

if { ![info exists OUT_PREFIX] } {
    set OUT_PREFIX dump
}
set f1 "${OUT_PREFIX}1.bin"
set f2 "${OUT_PREFIX}2.bin"

if { [file exists $f1] || [file exists $f2] } {
    echo "ERROR: $f1 or $f2 already exists. Move existing backups or pass -c \"set OUT_PREFIX <name>\"."
    shutdown error
}

init
reset halt

set cpuid [mrw 0xE000ED00]
echo [format "=== Cortex-M0 CPUID (0xE000ED00): 0x%08X ===" $cpuid]
if { $cpuid != 0x410CC200 } {
    echo "ERROR: Unexpected CPUID (expected 0x410CC200 for Cortex-M0). Aborting."
    shutdown error
}

echo "=== N32G031 Option Bytes (0x1FFFF600, 4 words) ==="
mdw 0x1FFFF600 4

echo "=== Dumping 64 KiB flash (pass 1 -> $f1) ==="
dump_image $f1 0x08000000 0x10000

echo "=== Dumping 64 KiB flash (pass 2 -> $f2) ==="
dump_image $f2 0x08000000 0x10000

echo "=== Done. Verify with: python3 target/n32g031/bench.py inspect-dump $f1 $f2 ==="
shutdown
