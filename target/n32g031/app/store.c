#include "store.h"
#include "crc.h"

/* Words: magic, version and size, sequence, data, CRC-32 of the words after the magic. */
enum { MAGIC=0x31535946, WORDS=(sizeof(Settings)+3)/4, HEAD=((unsigned)STORE_VERSION<<16)|sizeof(Settings) };
_Static_assert(sizeof(Settings)%4==0,"Settings must fill whole words");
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
    return head==HEAD ? PAGE_GOOD : PAGE_OTHER;
}
static int newest(uint32_t *sequence) {
    int best=-1;
    for(unsigned page=0;page<STORE_PAGES;++page) {
        uint32_t s;
        if(inspect(page,&s)==PAGE_GOOD && (best<0 || (int32_t)(s-*sequence)>0)) { best=(int)page; *sequence=s; }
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
StoreStatus store_load(Settings *settings) {
    uint32_t sequence=0;
    int page=newest(&sequence);
    if(page<0) return STORE_EMPTY;
    uint8_t *to=(uint8_t *)settings;
    for(unsigned i=0;i<WORDS;++i) {
        uint32_t v=page_word((unsigned)page,3+i);
        for(unsigned b=0;b<4;++b) *to++=(uint8_t)(v>>b*8);
    }
    return settings_valid(settings) ? STORE_OK : STORE_FAILED;
}
static bool write(uint32_t base, unsigned word, uint32_t value) { return flash_program(base+word*4,value); }
StoreStatus store_save(const Settings *settings) {
    const uint8_t *from=(const uint8_t *)settings;
    uint32_t sequence=0, oldest=0;
    int current=newest(&sequence), target=-1;
    for(unsigned page=0;page<STORE_PAGES;++page) {
        uint32_t s=0;
        PageState state=inspect(page,&s);
        if((int)page==current || state==PAGE_OTHER) continue;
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
    uint32_t crc=crc_word(crc_word(UINT32_MAX,HEAD),sequence);
    if(!write(base,1,HEAD) || !write(base,2,sequence)) return STORE_FAILED;
    for(unsigned i=0;i<WORDS;++i) {
        uint32_t v=pack(from+i*4);
        crc=crc_word(crc,v);
        if(!write(base,3+i,v)) return STORE_FAILED;
    }
    return write(base,3+WORDS,~crc) && write(base,0,MAGIC) ? STORE_OK : STORE_FAILED;
}
