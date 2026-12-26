.syntax unified
.cpu cortex-m0
.thumb
.section .vectors,"a",%progbits
.word _stack, reset_handler
.rept 13
.word fault_handler
.endr
.word tick_handler
.rept 17
.word fault_handler
.endr
.word bus_handler              /* 17 USART2 */
.word fault_handler
.word fault_handler
.word wave_handler             /* 20 TIM6 */
.rept 11
.word fault_handler
.endr

.section .text.reset,"ax",%progbits
.global reset_handler
.thumb_func
reset_handler:
    cpsid i                    /* The bootloader may leave interrupts pending. */
    ldr r0, =_stack
    mov sp, r0
    ldr r0, =_load
    ldr r1, =_data
    ldr r2, =_edata
1:  cmp r1, r2
    bhs 2f
    ldmia r0!, {r3}
    stmia r1!, {r3}
    b 1b
2:  ldr r2, =_ebss
    movs r3, #0
3:  cmp r1, r2
    bhs 4f
    stmia r1!, {r3}
    b 3b
4:  ldr r2, =_stack            /* Pattern used to measure stack use. */
    ldr r3, =0x5AFE5AFE
5:  cmp r1, r2
    bhs 6f
    stmia r1!, {r3}
    b 5b
6:  bl board_main

.section .text.fault,"ax",%progbits
.p2align 1
.global fault_handler
.type fault_handler, %function
.thumb_func
fault_handler:
    mov r0, sp
    bl fault_capture
