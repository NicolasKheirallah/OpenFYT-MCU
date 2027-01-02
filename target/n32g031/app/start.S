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

/* EABI unsigned division. Both entries return the quotient in r0. The
 * divmod entry also returns the remainder in r1. No stack or saved registers. */
.section .text.uidiv,"ax",%progbits
.p2align 1
.global __aeabi_uidivmod, __aeabi_uidiv
.type __aeabi_uidivmod, %function
.type __aeabi_uidiv, %function
.thumb_func
__aeabi_uidivmod:
    cmp r0, r1
    blo 3f
    cmp r1, #0
    beq 4f
    movs r2, #0
    movs r3, #32
    cmp r0, #255
    bhi 1f
    lsls r0, r0, #24           /* The tick phase needs just eight steps. */
    movs r3, #8
1:  lsls r0, r0, #1            /* Unread dividend above the quotient bits. */
    adcs r2, r2                 /* Double remainder and append dividend bit. */
    cmp r2, r1
    blo 2f
    subs r2, r2, r1
    adds r0, #1
2:  subs r3, #1
    bne 1b
    mov r1, r2
    bx lr
3:  mov r1, r0
4:  movs r0, #0                 /* Preserve the zero-divisor result (0, 0). */
    bx lr
.size __aeabi_uidivmod, .-__aeabi_uidivmod
.thumb_set __aeabi_uidiv, __aeabi_uidivmod

/* SUBS sets carry for a nonzero count. Stop on borrow before accessing
 * either buffer. Keep r0 intact for C callers and the original byte order. */
.section .text.memcpy,"ax",%progbits
.p2align 1
.global memcpy, __aeabi_memcpy
.type memcpy, %function
.thumb_func
memcpy:
    b 2f
1:  ldrb r3, [r1, r2]
    strb r3, [r0, r2]
2:  subs r2, #1
    bcs 1b
    bx lr
.size memcpy, .-memcpy
.thumb_set __aeabi_memcpy, memcpy

.section .text.memset,"ax",%progbits
.p2align 1
.global memset
.type memset, %function
.thumb_func
memset:
    mov r3, r0
1:  subs r2, #1
    bcc 2f
    strb r1, [r3]
    adds r3, #1
    b 1b
2:  bx lr
.size memset, .-memset

.section .text.memclr,"ax",%progbits
.p2align 1
.global __aeabi_memclr, __aeabi_memclr4
.type __aeabi_memclr, %function
.thumb_func
__aeabi_memclr:
    mov r2, r1
    movs r1, #0
    b memset
.size __aeabi_memclr, .-__aeabi_memclr
.thumb_set __aeabi_memclr4, __aeabi_memclr

/* Reflected CRC-32 of one little-endian settings word. Input bit i
 * reaches carry on shift i+1, just as in four low-byte-first updates.
 * Keep the uncomplemented state in r0. No table or stack frame. */
.section .text.store_crc_word,"ax",%progbits
.p2align 2
.global store_crc_word
.type store_crc_word, %function
.thumb_func
store_crc_word:
    eors r0, r1
    movs r2, #8
    ldr r3, =0xedb88320
1:
.rept 4
    lsrs r0, r0, #1
    bcc 2f
    eors r0, r3
2:
.endr
    subs r2, #1
    bne 1b
    bx lr
.size store_crc_word, .-store_crc_word
.ltorg
