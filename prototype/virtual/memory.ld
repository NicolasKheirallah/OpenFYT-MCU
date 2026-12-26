/* Emulator-only addresses. No peripheral windows, bootloader or board mapping. */
ENTRY(reset_handler)
MEMORY {
    ROM (rx) : ORIGIN = 0x00100000, LENGTH = 32K
    RAM (rw) : ORIGIN = 0x20100000, LENGTH = 8K
}
SECTIONS {
    .vectors : { KEEP(*(.vectors)) } > ROM
    .text : { *(.text*) *(.rodata*) } > ROM
    .ARM.exidx : { *(.ARM.exidx*) } > ROM
    .data : {
        _data = .;
        *(.data*)
        . = ALIGN(4);
        _edata = .;
    } > RAM AT> ROM
    _load = LOADADDR(.data);
    .bss (NOLOAD) : {
        _bss = .;
        *(.bss*) *(COMMON)
        . = ALIGN(8);
        _ebss = .;
    } > RAM
    .noinit (NOLOAD) : {
        _noinit = .;
        *(.noinit*)
        . = ALIGN(8);
        _enoinit = .;
    } > RAM
    _stack = ORIGIN(RAM) + LENGTH(RAM);
    _guard = _stack - 2048;
    ASSERT(_enoinit <= _guard, "Insufficient emulated stack reserve")
    ASSERT(SIZEOF(.vectors) == 192, "Unexpected vector count")
}
