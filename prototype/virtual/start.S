.syntax unified
.cpu cortex-m0
.thumb
.section .vectors,"a",%progbits
.word _stack
.word reset_handler
.rept 46
.word fault_handler
.endr

.section .text.reset,"ax",%progbits
.global reset_handler
.thumb_func
reset_handler:
    ldr r0, =_load
    ldr r1, =_data
    ldr r2, =_edata
1:  cmp r1, r2
    bhs 2f
    ldmia r0!, {r3}
    stmia r1!, {r3}
    b 1b
2:  ldr r1, =_bss
    ldr r2, =_ebss
    movs r3, #0
3:  cmp r1, r2
    bhs 4f
    stmia r1!, {r3}
    b 3b
4:  bl virtual_main
.global fault_handler
.thumb_func
fault_handler:
    bkpt #1
    b fault_handler
