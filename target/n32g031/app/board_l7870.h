#ifndef OPENFYT_BOARD_L7870_H
#define OPENFYT_BOARD_L7870_H
#include <stdint.h>

/* Hardware memory map and pinout for FYT L7870 head units using Nations N32G031 (48-pin, 64 KiB). */
#define REG(address) (*(volatile uint32_t *)(address))
#define GPIO(port, offset) REG(0x40010800u+0x400u*(port)+(offset))
#define RCC(offset) REG(0x40021000u+(offset))
#define FLASHC(offset) REG(0x40022000u+(offset))
#define UART1(offset) REG(0x40013800u+(offset))
#define UART2(offset) REG(0x40004400u+(offset))
#define DMA(offset) REG(0x40020000u+(offset))
#define ADC(offset) REG(0x40020800u+(offset))
#define TIM3(offset) REG(0x40000400u+(offset))
#define TIM6(offset) REG(0x40001000u+(offset))
#define TIM8(offset) REG(0x40013400u+(offset))
#define PWR(offset) REG(0x40007000u+(offset))
#define IWDG(offset) REG(0x40003000u+(offset))
#define AFIO(offset) REG(0x40010000u+(offset))
#define EXTI(offset) REG(0x40010400u+(offset))
#define REMAP REG(0x40024C30u)
#define SYSTICK(offset) REG(0xE000E010u+(offset))
#define NVIC_ENABLE REG(0xE000E100u)
#define NVIC_DISABLE REG(0xE000E180u)
#define NVIC_CLEAR REG(0xE000E280u)
#define SCB_AIRCR REG(0xE000ED0Cu)

enum { A=0, B=1, C=2, F=5 };
enum { MODE_IN, MODE_OUT, MODE_AF, MODE_ANALOG };
enum {
    PIN_ACC_IN=12, PIN_REV_IN=2,
    PIN_SUPPLY=14, PIN_HOST_PWR=3, PIN_PWR_KEY=15,
    PIN_CAMERA=8, PIN_UNMUTE=6, PIN_PANEL=13, PIN_ACC_OUT=14, PIN_FAN=15,
    PIN_GAIN0=0, PIN_GAIN1=1, PIN_SPARE=13, PIN_IR=11, PIN_BEEP=12, PIN_UART1_TX=9
};
#endif
