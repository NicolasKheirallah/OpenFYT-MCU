/* Conversion of the original firmware's settings, on synthetic pages built from the
 * layout in app/import.h, and the first save into the replacement's own log. */
#include <stdio.h>
#include <stddef.h>
#include <string.h>
#include "import.h"
#include "store.h"
#include "crc.h"

static int failures;
#define CHECK(x) do { if(!(x)) { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,#x); } } while(0)

/* One buffer for both areas: the replacement's log, then the original's pages. */
enum { OWN=STORE_PAGES*STORE_PAGE, GAP=STOCK_BASE-STORE_BASE, SIZE=GAP+STOCK_PAGES*STOCK_PAGE };
static uint8_t flash[SIZE];
static unsigned reads;
static int budget=-1;                            /* Flash operations before the power fails. */
uint32_t flash_read(uint32_t a) {
    uint32_t v=0; ++reads;
    CHECK(a%4==0 && a>=STORE_BASE && a-STORE_BASE<SIZE);
    if(a>=STORE_BASE && a-STORE_BASE<SIZE) memcpy(&v,flash+(a-STORE_BASE),4);
    return v;
}
static bool spend(void) { if(!budget) return false; if(budget>0) --budget; return true; }
bool flash_erase(uint32_t a) {
    CHECK(a>=STORE_BASE && a-STORE_BASE<OWN);    /* Never the original's pages. */
    if(!spend()) return false;
    memset(flash+(a-STORE_BASE),0xFF,STORE_PAGE); return true;
}
bool flash_program(uint32_t a, uint32_t v) {
    CHECK(a>=STORE_BASE && a-STORE_BASE<OWN);
    if(!spend()) return false;
    memcpy(flash+(a-STORE_BASE),&v,4); return true;
}

/* -- Synthetic original pages ----------------------------------------- */
enum { TABLE=248, KEYS_STORED=124 };
static void word(unsigned page, unsigned at, uint32_t v) { memcpy(flash+GAP+page*STOCK_PAGE+at*4,&v,4); }
static uint32_t record(const uint8_t *t, unsigned k) { return (uint32_t)k<<16|(uint32_t)t[2*k]<<8|t[2*k+1]; }
static void header(unsigned page, uint32_t first, uint32_t second) { word(page,0,first); word(page,1,second); }
static void write_page(unsigned page, const uint8_t *t) {
    header(page,0xEEEE,0);
    for(unsigned k=0;k<KEYS_STORED;++k) word(page,2+k,record(t,k));
}
static void sample_table(uint8_t *t) {
    memset(t,0xFF,TABLE);
    t[0]=0xFF&~LINE_ANTENNA; t[1]=t[2]=t[6]=0;
    t[3]=0x55; t[4]=0x08; t[5]=0x01;
    /* Steering: six channels of 18 keys from offset 7. */
    for(unsigned ch=0;ch<6;++ch) t[7+18*ch+4]=(uint8_t)(0x40+ch);
    t[7+18*2+0]=0x80; t[7+18*5+17]=0x20;
    memset(t+115,0,36); t[151]=0x12; t[152]=0x34; t[153]=5;
    t[154]=7; t[155]=0x21; t[156]=0x22; t[157]=0x23;
    t[158]=77; t[159]=2;
    t[160]=0x38; t[161]=9;                       /* Panel: level and key id, row 0. */
    t[188]=0x90; t[189]=12; t[214]=0x30; t[215]=0;
    t[216]=t[217]=0; t[218]=0x11; t[219]=0x40;
    t[220]=7; t[221]=59; t[222]=6; t[223]=30;
    for(unsigned k=0;k<KEYS;++k) t[224+k]=0;
    t[224+3]=2; t[224+17]=6;
    t[242]=t[243]=0; t[244]=t[245]=0x56; t[246]=t[247]=0;
}
static void sample_settings(Settings *s) {
    settings_default(s);
    s->lines=LINE_AMP|LINE_TOGGLE|LINE_HANDBRAKE|LINE_PANEL;   /* Stock bit 2 is inverted: beep enabled. */
    s->mask=0x55; s->bits[0]=0x08; s->bits[1]=0x01;
    for(unsigned ch=0;ch<6;++ch) s->steering[4][ch]=(uint8_t)(0x40+ch);
    s->steering[0][2]=0x80; s->steering[17][5]=0x20;
    s->protocol[0]=0x12; s->protocol[1]=0x34; s->can_opt=5;
    s->tuple[0]=7; s->tuple[1]=0x21; s->tuple[2]=0x22; s->tuple[3]=0x23;
    s->vcom=77; s->avdd=2;
    s->panel[0][0][0]=0x38; s->panel[0][0][1]=9;
    s->panel[1][0][0]=0x90; s->panel[1][0][1]=12; s->panel[1][13][0]=0x30; s->panel[1][13][1]=0;
    s->threshold[0]=0x11; s->threshold[1]=0x40;
    s->window[0]=7; s->window[1]=59; s->window[2]=6; s->window[3]=30;
    s->mode[3]=2; s->mode[17]=6;
}
static void blank(void) { memset(flash,0xFF,sizeof flash); store_invalidate(); budget=-1; }
static Settings got, expect, plain;
static bool imports(void) { memset(&got,0xA5,sizeof got); return import_stock(&got); }
static bool same(const Settings *a) { return !memcmp(a,&got,sizeof got); }
static void with(const uint8_t *t) { blank(); write_page(2,t); }

static void conversion(void) {
    uint8_t t[TABLE]; sample_table(t); sample_settings(&expect);
    for(unsigned p=0;p<STOCK_PAGES;++p) { blank(); write_page(p,t); CHECK(imports() && same(&expect)); }
    /* The last record of a key counts. */
    with(t); word(2,2+KEYS_STORED,(uint32_t)79<<16|10<<8|3); CHECK(imports() && got.vcom==10 && got.avdd==3);
    with(t); word(2,127,(uint32_t)79<<16|10<<8|3); CHECK(!imports());          /* After a gap: damage. */
    /* The original resets chunk A when an update marker is pending before importing. */
    Settings updated=expect;
    updated.bits[1]=0x20; updated.tuple[0]=2; updated.tuple[1]=updated.tuple[2]=0; updated.tuple[3]=0xFF;
    updated.threshold[0]=updated.threshold[1]=0;
    t[244]=0xA9; with(t); CHECK(imports() && !memcmp(&got,&updated,sizeof got));
    t[244]=0x56;
    t[0]&=~0x04; with(t); CHECK(imports() && (got.lines&LINE_BEEP_OFF));   /* Stock bit 2 clear: beep off. */
    t[0]|=0x04; t[244]=0xA9; with(t); CHECK(imports() && !memcmp(&got,&updated,sizeof got));
    t[244]=0x56; with(t); CHECK(imports() && same(&expect));
    /* A page whose first word was never written is in force too. */
    with(t); header(2,UINT32_MAX,0); CHECK(imports() && same(&expect));
}
static void rejected(void) {
    uint8_t t[TABLE]; sample_table(t); settings_default(&plain);
#define NOTHING CHECK(!imports() && same(&plain))
    blank(); NOTHING;                                                       /* Erased. */
    with(t); header(2,0xEEEE,UINT32_MAX); NOTHING;                          /* Still being filled. */
    with(t); header(2,0xEEEE,0x1234); NOTHING;
    with(t); header(2,0x1234,0); NOTHING;
    with(t); write_page(5,t); NOTHING;                                      /* Two in force. */
    with(t); word(2,2+124,(uint32_t)124<<16); NOTHING;                      /* No such key. */
    with(t); word(2,2+40,UINT32_MAX); NOTHING;                              /* Gap. */
    t[244]=0x12; with(t); NOTHING;                                          /* Other version. */
    sample_table(t); with(t); word(2,2+122,record(t,0)); NOTHING;           /* No marker. */
    t[245]=0xA9; with(t); NOTHING;
    sample_table(t); t[244]=t[245]=0xA9; with(t); NOTHING;
    blank(); header(2,0xEEEE,0); NOTHING;
}
static void partial(void) {
    uint8_t t[TABLE]; sample_table(t);
    t[0]=0xFF; with(t); CHECK(imports()); CHECK(got.lines==(LINE_AMP|LINE_ANTENNA|LINE_TOGGLE|LINE_HANDBRAKE|LINE_PANEL)); sample_table(t);
    /* Values out of range fall back one field or one group at a time. */
    t[158]=101; t[159]=4; t[220]=30; t[221]=60; t[222]=40; t[224+3]=7;
    with(t); CHECK(imports()); CHECK(settings_valid(&got));
    CHECK(got.vcom==50 && got.avdd==0 && got.window[0]==23 && got.window[1]==59 && got.window[2]==23 && got.window[3]==30);
    CHECK(got.mode[3]==7 && got.mode[17]==6 && got.mask==0x55);
    /* Only the records that exist count, and a steering key needs all six. */
    sample_table(t); blank(); header(2,0xEEEE,0);
    unsigned at=2;
    for(unsigned k=0;k<KEYS_STORED;++k) if(k!=(7+18*3+4)/2 && k!=1 && k!=2 && k!=79) word(2,at++,record(t,k));
    CHECK(imports()); CHECK(got.mask==0x40 && got.bits[0]==0 && got.bits[1]==0x20);
    CHECK(got.vcom==50 && got.avdd==0);
    for(unsigned ch=0;ch<6;++ch) CHECK(got.steering[4][ch]==0xFF);
    CHECK(got.steering[0][2]==0x80 && got.panel[0][0][1]==9);
    /* Two ids at nearly one level cannot be told apart. */
    sample_table(t); t[162]=0x3C; t[163]=5; t[164]=0x80; t[165]=6; t[166]=0x82; t[167]=6;
    with(t); CHECK(imports());
    CHECK(got.panel[0][0][1]==0xFF && got.panel[0][0][0]==0xFF && got.panel[0][1][1]==0xFF);
    CHECK(got.panel[0][2][1]==6 && got.panel[0][3][1]==6 && got.panel[1][0][1]==12);
    /* A free id means a free slot whatever the level byte says. */
    sample_table(t); t[161]=0xFF; with(t); CHECK(imports() && got.panel[0][0][0]==0xFF);
}
static void steering_option(void) {
    uint8_t t[248]; sample_table(t);
    t[6]=1; with(t); CHECK(imports()); CHECK(got.lines&LINE_STEER_OPT);
    t[6]=0xFF; with(t); CHECK(imports()); CHECK(!(got.lines&LINE_STEER_OPT));
}
static void interrupted_stock_save(void) {
    uint8_t t[TABLE], u[TABLE]; sample_table(t); sample_settings(&expect);
    /* The original copies to the next page, erases the old one, then puts the copy in force. */
    for(unsigned n=0;n<=KEYS_STORED;++n) {
        with(t); header(3,0xEEEE,UINT32_MAX);
        for(unsigned k=0;k<n;++k) word(3,2+k,record(t,k));
        CHECK(imports() && same(&expect));
    }
    /* The pending change is copied first. */
    memcpy(u,t,TABLE); u[158]=11; with(t); header(3,0xEEEE,UINT32_MAX); word(3,2,record(u,79));
    CHECK(imports() && same(&expect));
    /* A complete copy that disagrees in more places: the old page was partly erased. */
    with(t); header(3,0xEEEE,UINT32_MAX);
    for(unsigned k=0;k<KEYS_STORED;++k) word(3,2+k,record(t,k));
    memcpy(u,t,TABLE); u[11]|=0x0F; u[160]|=0x40;
    for(unsigned k=0;k<KEYS_STORED;++k) word(2,2+k,record(u,k));
    settings_default(&plain); CHECK(!imports() && same(&plain));
    /* Old page gone and copy not yet in force: the original would discard it, and so do we. */
    blank(); write_page(3,t); header(3,0xEEEE,UINT32_MAX); CHECK(!imports() && same(&plain));
}
static uint32_t seed;
static uint32_t rnd(void) { seed^=seed<<13; seed^=seed>>17; seed^=seed<<5; return seed; }
static void damaged(void) {
    uint8_t t[TABLE]; sample_table(t); settings_default(&plain);
    unsigned accepted=0;
    for(uint32_t n=1;n<=60000;++n) {
        seed=n*2654435761u|1;
        blank();
        unsigned kind=n%4;
        if(kind==0) for(unsigned i=GAP;i<SIZE;++i) flash[i]=(uint8_t)rnd();
        else {
            write_page(rnd()%STOCK_PAGES,t);
            unsigned page=0; while(flash[GAP+page*STOCK_PAGE]==0xFF) ++page;
            uint8_t *p=flash+GAP+page*STOCK_PAGE;
            if(kind==1) for(unsigned i=1+rnd()%8;i;--i) p[rnd()%STOCK_PAGE]^=(uint8_t)(1u<<rnd()%8);
            if(kind==2) for(unsigned k=0;k<KEYS_STORED;++k) if(k!=122) { uint32_t v=(uint32_t)k<<16|(rnd()&0xFFFF); memcpy(p+8+k*4,&v,4); }
            if(kind==3) { unsigned from=rnd()%STOCK_PAGE; memset(p+from,0xFF,STOCK_PAGE-from); }
        }
        uint8_t before[SIZE]; memcpy(before,flash,SIZE);
        reads=0;
        bool ok=imports();
        CHECK(reads<1000);
        CHECK(settings_valid(&got));
        CHECK(ok || same(&plain));
        CHECK(!memcmp(before,flash,SIZE));
        accepted+=ok;
    }
    CHECK(accepted>10000);
}
/* What the board does at start-up, with the save that follows. */
static bool start(Settings *s) {
    if(store_load(s)==STORE_EMPTY && store_blank()) return import_stock(s);
    return false;
}
static void first_save(void) {
    uint8_t t[TABLE]; sample_table(t); sample_settings(&expect);
    int cut=0;
    for(;;++cut) {
        with(t); budget=cut;
        CHECK(start(&got) && same(&expect));
        StoreStatus saved=store_save(&got);
        budget=-1;                               /* Next start. */
        if(start(&got)) { CHECK(same(&expect) && saved!=STORE_OK); CHECK(store_save(&got)==STORE_OK); }
        CHECK(store_load(&got)==STORE_OK && same(&expect) && !store_blank());
        if(saved==STORE_OK) break;
    }
    CHECK(cut>(int)offsetof(Settings,macros)/4);
    /* Later changes stay, although the original data is still there. */
    Settings changed=expect; changed.vcom=5; CHECK(store_save(&changed)==STORE_OK);
    CHECK(!start(&got)); CHECK(store_load(&got)==STORE_OK && got.vcom==5);
    /* Records of another version, or unusable ones, also block the import. */
    with(t); CHECK(store_blank()); CHECK(store_save(&expect)==STORE_OK);
    Settings bad=expect; bad.vcom=200; CHECK(store_save(&bad)==STORE_OK);
    CHECK(store_load(&got)==STORE_OK && same(&expect) && !store_blank());
    with(t); CHECK(store_save(&bad)==STORE_OK);
    CHECK(store_load(&got)==STORE_FAILED && !store_blank());
    changed.macros[0]=(Macro){1,TRIGGER_SHORT,MACRO_MUTE,0};
    CHECK(store_save(&changed)==STORE_OK && store_load(&got)==STORE_OK);
    CHECK(!memcmp(&got,&changed,sizeof got));
    with(t); CHECK(store_save(&expect)==STORE_OK);
    uint32_t head, crc=UINT32_MAX; memcpy(&head,flash+4,4); head+=1u<<16; memcpy(flash+4,&head,4);
    for(unsigned i=4;i<12+offsetof(Settings,macros);++i) crc=crc_byte(crc,flash[i]);
    crc=~crc; memcpy(flash+12+offsetof(Settings,macros),&crc,4);
    store_invalidate();
    CHECK(store_load(&got)==STORE_EMPTY && !store_blank());
    /* A record cut short is not a record. */
    with(t); budget=5; (void)store_save(&expect); budget=-1; CHECK(store_blank());
}

/* Asleep the board takes no samples, so the last reading repeats. It must not end a low
 * supply, or the imported settings would be written on a reading of unknown age. */
static void asleep(void) {
    static Core c;
    core_init(&c,0,"test");
    const Inputs stale={.supply=0xFF, .light=0xFF, .panel={0xFF,0xFF}, .knob=0xFF,
                        .steering={0xFF,0xFF,0xFF,0xFF,0xFF,0xFF}};
    c.power=PWR_SLEEP; c.out.sleep=true; c.low=true; c.dirty=true;
    bool saved=false;
    for(unsigned i=0;i<5000;++i) { c.supply_at=c.now; core_tick(&c,&stale); saved|=c.out.save; }
    CHECK(!saved && c.low && c.dirty);
    /* Awake again, fresh samples count, and the save follows. */
    c.out.sleep=false; c.power=PWR_HOST; c.since=c.now;
    for(unsigned i=0;i<1100;++i) { c.supply_at=c.now; core_tick(&c,&stale); saved|=c.out.save; }
    CHECK(!saved && c.low);
    for(unsigned i=0;i<200;++i) { c.supply_at=c.now; core_tick(&c,&stale); saved|=c.out.save; }
    CHECK(saved && !c.low && !c.dirty);
}

int main(void) {
    conversion(); rejected(); partial(); steering_option(); interrupted_stock_save(); damaged(); first_save(); asleep();
    printf("import: %d failure(s)\n",failures);
    return failures ? 1 : 0;
}
