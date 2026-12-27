#include "store.h"
#include "crc.h"
#include <stddef.h>

/* Words: magic, version and size, sequence, data, CRC-32 of the words after the magic.
 * What is all zero at the end is left out: a record ends after the policy, the macros, the
 * adapter options, the sound options or the power policy. Older builds also read the first form. */
enum { MAGIC=0x31535946, SHORT=offsetof(Settings,macros), MIDDLE=offsetof(Settings,can_cfg), LONG=offsetof(Settings,audio), AUDIO_END=offsetof(Settings,power_cfg), POWER_END=offsetof(Settings,preset), WORDS=(sizeof(Settings)+3)/4 };
#define HEAD_OF(size) (((uint32_t)STORE_VERSION<<16)|(uint32_t)(size))
_Static_assert(sizeof(Settings)%4==0 && SHORT%4==0 && MIDDLE%4==0 && LONG%4==0 && AUDIO_END%4==0 && POWER_END%4==0,"Settings must fill whole words");
_Static_assert((WORDS+4)*4<=STORE_PAGE,"Settings must fit one page");
typedef enum { PAGE_FREE, PAGE_GOOD, PAGE_OTHER } PageState;

static const uint16_t store_tiers[]={ SHORT, MIDDLE, LONG, AUDIO_END, POWER_END, sizeof(Settings) };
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
    for(unsigned i=0;i<sizeof store_tiers/sizeof *store_tiers;++i) if(head==HEAD_OF(store_tiers[i])) return PAGE_GOOD;
    return PAGE_OTHER;
}
/* What each page holds. Checking them all takes milliseconds, so callers do it once. */
typedef struct { PageState state[STORE_PAGES]; uint32_t sequence[STORE_PAGES]; } Pages;
static void survey(Pages *p) {
    for(unsigned page=0;page<STORE_PAGES;++page) {
        p->sequence[page]=0;
        p->state[page]=inspect(page,&p->sequence[page]);
    }
}
/* The newest complete record, among those of one size if size is not 0. */
static int newest(const Pages *p, unsigned size) {
    int best=-1;
    for(unsigned page=0;page<STORE_PAGES;++page)
        if(p->state[page]==PAGE_GOOD && (!size || (page_word(page,1)&0xFFFF)==size) &&
           (best<0 || (int32_t)(p->sequence[page]-p->sequence[best])>0)) best=(int)page;
    return best;
}
static uint32_t pack(const uint8_t *p) {
    return (uint32_t)p[0]|(uint32_t)p[1]<<8|(uint32_t)p[2]<<16|(uint32_t)p[3]<<24;
}
bool store_blank(void) {
    Pages pages;
    survey(&pages);
    for(unsigned page=0;page<STORE_PAGES;++page) if(pages.state[page]!=PAGE_FREE) return false;
    return true;
}
static void read(unsigned page, Settings *settings) {
    uint8_t *to=(uint8_t *)settings;
    unsigned words=(page_word(page,1)&0xFFFF)/4;
    for(unsigned i=0;i<WORDS;++i) {
        uint32_t v=i<words ? page_word(page,3+i) : 0;
        for(unsigned b=0;b<4;++b) *to++=(uint8_t)(v>>b*8);
    }
    power_policy_tidy(&settings->power_cfg);
}
/* Defaults for one part, or for all of them. The learned keys are none of these. */
enum { PART_LIMITS, PART_POWER, PART_POLICY, PART_MACROS, PART_CAN, PART_AUDIO, PART_ALL };
static void reset_part(Settings *s, unsigned part) {
    bool all=part==PART_ALL;
    if(part==PART_LIMITS) power_limits_default(&s->power_cfg);
    if(all || part==PART_POWER) s->power_cfg=(PowerPolicy){0};
    if(all || part==PART_POLICY) policy_default(&s->policy);
    if(all || part==PART_MACROS) for(unsigned i=0;i<MACROS;++i) s->macros[i]=(Macro){0};
    if(all || part==PART_CAN) can_config_default(&s->can_cfg);
    if(all || part==PART_AUDIO) s->audio=(AudioOptions){0};
}
StoreStatus store_load(Settings *settings) {
    Pages pages;
    survey(&pages);
    for(bool any=false;;any=true) {
        int best=newest(&pages,0);
        if(best<0) return any ? STORE_FAILED : STORE_EMPTY;
        pages.state[best]=PAGE_OTHER;            /* Tried. */
        read((unsigned)best,settings);
        if(settings_valid(settings)) return STORE_OK;
        /* What an earlier build allowed must cost no more than the part it is in, and never the learned keys. */
        for(unsigned part=PART_LIMITS;part<=PART_ALL;++part) {
            read((unsigned)best,settings); reset_part(settings,part);
            if(settings_valid(settings)) return STORE_OK;
        }
    }
}
static bool write(uint32_t base, unsigned word, uint32_t value) { return flash_program(base+word*4,value); }
StoreStatus store_save(const Settings *settings) {
    const uint8_t *from=(const uint8_t *)settings;
    Pages pages;
    survey(&pages);
    int current=newest(&pages,0), target=-1, keep=-1;
    unsigned last=SHORT, size=sizeof(Settings);
    for(unsigned i=SHORT;i<sizeof(Settings);++i) if(from[i]) last=i+1;
    for(unsigned i=0;i<sizeof store_tiers/sizeof *store_tiers;++i) if(store_tiers[i]>=last) { size=store_tiers[i]; break; }
    /* Before long records replace them, the newest short one is kept for an older build. */
    if(size!=SHORT) keep=newest(&pages,SHORT);
    for(unsigned page=0;page<STORE_PAGES;++page) {
        if((int)page==current || (int)page==keep || pages.state[page]==PAGE_OTHER) continue;
        if(pages.state[page]==PAGE_FREE) { target=(int)page; break; }
        if(target<0 || (int32_t)(pages.sequence[page]-pages.sequence[target])<0) target=(int)page;
    }
    if(target<0 && keep>=0) target=keep;
    if(target<0) return STORE_FOREIGN;
    uint32_t base=STORE_BASE+(uint32_t)target*STORE_PAGE;
    for(unsigned i=0;i<STORE_PAGE/4;++i) if(flash_read(base+i*4)!=0xFFFFFFFFu) {
        if(!flash_erase(base)) return STORE_FAILED;
        break;
    }
    uint32_t sequence=current<0 ? 1 : pages.sequence[current]+1;
    uint32_t crc=crc_word(crc_word(UINT32_MAX,HEAD_OF(size)),sequence);
    if(!write(base,1,HEAD_OF(size)) || !write(base,2,sequence)) return STORE_FAILED;
    for(unsigned i=0;i<size/4;++i) {
        uint32_t v=pack(from+i*4);
        crc=crc_word(crc,v);
        if(!write(base,3+i,v)) return STORE_FAILED;
    }
    return write(base,3+size/4,~crc) && write(base,0,MAGIC) ? STORE_OK : STORE_FAILED;
}
