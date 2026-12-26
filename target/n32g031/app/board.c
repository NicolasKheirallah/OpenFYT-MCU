/* N32G031 board layer. Pins and register values come from the public device header
 * and from watching the original firmware's pins in the machine model. Nothing here
 * has been checked on a physical board. */
#include "board_l7870.h"
#include "core.h"
#include "image.h"
#include "import.h"
#include "store.h"
#include "trial.h"

enum { RX_SIZE=512, BUS_RING=512, BUS_TX_RING=64, CRASH_LIMIT=8, HEALTHY_MS=30000, CHANNEL_COUNT=10, CHECK_TRIES=3, CHECK_PAUSE=48000 };
/* The debug probe keeps PA14 this long, unless the image has already proven its host link. */
enum { PROBE_MS=10000 };
/* By now a low supply has been noticed, so imported settings can be saved safely. */
enum { IMPORT_SAVE_MS=1000 };
static const uint32_t boot_flag=0x08001E00u, bootloader=0x08000000u, application=0x08002000u;

/* Kept in RAM across resets, above the stack and outside the bootloader's use of RAM. */
typedef struct {
    uint32_t magic, fault_pc, fault_lr;
    uint16_t boots, faults, streak, running, spare, check;
} Retained;
/* Volatile, because the compiler would otherwise assume that it starts as zero. */
static volatile Retained retained __attribute__((section(".noinit")));
extern uint32_t _ebss[], _stack[];
extern const char image_version[];

static volatile uint32_t ticks;
static volatile uint32_t adc[CHANNEL_COUNT];
static volatile uint8_t rx[RX_SIZE];
static volatile uint8_t bus[BUS_RING];
static uint16_t bus_out;
static volatile uint8_t bus_tx[BUS_TX_RING];
static volatile uint16_t bus_tx_in, bus_tx_out;
static volatile uint16_t bus_errors;
static volatile uint16_t bus_ore, bus_fe, bus_ne;
static uint16_t bus_ovf;
static volatile bool bus_idle;
static bool pa14_tx;
static volatile struct { uint32_t word; uint8_t step; bool active, beep; } wave;
static Core core;

static void pin(unsigned port, unsigned number, Pin level) {
    unsigned at=number*2;
    if(level!=PIN_RELEASED) GPIO(port,0x18)=1u<<(level==PIN_HIGH ? number : number+16);
    uint32_t mode=(GPIO(port,0)&~(3u<<at))|(level==PIN_RELEASED ? MODE_IN : MODE_OUT)<<at;
    if(GPIO(port,0)!=mode) GPIO(port,0)=mode;
}
static void analog(unsigned port, unsigned number) { GPIO(port,0)|=3u<<number*2; }

/* -- Interrupts ------------------------------------------------------- */
void tick_handler(void) { ++ticks; }
void bus_handler(void) {
    uint32_t sr=UART2(0);
    if((sr&0x08u) && bus_ore<UINT16_MAX) ++bus_ore;
    if((sr&0x02u) && bus_fe<UINT16_MAX) ++bus_fe;
    if((sr&0x04u) && bus_ne<UINT16_MAX) ++bus_ne;
    if((sr&0x0Eu) && bus_errors<UINT16_MAX) ++bus_errors;
    if(sr&0x10u) bus_idle=true;
    /* With DMARXEN=1, reading USART_DAT when RXDNE=0 clears IDLEF/OREF/NEF/FEF without
     * stealing a pending byte from DMA; if RXDNE=1, DMA's read of USART_DAT clears them.
     * Note: on FEF, DMA still transfers the byte so higher-layer CANbox checksums reject it. */
    if((sr&0x1Eu) && !(sr&0x20u)) (void)UART2(4);
    if((sr&0x80u) && (UART2(0xC)&0x80u)) {
        if(bus_tx_out!=bus_tx_in) {
            UART2(4)=bus_tx[bus_tx_out];
            bus_tx_out=(uint16_t)((bus_tx_out+1)&(BUS_TX_RING-1));
        }
        if(bus_tx_out==bus_tx_in) UART2(0xC)&=~0x80u;
    }
}
/* Infrared marks are driven low without a carrier. The buzzer toggles at 2 kHz. */
void wave_handler(void) {
    TIM6(0x10)=0;
    if(wave.active) {
        uint8_t step=wave.step++;
        uint32_t length;
        if(step==0) length=9000;
        else if(step==1) length=4500;
        else if(step>=67) { GPIO(A,0x18)=1u<<11; wave.active=false; length=250; }
        else length=step&1 && wave.word>>((step-3)/2)&1 ? 1690 : 560;
        if(step<67) GPIO(A,0x18)=1u<<(step&1 ? 11 : 27);
        TIM6(0x2C)=length;
    } else if(wave.beep) {
        TIM6(0x2C)=250;
        GPIO(A,0x18)=1u<<(GPIO(A,0x14)>>12&1 ? 28 : 12);
    } else { TIM6(0)=0; GPIO(A,0x18)=1u<<28; }
}

/* -- Reset evidence --------------------------------------------------- */
static uint16_t retained_check(void) {
    uint32_t mix=retained.boots+3u*retained.faults+7u*retained.streak+15u*retained.running
        ^(retained.fault_pc>>16)^retained.fault_pc^(retained.fault_lr>>16)^retained.fault_lr;
    return (uint16_t)~mix;
}
static void retained_seal(void) { retained.magic=0x4F465954u; retained.check=retained_check(); }
static _Noreturn void reboot(void) { SCB_AIRCR=0x05FA0004u; for(;;) {} }
static bool retained_valid(void) { return retained.magic==0x4F465954u && retained.check==retained_check(); }
static void retained_clear(void) {
    retained.boots=0; retained.faults=0; retained.streak=0; retained.running=0; retained.spare=0;
    retained.fault_pc=0; retained.fault_lr=0;
}
/* Can run before start-up has checked the record: the bootloader hands over with its tick running. */
static void count_fault(void) {
    if(!retained_valid()) retained_clear();
    retained.faults=(uint16_t)(retained.faults+1); retained.streak=(uint16_t)(retained.streak+1); retained.running=0; retained_seal();
}
void fault_capture(uint32_t lr, uint32_t pc) {
    count_fault();
    if(lr || pc) {
        retained.fault_lr=lr; retained.fault_pc=pc;
        retained_seal();
    }
    /* A fault before board_main reaches its own streak check would repeat for ever. */
    if(retained.streak>=CRASH_LIMIT) {
        retained.streak=0; retained_seal();
        if(REG(boot_flag)!=1 && flash_erase(boot_flag)) (void)flash_program(boot_flag,1);
    }
    reboot();
}

/* -- Flash ------------------------------------------------------------ */
static bool flash_wait(void) {
    while(FLASHC(0xC)&1) {}
    bool ok=!(FLASHC(0xC)&0x14);
    FLASHC(0xC)=0x34;
    return ok;
}
static void flash_unlock(void) {
    while(FLASHC(0xC)&1) {}
    FLASHC(0xC)=0x34;
    FLASHC(4)=0x45670123u; FLASHC(4)=0xCDEF89ABu;
}
bool flash_erase(uint32_t address) {
    IWDG(0)=0xAAAA;
    flash_unlock();
    FLASHC(0x10)=2; FLASHC(0x14)=address; FLASHC(0x10)=0x42;
    bool ok=flash_wait();
    FLASHC(0x10)=0;
    FLASHC(0x10)=0x80;
    return ok;
}
bool flash_program(uint32_t address, uint32_t value) {
    flash_unlock();
    FLASHC(0x10)=1; REG(address)=value;
    bool ok=flash_wait();
    FLASHC(0x10)=0;
    FLASHC(0x10)=0x80;
    return ok && REG(address)==value;
}

uint32_t flash_read(uint32_t address) { return REG(address); }

/* Allow a bounded amount of progress even when SysTick itself is unavailable.
 * Budget is in polls, not wall-clock milliseconds. A normal ready bit exits immediately. */
static bool ready_bits(volatile uint32_t *reg, uint32_t mask, uint32_t expected) {
    for(unsigned n=0;n<48000u;++n) if((*reg&mask)==expected) return true;
    return false;
}

/* -- Handing over to the resident bootloader -------------------------- */
static _Noreturn void enter_bootloader(void) {
    retained.running=0; retained_seal();
    /* An interrupted erase also leaves the bootloader waiting for an update. */
    if(REG(boot_flag)!=1 && flash_erase(boot_flag)) (void)flash_program(boot_flag,1);
    IWDG(0)=0xAAAA;
    __asm volatile("cpsid i");
    SYSTICK(0)=0; NVIC_DISABLE=~0u; TIM3(0)=0; TIM6(0)=0; TIM8(0)=0;
    DMA(8)=0; DMA(0x44)=0; DMA(0x58)=0; ADC(8)=0; UART1(0xC)=0; UART2(0xC)=0;
    /* Restore PA13/PA14 to SWD (AF0) so a debug probe can attach while in the bootloader. */
    GPIO(A,0x24)=0x10000440u;
    GPIO(A,0)=(GPIO(A,0)&~0x3C000000u)|0x28000000u;
    RCC(4)&=~7u; if(!ready_bits(&RCC(4),0xC008u,0)) reboot();
    RCC(0)&=~(1u<<24); if(!ready_bits(&RCC(0),1u<<25,0)) reboot();
    FLASHC(0)=0x10;
    NVIC_CLEAR=~0u; REG(0xE000ED04u)=1u<<27|1u<<25;
    /* No reset here: pins keep their levels, so the host stays powered to send the update. */
    REMAP=0; REMAP=bootloader; REMAP=0x80000000u|bootloader;
    __asm volatile("dsb\n isb");
    uint32_t stack=REG(bootloader), entry=REG(bootloader+4);
    __asm volatile("msr msp, %0\n dsb\n isb\n cpsie i\n bx %1" :: "r"(stack), "r"(entry));
    __builtin_unreachable();
}

/* -- Setup ------------------------------------------------------------ */
static void clock_setup(void) {
    RCC(0)|=1; if(!ready_bits(&RCC(0),2,2)) reboot();
    RCC(4)&=~7u; if(!ready_bits(&RCC(4),0xC008u,0)) reboot();
    RCC(0)&=~(1u<<24); if(!ready_bits(&RCC(0),1u<<25,0)) reboot();
    RCC(8)=0x00BF0000u;
    FLASHC(0)=0x12;                              /* Two wait states, prefetch. */
    RCC(4)=3u<<16;                               /* 8 MHz x 6. */
    RCC(0)|=1u<<24; if(!ready_bits(&RCC(0),1u<<25,1u<<25)) reboot();
    RCC(4)|=2; if(!ready_bits(&RCC(4),0xC008u,0x4000u)) reboot();
    RCC(0x2C)=0x3805;                            /* Converter clocks: 6 MHz and 1 MHz. */
    RCC(0x14)|=0x1001; RCC(0x18)|=0x609D; RCC(0x1C)|=0x00020012;
}
static void tick_setup(uint32_t cycles) { SYSTICK(0)=0; SYSTICK(4)=cycles-1; SYSTICK(8)=0; SYSTICK(0)=7; }
static void pins_setup(void) {
    GPIO(A,0x14)=0;
    GPIO(B,0x14)=1u<<15; GPIO(C,0x14)=1u<<15; GPIO(F,0x14)=0;
    GPIO(A,4)=0; GPIO(B,4)=0; GPIO(C,4)=0; GPIO(F,4)=0;
    GPIO(A,0x2C)=0; GPIO(B,0x2C)=0; GPIO(C,0x2C)=0; GPIO(F,0x2C)=0;
    GPIO(A,8)=0x9FFF; GPIO(B,8)=0xFFFF; GPIO(C,8)=0xE000; GPIO(F,8)=0x00C3;
    /* PA13 stays on the debug port for the first 10 s, so a bad image can be replaced. */
    GPIO(A,0x24)=0x10000440; GPIO(B,0x20)=0x00220000; GPIO(B,0x24)=0x55;
    GPIO(A,0xC)=0x64140000; GPIO(B,0xC)=0x01550510; GPIO(C,0xC)=0; GPIO(F,0xC)=0x5000;
    GPIO(A,0)=0xA969FFFF; GPIO(B,0)=0x540A5A4F; GPIO(C,0)=0x57FFFFFF; GPIO(F,0)=0xFFFF0FF5;
}
static void pwm_setup(uint32_t base, bool advanced) {
    REG(base+0x28)=0; REG(base+0x2C)=319;
    REG(base+0x18)=0x6868; REG(base+0x34)=2; REG(base+0x38)=2;
    REG(base+0x20)=0x11;
    if(advanced) REG(base+0x44)=0x8000;
    REG(base+0x14)=1; REG(base)=0x81;
}
static bool adc_start(void) {
    DMA(8)=0; DMA(0xC)=0; DMA(0x10)=0; DMA(0x14)=0; DMA(4)=0x000F000Fu;
    ADC(8)=0;
    /* Discard stale samples on resume. Require a complete DMA scan before use. */
    adc[CHANNEL_COUNT-1]=UINT32_MAX;
    DMA(8)=0x2AA0;
    DMA(0xC)=CHANNEL_COUNT; DMA(0x10)=0x40020850; DMA(0x14)=(uint32_t)adc; DMA(0x18)=0;
    DMA(8)=0x2AA1;
    ADC(4)=0x100;
    ADC(8)=0x000E0002u;
    ADC(0x30)=(CHANNEL_COUNT-1u)<<20;
    ADC(0x10)=0xEE; ADC(0x14)=0xEEEEEEEE;
    ADC(0x34)=0x4A0E6; ADC(0x38)=0xA418820;  /* Inputs 0 to 9 in order. */
    ADC(8)=0x000E0102u;
    ADC(8)=0x000E0103u;
    if(!ready_bits(&ADC(0x54),0x20,0x20)) return false;
    ADC(8)=0x005E0103u;
    for(unsigned n=0;n<48000u;++n) if(adc[CHANNEL_COUNT-1]!=UINT32_MAX) return true;
    return false;
}
static void adc_setup(void) {
    if(!adc_start() && !adc_start()) reboot();
}
static uint32_t baud;
static void uart2_rx_dma_setup(void) {
    /* DMA CH4 circular RX for USART2 (CHSEL=4): continues during Flash erase stalls. */
    DMA(0x44)=0; DMA(0x48)=0; DMA(0x4C)=0; DMA(0x50)=0; DMA(4)=0x0000F000u;
    DMA(0x44)=0x30A0;
    DMA(0x48)=BUS_RING; DMA(0x4C)=0x40004404u; DMA(0x50)=(uint32_t)bus; DMA(0x54)=4;
    DMA(0x44)=0x30A1;
}
static void uart_setup(uint32_t target_baud) {
    /* Reset both UARTs and disable DMA CH4/CH5 before reconfiguring; DMA_MADDR/TXNUM are read-only while CHEN=1. */
    DMA(0x44)=0; DMA(0x48)=0; DMA(0x4C)=0; DMA(0x50)=0;
    DMA(0x58)=0; DMA(0x5C)=0; DMA(0x60)=0; DMA(0x64)=0; DMA(4)=0x000FF000u;
    RCC(0xC)=0x4000u; RCC(0xC)=0;
    RCC(0x10)=0x20000u; RCC(0x10)=0;
    DMA(0x58)=0x30A0;
    DMA(0x5C)=RX_SIZE; DMA(0x60)=0x40013804; DMA(0x64)=(uint32_t)rx; DMA(0x68)=2;
    UART1(0x10)=0; UART1(0xC)=0x0C; UART1(0x14)=0;
    UART1(8)=0x1A1;                              /* 115200. */
    UART1(0x14)=0x40;
    DMA(0x58)=0x30A1;
    UART1(0xC)=0x200C;
    uint32_t b=target_baud ? target_baud : 38400u;
    uart2_rx_dma_setup();
    bus_out=0; bus_idle=false;
    UART2(0x10)=0; UART2(0x14)=0x41u;            /* DMARXEN | ERRIEN. */
    UART2(8)=(48000000u+b/2)/b;
    UART2(0xC)=0x201Cu;                          /* UEN | IDLEIEN | TXEN | RXEN. */
    baud=b;
}

static uint8_t scan_time, scan_phase;
/* Asleep, only the ignition line matters: internal 8 MHz clock, converter and serial ports off.
 * The tick keeps running, and the core halts between ticks. */
static void slow_down(void) {
    TIM6(0)=0; TIM6(0x10)=0; wave.active=false; wave.beep=false; GPIO(A,0x18)=1u<<28;
    analog(A,6); analog(B,1); analog(A,7); analog(B,0);
    scan_time=0; scan_phase=0;
    bus_out=0; bus_tx_in=0; bus_tx_out=0; bus_idle=false;
    core_bus_reset(&core);
    ADC(8)=0; DMA(8)=0; DMA(0x44)=0; DMA(0x58)=0; UART1(0xC)=0; UART2(0xC)=0;
    RCC(4)&=~7u; if(!ready_bits(&RCC(4),0xC008u,0)) reboot();
    RCC(0)&=~(1u<<24); if(!ready_bits(&RCC(0),1u<<25,0)) reboot();
    FLASHC(0)=0x10;                              /* No wait states. */
    RCC(0x14)&=~0x1000u; RCC(0x18)&=~0x4000u; RCC(0x1C)&=~0x00020010u;
    tick_setup(8000);
}
static void speed_up(void) {
    clock_setup(); adc_setup(); uart_setup(core.out.baud);
    tick_setup(48000);
}

/* -- Main loop -------------------------------------------------------- */
static uint8_t byte_of(unsigned channel) { return (uint8_t)(adc[channel]>>4); }
/* The six steering inputs form two resistor networks, measured in three 5 ms phases. */
static void steering_scan(Inputs *in) {
    if(++scan_time<5) return;
    scan_time=0;
    if(scan_phase==0) {
        in->steering[0]=byte_of(6); in->steering[1]=byte_of(9);
        pin(A,6,PIN_HIGH); pin(B,1,PIN_HIGH);
    } else if(scan_phase==1) {
        in->steering[2]=byte_of(7); in->steering[3]=byte_of(8);
        analog(A,6); analog(B,1); pin(A,7,PIN_HIGH); pin(B,0,PIN_HIGH);
    } else {
        in->steering[4]=byte_of(6); in->steering[5]=byte_of(9);
        analog(A,7); analog(B,0);
    }
    scan_phase=(uint8_t)((scan_phase+1)%3);
}
static bool slow;
static void sample(Inputs *in) {
    uint32_t b=GPIO(B,0x10);
    in->acc=!(b>>12&1); in->reverse=!(b>>2&1); in->handbrake=b>>10&1;
    if(slow) return;
    in->panel[0]=byte_of(0); in->panel[1]=byte_of(2);
    in->supply=byte_of(1); in->light=byte_of(3); in->knob=byte_of(4);
    steering_scan(in);
}
/* Compare value for a level out of 256. The original never goes below 2 of 320 counts. */
static uint32_t duty_of(uint32_t level) {
    uint32_t duty=level*320/256;
    return duty<2 ? 2 : duty;
}
static void bus_tx_pin_enable(void) {
    if(pa14_tx) return;
    if(!slow && (UART2(0xC)&0x2000u)) (void)ready_bits(&UART2(0),0x40u,0x40u);
    GPIO(A,0x24)=0x11000440u;                    /* Switch PA14 from SWCLK (AF0) to USART2_TX (AF1). */
    GPIO(A,0xC)=(GPIO(A,0xC)&~(3u<<28))|(1u<<28);
    GPIO(A,8)|=1u<<14;
    pa14_tx=true;
}
static void apply(Outputs *out) {
    static uint8_t level=0xFF;
    static bool asleep, quiet;
    pin(B,14,out->supply); pin(B,3,out->host_power); pin(B,15,out->power_key);
    pin(A,8,out->camera); pin(B,6,out->unmute); pin(C,13,out->panel); pin(C,14,out->acc_out);
    pin(C,15,out->fan); pin(F,0,out->gain0); pin(F,1,out->gain1);
    pin(B,13,out->amp); pin(B,7,out->antenna);
    if(out->mute!=PIN_RELEASED) {
        pin(A,13,out->mute);
        bus_tx_pin_enable();
    }
    if(asleep!=out->sleep) {
        asleep=out->sleep;
        Pin spare=asleep ? PIN_RELEASED : PIN_LOW;
        pin(A,11,spare); pin(A,12,spare);
    }
    /* With the host unpowered, idle-high transmit lines would feed it or the CAN-box through their inputs. */
    bool dark=asleep && out->supply==PIN_LOW;
    if(quiet!=dark) {
        quiet=dark;
        if(dark) { pin(A,9,PIN_LOW); if(pa14_tx) pin(A,14,PIN_LOW); }
        else {
            GPIO(A,0)=(GPIO(A,0)&~(3u<<18))|(uint32_t)MODE_AF<<18;
            if(pa14_tx) GPIO(A,0)=(GPIO(A,0)&~(3u<<28))|(uint32_t)MODE_AF<<28;
        }
    }
    if(level!=out->backlight) {
        level=out->backlight;
        TIM3(0x34)=duty_of((uint32_t)level*256/101);
    }
    TIM3(0x38)=duty_of(out->color[0]); TIM8(0x34)=duty_of(out->color[1]); TIM8(0x38)=duty_of(out->color[2]);
    bool drained=!slow && core_baud_due(&core) && bus_tx_in==bus_tx_out && (UART2(0)&0x40u);
    if(drained && baud==out->baud) core.baud_hold=false;
    if(drained && baud!=out->baud) {
        baud=out->baud;
        __asm volatile("cpsid i");
        DMA(0x44)=0;
        UART2(0xC)=0;
        UART2(8)=(48000000u+baud/2)/baud;
        uart2_rx_dma_setup();
        bus_out=0; bus_idle=false;
        core_bus_reset(&core);
        UART2(0x14)=0x41u;
        UART2(0xC)=0x201Cu;
        __asm volatile("cpsie i");
        core.baud_hold=false;
    }
    /* The line rests low until its first use, so raise it to give the first mark an edge. */
    if(out->infrared && !wave.active) { GPIO(A,0x18)=1u<<11; wave.word=out->infrared; wave.step=0; wave.active=true; out->infrared=0; }
    wave.beep=out->beep;
    if((wave.active || wave.beep) && !(TIM6(0)&1)) {
        TIM6(0x28)=47; TIM6(0x2C)=250; TIM6(0x24)=0; TIM6(0x14)=1; TIM6(0x10)=0; TIM6(0xC)=1; TIM6(0)=1;
    }
}
static uint16_t stack_free(void) {
    uint32_t words=0;
    while(_ebss+words<_stack && _ebss[words]==0x5AFE5AFEu) ++words;
    return (uint16_t)(words*4);
}
static uint8_t reset_evidence(void) {
    uint32_t flags=RCC(0x24);
    RCC(0x24)|=1;
    /* 1 power, 2 watchdog, 3 software, 4 unknown. The bootloader may have cleared the flags. */
    uint8_t cause=flags&0x10 ? 1 : flags&0x40 ? 2 : flags&0x20 ? 3 : 4;
    if(!retained_valid()) retained_clear();
    retained.boots=(uint16_t)(retained.boots+1); retained_seal();
    /* The previous run neither handed over nor counted its own fault, so something stopped it. */
    if(retained.running) { count_fault(); if(cause==4) cause=2; }
    retained.running=1;
    retained_seal();
    return cause;
}
_Noreturn void board_main(void) {
    REMAP=0; REMAP=application; REMAP=0x80000000u|application;
    __asm volatile("dsb\n isb");
    uint8_t cause=reset_evidence();
    if(retained.streak>=CRASH_LIMIT) { retained.streak=0; RCC(0x18)|=0x9D; enter_bootloader(); }
    RCC(0x20)|=1u;                               /* Ensure LSI is enabled for IWDG. */
    (void)ready_bits(&RCC(0x20),2u,2u);
    IWDG(0)=0x5555;
    (void)ready_bits(&IWDG(0xC),1u,0);
    IWDG(4)=4;
    (void)ready_bits(&IWDG(0xC),2u,0);
    IWDG(8)=2500;
    (void)ready_bits(&IWDG(0xC),3u,0);
    IWDG(0)=0xAAAA;                              /* About 5 s. */
    IWDG(0)=0xCCCC;
    clock_setup();
    /* core.c counts its deadlines from here, so what follows does not delay them. The bootloader
     * may have left interrupts enabled or pending. */
    NVIC_DISABLE=~0u; NVIC_CLEAR=~0u; REG(0xE000ED04u)=1u<<27|1u<<25;
    tick_setup(48000);
    __asm volatile("cpsie i");
    /* Before any pin is driven. A damaged image waits in the bootloader for a new one, but one
     * bad read must not put a good one there, so it takes CHECK_TRIES failures in a row. */
    for(unsigned tries=1;!image_valid();++tries) {
        if(tries==CHECK_TRIES) enter_bootloader();
        IWDG(0)=0xAAAA;
        for(volatile uint32_t spin=0;spin<CHECK_PAUSE;++spin) {}
    }
    pins_setup();
    RCC(0x10)=0x12u; RCC(0x10)=0;                /* Reset TIM3 and TIM6. */
    RCC(0xC)=0x2000u; RCC(0xC)=0;                /* Reset TIM8. */
    pwm_setup(0x40000400u,false); pwm_setup(0x40013400u,true);
    adc_setup();
    static Settings loaded;
    uint8_t storage=(uint8_t)store_load(&loaded);
    /* Once, while there is no record of its own: take over the original's settings. */
    if(storage==STORE_EMPTY && store_blank() && import_stock(&loaded)) storage=STORE_IMPORTED;
    core_init(&core,storage==STORE_OK || storage==STORE_IMPORTED ? &loaded : 0,image_version);
    uint32_t init_baud=(uint32_t)core.set.baud[0]<<16|(uint32_t)core.set.baud[1]<<8|core.set.baud[2];
    uart_setup(init_baud);
    core.health=(Health){cause,storage,retained.boots,retained.faults,stack_free(),0,retained.fault_pc,retained.fault_lr,0,0,0,0,false};
    static Trial trial;
    trial_init(&trial,image_id());
    REG(0xE000ED20u)=0xC0000000u;                /* SysTick lowest (3); TIM6 (2); USART2 highest (0). */
    REG(0xE000E410u)&=~0x0000FF00u;
    REG(0xE000E414u)=(REG(0xE000E414u)&~0x000000FFu)|0x00000080u;
    NVIC_ENABLE=1u<<17|1u<<20;
    Inputs in={.supply=0xFF, .panel={0xFF,0xFF}};
    uint32_t done=ticks;
    core.now=done; unsigned rx_at=0; int host=-1;
    for(;;) {
        bool idle=host<0 && bus_tx_in==bus_tx_out && core.tx_head==core.tx_tail && core.bus_head==core.bus_tail;
        if(core.out.sleep!=slow && (slow || (idle && UART1(0)&0x40 && UART2(0)&0x40))) {
            slow=!slow;
            if(slow) slow_down(); else { speed_up(); rx_at=0; }
        }
        if(core.bus_clear) {
            __asm volatile("cpsid i");
            bus_errors=0; bus_ore=0; bus_fe=0; bus_ne=0;
            __asm volatile("cpsie i");
            bus_ovf=0; core.bus_clear=false;
        }
        core.health.bus_errors=bus_errors; core.health.bus_tx_on=pa14_tx;
        core.health.bus_ore=bus_ore; core.health.bus_fe=bus_fe;
        core.health.bus_ne=bus_ne; core.health.bus_ovf=bus_ovf;
        unsigned end=slow ? rx_at : RX_SIZE-DMA(0x5C);
        while(rx_at!=end%RX_SIZE) { core_byte(&core,rx[rx_at]); rx_at=(rx_at+1)%RX_SIZE; }
        if(!slow) {
            bus_idle=false;                      /* It only ends the wait below at the end of a burst. */
            /* The flag before the count: a wrap in between then looks like the ordinary one it is. */
            bool wrapped=DMA(0)&0x2000u;
            uint16_t bus_end=(uint16_t)((BUS_RING-DMA(0x48))&(BUS_RING-1));
            if(wrapped && bus_end>=bus_out) {
                /* Old and new bytes are mixed by now, so start again from the newest. */
                DMA(4)=0x2000u;
                if(bus_ovf<UINT16_MAX) ++bus_ovf;
                bus_out=bus_end;
                core_bus_reset(&core);
            }
            if(!core.out.sleep && core.power==PWR_RUN) {
                while(bus_out!=bus_end) {
                    core_bus(&core,bus[bus_out]);
                    bus_out=(uint16_t)((bus_out+1)&(BUS_RING-1));
                    if(!bus_out) DMA(4)=0x2000u;
                }
            } else {
                bus_out=bus_end;
                DMA(4)=0x2000u;
                core_bus_reset(&core);
            }
        }
        if(core.out.bootloader) { if(core.dirty && !core.low) (void)store_save(&core.set); enter_bootloader(); }
        if(done!=ticks) {
            ++done;
            /* Not yet in the log. A low supply or a power cut only postpones it. */
            if(done==IMPORT_SAVE_MS && storage==STORE_IMPORTED) core.dirty=true;
            sample(&in); core_tick(&core,&in); apply(&core.out);
            IWDG(0)=0xAAAA;
            if(core.out.save) {
                StoreStatus saved=store_save(&core.set);
                /* The report keeps saying where this start's settings came from. */
                if(saved!=STORE_OK || core.health.storage!=STORE_IMPORTED) core.health.storage=(uint8_t)saved;
            }
            if(!(done&1023)) core.health.stack_free=stack_free();
            if(done==HEALTHY_MS) { retained.streak=0; retained_seal(); }
            /* Not on the tick that wakes the core: full speed returns only on the next pass,
             * and a hand-over needs it. */
            unsigned verdict=trial_tick(&trial,core.acc && !core.low && !slow,core.power==PWR_RUN,
                                        core.tx_head==core.tx_tail && host<0,core.heard);
            core.heard=0;
            if(verdict&TRIAL_PROMPT) core_prompt(&core);
            core.steady=trial.state==TRIAL_RETRY;
            trial_report(&trial,core.trial);
            if(verdict&TRIAL_HANDOVER) {
                /* The bootloader needs the host powered, also if a power cycle was under way. */
                pin(B,14,PIN_HIGH); pin(B,3,PIN_HIGH);
                if(core.dirty && !core.low) (void)store_save(&core.set);
                enter_bootloader();
            }
        }
        if(host<0) host=core_host_tx(&core);
        if(host>=0 && UART1(0)&0x80) { UART1(4)=(uint32_t)host; host=-1; }
        for(;;) {
            uint16_t next=(uint16_t)((bus_tx_in+1)&(BUS_TX_RING-1));
            if(next==bus_tx_out) break;
            int b=core_bus_tx(&core);
            if(b<0) break;
            bus_tx[bus_tx_in]=(uint8_t)b;
            bus_tx_in=next;
        }
        if(bus_tx_out!=bus_tx_in && !slow) {
            /* Until then the bytes go nowhere, as with the original. */
            if(trial.state==TRIAL_PASSED || core.now>=PROBE_MS) bus_tx_pin_enable();
            __asm volatile("cpsid i");
            if(bus_tx_out!=bus_tx_in) {
                if(UART2(0)&0x80u) {
                    UART2(4)=bus_tx[bus_tx_out];
                    bus_tx_out=(uint16_t)((bus_tx_out+1)&(BUS_TX_RING-1));
                }
                if(bus_tx_out!=bus_tx_in) UART2(0xC)|=0x80u;
            }
            __asm volatile("cpsie i");
        }
        bool can_sleep=host<0 && bus_tx_in==bus_tx_out && done==ticks && core.tx_head==core.tx_tail && core.bus_head==core.bus_tail &&
            (slow || (rx_at==((RX_SIZE-DMA(0x5C))&(RX_SIZE-1)) && bus_out==((BUS_RING-DMA(0x48))&(BUS_RING-1)) && !bus_idle));
        if(can_sleep) {
            __asm volatile("cpsid i");
            if(done==ticks && !bus_idle && bus_tx_in==bus_tx_out) __asm volatile("wfi");
            __asm volatile("cpsie i");
        }
    }
}
