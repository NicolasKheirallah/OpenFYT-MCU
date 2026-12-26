/* Application region behind the resident bootloader. Settings pages start at 0x0800E000,
 * and the original firmware's own settings at 0x0800F000 are never touched. */
ENTRY(reset_handler)
MEMORY {
    ROM (rx) : ORIGIN = 0x08002000, LENGTH = 48K
    RAM (rw) : ORIGIN = 0x20000000, LENGTH = 8K - 32
    KEEP (rw) : ORIGIN = 0x20001FE0, LENGTH = 32
}
SECTIONS {
    .vectors : { KEEP(*(.vectors)) } > ROM
    .info 0x08002200 : {
        KEEP(*(.info))
        . = ALIGN(64);
    } > ROM
    /* What detects a damaged image and hands over goes first, so a lost tail cannot take it. */
    .text : {
        *(.text.reset)
        *integrity.o(.text* .rodata*)
        *board.o(.text* .rodata*)
        *(.text*) *(.rodata*) . = ALIGN(4);
    } > ROM
    .ARM.exidx : { *(.ARM.exidx*) } > ROM
    .data : { _data = .; *(.data*) . = ALIGN(4); _edata = .; } > RAM AT> ROM
    _load = LOADADDR(.data);
    .bss (NOLOAD) : { *(.bss*) *(COMMON) . = ALIGN(8); _ebss = .; } > RAM
    .noinit (NOLOAD) : { *(.noinit*) } > KEEP
    _stack = ORIGIN(RAM) + LENGTH(RAM);
    ASSERT(_ebss + 1536 <= _stack, "Less than 1.5 KB left for the stack")
    ASSERT(SIZEOF(.vectors) == 192, "Unexpected vector count")
    ASSERT(image_check == 0x08002304, "The image check fields moved")
}
