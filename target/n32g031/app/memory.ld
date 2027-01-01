/* Application region behind the resident bootloader. OpenFYT's two settings pages start at
 * 0x0800E800, its two trial pages at 0x0800EC00, and the original firmware's own settings at
 * 0x0800F000 are never touched. */
ENTRY(reset_handler)
MEMORY {
    ROM (rx) : ORIGIN = 0x08002000, LENGTH = 50K
    RAM (rw) : ORIGIN = 0x20000000, LENGTH = 8K - 32
    KEEP (rw) : ORIGIN = 0x20001FE0, LENGTH = 32
}
SECTIONS {
    .vectors : { KEEP(*(.vectors)) } > ROM
    /* Constants in the space between the vectors and the fields at a fixed address. */
    .gap : {
        /* Clang prefixes local tables with the function name, GCC numbers them. Halfword tables go first. */
        *core.o(.rodata.*.offsets .rodata.offsets.*)
        *core.o(.rodata.key_held.limit .rodata.limit.*)
        *power_mgr.o(.rodata*)
        *core.o(.rodata.bus_syncs .rodata.probe_bauds_1200)
        *core.o(.rodata.*.src_map .rodata.src_map.*)
        *core.o(.rodata.*.phases .rodata.phases.*)
        *core.o(.rodata.infrared_word.first)
    } > ROM
    ASSERT(. <= 0x08002200, "No room left before the image fields")
    .info 0x08002200 : {
        KEEP(*(.info))
        . = ALIGN(4);
    } > ROM
    /* What detects a damaged image and hands over goes first, so a lost tail cannot take it. */
    .text : {
        *(.text.reset)
        *integrity.o(.text* .rodata*)
        *board.o(.text* .rodata*)
        *(.text*) *(.rodata*) . = ALIGN(4);
    } > ROM
    /DISCARD/ : { *(.ARM.exidx*) *(.ARM.extab*) }
    .data : { _data = .; *(.data*) . = ALIGN(4); _edata = .; } > RAM AT> ROM
    _load = LOADADDR(.data);
    .bss (NOLOAD) : { *(.bss*) *(COMMON) . = ALIGN(8); _ebss = .; } > RAM
    .noinit (NOLOAD) : { *(.noinit*) } > KEEP
    _stack = ORIGIN(RAM) + LENGTH(RAM);
    ASSERT(_ebss + 1536 <= _stack, "Less than 1.5 KB left for the stack")
    ASSERT(SIZEOF(.vectors) == 192, "Unexpected vector count")
    ASSERT(image_check == 0x08002304, "The image check fields moved")
}
