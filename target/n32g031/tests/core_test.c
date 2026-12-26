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
/* Without collecting what is sent, which the next drain() then returns in one piece. */
static void ticks(unsigned ms) { while(ms--) core_tick(&c,&quiet); }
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
    CHECK(SAID(1,0,0,0x11));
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
        run(3); c.set.policy.flags=i&64 ? POLICY_BUS_CHECK : 0;
        for(unsigned k=0;k<n;++k) core_bus(&c,p[k]);
        CHECK(c.bus_frame<=c.bus_length && c.bus_length<sizeof c.bus_rx); drain(); while(core_bus_tx(&c)>=0) {}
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
static void sound_and_lines(void) {
    /* A handbrake line that has not settled yet never counts as on. */
    Settings s; settings_default(&s); s.lines=LINE_HANDBRAKE; core_init(&c,&s,"test"); CHECK(!c.handbrake);
    /* Silent until the host has asked for the full state, then audible without a command. */
    start(); run(8000); CHECK(c.out.mute==PIN_HIGH);
    SEND(1,0,0x63); drain(); CHECK(!SAID(1,0,0x62,1) && c.out.antenna==PIN_LOW);   /* Not ready yet. */
    SEND(1,0,0); run(2900); CHECK(c.out.mute==PIN_HIGH); run(200); CHECK(c.out.mute==PIN_LOW);
    /* The host's silence holds until it is lifted. */
    SEND(1,0,0xA2); run(1); CHECK(c.out.mute==PIN_HIGH); run(20000); CHECK(c.out.mute==PIN_HIGH);
    SEND(1,0,0); drain(); CHECK(SAID(1,0,0,4)); run(10000); CHECK(c.out.mute==PIN_HIGH);
    SEND(1,0,0xA0); run(1); CHECK(c.out.mute==PIN_LOW);
    /* Cranking: a dip too short to restart anything silences at once and heals on its own. */
    quiet.acc=false; run(1); CHECK(c.out.mute==PIN_HIGH); run(200); quiet.acc=true; run(4200);
    CHECK(c.out.mute==PIN_LOW && c.power==PWR_RUN);
    /* While the host wants silence, a dip does not lift it. */
    SEND(1,0,0xA2); quiet.acc=false; run(200); quiet.acc=true; run(20000); CHECK(c.out.mute==PIN_HIGH);
    SEND(1,0,0xA0); run(4200); CHECK(c.out.mute==PIN_LOW);
    /* Antenna and amplifier follow their settings, and no others change. */
    SEND(1,0,0x63); SEND(1,0,0x57); run(1);
    CHECK(c.out.antenna==PIN_HIGH && c.out.amp==PIN_HIGH && c.set.lines==(LINE_ANTENNA|LINE_AMP));
    SEND(1,0,0x62); SEND(1,0,0x56); run(1);
    CHECK(c.out.antenna==PIN_LOW && c.out.amp==PIN_LOW && !c.set.lines);
    /* A repeated state request does not restart the amplifier's wait or switch it off. */
    start(); SEND(1,0,0); SEND(1,0,0x57); run(4000); SEND(1,0,0); run(2400); CHECK(c.out.amp==PIN_LOW);
    run(200); CHECK(c.out.amp==PIN_HIGH); SEND(1,0,0); run(10); CHECK(c.out.amp==PIN_HIGH);
    SEND(1,0,0x56);
    /* The idle source silences for 1.9 s. */
    run(8000); SEND(1,0,0x10); run(1800); CHECK(c.out.mute==PIN_HIGH); run(200); CHECK(c.out.mute==PIN_LOW);
    /* Off before the amplifier may come on: it must stay off. */
    SEND(1,0,0x57); SEND(1,0,0); SEND(1,0,0x56); run(10000); CHECK(c.out.amp==PIN_LOW);
    /* An early state request does not lift the mute at 10 s. The next command does. */
    start(); SEND(1,0,0); run(12000); CHECK(c.out.mute==PIN_HIGH); SEND(1,0,0xA0); run(1); CHECK(c.out.mute==PIN_LOW);
    /* The start notice goes out once: the host may reset its volume on it. */
    start(); SEND(1,0,0); drain(); CHECK(SAID(1,0,0x11,0xDD));
    SEND(1,0,0); drain(); CHECK(SAID(1,0,0x96,0) && !SAID(1,0,0x11,0xDD));
    /* Handbrake: on unless the setting is on and the line says otherwise. */
    quiet.handbrake=false; run(200); drain(); CHECK(!SAID(1,0,6,0));
    SEND(1,0,0x43); drain(); CHECK(SAID(1,0,6,0));
    quiet.handbrake=true; run(48); CHECK(!c.handbrake); run(4); CHECK(c.handbrake && SAID(1,0,6,1));
    quiet.handbrake=false; run(52); CHECK(!c.handbrake && SAID(1,0,6,0));
    SEND(1,0,0x42); drain(); CHECK(!c.set.lines);
    /* Asleep the lines are let go and the mute line rests low. */
    SEND(1,0,0x63); SEND(1,0,0x57);
    quiet.acc=false; run(500+30000+120000+100);
    CHECK(c.out.sleep && c.out.antenna==PIN_RELEASED && c.out.amp==PIN_RELEASED && c.out.mute==PIN_LOW);
    quiet.acc=true; run(6000); CHECK(c.out.mute==PIN_HIGH && c.out.amp==PIN_LOW && c.out.antenna==PIN_HIGH);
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
    quiet.supply=200; run(50); CHECK(c.out.unmute==PIN_LOW);
    run(300);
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
    CHECK(SAID(0xF2,1,200,80,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,9,0x3F,2,40,0,0,0,0,0,0,0,0,0,0,1,0x80,
        0,0,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0, 0,0,0,0, 0,0, 0,0, 0,0, 0, 0,0));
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
    CHECK(c.out.panel==PIN_HIGH && c.out.amp==PIN_LOW && c.out.antenna==PIN_LOW && c.out.camera==PIN_HIGH);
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
    /* A short reverse is still reported once its delay is over. */
    quiet.reverse=true; run(600); quiet.reverse=false; run(1800); CHECK(!SAID(0x01,0,4,0x0E));
    for(unsigned i=0;i<200 && !SAID(0x01,0,4,0x0E);++i) { core_tick(&c,&quiet); drain(); }
    CHECK(SAID(0x01,0,4,0x0E));
    /* A panel lit with C7 goes dark at the next camera change. One lit with 97 stays lit. */
    SEND(0x01,0,0xC7); run(2); drain();
    SEND(0x01,0,0xC5); run(2);
    CHECK(c.out.panel==PIN_LOW && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0x97); run(2); drain();
    SEND(0x01,0,0xC4); run(2);
    CHECK(c.out.panel==PIN_HIGH && SAID(0x01,0,0x13,0) && !SAID(0x01,0,0x12,0));
    drain(); SEND(0x01,0,0); run(2);
    CHECK(c.out.panel==PIN_HIGH && SAID(0x01,0,0x96,1));
    /* Low supply: dark after a delay, lit again by itself. */
    quiet.supply=0x30; run(1400); CHECK(c.out.panel==PIN_HIGH);
    run(400); CHECK(c.out.panel==PIN_LOW);
    quiet.supply=200; run(1400); CHECK(c.out.panel==PIN_HIGH);
    /* It also outlasts a restart of the host. */
    SEND(0x01,0xAA,0x60); run(100); SEND(0x01,0,0); run(100); SEND(0x01,0xAA,0x70); run(900); CHECK(c.out.panel==PIN_HIGH);
    run(9500); CHECK(c.out.panel==PIN_HIGH && c.power==PWR_RUN);
    SEND(0x01,0xAA,0x60); run(100); SEND(0x01,0,0); run(100); CHECK(c.out.panel==PIN_HIGH);
    SEND(0x01,0,0x96); run(2); CHECK(c.out.panel==PIN_LOW);
    /* One lit with C7 goes dark with the host, not a second earlier. */
    SEND(0x01,0,0xC7); run(2); SEND(0x01,0xAA,0x70); run(900); CHECK(c.out.panel==PIN_HIGH);
    run(200); CHECK(c.out.panel==PIN_LOW);
    run(9500); SEND(0x01,0xAA,0x60); run(100); SEND(0x01,0,0); run(100); CHECK(c.out.panel==PIN_LOW);
    run(4600);                                   /* The amplifier waits after the state request. */
    SEND(0x01,0,0x57); run(2);
    CHECK(c.out.amp==PIN_HIGH && SAID(0x01,0,0x56,1));
    SEND(0x01,0,0x56); run(2);
    CHECK(c.out.amp==PIN_LOW && SAID(0x01,0,0x56,0));
    SEND(0x01,0,0x63); run(2);
    CHECK(c.out.antenna==PIN_HIGH && SAID(0x01,0,0x62,1));
    SEND(0x01,0,0x62); run(2);
    CHECK(c.out.antenna==PIN_LOW && SAID(0x01,0,0x62,0));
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
    /* 01 00 05 toggles mute (stock behavior): 1st mutes, 01 AA 60 keepalive does not override user mute, 2nd unmutes. */
    drain(); SEND(0x01,0,0x05); run(2);
    CHECK(c.out.unmute==PIN_LOW && SAID(0x01,0,0,2));
    SEND(0x01,0xAA,0x60); run(20);
    CHECK(c.out.unmute==PIN_LOW);
    drain(); SEND(0x01,0,0x05); run(2);
    CHECK(SAID(0x01,0,0,3));
    run(950);
    CHECK(c.out.unmute==PIN_HIGH);
    /* Pop-free AMP_CON (PB13) sequencing + POLICY_AMP_ALWAYS_ON + POLICY_REV_MUTE + temp_mute_ds + beep_ms_10. */
    SEND(0x01,0,0x56); run(2); CHECK(c.out.amp==PIN_LOW);
    SEND(0xF1,1,17,4); SEND(0xF1,1,18,3); SEND(0xF1,1,19,5); SEND(0xF1,1,20,2);
    SEND(0xF1,1,16,POLICY_AMP_ALWAYS_ON|POLICY_REV_MUTE);
    /* amp_on_ds=4 (400 ms): turning AMP ON holds PB6 muted for 400 ms then unmutes. */
    SEND(0x01,0,0x57); run(200);
    CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_LOW);
    run(250);
    CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
    /* amp_off_ds=3 (300 ms): turning AMP OFF mutes PB6 immediately, keeps PB13 HIGH for 300 ms, then drops PB13. */
    SEND(0x01,0,0x56); run(150);
    CHECK(c.out.unmute==PIN_LOW && c.out.amp==PIN_HIGH);
    run(200);
    CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_HIGH);
    /* POLICY_REV_MUTE: reverse mutes PB6 immediately, unmutes when reverse clears. */
    quiet.reverse=true; run(20); CHECK(c.out.unmute==PIN_LOW);
    quiet.reverse=false; run(20); CHECK(c.out.unmute==PIN_HIGH);
    /* temp_mute_ds=5 (500 ms): 01 AA 71 mutes for 500 ms instead of stock 2900 ms. */
    SEND(0x01,0xAA,0x71); run(200); CHECK(c.out.unmute==PIN_LOW);
    run(350); CHECK(c.out.unmute==PIN_HIGH);
    /* beep_ms_10=2 (20 ms). A mute does not silence the buzzer, 01 00 53 does. */
    SEND(0x01,0,0x52); run(10); CHECK(c.out.beep);
    run(15); CHECK(!c.out.beep);
    SEND(0xF4,1); run(2);
    /* Sound sources are reported when they change. A call is reported when it starts and ends. */
    SEND(0x01,0,0x1B); run(2); drain(); SEND(0x01,0,0x1B); run(2); CHECK(!SAID(0x01,0,4,0x0E));
    drain(); SEND(0x01,0,0x12); run(2); CHECK(SAID(0x01,0,4,1) && !SAID(0x01,0,0,0x11));
    drain(); SEND(0x01,0,0x12); run(2); CHECK(!SAID(0x01,0,4,1));
    drain(); SEND(0x01,0,0x1B); run(2); CHECK(SAID(0x01,0,4,0x0E));
    drain(); SEND(0x01,0,0x1C); run(2); CHECK(SAID(0x01,0,0,0x10));
    drain(); SEND(0x01,0,0x1E); run(2); CHECK(SAID(0x01,0,4,7) && SAID(0x01,0,0,0x11));
    SEND(0x01,0,0x1C); drain(); SEND(0x01,0,0x1C); run(2); CHECK(SAID(0x01,0,0,0x11) && SAID(0x01,0,0x10,7));
    SEND(0x01,0,0x1E);
    SEND(0x01,0,0x1B);
    /* announce() reports live amp_on state (01 00 56 01) instead of hardcoded 0. */
    SEND(0x01,0,0x57); run(2); CHECK(c.out.amp==PIN_HIGH);
    drain(); SEND(0x01,0,0); run(2); CHECK(SAID(0x01,0,0x56,1));
    /* PA13: 76 n silences for a moment. 05 and 35 leave it alone, and silence the host asked for stays. */
    run(9000); CHECK(c.out.mute==PIN_LOW);
    SEND(0x76,1,0); run(2); CHECK(c.out.mute==PIN_HIGH);
    run(20); CHECK(c.out.mute==PIN_LOW);
    SEND(0x01,0,5); run(1500); CHECK(c.out.mute==PIN_LOW);
    SEND(0x01,0,5); run(1000);
    SEND(0x01,0,0xA2); run(2); CHECK(c.out.mute==PIN_HIGH);
    SEND(0x01,0,0x35); SEND(0x30,1,1); SEND(0x76,0,0); run(50); CHECK(c.out.mute==PIN_HIGH);
    SEND(0x01,0,0xA0); run(2); CHECK(c.out.mute==PIN_LOW);
    /* CANbus RX flushes immediately on complete 0x2E / 0x5A 0xA5 frames, and 6 ms after the first byte of anything else. */
    drain();
    core_bus(&c,0x2E); core_bus(&c,0x20); core_bus(&c,0x02);
    core_bus(&c,0x01); core_bus(&c,0x00); core_bus(&c,0xDC);
    drain();
    CHECK(SAID(0xE9,0x2E,0x20,0x02,0x01,0x00,0xDC));
    core_bus(&c,0x5A); core_bus(&c,0xA5); core_bus(&c,0x01); core_bus(&c,0x11); core_bus(&c,0x22); core_bus(&c,0x33);
    drain();
    CHECK(SAID(0xE9,0x5A,0xA5,0x01,0x11,0x22,0x33));
    core_bus(&c,0xAA); core_bus(&c,0xBB);
    run(6);
    CHECK(SAID(0xE9,0xAA,0xBB) && c.bus_rx_bytes==14);
    /* Single-byte 0xFF ACK flushes immediately so a following 0x2E frame stays aligned. */
    core_bus(&c,0xFF); core_bus(&c,0x2E); core_bus(&c,0x20); core_bus(&c,0x01); core_bus(&c,0x05); core_bus(&c,0xD9);
    drain();
    CHECK(SAID(0xE9,0xFF) && SAID(0xE9,0x2E,0x20,0x01,0x05,0xD9));
    /* core_bus_reset discards partial bytes without emitting 0xE9. */
    core_bus(&c,0x2E); core_bus(&c,0x20); core_bus_reset(&c); run(8);
    CHECK(!SAID(0xE9,0x2E,0x20) && !c.bus_length);
    /* Core.bus_tx uint16_t wraparound across 65535 -> 0 with >200 bytes queued. */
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
        if(v!=(int)((65300u+i)&0xFF)) wrap_ok=false;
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

/* -- Sound and amplifier ---------------------------------------------- */
static void playing(uint8_t flags) {
    quiet=(Inputs){.acc=true, .supply=200, .light=200, .panel={0xFF,0xFF}, .knob=0xFF, .steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
    core_init(&c,0,"audio"); c.set.policy.flags=flags;
    run(4000); SEND(1,0xAA,0x60); run(100); SEND(1,0,0); SEND(1,0,0x57); run(7000); drain();
    CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
}
static uint8_t last_arg(uint8_t code) {
    for(unsigned i=1;i<=c.event_count;++i) {
        const EventLog *e=&c.events[(c.event_head+EVENTS_MAX-i)%EVENTS_MAX];
        if(e->code==code) return e->arg;
    }
    return 0xEE;
}
static void amplifier(void) {
    Inputs saved=quiet;
    /* Held back until the host has been up for a while, also with the policy that switches it on. */
    quiet.acc=true; quiet.supply=200;
    core_init(&c,0,"audio"); c.set.policy.flags=POLICY_AMP_ALWAYS_ON;
    run(6000); CHECK(c.out.amp==PIN_LOW);
    SEND(1,0xAA,0x60); run(10); SEND(1,0,0); run(6400); CHECK(c.out.amp==PIN_LOW);
    run(200); CHECK(c.out.amp==PIN_HIGH && last_arg(EVT_AMP)==1);
    SEND(1,0,0x56); run(2); CHECK(c.out.amp==PIN_LOW && last_arg(EVT_AMP)==0);
    /* The policy alone also keeps it on until the sound is off. */
    for(int low=0;low<2;++low) {
        quiet.acc=true; quiet.supply=200; core_init(&c,0,"audio"); c.set.policy.flags=POLICY_AMP_ALWAYS_ON;
        run(4000); SEND(1,0xAA,0x60); SEND(1,0,0); run(7000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
        if(low) quiet.supply=40; else quiet.acc=false;
        run(550); CHECK(c.out.unmute==PIN_LOW && c.out.amp==PIN_HIGH);
        run(60); CHECK(c.out.amp==PIN_LOW);
    }
    quiet.acc=true; quiet.supply=200;
    /* Ignition off: the sound goes first, the amplifier 0.1 s later. It returns by itself. */
    playing(0);
    quiet.acc=false; run(502); CHECK(c.out.unmute==PIN_LOW && c.out.amp==PIN_HIGH);
    run(100); CHECK(c.out.amp==PIN_LOW && last_arg(EVT_AMP)==2);
    run(3000); quiet.acc=true; run(1000); SEND(1,0xAA,0x60); run(3000); SEND(1,0,0); run(6000); CHECK(c.out.amp==PIN_LOW);
    run(600); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
    /* Low supply, soft off and a host restart. */
    playing(0); quiet.supply=40; run(700); CHECK(c.low && c.out.amp==PIN_LOW);
    playing(0); SEND(1,0,1); run(2); CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_LOW);
    playing(0); SEND(1,0xAA,0x70); run(2); CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_LOW);
    /* mute_lead_ds keeps it on longer after the mute. The next power state ends that in any case. */
    playing(0); SEND(0xF1,1,6,10); quiet.acc=false; run(1400); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_LOW);
    run(200); CHECK(c.out.amp==PIN_LOW);
    playing(0); SEND(0xF1,1,6,255); SEND(0xF1,1,3,3); quiet.acc=false; run(3700); CHECK(c.power==PWR_ASK && c.out.amp==PIN_LOW);
    /* Ignition back while the amplifier is about to go off: neither it nor the mute may stick. */
    playing(0); SEND(0xF1,1,18,20); quiet.acc=false; run(700); CHECK(c.out.amp==PIN_HIGH);
    quiet.acc=true; run(3000); CHECK(c.out.amp==PIN_LOW && !(c.mute_reason&32));
    SEND(1,0xAA,0x60); SEND(1,0,0); run(7000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
    /* A suspended host finds it as it left it. */
    playing(0); quiet.acc=false; run(31000); SEND(1,0xAA,0x5F); run(100); SEND(1,0xAA,0x61); run(3000); SEND(1,0xAA,0x62); run(6000);
    CHECK(c.power==PWR_SLEEP && c.out.amp==PIN_RELEASED);
    quiet.acc=true; run(4000); CHECK(c.out.amp==PIN_LOW); SEND(1,0xAA,0x60); drain(); SEND(1,0,0); drain(); CHECK(SAID(1,0,0x56,1));
    run(6600); CHECK(c.out.amp==PIN_HIGH);
    quiet=saved;
}
static void muting(void) {
    Inputs saved=quiet;
    /* The second mute shows in the diagnostics, although PB6 is on. */
    playing(0); SEND(1,0,0xA0); run(2); drain(); SEND(0xF2); drain(); CHECK(out[4]==0xF2 && out[4+13]==1);
    SEND(1,0,0xA2); run(2); drain(); SEND(0xF2); drain();
    CHECK(c.out.unmute==PIN_HIGH && out[4]==0xF2 && out[4+13]==9);
    /* A long unmute lag is applied once, not at every sign of life. */
    playing(0); SEND(0xF1,1,7,20);
    for(int i=0;i<10;++i) { SEND(1,0xAA,0x60); for(int k=0;k<500;++k) { run(1); CHECK(c.out.unmute==PIN_HIGH); } }
    SEND(1,0,5); run(100); SEND(1,0,5); run(1900); CHECK(c.out.unmute==PIN_LOW); run(150); CHECK(c.out.unmute==PIN_HIGH);
    /* 60 ends the temporary mute but not one by the user. 56 ends both. */
    playing(0); SEND(1,0xAA,0x71); run(10); CHECK(c.out.unmute==PIN_LOW); SEND(1,0xAA,0x60); run(2); CHECK(c.out.unmute==PIN_HIGH);
    SEND(1,0,5); run(10); SEND(1,0xAA,0x60); run(10); CHECK(c.out.unmute==PIN_LOW); SEND(1,0xAA,0x56); run(2); CHECK(c.out.unmute==PIN_HIGH);
    /* Ignition off, low supply and soft off end a mute by the user and say so. */
    SEND(1,0,5); run(10); drain(); quiet.acc=false; ticks(502); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    playing(0); SEND(1,0,5); run(10); drain(); quiet.supply=40; ticks(520); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    playing(0); SEND(1,0,5); run(10); drain(); SEND(1,0,1); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    /* The mute key while the sound is still on its way back means mute. */
    playing(0); quiet.acc=false; run(4000); quiet.acc=true; run(200); drain(); SEND(1,0,5); drain(); CHECK(SAID(1,0,0,2));
    SEND(1,0xAA,0x60); run(9000); CHECK(c.out.unmute==PIN_LOW);
    SEND(1,0,5); run(950); CHECK(c.out.unmute==PIN_HIGH);
    /* After a short loss of the ignition the sound follows the panel, without waiting for the host. */
    playing(0); quiet.acc=false; run(1000); quiet.acc=true; run(3300); CHECK(c.out.unmute==PIN_HIGH);
    playing(0); quiet.acc=false; run(4000); quiet.acc=true; run(5000); CHECK(c.out.unmute==PIN_LOW); run(3000); CHECK(c.out.unmute==PIN_HIGH);
    /* A supply at the threshold must not chop the sound. */
    playing(POLICY_CRANK_MUTE); unsigned edges=0; Pin was=c.out.unmute;
    for(int i=0;i<40;++i) { quiet.supply=i&1 ? 65 : 64; for(int k=0;k<20;++k) { run(1); edges+=c.out.unmute!=was; was=c.out.unmute; } }
    CHECK(edges==1); quiet.supply=200; run(310); CHECK(c.out.unmute==PIN_HIGH);
    /* The antenna supply bridges 3 s, then returns with the panel. */
    playing(0); SEND(1,0,0x63); quiet.acc=false; run(3000); CHECK(c.out.antenna==PIN_HIGH); run(700); CHECK(c.out.antenna==PIN_LOW);
    quiet.acc=true; run(1000); CHECK(c.out.antenna==PIN_LOW); run(400); CHECK(c.out.antenna==PIN_HIGH);
    /* Using the mute key for a while leaves the rest of the log alone. */
    playing(0); for(int i=0;i<60;++i) { SEND(1,0,5); run(1000); }
    unsigned mutes=0, boots=0;
    for(unsigned i=0;i<c.event_count;++i) { mutes+=c.events[i].code==EVT_MUTE; boots+=c.events[i].code==EVT_BOOT; }
    CHECK(boots==1 && mutes<=4 && last_arg(EVT_MUTE)==0);
    quiet=saved;
}

/* -- Vehicle adapter -------------------------------------------------- */
static uint8_t got[70000]; static unsigned got_length, blocks, others;
/* Takes up to n bytes, or all, from the host link and collects the E9 contents. */
static uint8_t part[TX_SIZE]; static unsigned part_length;
static void host_takes(unsigned n) {
    int v;
    while(n-- && (v=core_host_tx(&c))>=0) {
        part[part_length++]=(uint8_t)v;
        if(part_length<4) continue;
        unsigned size=((unsigned)part[2]<<8|part[3])+5;
        if(part_length<size) continue;
        if(part[4]==0xE9) { ++blocks; memcpy(got+got_length,part+5,size-6); got_length+=size-6; } else ++others;
        part_length=0;
    }
}
static void fresh(void) { start(); got_length=blocks=others=part_length=0; c.dropped=0; }
static void ms(unsigned n) { while(n--) { core_tick(&c,&quiet); host_takes(UINT32_MAX); } }
static void feed(const uint8_t *p, unsigned n) { while(n--) core_bus(&c,*p++); }
static unsigned frame_2e(uint8_t *f, uint8_t type, unsigned n, uint8_t seed) {
    uint8_t sum=(uint8_t)(type+n);
    f[0]=0x2E; f[1]=type; f[2]=(uint8_t)n;
    for(unsigned i=0;i<n;++i) { f[3+i]=(uint8_t)(seed+i); sum=(uint8_t)(sum+f[3+i]); }
    f[3+n]=(uint8_t)~sum;
    return n+4;
}
static void adapter_framing(void) {
    static const struct { uint8_t n, f[8]; } known[]={
        {6,{0x2E,0x20,2,1,1,0xDB}}, {8,{0xAA,0x55,3,0x12,1,2,3,0x1A}}, {8,{0x5A,0xA5,3,0x12,1,2,3,0x1A}},
        {6,{0xFD,5,1,0x31,0,0x37}}, {6,{0xFC,5,1,0x31,0,0x37}}, {1,{0xFF}} };
    for(unsigned k=0;k<sizeof known/sizeof *known;++k) {
        /* Complete frames leave at once, and a gap after every byte does not split them. */
        for(unsigned gap=0;gap<=4;gap+=2) {
            fresh();
            for(unsigned i=0;i<known[k].n;++i) { CHECK(!blocks); core_bus(&c,known[k].f[i]); if(i+1u<known[k].n) ms(gap); }
            host_takes(UINT32_MAX);
            CHECK(blocks==1 && got_length==known[k].n && !memcmp(got,known[k].f,got_length));
        }
    }
    /* Other data waits 6 ms from its first byte, or for 21 bytes. An unfinished frame waits 6 ms from its last. */
    fresh(); core_bus(&c,1); ms(5); CHECK(!blocks); ms(1); CHECK(blocks==1 && got_length==1);
    fresh(); for(unsigned i=0;i<42;++i) core_bus(&c,(uint8_t)(1+i%9));
    host_takes(UINT32_MAX); CHECK(blocks==2 && got_length==42);
    fresh(); feed(known[0].f,4); ms(5); CHECK(!blocks); ms(1); CHECK(blocks==1 && got_length==4);
    /* A long frame, and one that is too long to be recognised. */
    uint8_t f[200]; unsigned n=frame_2e(f,1,96,7);
    fresh(); feed(f,n); host_takes(UINT32_MAX); CHECK(blocks==1 && got_length==100 && !memcmp(got,f,n));
    n=frame_2e(f,1,97,7); fresh(); feed(f,n); ms(8); CHECK(got_length==101 && !memcmp(got,f,n));
}
/* A full adapter line for five seconds against a host link of 115200 baud. */
static void adapter_load(void) {
    static uint8_t sent[250000];
    static const struct { unsigned baud, worst; } line[]={{9600,0},{19200,0},{38400,0},{57600,0},{115200,100},{230400,1000}};
    for(unsigned k=0;k<sizeof line/sizeof *line;++k) {
        fresh();
        uint8_t f[6]; unsigned at=6, seed=0, in=0, whole=0; double room=0, due=0, most=0;
        for(unsigned t=0;t<5000;++t) {
            for(due+=line[k].baud/10000.0;due>=1;--due) {
                if(at==6) { (void)frame_2e(f,0x20,2,(uint8_t)seed++); at=0; }
                sent[in++]=f[at]; core_bus(&c,f[at++]);
            }
            core_tick(&c,&quiet);
            /* A key message always finds room, however far behind the link is. */
            if(t%100==50) { uint32_t before=c.dropped; SEND(1,0,0x1C); CHECK(c.dropped==before); }
            unsigned held=(uint16_t)(c.tx_head-c.tx_tail); if(held>most) most=held;
            for(room+=11.52;room>=1;--room) host_takes(1);
        }
        while(at<6) { sent[in++]=f[at]; core_bus(&c,f[at++]); }
        host_takes(UINT32_MAX); ms(10);
        CHECK(others>=50 && most<900);
        if(!line[k].worst) CHECK(!c.bus_rx_dropped && got_length==in && !memcmp(got,sent,in));
        else {
            /* What is lost is lost in whole frames. */
            CHECK(c.bus_rx_dropped && c.bus_rx_dropped<=line[k].worst && got_length%6==0);
            for(unsigned i=0;i+6<=got_length;i+=6) whole+=got[i]==0x2E && got[i+1]==0x20;
            CHECK(whole==got_length/6);
            if(line[k].baud==115200) CHECK(got_length>in*85/100);
        }
    }
}
static void adapter_filter(void) {
    uint8_t good[6], bad[6], other[]={0xAA,0x55,3,0x12,1,2,3,0x1B}, fine[]={0xAA,0x55,3,0x12,1,2,3,0x1A};
    (void)frame_2e(good,0x20,2,0);
    for(unsigned on=0;on<2;++on) for(unsigned at=0;at<6;++at) for(unsigned v=0;v<256;++v) {
        /* Nothing is dropped by default. With the filter, only what is intact arrives. */
        fresh(); if(on) SEND(0xF1,1,16,POLICY_BUS_CHECK);
        host_takes(UINT32_MAX); got_length=blocks=0;
        memcpy(bad,good,6); if(bad[at]==v) continue;
        bad[at]=(uint8_t)v; feed(bad,6);
        unsigned after=0;
        do { feed(good,6); ++after; ms(2); } while(after<12);
        ms(8);
        if(!on) { CHECK(got_length==78 && !memcmp(got,bad,6)); continue; }
        /* The start byte itself may be hit. Then the rest is another format and passes. */
        if(at) {
            if(got_length%6 || got_length<60 || !c.bus_bad) { printf("at %u v %02X got %u bad %u\n",at,v,got_length,c.bus_bad); ++failures; }
            for(unsigned i=0;i+6<=got_length;i+=6) CHECK(!memcmp(got+i,good,6));
        }
    }
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX); got_length=0;
    feed(other,8); feed(fine,8); ms(8); CHECK(got_length==8 && !memcmp(got,fine,8) && c.bus_bad==1);
    /* Cut short: dropped, and the next frame is not held back. */
    feed(good,4); ms(8); feed(good,6); host_takes(UINT32_MAX); CHECK(got_length==14 && !memcmp(got+8,good,6));
    c.set.policy.flags=0;
}
static void adapter_commands(void) {
    /* The longest message from the host, and one more only if there is room for it. */
    fresh(); uint8_t big[FRAME_MAX]; big[0]=0xE9; for(unsigned i=1;i<sizeof big;++i) big[i]=(uint8_t)i;
    send(big,sizeof big); send(big,sizeof big); CHECK(c.bus_tx_dropped==1);
    for(unsigned i=1;i<sizeof big;++i) CHECK(core_bus_tx(&c)==(uint8_t)i);
    CHECK(core_bus_tx(&c)==-1);
    /* Repeating the protocol changes nothing and gets no answer. */
    SEND(0x61,1,0xBB); SEND(1,0x7A,5); c.dirty=false; drain();
    SEND(0x61,1,0xBB); drain(); CHECK(c.set.can_opt==5 && !c.dirty && !out_length);
    SEND(0x61,2,0xBB); drain(); CHECK(!c.set.can_opt && c.dirty && SAID(0x61,2,0xBB) && SAID(1,0,0x7A,0));
    /* Data after a change of speed waits, also while more keeps coming. */
    SEND(0xE9,1,2); SEND(0x67,0,0x4B,0); SEND(0xE9,3); run(5); SEND(0xE9,4);
    CHECK(!core_baud_due(&c) && core_bus_tx(&c)==1 && core_bus_tx(&c)==2 && core_bus_tx(&c)==-1);
    CHECK(core_baud_due(&c) && c.out.baud==19200); c.baud_hold=false;
    CHECK(core_bus_tx(&c)==3 && core_bus_tx(&c)==4 && core_bus_tx(&c)==-1);
    SEND(0x67,0,0x4B,0); CHECK(!c.baud_hold);
    /* One report until the next wake-up or F4 03, and full counts. */
    fresh(); unsigned events=c.event_count; c.health.bus_fe=300; run(2); c.health.bus_fe=400; run(2);
    CHECK(c.event_count==events+1);
    SEND(0xF4,3); drain(); CHECK(SAID(0xF4,3,0) && c.bus_clear && !c.health.bus_fe);
    c.health.bus_fe=16; run(2); CHECK(c.event_count==events+2);
}
int main(void) {
    link_rules(); limits(); power_rules(); sound_and_lines(); storage(); start(); hostile_input(); extensions(); host_outputs(); amplifier(); muting();
    adapter_framing(); adapter_load(); adapter_filter(); adapter_commands();
    if(failures) printf("%d failures\n",failures); else puts("core and storage: ok");
    return failures!=0;
}
