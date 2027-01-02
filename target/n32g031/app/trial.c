#include "call_policy.h"
#include "trial.h"

/* Words: magic (written last), image id, its complement, sequence, then the log. */
enum { HEADER=4, WORDS=TRIAL_PAGE/4, NO_STORAGE=0x80 };
#define BLANK 0xFFFFFFFFu
_Static_assert((int)TRIAL_PAGE==(int)STORE_PAGE,"flash_blank reads one page");

static uint32_t word(uint32_t page, unsigned at) { return flash_read(page+at*4); }
CLANG_NOINLINE static bool own(uint32_t page) { return word(page,0)==TRIAL_MAGIC && word(page,2)==~word(page,1); }
bool trial_old_layout(void) {
    return own(STORE_BASE) || own(STORE_BASE+STORE_PAGE);
}
/* A header that a power cut left unfinished: at most part of the magic, and no log. */
static bool torn(uint32_t page) {
    uint32_t magic=word(page,0);
    return magic!=TRIAL_MAGIC && (magic&TRIAL_MAGIC)==TRIAL_MAGIC && flash_blank(page+HEADER*4);
}
static uint32_t page_at(unsigned index) { return TRIAL_BASE+index*TRIAL_PAGE; }

void trial_init(Trial *t, uint32_t id) {
    /* mcu-v0.6.x used these two areas as trial pages 0/1 and the new TRIAL_BASE as
     * pages 2/3. A re-flash of the same image must not adopt the old spent history. */
    if(trial_old_layout()) {
        t->id=id; t->claimed=true;                /* Preserve paid RAM time if a flash operation fails. */
        /* This layout's pages first, then the old ones that still hold a trial record. */
        _Static_assert(TRIAL_BASE==STORE_BASE+2*STORE_PAGE && TRIAL_PAGES==2 && (int)STORE_PAGES==2,"four pages in a row");
        for(unsigned i=0;i<4;++i) {
            uint32_t page=STORE_BASE+(i^2u)*STORE_PAGE;
            if((i<2 || own(page)) && !flash_clean(page)) return;
        }
    }
    *t=(Trial){.id=id, .state=TRIAL_NEW};
    uint32_t best=0;
    for(unsigned i=0;i<TRIAL_PAGES;++i) {
        uint32_t page=page_at(i);
        if(own(page) && word(page,1)==id) {
            uint32_t seq=word(page,3);
            if(!t->page || (int32_t)(seq-best)>0) { t->page=page; best=seq; }
        }
    }
    if(!t->page) return;
    t->claimed=true; t->next=HEADER;
    bool passed=false;
    for(unsigned at=HEADER;at<WORDS;++at) {
        uint32_t v=word(t->page,at);
        if(v==BLANK) continue;
        t->next=(uint16_t)(at+1);
        if(v==TRIAL_CONFIRMED) passed=true;
        else if(v==TRIAL_FELL) { if(t->fallbacks<0xFF) ++t->fallbacks; t->spent=0; }
        else if(t->spent<0xFF) ++t->spent;       /* A torn word counts as spent. */
    }
    t->state=passed ? TRIAL_PASSED : t->fallbacks ? TRIAL_RETRY : TRIAL_NEW;
}
/* Make a record for this image. Only blank pages, unfinished headers and, last, the
 * oldest record of ours are used. Anything unrecognised is left alone. */
static void claim(Trial *t) {
    t->claimed=true;
    uint32_t blank=0, unfinished=0, oldest=0, low=0, high=0;
    for(unsigned i=0;i<TRIAL_PAGES;++i) {
        uint32_t page=page_at(i);
        if(own(page)) {
            uint32_t sequence=word(page,3);
            if(!oldest || (int32_t)(sequence-low)<0) { oldest=page; low=sequence; }
            if((int32_t)(sequence-high)>0) high=sequence;
        } else if(flash_blank(page)) { if(!blank) blank=page; }
        else if(torn(page)) unfinished=page;
    }
    uint32_t page=blank ? blank : unfinished ? unfinished : oldest;
    if(!page || !flash_clean(page)) return;
    uint32_t hdr[4]={TRIAL_MAGIC,t->id,~t->id,high+1};
    for(unsigned i=1;i<=4;++i) if(!flash_program(page+(i&3u)*4,hdr[i&3u])) return;   /* The magic last. */
    t->page=page; t->next=HEADER;
}
/* The last word is kept for a confirmation, so a full log can still end the trial. */
static bool append(Trial *t, uint32_t value) {
    if(!t->claimed) claim(t);
    if(!t->page || t->next>=(value==TRIAL_CONFIRMED ? WORDS : WORDS-1)) return false;
    bool ok=flash_program(t->page+t->next*4u,value);
    if(ok || word(t->page,t->next)!=BLANK) ++t->next;
    return ok;
}
static void forget(Trial *t) {
    t->talked=0; t->until_prompt=t->window=0; t->kinds=t->answer=t->answers=0; t->proven=false;
}
/* Returns TRIAL_PROMPT when one is due. */
static unsigned listen(Trial *t, uint8_t heard) {
    unsigned verdict=0;
    if(!t->until_prompt) {
        verdict=TRIAL_PROMPT; t->until_prompt=TRIAL_PROMPT_MS; t->window=TRIAL_ANSWER_MS; t->answer=0;
    }
    --t->until_prompt;
    if(t->window) {
        --t->window; t->answer|=heard&(HEARD_UP|HEARD_INIT);
        if(t->answer==(HEARD_UP|HEARD_INIT)) { t->window=0; if(++t->answers>=TRIAL_ANSWERS) t->proven=true; }
    }
    t->kinds|=heard;
    if(t->kinds && t->talked<TRIAL_TALK_MS) ++t->talked;
    if(heard && t->talked>=TRIAL_TALK_MS) {
        unsigned kinds=0;
        for(uint8_t k=t->kinds;k;k&=(uint8_t)(k-1)) ++kinds;
        if(kinds>=TRIAL_KINDS) t->proven=true;
    }
    return verdict;
}
unsigned trial_tick(Trial *t, bool counting, bool hosted, bool drained, uint8_t heard) {
    if(t->state==TRIAL_PASSED) return 0;
    if(!counting) { forget(t); return 0; }
    unsigned verdict=0;
    if(hosted) verdict=listen(t,heard); else forget(t);
    /* Waiting for the transmit buffer to empty shows that the UART itself sends. */
    if(t->proven && drained) {
        if(append(t,TRIAL_CONFIRMED) || !t->page) t->state=TRIAL_PASSED;
        return 0;
    }
    if(!t->elapsed) {
        if(t->spent>=(t->fallbacks ? TRIAL_RETRY_MARKS : TRIAL_MARKS)) { (void)append(t,TRIAL_FELL); return TRIAL_HANDOVER; }
        (void)append(t,TRIAL_TICK); ++t->spent;
    }
    if(++t->elapsed==TRIAL_SLICE) t->elapsed=0;
    return verdict;
}
bool trial_confirm(Trial *t) {
    if(t->state==TRIAL_PASSED) return true;
    if(!append(t,TRIAL_CONFIRMED) || word(t->page,t->next-1u)!=TRIAL_CONFIRMED) return false;
    t->state=TRIAL_PASSED;
    return true;
}
void trial_report(const Trial *t, uint8_t out[4]) {
    uint8_t fb=t->fallbacks;
    out[0]=(uint8_t)(t->state|(t->claimed && !t->page ? NO_STORAGE : 0));
    out[1]=t->spent; out[2]=fb ? TRIAL_RETRY_MARKS : TRIAL_MARKS; out[3]=fb;
}
