/* Controller rules that a comparison with the original cannot show: damaged input,
 * limits, exhausted buffers and storage failures. */
#include <stdio.h>
#include <stddef.h>
#include <string.h>
#include "audio.h"
#include "core_internal.h"
#include "power_mgr.h"
#include "store.h"

static int failures;
#define CHECK(x) do { if(!(x)) { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,#x); } } while(0)
#define FAIL(text) do { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,text); } while(0)
static Core c;
static Inputs quiet={.supply=0xFF,.light=0xFF,.panel={0xFF,0xFF},.knob=0xFF,.steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
static uint8_t out[TX_SIZE*2];
static unsigned out_length;
/* The board sets core.supply_at on every awake supply sample; the test harness samples each tick. */
static void tick(void) { c.supply_at=c.now; core_tick(&c, &quiet); }

static void drain(void) { int v; out_length=0; while((v=core_host_tx(&c))>=0) if(out_length<sizeof out) out[out_length++]=(uint8_t)v; }
static void run(unsigned ms) { while(ms--) { tick(); c.out.infrared=0; if(!(ms%50)) drain(); } }
/* Without collecting what is sent, which the next drain() then returns in one piece. */
static void ticks(unsigned ms) { while(ms--) tick(); }
/* Drops the ignition line and waits until the loss counts: at the first one-second tick, but not within 0.5 s. */
static void acc_lost(void) {
    unsigned ms=0;
    quiet.acc=false;
    while(c.acc && ms<=1000) { tick(); ++ms; }
    CHECK(ms>=500 && ms<=1000);
}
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
static bool got_prefix(const uint8_t *prefix, unsigned n) {
    for(unsigned at=0;at+5<=out_length;) {
        unsigned length=(unsigned)out[at+2]<<8|out[at+3];
        if(out[at]!=0x88 || out[at+1]!=0x55 || at+5+length>out_length) return false;
        if(length>=n && !memcmp(out+at+4,prefix,n)) return true;
        at+=5+length;
    }
    return false;
}
static bool said(const uint8_t *payload, unsigned n) {
    uint8_t f[400]; unsigned size=pack(f,payload,n);
    for(unsigned i=0;i+size<=out_length;++i) if(!memcmp(out+i,f,size)) return true;
    return false;
}
static unsigned said_count(const uint8_t *payload, unsigned n) {
    uint8_t f[400]; unsigned size=pack(f,payload,n), count=0;
    for(unsigned i=0;i+size<=out_length;++i) if(!memcmp(out+i,f,size)) ++count;
    return count;
}
#define AVDD(step) (c.set.avdd==(step) && c.out.avdd0==((step)&1 ? PIN_HIGH : PIN_LOW) && c.out.avdd1==((step)&2 ? PIN_HIGH : PIN_LOW))
#define SAID(...) said((const uint8_t[]){__VA_ARGS__},sizeof (const uint8_t[]){__VA_ARGS__})
#define SAID_COUNT(...) said_count((const uint8_t[]){__VA_ARGS__},sizeof (const uint8_t[]){__VA_ARGS__})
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
    for(int i=0;i<500;++i) SEND(0x32,17,0);
    CHECK(c.dropped>0); drain();
    unsigned at=0; while(at+5<=out_length && out[at]==0x88) at+=((unsigned)out[at+2]<<8|out[at+3])+5;
    CHECK(at==out_length);
}
/* Every way to pack a field, below, at and above the limit of the ones that shorten. */
static void packed_fields(void) {
    static Core from;
    static const uint16_t list[]={ FIELD(AS_8,out.vcom), FIELD(AS_16,saves), FIELD(AS_32,now), FIELD(AS_LOW16,now),
        FIELD(AS_CAP16,now), FIELD(AS_CAP8,saves), FIELD(AS_8,soc_temp) };
    static const struct { uint32_t word; uint16_t half; uint8_t want[13]; } cases[]={
        { 0x0000FFFE, 0x00FE, { 0xA5, 0x00,0xFE, 0x00,0x00,0xFF,0xFE, 0xFF,0xFE, 0xFF,0xFE, 0xFE, 0x5A } },
        { 0x0000FFFF, 0x00FF, { 0xA5, 0x00,0xFF, 0x00,0x00,0xFF,0xFF, 0xFF,0xFF, 0xFF,0xFF, 0xFF, 0x5A } },
        { 0x00010000, 0x0100, { 0xA5, 0x01,0x00, 0x00,0x01,0x00,0x00, 0x00,0x00, 0xFF,0xFF, 0xFF, 0x5A } },
        { 0x89ABCDEF, 0x1234, { 0xA5, 0x12,0x34, 0x89,0xAB,0xCD,0xEF, 0xCD,0xEF, 0xFF,0xFF, 0xFF, 0x5A } },
    };
    _Static_assert(sizeof from.saves==2 && sizeof from.now==4,"field widths");
    from.out.vcom=0xA5; from.soc_temp=0x5A;
    for(unsigned i=0;i<sizeof cases/sizeof *cases;++i) {
        uint8_t to[14]; memset(to,0xEE,sizeof to);
        from.now=cases[i].word; from.saves=cases[i].half;
        CHECK(PACK(&from,to,list)==to+13 && !memcmp(to,cases[i].want,13) && to[13]==0xEE);
    }
}
static void short_commands(void) {
    static const uint8_t required[][2]={
        {1,2},{6,2},{10,1},{11,2},{12,2},{13,6},{0x30,1},{0x32,2},{0x35,1},
        {0x61,2},{0x67,3},{0x74,2},{0x76,1},{0x7C,1},{0x7E,3},{0x7F,2},
        {0xB6,4},{0xC1,1},{0xC2,1},{0xC6,1},{0xE4,2},{0xE6,4},{0xE7,2},{0xEB,2}
    };
    for(unsigned i=0;i<sizeof required/sizeof *required;++i) {
        for(unsigned n=0;n<required[i][1];++n) {
            core_init(&c,0,"short");
            c.power=PWR_RUN; c.alive=false; c.heard=0;
            Settings saved=c.set;
            uint8_t payload[7]={required[i][0]};
            send(payload,n+1);
            if(!n) core_byte(&c,0);
            drain();
            CHECK(!c.alive && !c.heard && !out_length && !c.out.bootloader);
            CHECK(!memcmp(&saved,&c.set,sizeof saved));
        }
    }
    core_init(&c,0,"short");
    SEND(0x0B,3,50); c.set.vcom=10; drain();
    SEND(0x0B); core_byte(&c,0); drain();
    CHECK(c.set.vcom==10 && !out_length);
    SEND(0x0D,1,2,3,4,5,6); SEND(0x0D,0xAA); CHECK(c.rtc_set && c.rtc[0]==1 && c.rtc[5]==6);
    SEND(0x67,1,2); SEND(0x32,1); drain();
    CHECK(!out_length);
    SEND(1,0xAA); SEND(0x7F,2); SEND(0xEB,0);
    drain(); CHECK(!out_length && !c.out.bootloader);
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
    SEND(0x0B,3,101); CHECK(c.set.vcom==50); SEND(0x0B,3,100); CHECK(c.set.vcom==100);
    SEND(0x32,17,6); CHECK(c.set.mode[17]==6); SEND(0x32,17,7); CHECK(c.set.mode[17]==7);
    SEND(0x32,0,5); CHECK(c.set.mode[0]==2);
    SEND(0x67,0,0,0); SEND(0x67,0xFF,0xFF,0xFF); CHECK(c.bus_baud==0xFFFFFFu && c.set.baud[1]==0x96 && c.set.baud[2]==0);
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
    SEND(1,0,0); run(3100); CHECK(c.out.mute==PIN_LOW);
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
    /* Even an early ready host needs a later release after PA13 takeover at 10 s. */
    start(); SEND(1,0,0); run(12000); CHECK(c.out.mute==PIN_HIGH); SEND(1,0,0xA0); run(1); CHECK(c.out.mute==PIN_LOW);
    /* The start notice goes out once: the host may reset its volume on it. */
    start(); SEND(1,0,0); drain(); CHECK(SAID(1,0,0x11,0xDD));
    SEND(1,0,0); drain(); CHECK(!out_length);      /* Stock ignores a second request for 10 s. */
    run(11000); SEND(1,0,0); drain(); CHECK(SAID(1,0,0x96,0) && !SAID(1,0,0x11,0xDD));
    /* Handbrake: on unless the setting is on and the line says otherwise. */
    quiet.handbrake=false; run(200); drain(); CHECK(!SAID(1,0,6,0));
    SEND(1,0,0x43); drain(); CHECK(SAID(1,0,0x24,1) && !SAID(1,0,6,0));
    quiet.handbrake=true; run(48); CHECK(!c.handbrake); run(4); CHECK(c.handbrake);
    run(848); drain(); CHECK(!SAID(1,0,6,1));
    tick(); drain(); CHECK(SAID(1,0,6,1));
    quiet.handbrake=false; run(52); CHECK(!c.handbrake && !SAID(1,0,6,0));
    SEND(1,0,0x42); drain(); CHECK(!c.set.lines);
    /* Asleep the lines are let go and the mute line rests low. */
    SEND(1,0,0x63); SEND(1,0,0x57);
    quiet.acc=false; run(500+30000+120000+300);
    CHECK(c.out.sleep && c.out.antenna==PIN_RELEASED && c.out.amp==PIN_RELEASED && c.out.mute==PIN_LOW);
    quiet.acc=true; run(6000); CHECK(c.out.mute==PIN_HIGH && c.out.amp==PIN_LOW && c.out.antenna==PIN_HIGH);
}

/* Flash with failures: power stops after a number of operations, and words can go bad. */
static uint8_t flash[STORE_PAGES*STORE_PAGE];
static int budget=-1; static bool torn;
/* The store caches its page survey; tests that rewrite the raw flash buffer must drop it. */
static void blank_flash(void) { memset(flash,0xFF,sizeof flash); store_invalidate(); }
uint32_t flash_read(uint32_t a) { uint32_t v; memcpy(&v,flash+(a-STORE_BASE),4); return v; }
static bool spend(void) { if(budget<0) return true; if(!budget) return false; --budget; return true; }
bool flash_erase(uint32_t a) {
    CHECK((a-STORE_BASE)%STORE_PAGE==0 && a-STORE_BASE<sizeof flash);
    if(!spend()) { if(torn) for(unsigned i=0;i<STORE_PAGE;i+=3) flash[a-STORE_BASE+i]|=0x55; torn=false; return false; }
    memset(flash+(a-STORE_BASE),0xFF,STORE_PAGE); store_invalidate(); return true;
}
bool flash_program(uint32_t a, uint32_t v) {
    CHECK(a%4==0 && a-STORE_BASE<sizeof flash && flash_read(a)==0xFFFFFFFFu);
    if(!spend()) { if(torn) { v|=0xFFFF0000u; memcpy(flash+(a-STORE_BASE),&v,4); } torn=false; return false; }
    memcpy(flash+(a-STORE_BASE),&v,4); store_invalidate(); return true;
}
static void storage(void) {
    Settings a, b, got;
    settings_default(&a); a.vcom=11;
    blank_flash(); CHECK(store_load(&got)==STORE_EMPTY);
    for(uint8_t i=0;i<20;++i) {
        a.vcom=i; a.avdd=i%3; a.lines=i%2 ? LINE_AMP : 0;
        CHECK(store_save(&a)==STORE_OK);
        CHECK(store_load(&got)==STORE_OK && !memcmp(&a,&got,sizeof a));
    }
    /* Power lost at every operation, clean or torn: always the old or the new settings. */
    b=a; b.vcom=77; b.avdd=3; b.lines=0;
    uint8_t before[sizeof flash]; memcpy(before,flash,sizeof flash);
    unsigned old=0, new=0;
    for(int half=0;half<2;++half) for(int cut=0;cut<80;++cut) {
        memcpy(flash,before,sizeof flash); store_invalidate(); budget=cut; torn=half; (void)store_save(&b); budget=-1;
        CHECK(store_load(&got)==STORE_OK);
        if(!memcmp(&got,&a,sizeof a)) ++old; else if(!memcmp(&got,&b,sizeof b)) ++new; else CHECK(false);
        CHECK(store_save(&b)==STORE_OK && store_load(&got)==STORE_OK && !memcmp(&got,&b,sizeof b));
    }
    CHECK(old>50 && new>10);
    /* Damage to the newest record falls back to the one before it. */
    memcpy(flash,before,sizeof flash); store_invalidate(); bool fell=false;
    for(unsigned p=0;p<STORE_PAGES;++p) {
        memcpy(flash,before,sizeof flash); flash[p*STORE_PAGE+40]^=1; store_invalidate();
        CHECK(store_load(&got)==STORE_OK); fell|=got.vcom==18; CHECK(got.vcom==18 || got.vcom==19);
        CHECK(got.avdd==got.vcom%3 && got.lines==(got.vcom%2 ? LINE_AMP : 0));
    }
    CHECK(fell);
    /* The six record lengths, and what an unset tail costs. */
    for(unsigned form=0;form<6;++form) {
        blank_flash(); Settings t; settings_default(&t);
        t.avdd=3; t.lines=LINE_AMP;
        if(form) t.macros[7]=(Macro){1,1,1,0};
        if(form==2) t.can_cfg.stuck_key_ds=9;
        if(form==3) t.audio.reverse_lag_ds=9;
        if(form==4) power_policy_profile(&t.power_cfg,PWR_PROF_BALANCED);
        if(form==5) t.preset[3]=9;
        CHECK(store_save(&t)==STORE_OK && store_load(&got)==STORE_OK && !memcmp(&t,&got,sizeof t));
        static const unsigned size[]={offsetof(Settings,macros),offsetof(Settings,can_cfg),offsetof(Settings,audio),offsetof(Settings,power_cfg),offsetof(Settings,preset),sizeof(Settings)};
        CHECK(flash[4]==(uint8_t)size[form] && flash[5]==size[form]>>8);
    }
    /* Complete records of another version are never erased. */
    for(unsigned form=0;form<2;++form) {
        blank_flash();
        Settings foreign=a;
        if(form) power_policy_profile(&foreign.power_cfg,PWR_PROF_ECONOMY);
        for(unsigned i=0;i<STORE_PAGES;++i) {
            foreign.vcom=(uint8_t)(20+i);  /* Distinct records populate both pages. */
            CHECK(store_save(&foreign)==STORE_OK);
        }
        for(unsigned page=0;page<STORE_PAGES;++page) {
            uint8_t *q=flash+page*STORE_PAGE;
            unsigned size=q[4]+256u*q[5];
            CHECK(size==(form ? offsetof(Settings,preset) : offsetof(Settings,macros)));
            if(size>STORE_PAGE-16) return;
            q[6]=2;
            uint32_t crc=UINT32_MAX;
            for(unsigned i=4;i<12+size;++i) { crc^=q[i]; for(int k=0;k<8;++k) crc=crc>>1^(crc&1 ? 0xEDB88320u : 0); }
        crc=~crc; memcpy(q+12+size,&crc,4);
        store_invalidate();
        }
        memcpy(before,flash,sizeof flash);
        CHECK(store_load(&got)==STORE_EMPTY); CHECK(store_save(&a)==STORE_FOREIGN); CHECK(!memcmp(before,flash,sizeof flash));
    }
    /* M5: downgrade/upgrade matrix — short 228 B record preserved alongside 260 B macro records,
     * and an invalid policy in the newest record resets the policy only. */
    blank_flash();
    settings_default(&a); a.steering[0][0]=42; a.vcom=73; a.avdd=2; a.lines=LINE_AMP;
    CHECK(store_save(&a)==STORE_OK);
    a.macros[0]=(Macro){1,TRIGGER_SHORT,MACRO_MUTE,0};
    for(unsigned i=0;i<STORE_PAGES-1;++i) { a.vcom=(uint8_t)(20+i); CHECK(store_save(&a)==STORE_OK); }
    CHECK(store_load(&got)==STORE_OK && got.steering[0][0]==42 && got.macros[0].action==MACRO_MUTE);
    /* Verify at least one page still holds the 228-byte short record for older builds. */
    bool has_short=false;
    for(unsigned p=0;p<STORE_PAGES;++p) {
        uint32_t meta; memcpy(&meta,flash+p*STORE_PAGE+4,4);
        if((meta&0xFFFFu)==offsetof(Settings,macros)) has_short=true;
    }
    CHECK(has_short);
    /* Corrupt policy.bus_sum in the newest page (with a valid CRC) -> policy resets, learned key survives. */
    int newest_p=-1; uint32_t hi=0;
    for(unsigned p=0;p<STORE_PAGES;++p) {
        uint32_t magic, seq; memcpy(&magic,flash+p*STORE_PAGE,4); memcpy(&seq,flash+p*STORE_PAGE+8,4);
        if(magic==0x31535946u && (newest_p<0 || (int32_t)(seq-hi)>0)) { newest_p=(int)p; hi=seq; }
    }
    CHECK(newest_p>=0);
    uint8_t *np=flash+newest_p*STORE_PAGE;
    uint32_t meta; memcpy(&meta,np+4,4); unsigned sz=meta&0xFFFFu;
    np[12+offsetof(Settings,policy)+21]=99;
    uint32_t crc=UINT32_MAX;
    for(unsigned i=4;i<12+sz;++i) { crc^=np[i]; for(int k=0;k<8;++k) crc=crc>>1^(crc&1 ? 0xEDB88320u : 0); }
    crc=~crc; memcpy(np+12+sz,&crc,4);
    store_invalidate();
    CHECK(store_load(&got)==STORE_OK && got.steering[0][0]==42 && got.policy.bus_sum==0 && got.macros[0].action==MACRO_MUTE);
    CHECK(got.avdd==2 && got.lines==LINE_AMP);
}
static void extensions(void) {
    start();
    c.heard=0; SEND(0xEB,0,1,1); CHECK(c.out.bootloader && !c.heard);   /* Trailing bytes are accepted like stock. */
    start();
    c.heard=0; SEND(0xEB,1); CHECK(!c.out.bootloader);
    SEND(0xEB,0,2,1); CHECK(!c.out.bootloader);
    SEND(0xEB,0,1); CHECK(c.out.bootloader && !c.heard);
    start();
    uint8_t batch[2+sizeof(Policy)]={0xF1,4,80,90};
    send(batch,sizeof batch); drain(); CHECK(SAID(0xF1,4,0) && c.set.policy.low_off==80);
    batch[2]=batch[3]=255;
    send(batch,sizeof batch); drain(); CHECK(SAID(0xF1,255,4,255) && c.set.policy.low_off==80);
    SEND(0xF4,7,0,1,1,MACRO_REMAP,2); drain(); CHECK(SAID(0xF4,7,0,0));
    SEND(0xF4,7,0,1,1,MACRO_REMAP,KEYS); drain(); CHECK(SAID(0xF4,7,0,1));
    /* S5: two-step F4 04 bench confirm (first arms with 02, second within 5 s requests confirm). */
    SEND(0xF4,4,1,2,3,4); drain(); CHECK(SAID(0xF4,4,2) && !c.confirm_request);
    run(5001);
    SEND(0xF4,4,1,2,3,4); drain(); CHECK(SAID(0xF4,4,2) && !c.confirm_request);
    SEND(0xF4,4,1,2,3,4); CHECK(c.confirm_request && c.confirm_id==0x01020304u);
    /* M4: F4 02 advertises bits 0..23 but 6 (0x00FFFFBF, including F6 IPM). */
    SEND(0xF4,2); drain(); CHECK(out_length>=11 && out[4]==0xF4 && out[5]==2 && out[6]==0 && out[7]==0xFF && out[8]==0xFF && out[9]==0xBF);
    /* Explicit opt-in only. A plain probe restores the original silent keepalive. */
    {
        uint8_t saved0=c.set.protocol[0], saved1=c.set.protocol[1], opt=c.set.can_opt;
        c.set.protocol[0]=0; c.set.protocol[1]=61; c.set.can_opt=158;
        SEND(0xF0,61,158); drain(); CHECK(c.gm_telemetry==1);
        SEND(1,0xAA,0x55); drain(); CHECK(out_length==28+75+61 && out[4]==0xF0 && out[32]==0xF2 && out[107]==0xF5);
        SEND(1,0xAA,0x55); drain(); CHECK(out_length==28);
        SEND(0xF0); drain(); SEND(1,0xAA,0x55); drain(); CHECK(!c.gm_telemetry && !out_length);
        SEND(0xF0,61,158,2); drain();
        for(unsigned beat=0;beat<8;beat++) {
            SEND(1,0xAA,0x55); drain();
            CHECK(out_length==(beat%4==0 ? 164 : beat%2==0 ? 28 : 0));
        }
        SEND(0xF0); drain();
        uint8_t oldTrial=c.trial[0]; bool oldReady=c.ready;
        uint32_t oldBaud=c.health.bus_hw_baud;
        c.trial[0]=1; c.ready=true; c.health.bus_hw_baud=9600;
        SEND(0xF0,61,158,0); drain(); CHECK(c.gm_telemetry==9 && out_length==37);
        SEND(1,0xAA,0x55); drain(); CHECK(SAID(1,0,0x17,0));
        c.set.can_opt=157;
        SEND(1,0xAA,0x55); drain(); CHECK(!c.gm_telemetry && out_length==173);
        c.set.can_opt=158;
        SEND(0xF0,61,158,3); drain(); CHECK(c.gm_telemetry==10 && out_length==37);
        SEND(1,0xAA,0x55); drain(); CHECK(c.gm_telemetry==11 && !out_length);
        SEND(1,0xAA,0x55); drain(); CHECK(c.gm_telemetry==11 && !out_length);
        SEND(0xF0); drain(); CHECK(!c.gm_telemetry);
        c.trial[0]=oldTrial; c.ready=oldReady; c.health.bus_hw_baud=oldBaud;
        c.set.protocol[0]=saved0; c.set.protocol[1]=saved1; c.set.can_opt=opt;
    }
    /* M6+S4: F2 returns 70 bytes with the audio state (bytes 58..69). */
    SEND(0xF2); drain(); CHECK(out_length==75 && out[4]==0xF2 && out[5]==1);
    SEND(0xF1,1,4,65); SEND(0xF1,1,22,1); SEND(0xF1,2,40);
    run(1001); CHECK(c.out.fan==PIN_HIGH);
    SEND(0x7C,0); CHECK(c.out.fan==PIN_HIGH);
    drain();
    SEND(1,0x7D,0); drain(); CHECK(c.temp_seen && !c.soc_temp && c.out.fan==PIN_LOW && out_length==0);
    SEND(1,0x7D,65); CHECK(c.soc_temp==65 && c.out.fan==PIN_HIGH);
    SEND(1,0x7D,151); SEND(1,0x7D,0,0); CHECK(c.soc_temp==65);
    SEND(0x7C,0); CHECK(c.out.fan==PIN_HIGH);
    core_saved(&c,false); CHECK(c.dirty && c.save_failures==1);
    core_saved(&c,true); CHECK(!c.save_failures && c.saves==1);
    /* S7: F4 05 reports 23-byte status including 16-bit saves counter. */
    SEND(0xF4,5); drain(); CHECK(out_length==28 && out[4]==0xF4 && out[5]==5 && out[25]==0 && out[26]==1);
    /* S6: malformed F1/F4 lengths return NACK or are safely ignored without corrupting state. */
    SEND(0xF1); drain(); CHECK(SAID(0xF1,255,0,255) || !out_length);
    SEND(0xF1,1,0); drain(); CHECK(SAID(0xF1,255,1,0));
    SEND(0xF1,4,1,2,3); drain(); CHECK(SAID(0xF1,255,4,255));
    SEND(0xF4); drain(); CHECK(!out_length);
    /* C4: 49.7-day uint32_t tick rollover sanity check. */
    c.now=0xFFFFFF00u; run(600); CHECK(c.now<1000u);
    c.now=70000000; SEND(0xF1,1,23,70); SEND(0xF1,2,80); drain();
    SEND(0xF3,2); drain(); CHECK(out[5]==2 && out[out_length-3]==EVT_OVERTEMP);
    CHECK(out[out_length-6]==1 && out[out_length-5]==0x11 && out[out_length-4]==0x70);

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
    /* Invalid partial low_off (> default low_on=70), invalid offset, and unknown flags are rejected. */
    SEND(0xF1,1,0,100); CHECK(c.set.policy.low_off==0);
    SEND(0xF1,1,24,1); drain(); CHECK(SAID(0xF1,255,1,24));
    SEND(0xF1,1,1,255); CHECK(c.set.policy.low_on==0);
    SEND(0xF1,1,21,5); CHECK(c.set.policy.bus_sum==0);
    SEND(0xF1,1,16,POLICY_HOST_PROMPT); CHECK(c.set.policy.flags==POLICY_HOST_PROMPT);
    SEND(0xF1,1,16,POLICY_GAMMA|POLICY_CRANK_MUTE|POLICY_HOST_PROMPT);
    CHECK(c.set.policy.flags==(POLICY_GAMMA|POLICY_CRANK_MUTE|POLICY_HOST_PROMPT));
    /* Persistent ACC grace survives 0x7F 0x00 0x00 reset. */
    SEND(0xF1,1,3,45); CHECK(c.off_limit==45000u);
    SEND(0x7F,0,0); CHECK(c.off_limit==45000u);
    /* Custom RGB + night dimming (light < 128). */
    SEND(0xF1,3,200,100,50,50);
    quiet.light=200; run(200);
    CHECK(c.out.color[0]==200 && c.out.color[1]==100 && c.out.color[2]==50);
    quiet.light=80; run(200);
    CHECK(c.out.color[0]==100 && c.out.color[1]==50 && c.out.color[2]==25);
    /* Night, a floor of 15, a fade and gamma: the panel's VCOM stays exactly where the host put it, at once. */
    SEND(0x0B,3,10); run(1); CHECK(c.out.vcom==10); run(2000); CHECK(c.out.vcom==10);
    /* F2 live diag, F3 black-box, F4 features & policy reset (and none spoof trial heard). */
    c.heard=0; drain();
    SEND(0xF2); SEND(0xF3); SEND(0xF4,2);
    CHECK(c.heard==0);
    drain();
    CHECK(SAID(0xF2,1,0xC8,0x50,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,9,0x3F,0x0A,0x28,0,0,0,0,0,0,0,0,0,0,1,0x80,
        0,0,0,0,0,0,0,0,0,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0, 0,0, 0,1, 0,0, 0x10,
        0,0x0E,0,0,0,0,0,4,1,0,0));
    CHECK(out_length>40);
    /* Steering double-click (34 k 3) when pressed twice within dblclick_ds (500 ms). */
    SEND(0x01,0,0);
    SEND(0x01,0x10,1); run(50);
    quiet.steering[0]=0x40; run(50); SEND(0x35,4); run(50);
    quiet.steering[0]=0xFF; SEND(0x01,0x10,0); run(250);
    drain();
    quiet.steering[0]=0x40; for(int i=0;i<40;++i) tick();
    quiet.steering[0]=0xFF; for(int i=0;i<40;++i) tick();
    quiet.steering[0]=0x40; for(int i=0;i<40;++i) tick();
    quiet.steering[0]=0xFF; for(int i=0;i<40;++i) tick();
    drain();
    CHECK(SAID(0x34,4,1) && SAID(0x34,4,3));
    /* mute_lead_ds extends reboot mute lead time past T_SHUTDOWN (1.0 s -> 1.5 s). */
    SEND(0xF1,1,6,15);
    SEND(0x01,0xAA,0x5D);
    run(1200); CHECK(c.power==PWR_RUN && c.out.unmute==PIN_LOW);
    run(400); CHECK(c.power==PWR_OFF);
    /* Policy reset leaves independent audio options in place. */
    c.set.audio.amp_rest_ds=12;
    drain(); SEND(0xF4,1); drain();
    CHECK(SAID(0xF4,1,0) && c.set.audio.amp_rest_ds==12);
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
    for(unsigned i=0;i<200 && !SAID(0x01,0,4,0x0E);++i) { tick(); drain(); }
    CHECK(SAID(0x01,0,4,0x0E));
    /* A panel lit with C7 goes dark at the next camera change. One lit with 97 stays lit. */
    SEND(0x01,0,0xC7); run(2); drain();
    /* Place the 7 ms edge and the next 100 ms scan inside the same 10 ms window. */
    run((190u+c.ind.phase-c.tick_ms)%100u); drain();
    SEND(0x01,0,0xC5); ticks(9); CHECK(c.out.camera==PIN_LOW);
    tick(); drain(); CHECK(SAID_COUNT(0x01,0,0x23,3)==2);
    CHECK(c.out.panel==PIN_LOW && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0x97); run(2); drain();
    SEND(0x01,0,0xC4); run(10);
    CHECK(c.out.panel==PIN_HIGH && SAID(0x01,0,0x13,0) && !SAID(0x01,0,0x12,0));
    drain(); for(unsigned i=0;i<11000;++i) { tick(); if(!(i%500)) drain(); }
    SEND(0x01,0,0); run(2);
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
    /* Place the 7 ms edge and the next 100 ms scan inside the same 10 ms window. */
    run((190u+c.ind.phase-c.tick_ms)%100u); drain();
    SEND(0x01,0,0xC5); ticks(9); CHECK(c.out.camera==PIN_LOW);
    tick(); drain(); CHECK(SAID_COUNT(0x01,0,0x23,3)==2);
    CHECK(c.out.camera==PIN_LOW && SAID(0x01,0,0x23,3) && SAID(0x01,0,0x12,0));
    SEND(0x01,0,0xC4); run(10);
    CHECK(c.out.camera==PIN_HIGH && !SAID(0x01,0,0x23,2));
    while((c.tick_ms+1)%100!=c.ind.phase) tick();
    drain(); CHECK(!SAID(1,0,0x23,2));
    tick(); drain(); CHECK(SAID_COUNT(1,0,0x23,2)==1);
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
    /* RTC ticks forward. The time of day does not move VCOM either. */
    SEND(0xF1,1,8,20); SEND(0x0B,3,10);
    run(2100);
    CHECK(c.rtc[4]==36 && c.out.vcom==10);
    SEND(0x0D,26,12,26,12,0,0); run(2);
    CHECK(c.out.vcom==10);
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
    /* Sound sources are reported when they change. Standby is reported when it starts and ends. */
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
    /* Start just after a scan so the one-tick pulse lasts the full interval. */
    while(c.tick_ms!=c.ind.phase) tick();
    SEND(0x76,1,0); run(2); CHECK(c.out.mute==PIN_HIGH);
    run(97); CHECK(c.out.mute==PIN_HIGH); tick(); CHECK(c.out.mute==PIN_LOW);
    SEND(0x01,0,5); run(1500); CHECK(c.out.mute==PIN_LOW);
    SEND(0x01,0,5); run(1000);
    SEND(0x01,0,0xA2); run(2); CHECK(c.out.mute==PIN_HIGH);
    SEND(0x01,0,0x35); SEND(0x30,1,1); SEND(0x76,0,0); run(50); CHECK(c.out.mute==PIN_HIGH);
    SEND(0x01,0,0xA0); run(2); CHECK(c.out.mute==PIN_LOW);
    run(110); CHECK(c.out.mute==PIN_LOW);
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
    SEND(1,0,0xA0); run(2);
    CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH && c.out.mute==PIN_LOW);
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
    /* The first retained-wake request starts a seven-report countdown.
     * At either side of the boundary, a second request keeps the deadline. */
    if(!PLATFORM_L6315) for(unsigned phase=100;phase<=900;phase+=800) {
        core_init(&c,0,"wake"); run(6000); SEND(1,0xAA,0x60);
        c.wait=T_KEY_COLD; c.second_at=c.now-phase;
        SEND(1,0,0); SEND(1,0,0x57); run(1000); SEND(1,0,0);
        run(6000-phase-1); CHECK(c.amp_due && c.out.amp==PIN_LOW);
        tick(); CHECK(!c.amp_due && c.amp_want);
        tick(); CHECK(c.out.amp==PIN_HIGH);
    }
    /* The policy alone also keeps it on until the sound is off. */
    for(int low=0;low<2;++low) {
        quiet.acc=true; quiet.supply=200; core_init(&c,0,"audio"); c.set.policy.flags=POLICY_AMP_ALWAYS_ON;
        run(4000); SEND(1,0xAA,0x60); SEND(1,0,0); run(7000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
        if(low) { quiet.supply=40; run(500); } else acc_lost();
        run(50); CHECK(c.out.unmute==PIN_LOW && c.out.amp==PIN_HIGH);
        run(60); CHECK(c.out.amp==PIN_LOW);
    }
    quiet.acc=true; quiet.supply=200;
    /* Ignition off: the sound goes first, the amplifier 0.1 s later. It returns by itself. */
    playing(0);
    acc_lost(); run(2); CHECK(c.out.unmute==PIN_LOW && c.out.amp==PIN_HIGH);
    run(100); CHECK(c.out.amp==PIN_LOW && last_arg(EVT_AMP)==2);
    run(3000); quiet.acc=true; run(1000); SEND(1,0xAA,0x60); run(3000); SEND(1,0,0); run(6000); CHECK(c.out.amp==PIN_LOW);
    run(600); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
    /* Low supply, soft off and a host restart. */
    playing(0); quiet.supply=40; run(700); CHECK(c.low && c.out.amp==PIN_LOW);
    playing(0); SEND(1,0,1); run(2); CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_LOW);
    playing(0); SEND(1,0xAA,0x70); run(2); CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_LOW);
    /* mute_lead_ds keeps it on longer after the mute. The next power state ends that in any case. */
    playing(0); SEND(0xF1,1,6,10); acc_lost(); run(900); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_LOW);
    run(200); CHECK(c.out.amp==PIN_LOW);
    playing(0); SEND(0xF1,1,6,255); SEND(0xF1,1,3,3); acc_lost(); run(3200); CHECK(c.power==PWR_ASK && c.out.amp==PIN_LOW);
    /* Ignition back while the amplifier is about to go off: neither it nor the mute may stick. */
    playing(0); SEND(0xF1,1,18,20); acc_lost(); run(200); CHECK(c.out.amp==PIN_HIGH);
    quiet.acc=true; run(3000); CHECK(c.out.amp==PIN_LOW && !(c.mute_reason&32));
    SEND(1,0xAA,0x60); SEND(1,0,0); run(7000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
    /* A suspended host finds it as it left it. */
    playing(0); quiet.acc=false; run(31000); SEND(1,0xAA,0x5F); run(100); SEND(1,0xAA,0x61); run(3000); SEND(1,0xAA,0x62); run(6000);
    CHECK(c.power==PWR_SLEEP && c.out.amp==PIN_RELEASED);
    quiet.acc=true; run(4000); CHECK(c.out.amp==PIN_LOW); SEND(1,0xAA,0x60); drain(); SEND(1,0,0); drain(); CHECK(SAID(1,0,0x56,1));
    run(7000);
    CHECK(c.out.amp==PIN_HIGH);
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
    SEND(1,0,5); run(10); drain(); acc_lost(); ticks(2); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    playing(0); SEND(1,0,5); run(10); drain(); quiet.supply=40; ticks(520); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    playing(0); SEND(1,0,5); run(10); drain(); SEND(1,0,1); drain(); CHECK(SAID(1,0,0,3) && !c.user_muted);
    /* The mute key while the sound is still on its way back means mute. */
    playing(0); quiet.acc=false; run(4000); quiet.acc=true; run(200); drain(); SEND(1,0,5); drain(); CHECK(SAID(1,0,0,2));
    SEND(1,0xAA,0x60); run(9000); CHECK(c.out.unmute==PIN_LOW);
    SEND(1,0,5); run(950); CHECK(c.out.unmute==PIN_HIGH);
    /* Once PA13 is active, a brief loss allows sound to return with the panel. */
    playing(0); quiet.acc=false; run(1000); quiet.acc=true; run(3300); CHECK(c.out.unmute==PIN_HIGH);
    playing(0); quiet.acc=false; run(4000); quiet.acc=true; run(5000); CHECK(c.out.unmute==PIN_LOW); run(3000); CHECK(c.out.unmute==PIN_HIGH);
    /* A supply at the threshold must not chop the sound. */
    playing(POLICY_CRANK_MUTE); unsigned edges=0; Pin was=c.out.unmute;
    for(int i=0;i<40;++i) { quiet.supply=i&1 ? 65 : 64; for(int k=0;k<20;++k) { run(1); edges+=c.out.unmute!=was; was=c.out.unmute; } }
    CHECK(edges==1); quiet.supply=200; run(310); CHECK(c.out.unmute==PIN_HIGH);
    /* The antenna supply bridges 3 s, then returns with the panel. */
    playing(0); SEND(1,0,0x63); acc_lost(); run(2500); CHECK(c.out.antenna==PIN_HIGH); run(700); CHECK(c.out.antenna==PIN_LOW);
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
static void ms(unsigned n) { while(n--) { tick(); host_takes(UINT32_MAX); } }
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
    /* Other data waits 6 ms from its first byte, or for 12 bytes. An unfinished frame waits 6 ms from its last. */
    fresh(); core_bus(&c,1); ms(5); CHECK(!blocks); ms(1); CHECK(blocks==1 && got_length==1);
    fresh(); for(unsigned i=0;i<42;++i) core_bus(&c,(uint8_t)(1+i%9));
    host_takes(UINT32_MAX); CHECK(blocks==3 && got_length==36);
    ms(6); CHECK(blocks==4 && got_length==42);
    fresh(); feed(known[0].f,4); ms(5); CHECK(!blocks); ms(1); CHECK(blocks==1 && got_length==4);
    /* A long frame (200 data bytes > old 96 B cap), and one that is too long for bus_rx. */
    uint8_t f[270]; unsigned n=frame_2e(f,1,200,7);
    fresh(); feed(f,n); host_takes(UINT32_MAX); CHECK(blocks==1 && got_length==204 && !memcmp(got,f,n));
    n=frame_2e(f,1,255,7); fresh(); feed(f,n); host_takes(UINT32_MAX); CHECK(blocks==1 && got_length==259 && !memcmp(got,f,n));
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
            tick();
            /* A key message always finds room, however far behind the link is. */
            if(t%100==50) { uint32_t before=c.dropped; SEND(1,0,0x1C); CHECK(c.dropped==before); }
            unsigned held=(uint16_t)(c.tx_head-c.tx_tail); if(held>most) most=held;
            for(room+=11.52;room>=1;--room) host_takes(1);
        }
        while(at<6) { sent[in++]=f[at]; core_bus(&c,f[at++]); }
        host_takes(UINT32_MAX); ms(10);
        CHECK(others>=50 && most<1000);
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
/* F4 03 clears the bus counts by their place in Core: all of them, and nothing beside them. */
static void clear_counters(void) {
    start();
    Health *h=&c.health;
    h->bus_errors=h->bus_ore=h->bus_fe=h->bus_ne=h->bus_ovf=h->bus_dma_hwm=7; h->uart_ore=h->uart_ovf=7; h->bus_hw_baud=38400;
    c.bus_rx_dropped=c.bus_rx_dropped_bytes=c.bus_tx_dropped=c.bus_tx_swd_dropped=c.bus_bad=c.bus_auto_acks=7;
    c.bus_dedup_dropped=c.bus_filtered_dropped=c.bus_tx_hwm=c.bus_bad_base=c.bus_probe_fe0=7;
    for(unsigned i=0;i<4;++i) c.bus_base[i]=7;
    c.bus_drop_base[0]=c.bus_drop_base[1]=7;
    c.bus_rx_bytes=c.bus_tx_bytes=c.bus_sent=c.bus_rx_frames=c.bus_valid_frames=c.bus_tx_frames=c.bus_probe_valid0=7;
    c.saves=7; c.rtc_ms=7;
    uint8_t last[sizeof c.bus_last_frame]; memset(c.bus_last_frame,0xA7,sizeof last); memcpy(last,c.bus_last_frame,sizeof last);
    SEND(0xF4,3);
    CHECK(!h->bus_errors && !h->bus_ore && !h->bus_fe && !h->bus_ne && !h->bus_ovf && !h->bus_dma_hwm);
    CHECK(!c.bus_rx_dropped && !c.bus_rx_dropped_bytes && !c.bus_tx_dropped && !c.bus_tx_swd_dropped && !c.bus_bad && !c.bus_auto_acks);
    CHECK(!c.bus_dedup_dropped && !c.bus_filtered_dropped && !c.bus_tx_hwm && !c.bus_bad_base && !c.bus_probe_fe0);
    CHECK(!c.bus_base[0] && !c.bus_base[1] && !c.bus_base[2] && !c.bus_base[3] && !c.bus_drop_base[0] && !c.bus_drop_base[1]);
    CHECK(!c.bus_rx_bytes && !c.bus_tx_bytes && !c.bus_sent && !c.bus_rx_frames && !c.bus_valid_frames && !c.bus_tx_frames && !c.bus_probe_valid0);
    CHECK(c.saves==7 && c.rtc_ms==7 && h->uart_ore==7 && h->uart_ovf==7 && h->bus_hw_baud==38400);
    CHECK(!memcmp(last,c.bus_last_frame,sizeof last));
}
/* The three groups of one-second reports take turns for as long as the unit runs. */
static void report_rotation(void) {
    start(); run(1000);
    unsigned since=0;
    for(unsigned s=0;s<600;++s) {
        run(1); ticks(999); drain();
        bool group=false;
        for(unsigned i=0;i+7<out_length;++i) if(out[i]==0x88 && out[i+1]==0x55 && out[i+4]==1 && !out[i+5] && out[i+6]==0xD1) group=true;
        if(group) { CHECK(!since || since==3); since=1; } else if(since) ++since;
    }
    CHECK(since>0);

    /* A blocked report scan keeps its phase. The closing transition is counted once. */
    for(unsigned hold=0;hold<4;++hold) {
        start();
        c.ind.report_timer=9;
        c.ind.phase=(uint8_t)((c.tick_ms+1)%100u);
        if(hold==0) c.touch_delay=20;
        else if(hold==1) c.soft_at=c.now|1u;
        else if(hold==2) { c.reboot=true; c.reboot_at=c.now; }
        else c.lost_at=(c.now-102)|1u;
        tick(); drain();
        CHECK(c.ind.report_timer==9 && !SAID(1,0,0x17,0));
    }
    start(); c.ind.report_timer=9; SEND(1,0,1); ticks(1100); drain();
    CHECK(out_length>=9 && out[0]==0x88 && out[1]==0x55 && out[2]==0 && out[3]==4 &&
          out[4]==1 && out[5]==0 && out[6]==0x17 && out[7]==0);
    start();
    c.low=true; c.lost_at=c.now|1u; c.seconds=1; c.gate=true; c.ready_intent=true;
    c.second_at=c.now-999u;
    quiet.supply=0x30;
    power_clear_ready(&c);
    tick(); drain();
    CHECK(c.low && !c.ready && c.gate);
    CHECK(!SAID(0x0A,0x40,0,0));
    CHECK(SAID(1,0,5,0xF2));
    CHECK(SAID(1,0,0xD1,0x30) && SAID(1,0,0xD2,0xFF));
    start();
    c.low=true; c.lost_at=c.now-101u; c.gate=false; c.ready_intent=false;
    c.second_at=c.now-999u; quiet.supply=0x30;
    tick(); drain();
    CHECK(!SAID(1,0,0,0x20) && !SAID(0x0A,0x40,0,0) && !SAID(1,0,0,0x31));
    c.lost_at=c.now-T_PANEL_OFF; tick(); drain();
    CHECK(SAID(1,0,0,0x20) && SAID(0x0A,0x40,0,0) &&
          SAID(1,0,0,0x31) && SAID(1,0,0x88,0));
    quiet.supply=0xFF;
    start(); c.ind.report_timer=4; SEND(1,0xAA,0x70);
    for(unsigned i=0;i<4000 && c.power==PWR_RUN;++i) tick();
    CHECK(c.power==PWR_OFF && c.ind.report_timer==5);

    /* 7E retains the ignition report but still publishes the loss and D1.
     * Sample one complete second so the three-second rotation cannot hide a gap. */
    Inputs saved=quiet;
    start(); SEND(1,0,0); SEND(0x7E,0,0,5); drain();
    quiet.acc=false;
    for(unsigned i=0;i<3;++i) {
        ticks(1000); drain();
        CHECK(SAID(1,0,0,0x20) && SAID(1,0,0xD1,quiet.supply));
        CHECK(SAID(1,0,0,0x31) && !SAID(1,0,0,0x32) && !SAID(1,0,0,0x22));
    }
    quiet=saved;
}
static void hardening(void) {
    Inputs saved=quiet;
    /* A supply that hovers between the thresholds stays low without the times running backwards. */
    playing(0); quiet.supply=40; run(1000); CHECK(c.low);
    quiet.supply=67; run(20000); CHECK(c.low && c.out.amp==PIN_LOW);
    quiet.supply=200; run(1500); CHECK(!c.low);
    /* No policy can put recovery above what a healthy battery reads. */
    playing(0); SEND(0xF1,1,1,115); run(1); CHECK(c.set.policy.low_on==115);
    SEND(0xF1,1,1,116); run(1); CHECK(c.set.policy.low_on==115);
    /* The clock keeps time with the ignition off. */
    playing(0); SEND(0x0D,26,12,27,23,59,50); quiet.acc=false; run(40000);
    CHECK(c.rtc[3]==0 && c.rtc[4]==0 && c.rtc[5]>=28 && c.rtc[5]<=30);
    /* Noise between the two light thresholds does not end the night. */
    playing(0); quiet.light=100; run(200); CHECK(c.light_filter.stable);
    for(unsigned i=0;i<2000;++i) { quiet.light=(i&1) ? 130 : 126; run(1); }
    CHECK(c.light_filter.stable);
    quiet.light=200; run(200); CHECK(!c.light_filter.stable);
    /* Edits that keep coming are written seldom while driving, and at once when the ignition goes. */
    playing(0); unsigned writes=0;
    for(unsigned i=0;i<60000;++i) {
        if(!(i%3000)) SEND(0x0B,3,(uint8_t)(20+i/3000));
        run(1);
        if(c.out.save) { ++writes; core_saved(&c,true); }
    }
    CHECK(writes>=3 && writes<=5);       /* Continuous edits still checkpoint periodically. */
    for(unsigned i=0;i<5000 && !c.out.save;++i) run(1);
    CHECK(c.out.save);
    SEND(0x0B,3,90); quiet.acc=false;
    bool stored=false;
    for(unsigned i=0;i<3000 && !stored;++i) { run(1); stored=c.out.save; }
    CHECK(stored);
    /* The mute command that names a state can be repeated. */
    playing(0); SEND(0xF1,5,1); run(1); SEND(0xF1,5,1); run(1); CHECK(c.user_muted);
    /* Raw settings for export. */
    playing(0); drain(); SEND(0xF4,8); drain(); CHECK(out_length==offsetof(Settings,macros)+7);
    quiet=saved;
}
/* Exercise complete host commands, including commands crossing power boundaries. */
static void audio_regressions(void) {
    Inputs saved=quiet;
    for(unsigned restart=0;restart<2;++restart) {
        playing(0);
        if(restart) { SEND(1,0xAA,0x70); } else { SEND(1,0,1); }
        run(10); SEND(1,0,0x57); run(100);
        CHECK(c.out.amp==PIN_LOW && c.out.unmute==PIN_LOW);
        if(!restart) { run(4000); CHECK(c.out.amp==PIN_LOW); }
    }
    for(unsigned dip=499;dip<=610;++dip) {
        playing(0); quiet.supply=40; run(dip); quiet.supply=200; run(110);
        CHECK(c.low==(dip>=500));
        CHECK((c.out.amp==PIN_LOW)==c.low);
    }
    playing(0); SEND(1,0,0x56); run(2); SEND(1,0,0); SEND(1,0,0x57); run(2);
    CHECK(c.out.amp==PIN_HIGH);
    /* A pending host stop must not truncate the power-off lead. */
    SEND(0xF1,1,18,3); SEND(0xF1,1,6,10); SEND(1,0,0x56); run(150);
    SEND(1,0xAA,0x70); run(200); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_LOW);
    run(810); CHECK(c.out.amp==PIN_LOW);

    playing(0); SEND(1,0xAA,0x71); run(10); SEND(0x76,1,0); run(20);
    SEND(1,0xAA,0x60); run(1); CHECK(c.out.mute==PIN_HIGH && c.out.unmute==PIN_HIGH);
    for(unsigned i=0;i<4;++i) { SEND(1,0,0); run(1500); }
    CHECK(c.out.mute==PIN_LOW);
    SEND(0xF1,1,7,20); SEND(1,0,5); run(10); SEND(1,0xAA,0x56); run(1);
    CHECK(c.out.unmute==PIN_LOW); run(2000); CHECK(c.out.unmute==PIN_HIGH);
    c.mute_at=c.now+1; run(1); CHECK(c.out.unmute==PIN_HIGH);

    playing(POLICY_REV_MUTE); SEND(0xF1,5,1); run(1); CHECK(SAID(0xF1,5,1));
    SEND(0xF1,5,1); run(1); CHECK(c.user_muted && c.out.unmute==PIN_LOW);
    SEND(0xF1,5,2); run(1); CHECK(c.user_muted && SAID(0xF1,255,5,255));
    quiet.reverse=true; run(20); SEND(0xF1,5,0); run(1000);
    CHECK(!c.user_muted && c.mute_reason==8);
    quiet.reverse=false; run(20); CHECK(c.out.unmute==PIN_HIGH);
    SEND(1,0,0x52); run(1); SEND(1,0,0x53); run(1); CHECK(!c.out.beep);
    for(uint8_t i=17;i<=20;++i) {
        uint8_t limit=i==19 ? 100 : 50;
        SEND(0xF1,1,i,limit); run(1); CHECK(SAID(0xF1,1,i,limit));
        SEND(0xF1,1,i,limit+1); run(1); CHECK(SAID(0xF1,255,1,i));
        CHECK(((uint8_t *)&c.set.policy)[i]==limit);
    }
    for(uint8_t from=0;from<4;++from) for(uint8_t to=0;to<4;++to) {
        SEND(0x0B,5,from); run(1); SEND(0x0B,5,to); run(1);
        CHECK((c.out.avdd0==PIN_HIGH)==!!(to&1) && (c.out.avdd1==PIN_HIGH)==!!(to&2));
    }
    quiet=saved;
}

/* Stock host commands whose effect the comparison shows; the limits are checked here. */
static void more_host_commands(void) {
    start(); SEND(1,0,0);
    SEND(1,0,0x76); ticks(1); CHECK(c.out.infrared==0xFB02FF04u); run(10);
    SEND(1,0,0x77); ticks(1); CHECK(c.out.infrared==0xFB03FF04u); run(10);
    SEND(1,0,0x76); run(50); c.out.infrared=0;
    SEND(0xE6,0,200,0,100); ticks(99); CHECK(!c.out.infrared);
    ticks(1); CHECK(c.out.infrared==0x353F55AAu); c.out.infrared=0;
    SEND(0xE6,0,100,0,100); ticks(100); CHECK(!c.out.infrared);       /* The normal corner is ignored. */
    SEND(0xE6,3,0x21,0,200); ticks(100); CHECK(!c.out.infrared);      /* 801 is off the screen. */
    SEND(0xE6,0,200,1,0xE1); ticks(100); CHECK(!c.out.infrared);      /* So is 481. */
    SEND(0xE6,0,200,0); ticks(100); CHECK(!c.out.infrared); c.out.infrared=0;
    SEND(1,2,0xA1); ticks(100); drain(); CHECK(SAID(1,2,0xA0,0));
    SEND(1,2,0xA4); ticks(100); drain(); CHECK(SAID(1,2,0xA0,4));
    SEND(1,1,0x20); ticks(100); drain(); CHECK(SAID(1,0xA1,2,0x5B));
    SEND(1,0x0A,0x40); ticks(100); drain(); CHECK(SAID(1,0,0x11,0x2B));
    SEND(1,1,0x11); run(1200); CHECK(c.source==0 && !SAID(1,0xA1,0x50,5));
    ticks(200); drain(); CHECK(SAID(1,0xA1,0x50,5));
    run(50); ticks(1000); drain(); CHECK(SAID(1,0xA1,0x50,5));         /* And again each second. */
    SEND(1,0,0x12); run(50); ticks(2000); drain(); CHECK(!SAID(1,0xA1,0x50,5));
    SEND(1,0,0x10); run(50); quiet.acc=false; run(100); ticks(2000); drain(); CHECK(!SAID(1,0xA1,0x50,5));
    start(); SEND(1,0,0);
    SEND(1,0x10,0x51); ticks(100); drain(); CHECK(SAID(1,0x10,0x50,1) && (c.set.lines&LINE_STEER_OPT));
    SEND(1,0x10,2); ticks(100); drain(); CHECK(SAID(1,0x10,0x50,1));              /* Clearing keys keeps it. */
    SEND(1,0x10,0x50); ticks(100); drain(); CHECK(SAID(1,0x10,0x50,0) && !(c.set.lines&LINE_STEER_OPT));
    SEND(0xC6,1,2,3,4); run(100);
    CHECK(c.set.panel[0][0][0]==1 && c.set.panel[0][1][1]==4 && !c.set.panel[1][13][1] && settings_valid(&c.set));
}

/* -- Sound options, state and record ---------------------------------- */
static AudioOptions options;
static void set_options(void) {
    uint8_t p[2+sizeof options]={0xF4,12};
    memcpy(p+2,&options,sizeof options); send(p,sizeof p); drain();
    CHECK(SAID(0xF4,12,0));
}
static const uint8_t *reply(uint8_t op, uint8_t sub) {
    for(unsigned i=0;i+6<=out_length;++i) if(out[i]==0x88 && out[i+1]==0x55 && out[i+4]==op && out[i+5]==sub) return out+i+4;
    static const uint8_t none[400]; FAIL("no reply"); return none;
}
static const uint8_t *diag(void) { drain(); SEND(0xF2); drain(); return reply(0xF2,1); }
static const uint8_t *stats(void) { drain(); SEND(0xF4,10); drain(); return reply(0xF4,10); }
static unsigned be(const uint8_t *p) { return (unsigned)p[0]<<8|p[1]; }
static void audio_state(void) {
    Inputs saved=quiet;
    const uint8_t *d;
    /* Waiting for the start delay, on, stopping, off, and inhibited. */
    playing(0); d=diag(); CHECK(d[59]==AMP_IS_ON && d[58]&32 && !(d[58]&2) && d[60]==0x0E && !be(d+62) && d[66]==QUIET_NONE && d[68]==c.set.avdd);
    start(); c.set.lines=LINE_AMP; SEND(1,0,0); run(500); d=diag();
    CHECK(d[59]==AMP_PENDING && be(d+62)>=5900 && be(d+62)<=6010);
    run(6100); CHECK(c.out.amp==PIN_HIGH);
    SEND(0xF1,1,18,20); SEND(1,0,0x56); run(500); d=diag(); CHECK(d[59]==AMP_STOPPING && be(d+62)>1400 && be(d+62)<=1510 && d[58]&64);
    run(1600); d=diag(); CHECK(d[59]==AMP_IS_OFF);
    playing(0); quiet.acc=false; run(1000); d=diag(); CHECK(d[59]==AMP_INHIBITED && d[66]==QUIET_POWER);
    quiet.acc=true;
    /* Why PA13 is silent, and for how long. */
    playing(0); run(12000); SEND(1,0,0xA0); run(2);
    SEND(1,0,0xA2); run(1); d=diag(); CHECK(d[66]==QUIET_HOST && d[58]&8 && !be(d+64));
    SEND(1,0,0xA0); run(1); SEND(0x76,5,0); run(10); d=diag(); CHECK(d[66]==QUIET_PULSE && c.out.mute==PIN_HIGH);
    run(360); CHECK(c.out.mute==PIN_HIGH); run(150); CHECK(c.out.mute==PIN_LOW);
    run(500); SEND(1,0xAA,0x71); run(1); d=diag(); CHECK(d[66]==QUIET_TEMP && be(d+64)>4900);
    run(6000); SEND(1,0,0x12); SEND(1,0,0x10); run(1); d=diag(); CHECK(d[66]==QUIET_SOURCE);
    run(3000); quiet.acc=false; run(200); quiet.acc=true; run(100); d=diag(); CHECK(d[66]==QUIET_DIP && c.acc);
    quiet=saved;
}
static void audio_boundaries(void) {
    Inputs saved=quiet;
    /* Only the legacy delay admits an early explicit request. */
    for(uint8_t custom=0;custom<2;++custom) {
        start(); options=(AudioOptions){.amp_start_ds=custom ? 65 : 0}; set_options();
        SEND(1,0,0); run(4499); SEND(1,0,0x57); run(1); CHECK(c.out.amp==PIN_LOW);
        SEND(1,0,0x57); run(1); CHECK((c.out.amp==PIN_HIGH)==!custom);
        run(2000); CHECK(c.out.amp==PIN_HIGH);
    }
    start(); SEND(1,0,0); run(7000); SEND(1,0,0); SEND(1,0,0x57); run(1);
    CHECK(c.out.amp==PIN_HIGH);
    /* Valid host frames establish liveness. Only AA 60 releases the startup mute here. */
    core_init(&c,0,"audio"); run(4000); SEND(1,0,0); SEND(1,0,0x57); run(6600);
    CHECK(c.alive && c.out.amp==PIN_HIGH && c.out.unmute==PIN_LOW);
    SEND(1,0xAA,0x60); run(1); CHECK(c.out.unmute==PIN_HIGH);
    /* One deadline measured from mute, identical for saved and automatic requests. */
    for(unsigned automatic=0;automatic<2;++automatic) {
        start(); c.set.policy.mute_lead_ds=5;
        if(automatic) c.set.policy.flags=POLICY_AMP_ALWAYS_ON; else c.set.lines=LINE_AMP;
        SEND(1,0,0); run(6600); CHECK(c.out.amp==PIN_HIGH);
        quiet.acc=false; run(502); CHECK(c.out.unmute==PIN_LOW && diag()[59]==AMP_STOPPING);
        run(490); CHECK(c.out.amp==PIN_HIGH); run(15); CHECK(c.out.amp==PIN_LOW);
    }
    playing(0);
    /* A shorter source or host wait cannot cancel a longer timed pulse. */
    SEND(0x76,80,0); run(5); SEND(1,0xAA,0x71); run(10); SEND(1,0,0x10); run(5100);
    CHECK(c.out.mute==PIN_HIGH && diag()[66]==QUIET_TEMP);
    run(2900); CHECK(c.out.mute==PIN_LOW);
    /* A query during loss must not consume the next valid start request. */
    quiet.acc=false; run(900); SEND(1,0,0); run(200); quiet.acc=true; run(300);
    run(10500);
    SEND(1,0,0); run(6400); CHECK(c.out.amp==PIN_LOW); run(200); CHECK(c.out.amp==PIN_HIGH);
    /* Explicit unmute cancels the intent to restore a mute on reverse exit. */
    for(uint8_t kind=0;kind<2;++kind) {
        playing(0); SEND(0xF1,5,1); quiet.reverse=true; run(50);
        CHECK(!c.user_muted && c.mute_kept);
        if(kind) { SEND(1,0xAA,0x56); } else { SEND(0xF1,5,0); SEND(0xF1,5,0); }
        quiet.reverse=false; run(1000);
        CHECK(!c.user_muted && !c.mute_kept && c.out.unmute==PIN_HIGH);
    }
    /* The host silence latch survives both a real host power cut and a suspend. */
    for(uint8_t kind=0;kind<2;++kind) for(uint8_t code=0xA1;code<=0xA2;++code) {
        playing(0); SEND(1,0,code); run(5);
        if(kind) {
            quiet.acc=false; run(31000); SEND(1,0xAA,0x5F); run(100);
            SEND(1,0xAA,0x61); run(3000); SEND(1,0xAA,0x62); run(6000);
            CHECK(c.power==PWR_SLEEP); quiet.acc=true; run(4000);
        } else {
            SEND(1,0xAA,0x70); run(1100); CHECK(c.power==PWR_OFF);
            run(8000);
        }
        SEND(1,0xAA,0x60); SEND(1,0,0); run(7000);
        CHECK(c.out.mute==PIN_LOW && !c.host_silent && diag()[66]!=QUIET_HOST);
        SEND(1,0,0xA0); run(1); CHECK(c.out.mute==PIN_LOW);
    }
    /* Returning to DVD before the delayed exit cancels the radio notice.
     * Standby also leaves the DVD source. No duplicate notices on repeated selection. */
    for(uint8_t command=0x12;command<=0x1C;command+=10) {
        playing(0); SEND(1,0,0x10); run(5); SEND(1,0,command); ticks(40); drain();
        CHECK(!SAID(1,0xA1,2,0x5A));
        SEND(1,0,command); SEND(1,0,0x10); ticks(60); drain();
        CHECK(!SAID(1,0xA1,2,0x5A) && c.source==0 && !c.standby);
        ticks(20); drain(); CHECK(!SAID(1,0xA1,2,0x5A));
        ticks(200); drain(); CHECK(!SAID(1,0xA1,2,0x5A));
    }
    playing(0);
    /* Flash can be deferred for IR or a beep after the one-tick request. */
    SEND(0x0B,5,2); run(5100); CHECK(!c.out.save && !c.dirty && diag()[67]==1);
    core_saved(&c,false); CHECK(diag()[67]==2); run(T_SAVE_RETRY-1); tick(); CHECK(c.out.save);
    core_saved(&c,true); CHECK(diag()[67]==0);
    quiet=saved;
}
static void amp_gate(void) {
    Inputs saved=quiet;
    /* The host asks for the full state and the amplifier while the unit goes down. */
    for(unsigned at=0;at<40000;at+=733) {
        playing(0); acc_lost(); run(100+at); CHECK(c.out.amp!=PIN_HIGH);
        SEND(1,0,0); SEND(1,0,0x57);
        for(unsigned i=0;i<300;++i) { run(1); if(c.out.amp==PIN_HIGH) { FAIL("amplifier on without ignition"); break; } }
        CHECK(c.audio.amp_blocked==1 || !c.ready);
        quiet.acc=true;
    }
    /* A state request during a soft off must not take back the stop. */
    playing(0); SEND(0xF1,1,6,100); SEND(1,0,1); run(100); SEND(1,0,0); run(9000); CHECK(c.out.amp==PIN_HIGH);
    run(1100); CHECK(c.out.amp==PIN_LOW); run(9000); CHECK(c.out.amp==PIN_LOW);
    playing(0); quiet.supply=40; run(800); SEND(1,0,0); SEND(1,0,0x57); run(100); CHECK(c.low && c.out.amp==PIN_LOW);
    quiet=saved;
}
static void sound_options(void) {
    Inputs saved=quiet;
    /* Bad values change nothing. */
    playing(0); uint8_t bad[26]={0xF4,12}; bad[3]=5; send(bad,26); drain(); CHECK(SAID(0xF4,12,1) && !c.set.audio.source_gain[0][1]);
    SEND(0xF4,12,0); drain(); CHECK(SAID(0xF4,12,1));
    /* The former gain options are kept and answered, but PF0 and PF1 feed the panel's AVDD: only 0B 05 moves them. */
    options=(AudioOptions){.source_gain={{1,4},{7,2}}, .call_gain=3, .reverse_gain=1};
    set_options(); SEND(0xF4,11); drain(); { const uint8_t *p=reply(0xF4,11); CHECK(!memcmp(p+2,&options,sizeof options)); }
    SEND(0x0B,5,2); run(1); CHECK(AVDD(2));
    SEND(1,0,0x12); run(1); CHECK(c.source==1 && AVDD(2) && c.out.unmute==PIN_HIGH);
    SEND(1,0,0x1C); run(1); CHECK(c.standby && AVDD(2)); quiet.reverse=true; run(20); CHECK(c.reverse && AVDD(2));
    quiet.reverse=false; run(20); SEND(1,0,0x17); run(1); CHECK(c.source==7 && AVDD(2));
    SEND(0xF1,6,VEH_REVERSE,0,0); run(2); CHECK(AVDD(2)); SEND(0xF1,6,0,0,0); run(2);
    options=(AudioOptions){.gain_mute_10ms=5}; set_options(); run(200); CHECK(AVDD(2) && c.out.unmute==PIN_HIGH);
    SEND(0x0B,5,1); run(1); CHECK(AVDD(1) && c.out.unmute==PIN_HIGH && !c.mute_more);
    options=(AudioOptions){.source_mute_10ms=20}; set_options(); SEND(1,0,0x12); run(1);
    CHECK(c.out.unmute==PIN_LOW && c.mute_more==MORE_SOURCE); run(190); CHECK(c.out.unmute==PIN_LOW); run(15); CHECK(c.out.unmute==PIN_HIGH);
    SEND(1,0,0x12); run(2); CHECK(c.out.unmute==PIN_HIGH);
    /* The mute in reverse lasts a little longer, and only with that mute on. */
    options=(AudioOptions){.reverse_lag_ds=5}; set_options();
    quiet.reverse=true; run(50); quiet.reverse=false; run(20); CHECK(c.out.unmute==PIN_HIGH);
    SEND(0xF1,1,16,POLICY_REV_MUTE); quiet.reverse=true; run(50); CHECK(c.out.unmute==PIN_LOW);
    quiet.reverse=false; run(480); CHECK(c.out.unmute==PIN_LOW && c.mute_reason==8 && c.mute_more==MORE_REVERSE_LAG); run(40); CHECK(c.out.unmute==PIN_HIGH);
    /* The amplifier rests after it stopped, also when asked at once. */
    playing(0); options=(AudioOptions){.amp_rest_ds=20}; set_options();
    SEND(1,0,0x56); run(5); SEND(1,0,0x57); run(1900); CHECK(c.out.amp==PIN_LOW);
    { const uint8_t *d=diag(); CHECK(d[59]==AMP_INHIBITED && be(d+62)>0); }
    run(150); CHECK(c.out.amp==PIN_HIGH);
    /* Start delay after a host start, and a shorter one while the host kept its power. */
    start(); options=(AudioOptions){.amp_start_ds=90,.amp_warm_ds=20}; set_options(); SEND(1,0,0); SEND(1,0,0x57);
    run(8900); CHECK(c.out.amp==PIN_LOW); run(150); CHECK(c.out.amp==PIN_HIGH);
    quiet.acc=false; run(3000); CHECK(c.out.amp==PIN_LOW); quiet.acc=true; run(200); SEND(1,0xAA,0x60); SEND(1,0,0);
    run(1900); CHECK(c.out.amp==PIN_LOW); run(150); CHECK(c.out.amp==PIN_HIGH);
    /* Beeps: kept over a restart only when asked to, twice for a long press, three times for heat. */
    playing(0); SEND(1,0,0x53); drain(); CHECK(!c.set.audio.flags);
    options=(AudioOptions){.flags=AUDIO_KEEP_BEEP}; set_options(); CHECK(c.set.audio.flags==(AUDIO_KEEP_BEEP|AUDIO_BEEP_IS_OFF));
    { Settings kept=c.set; core_init(&c,&kept,"test"); CHECK(c.beep_off); }
    playing(0); options=(AudioOptions){.flags=AUDIO_BEEP_LONG|AUDIO_BEEP_WARN}; set_options();
    SEND(0xF1,1,23,90); SEND(0xF1,2,95); unsigned tones=0; bool was=false;
    for(unsigned i=0;i<1000;++i) { run(1); tones+=c.out.beep && !was; was=c.out.beep; }
    CHECK(tones==3);
    SEND(0xF1,2,50); SEND(0xF1,2,95); run(1); SEND(1,0,0x53); for(unsigned i=0;i<500;++i) { run(1); CHECK(!c.out.beep); }
    quiet=saved;
}
static void audio_history(void) {
    Inputs saved=quiet;
    playing(0); SEND(0xF4,10,1); drain(); const uint8_t *d=stats(); CHECK(!be(d+3) && !be(d+5) && !be(d+7));
    quiet.supply=150; SEND(1,0,0x56); run(5); SEND(1,0,0x57); run(100); quiet.supply=120; run(500); quiet.supply=200; run(4400);
    d=stats(); CHECK(be(d+3)==1 && be(d+5)==1 && be(d+15)>=4 && be(d+15)<=5 && d[25]==120 && d[26]==120);
    SEND(1,0,1); run(1); SEND(1,0,0x57); d=stats(); CHECK(be(d+7)==1);
    /* In order, by the millisecond, and the newest entries survive any number of changes. */
    playing(0); uint32_t from=c.now; SEND(1,0,5); run(1); SEND(1,0,5); run(1); drain(); SEND(0xF4,9); drain();
    d=reply(0xF4,9); CHECK(d[9]>20 && (d[9]==TRACE_MAX || d[9]==c.audio.traced));
    uint32_t last=0; bool low=false;
    for(unsigned i=0;i<d[9];++i) {
        const uint8_t *e=d+10+i*6; uint32_t t=(uint32_t)be(e)<<16|be(e+2);
        CHECK(t>=last && t<=c.now); last=t; low|=t==from+1 && e[4]==TRACE_PB6 && e[5]==PIN_LOW;
    }
    CHECK(low);
    c.audio.traced=59995;
    for(uint8_t i=0;i<60;++i) audio_note(&c,40,i);
    drain(); SEND(0xF4,9); drain(); d=reply(0xF4,9);
    for(unsigned i=0;i<TRACE_MAX;++i) CHECK(d[10+i*6+4]==40 && d[10+i*6+5]==20+i);
    quiet=saved;
}
/* Any sequence of commands and faults: the amplifier never starts without ignition and supply,
 * never outlives the longest hold, and PB6 is on only while no cause is set. */
static void audio_soak(void) {
    Inputs saved=quiet;
    uint32_t seed=7; unsigned down=0, rises=0;
    playing(0);
    for(unsigned i=0;i<400000;++i) {
        seed=seed*1103515245u+12345u; unsigned v=seed>>16;
        if(!(v%97)) switch(v/97%16) {
        case 0: quiet.acc=seed%8!=0; break;
        case 1: quiet.supply=seed%8 ? 200 : 40; break;
        case 2: quiet.reverse=!quiet.reverse; break;
        case 3: SEND(1,0,0x57); break; case 4: SEND(1,0,0x56); break;
        case 5: SEND(1,0,0); break; case 6: SEND(1,0,5); break;
        case 7: if(!(i%40)) SEND(1,0xAA,0x70); break;
        case 8: if(!(i%40)) SEND(1,0,1); break;
        case 9: SEND(1,0xAA,0x71); break; case 10: SEND(0x0B,5,(uint8_t)(i&3)); break;
        case 11: SEND(1,0,(uint8_t)(0x10+i%16)); break;
        case 12: SEND(0xF1,1,(uint8_t)(17+(i&1)),(uint8_t)(i%30)); break;
        case 13: SEND(0xF1,1,16,(uint8_t)(i&(POLICY_AMP_ALWAYS_ON|POLICY_REV_MUTE|POLICY_CRANK_MUTE))); break;
        case 14: options=(AudioOptions){.gain_mute_10ms=(uint8_t)(i%10),.source_mute_10ms=(uint8_t)(i%7),.amp_rest_ds=(uint8_t)(i%9),
            .amp_start_ds=(uint8_t)(i%20),.reverse_gain=(uint8_t)(i%5),.call_gain=(uint8_t)(i%4),.reverse_lag_ds=(uint8_t)(i%6)}; set_options(); break;
        default: SEND(1,0xAA,0x60);
        }
        bool was=c.out.amp==PIN_HIGH; run(1); bool on=c.out.amp==PIN_HIGH, up=c.acc && !c.low && !c.soft && !c.soft_at && !c.reboot && c.power==PWR_RUN;
        rises+=on && !was;
        if(on && !was && !up) { FAIL("amplifier started while down"); break; }
        down=up ? 0 : down+1;
        if(on && down>5100) { FAIL("amplifier outlives the hold"); break; }
        if(c.power==PWR_RUN && (c.out.unmute==PIN_HIGH)!=(c.mute_reason==0)) { FAIL("mute without a cause"); break; }
        if(!settings_valid(&c.set)) { CHECK(false); break; }
    }
    CHECK(rises>=15);
    /* Hundreds of ignition cycles end as they began. */
    playing(0); for(unsigned i=0;i<300;++i) { acc_lost(); run(200); quiet.acc=true; run(100); SEND(1,0xAA,0x60); SEND(1,0,0); run(7000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH && !c.mute_reason); }
    CHECK(c.audio.amp_starts>=300);
    quiet=saved;
}
/* Every source command: what is reported, and that standby and a mute survive the right ones. */
static void source_map(void) {
    static const uint8_t map[][2]={{0x10,0},{0x11,2},{0x12,1},{0x14,4},{0x15,5},{0x17,7},{0x18,8},{0x19,9},{0x1F,9},{0x1A,0x15},{0x1B,0x0E},
        {0x1E,7},{0x23,0x20},{0x24,0x21},{0x25,0x22},{0x26,0x23},{0x28,0x41},{0x29,0x42},{0x2A,0x43},{0x2B,0x44},{0x2C,0x45}};
    Inputs saved=quiet;
    for(unsigned i=0;i<sizeof map/sizeof *map;++i) {
        uint8_t before=map[i][1]==1 ? 0x12 : 0x11;
        playing(0); SEND(1,0,before==0x12 ? 0x11 : 0x12); SEND(1,0,5); run(5); drain();
        SEND(1,0,map[i][0]); drain();
        if(c.source!=map[i][1]) { printf("source command %02X\n",map[i][0]); ++failures; }
        CHECK(c.user_muted);
        SEND(1,0,map[i][0]); drain(); CHECK(!SAID(1,0,4,map[i][1]));      /* Repeated: silent. */
        /* In standby 18 and 1B are ignored, the others end it. */
        SEND(1,0,0x1C); drain(); CHECK(c.standby); SEND(1,0,map[i][0]); drain();
        CHECK(c.standby==(map[i][0]==0x18 || map[i][0]==0x1B));
    }
    /* Reverse: sources, standby and a soft off are ignored, and the real source or standby is reported after it. */
    playing(0); SEND(1,0,0x12); quiet.reverse=true; run(50); SEND(1,0,0x11); SEND(1,0,0x1C); SEND(1,0,1); run(3000);
    CHECK(c.source==1 && !c.standby && !c.soft_at && !c.soft); drain();
    quiet.reverse=false; run(2400); drain(); CHECK(!SAID(1,0,4,1)); ticks(150); drain(); CHECK(SAID(1,0,4,1) && !SAID(1,0,4,14));
    playing(0); SEND(1,0,0x1C); quiet.reverse=true; run(3000); quiet.reverse=false; run(2450); ticks(100); drain(); CHECK(SAID(1,0,0,0x10) && c.standby);
    /* The user's mute is lifted for reverse and returns, unless the host drops it or the mute in reverse is on. */
    playing(0); SEND(1,0,5); run(10); drain(); quiet.reverse=true; ticks(20); drain(); CHECK(SAID(1,0,0,3)); run(950); CHECK(c.out.unmute==PIN_HIGH);
    drain(); quiet.reverse=false; ticks(20); drain(); CHECK(SAID(1,0,0,2) && c.out.unmute==PIN_LOW);
    quiet.reverse=true; run(20); SEND(1,0,5); quiet.reverse=false; run(1000); CHECK(!c.user_muted && c.out.unmute==PIN_HIGH);
    quiet.reverse=true; run(20); SEND(1,0,5); run(5); CHECK(!c.user_muted); quiet.reverse=false; run(20);
    SEND(1,0,5); quiet.reverse=true; run(20); acc_lost(); run(100); quiet.acc=true; quiet.reverse=false; run(20); CHECK(!c.user_muted);
    playing(POLICY_REV_MUTE); SEND(1,0,5); quiet.reverse=true; run(1500); CHECK(c.mute_reason==9 && c.user_muted);
    quiet.reverse=false; run(20); CHECK(c.mute_reason==1);
    /* The silence of the idle source covers later changes. A state request ends the short mute. */
    playing(0); run(11000); SEND(1,0,0x12); SEND(1,0,0x10); run(1200); SEND(1,0,0x12); run(890); CHECK(c.out.mute==PIN_HIGH); run(150); CHECK(c.out.mute==PIN_LOW);
    SEND(1,0xAA,0x71); run(300); CHECK(c.out.unmute==PIN_LOW); SEND(1,0,0); run(2); CHECK(c.out.unmute==PIN_HIGH && c.out.mute==PIN_HIGH);
    SEND(1,0xAA,0x71); run(100); CHECK(c.b91 && c.out.unmute==PIN_LOW);
    drain(); SEND(1,0,0); ticks(2); drain();
    CHECK(!SAID(1,1,0x21,1) && c.out.unmute==PIN_HIGH && c.out.mute==PIN_HIGH);
    /* A short dip still counts as low for 1.1 s. A glitch under 5 ms does nothing. */
    playing(0); run(11000); quiet.supply=40; run(4); quiet.supply=200; run(5); CHECK(c.out.mute==PIN_LOW);
    quiet.supply=40; run(530); quiet.supply=200; CHECK(c.low); run(2270); CHECK(c.low); run(30); CHECK(!c.low);
    /* A beep within 0.1 s of the last is ignored without an answer. */
    playing(0); SEND(1,0,0x52); run(80); drain(); SEND(1,0,0x52); drain(); CHECK(!SAID(1,0,0x31,0)); run(30); SEND(1,0,0x52); drain(); CHECK(SAID(1,0,0x31,0));
    quiet=saved;
}
static void adapter_extended(void) {
    /* CAN-01: Truncated and overlong 5A A5 / AA 55 dropped under POLICY_BUS_CHECK. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX); got_length=0;
    const uint8_t trunc_5a[]={0x5A,0xA5,5,0x12,1,2};
    feed(trunc_5a,sizeof trunc_5a); ms(65);
    CHECK(got_length==0 && c.bus_bad==1);
    const uint8_t good_5a[]={0x5A,0xA5,3,0x12,1,2,3,0x1A};
    feed(good_5a,sizeof good_5a); host_takes(UINT32_MAX);
    CHECK(got_length==8 && !memcmp(got,good_5a,8));
    /* bus_sum=2 (plain sum) and bus_sum=1 (unchecked) on 5A A5. */
    SEND(0xF1,1,21,2); got_length=0;
    const uint8_t sum_5a[]={0x5A,0xA5,3,0x12,1,2,3,0x1B};
    feed(sum_5a,sizeof sum_5a); host_takes(UINT32_MAX);
    CHECK(got_length==8 && !memcmp(got,sum_5a,8));
    SEND(0xF1,1,21,1); got_length=0;
    const uint8_t any_5a[]={0x5A,0xA5,3,0x12,1,2,3,0x99};
    feed(any_5a,sizeof any_5a); host_takes(UINT32_MAX);
    CHECK(got_length==8 && !memcmp(got,any_5a,8));
    SEND(0xF1,1,21,0);
    /* CAN-03: 0xFC single-byte NACK + bad-CRC 0x2E cleanly separated & bad 0x2E dropped. */
    got_length=0; c.bus_bad=0;
    const uint8_t fc_bad[]={0xFC,0x2E,0x20,2,1,1,0x00};
    feed(fc_bad,sizeof fc_bad); ms(10);
    CHECK(got_length==1 && got[0]==0xFC && c.bus_bad==1);
    /* CAN-04: AA 55 [type, len] profile (CAN_PROF_AA55_TL=4) and 55 AA [len, type] (5). */
    SEND(0xF5,4,CAN_PROF_AA55_TL,0,0,0,0,0,0,0); host_takes(UINT32_MAX); got_length=0;
    const uint8_t aa_tl[]={0xAA,0x55,0x20,2,1,2,(uint8_t)~(0x20+2+1+2)};
    feed(aa_tl,sizeof aa_tl); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof aa_tl && !memcmp(got,aa_tl,sizeof aa_tl));
    SEND(0xF5,4,CAN_PROF_55AA_LT,0,0,0,0,0,0,0); host_takes(UINT32_MAX); got_length=0;
    const uint8_t f55[]={0x55,0xAA,2,0x20,1,2,(uint8_t)(2+0x20+1+2-1)};
    feed(f55,sizeof f55); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof f55 && !memcmp(got,f55,sizeof f55));
    /* CAN-05: Multi-slot 0x67 baud queue preserves intermediate speed boundary. */
    fresh();
    SEND(0xE9,0x11,0x11); SEND(0x67,0,0x4B,0); /* 19200 */
    SEND(0xE9,0x22); SEND(0x67,0,0xE1,0);      /* 57600 */
    SEND(0xE9,0x33);
    CHECK(core_bus_tx(&c)==0x11 && core_bus_tx(&c)==0x11 && core_bus_tx(&c)==-1);
    run(1); CHECK(core_baud_due(&c) && c.out.baud==19200);
    core_baud_applied(&c); run(1);
    CHECK(core_bus_tx(&c)==0x22 && core_bus_tx(&c)==-1);
    CHECK(core_baud_due(&c) && c.out.baud==57600);
    core_baud_applied(&c);
    CHECK(core_bus_tx(&c)==0x33 && core_bus_tx(&c)==-1 && !c.baud_hold);
    /* OPT-01: Immediate Auto-ACK (auto_ack_ms=1) + host 0xFF dedup; Fallback Auto-ACK (20 ms). */
    fresh(); SEND(0xF5,4,CAN_PROF_2E,0,1,0,0,0,0,0); host_takes(UINT32_MAX);
    uint8_t key_dn[6]; (void)frame_2e(key_dn,0x20,2,1);
    feed(key_dn,6); CHECK(core_bus_tx(&c)==0xFF && c.bus_auto_acks==1);
    SEND(0xE9,0xFF); CHECK(core_bus_tx(&c)==-1); /* Deduped! */
    SEND(0xF5,4,CAN_PROF_2E,0,20,0,0,0,0,0);
    feed(key_dn,6); CHECK(core_bus_tx(&c)==-1);
    run(22); CHECK(core_bus_tx(&c)==0xFF && c.bus_auto_acks==2);
    /* OPT-09: Traffic shaping dedup & drop filters (F5 05). */
    fresh(); SEND(0xF5,5,0,0x24,CAN_FILT_DEDUP,10,0); SEND(0xF5,5,1,0x25,CAN_FILT_DROP,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t f24[6], f25[6]; (void)frame_2e(f24,0x24,2,5); (void)frame_2e(f25,0x25,2,9);
    feed(f24,6); feed(f24,6); feed(f25,6); host_takes(UINT32_MAX);
    CHECK(got_length==6 && c.bus_dedup_dropped==1 && c.bus_filtered_dropped==1);
    /* OPT-06 & OPT-07: MCU CAN signal rules (Reverse, SWC->Macro+suppress). */
    fresh();
    SEND(0xF5,6,0,CAN_PROF_2E,0x24,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    SEND(0xF5,6,1,CAN_PROF_2E,0x20,0,0x00,0x01,CAN_SIG_SWC,2,1); /* suppress=1 */
    SEND(0xF4,7,0,2,TRIGGER_SHORT,MACRO_MUTE,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t rev_on[6]; (void)frame_2e(rev_on,0x24,2,1);
    feed(rev_on,6); ms(2); CHECK(c.can_reverse && c.out.camera==PIN_LOW);
    uint8_t swc_dn[6]={0x2E,0x20,2,1,1,0xDB};
    feed(swc_dn,6); ms(2); CHECK(c.user_muted && got_length==6); /* rev_on forwarded, swc_dn suppressed! */
    /* OPT-05: F1 06 Host vehicle bridge (moving blocks EB 00 01, door triggers RAP). */
    fresh();
    SEND(0xF1,6,VEH_MOVING|VEH_NIGHT,35,50); run(2);
    SEND(0xEB,0,1); CHECK(!c.out.bootloader); /* Blocked while moving! */
    SEND(1,0xAA,0x5A); SEND(1,0xAA,0x5B); SEND(1,0xAA,0x5C);
    CHECK(!c.reboot && !c.handshake);
    SEND(0xF1,6,0,0,0); run(2);
    SEND(0xEB,0,1); CHECK(c.out.bootloader);
    /* F5 00 status + F5 01 tap + F5 02 inject + F5 07 reset. */
    fresh(); drain(); SEND(0xF5,1,1); drain();
    SEND(0xF5,2,0,0x2E,0x20,2,1,1,0xDB); drain();
    CHECK(SAID(0xF5,2,0,0) && SAID(0xE9,0x2E,0x20,2,1,1,0xDB));
    drain(); SEND(0xF5,0); drain();
    CHECK(out_length>=60 && out[4]==0xF5 && out[5]==0);
    SEND(0xF5,7); drain(); CHECK(SAID(0xF5,7,0));
    /* EVT_BUS_ERR encodes 2-bit class (FE=2 -> 0x80 | count). */
    fresh(); c.health.bus_fe=20; run(2);
    CHECK(last_arg(EVT_BUS_ERR)==(uint8_t)((2u<<6)|20u));

    /* 100% Wire Protocol Coverage Matrix: XOR, ~sum, AUTO disambiguation, FD, A5 5A, STX..ETX, SLCAN, 921600 bps. */
    /* 1. 921600 bps (0x0E1000) accepted by baud_ok(). */
    fresh(); SEND(0x67,0x0E,0x10,0x00); run(2);
    CHECK(c.out.baud==921600u);
    /* 2. XOR checksum (bus_sum=3) on 5A A5 + ~sum (bus_sum=4) on A5 5A. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,3); /* XOR */
    host_takes(UINT32_MAX); got_length=0;
    uint8_t hiw_xor[]={0x5A,0xA5,0x02,0x20,0x01,0x05,(uint8_t)(0x02^0x20^0x01^0x05)};
    uint8_t hiw_bad[]={0x5A,0xA5,0x02,0x20,0x01,0x05,0xFF};
    feed(hiw_xor,sizeof hiw_xor); feed(hiw_bad,sizeof hiw_bad); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof hiw_xor && c.bus_bad==1);
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,4); /* ~sum */
    SEND(0xF5,4,CAN_PROF_A55A,0,1,0,0,0,0,0); /* A5 5A + immediate Auto-ACK */
    host_takes(UINT32_MAX); got_length=0;
    uint8_t a55a_ok[]={0xA5,0x5A,0x02,0x20,0x01,0x01,(uint8_t)~(0x02+0x20+0x01+0x01)};
    feed(a55a_ok,sizeof a55a_ok); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof a55a_ok && c.bus_det_profile==CAN_PROF_A55A && core_bus_tx(&c)==0xFF);
    /* 3. CAN_PROF_AUTO disambiguates AA 55 [type,len] and recognizes 55 AA & A5 5A. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF5,4,CAN_PROF_AUTO,0,1,0,0,0,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t aa_tl2[]={0xAA,0x55,0x20,0x02,0x01,0x01,(uint8_t)~(0x20+0x02+0x01+0x01)};
    feed(aa_tl2,sizeof aa_tl2); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof aa_tl2 && c.bus_det_profile==CAN_PROF_AA55_TL && core_bus_tx(&c)==0xFF);
    /* 4. CAN_PROF_FD (Bagoo/Daojun/PSA) checksum + CAN signal rule. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,3); /* XOR */
    SEND(0xF5,4,CAN_PROF_FD,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_FD,0x24,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t fd_ok[]={0xFD,0x05,0x24,0x01,0x00,(uint8_t)(0x05^0x24^0x01^0x00)};
    uint8_t fd_bad[]={0xFD,0x05,0x24,0x01,0x00,0x00};
    feed(fd_ok,sizeof fd_ok); feed(fd_bad,sizeof fd_bad); ms(65); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof fd_ok && c.bus_bad==1 && c.can_reverse && c.bus_det_profile==CAN_PROF_FD);
    /* 5. CAN_PROF_STX_ETX (0x02..0x03) XOR checksum + CAN signal rule. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,3); /* XOR */
    SEND(0xF5,4,CAN_PROF_STX_ETX,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_STX_ETX,0x24,0,0x01,0x01,CAN_SIG_ILLUM,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t stx_ok[]={0x02,0x24,0x01,(uint8_t)(0x24^0x01),0x03};
    uint8_t stx_bad[]={0x02,0x24,0x01,0x00,0x03};
    feed(stx_ok,sizeof stx_ok); feed(stx_bad,sizeof stx_bad); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof stx_ok && c.bus_bad==1 && c.can_night && c.bus_det_profile==CAN_PROF_STX_ETX);
    /* 6. CAN_PROF_SLCAN syntax validation + binary payload decode into CAN signal rule. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK);
    SEND(0xF5,4,CAN_PROF_SLCAN,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_SLCAN,0x23,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    host_takes(UINT32_MAX); got_length=0;
    const uint8_t slcan_ok[]="t12320102\r";
    const uint8_t slcan_bad[]="tZZZ20102\r";
    feed(slcan_ok,10); feed(slcan_bad,10); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==10 && c.bus_bad==1 && c.can_reverse && c.bus_det_profile==CAN_PROF_SLCAN);
    /* Forward control and remote requests without interpreting either as signal data. */
    const uint8_t slcan_control[]="O\rr1232\r";
    got_length=0;
    feed(slcan_control,sizeof slcan_control-1); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof slcan_control-1 && !memcmp(got,slcan_control,got_length));
    CHECK(c.bus_rx_frames==3 && c.bus_valid_frames==1 && c.bus_bad==1);
    /* An empty SLCAN line is malformed, even though ACKs elsewhere are one byte. */
    got_length=0;
    core_bus(&c,'\r'); ms(8); host_takes(UINT32_MAX);
    CHECK(!got_length && c.bus_bad==2 && c.bus_rx_frames==3);
    /* 7. CAN_PROF_BIN_CAN (OpenFYT compact binary CAN-FD with CRC-8 SMBus). */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK);
    SEND(0xF5,4,CAN_PROF_BIN_CAN,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_BIN_CAN,0x23,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t bcan_ok[]={0xAA,0xFD,0x01,0x00,0x00,0x01,0x23,0x02,0x01,0x55,0x00};
    { uint8_t crc=0; for(unsigned i=2;i<10;++i) { crc^=bcan_ok[i]; for(unsigned b=0;b<8;++b) crc=(uint8_t)((crc&0x80u)?(((unsigned)crc<<1)^0x07u):((unsigned)crc<<1)); } bcan_ok[10]=crc; }
    uint8_t bcan_bad[sizeof bcan_ok]; memcpy(bcan_bad,bcan_ok,sizeof bcan_ok); bcan_bad[10]^=0xFF;
    feed(bcan_ok,sizeof bcan_ok); feed(bcan_bad,sizeof bcan_bad); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof bcan_ok && c.bus_bad==1 && c.can_reverse && c.bus_det_profile==CAN_PROF_BIN_CAN);
    /* 8. F5 09 hardware loopback self-test (ok, mismatch, timeout). */
    fresh(); drain(); SEND(0xF5,9);
    uint8_t lb[4]; for(int i=0;i<4;++i) lb[i]=(uint8_t)core_bus_tx(&c);
    CHECK(lb[0]==0xAA && lb[1]==0x55 && lb[2]==0xF5 && lb[3]==0x09);
    feed(lb,4); drain(); CHECK(SAID(0xF5,9,0));
    drain(); SEND(0xF5,9); core_bus(&c,0x00); drain(); CHECK(SAID(0xF5,9,2));
    drain(); SEND(0xF5,9); for(int t=0;t<55;++t) tick(); drain(); CHECK(SAID(0xF5,9,1));
    /* 9. CAN_FLAG_WAKE_EXTI wakes from PWR_SLEEP on bus_wake. */
    Inputs saved_q=quiet;
    fresh(); SEND(0xF5,4,0,0,0,CAN_FLAG_WAKE_EXTI,0,0,0,0);
    quiet.acc=false; run(31000); SEND(1,0xAA,0x5F); run(100); SEND(1,0xAA,0x61); run(3000); SEND(1,0xAA,0x62); run(6000);
    CHECK(c.power==PWR_SLEEP);
    quiet.bus_wake=true; run(5); quiet.bus_wake=false;
    CHECK(c.power==PWR_WAKE || c.power==PWR_RUN);
    quiet=saved_q;

    /* Review regression tests (#2-#8, #11-#13): */
    /* #2 & #3: CAN handbrake & reverse expire after 5 s, clear on ACC off, and handbrake is fail-closed with wire. */
    fresh();
    SEND(0xF5,6,0,CAN_PROF_2E,0x24,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    SEND(0xF5,6,1,CAN_PROF_2E,0x24,1,0x01,0x01,CAN_SIG_HANDBRAKE,0,0);
    uint8_t hb_rev[]={0x2E,0x24,2,1,1,(uint8_t)~(0x24+2+1+1)};
    feed(hb_rev,sizeof hb_rev); run(10);
    CHECK(c.can_reverse && c.can_handbrake_valid && c.can_handbrake);
    quiet.handbrake=false; run(100); /* Wire released -> must NOT report parked even when CAN says parked! */
    CHECK(!c.handbrake);
    run(5100); /* 5 s silence -> both reverse and handbrake expire! */
    CHECK(!c.can_reverse && !c.can_handbrake_valid && !c.can_handbrake);
    quiet=saved_q;
    /* #4 & #5: CAN SWC release-as-code-0 works, and stuck-key guard latches without repeating. */
    fresh();
    SEND(0xF5,4,CAN_PROF_2E,0,0,CAN_FLAG_STUCK_KEY,0,5,0,0); /* 0.5 s stuck guard */
    SEND(0xF5,6,0,CAN_PROF_2E,0x20,0,0x00,0x01,CAN_SIG_SWC,2,1);
    SEND(0xF4,7,0,2,TRIGGER_SHORT,MACRO_MUTE,0);
    uint8_t swc_k1_dn[]={0x2E,0x20,2,1,1,0xDB};
    uint8_t swc_rel0[] ={0x2E,0x20,2,0,0,0xDD};
    feed(swc_k1_dn,6); ms(2); CHECK(c.user_muted);
    /* Held for 1.2 s with repeated down frames: guard latches, must NOT toggle mute again! */
    for(int i=0;i<12;++i) { feed(swc_k1_dn,6); run(100); }
    CHECK(c.user_muted && c.can_swc_latched);
    /* Release sent as key code 0 clears latch so next press toggles mute off! */
    feed(swc_rel0,6); ms(2); CHECK(c.can_swc_key==0xFF && !c.can_swc_latched);
    feed(swc_k1_dn,6); ms(2); CHECK(!c.user_muted);
    /* #6 & #11: Auto-baud ignores bad-CRC frames and CAN_FLAG_AUTO_BAUD auto-starts on FE mismatch. */
    fresh(); SEND(0xF5,4,CAN_PROF_2E,0,0,CAN_FLAG_AUTO_BAUD,0,0,0,0);
    c.health.bus_fe=20; run(2);
    CHECK(c.bus_baud_mismatch && c.bus_probe_state==1);
    uint8_t bad2e[]={0x2E,0x20,2,1,1,0x00}; /* Bad CRC! */
    feed(bad2e,6); run(10);
    CHECK(c.bus_probe_state==1); /* Must NOT lock on bad CRC! */
    /* #8: Immediate Auto-ACK burst dedup suppresses 2 host 0xFFs for 2 rapid frames. */
    fresh(); SEND(0xF5,4,CAN_PROF_2E,0,1,0,0,0,0,0);
    feed(swc_k1_dn,6); feed(swc_k1_dn,6);
    CHECK(core_bus_tx(&c)==0xFF && core_bus_tx(&c)==0xFF && core_bus_tx(&c)==-1);
    SEND(0xE9,0xFF); SEND(0xE9,0xFF);
    CHECK(core_bus_tx(&c)==-1); /* Both host ACKs deduped -> only 2 ACKs on wire, not 3! */
    /* #12 & #13: 1200 baud (8.3 ms/byte) & 40 ms stall (flash or mid-frame pause) do not falsely drop frames under filter. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK);
    SEND(0x67,0x00,0x04,0xB0); run(2); core_baud_applied(&c);
    host_takes(UINT32_MAX); got_length=0;
    for(unsigned i=0;i<6;++i) { core_bus(&c,swc_k1_dn[i]); ms(9); }
    ms(25); host_takes(UINT32_MAX);
    CHECK(got_length==6 && c.bus_bad==0);
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX); got_length=0;
    feed(swc_k1_dn,3);
    c.now+=40; core_saved(&c,true); /* Simulate 40 ms flash stall */
    feed(swc_k1_dn+3,3); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==6 && c.bus_bad==0);
    /* Mid-frame 40 ms stall while core_tick runs normally must also survive under POLICY_BUS_CHECK. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX); got_length=0;
    feed(swc_k1_dn,3); ms(40); feed(swc_k1_dn+3,3); ms(8); host_takes(UINT32_MAX);
    CHECK(got_length==6 && c.bus_bad==0);

    /* Handoff #1/#2/#5/#6 extra checks: */
    /* #1: Fail-closed 01 00 06 report when wire is released and CAN rule says parked. */
    fresh(); SEND(1,0,0); SEND(1,0,0x43); /* Enable handbrake reporting */
    SEND(0xF5,6,0,CAN_PROF_2E,0x24,1,0x01,0x01,CAN_SIG_HANDBRAKE,0,0);
    quiet.handbrake=false; run(100); drain();
    feed(hb_rev,sizeof hb_rev); ticks(3100); drain();
    CHECK(SAID(1,0,6,0) && !SAID(1,0,6,1));
    /* #2: CAN reverse clears over an ignition cycle even without 5 s silence. */
    fresh();
    SEND(0xF5,6,0,CAN_PROF_2E,0x24,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    feed(hb_rev,sizeof hb_rev); run(10); CHECK(c.can_reverse);
    acc_lost(); run(100); quiet.acc=true; run(600);
    CHECK(!c.can_reverse);
    quiet=saved_q;
    /* #5: Stuck-key guard held for 15 s reports key exactly once (not 3 times). */
    fresh();
    SEND(0xF5,4,CAN_PROF_2E,0,0,CAN_FLAG_STUCK_KEY,0,50,0,0); /* 5.0 s stuck guard */
    SEND(0xF5,6,0,CAN_PROF_2E,0x20,0,0x00,0x01,CAN_SIG_SWC,2,1);
    drain();
    unsigned swc_events=0;
    for(int i=0;i<150;++i) {
        feed(swc_k1_dn,6); ticks(100); drain();
        if(SAID(0x34,2,1)) ++swc_events;
    }
    CHECK(swc_events==1 && c.can_swc_latched);
    /* #6: F5 08 auto-baud queries a quiet CAN-box after 150 ms and locks on valid reply. */
    fresh(); SEND(0xF5,8,1); run(2); core_baud_applied(&c);
    while(core_bus_tx(&c)>=0) {}
    run(160);
    uint8_t qbuf[8]; unsigned qn=0; int qb;
    while((qb=core_bus_tx(&c))>=0 && qn<sizeof qbuf) qbuf[qn++]=(uint8_t)qb;
    CHECK(qn==5 && qbuf[0]==0x2E && qbuf[1]==0x81);
    feed(swc_k1_dn,6); run(5);
    CHECK(c.bus_probe_state==2);

    /* Handoff #8: FD 16-bit checksum frames (len+2) under FD+filter and Auto+filter (with trailing 0x2E). */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,3);
    SEND(0xF5,4,CAN_PROF_FD,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_FD,0x24,0,0x01,0x01,CAN_SIG_REVERSE,0,0);
    host_takes(UINT32_MAX); got_length=0;
    /* s1 = 0x05 + 0x24 + 0x01 + 0x00 = 0x002A; s0 = 0xFD + 0x002A = 0x0127 */
    uint8_t fd16_s1[]={0xFD,0x05,0x24,0x01,0x00,0x00,0x2A};
    uint8_t fd16_s0[]={0xFD,0x05,0x24,0x01,0x00,0x01,0x27};
    uint8_t fd16_bad[]={0xFD,0x05,0x24,0x01,0x00,0x00,0x99};
    feed(fd16_s1,sizeof fd16_s1); feed(fd16_s0,sizeof fd16_s0); feed(fd16_bad,sizeof fd16_bad);
    ms(70); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof fd16_s1+sizeof fd16_s0 && c.bus_bad==1 && c.can_reverse);
    /* Auto + filter: 4x 7-byte FD 16-bit frames ending in 0x2E (28 B in -> 28 B out, no false 2E).
     * Include a payload where XOR(bytes 1..4) == 0x00 == hi checksum byte (05^17^12^00==0, sum=0x002E). */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF5,4,CAN_PROF_AUTO,0,0,0,0,0,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t fd16_2e[]={0xFD,0x05,0x29,0x00,0x00,0x00,0x2E};
    uint8_t fd16_xor0_2e[]={0xFD,0x05,0x17,0x12,0x00,0x00,0x2E};
    for(int i=0;i<2;++i) { feed(fd16_2e,sizeof fd16_2e); feed(fd16_xor0_2e,sizeof fd16_xor0_2e); }
    ms(70); host_takes(UINT32_MAX);
    CHECK(got_length==28 && c.bus_bad==0);
    /* Isolated 8-bit FD frame whose valid XOR checksum is 0x00 (<= max_hi) must still pass under filter. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF1,1,21,3);
    SEND(0xF5,4,CAN_PROF_FD,0,0,0,0,0,0,0);
    host_takes(UINT32_MAX); got_length=0;
    uint8_t fd8_xor0[]={0xFD,0x05,0x00,0x05,0x00,0x00};
    feed(fd8_xor0,sizeof fd8_xor0); ms(70); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof fd8_xor0 && c.bus_bad==0);

    /* Handoff Section 3: core_bus_reset counts raw unframed bytes discarded as well as framed bytes. */
    fresh(); host_takes(UINT32_MAX);
    const uint8_t raw4[]={0x11,0x22,0x33,0x44};
    feed(raw4,sizeof raw4);
    CHECK(c.bus_length==4 && c.bus_frame==0);
    core_bus_reset(&c);
    CHECK(c.bus_rx_dropped==1 && c.bus_rx_dropped_bytes==4);

    /* Core review fixes (#5, #6, #8, #9) & coverage (#20: macros, panel keys, key repeat, long press): */
    /* #5: Equal low_off == low_on is rejected. */
    fresh(); SEND(0xF1,1,0,70); CHECK(c.set.policy.low_off==0);
    SEND(0xF1,1,1,64); CHECK(c.set.policy.low_on==0);
    /* #8: Settings save is blocked during a < 0.5 s supply dip before core.low trips. */
    fresh(); SEND(1,0,0); run(2); drain(); SEND(0x0B,3,40);
    unsigned until_save=5000u-(c.now-c.second_at);
    run(until_save-1); CHECK(c.dirty && !c.out.save);
    quiet.supply=50; run(50); CHECK(!c.low && !c.out.save && c.dirty);
    quiet.supply=160; run(50); CHECK(!c.dirty); /* Saves once supply recovers. */
    quiet=saved_q;
    /* #9: Back-to-back IR commands queue instead of overwriting c.out.infrared. */
    fresh(); SEND(1,0,0); SEND(1,0,0x76); SEND(1,0,0x77);
    CHECK(c.out.infrared==0xFB02FF04u);
    c.out.infrared=0; ticks(1);
    CHECK(c.out.infrared==0xFB03FF04u);
    c.out.infrared=0; ticks(1); CHECK(c.out.infrared==0);
    /* #6 & #20: Macros (the former backlight macro does nothing, mute notifies with 01 00 00 02/03, remap, fan). */
    fresh(); SEND(1,0,0);
    SEND(0xF4,7,0,0,TRIGGER_SHORT,MACRO_VCOM,75);
    SEND(0xF4,7,1,1,TRIGGER_SHORT,MACRO_MUTE,0);
    SEND(0xF4,7,2,2,TRIGGER_SHORT,MACRO_REMAP,5);
    SEND(0xF4,7,3,3,TRIGGER_SHORT,MACRO_FAN,0);
    /* Learn steering keys 0..3 on channel 0 at distinct ADC levels (01 10 01 enters learn, 35 k learns). */
    SEND(1,0x10,1); run(50);
    for(uint8_t k=0;k<4;++k) { quiet.steering[0]=(uint8_t)(20+k*30); run(50); SEND(0x35,k); run(50); }
    quiet.steering[0]=0xFF; SEND(1,0x10,0); run(250);
    /* Trigger key 0: accepted as before, but it moved the panel's VCOM voltage and no longer does. */
    drain(); quiet.steering[0]=20; ticks(80); quiet.steering[0]=0xFF; ticks(80); drain();
    CHECK(c.set.macros[0].action==MACRO_VCOM && c.set.vcom==50 && !SAID(0x0B,4,75));
    /* Trigger key 1 (MACRO_MUTE -> user_muted + 01 00 00 02). */
    drain(); quiet.steering[0]=50; ticks(80); quiet.steering[0]=0xFF; ticks(80); drain();
    CHECK(c.user_muted && SAID(1,0,0,2));
    /* Trigger key 2 (MACRO_REMAP -> 34 05 01). */
    drain(); quiet.steering[0]=80; ticks(80); quiet.steering[0]=0xFF; ticks(80); drain();
    CHECK(SAID(0x34,5,1));
    /* Trigger key 3 (MACRO_FAN 0 -> fan PIN_LOW). */
    quiet.steering[0]=110; ticks(80); quiet.steering[0]=0xFF; ticks(80);
    CHECK(c.out.fan==PIN_LOW);
    /* #20: Steering key repeat (mode 1: repeats after 500 ms) and long press (mode 2: fires at 2000 ms). */
    fresh(); SEND(1,0,0); SEND(1,0x10,1); run(50);
    quiet.steering[0]=30; run(50); SEND(0x35,0); run(50);
    quiet.steering[0]=80; run(50); SEND(0x35,1); run(50);
    quiet.steering[0]=0xFF; SEND(1,0x10,0); run(250);
    c.set.mode[0]=1; c.set.mode[1]=2;
    drain(); quiet.steering[0]=30; ticks(80); drain(); CHECK(SAID(0x34,0,1));
    drain(); ticks(550); drain(); CHECK(SAID(0x34,0,2)); /* repeats while held */
    quiet.steering[0]=0xFF; run(100);
    drain(); quiet.steering[0]=80; ticks(2100); drain(); CHECK(SAID(0x34,1,2)); /* long press */
    quiet.steering[0]=0xFF; run(100);
    /* #20: Panel keys (learn 0xC1/0xC2 + press/release 0xC4). */
    fresh(); SEND(0xC1,1); SEND(0xC2,7);
    quiet.panel[0]=0x40; run(40); quiet.panel[0]=0xFF; run(40);
    SEND(0xC1,2); drain();
    quiet.panel[0]=0x40; ticks(40); drain(); CHECK(SAID(0xC4,7,1));
    quiet.panel[0]=0xFF; ticks(40); drain(); CHECK(SAID(0xC4,7,0));

    /* Stock opcodes 74 and E4 are ignored: nothing is sent and no pin moves. */
    fresh(); drain();
    SEND(0x74,1,0x0E,0x11); SEND(0x74,2,0,61); SEND(0x74,9,1,2); SEND(0x74,1,5);
    SEND(0xE4,0xCD,1,2,3); SEND(0xE4,0xCB,9); SEND(0xE4,0xD0,9);
    drain();
    CHECK(out_length==0);
    quiet=saved_q;

    /* CAN review fixes: FD 16-bit checksum, corrupted length byte recovery, EVT_BUS_DROP/BAD, F2 real hw baud. */
    /* 1. FD frame with 16-bit checksum arrives intact in one block (not split 1 byte short). */
    fresh(); host_takes(UINT32_MAX); got_length=blocks=0;
    const uint8_t fd16[]={0xFD,5,0x20,0x01,0x02,0x00,0x28}; /* sum16(5+0x20+1+2) = 0x0028 */
    feed(fd16,sizeof fd16); host_takes(UINT32_MAX);
    CHECK(blocks==1 && got_length==sizeof fd16 && !memcmp(got,fd16,sizeof fd16));
    SEND(0xF1,1,16,POLICY_BUS_CHECK); SEND(0xF5,4,CAN_PROF_FD,0,0,0,0,0,0,0);
    host_takes(UINT32_MAX); got_length=blocks=0;
    feed(fd16,sizeof fd16); host_takes(UINT32_MAX);
    CHECK(blocks==1 && got_length==sizeof fd16 && c.bus_bad==0);
    /* 2. Corrupted length byte (len=180) followed by valid 2E frames recovers immediately instead of stalling. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX); got_length=blocks=0;
    const uint8_t bad_len[]={0x2E,0x20,180,1,1,0x00};
    const uint8_t ok_2e[]={0x2E,0x20,2,1,1,0xDB};
    feed(bad_len,sizeof bad_len); feed(ok_2e,sizeof ok_2e); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof ok_2e && !memcmp(got,ok_2e,sizeof ok_2e) && c.bus_bad==1);
    fresh(); host_takes(UINT32_MAX); got_length=blocks=0;
    feed(bad_len,sizeof bad_len); feed(ok_2e,sizeof ok_2e); feed(ok_2e,sizeof ok_2e); host_takes(UINT32_MAX);
    CHECK(got_length==sizeof bad_len+2*sizeof ok_2e); /* Lossless and immediate without 47 ms stall. */
    /* 3. EVT_BUS_BAD and EVT_BUS_DROP logged in black-box event log. */
    fresh(); SEND(0xF1,1,16,POLICY_BUS_CHECK); host_takes(UINT32_MAX);
    const uint8_t bad_crc[]={0x2E,0x20,2,1,1,0x00};
    feed(bad_crc,sizeof bad_crc); run(10);
    CHECK(last_arg(EVT_BUS_BAD)==1);
    uint8_t big_e9[FRAME_MAX]; big_e9[0]=0xE9; for(unsigned i=1;i<sizeof big_e9;++i) big_e9[i]=(uint8_t)i;
    send(big_e9,sizeof big_e9); send(big_e9,sizeof big_e9); run(10);
    CHECK(last_arg(EVT_BUS_DROP)==(uint8_t)(0x80u|1u));
    /* 4. 0xF2 reports real hardware baud (health.bus_hw_baud) while a 0x67 baud change is waiting. */
    fresh(); c.health.bus_hw_baud=38400;
    SEND(0xE9,1,2); SEND(0x67,0,0xE1,0); /* 57600 queued while hw is still 38400 */
    { const uint8_t *fd=diag(); CHECK(((unsigned)fd[27]<<8|fd[28])*100u==38400u); }
    quiet=saved_q;
}

/* Night Panel is driven by a configured CAN state rule. The MCU only listens; the host's
 * existing panel-on command wakes it, and repeated ON frames do not darken it again. */
static void night_panel_rule(void) {
    Inputs saved_q=quiet;
    fresh();
    quiet.illumination=true; run(10);
    SEND(1,0,0); SEND(1,0,0xC7); run(10); drain();
    CHECK(c.ready && c.panel_on && c.out.panel==PIN_HIGH);
    SEND(0xF5,4,CAN_PROF_SLCAN,0,0,0,0,0,0,0);
    SEND(0xF5,6,0,CAN_PROF_SLCAN,0x51,4,0x03,0x03,CAN_SIG_NIGHT_PANEL,0,0);
    drain();
    CHECK(SAID(0xF5,6,0,0));
    uint8_t on[]="t4516000000006B00\r", off[]="t4516000000006800\r";
    feed(on,sizeof on-1); run(2);
    CHECK(c.can_night_panel && c.night_dark && c.out.panel==PIN_LOW && !(c.mute_reason&1));
    CHECK(core_bus_tx(&c)==-1);                 /* Listen only: no frame is transmitted. */
    /* A repeated ON frame does not toggle the screen back on. */
    feed(on,sizeof on-1); run(2);
    CHECK(c.night_dark && c.out.panel==PIN_LOW);
    /* Panel-on wakes the display and leaves the physical latch set. Repeated ON frames
     * after the wake must not darken it again. */
    drain(); SEND(1,0,0xC7); run(2);
    CHECK(!c.night_dark && c.out.panel==PIN_HIGH && c.can_night_panel);
    feed(on,sizeof on-1); run(2);
    CHECK(!c.night_dark && c.out.panel==PIN_HIGH && c.can_night_panel);
    /* OFF clears the latch; the next ON -> OFF cycle works again. */
    feed(off,sizeof off-1); run(2);
    CHECK(!c.can_night_panel && !c.night_dark && c.out.panel==PIN_HIGH);
    feed(on,sizeof on-1); run(2);
    CHECK(c.can_night_panel && c.night_dark && c.out.panel==PIN_LOW);
    /* Black-screen-off (01 00 06) is another host display wake, with the same latch rule. */
    drain(); SEND(1,0,0x06); run(2);
    CHECK(!c.night_dark && c.out.panel==PIN_HIGH && c.can_night_panel);
    feed(on,sizeof on-1); run(2);
    CHECK(!c.night_dark && c.out.panel==PIN_HIGH && c.can_night_panel);
    feed(off,sizeof off-1); run(2);
    feed(on,sizeof on-1); run(2);
    CHECK(c.can_night_panel && c.night_dark && c.out.panel==PIN_LOW);
    /* Reverse camera temporarily takes the panel, then Night Panel darkens it again. */
    quiet.reverse=true; run(30);
    CHECK(c.reverse && c.camera && c.night_dark && c.out.panel==PIN_HIGH);
    quiet.reverse=false; run(2000);
    CHECK(!c.reverse && !c.camera && c.night_dark && c.out.panel==PIN_LOW);
    feed(off,sizeof off-1); run(2);
    CHECK(!c.can_night_panel && !c.night_dark && c.out.panel==PIN_HIGH);
    /* Ignition loss clears the latch and the dark state. */
    feed(on,sizeof on-1); run(2); CHECK(c.night_dark && c.out.panel==PIN_LOW);
    quiet.acc=false; run(1500);
    CHECK(!c.can_night_panel && !c.night_dark);
    quiet.acc=true; run(2000);
    CHECK(c.power==PWR_RUN && c.out.panel==PIN_HIGH);
    /* Target 8 is outside the supported CAN signal targets. */
    fresh(); drain();
    SEND(0xF5,6,0,CAN_PROF_SLCAN,0x51,4,0x03,0x03,8,0,0);
    drain(); CHECK(SAID(0xF5,6,0,1));
    quiet=saved_q;
}

/* -- Intelligent Power Management (0xF6) comprehensive tests ---------- */
static void power_mgr_tests(void) {
    Inputs saved_q=quiet;
    /* 1. F6 00 capabilities, F6 01 stock read, F6 0B reset, malformed commands, excluded from heard_in. */
    fresh(); c.heard=0;
    SEND(0xF6,0); drain();
    CHECK(out_length>=15 && out[4]==0xF6 && out[5]==0 && out[6]==PWR_PROTO_VER && out[7]==PWR_POLICY_VER && out[8]==sizeof(PowerPolicy));
    CHECK(c.heard==0); /* F6 must not count as Android link proof */
    SEND(0xF6,1); drain();
    CHECK(out_length==5+2+sizeof(PowerPolicy) && out[4]==0xF6 && out[5]==1 && power_policy_is_stock(&c.set.power_cfg));
    SEND(0xF6,0,99); drain(); CHECK(SAID(0xF6,0xFF,0,F6_ERR_LEN));
    SEND(0xF6,0x99); drain(); CHECK(SAID(0xF6,0xFF,0x99,F6_ERR_RANGE));
    SEND(0xF6,8,99); drain(); CHECK(SAID(0xF6,0xFF,8,F6_ERR_RANGE));
    /* Direct calibration write via F6 02 is rejected; uncalibrated mV threshold returns F6_ERR_UNCAL. */
    SEND(0xF6,2,26,0x50); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_ARM));
    SEND(0xF6,2,22,0x28); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_UNCAL));
    SEND(0xF6,0x0A,3); drain(); CHECK(SAID(0xF6,0xFF,0x0A,F6_ERR_RANGE));

    /* 2. Two-step F6 0A calibration + moving interlock + fixed-point mV conversion. */
    SEND(0xF1,6,VEH_MOVING,50,0); drain();
    SEND(0xF6,0x0A,0); drain(); CHECK(SAID(0xF6,0xFF,0x0A,F6_ERR_MOVING));
    SEND(0xF1,6,0,0,0); drain();
    SEND(0xF6,0x0A,1,0x5A,0x00,0x00,0x00); drain(); CHECK(SAID(0xF6,0xFF,0x0A,F6_ERR_ARM));
    SEND(0xF6,0x0A,0); drain(); CHECK(SAID(0xF6,0x0A,2)); /* Armed */
    /* scale = 23040 (0x5A00 -> 90.0 mV/count), offset = 0 -> adc=140 gives 12600 mV. */
    SEND(0xF6,0x0A,1,0x5A,0x00,0x00,0x00); drain(); CHECK(SAID(0xF6,0x0A,0));
    CHECK(power_adc_to_mv(&c.set.power_cfg,140)==12600u);
    SEND(0xF6,9); drain(); CHECK(out_length==5+15 && out[4]==0xF6 && out[5]==9 && out[7]==1);
    /* Write valid F6 03 policy preserving calibration, reject out-of-range atomically. */
    {
        uint8_t wr[2+sizeof(PowerPolicy)]={0xF6,3};
        memcpy(wr+2,&c.set.power_cfg,sizeof(PowerPolicy));
        wr[2+22]=(uint8_t)(11500u&0xFF); wr[2+23]=(uint8_t)(11500u>>8);
        wr[2+24]=(uint8_t)(12200u&0xFF); wr[2+25]=(uint8_t)(12200u>>8);
        send(wr,sizeof wr); drain(); CHECK(SAID(0xF6,3,0));
        /* F6 09 reports scale, offset, shutdown and recovery in big-endian order. */
        SEND(0xF6,9); drain();
        const uint8_t expected[]={0x5A,0x00,0x00,0x00,0x2C,0xEC,0x2F,0xA8};
        CHECK(out_length==5+15 && !memcmp(out+8,expected,sizeof expected));
        wr[2+22]=(uint8_t)(13000u&0xFF); wr[2+23]=(uint8_t)(13000u>>8); /* shut >= rec -> invalid */
        send(wr,sizeof wr); drain(); CHECK(SAID(0xF6,0xFF,3,F6_ERR_RANGE));
    }

    /* 3. RAP (Retained Accessory Power): panel & audio stay live after ACC-off, door opens -> suspend,
     *    repeated door events do not extend timeout, ignition return cancels pending shutdown. */
    fresh(); quiet.acc=true; quiet.supply=140; run(2500);
    SEND(1,0,0); SEND(1,0xAA,0x60); SEND(1,0,0xC7); run(3500); drain();
    SEND(0xF6,8,PWR_PROF_BALANCED); drain(); CHECK(SAID(0xF6,8,PWR_PROF_BALANCED));
    CHECK(c.out.panel==PIN_HIGH && c.out.unmute==PIN_HIGH);
    acc_lost(); run(200);
    CHECK(c.power==PWR_RUN && c.pm.logical==IPM_RETAINED_ACCESSORY);
    CHECK(c.out.panel==PIN_HIGH && c.out.unmute==PIN_HIGH); /* Still operational during RAP! */
    /* Driver door opens via F1 06 -> accelerates suspend to ~200 ms (rap_door_grace_ds=2). */
    SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
    uint32_t lim1=c.off_limit;
    SEND(0xF1,6,0,0,0); SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
    CHECK(c.off_limit==lim1); /* Repeated door events never extend timeout */
    run(250); CHECK(c.power==PWR_ASK && c.pm.logical==IPM_SUSPEND_PENDING);
    /* Ignition returns during SUSPEND_PENDING -> cancels shutdown and wakes! */
    quiet.acc=true; run(50); CHECK(c.power==PWR_WAKE && c.pm.logical==IPM_WAKE);
    run(3000); CHECK(c.power==PWR_RUN && c.pm.logical==IPM_RUNNING);

    /* 4. RAP overridden by sustained undervoltage -> LOW_BATTERY_SHUTDOWN -> DEEP_SLEEP. */
    acc_lost(); run(200); CHECK(c.pm.logical==IPM_RETAINED_ACCESSORY);
    quiet.supply=40; run(4500); /* Exceeds BALANCED 4.0 s crank_max_ds -> low_batt_latched */
    CHECK(c.low && c.pm.low_batt_latched && c.pm.logical==IPM_LOW_BATTERY_SHUTDOWN);
    CHECK(c.power==PWR_ASK);
    /* Android accepts suspend -> goes directly to DEEP_SLEEP because low_batt_latched. */
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
    CHECK(c.power==PWR_DEEP);

    /* 5. ECONOMY profile: immediate deep shutdown after Android suspend + Android timeout fallback. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    SEND(1,0xAA,0x60); SEND(0xF6,8,PWR_PROF_ECONOMY); run(100);
    quiet.acc=false; run(62000); CHECK(c.power==PWR_ASK);
    /* Unresponsive Android -> bounded by ECONOMY 45 s suspend_timeout_s. */
    run(46000); CHECK(c.power==PWR_DEEP && c.pm.suspend_failed_cnt==1);

    /* 6. Crank-dip ride-through, crank statistics, repeated crank guard, noisy ADC & stuck-0 fault. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    SEND(1,0,0); SEND(1,0xAA,0x60); SEND(0xF6,8,PWR_PROF_BALANCED); run(200);
    quiet.supply=45; run(800); CHECK(c.pm.crank_active && c.pm.logical==IPM_CRANKING && !c.low);
    quiet.supply=140; run(100); CHECK(!c.pm.crank_active && c.pm.crank_count==1 && c.pm.crank_min_adc==45);
    /* Repeated crank attempts > crank_max_retries (5) within 60 s trips low_batt_latched. */
    for(int k=0;k<5;++k) { quiet.supply=45; run(100); if(k<4) { quiet.supply=140; run(100); } }
    CHECK(c.pm.low_batt_latched);
    /* ADC fault detection (stuck 0 for >= 50 ticks). */
    quiet=saved_q; quiet.acc=true; fresh(); run(2500); SEND(0xF6,8,PWR_PROF_BALANCED); quiet.supply=0; run(60);
    CHECK(c.pm.adc_fault && c.pm.adc_fault_cnt>=1);

    /* 7. Sleep-mode periodic ADC undervoltage & wake-loop protection on CAN wake storms. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    SEND(1,0xAA,0x60); SEND(0xF6,8,PWR_PROF_FAST_RESUME);
    SEND(0xF5,4,0,0,0,CAN_FLAG_WAKE_EXTI,0,0,0,0); drain();
    quiet.acc=false; run(601000); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
    CHECK(c.power==PWR_SLEEP && c.pm.logical==IPM_FAST_SLEEP && c.out.sleep_adc_s==10);
    /* Three low samples in a row force DEEP_SLEEP without waking Android. */
    quiet.supply=45; quiet.supply_sampled=true; run(3); quiet.supply_sampled=false; run(1);
    CHECK(c.power==PWR_DEEP && c.pm.last_shutdown_reason==SHUT_LOW_BATT);
    /* 8. F6 04/05/06/07/0C live telemetry & history + F6 0B reset to stock. */
    drain();
    SEND(0xF6,4); drain(); CHECK(out_length==5+18 && out[4]==0xF6 && out[5]==4);
    SEND(0xF6,5); drain(); CHECK(out_length==5+23 && out[4]==0xF6 && out[5]==5);
    CHECK(out[7]==c.in.supply && out[8]==c.pm.adc_filt && out[9]==c.pm.adc_min &&
          out[10]==c.pm.adc_max && out[11]==c.pm.crank_min_adc);
    SEND(0xF6,6); drain(); CHECK(out_length==5+69 && out[4]==0xF6 && out[5]==6);
    SEND(0xF6,7); drain(); CHECK(out_length>=5+4 && out[4]==0xF6 && out[5]==7);
    SEND(0xF6,0x0C); drain(); CHECK(out_length==5+27 && out[4]==0xF6 && out[5]==0x0C);
    SEND(0xF6,0x0B); drain(); CHECK(SAID(0xF6,0x0B,0) && power_policy_is_stock(&c.set.power_cfg));

    /* 9. Timer wraparound safety (c.now crossing 0xFFFFFFFF -> 0) + randomized fuzz soak. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    SEND(0xF6,8,PWR_PROF_BALANCED); c.now=0xFFFFFF80u;
    quiet.acc=false; run(300); CHECK(c.now<0x200u);
    quiet.acc=true; run(200); CHECK(c.power==PWR_RUN);
    uint32_t rng=0x12345678u;
    for(unsigned step=0;step<2000;++step) {
        rng=rng*1664525u+1013904223u;
        quiet.acc=(rng&1u)!=0;
        quiet.supply=(uint8_t)(40u+(rng>>8)%140u);
        quiet.bus_wake=(rng&4u)!=0;
        if((rng&31u)==0) { SEND(0xF1,6,(uint8_t)((rng>>16)&0x1Fu),0,0); }
        run(5); drain();
    }
    /* After ignition off and steady battery, must reach DEEP_SLEEP cleanly (no stuck host). */
    quiet.acc=false; quiet.bus_wake=false; quiet.supply=140;
    SEND(0xF6,8,PWR_PROF_ECONOMY);
    run(120000);
    CHECK(c.power==PWR_DEEP);

    /* 10. Firmware migration: loading a 372-byte (pre-IPM) flash record zeroes power_cfg to STOCK. */
    blank_flash();
    Settings old_s; settings_default(&old_s); old_s.audio.amp_rest_ds=12;
    CHECK(store_save(&old_s)==STORE_OK);
    CHECK(flash[4]==(uint8_t)offsetof(Settings,power_cfg));
    Settings loaded; CHECK(store_load(&loaded)==STORE_OK && power_policy_is_stock(&loaded.power_cfg) && loaded.audio.amp_rest_ds==12);

    /* 11. PWR_FLAG_RAP_CAN_ACC, F6 0A 02 clear, the moving interlock and the PWR_CONFIRM timeout. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    /* Calibration clear (F6 0A 02) and moving interlock on F6 0B when calibrated. */
    SEND(0xF6,0x0A,0); drain(); SEND(0xF6,0x0A,1,0x5A,0x00,0x00,0x00); drain(); CHECK(SAID(0xF6,0x0A,0));
    SEND(0xF1,6,VEH_MOVING,30,0); drain();
    SEND(0xF6,0x0B); drain(); CHECK(SAID(0xF6,0xFF,0x0B,F6_ERR_MOVING));
    SEND(0xF1,6,0,0,0); drain();
    SEND(0xF6,0x0A,0); drain(); SEND(0xF6,0x0A,2); drain(); CHECK(SAID(0xF6,0x0A,0) && !(c.set.power_cfg.cal_flags&PWR_CAL_VALID));
    /* PWR_FLAG_RAP_CAN_ACC prevents stacking MCU RAP delay on top of CAN-box RAP. */
    SEND(0xF6,8,PWR_PROF_BALANCED); drain();
    SEND(0xF6,2,2,(uint8_t)(c.set.power_cfg.flags|PWR_FLAG_RAP_CAN_ACC)); drain();
    CHECK(c.set.power_cfg.profile==PWR_PROF_CUSTOM && power_eff_rap_ms(&c)==1000u && !power_rap_keep_on(&c));
    /* PWR_CONFIRM timeout (Android sends 5F then stalls). */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    SEND(1,0xAA,0x60); SEND(0xF6,8,PWR_PROF_ECONOMY); run(100);
    quiet.acc=false; run(62000); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x5F); run(10); CHECK(c.power==PWR_CONFIRM);
    run(46000); CHECK(c.power==PWR_DEEP && c.pm.suspend_failed_cnt==1);
    quiet=saved_q;
}

/* Settings writes, thresholds and timers that once misbehaved together, each one a real defect. */
static void send_policy(uint8_t low_off, uint8_t low_on) {
    uint8_t f[2+sizeof(Policy)]={0xF1,4};
    Policy p=c.set.policy; p.low_off=low_off; p.low_on=low_on;
    memcpy(f+2,&p,sizeof p); send(f,sizeof f);
}
/* However wide the margin, a charged battery ends the low-supply state. */
static void wide_margin_recovers(void) {
    start(); SEND(0xF6,2,offsetof(PowerPolicy,low_hyst_adc),40); send_policy(100,110);
    CHECK(c.set.policy.low_off==100 && settings_valid(&c.set));
    CHECK(power_eff_low_on(&c)==SUPPLY_OK_MAX);
    quiet.supply=90; run(2000); CHECK(c.low);
    quiet.supply=136; run(60000); CHECK(!c.low);
    quiet.supply=0xFF;
}
/* Repeating a setting must not wear the flash. A new value must still be saved. */
static void same_settings_not_saved(void) {
    start(); run(5000);
    uint8_t whole[2+sizeof(PowerPolicy)]={0xF6,3};
    memcpy(whole+2,&c.set.power_cfg,sizeof(PowerPolicy)); c.dirty=false;
    send(whole,sizeof whole); CHECK(!c.dirty);
    SEND(0xF6,8,0); CHECK(!c.dirty);
    SEND(0xF6,0x0B); CHECK(!c.dirty);
    SEND(0xF5,7); CHECK(!c.dirty);
    SEND(0xF4,1); CHECK(!c.dirty);
    SEND(0xF4,7,0,0,0,0,0); CHECK(!c.dirty);
    SEND(0xF5,5,0,0,0,0,0); CHECK(!c.dirty);
    SEND(0xF4,7,0,1,1,1,1); CHECK(c.dirty); c.dirty=false;
    SEND(0xF6,8,PWR_PROF_BALANCED); CHECK(c.dirty);
}
/* A save starts only above the threshold in force, which calibration can raise. */
static void save_needs_supply(void) {
    start();
    c.set.power_cfg=(PowerPolicy){.version=1,.profile=PWR_PROF_CUSTOM,.cal_scale_hi=0x5A,.cal_flags=1,
        .low_shut_mv_lo=(uint8_t)9100,.low_shut_mv_hi=9100>>8,.low_rec_mv_lo=(uint8_t)9900,.low_rec_mv_hi=9900>>8,.crank_max_ds=150};
    power_refresh(&c);
    CHECK(settings_valid(&c.set) && power_eff_low_off(&c)>SUPPLY_LOW);
    run(3000);
    quiet.supply=(uint8_t)(power_eff_low_off(&c)-5); c.dirty=true; c.dirty_at=c.now-2000;
    bool asked=false; for(unsigned i=0;i<10000;++i) { tick(); asked|=c.out.save; }
    CHECK(!asked && !core_can_save(&c));
    quiet.supply=0xFF; for(unsigned i=0;i<10000;++i) { tick(); asked|=c.out.save; }
    CHECK(asked);
}
static const uint8_t adapter_frame[]={0x2E,0x20,2,0,0,0xDD};
/* Silence while parked is not a lost adapter: the full limit counts from the wake-up. */
static void adapter_lost_after_wake(void) {
    start(); c.set.can_cfg.silent_s=5; c.set.can_cfg.flags=CAN_FLAG_LIVENESS_REINIT;
    feed(adapter_frame,sizeof adapter_frame); run(10); SEND(1,0,0); run(100);
    quiet.acc=false; run(100000); CHECK(c.power!=PWR_RUN);
    while(core_bus_tx(&c)>=0) {}
    quiet.acc=true; unsigned awake=0;
    for(unsigned i=0;i<20000 && !c.bus_lost;++i) { run(1); awake+=c.power==PWR_RUN; }
    CHECK(c.bus_lost && awake>=5000 && awake<5100);
}
/* Clearing the counters during a baud search must not stall it. */
static void clear_during_baud_search(void) {
    start(); for(unsigned i=0;i<500;++i) feed(adapter_frame,sizeof adapter_frame);
    SEND(0xF5,8,1); core_baud_applied(&c); SEND(0xF4,3); run(5);
    CHECK(c.bus_probe_state==1);
    feed(adapter_frame,sizeof adapter_frame); run(5); CHECK(c.bus_probe_state==2);
}
/* One door that stays open is one event, however often the adapter repeats it. */
static void door_counts_once(void) {
    static const uint8_t open[]={0x2E,0x20,2,1,0,0xDC};
    start(); SEND(1,0,0);
    c.set.can_cfg.rules[0]=(CanRule){0,0x20,0,1,1,CAN_SIG_DOOR_DRIVER,0,0}; c.bus_has_rules=true;
    c.off_limit=600000; quiet.acc=false; run(1000); c.off_limit=600000;
    for(unsigned i=0;i<20;++i) { feed(open,sizeof open); run(100); }
    CHECK(c.pm.door_events==1);
    feed(adapter_frame,sizeof adapter_frame); run(100); feed(open,sizeof open); run(100);
    CHECK(c.pm.door_events==2);
    quiet.acc=true;
}
/* An expired wake lock stays expired when the millisecond clock passes half its range. */
static void wake_lock_expires_for_good(void) {
    start(); c.set.power_cfg.version=1; c.set.power_cfg.flags=0;
    c.pm.wake_lock_until=(c.now+60000)|1u; c.power=PWR_DEEP; quiet.acc=false;
    run(1000); CHECK(c.pm.wake_lock_until && c.pm.logical==IPM_FAULT_RECOVERY);
    run(70000); CHECK(!c.pm.wake_lock_until);
    c.now+=0x80000000u; run(5); CHECK(!c.pm.wake_lock_until && c.pm.logical==IPM_DEEP_SLEEP);
    quiet.acc=true;
}
/* A real frame behind a damaged length byte arrives as soon as it is complete, whether its
 * bytes come one at a time or all together, and for every filler that looks like a frame start. */
static void frame_behind_bad_length(void) {
    static const uint8_t fillers[][2]={{0,0},{0x2E,0x2E},{0x55,0xAA},{0x5A,0xA5},{0xFD,0xFD}};
    for(unsigned f=0;f<sizeof fillers/sizeof *fillers;++f) for(unsigned n=8;n<200;n+=19) for(unsigned checks=0;checks<2;++checks) {
        start(); c.set.policy.flags=checks ? POLICY_BUS_CHECK : 0; drain();
        uint8_t noise[200]={0x2E,0x20,250};
        for(unsigned i=3;i<n;++i) noise[i]=fillers[f][i&1];
        feed(noise,n); uint32_t before=c.bus_valid_frames;
        for(unsigned i=0;i<2;++i) feed(adapter_frame,sizeof adapter_frame);
        CHECK(c.bus_valid_frames>before);
    }
}
/* The reply to F5 00 ends in a reserved byte, which is always 0. */
static void can_status_reserved(void) {
    start(); SEND(0xF5,0); drain();
    CHECK(out_length==5+56 && out[4]==0xF5 && out[5]==0 && out[out_length-2]==0);
}
static void regressions(void) {
    wide_margin_recovers(); same_settings_not_saved(); save_needs_supply(); adapter_lost_after_wake();
    clear_during_baud_search(); door_counts_once(); wake_lock_expires_for_good(); frame_behind_bad_length(); can_status_reserved();
}

/* -- State across sleep, calibrated limits and coupled settings -------- */
static void set_limits(uint16_t shut, uint16_t rec) {
    uint8_t w[2+sizeof(PowerPolicy)]={0xF6,3};
    memcpy(w+2,&c.set.power_cfg,sizeof(PowerPolicy));
    w[2+offsetof(PowerPolicy,low_shut_mv_lo)]=(uint8_t)shut; w[2+offsetof(PowerPolicy,low_shut_mv_hi)]=(uint8_t)(shut>>8);
    w[2+offsetof(PowerPolicy,low_rec_mv_lo)]=(uint8_t)rec; w[2+offsetof(PowerPolicy,low_rec_mv_hi)]=(uint8_t)(rec>>8);
    drain(); send(w,sizeof w); drain();
}
static unsigned apart_mv(unsigned a, unsigned b) { return a>b ? a-b : b-a; }
static void calibrated_limits(void) {
    Inputs saved_q=quiet;
    /* A stored limit is the one in force, within one step of the converter, or it is refused. */
    static const struct { uint16_t scale; int16_t offset; } cal[]={{22588,0},{23040,-300},{20000,800},{30000,0},{10000,0},{65535,5000}};
    for(unsigned k=0;k<sizeof cal/sizeof *cal;++k) {
        fresh(); unsigned taken=0;
        SEND(0xF6,0x0A,0); SEND(0xF6,0x0A,1,(uint8_t)(cal[k].scale>>8),(uint8_t)cal[k].scale,(uint8_t)((uint16_t)cal[k].offset>>8),(uint8_t)cal[k].offset);
        drain(); CHECK(SAID(0xF6,0x0A,0));
        for(unsigned mv=9000;mv<=13000;mv+=100) {
            set_limits((uint16_t)mv,(uint16_t)(mv+700));
            CHECK(settings_valid(&c.set));
            if(!SAID(0xF6,3,0)) { CHECK(SAID(0xF6,0xFF,3,F6_ERR_RANGE)); continue; }
            ++taken;
            unsigned step=cal[k].scale/256u+1u;
            CHECK(apart_mv(power_adc_to_mv(&c.set.power_cfg,power_eff_low_off(&c)),mv)<=step);
            CHECK(apart_mv(power_adc_to_mv(&c.set.power_cfg,power_eff_low_on(&c)),mv+700)<=step);
            CHECK(power_eff_low_on(&c)>power_eff_low_off(&c));
        }
        CHECK(cal[k].scale==10000 || cal[k].scale==65535 ? taken<41 : taken==41);
    }
    /* The steps of a profile's hysteresis are for the uncalibrated limits and do not move the calibrated ones. */
    quiet.supply=150; fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); SEND(0xF6,0x0A,0); SEND(0xF6,0x0A,1,0x58,0x3C,0,0);
    set_limits(13000,13500); CHECK(SAID(0xF6,3,0));
    CHECK(power_eff_low_off(&c)==147 && power_eff_low_on(&c)==153);
    /* 11.5 V is low at 11.4 V and not at 11.7 V, and 12.4 V ends it. */
    set_limits(11500,12200); CHECK(SAID(0xF6,3,0)); run(500); CHECK(!c.low);
    quiet.supply=133; run(6000); CHECK(!c.low);
    quiet.supply=129; run(3500); CHECK(!c.low); run(1000); CHECK(c.low);
    quiet.supply=133; run(5000); CHECK(c.low);
    quiet.supply=141; run(5000); CHECK(!c.low);
    /* A new calibration that cannot hold the stored limits is refused, and the old one stays. */
    SEND(0xF6,0x0A,0); drain(); SEND(0xF6,0x0A,1,0x27,0x10,0,0); drain();
    CHECK(SAID(0xF6,0xFF,0x0A,F6_ERR_RANGE) && power_eff_low_off(&c)==130);
    /* Back to stock the usual limits hold again. */
    SEND(0xF6,0x0B); CHECK(power_eff_low_off(&c)==64 && power_eff_low_on(&c)==70);
    quiet=saved_q;
}
static uint8_t *newest_page(void) {
    uint8_t *best=0; uint32_t high=0;
    for(unsigned p=0;p<STORE_PAGES;++p) {
        uint32_t magic, seq; memcpy(&magic,flash+p*STORE_PAGE,4); memcpy(&seq,flash+p*STORE_PAGE+8,4);
        if(magic==0x31535946u && (!best || (int32_t)(seq-high)>0)) { best=flash+p*STORE_PAGE; high=seq; }
    }
    return best;
}
/* Changes one stored byte and keeps the record's check right, as a build with other rules would have written it. */
static void restamp(unsigned at, uint8_t value) {
    uint8_t *p=newest_page(); uint32_t head, crc=UINT32_MAX;
    memcpy(&head,p+4,4); unsigned size=head&0xFFFFu;
    p[12+at]=value;
    for(unsigned i=4;i<12+size;++i) { crc^=p[i]; for(int k=0;k<8;++k) crc=crc>>1^(crc&1 ? 0xEDB88320u : 0); }
    crc=~crc; memcpy(p+12+size,&crc,4);
    store_invalidate();
}
static void coupled_settings(void) {
    Inputs saved_q=quiet;
    enum { HYST=offsetof(PowerPolicy,low_hyst_adc) };
    /* Each writer checks the policy against the power policy, whichever comes last. */
    for(unsigned whole=0;whole<2;++whole) {
        quiet.supply=140; fresh();
        SEND(0xF6,2,HYST,40); drain(); CHECK(SAID(0xF6,2,HYST,40));
        SEND(0xF1,1,1,115); drain(); CHECK(SAID(0xF1,1,1,115));
        for(unsigned lo=98;lo<=105;++lo) {
            drain();
            if(whole) {
                uint8_t w[2+sizeof(Policy)]={0xF1,4}; memcpy(w+2,&c.set.policy,sizeof(Policy)); w[2]=(uint8_t)lo;
                send(w,sizeof w); drain(); CHECK(lo<=100 ? SAID(0xF1,4,0) : SAID(0xF1,0xFF,4,0xFF));
            } else { SEND(0xF1,1,0,(uint8_t)lo); drain(); CHECK(lo<=100 ? SAID(0xF1,1,0,(uint8_t)lo) : SAID(0xF1,0xFF,1,0)); }
            CHECK(settings_valid(&c.set)); CHECK(c.set.policy.low_off==(lo<=100 ? lo : 100));
        }
    }
    fresh(); SEND(0xF1,1,1,115); SEND(0xF1,1,0,105);
    SEND(0xF6,2,HYST,36); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_RANGE) && settings_valid(&c.set));
    SEND(0xF6,2,HYST,35); drain(); CHECK(SAID(0xF6,2,HYST,35) && settings_valid(&c.set));
    /* A stored record with one bad part loses that part only. */
    Settings a, back; settings_default(&a);
    a.steering[0][0]=42; a.policy.fade_ms_10=7; a.policy.low_off=100; a.policy.low_on=110; a.macros[0]=(Macro){1,TRIGGER_SHORT,MACRO_MUTE,0};
    a.can_cfg.silent_s=9; a.audio.amp_rest_ds=12; power_policy_profile(&a.power_cfg,PWR_PROF_BALANCED);
    a.power_cfg.low_hyst_adc=40;
    CHECK(settings_valid(&a));
    const struct { unsigned at; uint8_t value; } bad[]={
        {offsetof(Settings,policy),105}, {offsetof(Settings,power_cfg)+1,99}, {offsetof(Settings,policy)+21,99},
        {offsetof(Settings,macros)+2,99}, {offsetof(Settings,can_cfg),99}, {offsetof(Settings,audio)+offsetof(AudioOptions,flags),0xFF}};
    for(unsigned k=0;k<sizeof bad/sizeof *bad;++k) {
        blank_flash(); CHECK(store_save(&a)==STORE_OK);
        restamp(bad[k].at,bad[k].value);
        CHECK(store_load(&back)==STORE_OK && settings_valid(&back) && back.steering[0][0]==42);
        CHECK((back.policy.fade_ms_10==7)==(k!=2)); CHECK((back.macros[0].action==MACRO_MUTE)==(k!=3));
        CHECK((back.can_cfg.silent_s==9)==(k!=4)); CHECK((back.audio.amp_rest_ds==12)==(k!=5));
        CHECK((back.power_cfg.profile==PWR_PROF_BALANCED)==(k!=1));
        if(!k) CHECK(back.policy.low_off==105 && !back.power_cfg.low_hyst_adc);
    }
    /* Two bad parts at once: the learned keys still survive. */
    blank_flash(); CHECK(store_save(&a)==STORE_OK);
    restamp(bad[2].at,99); restamp(bad[4].at,99);
    CHECK(store_load(&back)==STORE_OK && settings_valid(&back) && back.steering[0][0]==42);
    /* An earlier build stored limits that it did not apply. They go, the calibration stays. */
    power_policy_profile(&a.power_cfg,PWR_PROF_BALANCED); a.power_cfg.cal_scale_lo=0x10; a.power_cfg.cal_scale_hi=0x27; a.power_cfg.cal_flags=PWR_CAL_VALID;
    blank_flash(); CHECK(store_save(&a)==STORE_OK);
    enum { MV=offsetof(Settings,power_cfg)+offsetof(PowerPolicy,low_shut_mv_lo) };
    restamp(MV,11500&0xFF); restamp(MV+1,11500>>8); restamp(MV+2,12200&0xFF); restamp(MV+3,12200>>8);
    CHECK(store_load(&back)==STORE_OK && settings_valid(&back) && back.power_cfg.profile==PWR_PROF_BALANCED);
    CHECK(back.power_cfg.cal_flags==PWR_CAL_VALID && back.power_cfg.cal_scale_hi==0x27 && !back.power_cfg.low_shut_mv_hi && !back.power_cfg.low_rec_mv_hi);
    quiet=saved_q;
}
/* Ignition off, and a host that agrees to suspend. Feeds a CAN frame every `every` ms from `phase` on. */
static bool falls_asleep(unsigned every, unsigned phase) {
    static const uint8_t f[]={0x2E,0x20,2,1,0,0xDC};
    int state=-1; quiet.acc=false;
    for(unsigned t=0;t<400000;++t) {
        if(c.power==PWR_SLEEP || c.power==PWR_DEEP) return true;
        if((int)c.power!=state) {
            state=(int)c.power;
            if(c.power==PWR_ASK) SEND(1,0xAA,0x5F); else if(c.power==PWR_CONFIRM) SEND(1,0xAA,0x61); else if(c.power==PWR_SETTLE) SEND(1,0xAA,0x62);
        }
        if(every && t%every==phase) feed(f,sizeof f);
        if(!c.out.sleep) while(core_bus_tx(&c)>=0) {}
        run(1);
    }
    return false;
}
static void sleep_and_wake_state(void) {
    static const uint8_t f[]={0x2E,0x20,2,1,0,0xDC};
    Inputs saved_q=quiet; quiet.supply=140;
    /* July L7870 NOR. With PA3 high the host never arms. Leave the host
     * supplied until the stock deep deadline, then wait for ignition. */
    if(!PLATFORM_L6315) {
        fresh(); quiet.light=255; quiet.host_armed=false;
        CHECK(falls_asleep(0,0) && c.power==PWR_SLEEP);
        CHECK(c.out.host_power==PIN_LOW && c.out.supply==PIN_HIGH);
        run(117299);
        CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_HIGH);
        tick();
        CHECK(c.power==PWR_DEEP && c.out.supply==PIN_LOW && c.out.power_key==PIN_LOW);
        quiet.host_wake=true; run(500); quiet.host_wake=false;
        CHECK(c.power==PWR_DEEP && c.out.host_power==PIN_LOW);
        quiet.acc=true;
        for(unsigned n=0;n<40 && c.power!=PWR_WAKE;++n) tick();
        CHECK(c.power==PWR_WAKE && c.out.power_key==PIN_HIGH && !c.ready);
        run(199);
        CHECK(c.out.supply==PIN_LOW && c.out.host_power==PIN_LOW);
        tick();
        CHECK(c.out.host_power==PIN_HIGH && c.out.supply==PIN_LOW);
        tick(); CHECK(c.out.supply==PIN_LOW);
        tick(); CHECK(c.out.supply==PIN_HIGH);
        for(unsigned n=0;n<198;++n) { tick(); CHECK(c.out.power_key==PIN_HIGH); }
        CHECK(c.power==PWR_RUN && !c.ready);

        /* After the parking cap PB14 is off even though we are still in
         * PWR_SLEEP. A stale PA10 sample cannot be a powered host. */
        fresh(); CHECK(falls_asleep(0,0));
        c.parked_min=4320;
        quiet.host_wake=true; run(500); /* Include the 350 ms suspend settling window. */ quiet.host_wake=false;
        CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_LOW && !c.pm.host_wakes);
        quiet.acc=true;
        for(unsigned n=0;n<40 && c.power!=PWR_WAKE;++n) tick();
        CHECK(c.power==PWR_WAKE && c.pm.last_wake_reason==WAKE_IGNITION);
        run(202);
        CHECK(c.out.supply==PIN_HIGH && c.out.host_power==PIN_HIGH);
        quiet=saved_q; quiet.supply=140;
    }
    /* 1. No byte may be left for the adapter port while it is off, whenever the last frame arrives. */
    for(unsigned immediate=0;immediate<2;++immediate) for(unsigned phase=0;phase<130;phase+=10) {
        fresh(); SEND(0xF1,1,3,1); SEND(0xF5,4,0,0,immediate ? 1 : 100,0,0,0,0,0);
        CHECK(falls_asleep(130,phase)); run(1); while(core_bus_tx(&c)>=0) {}
        run(2000); CHECK(c.bus_head==c.bus_tail && !c.bus_ack_due);
        /* Awake again the fallback works as before. */
        quiet.acc=true; run(4000); CHECK(c.power==PWR_RUN); while(core_bus_tx(&c)>=0) {}
        feed(f,sizeof f); run(immediate ? 1 : 101); CHECK(core_bus_tx(&c)==0xFF && core_bus_tx(&c)<0);
    }
    /* 2. A door opened before sleep must not shorten the time after a wake by the vehicle bus. */
    for(unsigned door=0;door<2;++door) {
        fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); SEND(0xF5,4,0,0,0,CAN_FLAG_WAKE_EXTI,0,0,0,0);
        quiet.acc=false; run(3000); if(door) SEND(0xF1,6,VEH_DOOR_DRIVER,0,0);
        CHECK(falls_asleep(0,0)); run(6000);
        quiet.bus_wake=true; run(1); quiet.bus_wake=false; CHECK(c.power==PWR_WAKE);
        run(3000); CHECK(c.power==PWR_RUN && !c.acc);
        run(25000); CHECK(c.power==PWR_RUN); run(3000); CHECK(c.power==PWR_ASK);
        quiet.acc=true;
    }
    /* A door that opens after such a wake counts again. */
    fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); SEND(0xF5,4,0,0,0,CAN_FLAG_WAKE_EXTI,0,0,0,0);
    quiet.acc=false; run(3000); SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); CHECK(falls_asleep(0,0)); run(6000);
    quiet.bus_wake=true; run(1); quiet.bus_wake=false; run(5000); CHECK(c.power==PWR_RUN);
    SEND(0xF1,6,0,0,0); SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); run(300); CHECK(c.power==PWR_ASK);
    /* 3. The silence that counts starts with the ignition, not before sleep, and any byte ends it. */
    for(unsigned raw=0;raw<2;++raw) {
        quiet.acc=true; fresh(); SEND(0xF5,4,raw ? CAN_PROF_RAW : 0,0,0,CAN_FLAG_LIVENESS_REINIT,10,0,0,0);
        feed(f,sizeof f); run(20); CHECK(falls_asleep(0,0)); run(30000);
        quiet.acc=true; for(unsigned t=0;t<5000 && c.power!=PWR_RUN;++t) run(1);
        CHECK(c.power==PWR_RUN); SEND(1,0xAA,0x60); run(9900); CHECK(!c.bus_lost && core_bus_tx(&c)<0);
        run(200); CHECK(c.bus_lost && core_bus_tx(&c)==0x2E); while(core_bus_tx(&c)>=0) {}
        feed(f,sizeof f); run(20); CHECK(!c.bus_lost);
        run(9900); CHECK(!c.bus_lost); run(200); CHECK(c.bus_lost);
    }
    /* The same when the ignition returns before the host is asked to sleep. */
    fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); SEND(0xF5,4,0,0,0,0,10,0,0,0); feed(f,sizeof f);
    quiet.acc=false; run(20000); quiet.acc=true; run(5000); CHECK(c.power==PWR_RUN && !c.bus_lost); run(6000); CHECK(c.bus_lost);
    quiet=saved_q;
}

/* -- Power: whole drives and parkings ---------------------------------- */
#define POLICY_AT(field) offsetof(PowerPolicy,field)
static uint32_t sampled_at, host_on_ms, bus_every;
static bool converter_dead, host_mute;
/* Time passes with a host that answers, a board that samples when asked, and a chattering vehicle bus. */
static void live(uint32_t ms) {
    static int was=-1;
    static bool due;
    for(;ms;--ms) {
        quiet.supply_sampled=quiet.supply_failed=false;
        if(c.power==PWR_SLEEP && c.out.sleep_adc_s && c.now-sampled_at>=c.out.sleep_adc_s*1000u) {
            sampled_at=c.now; quiet.supply_sampled=!converter_dead; quiet.supply_failed=converter_dead;
        }
        quiet.bus_wake=bus_every && c.out.sleep && !(c.now%bus_every);
        run(1); host_on_ms+=c.out.host_power==PIN_HIGH;
        if((int)c.power!=was) { was=(int)c.power; due=true; }
        else if(due) {
            due=false;
            if(!host_mute) switch(c.power) {
            case PWR_RUN: SEND(1,0,0); SEND(1,0xAA,0x60); SEND(1,0,0xC7); break;
            case PWR_ASK: SEND(1,0xAA,0x5F); break;
            case PWR_CONFIRM: SEND(1,0xAA,0x61); break;
            case PWR_SETTLE: SEND(1,0xAA,0x62); break;
            default: break;
            }
        }
        if(!c.out.sleep) while(core_bus_tx(&c)>=0) {}
        if(c.tx_head!=c.tx_tail) drain();
    }
    quiet.supply_sampled=quiet.supply_failed=quiet.bus_wake=false;
}
static bool until(Power power, uint32_t limit) { for(;limit && c.power!=power;--limit) live(1); return c.power==power; }
static uint32_t park_ms(Power power, uint32_t limit) { uint32_t from=c.now; return until(power,limit) ? c.now-from : UINT32_MAX; }
static void set(unsigned at, uint8_t value) { SEND(0xF6,2,(uint8_t)at,value); drain(); CHECK(SAID(0xF6,2,(uint8_t)at,value)); }
static void drive(uint8_t profile) {
    quiet.acc=true; quiet.supply=140; quiet.bus_wake=false; bus_every=0; converter_dead=host_mute=false;
    fresh(); sampled_at=0; live(9000);
    SEND(0xF6,8,profile); drain(); CHECK(SAID(0xF6,8,profile));
    SEND(0xF5,4,0,0,0,CAN_FLAG_WAKE_EXTI,0,0,0,0); live(200000);
    CHECK(c.power==PWR_RUN && c.acc && c.out.unmute==PIN_HIGH);
}
static void burst(void) { quiet.bus_wake=true; run(1); quiet.bus_wake=false; }
static uint32_t timer(unsigned at) {
    drain(); SEND(0xF6,12); drain();
    return (uint32_t)out[5+at]<<24|(uint32_t)out[6+at]<<16|(uint32_t)out[7+at]<<8|out[8+at];
}
static void battery_protection(void) {
    /* 1. A bus that never rests: the guard ends the wakes, whatever the profile, and the ignition still works. */
    for(uint8_t profile=PWR_PROF_ECONOMY;profile<=PWR_PROF_FAST_RESUME;++profile) for(unsigned slow=0;slow<2;++slow) {
        drive(profile); quiet.acc=false; CHECK(until(PWR_SLEEP,700000) || c.power==PWR_DEEP);
        host_on_ms=0; bus_every=slow ? 97000 : 1000;
        live(3*3600000u);
        printf("  parked 3 h, profile %u, bus every %u s: %u wakes, host on %.1f%%\n",profile,bus_every/1000,c.pm.park_wakes,host_on_ms/108000.0);
        CHECK(host_on_ms<(slow ? 3*3600000u/5 : 3*3600000u/20) && c.pm.wake_loop_trips);
        bus_every=0; quiet.acc=true; CHECK(until(PWR_RUN,4000) && c.pm.last_wake_reason==WAKE_IGNITION);
        live(100); CHECK(!c.pm.wake_lock_until && !c.pm.park_wakes);
    }
    /* 2. A wake by the bus is short, dark and silent. The ignition makes a normal run of it. */
    drive(PWR_PROF_FAST_RESUME); quiet.acc=false; CHECK(until(PWR_SLEEP,700000)); live(5000);
    burst(); CHECK(until(PWR_RUN,4000) && c.pm.last_wake_reason==WAKE_CAN_VALID);
    for(unsigned i=0;i<290;++i) { live(100); CHECK(c.out.panel==PIN_LOW && c.out.unmute==PIN_LOW && c.power==PWR_RUN); }
    live(1500); CHECK(c.power>PWR_RUN);
    CHECK(until(PWR_SLEEP,20000)); burst(); CHECK(until(PWR_RUN,4000)); quiet.acc=true; live(9000);
    CHECK(c.out.panel==PIN_HIGH); quiet.acc=false; live(500000); CHECK(c.power==PWR_RUN && c.out.panel==PIN_HIGH);
    /* 3. A flat battery ends sleep: three samples in a row, the second and third a second apart. */
    drive(PWR_PROF_BALANCED); CHECK(c.pm.lim.low_off==64 && c.pm.lim.sleep_low==127);
    quiet.acc=false; CHECK(until(PWR_SLEEP,400000)); live(16000);
    quiet.supply=113; uint32_t took=park_ms(PWR_DEEP,60000); CHECK(took<=17100 && c.pm.last_shutdown_reason==SHUT_LOW_BATT);
    burst(); live(100); CHECK(c.power==PWR_DEEP);                       /* The bus may not wake it now. */
    quiet.acc=true; CHECK(until(PWR_RUN,4000)); live(1000); CHECK(!c.pm.low_batt_latched);
    /* One low sample, or two, are not enough, however long the time between samples. */
    drive(PWR_PROF_BALANCED); set(POLICY_AT(sleep_adc_s),255); quiet.acc=false; CHECK(until(PWR_SLEEP,400000));
    for(unsigned n=1;n<3;++n) {
        quiet.supply=60;
        for(unsigned t=0;t<255000 && c.out.sleep_adc_s!=1;++t) live(1);
        CHECK(c.power==PWR_SLEEP && c.out.sleep_adc_s==1 && c.pm.sleep_bad==1);
        if(n==2) { live(1000); CHECK(c.power==PWR_SLEEP && c.pm.sleep_bad==2); }
        quiet.supply=140; live(1100); CHECK(c.power==PWR_SLEEP && !c.pm.sleep_bad && c.out.sleep_adc_s==255 && !c.low);
        live(256000); CHECK(c.power==PWR_SLEEP && !c.low);
    }
    /* A converter that fails is not a full battery. */
    drive(PWR_PROF_BALANCED); quiet.acc=false; CHECK(until(PWR_SLEEP,400000)); converter_dead=true;
    CHECK(park_ms(PWR_DEEP,60000)<=17100 && c.pm.last_shutdown_reason==SHUT_FAULT && c.pm.adc_fault_cnt==3 && !c.pm.low_batt_latched);
    converter_dead=false;
    /* The original neither samples nor ages an old reading asleep. */
    drive(PWR_PROF_STOCK); quiet.acc=false; CHECK(until(PWR_SUSPEND,60000)); live(5000); quiet.supply=60; CHECK(until(PWR_SLEEP,60000));
    live(60000); CHECK(!c.out.sleep_adc_s && !c.low && c.power==PWR_SLEEP);
    quiet.supply=140;
    /* 4. A vehicle that holds the ignition line itself gets no second delay. */
    drive(PWR_PROF_FAST_RESUME); set(POLICY_AT(flags),c.set.power_cfg.flags|PWR_FLAG_RAP_CAN_ACC);
    quiet.acc=false; took=park_ms(PWR_ASK,700000); CHECK(took>=1000 && took<=2000);
    CHECK(until(PWR_SLEEP,60000)); live(1000); burst(); CHECK(until(PWR_RUN,4000)); took=park_ms(PWR_ASK,60000); CHECK(took>=29000 && took<=31000);
    /* 5. Voltages in force come from the settings once, and with a calibration sleep has its own too. */
    drive(PWR_PROF_BALANCED); SEND(0xF6,10,0); SEND(0xF6,10,1,0x58,0x3C,0,0); set_limits(9500,10500);
    CHECK(SAID(0xF6,3,0) && c.pm.lim.low_off==108 && c.pm.lim.sleep_low==127);
    set(POLICY_AT(low_sleep_adc),115); CHECK(c.pm.lim.sleep_low==115);
    quiet.supply=100; run(30); CHECK(!core_can_save(&c)); quiet.supply=140; run(30); CHECK(core_can_save(&c));
    /* 6. Sleep cutoff is not the running cutoff: a ~11 V dip while awake does not enter low
     *    or deep sleep; the same reading asleep ends sleep after three low samples. */
    drive(PWR_PROF_BALANCED); CHECK(c.pm.lim.low_off==64 && c.pm.lim.sleep_low==127);
    quiet.supply=124; live(15000);
    CHECK(c.power==PWR_RUN && !c.low && !c.pm.low_batt_latched);
    quiet.supply=140; live(1500);
    quiet.acc=false; CHECK(until(PWR_SLEEP,400000)); live(16000);
    quiet.supply=124; took=park_ms(PWR_DEEP,60000);
    CHECK(took<=17100 && c.pm.last_shutdown_reason==SHUT_LOW_BATT);
    quiet.supply=140; quiet.acc=true; CHECK(until(PWR_RUN,4000));
}
static void crank_and_latch(void) {
    /* Too many starts: at ignition-off the unit goes down at once, although the supply came back. */
    drive(PWR_PROF_BALANCED);
    for(unsigned i=0;i<6;++i) { quiet.supply=50; live(500); quiet.supply=140; live(1500); }
    CHECK(c.pm.low_batt_latched && c.pm.logical==IPM_RUNNING && c.out.unmute==PIN_HIGH);
    quiet.acc=false; CHECK(park_ms(PWR_ASK,2000)<=1010); CHECK(until(PWR_DEEP,20000) && c.pm.last_shutdown_reason==SHUT_LOW_BATT);
    /* A minute later that is over, and retained power is back. */
    drive(PWR_PROF_BALANCED);
    for(unsigned i=0;i<6;++i) { quiet.supply=50; live(500); quiet.supply=140; live(1500); }
    live(60000); CHECK(!c.pm.low_batt_latched); quiet.acc=false; live(60000); CHECK(c.power==PWR_RUN);
    /* The ignition does not clear the latch while the supply is still low. */
    drive(PWR_PROF_BALANCED); quiet.acc=false; live(2000); quiet.supply=50; host_mute=true; CHECK(until(PWR_ASK,10000) && c.pm.low_batt_latched);
    quiet.acc=true; live(500); CHECK(c.pm.low_batt_latched && c.power==PWR_ASK && c.pm.logical==IPM_LOW_BATTERY_SHUTDOWN);
    quiet.supply=140; CHECK(until(PWR_RUN,8000)); live(3000); CHECK(!c.pm.low_batt_latched && !c.low);
    host_mute=false;
}
static void sleep_length(void) {
    /* One dip long ago and starts on a talking bus do not shorten a sleep. A weak battery does. */
    drive(PWR_PROF_BALANCED); quiet.supply=70; live(50); quiet.supply=140; live(1000);
    for(unsigned i=0;i<4;++i) { quiet.acc=false; CHECK(until(PWR_SLEEP,400000)); quiet.acc=quiet.bus_wake=true; run(1); quiet.bus_wake=false; live(200000); }
    CHECK(!c.pm.unexpected_wakes);
    quiet.acc=false; CHECK(until(PWR_SLEEP,400000) && c.pm.sleep_ms==30*60000u);
    quiet.acc=true; live(200000); quiet.supply=130; live(20000); quiet.acc=false; CHECK(until(PWR_SLEEP,400000) && c.pm.sleep_ms==15*60000u);
    quiet.supply=140;
    /* The older flag asks for the same, and the two fixed modes do not adapt. */
    for(unsigned mode=SLEEP_MODE_FAST_RESUME;mode<=SLEEP_MODE_TIMED_DEEP;++mode) for(unsigned flag=0;flag<2;++flag) {
        drive(PWR_PROF_BALANCED); set(POLICY_AT(sleep_mode),(uint8_t)mode);
        if(!flag) set(POLICY_AT(flags),(uint8_t)(c.set.power_cfg.flags&~PWR_FLAG_ADAPTIVE_SLEEP));
        quiet.supply=130; live(20000); quiet.acc=false; CHECK(until(PWR_SLEEP,400000) && c.pm.sleep_ms==(flag ? 15u : 30u)*60000u);
    }
    /* The parking limit counts every sleep since the ignition and says so. */
    drive(PWR_PROF_FAST_RESUME); set(POLICY_AT(max_park_h),1); quiet.acc=false; CHECK(until(PWR_SLEEP,700000) && c.pm.sleep_ms==3600000u);
    live(1800000); burst(); CHECK(until(PWR_RUN,4000)); CHECK(until(PWR_SLEEP,60000));
    CHECK(c.pm.sleep_ms>1790000u && c.pm.sleep_ms<=1801000u); CHECK(until(PWR_DEEP,1900000) && c.pm.last_shutdown_reason==SHUT_MAX_PARK);
}
static void timers_and_history(void) {
    /* No gap in the sound when the ignition goes off with retained power. */
    drive(PWR_PROF_BALANCED); SEND(1,0,0); live(5000); CHECK(c.out.mute==PIN_LOW); quiet.acc=false;
    for(unsigned i=0;i<6000;++i) { live(1); if(c.out.mute!=PIN_LOW || c.out.unmute!=PIN_HIGH) { FAIL("sound gap"); break; } }
    /* An expired lock does not come back when half the counter's range has passed. */
    drive(PWR_PROF_BALANCED); set(POLICY_AT(wake_limit_cnt),2); set(POLICY_AT(wake_cooldown_s),5); quiet.acc=false;
    for(unsigned i=0;i<3;++i) { CHECK(until(PWR_SLEEP,400000)); live(1000); burst(); live(10); CHECK(c.out.sleep==(i==2)); }
    CHECK(c.pm.logical==IPM_FAULT_RECOVERY && c.pm.wake_loop_trips==1 && c.pm.last_shutdown_reason==SHUT_WAKE_LOOP);
    live(3000); burst(); live(4000); CHECK(c.pm.wake_lock_until); live(1100); CHECK(!c.pm.wake_lock_until);    /* A burst starts the wait again. */
    CHECK(c.pm.logical==IPM_FAST_SLEEP && c.pm.wake_loop_trips==1);
    /* One limit for the whole suspend exchange, and F6 0C counts the same one. */
    drive(PWR_PROF_BALANCED); host_mute=true; quiet.acc=false; CHECK(until(PWR_ASK,400000)); uint32_t from=c.now;
    CHECK(timer(7)>59900 && timer(7)<=60000); live(40000); SEND(1,0xAA,0x5F); live(1); CHECK(c.power==PWR_CONFIRM);
    CHECK(timer(7)<=20000 && timer(7)>19900); CHECK(until(PWR_DEEP,30000) && c.now-from==60000 && c.pm.suspend_failed_cnt==1);
    CHECK(c.pm.last_shutdown_reason==SHUT_ANDROID_TIMEOUT);
    drive(PWR_PROF_STOCK); host_mute=true; quiet.acc=false; CHECK(until(PWR_ASK,40000)); live(1000); SEND(1,0xAA,0x5F); from=c.now;
    CHECK(timer(7)==125000); CHECK(until(PWR_DEEP,130000) && c.now-from==125000);
    /* Every change of state is in the history once, with its own reason. */
    drive(PWR_PROF_FAST_RESUME); set(POLICY_AT(fast_sleep_m_lo),1); set(POLICY_AT(rap_s_lo),30); set(POLICY_AT(rap_s_hi),0);
    quiet.acc=false; CHECK(until(PWR_DEEP,200000)); quiet.acc=true; live(9000);
    quiet.acc=false; live(1000); SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); CHECK(until(PWR_SLEEP,10000)); quiet.acc=true; live(9000);
    quiet.acc=false; live(1000); SEND(0x7F,0,0); CHECK(until(PWR_SLEEP,10000));
    SEND(0xF6,7); drain();
    static const uint8_t expected[][2]={{PWR_HIST_SHUT,SHUT_ACC_TIMEOUT},{PWR_HIST_SHUT,SHUT_FAST_SLEEP_EXP},{PWR_HIST_WAKE,WAKE_IGNITION},
        {PWR_HIST_SHUT,SHUT_RAP_DOOR},{PWR_HIST_WAKE,WAKE_IGNITION},{PWR_HIST_SHUT,SHUT_HOST_SOFT}};
    CHECK(out[7]==6 && out_length==5+4+6*8);
    for(unsigned i=0;i<6;++i) CHECK(out[8+8*i+4]==expected[i][0] && out[8+8*i+5]==expected[i][1]);
    quiet.acc=true; for(unsigned i=0;i<4;++i) { quiet.acc=true; live(9000); quiet.acc=false; CHECK(until(PWR_SLEEP,60000)); }
    SEND(0xF6,7); drain(); CHECK(out[7]>=6 && out[7]<=PWR_HIST_MAX && out_length==5+4+out[7]*8u);
    /* A restart by the watchdog says so. */
    core_init(&c,0,"power"); c.health.reset_cause=2; run(1); CHECK(c.pm.last_wake_reason==WAKE_WATCHDOG);
}
/* The end of retained power, by time or by the door: silent first, then the amplifier, then the host. */
static void retained_end(void) {
    for(unsigned door=0;door<2;++door) {
        drive(PWR_PROF_BALANCED); SEND(1,0,0); SEND(1,0,0x57); live(9000); CHECK(c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
        quiet.acc=false; live(20000); CHECK(c.power==PWR_RUN && c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
        if(door) SEND(0xF1,6,VEH_DOOR_DRIVER,0,0);
        bool silent=false, was_silent=false, off=false;
        for(unsigned i=0;i<400000 && c.power==PWR_RUN;++i) {
            was_silent=silent; live(1); silent=c.out.unmute==PIN_LOW;
            if(c.out.amp!=PIN_HIGH && !off) { off=true; CHECK(was_silent); }
        }
        CHECK(off && c.power==PWR_ASK && !c.pm.rap_closing && c.out.panel==PIN_LOW);
        /* The ignition can still come back, with sound. */
        quiet.acc=true; CHECK(until(PWR_RUN,8000)); live(20000); CHECK(c.out.unmute==PIN_HIGH);
    }
}
/* A door already open when ACC drops, or reported while the ACC debounce is still running,
 * must end RAP: its only rising edge happened while the ignition was still considered on. */
static void door_open_at_acc_loss(void) {
    for(unsigned during_debounce=0;during_debounce<2;++during_debounce) {
        drive(PWR_PROF_BALANCED); SEND(1,0,0); SEND(1,0,0x57); live(9000);
        CHECK(c.power==PWR_RUN && c.acc && c.out.amp==PIN_HIGH && c.out.unmute==PIN_HIGH);
        if(!during_debounce) {
            SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
            CHECK(c.power==PWR_RUN && c.acc && c.pm.event_limit==UINT32_MAX);
        }
        quiet.acc=false;
        if(during_debounce) {
            live(100);
            CHECK(c.acc && c.power==PWR_RUN);
            SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
        }
        uint32_t from=c.now;
        CHECK(until(PWR_ASK,2000));
        CHECK(c.now-from<1500 && c.pm.shut_reason==SHUT_RAP_DOOR);
        CHECK(c.out.panel==PIN_LOW && c.out.unmute==PIN_LOW && c.out.amp==PIN_LOW);
        CHECK(c.pm.door_events==1);
        quiet.acc=true; CHECK(until(PWR_RUN,8000)); live(9000);
        CHECK(c.out.unmute==PIN_HIGH && c.pm.event_limit==UINT32_MAX);
    }
}
static void host_grace_ends_with_ignition_cycle(void) {
    drive(PWR_PROF_STOCK); SEND(0x7F,0,1); drain(); CHECK(c.off_limit==58000u && c.pm.host_grace);
    acc_lost(); CHECK(!c.acc);
    quiet.acc=true; run(600);
    CHECK(c.acc && !c.pm.host_grace && c.off_limit==30000u);
}
static void power_settings(void) {
    quiet.acc=true; quiet.supply=140; fresh(); run(2500);
    /* A calibration alone changes nothing the original does and makes a custom policy. STOCK removes everything, but not while driving. */
    SEND(0xF6,10,0); SEND(0xF6,10,1,0x5A,0,0,0); drain(); CHECK(SAID(0xF6,10,0) && c.set.power_cfg.profile==PWR_PROF_CUSTOM);
    PowerLimits stock; { Core *d=&c; stock=d->pm.lim; } stock.sleep_low=0;
    SEND(0xF6,8,PWR_PROF_BALANCED); set_limits(11500,12200); CHECK(SAID(0xF6,3,0) && c.set.power_cfg.profile==PWR_PROF_BALANCED);
    SEND(0xF1,6,VEH_MOVING,30,0); drain();
    SEND(0xF6,8,PWR_PROF_STOCK); drain(); CHECK(SAID(0xF6,0xFF,8,F6_ERR_MOVING));
    { static uint8_t w[2+sizeof(PowerPolicy)]={0xF6,3}; send(w,sizeof w); drain(); CHECK(SAID(0xF6,0xFF,3,F6_ERR_MOVING)); }
    CHECK(c.set.power_cfg.profile==PWR_PROF_BALANCED && power_adc_to_mv(&c.set.power_cfg,140)==12600);
    SEND(0xF1,6,0,0,0); drain();
    /* Without the limits and with the calibration, everything is as the original has it. */
    { PowerPolicy only={.version=PWR_POLICY_VER,.profile=PWR_PROF_CUSTOM,.cal_scale_hi=0x5A,.cal_flags=PWR_CAL_VALID};
      uint8_t w[2+sizeof only]={0xF6,3}; memcpy(w+2,&only,sizeof only); send(w,sizeof w); drain(); CHECK(SAID(0xF6,3,0)); }
    PowerLimits again=c.pm.lim; again.sleep_low=0;
    CHECK(power_adc_to_mv(&c.set.power_cfg,140)==12600 && !memcmp(&stock,&again,sizeof stock) && c.pm.lim.low_off==64);
    SEND(0xF6,8,PWR_PROF_STOCK); drain(); CHECK(SAID(0xF6,8,0) && power_policy_is_stock(&c.set.power_cfg));
    SEND(0xF6,10,0); SEND(0xF6,10,1,0x5A,0,0,0); CHECK(c.set.power_cfg.cal_flags==PWR_CAL_VALID);
    SEND(0xF6,10,0); SEND(0xF6,10,2); drain(); CHECK(SAID(0xF6,10,0) && !c.set.power_cfg.cal_flags && !c.set.power_cfg.cal_scale_hi);
    SEND(0xF6,10,0); SEND(0xF6,10,1,0x5A,0,0,0); SEND(0xF6,11); CHECK(power_policy_is_stock(&c.set.power_cfg));
    /* The same profile again writes nothing. */
    SEND(0xF6,8,PWR_PROF_ECONOMY); CHECK(c.dirty); c.dirty=false; SEND(0xF6,8,PWR_PROF_ECONOMY); set(POLICY_AT(rap_s_lo),60); CHECK(!c.dirty);
    /* An edited preset is a custom one, until it is the preset again. A name alone is refused. */
    CHECK(c.set.power_cfg.profile==PWR_PROF_ECONOMY); set(POLICY_AT(rap_s_lo),61); CHECK(c.dirty && c.set.power_cfg.profile==PWR_PROF_CUSTOM);
    SEND(0xF6,2,1,PWR_PROF_FAST_RESUME); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_RANGE));
    for(uint8_t at=31;at<36;++at) { SEND(0xF6,2,at,1); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_RANGE)); }
    SEND(0xF6,2,36,1); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_RANGE));
    { uint8_t w[2+sizeof(PowerPolicy)]={0xF6,3}; PowerPolicy p={0}; power_policy_profile(&p,PWR_PROF_BALANCED); p.rap_s_lo=1; memcpy(w+2,&p,sizeof p);
      send(w,sizeof w); drain(); CHECK(SAID(0xF6,3,0) && c.set.power_cfg.profile==PWR_PROF_CUSTOM); }
    /* What earlier builds stored although nothing used it is refused now, and must not cost the rest of the policy. */
    { Settings a,b; settings_default(&a); power_policy_profile(&a.power_cfg,PWR_PROF_BALANCED); a.power_cfg.rap_s_lo=7; b=a;
      a.power_cfg.flags|=PWR_FLAG_CAN_WAKE_VALID; CHECK(!settings_valid(&a)); a.power_cfg.flags=b.power_cfg.flags;
      a.power_cfg.seq_panel_ds=50; a.power_cfg.seq_fan_off_s=60; CHECK(!settings_valid(&a)); a.power_cfg.flags|=PWR_FLAG_CAN_WAKE_VALID;
      blank_flash(); Settings back; CHECK(store_save(&a)==STORE_OK && store_load(&back)==STORE_OK && !memcmp(&back,&b,sizeof b)); }
    /* Settings built into an image can set STOCK and keep the calibration of the unit. */
    { Settings s; settings_default(&s); s.power_cfg.cal_scale_hi=0x5A; s.power_cfg.cal_flags=PWR_CAL_VALID; CHECK(!settings_valid(&s));
      power_limits_default(&s.power_cfg); CHECK(settings_valid(&s) && s.power_cfg.cal_scale_hi==0x5A && s.power_cfg.profile==PWR_PROF_CUSTOM);
      settings_default(&s); power_limits_default(&s.power_cfg); CHECK(power_policy_is_stock(&s.power_cfg)); }
    /* Each limit follows its setting, and the older ones where the newer is not set. */
    SEND(0xF6,11); const PowerLimits *l=&c.pm.lim;
    CHECK(l->low_ms==500 && l->ok_ms==1200 && l->rap_ms==30000 && l->door_ms==100 && !l->suspend_ms && !l->sample_s && !l->rap_on);
    SEND(0xF1,1,2,9); CHECK(l->low_ms==900); set(POLICY_AT(low_debounce_ds),12); CHECK(l->low_ms==1200); set(POLICY_AT(crank_max_ds),30); CHECK(l->low_ms==3000);
    set(POLICY_AT(crank_recover_ds),20); CHECK(l->ok_ms==2000);
    SEND(0xF1,1,3,45); CHECK(l->rap_ms==45000 && c.off_limit==45000); set(POLICY_AT(rap_s_lo),90); CHECK(l->rap_ms==90000 && l->rap_on && c.off_limit==90000);
    set(POLICY_AT(rap_door_grace_ds),7); CHECK(l->door_ms==700); set(POLICY_AT(suspend_timeout_s),20); CHECK(l->suspend_ms==20000);
    set(POLICY_AT(sleep_adc_s),30); CHECK(!l->sample_s); set(POLICY_AT(flags),PWR_FLAG_SLEEP_ADC); CHECK(l->sample_s==30);
    set(POLICY_AT(low_hyst_adc),20); CHECK(l->low_off==64 && l->low_on==84); set(POLICY_AT(low_sleep_adc),110); CHECK(l->sleep_low==110);
    /* The filter ends on the reading itself, from above and from below. */
    for(uint8_t shift=0;shift<=4;++shift) {
        set(POLICY_AT(adc_filter_shift),shift);
        quiet.supply=100; run(300); CHECK(c.pm.adc_filt==100); quiet.supply=140; run(1); CHECK(shift ? c.pm.adc_filt<140 : c.pm.adc_filt==140);
        run(300); CHECK(c.pm.adc_filt==140); quiet.supply=255; run(300); CHECK(c.pm.adc_filt==255); quiet.supply=140; run(300);
    }
}
static void power_drives(void) {
    Inputs saved_q=quiet;
    quiet.light=100; /* No PA3 timeout wake during a controlled parking or bus wake. */
    battery_protection(); crank_and_latch(); sleep_length(); timers_and_history(); retained_end();
    door_open_at_acc_loss(); host_grace_ends_with_ignition_cycle(); power_settings();
    quiet=saved_q;
}

/* Supply samples in sleep, at the times the board would take them. */
static void sleep_samples(const uint8_t *v, unsigned n) {
    while(n-- && c.power==PWR_SLEEP) {
        run(c.out.sleep_adc_s*1000u-1u); quiet.supply=*v++; quiet.supply_sampled=true; run(1); quiet.supply_sampled=false;
    }
}
/* Deep sleep costs a cold start, so it takes three low samples in a row. A reading that is only
 * repeated between two samples must not count as a lasting one. */
static void low_samples_asleep(void) {
    static const struct { uint8_t n, v[6]; bool deep; } runs[]={
        {2,{50,140},false},{3,{50,50,140},false},{6,{50,140,50,140,50,140},false},{6,{50,50,140,50,50,140},false},{3,{50,50,50},true}};
    Inputs saved_q=quiet;
    for(unsigned prof=PWR_PROF_BALANCED;prof<=PWR_PROF_FAST_RESUME;++prof) for(unsigned k=0;k<sizeof runs/sizeof *runs;++k) {
        quiet=saved_q; quiet.light=100; quiet.acc=true; quiet.supply=140; fresh(); SEND(0xF6,8,(uint8_t)prof);
        if(!c.pm.lim.sample_s) continue;
        quiet.acc=false; run(300000); CHECK(falls_asleep(0,0) && c.power==PWR_SLEEP); run(1);
        uint8_t normal=c.out.sleep_adc_s; uint16_t events=c.pm.low_batt_events;
        sleep_samples(runs[k].v,1); run(1); CHECK(c.power==PWR_SLEEP && c.out.sleep_adc_s==1);
        run(998); sleep_samples(runs[k].v+1,runs[k].n-1u); run(2);
        if(runs[k].deep) {
            CHECK(c.power==PWR_DEEP && c.pm.last_shutdown_reason==SHUT_LOW_BATT && c.pm.low_batt_events==events+1);
            quiet.supply=140; quiet.acc=true; for(unsigned t=0;t<20000 && c.power!=PWR_RUN;++t) run(1);
            run(1000); CHECK(c.power==PWR_RUN && !c.pm.low_batt_latched && !c.low);
        } else {
            CHECK(c.power==PWR_SLEEP && c.out.sleep_adc_s==normal);
            run(14000); CHECK(c.power==PWR_SLEEP && !c.low && !c.pm.low_batt_latched && c.pm.low_batt_events==events);
        }
    }
    /* Two samples before a wake and one after the next sleep are not three in a row. */
    quiet=saved_q; quiet.supply=140; fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); CHECK(falls_asleep(0,0));
    run(1); sleep_samples((const uint8_t[]){50,50},2); quiet.supply=140; quiet.acc=true; run(5000); CHECK(c.power==PWR_RUN);
    CHECK(falls_asleep(0,0)); run(1); sleep_samples((const uint8_t[]){50},1); run(5000); CHECK(c.power==PWR_SLEEP);
    quiet=saved_q;
}
/* The fallback answers when the host does not. Frames that keep coming must not put it off. */
static void fallback_ack(void) {
    static const uint8_t f[]={0x2E,0x20,2,1,0,0xDC};
    Inputs saved_q=quiet;
    static const uint8_t every[]={10,40,80,99,100,101,120,160};
    for(unsigned k=0;k<sizeof every;++k) {
        fresh(); SEND(0xF5,4,0,0,100,0,0,0,0,0); drain();
        unsigned acks=0, late=0, open=0; int due=-1;
        for(unsigned t=0;t<50u*every[k]+200u;++t) {
            if(t%every[k]==0 && t<50u*every[k]) { feed(f,sizeof f); if(due<0) { due=(int)t+100; ++open; } }
            run(1);
            if(core_bus_tx(&c)==0xFF) { ++acks; if(due<0 || (int)t>due+1 || (int)t<due-1) ++late; due=-1; }
        }
        CHECK(acks==open && !late && c.bus_auto_acks==acks);
    }
    /* A host that answers in time leaves nothing for the fallback to do. */
    fresh(); SEND(0xF5,4,0,0,100,0,0,0,0,0); drain();
    for(unsigned i=0;i<50;++i) { feed(f,sizeof f); run(20); SEND(0xE9,0xFF); CHECK(core_bus_tx(&c)==0xFF); run(20); CHECK(core_bus_tx(&c)<0); }
    run(200); CHECK(!c.bus_auto_acks && core_bus_tx(&c)<0);
    quiet=saved_q;
}
/* With retained power the sound goes on without a gap. Otherwise it stops with the ignition. */
static void retained_sound(void) {
    Inputs saved_q=quiet;
    for(unsigned prof=PWR_PROF_STOCK;prof<=PWR_PROF_FAST_RESUME;++prof) for(unsigned low=0;low<2;++low) {
        quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh();
        if(prof) SEND(0xF6,8,(uint8_t)prof);
        SEND(1,0,0); SEND(1,0xAA,0x60); run(6000); SEND(1,0,0xA0); SEND(1,0xAA,0x60); run(3000);
        bool kept=power_eff_rap_ms(&c) && (c.set.power_cfg.rap_s_lo || c.set.power_cfg.rap_s_hi);
        Pin mute=c.out.mute, unmute=c.out.unmute; unsigned changed=0;
        CHECK(unmute==PIN_HIGH && mute==PIN_LOW);
        quiet.acc=false; if(low) quiet.supply=50;
        for(unsigned t=1;t<=5000 && !changed;++t) { run(1); if(c.out.mute!=mute || c.out.unmute!=unmute) changed=t; }
        if(!kept) CHECK(changed==1); else if(low) CHECK(changed && changed<200); else CHECK(!changed);
    }
    quiet=saved_q;
}

/* Phase 3 audit hardening: PWR-009, PWR-010, CAN-005, INF-002. PWR-007 is in sleep_length. */
static void phase3_hardening(void) {
    Inputs saved_q=quiet;

    /* PWR-009: failed sleep ADC samples count as faults and enter deep sleep after three in a row. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); SEND(0xF6,8,PWR_PROF_BALANCED);
    quiet.acc=false; run(300000); CHECK(falls_asleep(0,0) && c.power==PWR_SLEEP); run(1);
    uint16_t faults0=c.pm.adc_fault_cnt;
    for(unsigned i=0;i<2;++i) {
        quiet.supply_failed=true; run(1); quiet.supply_failed=false;
        CHECK(c.power==PWR_SLEEP && c.pm.adc_fault_cnt==faults0+i+1 && c.out.sleep_adc_s==1);
    }
    /* One good sample clears the failure streak. */
    quiet.supply=140; quiet.supply_sampled=true; run(1); quiet.supply_sampled=false;
    CHECK(c.power==PWR_SLEEP && c.pm.sleep_bad==0);
    /* Three failures in a row force deep sleep. */
    for(unsigned i=0;i<3;++i) { quiet.supply_failed=true; run(1); quiet.supply_failed=false; }
    run(2); CHECK(c.power==PWR_DEEP && c.pm.last_shutdown_reason==SHUT_FAULT && c.pm.adc_fault_cnt==faults0+5);

    /* PWR-010: reserved/no-op PowerPolicy fields and PWR_FLAG_CAN_WAKE_VALID are rejected. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); drain();
    for(unsigned off=31;off<=33;++off) {
        SEND(0xF6,2,(uint8_t)off,5); run(5);
        CHECK(got_prefix((const uint8_t[]){0xF6,0xFF,2,F6_ERR_RANGE},4));
    }
    SEND(0xF6,2,2,(uint8_t)(c.set.power_cfg.flags|PWR_FLAG_CAN_WAKE_VALID)); run(5);
    CHECK(got_prefix((const uint8_t[]){0xF6,0xFF,2,F6_ERR_RANGE},4));

    /* CAN-005: a stuck/latched CAN SWC key must not block a different SWC key. */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh();
    SEND(0xF5,4,CAN_PROF_2E,0,0,CAN_FLAG_STUCK_KEY,0,10,0,0); /* stuck_key_ds = 10 (1 s). */
    SEND(0xF5,6,0,CAN_PROF_2E,0x20,0,0xFF,0x03,CAN_SIG_SWC,3,0);
    SEND(0xF5,6,1,CAN_PROF_2E,0x20,0,0xFF,0x04,CAN_SIG_SWC,4,0);
    drain();
    static const uint8_t key3_dn[]={0x2E,0x20,2,3,1,0xD9};
    static const uint8_t key4_dn[]={0x2E,0x20,2,4,1,0xD8};
    feed(key3_dn,sizeof key3_dn); run(1200);
    CHECK(c.can_swc_key==3 && c.can_swc_latched);
    drain();
    feed(key4_dn,sizeof key4_dn); run(20);
    CHECK(c.can_swc_key==4 && !c.can_swc_latched);

    /* INF-002: moving interlock is advisory (unknown/stationary allowed, moving blocked). */
    quiet=saved_q; quiet.acc=true; quiet.supply=140; fresh(); drain();
    /* Unknown vehicle state: F5 02 and F6 0A allowed. */
    SEND(0xF5,2,0,0x2E,0x20,1,0,0xDD); run(5); CHECK(got_prefix((const uint8_t[]){0xF5,2,0,0},4));
    SEND(0xF6,0x0A,0); run(5); CHECK(got_prefix((const uint8_t[]){0xF6,0x0A,2},3));
    /* Stationary report: allowed. */
    SEND(0xF1,6,0,0,0); run(5); drain();
    SEND(0xF5,2,0,0x2E,0x20,1,0,0xDD); run(5); CHECK(got_prefix((const uint8_t[]){0xF5,2,0,0},4));
    SEND(0xF6,0x0A,0); run(5); CHECK(got_prefix((const uint8_t[]){0xF6,0x0A,2},3));
    /* Moving report: F5 02, F6 0A, and EB 00 01 blocked. */
    SEND(0xF1,6,VEH_MOVING,30,0); run(5); drain();
    SEND(0xF5,2,0,0x2E,0x20,1,0,0xDD); run(5); CHECK(got_prefix((const uint8_t[]){0xF5,2,0,1},4));
    SEND(0xF6,0x0A,0); run(5); CHECK(got_prefix((const uint8_t[]){0xF6,0xFF,0x0A,F6_ERR_MOVING},4));
    SEND(0xEB,0,1); run(5); CHECK(!c.out.bootloader);
    /* Unknown again after 5 s expiry: EB 00 01 allowed. */
    run(5100); SEND(0xEB,0,1); run(5); CHECK(c.out.bootloader);

    quiet=saved_q;
}

static void platform_outputs(void) {
    quiet.illumination=true;
    quiet.supply=0x90; start(); SEND(1,0,0); run(3000);
    CHECK(c.out.fan==(PLATFORM_L6315 ? PIN_LOW : PIN_HIGH));
    SEND(0x7C,1); CHECK(c.out.fan==PIN_HIGH);
    SEND(0x7C,0); CHECK(c.out.fan==PIN_LOW);
    if(PLATFORM_L6315) {
        SEND(1,16,1); run(100);
        for(unsigned k=0;k<24;++k) {
            quiet.steering[0]=(uint8_t)(10+k*10); run(150);
            SEND(1,(uint8_t)(k<13 ? k+17 : k+115),1); drain();
            CHECK(SAID(1,16,(uint8_t)(k<13 ? k+1 : k+84),(uint8_t)(2*k+2)));
            quiet.steering[0]=255; run(100);
        }
        SEND(1,16,0); run(100); SEND(1,16,2); drain();
        CHECK(SAID(1,16,1,2) && SAID(1,16,0x6B,48));
        quiet.steering[0]=240; ticks(200); drain(); CHECK(SAID(1,16,0x70,11));
        quiet.steering[0]=255; run(100);
        quiet.steering[0]=30; run(1900); CHECK(!c.press.sent);
        ticks(200); drain(); CHECK(SAID(1,0,0,2) && c.user_muted);
        quiet.steering[0]=255; run(100);
        quiet.steering[0]=80; run(4900); CHECK(!c.press.sent);
        ticks(200); drain(); CHECK(SAID(1,0,0x11,4));
        quiet.steering[0]=255; run(100);
        /* A steady held sample must not mask movement, a near tie, or a clear. */
        quiet.steering[0]=30; run(80); CHECK(c.press.key==2);
        quiet.steering[0]=35; run(80); CHECK(c.press.key==0xFF);
        quiet.steering[0]=80; run(80); CHECK(c.press.key==7);
        SEND(1,16,0x20); drain();
        for(unsigned k=0;k<24;++k) CHECK(wheel_slot(&c.set,k)[0]==255);
        run(80); CHECK(c.press.key==0xFF);
        quiet.steering[0]=255; run(100);
    } else {
        /* Unknown mode bytes can survive in settings. Only release emits a short press. */
        c.set.mode[3]=0xFF;
        c.set.steering[3][0]=60;
        quiet.steering[0]=60; ticks(250); drain();
        CHECK(c.press.key==3 && !c.press.sent);
        quiet.steering[0]=0xFF; ticks(100); drain(); CHECK(SAID(0x34,3,1));
    }
    Settings before=c.set;
    SEND(0x32,3,5); drain(); CHECK(SAID(0x33,3,5)==!PLATFORM_L6315);
    for(uint8_t i=0x23;i<=0x26;++i) {
        SEND(6,i,12); drain(); CHECK(SAID(6,i,12)==!PLATFORM_L6315);
    }
    SEND(0xC6,1,2); drain();
    if(PLATFORM_L6315) CHECK(!memcmp(&before,&c.set,sizeof before));
    else CHECK(c.set.panel[0][0][1]==2);
    SEND(0x0C,15,1); run(100);
    CHECK(c.out.panel==PIN_HIGH && c.out.acc_out==PIN_HIGH);
    quiet.acc=false; run(550);
    CHECK(c.out.panel==PIN_HIGH && c.out.acc_out==PIN_HIGH);
    run(100); CHECK(c.out.acc_out==(PLATFORM_L6315 ? PIN_LOW : PIN_HIGH));
    run(400); CHECK(c.out.panel==PIN_HIGH);
    run(100); CHECK(c.out.panel==(PLATFORM_L6315 ? PIN_LOW : PIN_HIGH));
    quiet.acc=true; run(100); CHECK(c.out.acc_out==PIN_HIGH);
    quiet.illumination=false;
}

static void platform_supply(void) {
    quiet.supply=0x90; start(); SEND(1,0,0); run(4000);
    CHECK(!c.low && c.out.unmute==PIN_HIGH);
    quiet.supply=SUPPLY_HIGH-1; run(1000); CHECK(!c.low);
    quiet.supply=SUPPLY_HIGH; run(400); CHECK(!c.low);
    quiet.supply=0x90; run(200); quiet.supply=SUPPLY_HIGH; run(400); CHECK(!c.low);     /* Two short peaks do not add up. */
    run(200); CHECK(c.low==PLATFORM_L6315 && c.pm.supply_high==PLATFORM_L6315);
    CHECK(c.pm.low_batt_events==0 && !c.pm.low_batt_latched);
    CHECK(core_can_save(&c)==!PLATFORM_L6315);
    if(PLATFORM_L6315) {
        CHECK(c.out.unmute==PIN_LOW);
        quiet.supply=SUPPLY_HIGH_OK+1; run(3000); CHECK(c.low);
        quiet.supply=SUPPLY_HIGH_OK; run(1100); CHECK(c.low);
        run(200); CHECK(!c.low);
        run(2000); CHECK(c.out.unmute==PIN_HIGH);
        /* With the option that ends the run at a low battery, a high supply still does not. */
        c.set.power_cfg.flags|=PWR_FLAG_LOW_BATT_DEEP; power_refresh(&c);
        quiet.supply=0xFF; run(1000); CHECK(c.low && !c.pm.low_batt_latched);
        quiet.acc=false; run(5000); CHECK(!c.acc && c.power==PWR_RUN);
        /* A low battery right after it does count. */
        quiet.supply=SUPPLY_LOW-1; run(10); CHECK(c.low && !c.pm.supply_high && c.power==PWR_ASK);
    }
    quiet.supply=0xFF;
}

static void suspend_frames(void) {
    for(unsigned path=0;path<3;++path) {
        start(); SEND(1,0,0); quiet.acc=false; run(4000);
        SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK);
        if(path==0) SEND(1,0xAA,0x5F);
        if(path==1) quiet.acc=true;
        if(path==2) { for(unsigned i=0;i<120050;++i) { tick(); if(i<119000 && !(i%1000)) drain(); } }
        ticks(100); drain();
        CHECK(SAID(1,0xFC,0xCF,path!=2));
        CHECK(SAID(1,0,0x89,0x54)==(path!=2));
        if(path==0) {
            SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
            CHECK(c.power==PWR_SLEEP);
            /* PA10 wake: two-stage resume matching stock (settle after ACC, then 01 00 00). */
            quiet.host_wake=true; run(1); quiet.host_wake=false;
            run(600); CHECK(c.power==PWR_RUN && c.pm.host_wake_hold && !c.ready);
            drain();
            SEND(1,0xAA,0x60); SEND(1,0,0xA0); SEND(0x0B,3,75);
            SEND(1,0,0); SEND(1,0,0x1C); SEND(1,1,0x11); SEND(1,1,0x20); SEND(1,0x0A,0x40);
            SEND(1,0,0x97); SEND(1,0,0xC7); SEND(1,0,0x57); SEND(1,0x10,1);
            ticks(20); drain();
            CHECK(SAID(1,0,0x89,0x60) && SAID(1,0,0,5) && SAID(0x0B,4,75));
            CHECK(!c.ready && !SAID(1,0,0,0x10) && !SAID(1,1,0x10,0) && !SAID(1,0xA1,2,0x5B) && !SAID(1,0,0x11,0x2B));
            CHECK(!SAID(1,0,0x96,1) && !SAID(1,0,0x13,0) && !SAID(1,0,0x56,1) && !c.learning);
            /* Low supply when ACC returns delays the settle window until supply recovers. */
            quiet.supply=40; run(600); CHECK(c.low);
            quiet.acc=true; run(1500);
            CHECK(c.acc && c.low && power_table_held(&c));
            quiet.supply=0xFF; run(1300);
            CHECK(!c.low && power_table_held(&c));
            drain(); SEND(1,0,0); SEND(1,0,0x1C); SEND(1,1,0x20); SEND(1,0x0A,0x40); SEND(1,0,0x97); SEND(1,0,0xC7);
            ticks(20); drain();
            CHECK(!c.ready && !SAID(1,0,0,0x10) && !SAID(1,0xA1,2,0x5B) && !SAID(1,0,0x11,0x2B));
            CHECK(!SAID(1,0,0x96,1) && !SAID(1,0,0x13,0));
            /* Once settle finishes, table commands (1C, 00, 01 01 11/20, 01 0A 40) resume, while c->ready-gated commands wait for 01 00 00. */
            run(1250);
            CHECK(!power_table_held(&c) && !c.ready);
            drain(); SEND(1,0,0x1C); SEND(1,1,0x20); SEND(1,0x0A,0x40);
            SEND(1,0,0x97); SEND(1,0,0xC7); SEND(1,0,0x57); SEND(1,0x10,1);
            ticks(20); drain();
            CHECK(SAID(1,0,0,0x10) && !SAID(1,0xA1,2,0x5B) && !SAID(1,0,0x11,0x2B));
            drain(); SEND(1,0,0x1C); SEND(1,1,0x20); SEND(1,0x0A,0x40); ticks(20); drain();
            CHECK(!c.standby && SAID(1,0,0,0x11) && SAID(1,0xA1,2,0x5B) && SAID(1,0,0x11,0x2B));
            CHECK(!SAID(1,0,0x96,1) && !SAID(1,0,0x13,0) && !SAID(1,0,0x56,1) && !c.learning);
            /* After 01 00 00, ready-gated commands resume as well. */
            SEND(1,0,0); ticks(20); drain();
            CHECK(c.ready);
            SEND(1,0,0x97); SEND(1,0,0xC7); SEND(1,0,0x57); SEND(1,0x10,1);
            ticks(20); drain();
            CHECK(SAID(1,0,0x96,1) && SAID(1,0,0x13,0) && SAID(1,0,0x56,1) && c.learning);
            SEND(1,0x10,0);
            /* Return to sleep and verify the 10-wake cap still cuts supply on the 11th. */
            quiet.acc=false; run(4000); SEND(0x7F,0,3); run(1500);
            SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
            CHECK(c.power==PWR_SLEEP);
            c.pm.host_wakes=10;
            quiet.host_wake=true; run(1); quiet.host_wake=false;
            CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_LOW);
            CHECK(c.pm.sleep_end==SHUT_WAKE_LOOP);
        }
    }
    quiet.acc=true;
}

/* Regressions for the power/state hardening items (IMP-01/02/03/04/06/10/16). */
static void power_hardening(void) {
    Inputs saved_q=quiet;
    quiet.acc=true; quiet.supply=140;

    /* A stock run with ACC off and a short 0x7F grace, parked at PWR_ASK. */
#define ASK_STOCK() do { \
        fresh(); SEND(1,0,0); quiet.acc=false; run(4000); \
        SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK); \
    } while(0)

    /* PWR_CONFIRM and PWR_SETTLE each get their own 125 s window; 0x61 enters SETTLE. */
    ASK_STOCK();
    SEND(1,0xAA,0x5F); run(1); CHECK(c.power==PWR_CONFIRM);
    uint32_t asked=c.since;
    run(124000); CHECK(c.power==PWR_CONFIRM);
    SEND(1,0xAA,0x61); run(1); CHECK(c.power==PWR_SETTLE && c.since>asked);
    run(124000); CHECK(c.power==PWR_SETTLE);
    run(1500); CHECK(c.power==PWR_DEEP && c.pm.suspend_failed_cnt==1);

    /* Out-of-phase 5F/61/62 have no side effects; F6 0C reports asked through PWR_SUSPEND. */
    fresh(); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(1); CHECK(c.power==PWR_RUN);
    quiet.acc=false; run(4000); SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x62); SEND(1,0xAA,0x61); run(1);
    CHECK(c.power==PWR_ASK && !c.pm.suspend_ack_ms);
    SEND(1,0xAA,0x5F); run(1); CHECK(c.power==PWR_CONFIRM && c.pm.suspend_ack_ms>0);
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x62); run(1); CHECK(c.power==PWR_CONFIRM);
    SEND(1,0xAA,0x61); run(1); CHECK(c.power==PWR_SETTLE);
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); run(1); CHECK(c.power==PWR_SETTLE);
    SEND(0xF6,0x0C); drain(); CHECK(out_length==5+27 && (out[5+25]&2));
    SEND(1,0xAA,0x62); run(1); CHECK(c.power==PWR_SUSPEND);
    SEND(0xF6,0x0C); drain(); CHECK(out_length==5+27 && (out[5+25]&2));

    /* ACC return from ASK/CONFIRM/SETTLE reports the ignition wake reason. */
    for(unsigned phase=0;phase<3;++phase) {
        ASK_STOCK();
        if(phase>=1) { SEND(1,0xAA,0x5F); run(1); CHECK(c.power==PWR_CONFIRM); }
        if(phase>=2) { SEND(1,0xAA,0x61); run(1); CHECK(c.power==PWR_SETTLE); }
        c.pm.last_wake_reason=WAKE_CAN_VALID;
        quiet.acc=true;
        for(unsigned t=0;t<40 && c.power!=PWR_WAKE;++t) run(1);
        CHECK(c.power==PWR_WAKE && c.pm.last_wake_reason==WAKE_IGNITION);
        quiet.acc=false;
    }

    /* State commands and reboot are gated outside a powered session. */
    ASK_STOCK();
    SEND(1,0,0); SEND(1,0,1); SEND(1,0xAA,0x5D); run(1);
    CHECK(!c.ready && !c.soft_at && !c.reboot);

    /* low_sleep_adc cannot put the sleep floor at or below the running cut-off. */
    fresh(); SEND(0xF6,8,PWR_PROF_BALANCED); drain();
    uint8_t run_off=c.pm.lim.low_off;
    SEND(0xF6,2,offsetof(PowerPolicy,low_sleep_adc),40); drain();
    CHECK(SAID(0xF6,2,offsetof(PowerPolicy,low_sleep_adc),40) && c.pm.lim.sleep_low>run_off);
    SEND(0xF6,0x0A,0); SEND(0xF6,0x0A,1,0x5A,0,0,0); drain();
    set_limits(13000,13500); CHECK(SAID(0xF6,3,0) && settings_valid(&c.set));
    uint8_t cal_off=c.pm.lim.low_off; CHECK(cal_off>115);
    SEND(0xF6,2,offsetof(PowerPolicy,low_sleep_adc),40); drain();
    CHECK(SAID(0xF6,2,offsetof(PowerPolicy,low_sleep_adc),40) && c.pm.lim.sleep_low>cal_off);
    SEND(0xF6,2,offsetof(PowerPolicy,low_sleep_adc),115); drain();
    CHECK(c.pm.lim.sleep_low>cal_off);

    /* 0x7F 1440-minute grace is capped to 30 minutes outside STOCK. */
    fresh(); SEND(0x7F,5,0xA0); CHECK(c.off_limit==(uint32_t)((uint16_t)(1440u*60u))*1000u-2000u);
    SEND(0x7F,6,0); CHECK(c.off_limit==(uint32_t)((uint16_t)(1536u*60u))*1000u-2000u);   /* 16-bit minute*60 wrap. */
    SEND(0xF6,8,PWR_PROF_BALANCED); SEND(0x7F,5,0xA0); CHECK(c.off_limit==30u*60000u-2000u);
    SEND(0x7F,0,10); CHECK(c.off_limit==10u*60000u-2000u);
    SEND(0xF6,0x0B); SEND(0xF6,2,2,PWR_FLAG_SLEEP_ADC); drain();
    SEND(0x7F,5,0xA0); CHECK(c.off_limit==30u*60000u-2000u);

    /* A door-shortened event limit survives unrelated settings edits (IMP-01). */
    fresh(); SEND(1,0,0); SEND(0xF6,8,PWR_PROF_BALANCED); run(100);
    quiet.acc=false; run(1000);
    uint32_t before=timer(3);
    SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
    CHECK(c.pm.event_limit<UINT32_MAX && c.pm.shut_reason==SHUT_RAP_DOOR && timer(3)<before);
    SEND(0xF6,2,offsetof(PowerPolicy,sleep_adc_s),20); drain();
    CHECK(c.pm.event_limit<UINT32_MAX && c.pm.shut_reason==SHUT_RAP_DOOR);
    run(500); CHECK(c.power==PWR_ASK && c.pm.shut_reason==SHUT_RAP_DOOR);

    /* A complete panel query waits for the next byte, even after 1.5 s. */
    fresh(); drain();
    uint8_t panel_reply[1+sizeof c.set.panel]={0xC5};
    memcpy(panel_reply+1,c.set.panel,sizeof c.set.panel);
    SEND(0xC5);
    uint32_t query_at=c.rx_at;
    ticks(1500); drain();
    CHECK(c.rx_at==query_at);
    CHECK(!said(panel_reply,sizeof panel_reply) && c.rx_length==6);
    SEND(1,0,0x1C); drain();
    CHECK(said_count(panel_reply,sizeof panel_reply)==1 && SAID(1,0,0,0x10));
    fresh(); drain();
    bytes((const uint8_t[]){0x88,0x55,0,1,0xC5,0},6);
    ticks(101); CHECK(!c.rx_length);
    SEND(1,0,0x1C); drain();
    CHECK(!said(panel_reply,sizeof panel_reply) && SAID(1,0,0,0x10));

    /* T_FRAME expiry resyncs at the next 88 55 header. */
    fresh(); drain();
    static const uint8_t stalled[]={0x88,0x55,0,99,1,2,3};
    uint8_t frame[32]; unsigned fl=pack(frame,(const uint8_t[]){1,0,0x1C},3);
    bytes(stalled,sizeof stalled); bytes(frame,fl-1);
    run(101); CHECK(c.rx_length==fl-1 && c.rx[0]==0x88 && c.rx[1]==0x55 && !SAID(1,0,0,0x10));
    bytes(frame+fl-1,1); drain(); CHECK(SAID(1,0,0,0x10));

    /* core_can_save requires supply hysteresis and no ADC fault. */
    fresh(); c.dirty=true; c.dirty_at=c.now-4000;
    quiet.supply=SUPPLY_LOW+2; tick();
    CHECK(!c.out.save && !core_can_save(&c));
    quiet.supply=SUPPLY_OK; tick(); CHECK(core_can_save(&c));
    fresh(); c.pm.adc_zero_streak=49; quiet.supply=0; run(1);
    CHECK(c.pm.adc_fault && !c.low && !core_can_save(&c));
    c.dirty=true; c.dirty_at=c.now-4000; tick();
    CHECK(!c.out.save && c.pm.adc_fault);
    c.in.supply=140; c.pm.adc_filt=140; c.supply_at=c.now; CHECK(!core_can_save(&c));
    c.pm.adc_fault=false; CHECK(core_can_save(&c));

    /* F4 04 ID mismatch refuses with 01; F6 02 00 01 is rejected. */
    fresh(); SEND(0xF4,4,1,2,3,4); drain(); CHECK(SAID(0xF4,4,2));
    SEND(0xF4,4,9,9,9,9); drain(); CHECK(SAID(0xF4,4,1) && !c.confirm_request && !c.confirm_armed);
    SEND(0xF6,2,0,1); drain(); CHECK(SAID(0xF6,0xFF,2,F6_ERR_RANGE));

    /* Without suspends, sleep_end is SHUT_IMMEDIATE; the 11th PA10 cut stays asleep. */
    fresh(); c.set.mask&=~0x40u; SEND(1,0,0); quiet.acc=false; run(4000);
    SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
    CHECK(c.power==PWR_SLEEP && c.pm.sleep_end==SHUT_IMMEDIATE);

    ASK_STOCK();
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
    CHECK(c.power==PWR_SLEEP);
    c.pm.host_wakes=10;
    quiet.host_wake=true; run(1); quiet.host_wake=false;
    CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_LOW && c.pm.sleep_end==SHUT_WAKE_LOOP);
    bool saw_deep=false, saw_refused=false;
    for(unsigned i=0;i<c.event_count;++i)
        if(c.events[i].code==EVT_DEEP && c.events[i].arg==SHUT_WAKE_LOOP) saw_deep=true;
        else if(c.events[i].code==EVT_WAKE_REFUSED) saw_refused=true;
    CHECK(!saw_deep && saw_refused);
    SEND(0xF6,7); drain();
    unsigned deep_records=0;
    for(unsigned i=0;i<out[7];++i)
        if(out[8+8*i+4]==PWR_HIST_SHUT && out[8+8*i+5]==SHUT_WAKE_LOOP) ++deep_records;
#undef ASK_STOCK

    CHECK(deep_records==0);                      /* Refused wake is not a shutdown record. */

    /* 01 7F ACC-on deadline lives in event_limit: an unrelated F6 edit must not reset it. */
    fresh(); SEND(0x7F,0,1); drain(); CHECK(c.off_limit==58000u);
    SEND(0xF6,2,4,10); drain(); CHECK(c.off_limit==58000u);

    /* fall_asleep(off=true) records exactly one shutdown entry (EVT_SLEEP), not two. */
    fresh(); SEND(0xF6,2,7,5); drain();          /* 5 s whole-exchange suspend timeout */
    quiet.acc=false; run(36000);
    CHECK(c.power==PWR_DEEP);
    SEND(0xF6,7); drain();
    unsigned shut_records=0, deep_events=0;
    for(unsigned i=0;i<out[7];++i) if(out[8+8*i+4]==PWR_HIST_SHUT) ++shut_records;
    for(unsigned i=0;i<c.event_count;++i) if(c.events[i].code==EVT_DEEP) ++deep_events;
    CHECK(shut_records==1 && deep_events==0);

    quiet=saved_q;
}

static void stock_options(void) {
    start(); SEND(1,0,0); run(100);
    quiet.illumination=true; ticks(20); drain();
    CHECK(c.out.panel==PIN_HIGH && SAID(1,0,0x13,0));
    quiet.illumination=false; run(850); CHECK(c.panel_on);
    ticks(100); drain(); CHECK(!c.panel_on && SAID(1,0,0x12,0));
    for(unsigned i=0;i<4;i++) {
        quiet.indicators=(uint8_t)i; ticks(1000); drain();
        CHECK(SAID(1,0,0x17,(uint8_t)(i ? 2*i-1 : 0)));
    }
    quiet.indicators=0;
    /* 97 before 0D uses the internal clock starting at 00:00. */
    SEND(6,0x23,6); SEND(6,0x25,8); SEND(1,0,0x97); run(10); CHECK(!c.panel_on);
    SEND(6,0x23,19); SEND(6,0x25,7); run(10); CHECK(c.panel_on);
    SEND(13,26,1,1,12,0,0); ticks(10); drain();
    CHECK(!c.panel_on && SAID(1,0,0x12,0));
    /* PB11 is ignored while 97 is active. */
    quiet.illumination=true; run(20); CHECK(!c.panel_on);
    quiet.illumination=false; run(1000);
    SEND(6,0x23,11); ticks(10); drain(); CHECK(c.panel_on && SAID(1,0,0x13,0));
    SEND(13,26,1,1,6,59,59); run(1010); CHECK(!c.panel_on);
    /* 0C 0F 01 disables automatic PC13 switching (PB11, 97, reverse); only C7/C6 switch it. */
    SEND(1,0,0x96); SEND(12,15,1);
    quiet.illumination=true; run(20); CHECK(!c.panel_on);
    quiet.illumination=false; run(1000);
    SEND(1,0,0x97); run(10); CHECK(!c.panel_on);
    SEND(1,0,0x96); SEND(1,0,0xC7); run(10); CHECK(c.panel_on);
    SEND(12,0,1); SEND(12,13,0);
    quiet.reverse=true; run(30); CHECK(!c.reverse && !c.camera && c.panel_on);
    SEND(12,0,0); run(30); CHECK(c.camera && c.panel_on && c.out.acc_out==PIN_HIGH);
    quiet.reverse=false; run(1900); CHECK(c.out.acc_out==PIN_HIGH && c.panel_on);
    run(1200); CHECK(c.out.acc_out==PIN_LOW);
    SEND(12,13,1); run(10); CHECK(c.out.acc_out==PIN_HIGH);
    SEND(1,0,0xC6); run(10); CHECK(!c.panel_on);
    /* 7E hold: PA13 mutes 4 s before the hold ends (e.g. ~4 s into an 8 s hold). */
    start(); SEND(1,0,0); SEND(1,0,0x97); run(8000);
    SEND(1,0,0xA0); run(5); CHECK(c.out.mute==PIN_LOW);
    SEND(0x7E,0,0,8); quiet.acc=false; run(3000);
    CHECK(c.acc && c.out.mute==PIN_LOW);
    run(2500); CHECK(c.acc && c.out.mute==PIN_HIGH);
    /* 1 s ignition dip during a 5 s 7E hold still mutes PA13, then lifts ~3.9 s later. */
    quiet.acc=true; run(5000); CHECK(c.out.mute==PIN_LOW);
    SEND(0x7E,0,0,5); quiet.acc=false; run(1000); quiet.acc=true; run(500);
    CHECK(c.acc && c.out.mute==PIN_HIGH);
    run(4000); CHECK(c.out.mute==PIN_LOW);
    /* Fresh ACC drop resets the 5 s hold. */
    quiet.acc=false; run(3000); CHECK(c.acc && c.panel_on && c.out.unmute==PIN_HIGH && c.out.mute==PIN_HIGH);
    quiet.acc=true; run(50); quiet.acc=false; run(4900); CHECK(c.acc);
    ticks(1200); drain(); CHECK(!c.acc && SAID(1,0,0,0x32));
    /* Reports held back while a restarted host comes up must not speed up the 7E delay. */
    for(unsigned offset=100;offset<=1100;offset+=500) {
        start(); SEND(1,0,0); run(8000); SEND(0x7E,0,0,5); run(300);
        SEND(1,0xAA,0x70); run(1500);
        for(unsigned i=0;i<20000 && c.power!=PWR_RUN;++i) tick();
        ticks(offset); CHECK(c.power==PWR_RUN && !c.ready && c.acc);
        quiet.acc=false; ticks(4900); CHECK(c.acc && c.loss_ticks<=5);
        ticks(1700); CHECK(!c.acc);
        quiet.acc=true;
    }
    /* 0C 0B 01 (start-stop): 01 00 00 32 waits until PC13 goes dark. A dip long enough to count still drops PC13. */
    start(); SEND(1,0,0); SEND(1,0,0x97); SEND(12,11,1); run(100);
    acc_lost(); ticks(1000); drain();
    CHECK(!c.acc && c.panel_on && !SAID(1,0,0,0x32));
    ticks(1200); drain(); CHECK(!c.panel_on && SAID(1,0,0,0x32));
    quiet.acc=true; run(2000); SEND(1,0,0); SEND(1,0,0x97); run(100); CHECK(c.panel_on);
    acc_lost(); quiet.acc=true; run(1000); CHECK(c.panel_on);
    run(200); CHECK(!c.panel_on);
    run(1500); CHECK(c.panel_on);
    quiet.acc=true;
}

/* Count framed 01 00 00 00 power notices in the drained TX buffer. */
static unsigned zero_notices(void) {
    unsigned count=0;
    for(unsigned at=0;at+5<=out_length;) {
        unsigned length=(unsigned)out[at+2]<<8|out[at+3];
        if(out[at]!=0x88 || out[at+1]!=0x55 || at+5+length>out_length) break;
        if(length==4 && !memcmp(out+at+4,(const uint8_t[]){1,0,0,0},4)) ++count;
        at+=5+length;
    }
    return count;
}
/* Every amp_state code must agree with the same start-allow predicate that drives PB13. */
static void check_amp_diag(void) {
    const uint8_t *d=diag();
    uint8_t state=d[59];
    bool allowed=audio_amp_start_allowed(&c);
    if(state==AMP_PENDING) CHECK(allowed && c.out.amp!=PIN_HIGH);
    if(state==AMP_INHIBITED) CHECK(!allowed && be(d+62)>0);
    if(state==AMP_IS_ON || state==AMP_WARMING || state==AMP_STOPPING) CHECK(c.out.amp==PIN_HIGH);
    if(state==AMP_IS_OFF) CHECK(c.out.amp!=PIN_HIGH);
}
/* AIP-010/011/012/014/018/020 regression assertions on unified control-plane behavior. */
static void audio_hardening(void) {
    Inputs saved=quiet;
    /* Boot amp-off must not emit EVT_AMP(AMP_POWER) before the amp has been started once. */
    core_init(&c,0,"test"); quiet.acc=true; run(50); drain();
    SEND(0xF3); drain();
    { const uint8_t *p=reply(0xF3,1);
      for(unsigned i=0;i<p[12];++i) CHECK(p[13+4*i+2]!=EVT_AMP);
      check_amp_diag(); }
    /* Real amp start and host stop are still logged in the black box. */
    start(); SEND(1,0,0); SEND(1,0,0x57); run(6600); CHECK(c.out.amp==PIN_HIGH);
    check_amp_diag();
    SEND(1,0,0x56); run(200); CHECK(c.out.amp==PIN_LOW);
    drain(); SEND(0xF3); drain();
    { const uint8_t *p=reply(0xF3,1); bool on=false, host=false;
      for(unsigned i=0;i<p[12];++i) if(p[13+4*i+2]==EVT_AMP) {
          on|=p[13+4*i+3]==AMP_ON; host|=p[13+4*i+3]==AMP_HOST;
      }
      CHECK(on && host); }
    /* AIP-010/011: the shared hold path reports AMP_INHIBITED while the rest timer runs. */
    playing(0); options=(AudioOptions){.amp_rest_ds=20}; set_options();
    SEND(1,0,0x56); run(5); SEND(1,0,0x57); run(1900);
    check_amp_diag(); CHECK(diag()[59]==AMP_INHIBITED);
    quiet.acc=false; run(1000); check_amp_diag();
    quiet.acc=true;
    /* AIP-014: the muted age is clamped to 0x40000000 while the host keeps it muted. */
    start(); SEND(1,0,0xA2); run(1);
    c.now=0x100000u-3; c.audio.muted_up=true; c.audio.muted_at=c.now-0x70000000u;
    run(5); CHECK(age(&c,c.audio.muted_at)==0x40000000u);
    { const uint8_t *d=stats();
      CHECK(((uint32_t)be(d+17)<<16|be(d+19))==0x40000000u); }
    c.audio.muted_up=false;
    /* AIP-018: >= edge triggers with a fired guard survive a skipped exact-millisecond tick. */
    drive(PWR_PROF_STOCK); SEND(1,0,0); SEND(1,0,0x63); run(2); CHECK(c.out.antenna==PIN_HIGH);
    quiet.acc=false; for(unsigned i=0;i<1500 && c.acc;++i) run(1); CHECK(!c.acc && c.off_since);
    c.now=c.off_since+T_OFF_NOTICE+1;
    run(1); CHECK(c.out.antenna==PIN_LOW);
    CHECK(zero_notices()==1); run(20); CHECK(zero_notices()==0);
    quiet.acc=true;
    /* 0x7F grace stays at 1440 min in STOCK and is capped at 30 min once battery protection is enabled. */
    drive(PWR_PROF_STOCK); SEND(0x7F,5,160); run(2);       /* 1440 minutes */
    CHECK(c.off_limit==(uint32_t)((uint16_t)(1440u*60u))*1000u-2000u);
    set(POLICY_AT(flags),PWR_FLAG_SLEEP_ADC|PWR_FLAG_LOW_BATT_DEEP);
    SEND(0x7F,5,160); run(2);
    CHECK(c.off_limit==30u*60000u-2000u);
    quiet=saved;
}

/* All of it, or one half, so that both can run at the same time. */
/* Section 2: centralized host lifecycle, wake authorization, filtered/fresh flash gate,
 * resting filter skip, clock-gap telemetry and the opt-in host prompt. */
static void section2_regressions(void) {
    Inputs saved_q=quiet;
    quiet.acc=true; quiet.supply=140; quiet.illumination=false; quiet.reverse=false;
    quiet.handbrake=false; quiet.light=0xFF; quiet.supply_sampled=false; quiet.supply_failed=false;

    /* Boot -> 01 00 00 -> READY; low supply drops the phase and clears the announce intent. */
    fresh(); drain();
    CHECK(c.power==PWR_RUN && c.host_phase==HOST_BOOTING && !c.ready);
    SEND(1,0,0); tick(); CHECK(c.host_phase==HOST_READY && c.ready);
    quiet.supply=40; run(600);
    CHECK(c.low && c.host_phase==HOST_BOOTING && !c.ready);
    quiet.supply=140; run(2800);
    CHECK(!c.low && c.host_phase==HOST_BOOTING && !c.ready);
    SEND(1,0,0); tick(); CHECK(c.host_phase==HOST_READY && c.ready);

    /* RAP: retained accessory keeps READY; suspend negotiation owns HOST_SUSPENDING. */
    SEND(0xF6,8,PWR_PROF_BALANCED); drain();
    acc_lost(); run(200);
    CHECK(c.power==PWR_RUN && c.host_phase==HOST_READY && c.ready);
    SEND(0xF1,6,VEH_DOOR_DRIVER,0,0); drain();
    run(300); CHECK(c.power==PWR_ASK && c.host_phase==HOST_SUSPENDING && !c.ready);
    /* ACC return from suspend cancels through wake_authorize with ignition priority. */
    c.pm.last_wake_reason=WAKE_CAN_VALID;
    quiet.acc=true;
    for(unsigned t=0;t<40 && c.power!=PWR_WAKE;++t) tick();
    CHECK(c.power==PWR_WAKE && c.pm.last_wake_reason==WAKE_IGNITION && c.host_phase==HOST_OFF && !c.ready);
    run(3000); CHECK(c.power==PWR_RUN && c.host_phase==HOST_BOOTING && !c.ready);
    SEND(1,0,0); tick(); CHECK(c.host_phase==HOST_READY && c.ready);

    /* PA10 wake: PARKED_PA10 during host_wake_hold, BOOTING after settle, READY after 01 00 00. */
    SEND(0xF6,0x0B); drain();
    quiet.acc=false; run(4000); SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x5F); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); run(5200);
    CHECK(c.power==PWR_SLEEP && c.host_phase==HOST_OFF && !c.ready);
    quiet.host_wake=true; tick(); quiet.host_wake=false;
    run(600);
    CHECK(c.power==PWR_RUN && c.pm.host_wake_hold && c.pm.last_wake_reason==WAKE_HOST_SERIAL);
    CHECK(c.host_phase==HOST_PARKED_PA10 && !c.ready);
    quiet.acc=true; run(1300);
    CHECK(!c.pm.host_wake_hold && c.host_phase==HOST_BOOTING && !c.ready);
    SEND(1,0,0); tick(); CHECK(c.host_phase==HOST_READY && c.ready);

    /* Out-of-phase 5F/61/62 log EVT_CLOCK_GAP and increment pm.clock_gaps, without wire changes. */
    uint16_t gaps=c.pm.clock_gaps;
    drain(); SEND(1,0xAA,0x61); SEND(1,0xAA,0x62); ticks(10); drain();
    CHECK(c.pm.clock_gaps==gaps+2 && !SAID(1,0xFC,0xCF,1));
    unsigned gap_events=0;
    for(unsigned i=0;i<c.event_count;++i) if(c.events[i].code==EVT_CLOCK_GAP) ++gap_events;
    CHECK(gap_events==2);
    quiet.acc=false; run(4000); SEND(0x7F,0,3); run(1500); CHECK(c.power==PWR_ASK);
    SEND(1,0xAA,0x62); tick(); CHECK(c.pm.clock_gaps==gaps+3);
    SEND(1,0xAA,0x5F); tick(); CHECK(c.power==PWR_CONFIRM && c.pm.clock_gaps==gaps+3);
    SEND(1,0xAA,0x61); tick(); CHECK(c.power==PWR_SETTLE && c.pm.clock_gaps==gaps+3);
    SEND(1,0xAA,0x62); tick(); CHECK(c.power==PWR_SUSPEND && c.pm.clock_gaps==gaps+3);
    run(5200); CHECK(c.power==PWR_SLEEP && c.host_phase==HOST_OFF);

    /* Resting asleep skips the four non-critical filters, leaving ACC and supply live. */
    for(unsigned i=0;i<1100 && !(c.resting && (c.now&1023u)<500);++i) tick();
    CHECK(c.resting && c.out.sleep && c.power==PWR_SLEEP);
    Debounce il=c.illumination_filter, rv=c.reverse_filter, br=c.brake_filter, lt=c.light_filter;
    quiet.illumination=true; quiet.reverse=true; quiet.handbrake=true; quiet.light=0;
    run(50);
    CHECK(!memcmp(&c.illumination_filter,&il,sizeof il) && !memcmp(&c.reverse_filter,&rv,sizeof rv) &&
          !memcmp(&c.brake_filter,&br,sizeof br) && !memcmp(&c.light_filter,&lt,sizeof lt));
    quiet.supply_sampled=true; quiet.supply=100; tick();
    CHECK(c.pm.adc_filt<140);                    /* Supply sampling still runs while resting. */
    quiet.supply_sampled=false; quiet.supply=140;
    quiet.illumination=false; quiet.reverse=false; quiet.handbrake=false; quiet.light=0xFF;
    quiet.acc=true;
    for(unsigned i=0;i<100 && !c.acc;++i) tick();
    CHECK(c.acc);                                /* ACC debounce still runs while resting. */

    /* core_can_save requires a fresh, filtered supply above the recovery threshold. */
    fresh(); run(30); CHECK(core_can_save(&c));
    c.supply_at=c.now-11u; CHECK(!core_can_save(&c));
    c.supply_at=c.now; CHECK(core_can_save(&c));
    quiet.supply=SUPPLY_LOW+2; run(30);
    CHECK(!c.low && c.pm.adc_filt<power_eff_low_on(&c) && !core_can_save(&c));
    quiet.supply=140; run(30); CHECK(core_can_save(&c));

    /* Opt-in host prompt: at most three, 5 s apart, reset by announce; STOCK emits none. */
    Settings opt=c.set;
    opt.policy.flags|=POLICY_HOST_PROMPT;
    CHECK(settings_valid(&opt));
    fresh(); c.set.policy.flags|=POLICY_HOST_PROMPT; c.pm.ready_prompts=0; c.pm.ready_prompt_at=0;
    for(unsigned t=0;t<21000;++t) {
        if(!(t%1000)) SEND(1,0xAA,0x60);         /* Keep the host alive, but never announce. */
        tick(); if(!(t%50)) drain();
    }
    drain();
    CHECK(c.pm.ready_prompts==3 && c.host_phase==HOST_BOOTING && !c.ready);
    unsigned prompts=0;
    for(unsigned i=0;i<c.event_count;++i) if(c.events[i].code==EVT_HOST_RESTART && !c.events[i].arg) ++prompts;
    CHECK(prompts==3);
    SEND(1,0,0); tick(); CHECK(c.ready && c.pm.ready_prompts==0);
    run(15000); CHECK(c.pm.ready_prompts==0);
    fresh();
    for(unsigned t=0;t<21000;++t) {
        if(!(t%1000)) SEND(1,0xAA,0x60);
        tick(); if(!(t%50)) drain();
    }
    drain();
    CHECK(c.pm.ready_prompts==0 && c.set.policy.flags==0);
    prompts=0;
    for(unsigned i=0;i<c.event_count;++i) if(c.events[i].code==EVT_HOST_RESTART && !c.events[i].arg) ++prompts;
    CHECK(prompts==0);

    quiet=saved_q;
}
static void native_uart(void) {
    start();
    SEND(0xF2); drain();
    uint8_t expected[FRAME_MAX+5], payload[FRAME_MAX]={0x1F,'O','F',1};
    CHECK(out_length>6 && out_length<=FRAME_MAX);
    if(out_length<=6 || out_length>FRAME_MAX) return;
    memcpy(payload+4,out+4,out_length-5);
    unsigned size=pack(expected,payload,out_length-1);
    SEND(0xF7,'O','F',1,0xF2); drain();
    CHECK(out_length==size && !memcmp(out,expected,size));
    SEND(0xF7,'O','F',1); SEND(0xF7,'O','F',2,0xF2); SEND(0xF7,'O','F',1,0xEB,0,1); drain();
    CHECK(!out_length && !c.out.bootloader && !c.native_reply);
    SEND(0xF2); drain();
    CHECK(out_length==size-4 && out[4]==0xF2);
}

static void restart_and_sleep_boundaries(void) {
    Inputs saved=quiet;
    /* First low sample at 8500 or 8800. The debounce timer starts
     * on that sample and expires 500 ticks later. */
    for(unsigned offset=0;offset<=300;offset+=300) {
        start(); SEND(1,0,0); run(4399+offset);
        quiet.acc=false; run(501);
        CHECK(!c.acc && c.off_since==9000+offset);
        run(699); CHECK(c.out.unmute==PIN_LOW);
        quiet.acc=true; run(4200);
        CHECK(c.out.unmute==(offset ? PIN_LOW : PIN_HIGH));
    }
    /* A cold unanswered boot retries after seven seconds. PA13 is
     * already past debug handoff when the replacement host comes up. */
    core_init(&c,0,"retry"); quiet.acc=true; run(8999);
    CHECK(c.power==PWR_RUN && !c.cycles);
    tick(); drain(); CHECK(c.power==PWR_OFF && c.cycles==1);
    CHECK(SAID(1,0,0x17,0) && SAID(1,0,0,0x31) && SAID(1,0,0,0x21));
    run(6800);
    CHECK(c.power==PWR_RUN && c.out.mute==PIN_HIGH);
    CHECK(SAID(1,0,0,0x31) && SAID(1,0,5,0xF2));
    run(200); CHECK(SAID(1,0,0,0x31) && SAID(1,0,6,1));
    playing(0);
    SEND(1,0xAA,0x70);
    drain(); SEND(1,0,0x57); drain();
    CHECK(!SAID(1,0,0x56,1) && c.audio.amp_blocked);
    run(7900);
    CHECK(c.power==PWR_RUN && !c.alive && !c.cycles);
    if(age(&c,c.alive_since)<9999) run(9999-age(&c,c.alive_since));
    CHECK(c.power==PWR_RUN);
    tick(); CHECK(c.power==PWR_OFF && c.cycles==1 && c.out.supply==PIN_LOW);
    run(13699); CHECK(c.power==PWR_RUN && c.cycles==1);
    tick(); CHECK(c.power==PWR_OFF && c.cycles==2);
    run(7000); SEND(1,0xAA,0x60); run(11000);
    CHECK(c.power==PWR_RUN && c.alive && !c.cycles);

    /* From the ready snapshot, ignition low and a completed suspend.
     * Full power-off keeps the key and supply down during the discharge. */
    for(unsigned suspend=0;suspend<2;++suspend) {
        playing(0);
        SEND(0x0A,suspend ? 0x40 : 0,0,0);
        quiet.acc=false; run(31200); SEND(1,0xAA,0x5F); run(100);
        SEND(1,0xAA,0x61); run(3100); SEND(1,0xAA,0x62);
        run(6000); CHECK(c.power==PWR_SLEEP);
        unsigned limit=suspend ? 117300 : 11920;
        CHECK(c.pm.sleep_ms==limit);
        if(age(&c,c.since)<limit) run(limit-1-age(&c,c.since));
        CHECK(c.out.supply==PIN_HIGH);
        tick(); CHECK(c.power==PWR_DEEP && c.out.supply==PIN_LOW);
        quiet.acc=true;
        if(!suspend) {
            run(999); CHECK(c.power==PWR_DEEP && c.out.power_key==PIN_LOW);
            tick();
        } else run(30);
        CHECK(c.power==PWR_WAKE);
    }
    quiet=saved;
}
static void firmware_behavior(void) {
    restart_and_sleep_boundaries();
    Inputs saved=quiet;

    /* Stock consumes retained bytes. Reject each incomplete write atomically. */
    fresh();
    SEND(0x32,0,7,1,9); drain();
    Settings before=c.set;
    SEND(0x32,2,3,17); drain();
    CHECK(!out_length && !memcmp(&before,&c.set,sizeof before));
    SEND(6,0x23,7); drain(); SEND(6,0x24); drain(); CHECK(!out_length);
    SEND(12,1,1); drain(); SEND(12,2); drain(); CHECK(!out_length);
    SEND(0x67,1,2,3); drain();
    const uint8_t bad[]={0x88,0x55,0,4,0x67,4,5,6,0};
    bytes(bad,sizeof bad); drain(); CHECK(!SAID(0x67,4,5,6));
    SEND(0x67,0); drain(); CHECK(!out_length);
    SEND(1,0x20,11); SEND(1,0x30,30); SEND(1,0x31,12); SEND(1,0x32,21); SEND(1,0x33,22);
    CHECK(!memcmp(c.rtc,(uint8_t[]){12,21,22,11,30},5));
    playing(0); SEND(1,0,1); run(1500); SEND(1,0xAA,0x63); run(100);
    SEND(1,0,0); run(200); drain(); SEND(1,0,0x57); drain();
    CHECK(!c.gate && !SAID(1,0,0x56,1));
    fresh();
    uint8_t modes[257]; modes[0]=0x32;
    for(unsigned i=0;i<128;++i) {
        modes[1+2*i]=(uint8_t)(i%18);
        modes[2+2*i]=(uint8_t)(0x80+i);
    }
    send(modes,sizeof modes);
    CHECK(c.set.mode[0]==2 && c.set.mode[17]==(uint8_t)(0x80+125));
    const uint8_t zero[]={0x88,0x55,0,0,0};
    bytes(zero,sizeof zero);
    CHECK(c.set.mode[17]==(uint8_t)(0x80+125) && c.bad_frames>0);
    c.out.bootloader=false; SEND(0xF2,0,1); SEND(0xEB);
    CHECK(!c.out.bootloader);

    /* Run the complete hold in native time. A silent host must not be
     * cycled during the hold, but the normal retry must resume afterwards. */
    fresh(); SEND(1,0x56,0xaa); SEND(1,0x56,0x55); SEND(1,0x56,0x12);
    c.alive=false;
    run(1200000); CHECK(c.host_hold_s==1 && c.power==PWR_RUN && c.out.host_power==PIN_HIGH);
    run(1001); CHECK(!c.host_hold_s && c.power==PWR_OFF && c.out.host_power==PIN_LOW);
    fresh(); SEND(1,0xaa,0x56); SEND(1,0x56,0x55); SEND(1,0x56,0x11);
    CHECK(!c.host_hold_s);
    fresh(); SEND(1,0x56,0xaa); SEND(1,0x56,0x55); SEND(1,0x56,0x11);
    CHECK(c.host_hold_s==1201); run(1000); CHECK(c.host_hold_s==1200);
    SEND(1,0x56,0x12); CHECK(!c.host_hold_s);
    run(2000);
    SEND(1,0x56,0xaa); SEND(1,0x56,0x55); SEND(1,0x56,0x12);
    CHECK(c.host_hold_s==1200);
    c.host_hold_s=1; run(1000); CHECK(!c.host_hold_s);
    SEND(1,0x56,0xaa); SEND(1,0x56,0x55); SEND(1,0x56,0x11);
    CHECK(c.host_hold_s==1201);
    SEND(1,0xaa,0x5a); SEND(1,0xaa,0x5c); CHECK(!c.handshake && !c.reboot);
    SEND(1,0xaa,0x5a); SEND(1,0xaa,0x5b); SEND(1,0xaa,0x5c);
    CHECK(c.reboot && !c.handshake); tick(); CHECK(c.out.unmute==PIN_LOW);
    run(950); CHECK(c.out.host_power==PIN_HIGH);
    run(100); CHECK(c.out.host_power==PIN_LOW && c.out.supply==PIN_LOW);
    playing(0); c.out.unmute=PIN_LOW; c.mute_timer=0;
    SEND(1,0xaa,0x92); CHECK(!c.mute_timer && c.temp_mute_until>=c.now+1000);
    c.temp_mute_until=c.now+2000; SEND(1,0xaa,0x92);
    CHECK(c.temp_mute_until==c.now+2000);
    /* PA13 takeover, source/timer lifts, 0x76 and E7 do not shorten a different mute. */
    start(); SEND(1,0,0); run(10000);
    CHECK(c.out.mute==PIN_HIGH);
    SEND(0x30,1); run(2); CHECK(c.out.mute==PIN_LOW);
    SEND(1,0,0xA2); run(1); CHECK(c.out.mute==PIN_HIGH);
    SEND(0xE7,0,0); run(2); CHECK(c.host_silent && c.out.mute==PIN_HIGH);
    SEND(0xE7,1,0); run(800); CHECK(!c.host_silent && c.out.mute==PIN_HIGH);
    run(350); CHECK(c.out.mute==PIN_LOW);
    playing(0); SEND(1,0,0xA0); run(2);
    SEND(1,0,0x12); run(2); CHECK(c.out.mute==PIN_LOW);
    SEND(1,0,0x1B); run(100); CHECK(c.out.mute==PIN_LOW);
    SEND(1,0,0x10); run(2); CHECK(c.out.mute==PIN_HIGH);
    playing(0); SEND(1,0,0xA0); run(2);
    SEND(1,0xAA,0x71); SEND(0x76,1); run(250);
    CHECK(c.out.mute==PIN_HIGH && diag()[66]==QUIET_TEMP);
    run(500); CHECK(c.out.mute==PIN_HIGH);
    /* Host/session mute state belongs to the session and is torn down with it. */
    SEND(1,0,0xA2); SEND(1,0,0xC5); SEND(1,0xAA,0x70); run(1100);
    CHECK(!c.host_silent && !c.cam_evt);

    /* A quick C5->C4 cancels. Release repeats for nine more scans. */
    playing(0); drain(); SEND(1,0,0xC5); SEND(1,0,0xC4); ticks(20); drain();
    CHECK(!SAID_COUNT(1,0,0x23,2) && !SAID_COUNT(1,0,0x23,3) && !c.cam_host);
    while(c.tick_ms!=c.ind.phase) tick();
    drain(); SEND(1,0,0xC5); ticks(99); drain();
    CHECK(SAID_COUNT(1,0,0x23,3)==1 && !SAID_COUNT(1,0,0x12,0));
    tick(); drain(); CHECK(SAID_COUNT(1,0,0x23,3)==1 && SAID_COUNT(1,0,0x12,0)==1);
    ticks(100); drain(); CHECK(SAID_COUNT(1,0,0x23,3)==1);
    SEND(1,0,0xC4); ticks(10); drain();
    CHECK(!SAID_COUNT(1,0,0x23,2) && SAID_COUNT(1,0,0x12,0)==1);
    ticks(90); drain(); CHECK(SAID_COUNT(1,0,0x23,2)==1);

    ticks(1100); drain(); CHECK(SAID_COUNT(1,0,0x23,2)==9);
    quiet.reverse=true; run(200); quiet.reverse=false; ticks(1100); drain();
    CHECK(SAID_COUNT(1,0,0x23,2)==10);
    quiet.reverse=true; run(200); quiet.reverse=false; run(200);
    quiet.reverse=true; ticks(1000); drain();
    CHECK(!SAID_COUNT(1,0,0x23,2));
    quiet.reverse=false;

    /* DVD/source 0 sends exactly eleven idle frames and only a new host session re-arms it. */
    playing(0); drain(); SEND(1,0,0x10); drain();
    unsigned idle_frames=0;
    for(unsigned i=0;i<130;++i) { ticks(100); drain(); idle_frames+=SAID_COUNT(1,0xA1,0x50,5); }
    CHECK(idle_frames==11);
    SEND(1,0,0); ticks(2000); drain(); CHECK(!SAID(1,0xA1,0x50,5));
    c.ready=false; c.gate=false; c.b91=0; drain(); SEND(1,0,0); ticks(1400); drain();
    CHECK(SAID_COUNT(1,0xA1,0x50,5)==1);
    ticks(2000); drain(); CHECK(SAID(1,0xA1,0x50,5));
    /* Group 1 sub 0x28 maps to 0x5C: standby discards it without the old 02 5A leak. */
    SEND(1,0,0x1C); drain(); SEND(1,1,0x28); ticks(20); drain();
    CHECK(!SAID(1,0xA1,2,0x5A));
#if OPENFYT_TV_IR
    /* Optional stock source-2 TV keys use the 0xEA01 PA11 stream, with C89 and a 200 ms numeric delay. */
    fresh(); SEND(1,0,0x11); SEND(1,2,0xA0); SEND(1,1,0x30); ticks(250);
    CHECK(!c.out.infrared);
    SEND(1,2,0xA2); SEND(1,1,0x30); ticks(199); CHECK(!c.out.infrared);
    ticks(1); CHECK(c.out.infrared==0xAD528057u);
    c.out.infrared=0; SEND(1,1,0x07); ticks(1); CHECK(c.out.infrared==0xF20DEA01u);
#else
    /* Both tuner key paths stay silent. The ordinary E6 tests below still run. */
    fresh(); SEND(1,0,0x11); SEND(1,2,0xA2);
    SEND(1,1,0x30); ticks(250); CHECK(!c.out.infrared);
    SEND(1,1,0x07); ticks(250); CHECK(!c.out.infrared);
#endif

    /* E6 is latest-only: 100 ms normal delay, no corner, immediate C2C corner path. */
    playing(0); SEND(0xE6,0,200,0,100); ticks(20);
    SEND(0xE6,0x01,0x2C,0,100); ticks(79); CHECK(!c.out.infrared);
    ticks(21); CHECK(c.out.infrared==0x355F55AAu); c.out.infrared=0;
    SEND(0xE6,0,200,0,100); ticks(20); SEND(0xE6,0,50,0,50); ticks(100);
    CHECK(!c.out.infrared);
    SEND(1,0,0x77); run(50); SEND(0xE6,0,50,0,50); ticks(1);
    CHECK(c.out.infrared);

    /* Only assertions are immediate. Release waits for the periodic report. */
    fresh(); quiet.indicators=1; run(350); drain(); CHECK(!SAID(1,0,0x17,1));
    quiet.indicators=0; run(1200); drain(); quiet.indicators=1;
    for(unsigned i=0;i<800 && !c.ind.act[0];++i) tick();
    drain(); CHECK(c.ind.act[0] && SAID_COUNT(1,0,0x17,1)==1);
    quiet.indicators=0;
    for(unsigned i=0;i<1500 && c.ind.act[0];++i) tick();
    drain(); CHECK(!c.ind.act[0] && SAID_COUNT(1,0,0x17,0)==0);
    ticks(1200); drain(); CHECK(SAID(1,0,0x17,0));
    fresh(); while((c.tick_ms+1)%100!=c.ind.phase) tick();
    quiet.indicators=3; tick(); ticks(20); quiet.indicators=0; ticks(20); drain();
    CHECK(!SAID(1,0,0x17,5));
    while((c.tick_ms+1)%100!=c.ind.phase) tick();
    quiet.indicators=3; tick(); ticks(30); drain(); CHECK(SAID(1,0,0x17,5));
    c.ind.act[0]=1; c.ind.rep[0]=0;
    while((c.tick_ms+1)%100!=c.ind.phase) tick();
    quiet.indicators=3; tick(); ticks(30); drain();
    CHECK(!SAID(1,0,0x17,5));              /* A lower-priority transition is deduplicated. */
    c.ind.act[0]=c.ind.rep[0]=0;
    quiet.indicators=0;
    for(unsigned i=0;i<1000 && c.ind.act[2];++i) tick();
    drain(); CHECK(!c.ind.act[2] && SAID_COUNT(1,0,0x17,0)==0);

    /* PA13 follows the host scan even when startup shifts it off tick zero. */
    fresh(); c.tick_ms=98; c.ind.phase=8; c.mute_timer=2;
    ticks(9); CHECK(c.mute_timer==2); tick(); CHECK(c.mute_timer==1);
    ticks(99); CHECK(c.mute_timer==1); tick(); CHECK(!c.mute_timer);

    /* Stock E4/74 state uses one physical BEC/BB4 byte and the source-0 C77 proxy. */
    fresh(); SEND(1,0,0); SEND(1,0,0x10);
    c.e4_cc=false; c.mute_timer=0; c.mute_armed=false;
    SEND(0xE4,0xCC,2,0,0,0);
    CHECK(c.mute_timer==10 && c.mute_armed);
    c.e4_cc=true; SEND(0xE4,0xCC,8,0,0,0); CHECK(!c.e4_cc);
    c.player_flags=0; c.mute_timer=0; SEND(0x74,5,1); CHECK(c.player_flags==4 && c.mute_timer==10);
    SEND(0x74,5,2); CHECK(c.player_flags==8);
    SEND(1,0,0x17); SEND(0x74,5,1); SEND(0x74,6,2,1); SEND(0x0B,2,1);
    drain(); SEND(1,0,0x1A); drain(); CHECK(SAID(1,0,0xFD,0xB4));
    SEND(0x74,3,0,1); CHECK(c.player_flags==0x34);
    SEND(0x0B,2,1); SEND(0x74,3,0,1); CHECK(c.player_flags==0xB4);
    SEND(0x74,1,1); SEND(0x74,6,3); CHECK(c.player_flags==0xB4);
    SEND(0x74,1,1,0); CHECK(c.player_flags==0x34);
    SEND(1,0,0x12); SEND(1,0,0x1A); CHECK(c.player_flags==0x82 && !c.player_track && !c.player_time);

    /* The former (flags & 0xC2) == 2 predicate excludes 05 and 07.
     * Other sources remember the state without arming the timer. */
    for(unsigned src=0;src<2;++src) for(unsigned old=0;old<2;++old) {
        for(unsigned v=0;v<256;++v) {
            bool active=v==2 || v==3 || v==4 || v==6 || v==0x0D;
            bool edge=!src && active!=(old!=0);
            c.source=(uint8_t)src; c.e4_cc=old!=0; c.mute_timer=0; c.mute_armed=false;
            SEND(0xE4,0xCC,(uint8_t)v,0,0,0);
            CHECK(c.dvd_playing==(active || v==5 || v==7));
            CHECK(c.e4_cc==active);
            CHECK(c.mute_timer==(edge && active ? 10 : 0));
            CHECK(c.mute_armed==edge);
        }
    }

    /* M17: the 2501 counter wakes below 11; the 11th wake and 4320-minute cuts stay asleep. */
    fresh(); c.power=PWR_SLEEP; c.out.sleep=true; c.acc=false; c.out.supply=PIN_HIGH;
    quiet.acc=false; quiet.host_wake=false; quiet.light=100; c.pm.sleep_ms=T_DEEP;
    quiet.light=255; quiet.host_armed=false;
    run(26000);
    CHECK(c.power==PWR_SLEEP && !c.sleep_r6 && !c.pm.host_wakes);
    quiet.host_armed=true; quiet.light=100;
    c.sleep_r6=399; c.sleep_lo=199; c.tick_ms=9; tick();
    CHECK(!c.sleep_r6 && !c.sleep_lo);
    c.sleep_r6=399; c.sleep_lo=0; quiet.light=200; c.tick_ms=9; tick();
    CHECK(c.sleep_r6==400 && !c.sleep_lo);
    fresh(); c.power=PWR_SLEEP; c.out.sleep=true; c.acc=false; c.out.supply=PIN_HIGH;
    quiet.acc=false; quiet.host_armed=true; quiet.light=200; c.pm.sleep_ms=T_DEEP; c.sleep_r6=2500; c.tick_ms=9; tick();
    CHECK(c.power==PWR_WAKE && c.pm.host_wakes==1);
    fresh(); c.power=PWR_SLEEP; c.out.sleep=true; c.acc=false; c.out.supply=PIN_HIGH;
    quiet.acc=false; quiet.host_wake=true; c.pm.host_wakes=10; c.pm.sleep_ms=T_DEEP; tick();
    CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_LOW && c.pm.sleep_end==SHUT_WAKE_LOOP);
    fresh(); c.power=PWR_SLEEP; c.out.sleep=true; c.acc=false; c.out.supply=PIN_HIGH;
    quiet.acc=false; quiet.host_wake=false; c.parked_min=4320; c.pm.sleep_ms=T_DEEP; tick();
    CHECK(c.power==PWR_SLEEP && c.out.supply==PIN_LOW && c.pm.sleep_end==SHUT_MAX_PARK);
    c.parked_min=4319; quiet.acc=true; tick(); CHECK(c.parked_min==4319);

    /* 7F delays are capped before they are stored, including while ACC is already off. */
    fresh(); power_policy_profile(&c.set.power_cfg,PWR_PROF_BALANCED);
    acc_lost(); SEND(0x7F,5,0xA0); run(5000); CHECK(c.acc_off_min==30);
    quiet.acc=true; run(100); acc_lost();
    CHECK(!c.acc_off_min && c.off_limit==(uint32_t)(30u*60u)*1000u-2000u);

    /* F5 auto-baud persists; the stock 0x67 override remains RAM-only. */
    Settings baud=c.set; settings_default(&baud); baud.baud[0]=0; baud.baud[1]=0x4B; baud.baud[2]=0;
    core_init(&c,&baud,"baud"); CHECK(c.bus_baud==19200);
    SEND(0x67,0,0x96,0); CHECK(c.bus_baud==38400 && c.set.baud[1]==0x4B);
    core_init(&c,&c.set,"baud"); CHECK(c.bus_baud==19200);

    /* Failed writes preserve the user's dirty timestamp and retry only after bounded backoff. */
    fresh(); SEND(1,0,0); SEND(0x0B,5,2); c.out.save=false; uint32_t dirty_at=c.dirty_at;
    core_saved(&c,false); CHECK(c.dirty && c.dirty_at==dirty_at);
    run(T_SAVE_RETRY-1); CHECK(!c.out.save && c.dirty);
    tick(); CHECK(c.out.save);
    c.save_failures=SAVE_RETRIES+1; c.saved_at=c.now; c.dirty=true; c.out.save=false;
    run(T_SAVE_RETRY_SLOW-1); CHECK(!c.out.save);
    tick(); CHECK(c.out.save);
    fresh(); SEND(0x0B,5,1); tick(); CHECK(c.out.save);

    quiet=saved;
}

int main(int argc, char **argv) {
    if(argc>1 && !strcmp(argv[1],"platform")) {
        platform_outputs();
        platform_supply();
        if(failures) printf("%d failures\n",failures); else puts("platform: ok");
        return failures!=0;
    }
    bool power=argc<2 || !strcmp(argv[1],"power"), rest=argc<2 || !strcmp(argv[1],"rest");
    bool behavior=argc>1 && !strcmp(argv[1],"behavior");
    if(behavior) firmware_behavior();
    if(rest) { packed_fields(); short_commands(); }
    if(power) { power_mgr_tests(); calibrated_limits(); coupled_settings(); sleep_and_wake_state(); low_samples_asleep(); retained_sound(); phase3_hardening(); power_drives(); power_hardening(); section2_regressions(); }
    if(rest) {
        native_uart(); suspend_frames(); stock_options(); audio_state(); audio_boundaries(); amp_gate(); sound_options(); audio_history(); source_map(); audio_soak();
        audio_regressions(); audio_hardening(); hardening(); clear_counters(); report_rotation(); fallback_ack();
        link_rules(); limits(); power_rules(); sound_and_lines(); storage(); start(); hostile_input(); extensions(); host_outputs(); amplifier(); muting();
        adapter_framing(); adapter_load(); adapter_filter(); adapter_commands(); adapter_extended(); more_host_commands(); regressions();
        night_panel_rule();
    }
    if(failures) printf("%d failures\n",failures); else puts("core and storage: ok");
    return failures!=0;
}
