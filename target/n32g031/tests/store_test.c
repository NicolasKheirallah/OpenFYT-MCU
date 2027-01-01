/* Focused settings-log safety tests: legacy migration, foreign records and abrupt cuts. */
#include <setjmp.h>
#include <stddef.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include "crc.h"
#include "store.h"

static int failures;
#define CHECK(x) do { if(!(x)) { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,#x); } } while(0)

enum {
    FLASH_BASE=STORE_LEGACY_LAST,
    FLASH_SIZE=STORE_BASE+STORE_PAGES*STORE_PAGE-FLASH_BASE,
    STORE_MAGIC=0x31535946,
};
static uint8_t flash[FLASH_SIZE];
static int operations, programs, erases, cut_at=-1;
static bool torn;
static jmp_buf power_cut;

static unsigned byte_of(uint32_t address) {
    if(address<FLASH_BASE || address+4>FLASH_BASE+sizeof flash || address&3) {
        printf("outside: %#x\n",(unsigned)address);
        exit(1);
    }
    return (unsigned)(address-FLASH_BASE);
}
static uint32_t read_word(uint32_t address) {
    uint32_t value;
    memcpy(&value,flash+byte_of(address),4);
    return value;
}
static void write_word(uint32_t address, uint32_t value) {
    memcpy(flash+byte_of(address),&value,4);
}
uint32_t flash_read(uint32_t address) { return read_word(address); }
bool flash_program(uint32_t address, uint32_t value) {
    unsigned at=byte_of(address);
    CHECK(address>=STORE_BASE && address<STORE_BASE+STORE_PAGES*STORE_PAGE);
    CHECK(read_word(address)==0xFFFFFFFFu);
    if(operations++==cut_at) {
        if(torn) write_word(address,value|0xFFFF0000u);
        longjmp(power_cut,1);
    }
    ++programs;
    memcpy(flash+at,&value,4);
    return true;
}
bool flash_erase(uint32_t address) {
    unsigned at=byte_of(address);
    CHECK(address>=STORE_BASE && address<STORE_BASE+STORE_PAGES*STORE_PAGE);
    CHECK(address%STORE_PAGE==0);
    if(operations++==cut_at) {
        if(torn) for(unsigned i=0;i<STORE_PAGE;i+=3) flash[at+i]=0xFF;
        longjmp(power_cut,1);
    }
    ++erases;
    memset(flash+at,0xFF,STORE_PAGE);
    return true;
}

static void blank(void) {
    memset(flash,0xFF,sizeof flash);
    operations=programs=erases=0;
    cut_at=-1;
    store_invalidate();
}
static void defaults(Settings *settings, uint8_t vcom) {
    settings_default(settings);
    settings->vcom=vcom;
    settings->avdd=2;
    settings->lines=LINE_AMP|LINE_PANEL;
    settings->steering[0][0]=(uint8_t)(0x30+vcom%8);
}
static void record(uint32_t base, const Settings *settings, uint32_t version, uint32_t sequence) {
    unsigned size=sizeof *settings;
    uint32_t crc=UINT32_MAX;
    memset(flash+byte_of(base),0xFF,STORE_PAGE);
    write_word(base,STORE_MAGIC);
    write_word(base+4,(version<<16)|size);
    write_word(base+8,sequence);
    memcpy(flash+byte_of(base+12),settings,size);
    for(unsigned i=4;i<12+size;i+=1) crc=crc_byte(crc,flash[byte_of(base)+i]);
    write_word(base+12+size,~crc);
}

static void legacy(void) {
    Settings expected, got;
    uint8_t saved[STORE_PAGE];
    defaults(&expected,37);

    blank();
    record(STORE_LEGACY_LAST,&expected,STORE_VERSION,7);
    CHECK(store_load_legacy(&got)==STORE_OK && !memcmp(&got,&expected,sizeof got));
    CHECK(store_load(&got)==STORE_EMPTY);
    memcpy(saved,flash,STORE_PAGE);
    expected.vcom=38;
    CHECK(store_save(&expected)==STORE_OK);
    CHECK(!memcmp(saved,flash,STORE_PAGE));       /* The E600 fallback is never an overwrite target. */
    CHECK(store_load(&got)==STORE_OK && !memcmp(&got,&expected,sizeof got));

    blank();
    record(STORE_LEGACY_LAST,&expected,STORE_VERSION,8);
    flash[offsetof(Settings,vcom)+12]^=1;         /* E600 starts at flash offset zero. */
    CHECK(store_load_legacy(&got)==STORE_EMPTY);   /* Bad CRC is not a record. */

    blank();
    defaults(&expected,200);
    record(STORE_LEGACY_LAST,&expected,STORE_VERSION,9);
    CHECK(store_load_legacy(&got)==STORE_FAILED);

    blank();
    defaults(&expected,41);
    record(STORE_LEGACY_LAST,&expected,STORE_VERSION+1,10);
    CHECK(store_load_legacy(&got)==STORE_OK && !memcmp(&got,&expected,sizeof got));
}

static void foreign(void) {
    Settings foreign_settings, current, replacement, got;
    defaults(&foreign_settings,44);
    defaults(&current,55);
    defaults(&replacement,66);
    uint8_t before[FLASH_SIZE];

    blank();
    record(STORE_BASE,&foreign_settings,STORE_VERSION+1,100);
    record(STORE_BASE+STORE_PAGE,&current,STORE_VERSION,2);
    store_invalidate();
    CHECK(store_load(&got)==STORE_OK && !memcmp(&got,&current,sizeof got));
    memcpy(before,flash,sizeof flash);
    operations=0;
    CHECK(store_save(&replacement)==STORE_FOREIGN);
    CHECK(operations==0 && !memcmp(before,flash,sizeof flash));

    blank();
    record(STORE_BASE,&foreign_settings,STORE_VERSION+1,100);
    memcpy(before,flash,sizeof flash);
    store_invalidate();
    CHECK(store_load(&got)==STORE_EMPTY);
    CHECK(store_load_foreign(&got)==STORE_OK && !memcmp(&got,&foreign_settings,sizeof got));
    CHECK(store_save(&replacement)==STORE_OK);
    CHECK(!memcmp(before,flash,STORE_PAGE));       /* The readable foreign page was the loaded page. */
    CHECK(store_load(&got)==STORE_OK && !memcmp(&got,&replacement,sizeof got));

    blank();
    record(STORE_BASE,&foreign_settings,STORE_VERSION+1,100);
    record(STORE_BASE+STORE_PAGE,&current,STORE_VERSION+1,99);
    store_invalidate();
    CHECK(store_load(&got)==STORE_EMPTY);
    CHECK(store_load_foreign(&got)==STORE_OK && !memcmp(&got,&foreign_settings,sizeof got));
    memcpy(before,flash,sizeof flash);
    operations=0;
    CHECK(store_save(&replacement)==STORE_FOREIGN);
    CHECK(operations==0 && !memcmp(before,flash,sizeof flash));
}

static void cuts(const Settings *older, const Settings *latest, const Settings *next,
                 unsigned loaded_page) {
    uint8_t saved[FLASH_SIZE], loaded[STORE_PAGE];
    unsigned total;
    blank();
    record(STORE_BASE,older,STORE_VERSION,1);
    record(STORE_BASE+STORE_PAGE,latest,STORE_VERSION,2);
    store_invalidate();
    Settings got;
    CHECK(store_load(&got)==STORE_OK);
    CHECK(!memcmp(loaded_page==0 ? older : latest,&got,sizeof got));
    memcpy(saved,flash,sizeof flash);
    memcpy(loaded,flash+byte_of(STORE_BASE+(uint32_t)loaded_page*STORE_PAGE),sizeof loaded);
    operations=0;
    CHECK(store_save(next)==STORE_OK);
    total=(unsigned)operations;

    for(int mode=0;mode<2;++mode) for(int at=0;at<(int)total;++at) {
        memcpy(flash,saved,sizeof flash);
        store_invalidate();
        CHECK(store_load(&got)==STORE_OK);
        cut_at=at; torn=mode!=0; operations=0;
        int cut=setjmp(power_cut);
        if(!cut) {
            (void)store_save(next);
            CHECK(false);                          /* Every tested operation must cut before completion. */
        } else CHECK(cut==1);
        cut_at=-1;
        CHECK(!memcmp(loaded,flash+byte_of(STORE_BASE+(uint32_t)loaded_page*STORE_PAGE),sizeof loaded));
        store_invalidate();                        /* Cold reboot, with no store.c cleanup after the cut. */
        CHECK(store_load(&got)==STORE_OK);
        CHECK(!memcmp(&got,loaded_page==0 ? older : latest,sizeof got) ||
              !memcmp(&got,next,sizeof got));
        CHECK(store_save(next)==STORE_OK);
        CHECK(store_load(&got)==STORE_OK && !memcmp(&got,next,sizeof got));
    }
}

static void strict_old_or_new(void) {
    Settings older, latest, next;
    defaults(&older,11);
    defaults(&latest,22);
    defaults(&next,33);
    cuts(&older,&latest,&next,1);

    latest.vcom=200;                               /* CRC-valid, but not a loadable page. */
    defaults(&next,34);
    cuts(&older,&latest,&next,0);
}

static void unchanged_save(void) {
    Settings s, got;
    blank();
    defaults(&s,11);
    CHECK(store_save(&s)==STORE_OK);
    s.vcom=22;
    CHECK(store_save(&s)==STORE_OK);
    store_invalidate();
    CHECK(store_load(&got)==STORE_OK && !memcmp(&got,&s,sizeof s));
    operations=programs=erases=0;
    CHECK(store_save(&s)==STORE_OK);
    CHECK(!operations && !programs && !erases);
    /* A changed last byte must extend the short record and survive reboot. */
    s.preset[sizeof s.preset-1]=1;
    CHECK(store_save(&s)==STORE_OK && programs && erases);
    store_invalidate();
    CHECK(store_load(&got)==STORE_OK && !memcmp(&got,&s,sizeof s));
    operations=0;
    CHECK(store_save(&s)==STORE_OK && !operations);
    s.preset[sizeof s.preset-1]=0;
    CHECK(store_save(&s)==STORE_OK && operations);
}

int main(void) {
    unchanged_save();
    legacy();
    foreign();
    strict_old_or_new();
    printf("store: %d failure(s)\n",failures);
    return failures ? 1 : 0;
}
