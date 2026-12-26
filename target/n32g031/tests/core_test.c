/* Controller rules that a comparison with the original cannot show: damaged input,
 * limits, exhausted buffers and storage failures. */
#include <stdio.h>
#include <string.h>
#include "core.h"
#include "store.h"

static int failures;
#define CHECK(x) do { if(!(x)) { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,#x); } } while(0)
static Core c;
static Inputs quiet={.supply=0xFF,.light=0xFF,.panel={0xFF,0xFF},.knob=0xFF,.steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
static uint8_t out[TX_SIZE*2];
static unsigned out_length;

static void drain(void) { int v; out_length=0; while((v=core_host_tx(&c))>=0) if(out_length<sizeof out) out[out_length++]=(uint8_t)v; }
static void run(unsigned ms) { while(ms--) { core_tick(&c,&quiet); c.out.infrared=0; if(!(ms%50)) drain(); } }
static void bytes(const uint8_t *p, unsigned n) { while(n--) core_byte(&c,*p++); }
static unsigned pack(uint8_t *to, const uint8_t *payload, unsigned n) {
    uint8_t check=(uint8_t)(n>>8^n);
    to[0]=0x88; to[1]=0x55; to[2]=(uint8_t)(n>>8); to[3]=(uint8_t)n;
    for(unsigned i=0;i<n;++i) { to[4+i]=payload[i]; check^=payload[i]; }
    to[4+n]=check;
    return n+5;
}
static void send(const uint8_t *payload, unsigned n) { uint8_t f[400]; bytes(f,pack(f,payload,n)); }
#define SEND(...) do { const uint8_t p_[]={__VA_ARGS__}; send(p_,sizeof p_); } while(0)
static bool said(const uint8_t *payload, unsigned n) {
    uint8_t f[400]; unsigned size=pack(f,payload,n);
    for(unsigned i=0;i+size<=out_length;++i) if(!memcmp(out+i,f,size)) return true;
    return false;
}
#define SAID(...) said((const uint8_t[]){__VA_ARGS__},sizeof (const uint8_t[]){__VA_ARGS__})
static void start(void) { core_init(&c,0,"test"); quiet.acc=true; run(4000); SEND(1,0xAA,0x60); run(100); drain(); }

static void link_rules(void) {
    start();
    /* A damaged frame is dropped, and the frame hidden inside it is still found. */
    const uint8_t inner[]={0x88,0x55,0,3,1,0,0x1C,0x1E}, lead[]={0x88,0x55,0,9,0x88};
    bytes(lead,sizeof lead); bytes(inner,sizeof inner);
    const uint8_t pad[]={1,2,3}; bytes(pad,3); drain();
    CHECK(SAID(1,0,0,0x10)); CHECK(c.bad_frames>0);
    /* An unfinished frame must not hold back the next one for good. */
    const uint8_t cut[]={0x88,0x55,1,0,9}; bytes(cut,sizeof cut); run(400); SEND(1,0,0x1C); drain();
    CHECK(SAID(1,0,0,0x10));
    /* Impossible lengths. */
    const uint8_t zero[]={0x88,0x55,0,0,0}, huge[]={0x88,0x55,0xFF,0xFF,1}; bytes(zero,5); bytes(huge,5);
    SEND(1,0,0x1C); drain(); CHECK(SAID(1,0,0,0x10));
    /* Without anyone draining it, the transmit buffer keeps whole frames only. */
    for(int i=0;i<500;++i) SEND(1,0,0);
    CHECK(c.dropped>0); drain();
    unsigned at=0; while(at+5<=out_length && out[at]==0x88) at+=((unsigned)out[at+2]<<8|out[at+3])+5;
    CHECK(at==out_length);
}
/* Every opcode with every short length, then noise. Run with sanitizers. */
static void hostile_input(void) {
    uint32_t seed=1;
    for(unsigned op=0;op<256;++op) for(unsigned n=1;n<8;++n) for(unsigned v=0;v<4;++v) {
        uint8_t p[8]={(uint8_t)op}; for(unsigned i=1;i<8;++i) p[i]=(uint8_t[]){0,1,0x7F,0xFF}[v];
        if(op==0xEB) continue;
        send(p,n); drain(); CHECK(settings_valid(&c.set));
    }
    for(unsigned i=0;i<200000;++i) {
        seed=seed*1103515245u+12345u;
        uint8_t p[60]; unsigned n=1+(seed>>16)%59;
        for(unsigned k=0;k<n;++k) { seed=seed*1103515245u+12345u; p[k]=(uint8_t)(seed>>16); }
        if(i%3) send(p,n); else bytes(p,n);
        for(unsigned k=0;k<CHANNELS;++k) quiet.steering[k]=p[k%n];
        quiet.panel[i&1]=p[0]; quiet.knob=p[n-1]; quiet.acc=seed>>20&1; quiet.reverse=seed>>21&1;
        run(3); core_bus(&c,p[0]); drain(); while(core_bus_tx(&c)>=0) {}
        if(!settings_valid(&c.set)) { CHECK(false); break; }
        CHECK(c.press.key==0xFF || c.press.key<KEYS);
    }
    memset(quiet.steering,0xFF,CHANNELS); quiet.panel[0]=quiet.panel[1]=quiet.knob=0xFF; quiet.reverse=false;
}
static void limits(void) {
    start();
    SEND(0x0B,3,101); CHECK(c.set.backlight==50); SEND(0x0B,3,100); CHECK(c.set.backlight==100);
    SEND(0x32,17,6); CHECK(c.set.mode[17]==6); SEND(0x32,17,7); CHECK(c.set.mode[17]==6);
    SEND(0x67,0,0,0); SEND(0x67,0xFF,0xFF,0xFF); CHECK(c.set.baud[1]==0x96 && c.set.baud[2]==0);
    SEND(0x35,3); CHECK(c.set.steering[3][0]==0xFF);        /* Not in learning mode. */
    SEND(1,0x10,1); SEND(0x35,3); CHECK(c.set.steering[3][0]==0xFF);  /* No key held. */
    /* A running clock may wrap. */
    c.now=UINT32_MAX-500; c.since=c.off_since=c.low_since=c.ok_since=c.alive_since=c.second_at=c.now;
    c.acc=true; run(2000); CHECK(c.power==PWR_RUN); CHECK(!c.low);
}
static void power_rules(void) {
    start(); CHECK(c.out.supply==PIN_HIGH && c.out.host_power==PIN_HIGH);
    /* Cranking: the ignition line drops for less than half a second. */
    quiet.acc=false; run(450); quiet.acc=true; run(100); CHECK(c.acc && c.power==PWR_RUN && c.out.unmute==PIN_HIGH);
    /* A host that ignores every request cannot keep the unit on. */
    quiet.acc=false; run(500+30000+120000+100); CHECK(c.power==PWR_DEEP);
    CHECK(c.out.supply==PIN_LOW && c.out.host_power==PIN_LOW && c.out.power_key==PIN_LOW && c.out.sleep);
    run(600000); CHECK(c.power==PWR_DEEP);
    quiet.acc=true; run(1000); CHECK(c.power==PWR_RUN && c.out.supply==PIN_HIGH && !c.out.sleep);
    /* Settings are held back while the supply is failing. */
    start(); quiet.supply=0x20; run(1000); SEND(0x0B,3,9); bool saved=false;
    for(int i=0;i<5000;++i) { run(1); saved|=c.out.save; }
    CHECK(!saved); quiet.supply=0xFF;
    for(int i=0;i<5000;++i) { run(1); saved|=c.out.save; }
    CHECK(saved);
}

/* Flash with failures: power stops after a number of operations, and words can go bad. */
static uint8_t flash[STORE_PAGES*STORE_PAGE];
static int budget=-1; static bool torn;
uint32_t flash_read(uint32_t a) { uint32_t v; memcpy(&v,flash+(a-STORE_BASE),4); return v; }
static bool spend(void) { if(budget<0) return true; if(!budget) return false; --budget; return true; }
bool flash_erase(uint32_t a) {
    CHECK((a-STORE_BASE)%STORE_PAGE==0 && a-STORE_BASE<sizeof flash);
    if(!spend()) { if(torn) for(unsigned i=0;i<STORE_PAGE;i+=3) flash[a-STORE_BASE+i]|=0x55; torn=false; return false; }
    memset(flash+(a-STORE_BASE),0xFF,STORE_PAGE); return true;
}
bool flash_program(uint32_t a, uint32_t v) {
    CHECK(a%4==0 && a-STORE_BASE<sizeof flash && flash_read(a)==0xFFFFFFFFu);
    if(!spend()) { if(torn) { v|=0xFFFF0000u; memcpy(flash+(a-STORE_BASE),&v,4); } torn=false; return false; }
    memcpy(flash+(a-STORE_BASE),&v,4); return true;
}
static void storage(void) {
    Settings a, b, got;
    settings_default(&a); a.backlight=11;
    memset(flash,0xFF,sizeof flash); CHECK(store_load(&got)==STORE_EMPTY);
    for(uint8_t i=0;i<20;++i) { a.backlight=i; CHECK(store_save(&a)==STORE_OK); CHECK(store_load(&got)==STORE_OK && !memcmp(&a,&got,sizeof a)); }
    /* Power lost at every operation, clean or torn: always the old or the new settings. */
    b=a; b.backlight=77; b.gain=3;
    uint8_t before[sizeof flash]; memcpy(before,flash,sizeof flash);
    unsigned old=0, new=0;
    for(int half=0;half<2;++half) for(int cut=0;cut<80;++cut) {
        memcpy(flash,before,sizeof flash); budget=cut; torn=half; (void)store_save(&b); budget=-1;
        CHECK(store_load(&got)==STORE_OK);
        if(!memcmp(&got,&a,sizeof a)) ++old; else if(!memcmp(&got,&b,sizeof b)) ++new; else CHECK(false);
        CHECK(store_save(&b)==STORE_OK && store_load(&got)==STORE_OK && got.backlight==77);
    }
    CHECK(old>50 && new>10);
    /* Damage to the newest record falls back to the one before it. */
    memcpy(flash,before,sizeof flash); bool fell=false;
    for(unsigned p=0;p<STORE_PAGES;++p) {
        memcpy(flash,before,sizeof flash); flash[p*STORE_PAGE+40]^=1;
        CHECK(store_load(&got)==STORE_OK); fell|=got.backlight==18; CHECK(got.backlight==18 || got.backlight==19);
    }
    CHECK(fell);
    /* Complete records of another version are never erased. */
    memset(flash,0xFF,sizeof flash);
    for(unsigned i=0;i<STORE_PAGES;++i) store_save(&a);
    memcpy(before,flash,sizeof flash);
    /* Same record layout with version 2 and a matching CRC, made with a separate bitwise CRC. */
    for(unsigned p=0;p<STORE_PAGES;++p) {
        uint8_t *q=flash+p*STORE_PAGE; q[6]=2; uint32_t crc=UINT32_MAX;
        for(unsigned i=4;i<12+sizeof a;++i) { crc^=q[i]; for(int k=0;k<8;++k) crc=crc>>1^(crc&1 ? 0xEDB88320u : 0); }
        crc=~crc; memcpy(q+12+sizeof a,&crc,4);
    }
    memcpy(before,flash,sizeof flash);
    CHECK(store_load(&got)==STORE_EMPTY); CHECK(store_save(&a)==STORE_FOREIGN); CHECK(!memcmp(before,flash,sizeof flash));
}
static void extensions(void) {
    Inputs saved_quiet=quiet;
    quiet=(Inputs){.acc=true, .supply=200, .light=200, .panel={0xFF,0xFF}, .knob=0xFF, .steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
    core_init(&c,0,"OpenFYT-ext");
    run(2500);
    CHECK(c.power==PWR_RUN);
    /* F1 01: crank-dip ride-through (2.0 s) + crank instant mute + thermal fan (65/55 C). */
    SEND(0xF1,1,2,20);                           /* crank_ds = 20 (2.0 s) */
    SEND(0xF1,1,4,65);                           /* fan_on_c = 65 */
    SEND(0xF1,1,5,55);                           /* fan_off_c = 55 */
    SEND(0xF1,1,8,15);                           /* night_floor = 15 */
    SEND(0xF1,1,9,2);                            /* fade_ms_10 = 2 (20 ms/step) */
    SEND(0xF1,1,11,5);                           /* dblclick_ds = 5 (500 ms) */
    SEND(0xF1,1,16,POLICY_GAMMA|POLICY_CRANK_MUTE);
    /* Host up so unmute can engage. */
    SEND(0x01,0xAA,0x60);
    run(1000);
    CHECK(c.out.unmute==PIN_HIGH);
    /* 1.2 s crank dip: instant mute engages, but low-supply shutdown does NOT trigger (ride-through 2.0 s). */
    quiet.supply=40; run(1200);
    CHECK(!c.low && c.out.unmute==PIN_LOW);
    quiet.supply=200; run(50);
    CHECK(!c.low && c.out.unmute==PIN_HIGH);
    /* Closed-loop thermal fan: fail-safe ON before first temp, 50 C -> off, 70 C -> on, 50 C -> off, 60 s silence -> fail-safe on. */
    run(1); CHECK(c.out.fan==PIN_HIGH);
    SEND(0xF1,2,50); run(1); CHECK(c.out.fan==PIN_LOW);
    SEND(0xF1,2,70); run(1); CHECK(c.out.fan==PIN_HIGH);
    SEND(0xF1,2,50); run(1); CHECK(c.out.fan==PIN_LOW);
    SEND(0xF1,2,40); run(60005); CHECK(c.out.fan==PIN_HIGH);
    /* Invalid partial low_off (> default low_on=70), reserved offset, and unknown flags are rejected. */
    SEND(0xF1,1,0,100); CHECK(c.set.policy.low_off==0);
    SEND(0xF1,1,17,1); CHECK(c.set.policy.reserved[0]==0);
    SEND(0xF1,1,16,0x80); CHECK(c.set.policy.flags==(POLICY_GAMMA|POLICY_CRANK_MUTE));
    /* Persistent ACC grace survives 0x7F 0x00 0x00 reset. */
    SEND(0xF1,1,3,45); CHECK(c.off_limit==45000u);
    SEND(0x7F,0,0); CHECK(c.off_limit==45000u);
    /* Custom RGB + night dimming (light < 128). */
    SEND(0xF1,3,200,100,50,50);
    quiet.light=200; run(1);
    CHECK(c.out.color[0]==200 && c.out.color[1]==100 && c.out.color[2]==50);
    quiet.light=80; run(1);
    CHECK(c.out.color[0]==100 && c.out.color[1]==50 && c.out.color[2]==25);
    /* Gamma backlight + night floor (set backlight 10, night_floor 15 -> bl_shown fades toward 15, gamma=2). */
    SEND(0x0B,3,10); run(2000);
    CHECK(c.bl_shown==15 && c.out.backlight==2);
    /* Steering double-click (34 k 3) when pressed twice within dblclick_ds (500 ms). */
    SEND(0x01,0x10,1); run(50);
    quiet.steering[0]=0x40; run(50); SEND(0x35,4); run(50);
    quiet.steering[0]=0xFF; SEND(0x01,0x10,0); run(250);
    drain();
    quiet.steering[0]=0x40; for(int i=0;i<40;++i) core_tick(&c,&quiet);
    quiet.steering[0]=0xFF; for(int i=0;i<40;++i) core_tick(&c,&quiet);
    quiet.steering[0]=0x40; for(int i=0;i<40;++i) core_tick(&c,&quiet);
    quiet.steering[0]=0xFF; for(int i=0;i<40;++i) core_tick(&c,&quiet);
    drain();
    CHECK(SAID(0x34,4,1) && SAID(0x34,4,3));
    /* F2 live diag, F3 black-box, F4 features & policy reset (and none spoof trial heard). */
    c.heard=0; drain();
    SEND(0xF2); SEND(0xF3); SEND(0xF4,2);
    CHECK(c.heard==0);
    drain();
    CHECK(SAID(0xF2,1,200,80,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,1,0x3F,2,40,0,0,0,0,0,0,0,0,0,0,1,0x80));
    CHECK(out_length>40);
    /* mute_lead_ds extends reboot mute lead time past T_SHUTDOWN (1.0 s -> 1.5 s). */
    SEND(0xF1,1,6,15);
    SEND(0x01,0xAA,0x5D);
    run(1200); CHECK(c.power==PWR_RUN && c.out.unmute==PIN_LOW);
    run(400); CHECK(c.power==PWR_OFF);
    /* Re-init and verify F4 01 policy reset. */
    SEND(0xF4,1);
    CHECK(c.set.policy.crank_ds==0 && c.set.policy.fan_on_c==0 && c.set.policy.mute_lead_ds==0 && c.set.policy.rgb[0]==0xFF);
    /* Hardware emergency bootloader chord during first 3 s of boot. */
    Settings s; settings_default(&s); s.policy.flags=POLICY_HW_RECOVERY;
    core_init(&c,&s,"OpenFYT-chord");
    quiet.panel[0]=0x10; quiet.panel[1]=0x10;
    run(1600);
    CHECK(c.out.bootloader);
    quiet=saved_quiet;
}
static void host_outputs(void) {
    Inputs saved_quiet=quiet;
    quiet=(Inputs){.acc=true, .supply=200, .light=200, .panel={0xFF,0xFF}, .knob=0xFF, .steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
    core_init(&c,0,"OpenFYT-out");
    run(3000);
    CHECK(c.out.panel==PIN_HIGH && c.out.amp==PIN_LOW && c.out.ant==PIN_LOW && c.out.camera==PIN_HIGH);
    SEND(0x01,0,0); run(2);
    CHECK(c.out.panel==PIN_LOW);
    drain();
    SEND(0x01,0,0x97); run(2);
    CHECK(c.out.panel==PIN_HIGH && SAID(0x01,0,0x96,1) && SAID(0x01,0,0x13,0));
    SEND(0x01,0,0x96); run(2);
    CHECK(c.out.panel==PIN_LOW && SAID(0x01,0,0x96,0) && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0xC7); run(2);
    CHECK(c.out.panel==PIN_HIGH && SAID(0x01,0,0x13,0));
    SEND(0x01,0,0xC6); run(2);
    CHECK(c.out.panel==PIN_LOW && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0x57); run(2);
    CHECK(c.out.amp==PIN_HIGH && SAID(0x01,0,0x56,1));
    SEND(0x01,0,0x56); run(2);
    CHECK(c.out.amp==PIN_LOW && SAID(0x01,0,0x56,0));
    SEND(0x01,0,0x63); run(2);
    CHECK(c.out.ant==PIN_HIGH && SAID(0x01,0,0x62,1));
    SEND(0x01,0,0x62); run(2);
    CHECK(c.out.ant==PIN_LOW && SAID(0x01,0,0x62,0));
    SEND(0x01,0,0xC5); run(2);
    CHECK(c.out.camera==PIN_LOW && SAID(0x01,0,0x23,3) && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0xC4); run(2);
    CHECK(c.out.camera==PIN_HIGH && SAID(0x01,0,0x23,2));
    SEND(0x01,0,0x10); run(2);
    CHECK(SAID(0x01,1,0x10,0) && SAID(0x01,0,4,0));
    SEND(0x01,0,0x1A); run(2);
    CHECK(SAID(0x01,0,0xFD,0x82) && SAID(0x01,0,4,0x15));
    SEND(0x01,0,0x53); run(2); CHECK(c.beep_off && SAID(0x01,0,0x30,0));
    SEND(0x01,0,0x54); run(2); CHECK(!c.beep_off && SAID(0x01,0,0x30,1));
    SEND(0x01,0,0x43); run(2); CHECK(SAID(0x01,0,0x24,1));
    SEND(0x01,0,0x42); run(2); CHECK(SAID(0x01,0,0x24,0));
    SEND(0x01,0,0xDC); run(2); CHECK((c.set.bits[1]&0x80) && SAID(0x0C,15,1));
    SEND(0x01,0,0xDB); run(2); CHECK(!(c.set.bits[1]&0x80) && SAID(0x0C,15,0));
    SEND(0x01,0,0xA3); run(2); CHECK(c.out.acc_out==PIN_LOW);
    run(12); CHECK(c.out.acc_out==PIN_HIGH);
    SEND(0x0D,26,12,26,19,35,58);
    CHECK(c.rtc_set && c.rtc[0]==26 && c.rtc[3]==19 && c.rtc[4]==35);
    /* RTC ticks forward and activates night_floor inside 19:00..07:00 window even when light >= 128. */
    SEND(0xF1,1,8,20); SEND(0x0B,3,10);
    run(2100);
    CHECK(c.rtc[4]==36 && c.out.backlight==20);
    SEND(0x0D,26,12,26,12,0,0); run(2);
    CHECK(c.out.backlight==10);
    SEND(0x01,0xAA,0x60); run(2);
    CHECK(c.out.unmute==PIN_HIGH);
    SEND(0x01,0xAA,0x71); run(2);
    CHECK(c.out.unmute==PIN_LOW);
    run(2950);
    CHECK(c.out.unmute==PIN_HIGH);
    /* CANbus RX flushes immediately on complete 0x2E / 0x5A 0xA5 frames, within 6 ms on unknown, and on IDLE. */
    drain();
    core_bus(&c,0x2E); core_bus(&c,0x20); core_bus(&c,0x02);
    core_bus(&c,0x01); core_bus(&c,0x00); core_bus(&c,0xDC);
    drain();
    CHECK(SAID(0xE9,0x2E,0x20,0x02,0x01,0x00,0xDC));
    core_bus(&c,0x5A); core_bus(&c,0xA5); core_bus(&c,0x01); core_bus(&c,0x11); core_bus(&c,0x22); core_bus(&c,0x33);
    drain();
    CHECK(SAID(0xE9,0x5A,0xA5,0x01,0x11,0x22,0x33));
    core_bus(&c,0xAA); core_bus(&c,0xBB);
    core_bus_flush(&c); drain();
    CHECK(SAID(0xE9,0xAA,0xBB) && c.bus_rx_bytes==14);
    /* Single-byte 0xFF ACK flushes immediately so a following 0x2E frame stays aligned. */
    core_bus(&c,0xFF); core_bus(&c,0x2E); core_bus(&c,0x20); core_bus(&c,0x01); core_bus(&c,0x05); core_bus(&c,0xD9);
    drain();
    CHECK(SAID(0xE9,0xFF) && SAID(0xE9,0x2E,0x20,0x01,0x05,0xD9));
    /* core_bus_reset discards partial bytes without emitting 0xE9. */
    core_bus(&c,0x2E); core_bus(&c,0x20); core_bus_reset(&c); core_bus_flush(&c); drain();
    CHECK(out_length==0);
    /* Core.bus_tx uint16_t wraparound across 65535 -> 0 with >200 bytes queued (BUS_SIZE=256). */
    c.bus_head=65450; c.bus_tail=65300;
    for(uint16_t i=65300;i<65450;++i) c.bus_tx[i&(BUS_SIZE-1)]=(uint8_t)(i&0xFF);
    uint8_t wrap_in[100];
    for(unsigned i=0;i<100;++i) wrap_in[i]=(uint8_t)((65450u+i)&0xFF);
    {
        uint8_t cmd[101]; cmd[0]=0xE9;
        for(unsigned i=0;i<100;++i) cmd[1+i]=wrap_in[i];
        send(cmd,sizeof cmd);
    }
    bool wrap_ok=true;
    for(unsigned i=0;i<250;++i) {
        int v=core_bus_tx(&c);
        if(v!=((65300u+i)&0xFF)) wrap_ok=false;
    }
    CHECK(wrap_ok && core_bus_tx(&c)==-1);
    /* EVT_BUS_ERR also triggers on bus_ovf (not only bus_fe). */
    c.bus_fe_logged=false; c.health.bus_fe=0; c.health.bus_ovf=2;
    run(1);
    CHECK(c.bus_fe_logged);
    c.health.bus_ovf=0;
    /* 01 7A persists in Settings and resets on 0x61 protocol change. */
    SEND(0x01,0x7A,5); run(2);
    CHECK(c.set.can_opt==5 && SAID(0x01,0,0x7A,5));
    SEND(0x61,0x12,0x34); run(2);
    CHECK(c.set.can_opt==0 && SAID(0x01,0,0x7A,0));
    quiet=saved_quiet;
}
int main(void) {
    link_rules(); limits(); power_rules(); storage(); start(); hostile_input(); extensions(); host_outputs();
    if(failures) printf("%d failures\n",failures); else puts("core and storage: ok");
    return failures!=0;
}
