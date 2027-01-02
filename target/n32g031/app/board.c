/* N32G031 board layer. Pins and register values come from the public device header
 * and from watching the original firmware's pins in the machine model. Nothing here
 * has been checked on a physical board. */
#include "board_l7870.h"
#include "call_policy.h"
#include "core.h"
#include "audio.h"
#include "power_mgr.h"
#include "image.h"
#include "import.h"
#include "preset.h"
#define FLASH_SHARED
#include "store.h"
#include "trial.h"
#include <stddef.h>

void *memset(void *, int, size_t);
extern void log_event(Core *c, uint8_t code, uint8_t arg);

/* Prevent GCC from re-materializing separate literal-pool addresses per MMIO register offset. */
static inline volatile uint32_t *mmio(uint32_t addr) {
    volatile uint32_t *p=(volatile uint32_t *)addr;
#if defined(__GNUC__) && !defined(__clang__)
    __asm__("" : "+l"(p));
#endif
    return p;
}
/* Hide a constant address, or the compiler builds one for each field. */
#define HIDE(p) __asm__("" : "+l"(p))
#define P(port, num) ((uint8_t)(((port)<<4)|(num)))
#define IRQ_DISABLE() __asm volatile("cpsid i" ::: "memory")
#define IRQ_ENABLE()  __asm volatile("cpsie i" ::: "memory")

enum { RX_SIZE=512, BUS_RING=512, CRASH_LIMIT=8, HEALTHY_MS=30000, CHANNEL_COUNT=10, CHECK_TRIES=3, CHECK_PAUSE=48000 };
/* The debug probe keeps PA14 this long, unless the image has already proven its host link. */
enum { PROBE_MS=10000 };
/* By now a low supply has been noticed, so imported settings can be saved safely. */
enum { IMPORT_SAVE_MS=1000, MAX_BEEP_WAIT_MS=500 };
/* Opt-in awake PA1 ADC/DMA freshness limit in ms; 0 = disabled until bench validation (AIP-016). */
#ifndef OPENFYT_ADC_FRESH_MS
#define OPENFYT_ADC_FRESH_MS 0
#endif
enum { RX_DRAIN_LIMIT=128, HOST_ARM_FAIL_MAX=3, HOST_ARM_RETRY_MS=1000 };
enum { SAVE_COOLDOWN_MS=250, MAX_SAVE_DEFER_MS=500 };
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
    bool wave_ack, bus_erase_gap;
    bool slow, pa14_tx, save_pending;
    uint8_t reset_flags, bus_uart_mode, scan_time, scan_phase, storage;
    uint8_t host_low_samples, host_arm_fail_streak;
    bool apply_valid, asleep, quiet;
    volatile uint16_t bus_errors, bus_ore, bus_fe, bus_ne;
    uint16_t bus_out, bus_ovf, bus_dma_hwm, rx_at, adc_scans, bus_cap;
    volatile uint32_t ticks, bus_dma_wraps, bus_wake_first, wave_word;
    uint32_t bus_consumed, flash_writes, baud, done, save_since, adc_scan_at, saved_at, sleep_adc_at, host_sample_at;
    int host;
} brd;
static volatile uint32_t adc[CHANNEL_COUNT];
static Trial trial;
/* The receive buffers of both ports. image_valid makes its table here before uart_setup starts them. */
uint32_t image_scratch[256];
_Static_assert(RX_SIZE+BUS_RING==sizeof image_scratch,"The receive buffers must fill the scratch space");
static volatile uint8_t *const rx=(volatile uint8_t *)image_scratch;
static volatile uint8_t *const bus=(volatile uint8_t *)image_scratch+RX_SIZE;
static Core core;
static Outputs apply_shadow;

__attribute__((noinline)) static void pin(uint8_t id, Pin level) {
    unsigned port=id>>4, number=id&15u, at=number*2;
    volatile uint32_t *g=mmio(0x40010800u+0x400u*port);
    if(level!=PIN_RELEASED) g[6]=1u<<(level==PIN_HIGH ? number : number+16);
    uint32_t cur=g[0], mode=(cur&~(3u<<at))|((uint32_t)(level==PIN_RELEASED ? MODE_IN : MODE_OUT)<<at);
    if(cur!=mode) g[0]=mode;
}
__attribute__((noinline)) static void gpioa_bits(unsigned reg, unsigned shift, uint32_t val) {
    volatile uint32_t *r=&GPIO(A,reg);
    *r=(*r&~(3u<<shift))|(val<<shift);
}
/* Preload both AVDD bits in one set/reset write, then change their modes together.
 * The core releases both on sleep. Never drive a partial step. */
static void avdd_pins(Pin lo, Pin hi) {
    volatile uint32_t *gf=mmio(0x40010800u+0x400u*F);
    uint32_t cur=gf[0], mode=cur&~15u;
    if(lo!=PIN_RELEASED && hi!=PIN_RELEASED) {
        uint32_t step=(lo==PIN_HIGH ? 1u : 0u)|(hi==PIN_HIGH ? 2u : 0u);
        gf[6]=step|((step^3u)<<16);
        mode|=MODE_OUT|(MODE_OUT<<2);
    }
    if(cur!=mode) gf[0]=mode;
}
static void analog(uint8_t id) { GPIO(id>>4,0)|=3u<<((id&15u)*2); }
/* The two pins that feed each steering network, and how they rest between its measurements. */
static const uint8_t steering_pins[2][2]={ {P(A,6),P(B,1)}, {P(A,7),P(B,0)} };
static void steering_rest(unsigned network) { for(unsigned i=0;i<2;++i) analog(steering_pins[network][i]); }
static void sat_inc_v16(volatile uint16_t *p) { uint16_t v=*p; if(v<UINT16_MAX) *p=(uint16_t)(v+1u); }

/* -- Interrupts ------------------------------------------------------- */
void tick_handler(void) { ++brd.ticks; }
void exti_handler(void) {
    volatile uint32_t *ep=&EXTI(0x14);
    uint32_t pend=*ep;
    if(pend&(1u<<10)) {
        *ep=1u<<10;
        uint8_t e=brd.host_edges;
        if(!(GPIO(A,0x10)&(1u<<10)) && e<7) brd.host_edges=(uint8_t)(e+1u);
    }
    if(pend&(1u<<15)) {
        *ep=1u<<15;
        uint32_t now=brd.ticks;
        uint8_t e=brd.bus_wake_edges;
        if(!e || (uint32_t)(now-brd.bus_wake_first)>50u) {
            brd.bus_wake_first=now;
            brd.bus_wake_edges=1;
        } else if(e<255u) {
            brd.bus_wake_edges=(uint8_t)(e+1u);
        }
    }
}
void dma_bus_handler(void) {
    volatile uint32_t *d=mmio(0x40020000u);
    uint32_t sts=d[0]&0x6000u;
    if(sts) d[1]=sts;
    if(sts&0x2000u) ++brd.bus_dma_wraps;
}
void host_handler(void) {
    volatile uint32_t *u=mmio(0x40013800u);
    uint32_t sr=u[0];
    if(sr&0x10u) {
        brd.host_idle=true;
        if(!(sr&0x20u)) (void)u[1];
    }
}
void bus_handler(void) {
    volatile uint32_t *u=mmio(0x40004400u);
    uint32_t sr=u[0];
    if(sr&0x08u) sat_inc_v16(&brd.bus_ore);
    if(sr&0x02u) sat_inc_v16(&brd.bus_fe);
    if(sr&0x04u) sat_inc_v16(&brd.bus_ne);
    if(sr&0x0Eu) sat_inc_v16(&brd.bus_errors);
    if(sr&0x10u) brd.bus_idle=true;
    /* With DMARXEN=1, reading USART_DAT when RXDNE=0 clears IDLEF/OREF/NEF/FEF without
     * stealing a pending byte from DMA. If RXDNE=1 while an error flag is set, temporarily
     * mask ERRIEN so NVIC cannot interrupt-storm before DMA drains USART_DAT; board_main
     * re-arms ERRIEN once RXDNE clears. */
    if(sr&0x1Eu) {
        if(!(sr&0x20u)) (void)u[1];
        else if(sr&0x0Eu) { u[5]&=~1u; brd.bus_err_rearm=true; }
    }
    if((sr&0x80u) && (u[3]&0x80u)) {
        int b=brd.pa14_tx ? core_bus_tx(&core) : -1;
        if(b>=0) u[1]=(uint32_t)b;
        else u[3]&=~0x80u;
    }
}
/* Infrared marks are driven low without a carrier. The buzzer toggles at 2 kHz. */
void wave_handler(void) {
    volatile uint32_t *t=mmio(0x40001000u), *ga=mmio(0x40010800u);
    t[4]=0;
    if(brd.wave_active) {
        uint8_t step=brd.wave_step++;
        uint32_t length;
        if(step==0) length=9000;
        else if(step==1) length=4500;
        else if(step>=67) { brd.wave_active=false; length=250; }
        else length=step&1 && brd.wave_word>>((step-3)/2)&1 ? 1690 : 560;
        ga[6]=1u<<(step&1 ? 11 : 27);
        t[11]=length;
    } else if(brd.wave_beep) {
        t[11]=250;
        ga[6]=1u<<(ga[5]>>12&1 ? 28 : 12);
    } else { t[0]=0; t[3]=0; ga[6]=1u<<28; }
}

__attribute__((noinline)) static void stop_wave(void) {
    volatile uint32_t *t=mmio(0x40001000u);
    brd.wave_beep=false; brd.wave_active=false; brd.wave_ack=false;
    t[0]=0; t[3]=0; t[4]=0; GPIO(A,0x18)=1u<<28;
}

/* A page erase would stretch a high half-cycle of the buzzer. */
STOCK_CLANG_INLINE(static) void cut_beep(void) { if(brd.wave_beep) { core.out.beep=false; stop_wave(); } }

/* -- Reset evidence --------------------------------------------------- */
static uint16_t retained_check(void) {
    uint32_t x=retained.fault_pc^retained.fault_lr^retained.fault_sp;
    uint32_t mix=(retained.boots+3u*retained.faults+7u*retained.streak+15u*retained.running)
        ^(x>>16)^x^retained.fault_ipsr;
    return (uint16_t)~mix;
}
static void retained_seal(void) { retained.magic=0x4F465954u; retained.check=retained_check(); }
STOCK_GCC_APART(static) _Noreturn void reboot(void) { SCB_AIRCR=0x05FA0004u; for(;;) {} }
__attribute__((always_inline)) static inline bool retained_valid(void) { return retained.magic==0x4F465954u && retained.check==retained_check(); }
CLANG_INLINE static void retained_clear(void) {
    retained.boots=0; retained.faults=0; retained.streak=0; retained.running=0; retained.fault_ipsr=0;
    retained.fault_pc=0; retained.fault_lr=0; retained.fault_sp=0;
}
/* Can run before start-up has checked the record: the bootloader hands over with its tick running. */
static void count_fault(void) {
    if(!retained_valid()) retained_clear();
    retained.faults=(uint16_t)(retained.faults+1); retained.streak=(uint16_t)(retained.streak+1); retained.running=0; retained_seal();
}
static void set_boot_flag(void) {
    /* Retry one transient controller fault. Recheck the page before
     * programming again, and never spin on a brownout or worn flash. */
    for(unsigned attempt=0;attempt<2 && REG(boot_flag)!=1;++attempt) {
        if(flash_clean(boot_flag) && flash_program(boot_flag,1)) return;
    }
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
        set_boot_flag();
    }
    reboot();
}

/* -- Flash ------------------------------------------------------------ */
/* Far longer than a page erase (about 40 ms), so that only a stuck controller runs out. */
static bool flash_idle(void) {
    for(uint32_t n=0;n<4000000u;++n) {
        if(!(n&0xFFFFu)) IWDG(0)=0xAAAA;       /* Feed while a slow erase or program finishes. */
        if(!(FLASHC(0xC)&1)) return true;
    }
    return false;
}
static bool pvd_low(void) { return (PWR(4)&4u)!=0; }
static void pvd_setup(void) {
    /* Enable N32G031 PVD at ~2.7 V (PLS=101, PVDEN=1) to gate flash writes before VDD brownout. */
    PWR(0)=(PWR(0)&~0xE0u)|0xB0u;
}
/* One page erase, or one word with a read-back. Both share the unlock and the closing lock. */
static bool flash_op(uint32_t address, uint32_t value, bool erase) {
    if(pvd_low()) return false;
    volatile uint32_t *fc=mmio(0x40022000u);
    ++brd.flash_writes;
    (void)flash_idle();                        /* Feeds the watchdog first. */
    fc[3]=0x34;
    fc[1]=0x45670123u; fc[1]=0xCDEF89ABu;
    if(erase) {
        /* TCIF is sticky. Across a page erase even several wraps can look like
         * one. Discard the uncertain interval at the next atomic DMA snapshot. */
        if(brd.baud>115200u) brd.bus_erase_gap=true;
        fc[4]=2; fc[5]=address; fc[4]=0x42;
    } else { fc[4]=1; REG(address)=value; }
    bool ok=flash_idle();
    if(fc[3]&0x14) ok=false;                   /* PGERR | WRPRTERR. */
    fc[3]=0x34;
    fc[4]=0;
    fc[4]=0x80;
    return ok && (erase || REG(address)==value);
}
bool flash_erase(uint32_t address) { return flash_op(address,0,true); }
bool flash_program(uint32_t address, uint32_t value) { return flash_op(address,value,false); }

/* Allow a bounded amount of progress even when SysTick itself is unavailable.
 * Budget is in polls, not wall-clock milliseconds. A normal ready bit exits immediately. */
static bool ready_bits(volatile uint32_t *reg, uint32_t mask, uint32_t expected) {
    for(unsigned n=0;n<48000u;++n) if((*reg&mask)==expected) return true;
    return false;
}
static void wait_or_reboot(volatile uint32_t *reg, uint32_t mask, uint32_t expected) {
    if(!ready_bits(reg,mask,expected)) reboot();
}
__attribute__((noinline)) static void clock_to_hsi(void) {
    volatile uint32_t *rcc=mmio(0x40021000u);
    rcc[1]&=~7u; wait_or_reboot(&rcc[1],0xC008u,0);
    rcc[0]&=~(1u<<24); wait_or_reboot(&rcc[0],1u<<25,0);
    FLASHC(0)=0x10;
}
__attribute__((noinline)) static void peripherals_off(void) {
    /* Disable UARTs before their DMA channels so IDLEF+RXDNE cannot interrupt-storm. */
    static volatile uint32_t *const regs[]={
        &UART1(0xC), &UART2(0xC), &DMA(8), &DMA(0x44), &DMA(0x58),
        &ADC(8), &TIM3(0), &TIM6(0), &TIM8(0),
    };
    for(unsigned i=0;i<sizeof regs/sizeof *regs;++i) *regs[i]=0;
}
static void remap_to(uint32_t base) {
    volatile uint32_t *r=&REMAP;
    *r=0; *r=base; *r=0x80000000u|base;
    __asm volatile("dsb\n isb");
}

/* -- Handing over to the resident bootloader -------------------------- */
static _Noreturn void enter_bootloader(void) {
    retained.running=0; retained_seal();
    /* An interrupted erase also leaves the bootloader waiting for an update. */
    set_boot_flag();
    IWDG(0)=0xAAAA;
    IRQ_DISABLE();
    SYSTICK(0)=0; NVIC_DISABLE=~0u; EXTI(0)=0;
    peripherals_off();
    /* Restore PA13/PA14 to SWD (AF0) so a debug probe can attach while in the bootloader. */
    volatile uint32_t *ga=mmio(0x40010800u);
    ga[9]=0x10000440u;
    ga[0]=(ga[0]&~0x3C000000u)|0x28000000u;
    clock_to_hsi();
    NVIC_CLEAR=~0u;                            /* Do not pend PendSV/SysTick into the bootloader. */
    /* No reset here: pins keep their levels, so the host stays powered to send the update. */
    remap_to(bootloader);
    uint32_t stack=REG(bootloader), entry=REG(bootloader+4);
    __asm volatile("msr msp, %0\n dsb\n isb\n cpsie i\n bx %1" :: "r"(stack), "r"(entry));
    __builtin_unreachable();
}
/* Only after pins_setup. Integrity and crash recovery must not drive application pins.
 * Do not take PA13 from a probe, wait for a tick or rely on UART availability. */
static _Noreturn void handover(bool save_pending, bool restore_host) {
    pin(P(B,6),PIN_LOW);
    if(core.out.mute!=PIN_RELEASED) pin(P(A,13),PIN_HIGH);
    stop_wave();
    pin(P(B,13),PIN_LOW);
    if(restore_host) { pin(P(B,14),PIN_HIGH); pin(P(B,3),PIN_HIGH); }
    if(!trial_old_layout() && !brd.slow && (core.dirty || save_pending) &&
       core_can_save(&core)) {
        /* No scheduler retry remains after handoff. Retry a transient failure
         * once, preserving foreign pages and the last committed record. */
        if(store_save(&core.set)==STORE_FAILED && core_can_save(&core) && !pvd_low())
            (void)store_save(&core.set);
    }
    enter_bootloader();
}


/* -- Setup ------------------------------------------------------------ */
static void clock_setup(void) {
    volatile uint32_t *rcc=mmio(0x40021000u);
    rcc[0]|=1; wait_or_reboot(&rcc[0],2,2);
    clock_to_hsi();
    rcc[2]=0x00BF0000u;
    FLASHC(0)=0x12;                              /* Two wait states, prefetch. */
    rcc[1]=3u<<16;                               /* 8 MHz x 6. */
    rcc[0]|=1u<<24; wait_or_reboot(&rcc[0],1u<<25,1u<<25);
    rcc[1]|=2; wait_or_reboot(&rcc[1],0xC008u,0x4000u);
    rcc[11]=0x3805;                              /* Converter clocks: 6 MHz and 1 MHz. */
    rcc[5]|=0x1001; rcc[6]|=0x609D; rcc[7]|=0x10020012u;
}
__attribute__((noinline)) static void tick_setup(uint32_t cycles) {
    volatile uint32_t *st=mmio(0xE000E010u);
    st[0]=0; st[1]=cycles-1; st[2]=0; st[0]=7;
}
__attribute__((always_inline)) static inline void pins_setup(void) {
    static const struct { uint32_t pupd, mode; uint16_t ds; uint8_t port; } init[4]={
        {0x64140000u, 0xA969FFFFu, 0x9FFFu, A},
        {0x01550510u, 0x540A5A4Fu, 0xFFFFu, B},
        {0u,          0x57FFFFFFu, 0xE000u, C},
        {0x00005000u, 0xFFFF0FF5u, 0x00C3u, F},
    };
    /* PA13 stays on the debug port for the first 10 s, so a bad image can be replaced. */
    GPIO(A,0x24)=0x10000440u; GPIO(B,0x20)=0x00220000u; GPIO(B,0x24)=0x55u;
    for(unsigned i=0;i<4;++i) {
        volatile uint32_t *g=mmio(0x40010800u+0x400u*init[i].port);
        g[5]=init[i].port==A ? 1u<<11 : 0u;
        g[1]=0; g[11]=0;
        g[2]=init[i].ds;
        g[3]=init[i].pupd;
        g[0]=init[i].mode;
    }
}
static void pwm_setup(uint32_t base, bool advanced) {
    volatile uint32_t *t=mmio(base);
    t[3]=0;                                    /* No UIE: these timers have no NVIC interrupt. */
    t[10]=0; t[11]=319;
    t[6]=0x6868; t[13]=2; t[14]=2;
    t[8]=0x11;
    if(advanced) t[17]=0x8000;
    t[5]=1; t[0]=0x81;
}
/* meta = (ch_offset << 16) | (chsel << 12) | count. */
STOCK_CLANG_INLINE(__attribute__((noinline)) static) void dma_start(uint32_t meta, uint32_t cfg, uint32_t paddr, uint32_t maddr) {
    volatile uint32_t *ch=(volatile uint32_t *)(0x40020000u+(meta>>16));
    __asm__("" : "+l"(ch));
    ch[0]=0; ch[1]=0; ch[2]=0; ch[3]=0;
    ch[0]=cfg;
    ch[1]=meta&0xFFFu; ch[2]=paddr; ch[3]=maddr; ch[4]=(meta>>12)&0xFu;
    ch[0]=cfg|1u;
}
static bool adc_start(void) {
    volatile uint32_t *a=mmio(0x40020800u);
    DMA(4)=0x000F000Fu;
    a[2]=0;
    /* Discard stale samples on resume. Require a complete DMA scan before use. */
    adc[CHANNEL_COUNT-1]=UINT32_MAX;
    dma_start((8u<<16)|CHANNEL_COUNT,0x2AA0u,0x40020850u,(uint32_t)adc);
    uint32_t c2=0x000E0002u;
    a[1]=0x100;
    a[2]=c2;
    a[12]=(CHANNEL_COUNT-1u)<<20;
    a[4]=0xEE; a[5]=0xEEEEEEEEu;
    a[13]=0x4A0E6; a[14]=0xA418820;              /* Inputs 0 to 9 in order. */
    c2|=0x100u; a[2]=c2;
    c2|=1u;     a[2]=c2;
    if(!ready_bits(&a[21],0x20,0x20)) return false;
    a[2]=c2|0x00500000u;
    if(!ready_bits(&adc[CHANNEL_COUNT-1],1u<<31,0)) return false;
#if OPENFYT_ADC_FRESH_MS
    brd.adc_scan_at=brd.ticks;
#endif
    return true;
}
/* Timers for the lights, then the converter: after a start and after sleep. */
__attribute__((noinline)) static void lights_and_adc_setup(void) {
    pwm_setup(0x40000400u,false); pwm_setup(0x40013400u,true);
    if(!adc_start() && !adc_start()) reboot();
}
static void uart2_configure(uint32_t target_baud, uint8_t mode) {
    static const uint16_t ctrl1[4]={0x201Cu,0x341Cu,0x361Cu,0x201Cu};
    volatile uint32_t *u=mmio(0x40004400u);
    uint32_t b=target_baud ? target_baud : 38400u;
    u[3]=0;
    DMA(0x44)=0;
    RCC(0x10)=0x20000u; RCC(0x10)=0;
    brd.bus_dma_wraps=0; brd.bus_consumed=0; brd.bus_out=0; brd.bus_idle=false; brd.bus_err_rearm=false;
    /* DMA CH4 circular RX for USART2 (CHSEL=4) with HTXIE+TXCIE monotonic wrap tracking. */
    DMA(4)=0x0000F000u;
    dma_start((0x44u<<16)|(4u<<12)|BUS_RING,0x30A6u,0x40004404u,(uint32_t)bus);
    u[4]=mode==CAN_UART_8N2 ? 0x2000u : 0u;
    u[5]=0x41u;                                  /* DMARXEN | ERRIEN. */
    u[2]=(48000000u+b/2)/b;
    u[3]=ctrl1[mode&3u];                         /* UEN | IDLEIEN | TXEN | RXEN (+ parity). */
    brd.baud=b; brd.bus_uart_mode=mode;
    uint32_t cap=b/800u;
    brd.bus_cap=(uint16_t)(cap<8u ? 8u : cap>256u ? 256u : cap);
}
static void uart_setup(uint32_t target_baud) {
    volatile uint32_t *u=mmio(0x40013800u);
    /* Reset both UARTs and disable DMA CH4/CH5 before reconfiguring; DMA_MADDR/TXNUM are read-only while CHEN=1. */
    DMA(0x44)=0; DMA(0x58)=0; DMA(4)=0x000FF000u;
    RCC(0xC)=0x4000u; RCC(0xC)=0;
    dma_start((0x58u<<16)|(2u<<12)|RX_SIZE,0x30A0u,0x40013804u,(uint32_t)rx);
    u[4]=0; u[3]=0x0C; u[5]=0;
    u[2]=0x1A1;                                  /* 115200. */
    u[5]=0x40;
    u[3]=0x201C;                                 /* Enable IDLEIEN for low-latency WFI wakeup. */
    brd.host_idle=false;
    uart2_configure(target_baud,FEATURE_CAN ? core.set.can_cfg.uart_mode : 0);
}
__attribute__((noinline)) static void exti_fall(unsigned line) {
    volatile uint32_t *ex=mmio(0x40010400u);
    AFIO(8u+(line>>2)*4u)&=~(0xFu<<((line&3u)*4u));
    uint32_t bit=1u<<line;
    ex[3]|=bit; ex[5]=bit; ex[0]|=bit;
}

enum { HOST_ARM_SAMPLES=48 };
static uint8_t take_edges(volatile uint8_t *p, uint8_t need) {
    IRQ_DISABLE();
    uint8_t e=*p;
    if(e>=need) *p=0;
    IRQ_ENABLE();
    return e;
}

/* Asleep: internal 8 MHz clock, converter and serial ports off.
 * The tick keeps running, and the core halts between ticks. */
STOCK_INLINE(__attribute__((noinline)) static) void slow_down(void) {
    brd.apply_valid=false;
    stop_wave();
    steering_rest(0); steering_rest(1);
    brd.scan_time=0; brd.scan_phase=0;
    brd.bus_out=0; brd.bus_dma_wraps=0; brd.bus_consumed=0; brd.bus_idle=false; brd.host_idle=false;
    IRQ_DISABLE(); brd.bus_wake_edges=0; brd.host_edges=0; IRQ_ENABLE();
    brd.sleep_adc_at=core.now; brd.host_sample_at=core.now+100;
    core.supply_at=0;
    brd.host_low_samples=brd.host_arm_fail_streak=0;
    core_bus_reset(&core);
    peripherals_off();
    if(core.out.bus_wake_exti) exti_fall(15);     /* Route PA15 to EXTI15 falling edge for opt-in Wake-on-CAN. */
    else EXTI(0)&=~(1u<<15);
    clock_to_hsi();
    volatile uint32_t *rcc=mmio(0x40021000u);
    rcc[5]&=~0x1000u; rcc[6]&=~0x6000u; rcc[7]&=~0x00020012u;
    tick_setup(8000);
}
static void speed_up(void) {
    brd.apply_valid=false;
    volatile uint32_t *ex=mmio(0x40010400u);
    uint32_t bits=(1u<<15)|(1u<<10);
    ex[0]&=~bits; ex[5]=bits;
    gpioa_bits(0,20,MODE_AF);
    IRQ_DISABLE(); brd.bus_wake_edges=0; IRQ_ENABLE();
#if OPENFYT_ADC_FRESH_MS
    brd.adc_scan_at=brd.ticks;
#endif
    clock_setup();
    lights_and_adc_setup(); uart_setup(core.out.baud);
    tick_setup(48000);
}

/* -- Main loop -------------------------------------------------------- */
static uint8_t byte_of(unsigned channel) { return (uint8_t)(adc[channel]>>4); }
/* The six steering inputs form two resistor networks, measured in three 5 ms phases. */
static void steering_scan(Inputs *in) {
    if(++brd.scan_time<5) return;
    brd.scan_time=0;
    unsigned ph=brd.scan_phase;
    in->steering[2*ph]=byte_of(ph==1 ? 7 : 6);
    in->steering[2*ph+1]=byte_of(ph==1 ? 8 : 9);
    if(ph) steering_rest(ph-1);
    if(ph==2) brd.scan_phase=0;
    else {
        pin(steering_pins[ph][0],PIN_HIGH);
        pin(steering_pins[ph][1],PIN_HIGH);
        brd.scan_phase=(uint8_t)(ph+1u);
    }
}
/* Single-shot supply or PA3 sample without waking Android. */
static bool sleep_adc_sample(unsigned channel, uint8_t *out) {
    volatile uint32_t *ahb=&RCC(0x14), *a=mmio(0x40020800u);
    *ahb|=0x1000u;
    (void)*ahb;                                  /* Ensure ADC clock enable settles before register access. */
    a[2]=0; a[1]=0; a[12]=0; a[5]=7u<<(4*channel); a[14]=channel;
    a[0]=0;                                      /* Clear any stale ENDC flag before starting. */
    uint32_t c2=0x000E0001u;
    a[2]=c2;                                     /* EXTRSEL=111 (SWSTRRCH software trigger) | ON. */
    bool ok=false;
    if(ready_bits(&a[21],0x20u,0x20u)) {
        a[2]=c2|0x00500000u;                     /* SWSTRRCH | EXTRTRIG | EXTRSEL=111 | ON. */
        if(ready_bits(&a[0],2u,2u)) {
            *out=(uint8_t)((a[20]>>4)&0xFFu);
            ok=true;
        }
    }
    a[2]=0;
    *ahb&=~0x1000u;
    return ok;
}
/* Stock waits for about 4.8 s below 114 on PA3 before listening on PA10.
 * Once armed, edges accumulate until a wake or the loss of host supply. */
STOCK_INLINE(__attribute__((noinline)) static) bool host_activity(uint8_t *light) {
    if(core.power!=PWR_SLEEP || core.out.supply!=PIN_HIGH || !(core.set.mask&0x40)) {
        EXTI(0)&=~(1u<<10);
        brd.host_low_samples=brd.host_arm_fail_streak=0;
        return false;
    }
    if((int32_t)(core.now-brd.host_sample_at)>=0) {
        uint8_t level;
        brd.host_sample_at=core.now+100;
        /* Cap consecutive arming faults and retry at a bounded cadence. */
        if(!sleep_adc_sample(3,&level)) {
            if(brd.host_low_samples<HOST_ARM_SAMPLES) brd.host_low_samples=0;
            else *light=0; /* A failed conversion cannot qualify a high-level wake. */
            core_sat_inc16(&core.pm.host_arm_faults);
            if(++brd.host_arm_fail_streak>=HOST_ARM_FAIL_MAX) {
                brd.host_arm_fail_streak=0;
                brd.host_sample_at=core.now+HOST_ARM_RETRY_MS;
                log_event(&core,EVT_WAKE_REFUSED,SHUT_FAULT);
            }
        }
        else {
            brd.host_arm_fail_streak=0;
            *light=level;
            /* Keep sampling after arming for the sleep counter. */
            if(brd.host_low_samples<HOST_ARM_SAMPLES) {
                if(level>=114) brd.host_low_samples=0;
                else if(++brd.host_low_samples==HOST_ARM_SAMPLES) {
                    pin(P(A,10),PIN_RELEASED);
                    exti_fall(10);
                }
            }
        }
    }
    return take_edges(&brd.host_edges,7)>=7;
}
_Static_assert(offsetof(Inputs,light)==offsetof(Inputs,supply)+1 && offsetof(Inputs,panel)==offsetof(Inputs,supply)+2 &&
               offsetof(Inputs,knob)==offsetof(Inputs,supply)+4,"sample() fills these in this order");
__attribute__((noinline)) static void sample(Inputs *in) {
    static const uint8_t adc_ch[5]={1,3,0,2,4};
    uint32_t b=GPIO(B,0x10), nb=~b;
    in->illumination=nb>>11&1;
    in->indicators=(uint8_t)(~GPIO(F,0x10)>>6&3u);
    in->acc=nb>>12&1; in->reverse=nb>>2&1; in->handbrake=b>>10&1;
    /* A burst asks once. If the core refuses it, only new traffic may ask again. */
    uint8_t wake_edges=brd.slow ? take_edges(&brd.bus_wake_edges,3) : 0;
    in->host_wake=brd.slow && host_activity(&in->light);
    in->host_armed=brd.slow && brd.host_low_samples==HOST_ARM_SAMPLES;
    in->bus_wake=wake_edges>=3;
    in->supply_sampled=in->supply_failed=false;
    if(brd.slow) {
        if(core.power==PWR_SLEEP && core.out.sleep_adc_s &&
           (uint32_t)(core.now-brd.sleep_adc_at)>=(uint32_t)core.out.sleep_adc_s*1000u) {
            brd.sleep_adc_at=core.now;
            in->supply_sampled=sleep_adc_sample(1,&in->supply);
            in->supply_failed=!in->supply_sampled;
            if(in->supply_sampled) core.supply_at=core.now;
        }
        return;
    }
    for(unsigned i=0;i<5;++i) ((uint8_t *)in)[offsetof(Inputs,supply)+i]=byte_of(adc_ch[i]);
    core.supply_at=core.now;
#if OPENFYT_ADC_FRESH_MS
    /* DMA CH1 TCIF1 marks a completed 10-channel scan. Opt-in stall detection stays off until bench. */
    if(DMA(0)&2u) { DMA(4)=2u; brd.adc_scan_at=brd.ticks; ++brd.adc_scans; }
    in->supply_failed=(uint32_t)(brd.ticks-brd.adc_scan_at)>OPENFYT_ADC_FRESH_MS;
#endif
    steering_scan(in);
}
/* Compare value for a level out of 256. The original never goes below 2 of 320 counts. */
__attribute__((always_inline)) static inline uint32_t duty_of(uint32_t level) {
    uint32_t duty=(level*5u)>>2;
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
    gpioa_bits(0xC,28,1);
    GPIO(A,8)|=1u<<14;
    brd.pa14_tx=true;
}
__attribute__((noinline)) static void apply(Outputs *out) {
    /* Mutes occur twice in the order table. Only the matching edge runs:
     * assert before switching PB13, release afterwards. PA13 stays on SWD
     * while released, and PA14 follows the first PA13 takeover. */
    static const struct { uint8_t pin, off; } map[]={
        {P(A,13),offsetof(Outputs,mute)}, {P(B,6),offsetof(Outputs,unmute)},
        {P(B,14),offsetof(Outputs,supply)}, {P(B,3),offsetof(Outputs,host_power)}, {P(B,15),offsetof(Outputs,power_key)},
        {P(A,8),offsetof(Outputs,camera)}, {P(C,13),offsetof(Outputs,panel)}, {P(C,14),offsetof(Outputs,acc_out)},
        {P(C,15),offsetof(Outputs,fan)}, {P(B,13),offsetof(Outputs,amp)}, {P(B,7),offsetof(Outputs,antenna)},
        {P(B,6),offsetof(Outputs,unmute)}, {P(A,13),offsetof(Outputs,mute)}
    };
    bool full=!brd.apply_valid;
    for(unsigned i=0;i<sizeof map/sizeof *map;++i) {
        /* At debug handoff PA13 rises first. Once it is GPIO, AA71
         * drives PB6 low first. Both writes still precede PB13. */
        unsigned index=i<2 && apply_shadow.mute!=PIN_RELEASED ? 1u-i : i;
        unsigned off=map[index].off;
        Pin level=*(const Pin *)((const uint8_t *)out+off);
        if(!full && level==*(const Pin *)((const uint8_t *)&apply_shadow+off)) continue;
        if(off==offsetof(Outputs,unmute) && (level==PIN_LOW)!=(i<2)) continue;
        if(off==offsetof(Outputs,mute) && (level==PIN_RELEASED || (level==PIN_HIGH)!=(i<2))) continue;
        pin(map[index].pin,level);
        if(off==offsetof(Outputs,mute)) bus_tx_pin_enable();
    }
    if(full || out->avdd0!=apply_shadow.avdd0 || out->avdd1!=apply_shadow.avdd1)
        avdd_pins(out->avdd0,out->avdd1);
    if(brd.asleep!=out->sleep) {
        brd.asleep=out->sleep;
        Pin spare=brd.asleep ? PIN_RELEASED : PIN_LOW;
        pin(P(A,11),brd.asleep ? PIN_RELEASED : PIN_HIGH); pin(P(A,12),spare);
    }
    /* With the host unpowered, PA9 rests low so it cannot back-power the SoC. For the CAN-box,
     * float PA14/PA15 (Hi-Z, no pull) by default so B+-powered boxes are not held in UART BREAK
     * and unpowered boxes are not back-powered; CAN_FLAG_PA14_LOW_SLEEP opts into active low. */
    bool dark=brd.asleep && out->supply==PIN_LOW;
    if(brd.quiet!=dark) {
        brd.quiet=dark;
        gpioa_bits(0xC,30,!dark);
        if(dark) {
            pin(P(A,9),PIN_LOW);
            GPIO(A,0xC)&=~(3u<<20);            /* No PA10 pull-up into an unpowered SoC. */
        } else {
            gpioa_bits(0,18,MODE_AF);
            gpioa_bits(0xC,20,1);              /* Restore PA10 pull-up for host-wake input. */
        }
        if(brd.pa14_tx) {
            gpioa_bits(0xC,28,!dark);
            if(dark) pin(P(A,14),out->bus_pa14_low_sleep ? PIN_LOW : PIN_RELEASED);
            else gpioa_bits(0,28,MODE_AF);
        }
    }
    /* The pins are set: now the log of them, before a speed change can take in more adapter bytes. */
    Core *c=&core;
    __asm__("" : "+l"(c));
    if(!c->resting) audio_record(c);
    if(brd.slow) { apply_shadow=*out; brd.apply_valid=true; return; }
    /* Preserve timer order: VCOM, red, green, blue. Wake reprograms both timers. */
    _Static_assert(offsetof(Outputs,color)==offsetof(Outputs,vcom)+1,"PWM byte order");
    for(unsigned i=0;i<4;++i) {
        unsigned off=offsetof(Outputs,vcom)+i;
        uint32_t level=((const uint8_t *)out)[off];
        if(!full && out->sleep==apply_shadow.sleep &&
           (out->sleep || level==((const uint8_t *)&apply_shadow)[off])) continue;
        if(!i) level=(level*166112u)>>16;
        volatile uint32_t *timer=mmio(i<2 ? 0x40000434u : 0x40013434u);
        timer[i&1]=out->sleep ? 0 : duty_of(level);
    }
    if(core_baud_due(&core) && !(UART2(0xC)&0x80u) && (UART2(0)&0x40u)) {
        if(brd.baud!=out->baud || brd.bus_uart_mode!=out->bus_uart_mode) {
            /* Drain already-received bytes at the old speed and flush complete frames before switching. */
            uint16_t bus_end=(uint16_t)((BUS_RING-DMA(0x48))&(BUS_RING-1));
            while(brd.bus_out!=bus_end) {
                core_bus(&core,bus[brd.bus_out]);
                brd.bus_out=(uint16_t)((brd.bus_out+1)&(BUS_RING-1));
            }
            core_bus_flush(&core);
            IRQ_DISABLE();
            core_bus_reset(&core);
            uart2_configure(out->baud,out->bus_uart_mode);
            IRQ_ENABLE();
        }
        core_baud_applied(&core);
    }
    if(!out->sleep) {
        /* Only the main loop writes the reply queue. Complete the old
         * request before starting another, even for consecutive 76/77. */
        if(!brd.wave_active && brd.wave_ack) {
            brd.wave_ack=false;
            core_ir_complete(&core,brd.wave_word);
        }
        if(out->infrared && !brd.wave_active && !brd.wave_ack) {
            /* IR owns TIM6. Silence the buzzer even if preempted in its high half-cycle.
             * A beep resumes only for time left on the core's original deadline. */
            brd.wave_beep=false;
            GPIO(A,0x18)=1u<<28;
            brd.wave_ack=(uint8_t)out->infrared==4;
            if(brd.wave_ack) out->infrared-=4;
            brd.wave_word=out->infrared; brd.wave_step=0; brd.wave_active=true; out->infrared=0;
        }
        bool beep=out->beep;
        brd.wave_beep=beep;
        if(full || beep!=apply_shadow.beep) {
            if(!beep) GPIO(A,0x18)=1u<<28;
        }
        volatile uint32_t *t6=mmio(0x40001000u);
        if((brd.wave_active || beep) && !(t6[0]&1)) {
            t6[10]=47; t6[11]=250; t6[9]=0; t6[5]=1; t6[4]=0; t6[3]=1; t6[0]=1;
        }
    }
    apply_shadow=*out; brd.apply_valid=true;
}
static uint16_t stack_free(void) {
    uint32_t words=0;
    while(_ebss+words<_stack && _ebss[words]==0x5AFE5AFEu) ++words;
    return (uint16_t)(words*4);
}
__attribute__((always_inline)) static inline uint8_t reset_evidence(void) {
    volatile uint32_t *csr=&RCC(0x24);
    uint32_t flags=*csr;
    brd.reset_flags=(uint8_t)flags;
    *csr|=1;
    /* 1 power, 2 watchdog, 3 software, 4 unknown. The bootloader may have cleared the flags. */
    uint8_t cause=flags&0x40 ? 2 : flags&0x10 ? 1 : flags&0x20 ? 3 : 4;
    if(!retained_valid()) retained_clear();
    retained.boots=(uint16_t)(retained.boots+1); retained_seal();
    /* SRAM may survive a power reset. Only a clear power-on indication breaks a
     * crash streak. A watchdog flag wins if the hardware latched both flags. */
    if(cause==1) retained.streak=0;
    else if(retained.running) count_fault();
    retained.running=1;
    retained_seal();
    return cause;
}
/* Loaded in place: the import needs most of the stack for itself. */
static uint8_t load_settings(void) {
    uint8_t storage=(uint8_t)store_load(&core.set);
    if(storage==STORE_EMPTY || storage==STORE_FAILED) {
        StoreStatus foreign=store_load_foreign(&core.set);
        if(foreign!=STORE_EMPTY) storage=(uint8_t)foreign;
    }
    /* Upgrading from mcu-v0.6.x: old page 3 at STORE_LEGACY_LAST survives the larger app. */
    if(storage==STORE_EMPTY && store_blank()) {
        StoreStatus legacy=store_load_legacy(&core.set);
        if(legacy==STORE_OK) return STORE_IMPORTED;
        if(legacy==STORE_FAILED) storage=(uint8_t)legacy;
    }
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
    core_init_loaded(&core,image_version);
    return storage;
}
/* LSI or IWDG never confirmed ready. Record the fault, retry a bounded number of boots,
 * then hand over to the bootloader instead of looping forever in the application. */
static _Noreturn void iwdg_not_ready(void) {
    count_fault();
    if(retained.streak>=CRASH_LIMIT) {
        retained.streak=0; retained_seal();
        RCC(0x18)|=0x9D;
        enter_bootloader();
    }
    reboot();
}
__attribute__((noinline)) static void board_boot(void) {
    static const uint16_t wd_seq[3]={0x5555,4,2500};
    remap_to(application);
    uint8_t cause=reset_evidence();
    if(retained.streak>=CRASH_LIMIT) { retained.streak=0; RCC(0x18)|=0x9D; enter_bootloader(); }
    volatile uint32_t *rcc=mmio(0x40021000u), *wd=mmio(0x40003000u);
    rcc[8]|=1u;                                  /* Ensure LSI is enabled for IWDG. */
    if(!ready_bits(&rcc[8],2u,2u)) iwdg_not_ready();
    for(unsigned i=0;i<3;++i) {
        wd[i]=wd_seq[i];                         /* KR, PR, RLR. */
        if(!ready_bits(&wd[3],i+1u,0)) iwdg_not_ready();   /* PVU, RVU, OVU. */
    }
    wd[0]=0xAAAA;                                /* About 5 s. */
    wd[0]=0xCCCC;
    clock_setup();
    pvd_setup();
    /* core.c counts its deadlines from here, so what follows does not delay them. The bootloader
     * may have left interrupts enabled or pending. */
    NVIC_DISABLE=~0u; NVIC_CLEAR=~0u; REG(0xE000ED04u)=1u<<27|1u<<25;
    tick_setup(48000);
    IRQ_ENABLE();
    /* Before any pin is driven. A damaged image waits in the bootloader for a new one, but one
     * bad read must not put a good one there, so it takes CHECK_TRIES failures in a row. */
    for(unsigned tries=1;!image_valid();++tries) {
        if(tries==CHECK_TRIES) enter_bootloader();
        wd[0]=0xAAAA;
        for(volatile uint32_t spin=0;spin<CHECK_PAUSE;++spin) {}
    }
    pins_setup();
    /* PC15 is already an output here. Start cooling after image verification,
     * before settings import and trial-log initialization. */
    if(!PLATFORM_L6315) GPIO(C,0x18)=1u<<15;
    rcc[4]=0x12u; rcc[4]=0;                      /* Reset TIM3 and TIM6. */
    rcc[3]=0x2000u; rcc[3]=0;                    /* Reset TIM8. */
    lights_and_adc_setup();
    uint8_t storage=init_core_settings();
    uart_setup(core.bus_baud);
    Health *h=&core.health;
    HIDE(h);
    h->reset_cause=cause; h->storage=storage; h->boots=retained.boots; h->faults=retained.faults;
    h->stack_free=stack_free(); h->fault_pc=retained.fault_pc; h->fault_lr=retained.fault_lr;
    h->fault_sp=retained.fault_sp; h->fault_ipsr=(uint8_t)retained.fault_ipsr;
    h->reset_flags=brd.reset_flags; h->image_id=image_id();
    trial_init(&trial,core.health.image_id);
    REG(0xE000ED20u)=0xC0000000u;                /* PendSV/SysTick lowest (3); TIM6 (2); UARTs highest (0). */
    volatile uint32_t *ipr=mmio(0xE000E408u);    /* The bootloader may have left other priorities. */
    ipr[0]=0x00800080u;                          /* IRQ8 EXTI4_15, IRQ10 DMA_CH3_4 at 2, below TIM6/UART. */
    ipr[2]=0; ipr[3]=0x80u;
    NVIC_ENABLE=1u<<8|1u<<10|1u<<16|1u<<17|1u<<20;
    brd.storage=storage;
    /* Stock raises PB14 at 210 ms, one input scan plus the 200 ms supply hold. */
    if(!PLATFORM_L6315) core.wait+=10;
    brd.done=brd.ticks; core.now=brd.done; brd.host=-1;
}
__attribute__((noinline)) static void poll_rx(void) {
    Health *h=&core.health;
    HIDE(h);
    h->bus_errors=brd.bus_errors; h->bus_tx_on=brd.pa14_tx;
    h->bus_ore=brd.bus_ore; h->bus_fe=brd.bus_fe;
    h->bus_ne=brd.bus_ne; h->bus_ovf=brd.bus_ovf;
    h->bus_dma_hwm=brd.bus_dma_hwm; h->bus_hw_baud=brd.baud;
    volatile uint32_t *u2=mmio(0x40004400u), *u1=mmio(0x40013800u), *dma=mmio(0x40020000u);
    if(brd.bus_err_rearm && !(u2[0]&0x20u)) {
        IRQ_DISABLE();
        if(!(u2[0]&0x20u)) {
            if(u2[0]&0x1Eu) (void)u2[1];
            u2[5]|=1u;
            brd.bus_err_rearm=false;
        }
        IRQ_ENABLE();
    }
    IRQ_DISABLE();
    uint32_t sr=u1[0];
    if(sr&0x08u) core_sat_inc16(&h->uart_ore);
    if(sr&0x02u) core_sat_inc16(&h->uart_fe);
    /* Atomic check-and-clear so bus_handler/wave_handler cannot widen the RXDNE race window. */
    if((sr&0x0Eu) && !(sr&0x20u)) (void)u1[1];
    IRQ_ENABLE();
    /* Sample count before TCIF so a wrap between the two reads cannot be missed. */
    unsigned rx_at=brd.rx_at;
    unsigned end=(RX_SIZE-dma[23])&(RX_SIZE-1);
    if(dma[0]&0x20000u) {
        unsigned end2=(RX_SIZE-dma[23])&(RX_SIZE-1);
        if(end2>=rx_at) {
            dma[1]=0x20000u;
            core_sat_inc16(&h->uart_ovf);
            rx_at=end=end2;
            core_host_reset(&core);
        } else end=end2;
    }
    for(unsigned budget=RX_DRAIN_LIMIT; rx_at!=end && budget; --budget) {
        core_byte(&core,rx[rx_at]); rx_at=(rx_at+1)&(RX_SIZE-1);
        if(!rx_at) dma[1]=0x20000u;
    }
    brd.rx_at=(uint16_t)rx_at;
    brd.bus_idle=false; brd.host_idle=false;     /* Only end WFI on a burst boundary. */
    /* Atomic snapshot of TXNUM before TCIF4 so a hardware wrap cannot underflow unread. */
    IRQ_DISABLE();
    uint16_t bus_end=(uint16_t)((BUS_RING-dma[18])&(BUS_RING-1));
    uint32_t dsts=dma[0];
    uint32_t wraps=brd.bus_dma_wraps;
    if(dsts&0x2000u) {
        dma[1]=0x6000u;
        wraps=++brd.bus_dma_wraps;
        bus_end=(uint16_t)((BUS_RING-dma[18])&(BUS_RING-1));
    }
    IRQ_ENABLE();
    uint32_t produced=wraps*(uint32_t)BUS_RING+(uint32_t)bus_end;
    uint32_t unread=produced-brd.bus_consumed;
    if(brd.bus_erase_gap || unread>BUS_RING) {
        brd.bus_erase_gap=false;
        brd.bus_dma_hwm=BUS_RING;
        core_sat_inc16(&brd.bus_ovf);
        brd.bus_consumed=produced;
        brd.bus_out=bus_end;
        core_bus_reset(&core);
    } else {
        if(unread>brd.bus_dma_hwm) brd.bus_dma_hwm=(uint16_t)unread;
        if(!core.out.sleep && core.power>=PWR_RUN && core.power<=PWR_SUSPEND) {
            /* At 921600 baud 92 kB/s arrives: 64 B/tick capped it below the wire rate. */
            unsigned n=brd.bus_cap, at=brd.bus_out;
            if(n>unread) n=unread;
            brd.bus_consumed+=n;
            for(;n;--n) { core_bus(&core,bus[at]); at=(at+1)&(BUS_RING-1); }
            brd.bus_out=(uint16_t)at;
        } else {
            brd.bus_consumed=produced;
            brd.bus_out=bus_end;
            core_bus_reset(&core);
        }
    }
}
/* Flash only while the fast clock, converter and supply reading are live: never in slow sleep. */

static uint32_t save_backoff(void) {
    unsigned failures=core.save_failures;
    if(!failures) return SAVE_COOLDOWN_MS;
    if(failures>6) failures=6;
    return 1000u<<(failures-1);
}
static void flush_settings(uint32_t done, uint32_t writes) {
    if(brd.slow || !brd.save_pending || brd.wave_active || writes!=brd.flash_writes ||
       pvd_low() || !core_can_save(&core)) return;
    /* The erase stalls the fast loop. Defer near audio transitions, but
     * only while running and only until each bounded deadline. */
    if(core.power==PWR_RUN) {
        uint32_t waited=done-brd.save_since;
        if(waited<MAX_BEEP_WAIT_MS && brd.wave_beep && core.gate) return;
        if(waited<MAX_SAVE_DEFER_MS) {
            if(core.amp_off_until || core.lagging || (core.sound_due && core.gate)) return;
            if(core.amp_due && core.now-core.amp_at+MAX_SAVE_DEFER_MS>=audio_amp_delay(&core)) return;
        }
    }
    if(done-brd.saved_at<save_backoff()) return;       /* Also rate-limit failures before the gate opens. */
    brd.saved_at=done;                                /* Rate-limit the attempt before any flash stall. */
    cut_beep();
    if(trial_old_layout()) {
        trial_init(&trial,trial.id);
        if(trial.claimed) {
            core.save_failures=4;
            return;
        }
    }
    brd.save_pending=false;
    StoreStatus saved=store_save(&core.set);
    core_saved(&core,saved==STORE_OK);
    if(saved==STORE_FOREIGN) core.dirty=false;         /* Permanent for this log; a later edit may try again. */
    /* The report keeps saying where this start's settings came from. */
    if(saved!=STORE_OK || core.health.storage<STORE_IMPORTED) core.health.storage=(uint8_t)saved;
}
__attribute__((noinline)) static void service_tick(void) {
    uint32_t done=++brd.done;
    /* A first-boot trial migration may have met PVD or a flash fault. Retry it before the
     * imported settings can replace its old marker at STORE_BASE. */
    /* Not yet in the log. A low supply or a power cut only postpones it. */
    if(done==IMPORT_SAVE_MS && brd.storage>=STORE_IMPORTED) core.dirty=true;
    /* Hide the constant address, or Clang builds one for each field. */
    Inputs *in=&core.in;
    __asm__("" : "+l"(in));
    sample(in); core_tick_sampled(&core);
    if(!brd.slow || !core.resting) apply(&core.out);
    IWDG(0)=0xAAAA;
    if(core.out.save && !brd.save_pending) { brd.save_pending=true; brd.save_since=done; }
    if(!(done&1023)) core.health.stack_free=stack_free();
    if(done==HEALTHY_MS) { retained.streak=0; retained_seal(); }
    /* Not on the tick that wakes the core: full speed returns only on the next pass,
     * and a hand-over needs it. Never erase flash in claim() while IR/buzzer drives TIM6. */
    uint32_t writes=brd.flash_writes;
    if(!brd.wave_active) {
        bool counting=core.acc && !core.low && !brd.slow;
        if(!trial.claimed && counting) cut_beep();
        unsigned verdict=trial_tick(&trial,counting,core.power==PWR_RUN,
                                    core.tx_head==core.tx_tail && brd.host<0,core.heard);
        core.heard=0;
        /* The trial records a host's answers to its prompts as proof of the
         * link, so a prompt must leave whenever the trial asks for one.
         * Never pause proof collection or the handover deadline. */
        if((verdict&TRIAL_PROMPT) && !core.soft && !core.soft_at && !core.reboot) core_prompt(&core);
        /* Android may need much longer than T_ALIVE to answer. Keep prompting on
         * uninterrupted power until proven or handed over. Explicit reboot still works. */
        core.steady=trial.state!=TRIAL_PASSED;
        trial_report(&trial,core.trial);
        if(verdict&TRIAL_HANDOVER) {
            /* The bootloader needs the host powered, also if a power cycle was under way. */
            handover(brd.save_pending,true);
        }
    }
    if(core.confirm_request && !brd.wave_active) {
        core.confirm_request=false;
        if(!trial.claimed) cut_beep();
        core_confirmed(&core,core.confirm_id==image_id() && !core.low && !brd.slow && trial_confirm(&trial));
        trial_report(&trial,core.trial);
    }
    /* A page erase stops the core for tens of milliseconds. It waits while an infrared
     * frame is being timed, and it does not share a tick with the trial's own writes. */
    flush_settings(done,writes);
}
__attribute__((noinline)) static bool bus_tx_ready(void) {
    return core.bus_head!=core.bus_tail && !(core.baud_hold && core_baud_due(&core));
}
_Noreturn void board_main(void) {
    board_boot();
    for(;;) {
        volatile uint32_t *u1=mmio(0x40013800u), *u2=mmio(0x40004400u), *dma=mmio(0x40020000u);
        bool idle=brd.host<0 && !(u2[3]&0x80u) && core.tx_head==core.tx_tail && core.bus_head==core.bus_tail;
        if(core.out.sleep!=brd.slow && (brd.slow || (idle && u1[0]&0x40 && u2[0]&0x40))) {
            /* Dirty settings must reach flash before the clock and supply sample go away. */
            if(core.dirty) brd.save_pending=true;
            flush_settings(brd.done,brd.flash_writes);
            brd.slow=!brd.slow;
            if(brd.slow) slow_down(); else { speed_up(); brd.rx_at=0; }
        }
        if(core.bus_clear) {
            IRQ_DISABLE();
            brd.bus_errors=0; brd.bus_ore=0; brd.bus_fe=0; brd.bus_ne=0; core.bus_sent=0;
            IRQ_ENABLE();
            brd.bus_ovf=0; brd.bus_dma_hwm=0; core.bus_clear=false;
        }
        if(!brd.slow) poll_rx();
        if(core.out.bootloader) handover(brd.save_pending,false);
        if(brd.done!=brd.ticks) service_tick();
        while(u1[0]&0x80) {
            if(brd.host<0) brd.host=core_host_tx(&core);
            if(brd.host<0) break;
            u1[1]=(uint32_t)brd.host; brd.host=-1;
        }
        /* Keep one-shot host setup in the bounded TX ring until PA14 is available.
         * Never replay a previous host session's backlog after a cut or ACC loss. */
        if(!brd.pa14_tx && core.bus_head!=core.bus_tail) {
            if(!core.acc || (!core.ready && trial.state!=TRIAL_PASSED) || core.power!=PWR_RUN || core.reboot || core.low) {
                while(core_bus_tx(&core)>=0) core_bus_swd_dropped(&core);
            } else if(!brd.slow && (trial.state==TRIAL_PASSED || core.now>=PROBE_MS)) {
                bus_tx_pin_enable();
            }
        }
        if(brd.pa14_tx && !brd.slow && bus_tx_ready()) {
            IRQ_DISABLE();
            for(unsigned sent=0; sent<100 && (u2[0]&0x80u) && bus_tx_ready(); ++sent) {
                int b=core_bus_tx(&core);
                if(b<0) break;
                u2[1]=(uint32_t)b;
            }
            if(bus_tx_ready()) u2[3]|=0x80u;
            IRQ_ENABLE();
        }
        bool bus_idle_tx=brd.slow || !brd.pa14_tx || (!(u2[3]&0x80u) && !bus_tx_ready());
        bool can_sleep=brd.host<0 && bus_idle_tx && brd.done==brd.ticks && core.tx_head==core.tx_tail &&
            (brd.slow || (brd.rx_at==((RX_SIZE-dma[23])&(RX_SIZE-1)) && brd.bus_out==((BUS_RING-dma[18])&(BUS_RING-1)) && !brd.bus_idle && !brd.host_idle));
        if(can_sleep) {
            IRQ_DISABLE();
            if(brd.done==brd.ticks && !brd.bus_idle && !brd.host_idle && !(u2[3]&0x80u)) __asm volatile("wfi");
            IRQ_ENABLE();
        }
    }
}
