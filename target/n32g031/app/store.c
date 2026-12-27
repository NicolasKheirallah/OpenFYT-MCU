#include "store.h"
#include "crc.h"
#include <stddef.h>

/* Words: magic, version and size, sequence, data, CRC-32 of the words after the magic.
 * What is all zero at the end is left out: a record ends after the policy, the macros, the
 * adapter options or the sound options. Older builds also read the first form. */
enum { MAGIC=0x31535946, SHORT=offsetof(Settings,macros), MIDDLE=offsetof(Settings,can_cfg), LONG=offsetof(Settings,audio), WORDS=(sizeof(Settings)+3)/4 };
#define HEAD_OF(size) (((uint32_t)STORE_VERSION<<16)|(uint32_t)(size))
_Static_assert(sizeof(Settings)%4==0 && SHORT%4==0 && MIDDLE%4==0 && LONG%4==0,"Settings must fill whole words");
_Static_assert((WORDS+4)*4<=STORE_PAGE,"Settings must fit one page");
typedef enum { PAGE_FREE, PAGE_GOOD, PAGE_OTHER } PageState;

static uint32_t page_word(unsigned page, unsigned word) { return flash_read(STORE_BASE+page*STORE_PAGE+word*4); }
static uint32_t crc_word(uint32_t crc, uint32_t v) {
    for(unsigned i=0;i<4;++i) crc=crc_byte(crc,v>>i*8);
    return crc;
}
static PageState inspect(unsigned page, uint32_t *sequence) {
    uint32_t head=page_word(page,1), size=head&0xFFFF, crc=UINT32_MAX;
    if(page_word(page,0)!=MAGIC || !size || size%4 || size>STORE_PAGE-16) return PAGE_FREE;
    for(unsigned i=1;i<3+size/4;++i) crc=crc_word(crc,page_word(page,i));
    if(~crc!=page_word(page,3+size/4)) return PAGE_FREE;
    *sequence=page_word(page,2);
    return head==HEAD_OF(SHORT) || head==HEAD_OF(MIDDLE) || head==HEAD_OF(LONG) || head==HEAD_OF(sizeof(Settings)) ? PAGE_GOOD : PAGE_OTHER;
}
/* The newest complete record, among those of one size if size is not 0. */
static int newest(uint32_t *sequence, unsigned size) {
    int best=-1;
    for(unsigned page=0;page<STORE_PAGES;++page) {
        uint32_t s;
        if(inspect(page,&s)==PAGE_GOOD && (!size || (page_word(page,1)&0xFFFF)==size) &&
           (best<0 || (int32_t)(s-*sequence)>0)) { best=(int)page; *sequence=s; }
    }
    return best;
}
static uint32_t pack(const uint8_t *p) {
    return (uint32_t)p[0]|(uint32_t)p[1]<<8|(uint32_t)p[2]<<16|(uint32_t)p[3]<<24;
}
bool store_blank(void) {
    uint32_t sequence;
    for(unsigned page=0;page<STORE_PAGES;++page) if(inspect(page,&sequence)!=PAGE_FREE) return false;
    return true;
}
static void read(unsigned page, Settings *settings) {
    uint8_t *to=(uint8_t *)settings;
    unsigned words=(page_word(page,1)&0xFFFF)/4;
    for(unsigned i=0;i<WORDS;++i) {
        uint32_t v=i<words ? page_word(page,3+i) : 0;
        for(unsigned b=0;b<4;++b) *to++=(uint8_t)(v>>b*8);
    }
}
StoreStatus store_load(Settings *settings) {
    bool tried[STORE_PAGES]={false}, any=false;
    for(;;) {
        int best=-1; uint32_t high=0, s=0;
        for(unsigned page=0;page<STORE_PAGES;++page)
            if(!tried[page] && inspect(page,&s)==PAGE_GOOD && (best<0 || (int32_t)(s-high)>0)) { best=(int)page; high=s; }
        if(best<0) return any ? STORE_FAILED : STORE_EMPTY;
        tried[best]=any=true;
        read((unsigned)best,settings);
        if(settings_valid(settings)) return STORE_OK;
        /* A policy that an earlier build allowed must not cost the learned keys. */
        policy_default(&settings->policy);
        for(unsigned i=0;i<MACROS;++i) settings->macros[i]=(Macro){0};
        can_config_default(&settings->can_cfg);
        settings->audio=(AudioOptions){0};
        if(settings_valid(settings)) return STORE_OK;
    }
}
static bool write(uint32_t base, unsigned word, uint32_t value) { return flash_program(base+word*4,value); }
StoreStatus store_save(const Settings *settings) {
    const uint8_t *from=(const uint8_t *)settings;
    uint32_t sequence=0, oldest=0;
    int current=newest(&sequence,0), target=-1, keep=-1;
    unsigned size=SHORT;
    for(unsigned i=SHORT;i<sizeof(Settings);++i) if(from[i]) size=i<MIDDLE ? MIDDLE : i<LONG ? LONG : sizeof(Settings);
    /* Before long records replace them, the newest short one is kept for an older build. */
    uint32_t kept=0;
    if(size!=SHORT) keep=newest(&kept,SHORT);
    for(unsigned page=0;page<STORE_PAGES;++page) {
        uint32_t s=0;
        PageState state=inspect(page,&s);
        if((int)page==current || (int)page==keep || state==PAGE_OTHER) continue;
        if(state==PAGE_FREE) { target=(int)page; break; }
        if(target<0 || (int32_t)(s-oldest)<0) { target=(int)page; oldest=s; }
    }
    if(target<0) return STORE_FOREIGN;
    uint32_t base=STORE_BASE+(uint32_t)target*STORE_PAGE;
    for(unsigned i=0;i<STORE_PAGE/4;++i) if(flash_read(base+i*4)!=0xFFFFFFFFu) {
        if(!flash_erase(base)) return STORE_FAILED;
        break;
    }
    ++sequence;
    uint32_t crc=crc_word(crc_word(UINT32_MAX,HEAD_OF(size)),sequence);
    if(!write(base,1,HEAD_OF(size)) || !write(base,2,sequence)) return STORE_FAILED;
    for(unsigned i=0;i<size/4;++i) {
        uint32_t v=pack(from+i*4);
        crc=crc_word(crc,v);
        if(!write(base,3+i,v)) return STORE_FAILED;
    }
    return write(base,3+size/4,~crc) && write(base,0,MAGIC) ? STORE_OK : STORE_FAILED;
}
