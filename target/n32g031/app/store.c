#include "store.h"
#include "crc.h"
#include "power_mgr.h"
#include <stddef.h>
void *memset(void *, int, size_t);
void *memcpy(void *restrict, const void *restrict, size_t);

/* Words: magic, version and size, sequence, data, CRC-32 of the words after the magic.
 * What is all zero at the end is left out: a record ends after the policy, the macros, the
 * adapter options, the sound options or the power policy. Older builds also read the first form. */
enum { MAGIC=0x31535946, SHORT=offsetof(Settings,macros), MIDDLE=offsetof(Settings,can_cfg), LONG=offsetof(Settings,audio), AUDIO_END=offsetof(Settings,power_cfg), POWER_END=offsetof(Settings,preset), WORDS=(sizeof(Settings)+3)/4 };
#define HEAD_OF(size) (((uint32_t)STORE_VERSION<<16)|(uint32_t)(size))
_Static_assert(sizeof(Settings)%4==0 && SHORT%4==0 && MIDDLE%4==0 && LONG%4==0 && AUDIO_END%4==0 && POWER_END%4==0,"Settings must fill whole words");
_Static_assert((WORDS+4)*4<=STORE_PAGE,"Settings must fit one page");
typedef enum { PAGE_FREE, PAGE_GOOD, PAGE_OTHER } PageState;

static const uint8_t store_tier_w[]={ SHORT/4, MIDDLE/4, LONG/4, AUDIO_END/4, POWER_END/4,
#if PLATFORM_L6315
    offsetof(Settings,extra_steering)/4,
#endif
    WORDS };
static uint32_t page_word(unsigned page, unsigned word) { return flash_read(STORE_BASE+page*STORE_PAGE+word*4); }
static uint32_t addr_word(uint32_t base, unsigned word) { return flash_read(base+word*4); }
#if defined(__ARM_ARCH_6M__)
/* The Thumb implementation in start.S consumes all four bytes together. */
uint32_t store_crc_word(uint32_t crc, uint32_t v);
#else
static uint32_t store_crc_word(uint32_t crc, uint32_t v) {
    for(unsigned i=0;i<4;++i) { crc=crc_byte(crc,v); v>>=8; }
    return crc;
}
#endif
static PageState inspect_at(uint32_t base, uint32_t *sequence) {
    uint32_t head=addr_word(base,1), size=head&0xFFFF, crc=UINT32_MAX;
    if(addr_word(base,0)!=MAGIC || !size || size%4 || size>STORE_PAGE-16) return PAGE_FREE;
    unsigned end=3+size/4;
    for(unsigned i=1;i<end;++i) crc=store_crc_word(crc,addr_word(base,i));
    if(~crc!=addr_word(base,end)) return PAGE_FREE;
    if(sequence) *sequence=addr_word(base,2);
    for(unsigned i=0;i<sizeof store_tier_w;++i) if(head==HEAD_OF((unsigned)store_tier_w[i]*4u)) return PAGE_GOOD;
    return PAGE_OTHER;
}
/* What each page holds. Checking them all takes milliseconds, so keep the survey here:
 * only this module writes the settings pages, and it refreshes the entry for its target. */
typedef struct { PageState state[STORE_PAGES]; uint32_t sequence[STORE_PAGES]; } Pages;
static void survey(Pages *p) {
    for(unsigned page=0;page<STORE_PAGES;++page) {
        p->sequence[page]=0;
        p->state[page]=inspect_at(STORE_BASE+page*STORE_PAGE,&p->sequence[page]);
    }
}
static Pages cache;
static bool cache_valid;
static uint8_t loaded_page;                 /* Log page returned by store_load/save, plus 1; 0 if none. */
static Pages *pages_get(void) {
    if(!cache_valid) { survey(&cache); cache_valid=true; }
    return &cache;
}
void store_invalidate(void) { cache_valid=false; loaded_page=0; }
static int newest(const Pages *p, PageState state) {
    int best=-1;
    for(unsigned page=0;page<STORE_PAGES;++page)
        if(p->state[page]==state &&
           (best<0 || (int32_t)(p->sequence[page]-p->sequence[best])>0)) best=(int)page;
    return best;
}
bool store_blank(void) {
    const Pages *pages=pages_get();
    for(unsigned page=0;page<STORE_PAGES;++page) if(pages->state[page]!=PAGE_FREE) return false;
    return true;
}
static void read_at(uint32_t base, Settings *settings) {
    uint8_t *to=(uint8_t *)settings;
    unsigned words=(addr_word(base,1)&0xFFFF)/4;
    for(unsigned i=0;i<WORDS;++i) {
        uint32_t v=i<words ? addr_word(base,3+i) : 0;
        for(unsigned b=0;b<4;++b) { *to++=(uint8_t)v; v>>=8; }
    }
#if PLATFORM_L6315
    if(words<WORDS) memset(settings->extra_steering,0xff,sizeof settings->extra_steering);
#endif
    settings->power_cfg.flags&=(uint8_t)~PWR_FLAG_CAN_WAKE_VALID;
    settings->power_cfg.seq_panel_ds=settings->power_cfg.seq_ant_ds=settings->power_cfg.seq_fan_off_s=0;
}
/* Defaults for one part, or for all of them. The learned keys are none of these. */
enum { PART_NONE, PART_LIMITS, PART_POWER, PART_POLICY, PART_MACROS, PART_CAN, PART_AUDIO, PART_ALL };
static const uint8_t zero_parts[][2]={
    {offsetof(Settings,power_cfg)/4, sizeof(PowerPolicy)/4},
    {0, 0},
    {offsetof(Settings,macros)/4, sizeof(((Settings *)0)->macros)/4},
    {offsetof(Settings,can_cfg)/4, sizeof(CanConfig)/4},
    {offsetof(Settings,audio)/4, sizeof(AudioOptions)/4},
    {offsetof(Settings,macros)/4, (offsetof(Settings,preset)-offsetof(Settings,macros))/4},
};
_Static_assert(offsetof(Settings,macros)+sizeof(((Settings *)0)->macros)==offsetof(Settings,can_cfg) &&
               offsetof(Settings,can_cfg)+sizeof(CanConfig)==offsetof(Settings,audio) &&
               offsetof(Settings,audio)+sizeof(AudioOptions)==offsetof(Settings,power_cfg) &&
               offsetof(Settings,power_cfg)+sizeof(PowerPolicy)==offsetof(Settings,preset),
               "Zeroed extended sections must be contiguous");
/* What an earlier build allowed must cost no more than the part it is in, and never the learned keys. */
static bool try_page(uint32_t base, Settings *settings) {
    for(unsigned part=PART_NONE;part<=PART_ALL;++part) {
        read_at(base,settings);
        if(part==PART_LIMITS) power_limits_default(&settings->power_cfg);
        else if(part>=PART_POWER) {
            if(part==PART_POLICY || part==PART_ALL) policy_default(&settings->policy);
            const uint8_t *z=zero_parts[part-PART_POWER];
            if(z[1]) memset((uint8_t *)settings+(unsigned)z[0]*4u,0,(unsigned)z[1]*4u);
        }
        if(settings_valid(settings)) return true;
    }
    return false;
}
static StoreStatus load_records(Settings *settings, PageState state) {
    Pages pages=*pages_get();                    /* Tried pages are marked on this copy only. */
    bool any=false;
    for(;;) {
        int best=newest(&pages,state);
        if(best<0) break;
        any=true;
        pages.state[best]=PAGE_FREE;             /* Tried; do not select it again below. */
        if(try_page(STORE_BASE+(unsigned)best*STORE_PAGE,settings)) {
            loaded_page=(uint8_t)(best+1);
            return STORE_OK;
        }
    }
    loaded_page=0;
    return any ? STORE_FAILED : STORE_EMPTY;
}
StoreStatus store_load(Settings *settings) { return load_records(settings,PAGE_GOOD); }
StoreStatus store_load_foreign(Settings *settings) { return load_records(settings,PAGE_OTHER); }
StoreStatus store_load_legacy(Settings *settings) {
    PageState state=inspect_at(STORE_LEGACY_LAST,0);
    if(state==PAGE_FREE) return STORE_EMPTY;
    /* Never mark the old address as a current log page: its target is outside STORE_BASE. */
    return try_page(STORE_LEGACY_LAST,settings) ? STORE_OK : STORE_FAILED;
}
static bool emit(uint32_t addr, uint32_t value, uint32_t *crc) {
    *crc=store_crc_word(*crc,value);
    return flash_program(addr,value);
}
StoreStatus store_save(const Settings *settings) {
    const uint8_t *from=(const uint8_t *)settings;
    Pages *pages=pages_get();
    /* Only write the page we did not load/last save; never erase the only loadable record. */
    _Static_assert(STORE_PAGES==2,"The alternate page must be unique");
    int latest=newest(pages,PAGE_GOOD);
    int current=loaded_page ? loaded_page-1 : latest;
    unsigned target=current<0 ? (pages->state[0]==PAGE_OTHER) : (unsigned)current^1u;
    if(pages->state[target]==PAGE_OTHER) return STORE_FOREIGN;
    /* Stop at the highest nonzero byte. The last tier covers the full record. */
    unsigned size=sizeof(Settings);
    if(!PLATFORM_L6315) {
        unsigned last=size, tier=0;
        while(last>SHORT && !from[last-1]) --last;
        while((unsigned)store_tier_w[tier]*4u<last) ++tier;
        size=(unsigned)store_tier_w[tier]*4u;
    }
    /* Only skip an exact, current-format record. The survey already checked its
     * CRC. A foreign record or an older fallback must still be migrated. */
    if(current>=0 && current==latest && page_word((unsigned)current,1)==HEAD_OF(size)) {
        unsigned i=0;
        for(;i<size;i+=4) {
            uint32_t word;
            memcpy(&word,from+i,4);
            if(word!=page_word((unsigned)current,3+i/4)) break;
        }
        if(i==size) return STORE_OK;
    }
    uint32_t base=STORE_BASE+(uint32_t)target*STORE_PAGE;
    for(unsigned i=0;i<STORE_PAGE/4;++i) if(page_word((unsigned)target,i)!=0xFFFFFFFFu) {
        if(!flash_erase(base)) { cache_valid=false; return STORE_FAILED; }
        break;
    }
    uint32_t sequence=current<0 ? 1 : pages->sequence[current]+1;
    uint32_t crc=UINT32_MAX;
    if(!emit(base+4,HEAD_OF(size),&crc) || !emit(base+8,sequence,&crc)) {
        cache_valid=false; return STORE_FAILED;
    }
    for(unsigned i=0;i<size/4;++i) {
        uint32_t v;
        memcpy(&v,from+i*4,4);
        if(!emit(base+12+i*4,v,&crc)) { cache_valid=false; return STORE_FAILED; }
    }
    if(!flash_program(base+12+size,~crc) || !flash_program(base,MAGIC)) {
        cache_valid=false;
        return STORE_FAILED;
    }
    pages->state[target]=PAGE_GOOD;
    pages->sequence[target]=sequence;
    if(settings_valid(settings)) loaded_page=(uint8_t)(target+1);
    return STORE_OK;
}
