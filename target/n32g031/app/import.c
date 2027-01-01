#include "import.h"
#include "store.h"
#include <stddef.h>
void *memset(void *, int, size_t);
void *memcpy(void *restrict, const void *restrict, size_t);

/* Offsets into the original's table. See import.h for the pages that hold it. */
enum { VALUES=PLATFORM_L6315 ? 112 : 124, TABLE=2*VALUES, SLOTS=STOCK_PAGE/4-2, ERASED=-1,
       AT_LINES=0, AT_MASK=3, AT_BITS=4, AT_STEER_OPT=6, AT_STEERING=7, AT_PROTOCOL=151, AT_CAN_OPT=153, AT_TUPLE=154, AT_VCOM=158, AT_AVDD=159,
       AT_PANEL=160, AT_THRESHOLD=218, AT_WINDOW=220, AT_MODE=224, AT_MARKER=PLATFORM_L6315 ? 221 : 244,
       MARKER=0x56, UPDATING=0xA9, NEAR=4 };
/* Bitset for 124 stored flags (16 B instead of 124 B) to cut peak stack use during import. */
typedef struct { uint8_t at[TABLE]; uint32_t stored[(VALUES+31)/32]; } Table;

static bool stored_get(const Table *t, unsigned k) { return (t->stored[k>>5]&(1u<<(k&31u)))!=0; }
static void stored_set(Table *t, unsigned k) { t->stored[k>>5]|=1u<<(k&31u); }

static uint32_t word(unsigned page, unsigned index) { return flash_read(STOCK_BASE+page*STOCK_PAGE+index*4); }
static bool filling(unsigned page) { return word(page,0)==0xEEEEu && word(page,1)==UINT32_MAX; }
/* The one page in force. ERASED when there is none, or more than one to choose from. */
static int in_force(void) {
    int found=ERASED;
    for(unsigned page=0;page<STOCK_PAGES;++page) {
        if(word(page,1)) continue;
        uint32_t w0=word(page,0);
        if(w0!=0xEEEEu && w0!=UINT32_MAX) continue;
        if(found!=ERASED) return ERASED;
        found=(int)page;
    }
    return found;
}
/* False for a page the original cannot have written: an unknown key, or a gap. */
static bool read_page(unsigned page, Table *t) {
    memset(t->at,0xFF,TABLE);
    memset(t->stored,0,sizeof t->stored);
    bool ended=false;
    for(unsigned slot=0;slot<SLOTS;++slot) {
        uint32_t record=word(page,2+slot), key=record>>16;
        if(record==UINT32_MAX) { ended=true; continue; }
        if(ended || key>=VALUES) return false;
        t->at[2*key]=(uint8_t)(record>>8); t->at[2*key+1]=(uint8_t)record;
        stored_set(t,key);
    }
    return true;
}
static bool has(const Table *t, unsigned offset, unsigned count) {
    for(unsigned i=offset;i<offset+count;++i) if(!stored_get(t,i/2)) return false;
    return true;
}
/* A copy that was still being made must agree with its source, apart from the one change
 * that started it. Otherwise the source was partly erased. */
#if defined(__GNUC__) || defined(__clang__)
__attribute__((noinline))
#endif
static bool agrees(unsigned copy, const Table *t) {
    Table other;
    if(!read_page(copy,&other)) return false;
    unsigned differences=0;
    for(unsigned k=0;k<VALUES;++k)
        if(stored_get(&other,k) && (!stored_get(t,k) || other.at[2*k]!=t->at[2*k] || other.at[2*k+1]!=t->at[2*k+1]))
            ++differences;
    return differences<2;
}
static void panel(const Table *t, unsigned row, uint8_t slots[PANEL_KEYS][2]) {
    unsigned base=AT_PANEL+row*PANEL_KEYS*2;
    uint16_t drop=0;
    for(unsigned i=0;i<PANEL_KEYS;++i)          /* Level, key id. An id of 0xFF is a free slot. */
        if(has(t,base+2*i,2) && t->at[base+2*i+1]!=0xFF) {
            slots[i][0]=t->at[base+2*i]; slots[i][1]=t->at[base+2*i+1];
        }
    /* The original gives nearly equal levels one slot, so two ids there cannot be trusted. */
    for(unsigned i=0;i<PANEL_KEYS;++i) for(unsigned j=0;j<i;++j) {
        int apart=slots[i][0]-slots[j][0];
        if(slots[i][1]!=0xFF && slots[j][1]!=0xFF && slots[i][1]!=slots[j][1] && apart>=-NEAR && apart<=NEAR)
            drop|=(uint16_t)((1u<<i)|(1u<<j));
    }
    for(unsigned i=0;i<PANEL_KEYS;++i) if(drop&(1u<<i)) slots[i][0]=slots[i][1]=0xFF;
}
/* The serial speed is not stored by the original, so it keeps its default. */
static void convert(const Table *t, Settings *s) {
    static const struct { uint8_t src, dst, count, limit; } fields[]={
        {AT_MASK,      offsetof(Settings,mask),      1, 0xFF},
        {AT_BITS,      offsetof(Settings,bits),      2, 0xFF}, /* One record of the original holds both. */
        {AT_PROTOCOL,  offsetof(Settings,protocol),  2, 0xFF},
        {AT_CAN_OPT,   offsetof(Settings,can_opt),   1, 0xFF},
        {AT_TUPLE,     offsetof(Settings,tuple),     4, 0xFF},
        {AT_VCOM,      offsetof(Settings,vcom),      1, 100},
        {AT_AVDD,      offsetof(Settings,avdd),      1, 3},
        {AT_THRESHOLD, offsetof(Settings,threshold), 2, 0xFF},
    };
    for(unsigned f=0;f<sizeof fields/sizeof *fields;++f) {
        unsigned src=fields[f].src, n=fields[f].count, lim=fields[f].limit;
        if(!has(t,src,n)) continue;
        unsigned i=0;
        while(i<n && t->at[src+i]<=lim) ++i;
        if(i==n) memcpy((uint8_t *)s+fields[f].dst,t->at+src,n);
    }
    s->lines=0;
    if(has(t,AT_LINES,1)) {
        uint8_t k0=t->at[AT_LINES];
        s->lines=(uint8_t)(k0&(LINE_AMP|LINE_ANTENNA|LINE_HANDBRAKE|LINE_PANEL|LINE_TOGGLE));
        if(!(k0&0x04)) s->lines|=LINE_BEEP_OFF;   /* Stock bit 2 is beep enabled; ours is beep off. */
    }
    if(has(t,AT_STEER_OPT,1) && t->at[AT_STEER_OPT]==1) s->lines|=LINE_STEER_OPT;
    for(unsigned k=0;k<WHEEL_KEYS;++k) {
        uint8_t samples[CHANNELS];
        for(unsigned c=0;c<CHANNELS;++c) {
            unsigned at=AT_STEERING+c*WHEEL_KEYS+k;
            if(!stored_get(t,at/2)) break;
            samples[c]=t->at[at];
            if(c+1==CHANNELS) memcpy(wheel_slot(s,k),samples,CHANNELS);
        }
        if(!PLATFORM_L6315 && has(t,AT_MODE+k,1)) s->mode[k]=t->at[AT_MODE+k];
    }
    for(unsigned row=0;row<PANEL_ROWS;++row) panel(t,row,s->panel[row]);
    if(!PLATFORM_L6315 && has(t,AT_WINDOW,4)) {
        for(unsigned i=0;i<4;++i) {
            uint8_t v=t->at[AT_WINDOW+i], lim=(i&1) ? 59 : 23;
            s->window[i]=v>lim ? lim : v;
        }
    }
}
bool import_stock(Settings *settings) {
    settings_default(settings);
    int page=in_force();
    if(page==ERASED) return false;
    Table table;
    if(!read_page((unsigned)page,&table) || !has(&table,AT_MARKER,2)) return false;
    /* The second byte says the table is intact. The original sets the first one aside
     * while an update is pending, which is how the replacement finds it. */
    uint8_t flag=table.at[AT_MARKER];
    if(table.at[AT_MARKER+1]!=MARKER || (flag!=MARKER && flag!=UPDATING)) return false;
    /* Stock resets chunk A after an update marker before the new image reads it. */
    if(flag==UPDATING) {
        table.at[AT_LINES]|=0x04;
        table.at[AT_BITS+1]=0x20;
        table.at[AT_TUPLE]=2; table.at[AT_TUPLE+1]=0; table.at[AT_TUPLE+2]=0; table.at[AT_TUPLE+3]=0xFF;
        if(!PLATFORM_L6315) { table.at[AT_THRESHOLD]=0; table.at[AT_THRESHOLD+1]=0; }
        stored_set(&table,AT_LINES/2);
        stored_set(&table,AT_BITS/2);
        stored_set(&table,AT_TUPLE/2);
        stored_set(&table,AT_TUPLE/2+1);
        if(!PLATFORM_L6315) stored_set(&table,AT_THRESHOLD/2);
    }
    unsigned next=((unsigned)page+1)%STOCK_PAGES;
    if(filling(next) && !agrees(next,&table)) return false;
    convert(&table,settings);
    if(settings_valid(settings)) return true;
    settings_default(settings);
    return false;
}
