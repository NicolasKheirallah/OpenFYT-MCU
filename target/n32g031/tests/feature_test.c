/* Drives the controller with a random day of input and prints a running hash of everything
 * it does. CMake builds this once with every optional part and once for each way to leave
 * parts out, and feature_test.py requires the same output from all of them.
 *
 * A build without a part starts with settings stored for it, some of them damaged. The full
 * build starts without. The output is therefore equal only if what is stored for a missing
 * part has no effect. With an argument naming a part, the full build gets those settings
 * too, which must change the output. Otherwise the input would not exercise that part. */
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include "power_mgr.h"

enum { SEEDS=24, STEPS=260 };
static Core c;
static Inputs in;
static uint32_t rng, hash;
static unsigned failures;

#define CHECK(x) do { if(!(x)) { ++failures; printf("%d: %s\n",__LINE__,#x); } } while(0)
static uint32_t next(uint32_t below) {
    rng^=rng<<13; rng^=rng>>17; rng^=rng<<5;
    return (rng>>8)%below;
}
static void mix(uint32_t v) { for(unsigned i=0;i<4;++i) { hash^=v>>i*8&0xFFu; hash*=16777619u; } }
static void send(const uint8_t *p, unsigned n) {
    uint8_t check=(uint8_t)(n>>8^n);
    const uint8_t head[]={0x88,0x55,(uint8_t)(n>>8),(uint8_t)n};
    for(unsigned i=0;i<sizeof head;++i) core_byte(&c,head[i]);
    for(unsigned i=0;i<n;++i) { core_byte(&c,p[i]); check^=p[i]; }
    core_byte(&c,check);
}
#define SEND(...) send((const uint8_t[]){__VA_ARGS__},sizeof (const uint8_t[]){__VA_ARGS__})

static void outputs(void) {
    const Outputs *o=&c.out;
    const uint32_t all[]={o->supply,o->host_power,o->power_key,o->camera,o->unmute,o->panel,o->acc_out,o->fan,o->gain0,
        o->gain1,o->antenna,o->amp,o->mute,o->beep,o->sleep,o->bootloader,o->backlight,o->color[0],o->color[1],
        o->color[2],o->baud,o->bus_uart_mode,o->bus_pa14_low_sleep,o->bus_wake_exti,o->sleep_adc_s,o->infrared,c.power};
    static uint32_t last[sizeof all/sizeof *all];
    for(unsigned i=0;i<sizeof all/sizeof *all;++i) if(all[i]!=last[i] || !c.now) { mix(c.now); mix(i); mix(all[i]); last[i]=all[i]; }
}
/* A host that reports itself and agrees to suspend, as long as it has power. */
static void tick(bool host) {
    static const uint8_t ask[]={0x88,0x55,0,4,1,0,0x89}, reply[]={0x5F,0x61,0x62};
    static unsigned matched;
    uint8_t answer=0;
    core_tick(&c,&in);
    in.supply_sampled=false; in.bus_wake=false;
    outputs();
    c.out.infrared=0; c.out.bootloader=false;
    for(int v;(v=core_host_tx(&c))>=0;) {
        mix(c.now); mix((uint32_t)v);
        if(matched==sizeof ask) { if(v>=0x53 && v<=0x55) answer=reply[v-0x53]; matched=0; }
        else matched=v==ask[matched] ? matched+1 : v==ask[0];
    }
    for(int v;(v=core_bus_tx(&c))>=0;) { mix(~c.now); mix((uint32_t)v); }
    if(c.baud_hold && core_baud_due(&c)) core_baud_applied(&c);
    if(c.out.save) { c.out.save=false; mix(0x5A5A); core_saved(&c,true); }
    if(!host || c.out.host_power!=PIN_HIGH) return;
    if(answer) SEND(1,0xAA,answer);
    if(!(c.now%2000)) SEND(1,0xAA,0x60);
}
static void can_frame(void) {
    static const uint8_t lead[][2]={{0x2E,0},{0x5A,0xA5},{0xAA,0x55},{0x55,0xAA},{0xA5,0x5A},{0xFD,0},{0xFF,0}};
    uint8_t f[24];
    unsigned kind=next(7), len=1+next(8), n=0, from=1;
    uint8_t type=(uint8_t)(0x20+next(3)), sum=0;
    f[n++]=lead[kind][0];
    if(kind==6) { core_bus(&c,f[0]); return; }
    if(kind==5) { len+=3; f[n++]=(uint8_t)len; f[n++]=type; len-=3; }
    else if(!kind) { f[n++]=type; f[n++]=(uint8_t)len; }
    else {
        bool swap=kind>1 && next(2);
        f[n++]=lead[kind][1]; from=2;
        f[n++]=swap ? type : (uint8_t)len; f[n++]=swap ? (uint8_t)len : type;
    }
    for(unsigned i=0;i<len;++i) f[n++]=(uint8_t)next(3);
    for(unsigned i=from;i<n;++i) sum=(uint8_t)(sum+f[i]);
    f[n++]=kind==5 ? sum : !kind ? (uint8_t)~sum : (uint8_t)(sum-1);
    if(!next(6)) f[next(n)]^=(uint8_t)(1u<<next(8));
    if(!next(8)) n=1+next(n);
    for(unsigned i=0;i<n;++i) core_bus(&c,f[i]);
}
static void command(void) {
    static const uint8_t ops[]={0x01,0x01,0x01,0x06,0x0A,0x0B,0x0C,0x0D,0x30,0x32,0x35,0x61,0x76,0x7C,0x7E,0x7F,
        0xB6,0xC1,0xC2,0xC5,0xE6,0xE7,0xE9,0xE9,0xF0,0xF1,0xF1,0xF2,0xF3};
    static const uint8_t policy[]={0,1,2,3,4,5,6,7,8,9,10,11,15,16,17,18,19,20,21,22,23,24,25,26,27};
    static const uint8_t states[]={0x00,0x11,0x12,0x13,0x1C,0x20,0x50,0x52,0x57,0x58,0x70,0x71,0x72,0x81,0x82};
    static const uint8_t maintenance[]={3,5,8,11};
    uint8_t p[8];
    switch(next(10)) {
    case 0: SEND(1,0,states[next(sizeof states)]); return;
    case 1: SEND(1,0xAA,states[next(sizeof states)]); return;
    case 2: SEND(0xF1,1,policy[next(sizeof policy)],(uint8_t)next(24)); return;
    case 3: SEND(0xF1,6,(uint8_t)next(64),(uint8_t)next(3),(uint8_t)next(100)); return;
    case 4: SEND(0xF4,maintenance[next(sizeof maintenance)]); return;
    case 5: { static const uint8_t bauds[][3]={{0,0x96,0},{0,0x4B,0},{1,0xC2,0},{0,4,0xB0}};
        const uint8_t *b=bauds[next(4)]; SEND(0x67,b[0],b[1],b[2]); return; }
    default: break;
    }
    unsigned n=1+next(sizeof p);
    p[0]=ops[next(sizeof ops)];
    for(unsigned i=1;i<n;++i) p[i]=(uint8_t)(next(3) ? next(8) : next(256));
    send(p,n);
}
static void step(void) {
    static const uint8_t levels[]={200,200,200,200,140,90,72,66,60,40,0};
    switch(next(12)) {
    case 0: in.acc=!in.acc; break;
    case 1: in.reverse=!in.reverse; break;
    case 2: in.handbrake=!in.handbrake; break;
    case 3: in.supply=levels[next(sizeof levels)]; in.supply_sampled=true; break;
    case 4: in.light=(uint8_t)next(256); break;
    case 5: case 6: in.steering[0]=next(3) ? (uint8_t)(20+20*next(4)) : 255; break;
    case 7: in.bus_wake=true; break;
    case 8: c.health.bus_fe=(uint16_t)(c.health.bus_fe+next(20)); break;
    case 9: command(); break;
    default: for(unsigned i=next(5);i<5;++i) can_frame();
    }
}
/* What an earlier, larger build could have left in flash. */
static void store_macros(Settings *s) {
    for(uint8_t i=0;i<4;++i) s->macros[i]=(Macro){i,TRIGGER_SHORT,MACRO_REMAP,(uint8_t)(i+8)};
}
static void store_can(Settings *s) {
    s->can_cfg=(CanConfig){.profile=CAN_PROF_AUTO, .uart_mode=CAN_UART_8E1, .auto_ack_ms=1, .flags=CAN_FLAGS_ALL, .silent_s=3,
        .rules={{0,0x20,0,0,1,CAN_SIG_REVERSE,0,0},{0,0x21,0,0,1,CAN_SIG_SWC,3,1}},
        .filters={{0x22,CAN_FILT_DROP,0,0},{0x20,CAN_FILT_DEDUP,20,0}}};
}
static void store_power(Settings *s) { power_policy_profile(&s->power_cfg,PWR_PROF_ECONOMY); }

int main(int argc, char **argv) {
    const char *extra=argc>1 ? argv[1] : "";
    for(unsigned seed=1;seed<=SEEDS;++seed) {
        Settings s, before;
        rng=seed*2654435761u; hash=2166136261u;
        settings_default(&s);
        for(unsigned k=0;k<4;++k) { s.steering[k][0]=(uint8_t)(20+20*k); s.mode[k]=(uint8_t)next(4); }
        if(!FEATURE_MACROS || !strcmp(extra,"macros")) store_macros(&s);
        if(!FEATURE_CAN || !strcmp(extra,"can")) store_can(&s);
        if(!FEATURE_POWER || !strcmp(extra,"power")) store_power(&s);
        if(seed%2) {                             /* Damaged, or written by a build with other limits. */
            if(!FEATURE_MACROS) s.macros[0].action=200;
            if(!FEATURE_CAN) { s.can_cfg.profile=200; s.can_cfg.rules[5].target=99; }
            if(!FEATURE_POWER) { s.power_cfg.version=77; s.power_cfg.sleep_mode=SLEEP_MODE_IMMEDIATE; }
        }
        CHECK(settings_valid(&s));
        before=s;
        core_init(&c,&s,"test");
        in=(Inputs){.acc=true,.supply=200,.light=200,.panel={255,255},.knob=255,.steering={255,255,255,255,255,255}};
        bool host=seed%8!=0;
        unsigned pace=seed%3 ? 400 : 6000;       /* Long gaps reach sleep and deep sleep. */
        for(unsigned i=0;i<STEPS;++i) {
            for(unsigned ms=next(pace);ms;--ms) tick(host);
            step();
            if(!((i+1)%65)) printf("%u.%u %lu %08lx\n",seed,i+1,(unsigned long)c.now,(unsigned long)hash);
        }
        /* Settings for a missing part are kept for a later build that has it. */
        if(!FEATURE_MACROS) CHECK(!memcmp(before.macros,c.set.macros,sizeof before.macros));
        if(!FEATURE_CAN) CHECK(!memcmp(&before.can_cfg,&c.set.can_cfg,sizeof before.can_cfg));
        if(!FEATURE_POWER) CHECK(!memcmp(&before.power_cfg,&c.set.power_cfg,sizeof before.power_cfg));
    }
    return failures!=0;
}
