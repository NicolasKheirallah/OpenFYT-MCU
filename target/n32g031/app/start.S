.syntax unified
.cpu cortex-m0
.thumb
.section .vectors,"a",%progbits
.word _stack, reset_handler
.rept 13
.word fault_handler
.endr
.word tick_handler
.rept 8
.word fault_handler
.endr
.word exti_handler             /* 8 EXTI4_15 (PA15 wake-on-CAN) */
.word fault_handler
.word dma_bus_handler          /* 10 DMA_Channel3_4 (USART2 RX wrap) */
.rept 5
.word fault_handler
.endr
.word host_handler             /* 16 USART1 (IDLE wakeup) */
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
    cpsid i                    /* An unexpected interrupt lands here too, with the others still on. */
    mov r3, sp
    movs r0, #0
    movs r1, #0
    ldr r2, =0x20000000
    cmp r3, r2
    blo 1f
    ldr r2, =_stack
    subs r2, r2, #32
    cmp r3, r2
    bhi 1f
    movs r2, #3
    tst r3, r2
    bne 1f
    ldr r0, [r3, #20]
    ldr r1, [r3, #24]
1:  ldr r2, =_stack            /* r3 still holds the stack pointer of the fault. */
    mov sp, r2
    mrs r2, ipsr
    bl fault_capture
