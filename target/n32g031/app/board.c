/* N32G031 board layer. Pins and register values come from the public device header
 * and from watching the original firmware's pins in the machine model. Nothing here
 * has been checked on a physical board. */
#include "board_l7870.h"
#include "core.h"
#include "power_mgr.h"
#include "image.h"
#include "import.h"
#include "preset.h"
#include "store.h"
#include "trial.h"
#include <stddef.h>

enum { RX_SIZE=512, BUS_RING=512, CRASH_LIMIT=8, HEALTHY_MS=30000, CHANNEL_COUNT=10, CHECK_TRIES=3, CHECK_PAUSE=48000 };
/* The debug probe keeps PA14 this long, unless the image has already proven its host link. */
enum { PROBE_MS=10000 };
/* By now a low supply has been noticed, so imported settings can be saved safely. */
enum { IMPORT_SAVE_MS=1000, MAX_BEEP_WAIT_MS=500 };
static const uint32_t boot_flag=0x08001E00u, bootloader=0x08000000u, application=0x08002000u;

/* Kept in RAM across resets, above the stack and outside the bootloader's use of RAM. */
typedef struct {
    uint32_t magic, fault_pc, fault_lr, fault_sp;
    uint16_t boots, faults, streak, running, fault_ipsr, check;
} Retained;
_Static_assert(sizeof(Retained)<=32,"Retained must fit the KEEP region");
/* Volatile, because the compiler would otherwise assume that it starts as zero. */
static volatile Retained retained __attribute__((section(".noinit")));
extern uint32_t _ebss[], _stack[];
extern const char image_version[];

/* Single board state block: 8-bit (0..31), 16-bit (..62), 32-bit (..124) for 2-byte Thumb-1 offsets. */
static struct {
    volatile bool bus_idle, host_idle, bus_err_rearm;
    volatile uint8_t bus_wake_edges, host_edges, wave_step;
    volatile bool wave_active, wave_beep;
    bool slow, pa14_tx;
    uint8_t reset_flags, bus_uart_mode, scan_time, scan_phase;
    volatile uint16_t bus_errors, bus_ore, bus_fe, bus_ne;
    uint16_t bus_out, bus_ovf, bus_dma_hwm;
    volatile uint32_t ticks, bus_dma_wraps, bus_wake_first, wave_word;
    uint32_t bus_consumed, flash_writes, baud;
} brd;
static volatile uint32_t adc[CHANNEL_COUNT];
/* The receive buffers of both ports. image_valid makes its table here before uart_setup starts them. */
uint32_t image_scratch[256];
_Static_assert(RX_SIZE+BUS_RING==sizeof image_scratch,"The receive buffers must fill the scratch space");
static volatile uint8_t *const rx=(volatile uint8_t *)image_scratch;
static volatile uint8_t *const bus=(volatile uint8_t *)image_scratch+RX_SIZE;
static Core core;

__attribute__((noinline)) static void pin(unsigned port, unsigned number, Pin level) {
    unsigned at=number*2;
    if(level!=PIN_RELEASED) GPIO(port,0x18)=1u<<(level==PIN_HIGH ? number : number+16);
    uint32_t mode=(GPIO(port,0)&~(3u<<at))|((uint32_t)(level==PIN_RELEASED ? MODE_IN : MODE_OUT)<<at);
    if(GPIO(port,0)!=mode) GPIO(port,0)=mode;
}
/* Preload both gain bits in one set/reset write, then change their modes together.
 * The core releases both on sleep. Never drive a partial gain code. */
static void gain_pins(Pin lo, Pin hi) {
    uint32_t mode=GPIO(F,0)&~15u;
    if(lo!=PIN_RELEASED && hi!=PIN_RELEASED) {
        uint32_t gain=(lo==PIN_HIGH ? 1u : 0u)|(hi==PIN_HIGH ? 2u : 0u);
        GPIO(F,0x18)=gain|((gain^3u)<<16);
        mode|=MODE_OUT|(MODE_OUT<<2);
    }
    if(GPIO(F,0)!=mode) GPIO(F,0)=mode;
}
static void analog(unsigned port, unsigned number) { GPIO(port,0)|=3u<<number*2; }

/* -- Interrupts ------------------------------------------------------- */
void tick_handler(void) { ++brd.ticks; }
void exti_handler(void) {
    uint32_t pend=EXTI(0x14);
    if(pend&(1u<<10)) {
        EXTI(0x14)=1u<<10;
        if(!(GPIO(A,0x10)&(1u<<10)) && brd.host_edges<7) ++brd.host_edges;
    }
    if(pend&(1u<<15)) {
        EXTI(0x14)=1u<<15;
        uint32_t now=brd.ticks;
        if(!brd.bus_wake_edges || (uint32_t)(now-brd.bus_wake_first)>50u) {
            brd.bus_wake_first=now;
            brd.bus_wake_edges=1;
        } else if(brd.bus_wake_edges<255u) {
            ++brd.bus_wake_edges;
        }
    }
}
void dma_bus_handler(void) {
    uint32_t sts=DMA(0)&0x6000u;
    if(sts) DMA(4)=sts;
    if(sts&0x2000u) ++brd.bus_dma_wraps;
}
void host_handler(void) {
    uint32_t sr=UART1(0);
    if(sr&0x10u) {
        brd.host_idle=true;
        if(!(sr&0x20u)) (void)UART1(4);
    }
}
void bus_handler(void) {
    uint32_t sr=UART2(0);
    if((sr&0x08u) && brd.bus_ore<UINT16_MAX) ++brd.bus_ore;
    if((sr&0x02u) && brd.bus_fe<UINT16_MAX) ++brd.bus_fe;
    if((sr&0x04u) && brd.bus_ne<UINT16_MAX) ++brd.bus_ne;
    if((sr&0x0Eu) && brd.bus_errors<UINT16_MAX) ++brd.bus_errors;
    if(sr&0x10u) brd.bus_idle=true;
    /* With DMARXEN=1, reading USART_DAT when RXDNE=0 clears IDLEF/OREF/NEF/FEF without
     * stealing a pending byte from DMA. If RXDNE=1 while an error flag is set, temporarily
     * mask ERRIEN so NVIC cannot interrupt-storm before DMA drains USART_DAT; board_main
     * re-arms ERRIEN once RXDNE clears. */
    if(sr&0x1Eu) {
        if(!(sr&0x20u)) (void)UART2(4);
        else if(sr&0x0Eu) { UART2(0x14)&=~1u; brd.bus_err_rearm=true; }
    }
    if((sr&0x80u) && (UART2(0xC)&0x80u)) {
        int b=brd.pa14_tx ? core_bus_tx(&core) : -1;
        if(b>=0) UART2(4)=(uint32_t)b;
        else UART2(0xC)&=~0x80u;
    }
}
/* Infrared marks are driven low without a carrier. The buzzer toggles at 2 kHz. */
void wave_handler(void) {
    TIM6(0x10)=0;
    if(brd.wave_active) {
        uint8_t step=brd.wave_step++;
        uint32_t length;
        if(step==0) length=9000;
        else if(step==1) length=4500;
        else if(step>=67) { GPIO(A,0x18)=1u<<11; brd.wave_active=false; length=250; }
        else length=step&1 && brd.wave_word>>((step-3)/2)&1 ? 1690 : 560;
        if(step<67) GPIO(A,0x18)=1u<<(step&1 ? 11 : 27);
        TIM6(0x2C)=length;
    } else if(brd.wave_beep) {
        TIM6(0x2C)=250;
        GPIO(A,0x18)=1u<<(GPIO(A,0x14)>>12&1 ? 28 : 12);
    } else { TIM6(0)=0; GPIO(A,0x18)=1u<<28; }
}

static void stop_wave(void) {
    brd.wave_beep=false; brd.wave_active=false;
    TIM6(0)=0; TIM6(0x10)=0; GPIO(A,0x18)=1u<<28;
}

/* -- Reset evidence --------------------------------------------------- */
static uint16_t retained_check(void) {
    uint32_t mix=(retained.boots+3u*retained.faults+7u*retained.streak+15u*retained.running)
        ^(retained.fault_pc>>16)^retained.fault_pc^(retained.fault_lr>>16)^retained.fault_lr
        ^(retained.fault_sp>>16)^retained.fault_sp^retained.fault_ipsr;
    return (uint16_t)~mix;
}
static void retained_seal(void) { retained.magic=0x4F465954u; retained.check=retained_check(); }
static _Noreturn void reboot(void) { SCB_AIRCR=0x05FA0004u; for(;;) {} }
static bool retained_valid(void) { return retained.magic==0x4F465954u && retained.check==retained_check(); }
static void retained_clear(void) {
    retained.boots=0; retained.faults=0; retained.streak=0; retained.running=0; retained.fault_ipsr=0;
    retained.fault_pc=0; retained.fault_lr=0; retained.fault_sp=0;
}
/* Can run before start-up has checked the record: the bootloader hands over with its tick running. */
static void count_fault(void) {
    if(!retained_valid()) retained_clear();
    retained.faults=(uint16_t)(retained.faults+1); retained.streak=(uint16_t)(retained.streak+1); retained.running=0; retained_seal();
}
void fault_capture(uint32_t lr, uint32_t pc, uint32_t ipsr, uint32_t sp) {
    count_fault();
    retained.fault_ipsr=(uint16_t)ipsr; retained.fault_sp=sp; retained_seal();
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
/* Far longer than a page erase (about 40 ms), so that only a stuck controller runs out. */
static bool flash_idle(void) {
    for(uint32_t n=0;n<4000000u;++n) if(!(FLASHC(0xC)&1)) return true;
    return false;
}
static bool flash_wait(void) {
    bool ok=flash_idle() && !(FLASHC(0xC)&0x14);
    FLASHC(0xC)=0x34;
    return ok;
}
static void flash_unlock(void) {
    ++brd.flash_writes;
    IWDG(0)=0xAAAA;
    (void)flash_idle();
    FLASHC(0xC)=0x34;
    FLASHC(4)=0x45670123u; FLASHC(4)=0xCDEF89ABu;
}
static bool pvd_low(void) { return (PWR(4)&4u)!=0; }
static void pvd_setup(void) {
    /* Enable N32G031 PVD at ~2.7 V (PLS=101, PVDEN=1) to gate flash writes before VDD brownout. */
    PWR(0)=(PWR(0)&~0xE0u)|0xB0u;
}
bool flash_erase(uint32_t address) {
    if(pvd_low()) return false;
    flash_unlock();
    FLASHC(0x10)=2; FLASHC(0x14)=address; FLASHC(0x10)=0x42;
    bool ok=flash_wait();
    FLASHC(0x10)=0;
    FLASHC(0x10)=0x80;
    return ok;
}
bool flash_program(uint32_t address, uint32_t value) {
    if(pvd_low()) return false;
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
/* Only after pins_setup. Integrity and crash recovery must not drive application pins.
 * Do not take PA13 from a probe, wait for a tick or rely on UART availability. */
static _Noreturn void handover(bool save_pending, bool restore_host) {
    pin(B,6,PIN_LOW);
    if(core.out.mute!=PIN_RELEASED) pin(A,13,PIN_HIGH);
    stop_wave();
    pin(B,13,PIN_LOW);
    if(restore_host) { pin(B,14,PIN_HIGH); pin(B,3,PIN_HIGH); }
    if((core.dirty || save_pending) && core_can_save(&core)) (void)store_save(&core.set);
    enter_bootloader();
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
    RCC(0x14)|=0x1001; RCC(0x18)|=0x609D; RCC(0x1C)|=0x10020012u;
}
static void tick_setup(uint32_t cycles) { SYSTICK(0)=0; SYSTICK(4)=cycles-1; SYSTICK(8)=0; SYSTICK(0)=7; }
__attribute__((noinline)) static void pins_setup(void) {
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
static uint32_t uart2_ctrl1(uint8_t mode) {
    return mode==CAN_UART_8E1 ? 0x341Cu : mode==CAN_UART_8O1 ? 0x361Cu : 0x201Cu;
}
static uint32_t uart2_ctrl2(uint8_t mode) {
    return mode==CAN_UART_8N2 ? 0x2000u : 0u;
}
static void uart2_rx_dma_setup(void) {
    /* DMA CH4 circular RX for USART2 (CHSEL=4) with HTXIE+TXCIE monotonic wrap tracking. */
    DMA(0x44)=0; DMA(0x48)=0; DMA(0x4C)=0; DMA(0x50)=0; DMA(4)=0x0000F000u;
    DMA(0x44)=0x30A6;
    DMA(0x48)=BUS_RING; DMA(0x4C)=0x40004404u; DMA(0x50)=(uint32_t)bus; DMA(0x54)=4;
    DMA(0x44)=0x30A7;
}
static void uart2_configure(uint32_t target_baud, uint8_t mode) {
    uint32_t b=target_baud ? target_baud : 38400u;
    DMA(0x44)=0;
    UART2(0xC)=0;
    RCC(0x10)=0x20000u; RCC(0x10)=0;
    brd.bus_dma_wraps=0; brd.bus_consumed=0; brd.bus_out=0; brd.bus_idle=false; brd.bus_err_rearm=false;
    uart2_rx_dma_setup();
    UART2(0x10)=uart2_ctrl2(mode);
    UART2(0x14)=0x41u;                           /* DMARXEN | ERRIEN. */
    UART2(8)=(48000000u+b/2)/b;
    UART2(0xC)=uart2_ctrl1(mode);                /* UEN | IDLEIEN | TXEN | RXEN (+ parity). */
    brd.baud=b; brd.bus_uart_mode=mode;
}
static void uart_setup(uint32_t target_baud) {
    /* Reset both UARTs and disable DMA CH4/CH5 before reconfiguring; DMA_MADDR/TXNUM are read-only while CHEN=1. */
    DMA(0x44)=0; DMA(0x48)=0; DMA(0x4C)=0; DMA(0x50)=0;
    DMA(0x58)=0; DMA(0x5C)=0; DMA(0x60)=0; DMA(0x64)=0; DMA(4)=0x000FF000u;
    RCC(0xC)=0x4000u; RCC(0xC)=0;
    DMA(0x58)=0x30A0;
    DMA(0x5C)=RX_SIZE; DMA(0x60)=0x40013804; DMA(0x64)=(uint32_t)rx; DMA(0x68)=2;
    UART1(0x10)=0; UART1(0xC)=0x0C; UART1(0x14)=0;
    UART1(8)=0x1A1;                              /* 115200. */
    UART1(0x14)=0x40;
    DMA(0x58)=0x30A1;
    UART1(0xC)=0x201C;                           /* Enable IDLEIEN for low-latency WFI wakeup. */
    brd.host_idle=false;
    uart2_configure(target_baud,FEATURE_CAN ? core.set.can_cfg.uart_mode : 0);
}

static uint32_t sleep_adc_at, host_sample_at;
enum { HOST_ARM_SAMPLES=48, HOST_ADC_FAILED=255 };
static uint8_t host_low_samples;

/* Asleep: internal 8 MHz clock, converter and serial ports off.
 * The tick keeps running, and the core halts between ticks. */
__attribute__((noinline)) static void slow_down(void) {
    stop_wave();
    analog(A,6); analog(B,1); analog(A,7); analog(B,0);
    brd.scan_time=0; brd.scan_phase=0;
    brd.bus_out=0; brd.bus_dma_wraps=0; brd.bus_consumed=0; brd.bus_idle=false; brd.host_idle=false;
    brd.bus_wake_edges=0;
    sleep_adc_at=host_sample_at=core.now;
    host_low_samples=brd.host_edges=0;
    core_bus_reset(&core);
    ADC(8)=0; DMA(8)=0; DMA(0x44)=0; DMA(0x58)=0; UART1(0xC)=0; UART2(0xC)=0;
    TIM3(0)=0; TIM8(0)=0;
    if(core.out.bus_wake_exti) {
        /* Route PA15 to EXTI15 falling edge for opt-in Wake-on-CAN activity. */
        AFIO(0x14)&=~(0xFu<<12);
        EXTI(0xC)|=1u<<15;
        EXTI(0x14)=1u<<15;
        EXTI(0)|=1u<<15;
    } else {
        EXTI(0)&=~(1u<<15);
    }
    RCC(4)&=~7u; if(!ready_bits(&RCC(4),0xC008u,0)) reboot();
    RCC(0)&=~(1u<<24); if(!ready_bits(&RCC(0),1u<<25,0)) reboot();
    FLASHC(0)=0x10;                              /* No wait states. */
    RCC(0x14)&=~0x1000u; RCC(0x18)&=~0x6000u; RCC(0x1C)&=~0x00020012u;
    tick_setup(8000);
}
static void speed_up(void) {
    EXTI(0)&=~((1u<<15)|(1u<<10)); EXTI(0x14)=(1u<<15)|(1u<<10);
    GPIO(A,0)=(GPIO(A,0)&~(3u<<20))|(uint32_t)MODE_AF<<20;
    brd.bus_wake_edges=0;
    clock_setup();
    pwm_setup(0x40000400u,false); pwm_setup(0x40013400u,true);
    adc_setup(); uart_setup(core.out.baud);
    tick_setup(48000);
}

/* -- Main loop -------------------------------------------------------- */
static uint8_t byte_of(unsigned channel) { return (uint8_t)(adc[channel]>>4); }
/* The six steering inputs form two resistor networks, measured in three 5 ms phases. */
static void steering_scan(Inputs *in) {
    if(++brd.scan_time<5) return;
    brd.scan_time=0;
    if(brd.scan_phase==0) {
        in->steering[0]=byte_of(6); in->steering[1]=byte_of(9);
        pin(A,6,PIN_HIGH); pin(B,1,PIN_HIGH);
    } else if(brd.scan_phase==1) {
        in->steering[2]=byte_of(7); in->steering[3]=byte_of(8);
        analog(A,6); analog(B,1); pin(A,7,PIN_HIGH); pin(B,0,PIN_HIGH);
    } else {
        in->steering[4]=byte_of(6); in->steering[5]=byte_of(9);
        analog(A,7); analog(B,0);
    }
    if(++brd.scan_phase>=3) brd.scan_phase=0;
}
/* Single-shot supply or PA3 sample without waking Android. */
static bool sleep_adc_sample(unsigned channel, uint8_t *out) {
    RCC(0x14)|=0x1000u;
    (void)RCC(0x14);                             /* Ensure ADC clock enable settles before register access. */
    ADC(8)=0; ADC(4)=0; ADC(0x30)=0; ADC(0x14)=7u<<(4*channel); ADC(0x38)=channel;
    ADC(0)=0;                                    /* Clear any stale ENDC flag before starting. */
    ADC(8)=0x000E0001u;                          /* EXTRSEL=111 (SWSTRRCH software trigger) | ON. */
    bool ok=false;
    if(ready_bits(&ADC(0x54),0x20u,0x20u)) {
        ADC(8)=0x005E0001u;                      /* SWSTRRCH | EXTRTRIG | EXTRSEL=111 | ON. */
        if(ready_bits(&ADC(0),2u,2u)) {
            *out=(uint8_t)((ADC(0x50)>>4)&0xFFu);
            ok=true;
        }
    }
    ADC(8)=0;
    RCC(0x14)&=~0x1000u;
    return ok;
}
/* Stock waits for about 4.8 s below 114 on PA3 before listening on PA10.
 * Once armed, edges accumulate until a wake or the loss of host supply. */
static bool host_activity(void) {
    if(core.power!=PWR_SLEEP || !(core.set.mask&0x40)) {
        if(host_low_samples==HOST_ARM_SAMPLES) EXTI(0)&=~(1u<<10);
        host_low_samples=0;
        return false;
    }
    if(host_low_samples<HOST_ARM_SAMPLES && core.now-host_sample_at>=100) {
        uint8_t level;
        host_sample_at=core.now;
        /* A dead converter must not consume the next tick budget in retries. */
        if(!sleep_adc_sample(3,&level)) host_low_samples=HOST_ADC_FAILED;
        else if(level>=114) host_low_samples=0;
        else if(++host_low_samples==HOST_ARM_SAMPLES) {
            pin(A,10,PIN_RELEASED);
            AFIO(0x10)&=~(0xFu<<8);
            EXTI(0xC)|=1u<<10;
            EXTI(0x14)=1u<<10;
            EXTI(0)|=1u<<10;
        }
    }
    if(brd.host_edges<7) return false;
    brd.host_edges=0;
    return true;
}
static void sample(Inputs *in) {
    uint32_t b=GPIO(B,0x10);
    in->illumination=!(b>>11&1);
    in->indicators=(uint8_t)(~GPIO(F,0x10)>>6&3u);
    in->acc=!(b>>12&1); in->reverse=!(b>>2&1); in->handbrake=b>>10&1;
    /* A burst asks once. If the core refuses it, only new traffic may ask again. */
    in->host_wake=brd.slow && host_activity();
    in->bus_wake=brd.slow && brd.bus_wake_edges>=3;
    if(in->bus_wake) brd.bus_wake_edges=0;
    in->supply_sampled=in->supply_failed=false;
    if(brd.slow) {
        if(core.power==PWR_SLEEP && core.out.sleep_adc_s &&
           (uint32_t)(core.now-sleep_adc_at)>=(uint32_t)core.out.sleep_adc_s*1000u) {
            sleep_adc_at=core.now;
            in->supply_sampled=sleep_adc_sample(1,&in->supply);
            in->supply_failed=!in->supply_sampled;
        }
        return;
    }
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
    if(brd.pa14_tx) return;
    if(!brd.slow && (UART2(0xC)&0x2000u)) {
        /* At 1200 baud a single byte takes 8.33 ms; use ticks so low bauds never glitch mid-byte. */
        uint32_t start=brd.ticks;
        while(!(UART2(0)&0x40u) && (uint32_t)(brd.ticks-start)<15u) {}
    }
    GPIO(A,0x24)=0x11000440u;                    /* Switch PA14 from SWCLK (AF0) to USART2_TX (AF1). */
    GPIO(A,0xC)=(GPIO(A,0xC)&~(3u<<28))|(1u<<28);
    GPIO(A,8)|=1u<<14;
    brd.pa14_tx=true;
}
__attribute__((noinline)) static void apply(Outputs *out) {
    static const struct { uint8_t port, num, off; } map[]={
        {B,14,offsetof(Outputs,supply)}, {B,3,offsetof(Outputs,host_power)}, {B,15,offsetof(Outputs,power_key)},
        {A,8,offsetof(Outputs,camera)}, {B,6,offsetof(Outputs,unmute)}, {C,13,offsetof(Outputs,panel)},
        {C,14,offsetof(Outputs,acc_out)}, {C,15,offsetof(Outputs,fan)},
        {B,13,offsetof(Outputs,amp)}, {B,7,offsetof(Outputs,antenna)}
    };
    static bool asleep, quiet;
    for(unsigned i=0;i<sizeof map/sizeof *map;++i)
        pin(map[i].port,map[i].num,*(const Pin *)((const uint8_t *)out+map[i].off));
    gain_pins(out->gain0,out->gain1);
    if(out->mute!=PIN_RELEASED) {
        pin(A,13,out->mute);
        bus_tx_pin_enable();
    }
    if(asleep!=out->sleep) {
        asleep=out->sleep;
        Pin spare=asleep ? PIN_RELEASED : PIN_LOW;
        pin(A,11,spare); pin(A,12,spare);
    }
    /* With the host unpowered, PA9 rests low so it cannot back-power the SoC. For the CAN-box,
     * float PA14/PA15 (Hi-Z, no pull) by default so B+-powered boxes are not held in UART BREAK
     * and unpowered boxes are not back-powered; CAN_FLAG_PA14_LOW_SLEEP opts into active low. */
    bool dark=asleep && out->supply==PIN_LOW;
    if(quiet!=dark) {
        quiet=dark;
        if(dark) {
            pin(A,9,PIN_LOW);
            if(brd.pa14_tx) {
                GPIO(A,0xC)&=~(3u<<28);
                pin(A,14,out->bus_pa14_low_sleep ? PIN_LOW : PIN_RELEASED);
            }
            GPIO(A,0xC)&=~(3u<<30);
        } else {
            GPIO(A,0)=(GPIO(A,0)&~(3u<<18))|(uint32_t)MODE_AF<<18;
            GPIO(A,0xC)=(GPIO(A,0xC)&~(3u<<30))|(1u<<30);
            if(brd.pa14_tx) {
                GPIO(A,0xC)=(GPIO(A,0xC)&~(3u<<28))|(1u<<28);
                GPIO(A,0)=(GPIO(A,0)&~(3u<<28))|(uint32_t)MODE_AF<<28;
            }
        }
    }
    if(!brd.slow) {
        if(out->sleep) {
            /* No light and no leakage through the drivers while everything is off. */
            TIM3(0x34)=0; TIM3(0x38)=0; TIM8(0x34)=0; TIM8(0x38)=0;
        } else {
            /* Exact for 0..100: avoids software division on Cortex-M0 every 1 ms tick. */
            TIM3(0x34)=duty_of(((uint32_t)out->backlight*166112u)>>16);  /* Each time: speed_up() resets it. */
            TIM3(0x38)=duty_of(out->color[0]); TIM8(0x34)=duty_of(out->color[1]); TIM8(0x38)=duty_of(out->color[2]);
        }
    }
    bool drained=!brd.slow && core_baud_due(&core) && !(UART2(0xC)&0x80u) && (UART2(0)&0x40u);
    if(drained && brd.baud==out->baud && brd.bus_uart_mode==out->bus_uart_mode) core_baud_applied(&core);
    if(drained && (brd.baud!=out->baud || brd.bus_uart_mode!=out->bus_uart_mode)) {
        /* Drain already-received bytes at the old speed and flush complete frames before switching. */
        uint16_t bus_end=(uint16_t)((BUS_RING-DMA(0x48))&(BUS_RING-1));
        while(brd.bus_out!=bus_end) {
            core_bus(&core,bus[brd.bus_out]);
            brd.bus_out=(uint16_t)((brd.bus_out+1)&(BUS_RING-1));
        }
        core_bus_flush(&core);
        __asm volatile("cpsid i");
        core_bus_reset(&core);
        uart2_configure(out->baud,out->bus_uart_mode);
        __asm volatile("cpsie i");
        core_baud_applied(&core);
    }
    /* The line rests low until its first use, so raise it to give the first mark an edge. */
    if(out->sleep || brd.slow) return;
    if(out->infrared && !brd.wave_active) {
        /* IR owns TIM6. Silence the buzzer even if preempted in its high half-cycle.
         * A beep resumes only for time left on the core's original deadline. */
        brd.wave_beep=false;
        GPIO(A,0x18)=(1u<<11)|(1u<<28);
        brd.wave_word=out->infrared; brd.wave_step=0; brd.wave_active=true; out->infrared=0;
    }
    brd.wave_beep=out->beep;
    if(!brd.wave_beep) GPIO(A,0x18)=1u<<28;
    if((brd.wave_active || brd.wave_beep) && !(TIM6(0)&1)) {
        TIM6(0x28)=47; TIM6(0x2C)=250; TIM6(0x24)=0; TIM6(0x14)=1; TIM6(0x10)=0; TIM6(0xC)=1; TIM6(0)=1;
    }
}
static uint16_t stack_free(void) {
    uint32_t words=0;
    while(_ebss+words<_stack && _ebss[words]==0x5AFE5AFEu) ++words;
    return (uint16_t)(words*4);
}
__attribute__((noinline)) static uint8_t reset_evidence(void) {
    uint32_t flags=RCC(0x24);
    brd.reset_flags=(uint8_t)flags;
    RCC(0x24)|=1;
    /* 1 power, 2 watchdog, 3 software, 4 unknown. The bootloader may have cleared the flags. */
    uint8_t cause=flags&0x10 ? 1 : flags&0x40 ? 2 : flags&0x20 ? 3 : 4;
    if(!retained_valid()) retained_clear();
    retained.boots=(uint16_t)(retained.boots+1); retained_seal();
    /* SRAM may survive a power reset. Only a clear power-on indication breaks a
     * crash streak. A watchdog flag wins if the hardware latched both flags. */
    if(flags&0x40) cause=2;
    if(cause==1) retained.streak=0;
    else if(retained.running) count_fault();
    retained.running=1;
    retained_seal();
    return cause;
}
/* Loaded in place: the import needs most of the stack for itself. */
static uint8_t load_settings(void) {
    uint8_t storage=(uint8_t)store_load(&core.set);
    /* Once, while there is no record of its own: take over the original's settings. */
    if(storage==STORE_EMPTY && store_blank() && import_stock(&core.set)) storage=STORE_IMPORTED;
    if(storage!=STORE_OK && storage!=STORE_IMPORTED) settings_default(&core.set);
    return storage;
}
static uint8_t init_core_settings(void) {
    uint8_t storage=load_settings();
    PresetResult preset=preset_apply(&core.set);
    if(preset==PRESET_REFUSED) storage=load_settings();
    /* After FAILED they are in force but are not saved over records that might still be of use. */
    if(preset==PRESET_APPLIED && storage!=STORE_FAILED) storage=STORE_PRESET;
    core_init(&core,&core.set,image_version);
    return storage;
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
    pvd_setup();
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
    uint8_t storage=init_core_settings();
    uint32_t init_baud=(uint32_t)core.set.baud[0]<<16|(uint32_t)core.set.baud[1]<<8|core.set.baud[2];
    uart_setup(init_baud);
    Health *h=&core.health;
    *h=(Health){.reset_cause=cause, .storage=storage, .boots=retained.boots, .faults=retained.faults, .stack_free=stack_free(),
        .fault_pc=retained.fault_pc, .fault_lr=retained.fault_lr, .fault_sp=retained.fault_sp,
        .fault_ipsr=(uint8_t)retained.fault_ipsr, .reset_flags=brd.reset_flags, .image_id=image_id()};
    static Trial trial;
    trial_init(&trial,image_id());
    REG(0xE000ED20u)=0xC0000000u;                /* SysTick lowest (3); TIM6 (2); USART2 highest (0). */
    REG(0xE000E410u)&=~0x0000FF00u;
    REG(0xE000E414u)=(REG(0xE000E414u)&~0x000000FFu)|0x00000080u;
    NVIC_ENABLE=1u<<8|1u<<10|1u<<16|1u<<17|1u<<20;
    Inputs in={.supply=0xFF, .panel={0xFF,0xFF}};
    uint32_t done=brd.ticks;
    core.now=done; unsigned rx_at=0; int host=-1;
    bool save_pending=false;
    uint32_t save_since=0;
    for(;;) {
        bool idle=host<0 && !(UART2(0xC)&0x80u) && core.tx_head==core.tx_tail && core.bus_head==core.bus_tail;
        if(core.out.sleep!=brd.slow && (brd.slow || (idle && UART1(0)&0x40 && UART2(0)&0x40))) {
            brd.slow=!brd.slow;
            if(brd.slow) slow_down(); else { speed_up(); rx_at=0; }
        }
        if(core.bus_clear) {
            __asm volatile("cpsid i");
            brd.bus_errors=0; brd.bus_ore=0; brd.bus_fe=0; brd.bus_ne=0; core.bus_sent=0;
            __asm volatile("cpsie i");
            brd.bus_ovf=0; brd.bus_dma_hwm=0; core.bus_clear=false;
        }
        if(!brd.slow) {
            h->bus_errors=brd.bus_errors; h->bus_tx_on=brd.pa14_tx;
            h->bus_ore=brd.bus_ore; h->bus_fe=brd.bus_fe;
            h->bus_ne=brd.bus_ne; h->bus_ovf=brd.bus_ovf;
            h->bus_dma_hwm=brd.bus_dma_hwm; h->bus_hw_baud=brd.baud;
            if(brd.bus_err_rearm && !(UART2(0)&0x20u)) {
                __asm volatile("cpsid i");
                if(!(UART2(0)&0x20u)) {
                    if(UART2(0)&0x1Eu) (void)UART2(4);
                    UART2(0x14)|=1u;
                    brd.bus_err_rearm=false;
                }
                __asm volatile("cpsie i");
            }
            __asm volatile("cpsid i");
            uint32_t sr=UART1(0);
            if((sr&0x08u) && h->uart_ore<UINT16_MAX) ++h->uart_ore;
            if((sr&0x02u) && h->uart_fe<UINT16_MAX) ++h->uart_fe;
            /* Atomic check-and-clear so bus_handler/wave_handler cannot widen the RXDNE race window. */
            if((sr&0x0Eu) && !(sr&0x20u)) (void)UART1(4);
            __asm volatile("cpsie i");
        }
        /* Sample count before TCIF so a wrap between the two reads cannot be missed. */
        unsigned end=brd.slow ? rx_at : (RX_SIZE-DMA(0x5C))%RX_SIZE;
        bool lapped=!brd.slow && (DMA(0)&0x20000u);
        if(lapped) {
            unsigned end2=(RX_SIZE-DMA(0x5C))%RX_SIZE;
            if(end2>=rx_at) {
                DMA(4)=0x20000u;
                if(h->uart_ovf<UINT16_MAX) ++h->uart_ovf;
                rx_at=end=end2;
                core_host_reset(&core);
            } else end=end2;
        }
        while(rx_at!=end) {
            core_byte(&core,rx[rx_at]); rx_at=(rx_at+1)%RX_SIZE;
            if(!rx_at) DMA(4)=0x20000u;
        }
        if(!brd.slow) {
            brd.bus_idle=false; brd.host_idle=false;     /* Only end WFI on a burst boundary. */
            /* Atomic snapshot of TXNUM before TCIF4 so a hardware wrap cannot underflow unread. */
            __asm volatile("cpsid i");
            uint16_t bus_end=(uint16_t)((BUS_RING-DMA(0x48))&(BUS_RING-1));
            uint32_t dsts=DMA(0);
            uint32_t wraps=brd.bus_dma_wraps;
            if(dsts&0x2000u) {
                DMA(4)=0x6000u;
                ++brd.bus_dma_wraps;
                wraps=brd.bus_dma_wraps;
                bus_end=(uint16_t)((BUS_RING-DMA(0x48))&(BUS_RING-1));
            }
            __asm volatile("cpsie i");
            uint32_t produced=wraps*(uint32_t)BUS_RING+(uint32_t)bus_end;
            uint32_t unread=produced-brd.bus_consumed;
            if(unread>BUS_RING) {
                brd.bus_dma_hwm=BUS_RING;
                if(brd.bus_ovf<UINT16_MAX) ++brd.bus_ovf;
                brd.bus_consumed=produced;
                brd.bus_out=bus_end;
                core_bus_reset(&core);
            } else {
                if(unread>brd.bus_dma_hwm) brd.bus_dma_hwm=(uint16_t)unread;
                if(!core.out.sleep && core.power>=PWR_RUN && core.power<=PWR_SUSPEND) {
                    for(unsigned n=0;n<64 && brd.bus_consumed!=produced;++n) {
                        core_bus(&core,bus[brd.bus_out]);
                        brd.bus_out=(uint16_t)((brd.bus_out+1)&(BUS_RING-1));
                        ++brd.bus_consumed;
                    }
                } else {
                    brd.bus_consumed=produced;
                    brd.bus_out=bus_end;
                    core_bus_reset(&core);
                }
            }
        }
        if(core.out.bootloader) handover(save_pending,false);
        if(done!=brd.ticks) {
            ++done;
            /* Not yet in the log. A low supply or a power cut only postpones it. */
            if(done==IMPORT_SAVE_MS && storage>=STORE_IMPORTED) core.dirty=true;
            sample(&in); core_tick(&core,&in);
            if(!brd.slow || !core.resting) apply(&core.out);
            IWDG(0)=0xAAAA;
            if(core.out.save && !save_pending) { save_pending=true; save_since=done; }
            if(!(done&1023)) h->stack_free=stack_free();
            if(done==HEALTHY_MS) { retained.streak=0; retained_seal(); }
            /* Not on the tick that wakes the core: full speed returns only on the next pass,
             * and a hand-over needs it. Never erase flash in claim() while IR/buzzer drives TIM6. */
            uint32_t writes=brd.flash_writes;
            if(!brd.wave_active) {
                if(!trial.claimed && brd.wave_beep && core.acc && !core.low && !brd.slow) {
                    core.out.beep=false; stop_wave();
                }
                unsigned verdict=trial_tick(&trial,core.acc && !core.low && !brd.slow,core.power==PWR_RUN,
                                            core.tx_head==core.tx_tail && host<0,core.heard);
                core.heard=0;
                if(verdict&TRIAL_PROMPT) core_prompt(&core);
                core.steady=trial.state==TRIAL_RETRY;
                trial_report(&trial,core.trial);
                if(verdict&TRIAL_HANDOVER) {
                    /* The bootloader needs the host powered, also if a power cycle was under way. */
                    handover(save_pending,true);
                }
            }
            if(core.confirm_request) {
                core.confirm_request=false;
                core_confirmed(&core,core.confirm_id==image_id() && !core.low && !brd.slow && trial_confirm(&trial));
                trial_report(&trial,core.trial);
            }
            /* A page erase stops the core for tens of milliseconds. It waits while an infrared
             * frame is being timed, and it does not share a tick with the trial's own writes. */
            /* Repeated beeps cannot hold a save indefinitely. At the limit or on
             * shutdown truncate the tone before flash can stretch a high pulse. */
            if(save_pending && !brd.wave_active && writes==brd.flash_writes && core_can_save(&core) &&
               (!brd.wave_beep || done-save_since>=MAX_BEEP_WAIT_MS || core.power!=PWR_RUN)) {
                if(brd.wave_beep) { core.out.beep=false; stop_wave(); }
                save_pending=false;
                StoreStatus saved=store_save(&core.set);
                core_saved(&core,saved==STORE_OK);
                /* The report keeps saying where this start's settings came from. */
                if(saved!=STORE_OK || h->storage<STORE_IMPORTED) h->storage=(uint8_t)saved;
            }
        }
        while(UART1(0)&0x80) {
            if(host<0) host=core_host_tx(&core);
            if(host<0) break;
            UART1(4)=(uint32_t)host; host=-1;
        }
        if(!brd.slow && core.bus_head!=core.bus_tail && (trial.state==TRIAL_PASSED || core.now>=PROBE_MS)) {
            bus_tx_pin_enable();
        }
        if(!brd.pa14_tx) {
            /* During the 10 s unconfirmed SWD window, do not claim discarded bytes as sent. */
            while(core_bus_tx(&core)>=0) core_bus_swd_dropped(&core);
        } else if(!brd.slow && core.bus_head!=core.bus_tail && !(core.baud_hold && core_baud_due(&core))) {
            __asm volatile("cpsid i");
            if(UART2(0)&0x80u) {
                int b=core_bus_tx(&core);
                if(b>=0) UART2(4)=(uint32_t)b;
            }
            if(core.bus_head!=core.bus_tail && !(core.baud_hold && core_baud_due(&core))) UART2(0xC)|=0x80u;
            __asm volatile("cpsie i");
        }
        bool bus_idle_tx=brd.slow || (!(UART2(0xC)&0x80u) && (core.bus_head==core.bus_tail || (core.baud_hold && core_baud_due(&core))));
        bool can_sleep=host<0 && bus_idle_tx && done==brd.ticks && core.tx_head==core.tx_tail &&
            (brd.slow || (rx_at==((RX_SIZE-DMA(0x5C))&(RX_SIZE-1)) && brd.bus_out==((BUS_RING-DMA(0x48))&(BUS_RING-1)) && !brd.bus_idle && !brd.host_idle));
        if(can_sleep) {
            __asm volatile("cpsid i");
            if(done==brd.ticks && !brd.bus_idle && !brd.host_idle && !(UART2(0xC)&0x80u)) __asm volatile("wfi");
            __asm volatile("cpsie i");
        }
    }
}
