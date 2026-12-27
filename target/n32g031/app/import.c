#include "import.h"
#include "store.h"

/* Offsets into the original's table. See import.h for the pages that hold it. */
enum { VALUES=124, TABLE=2*VALUES, SLOTS=STOCK_PAGE/4-2, ERASED=-1,
       AT_LINES=0, AT_MASK=3, AT_BITS=4, AT_STEER_OPT=6, AT_STEERING=7, AT_PROTOCOL=151, AT_CAN_OPT=153, AT_TUPLE=154, AT_BACKLIGHT=158, AT_GAIN=159,
       AT_PANEL=160, AT_THRESHOLD=218, AT_WINDOW=220, AT_MODE=224, AT_MARKER=244,
       MARKER=0x56, UPDATING=0xA9, NEAR=4 };
/* Bitset for 124 stored flags (16 B instead of 124 B) to cut peak stack use during import. */
typedef struct { uint8_t at[TABLE]; uint32_t stored[(VALUES+31)/32]; } Table;

static bool stored_get(const Table *t, unsigned k) { return (t->stored[k>>5]&(1u<<(k&31u)))!=0; }
static void stored_set(Table *t, unsigned k) { t->stored[k>>5]|=1u<<(k&31u); }

static uint32_t word(unsigned page, unsigned index) { return flash_read(STOCK_BASE+page*STOCK_PAGE+index*4); }
static bool claimed(unsigned page) { return word(page,0)==0xEEEEu; }
static bool filling(unsigned page) { return claimed(page) && word(page,1)==UINT32_MAX; }
/* The one page in force. ERASED when there is none, or more than one to choose from. */
static int in_force(void) {
    int found=ERASED;
    for(unsigned page=0;page<STOCK_PAGES;++page) {
        if(word(page,1) || (!claimed(page) && word(page,0)!=UINT32_MAX)) continue;
        if(found!=ERASED) return ERASED;
        found=(int)page;
    }
    return found;
}
/* False for a page the original cannot have written: an unknown key, or a gap. */
static bool read_page(unsigned page, Table *t) {
    for(unsigned i=0;i<TABLE;++i) t->at[i]=0xFF;
    for(unsigned i=0;i<sizeof t->stored/sizeof *t->stored;++i) t->stored[i]=0;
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
/* Takes count bytes if all are stored and at most limit. */
static void take(const Table *t, unsigned offset, uint8_t *to, unsigned count, uint8_t limit) {
    if(!has(t,offset,count)) return;
    for(unsigned i=0;i<count;++i) if(t->at[offset+i]>limit) return;
    for(unsigned i=0;i<count;++i) to[i]=t->at[offset+i];
}
static void panel(const Table *t, unsigned row, uint8_t slots[PANEL_KEYS][2]) {
    unsigned base=AT_PANEL+row*PANEL_KEYS*2;
    bool drop[PANEL_KEYS]={false};
    for(unsigned i=0;i<PANEL_KEYS;++i)          /* Level, key id. An id of 0xFF is a free slot. */
        if(has(t,base+2*i,2) && t->at[base+2*i+1]!=0xFF) take(t,base+2*i,slots[i],2,0xFF);
    /* The original gives nearly equal levels one slot, so two ids there cannot be trusted. */
    for(unsigned i=0;i<PANEL_KEYS;++i) for(unsigned j=0;j<i;++j) {
        int apart=slots[i][0]-slots[j][0];
        if(slots[i][1]!=0xFF && slots[j][1]!=0xFF && slots[i][1]!=slots[j][1] && apart>=-NEAR && apart<=NEAR)
            drop[i]=drop[j]=true;
    }
    for(unsigned i=0;i<PANEL_KEYS;++i) if(drop[i]) slots[i][0]=slots[i][1]=0xFF;
}
/* The serial speed is not stored by the original, so it keeps its default. */
static void convert(const Table *t, Settings *s) {
    take(t,AT_LINES,&s->lines,1,0xFE);           /* An erased byte switches nothing on. */
    s->lines&=LINES;
    uint8_t option=0;
    take(t,AT_STEER_OPT,&option,1,0xFF);
    if(option==1) s->lines|=LINE_STEER_OPT;
    take(t,AT_MASK,&s->mask,1,0xFF);
    take(t,AT_BITS,&s->bits[0],1,0xFF); take(t,AT_BITS+1,&s->bits[1],1,0xFF);
    for(unsigned k=0;k<KEYS;++k) {
        uint8_t levels[CHANNELS];
        bool all=true;
        for(unsigned c=0;c<CHANNELS;++c) {
            unsigned at=AT_STEERING+c*KEYS+k;
            all=all && has(t,at,1);
            levels[c]=t->at[at];
        }
        if(all) for(unsigned c=0;c<CHANNELS;++c) s->steering[k][c]=levels[c];
        take(t,AT_MODE+k,&s->mode[k],1,6);
    }
    for(unsigned row=0;row<PANEL_ROWS;++row) panel(t,row,s->panel[row]);
    take(t,AT_PROTOCOL,s->protocol,2,0xFF);
    take(t,AT_CAN_OPT,&s->can_opt,1,0xFF);
    take(t,AT_TUPLE,s->tuple,4,0xFF);
    take(t,AT_BACKLIGHT,&s->backlight,1,100);
    take(t,AT_GAIN,&s->gain,1,3);
    take(t,AT_THRESHOLD,s->threshold,2,0xFF);
    if(has(t,AT_WINDOW,4) && t->at[AT_WINDOW]<24 && t->at[AT_WINDOW+1]<60 && t->at[AT_WINDOW+2]<24 && t->at[AT_WINDOW+3]<60)
        take(t,AT_WINDOW,s->window,4,0xFF);
}
bool import_stock(Settings *settings) {
    settings_default(settings);
    if(PLATFORM_L6315) return false;             /* Its data does not have the layout read here. */
    int page=in_force();
    if(page==ERASED) return false;
    Table table;
    if(!read_page((unsigned)page,&table) || !has(&table,AT_MARKER,2)) return false;
    /* The second byte says the table is intact. The original sets the first one aside
     * while an update is pending, which is how the replacement finds it. */
    uint8_t flag=table.at[AT_MARKER];
    if(table.at[AT_MARKER+1]!=MARKER || (flag!=MARKER && flag!=UPDATING)) return false;
    unsigned next=((unsigned)page+1)%STOCK_PAGES;
    if(filling(next) && !agrees(next,&table)) return false;
    convert(&table,settings);
    if(settings_valid(settings)) return true;
    settings_default(settings);
    return false;
}
