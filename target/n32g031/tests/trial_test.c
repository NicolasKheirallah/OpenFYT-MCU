/* Trial mode on a model of its flash pages, including a power cut inside every
 * flash operation. Run with sanitizers. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <setjmp.h>
#include "trial.h"

static int failures;
#define CHECK(x) do { if(!(x)) { ++failures; printf("%s:%d: %s\n",__FILE__,__LINE__,#x); } } while(0)

enum { WORDS=TRIAL_PAGES*TRIAL_PAGE/4, PAGE_WORDS=TRIAL_PAGE/4 };
static uint32_t flash[WORDS];
static uint32_t legacy[2*PAGE_WORDS];
static int operations, cut_at=-1, torn, programs, erases, failing;
static jmp_buf power;

/* Any access outside the trial pages is the damage this test must never see. */
static unsigned word_of(uint32_t address) {
    if(address<TRIAL_BASE || address>=TRIAL_BASE+sizeof flash || address&3) { printf("outside: %#x\n",(unsigned)address); exit(1); }
    return (address-TRIAL_BASE)/4;
}
uint32_t flash_read(uint32_t address) {
    if(address>=STORE_BASE && address<TRIAL_BASE && !(address&3))
        return legacy[(address-STORE_BASE)/4];
    return flash[word_of(address)];
}
bool flash_program(uint32_t address, uint32_t value) {
    unsigned at=word_of(address);
    CHECK(flash[at]==0xFFFFFFFFu);
    if(failing) return false;
    if(operations++==cut_at) {
        /* Programming clears bits: none, some or all of them before the power went. */
        static const uint32_t left[]={0xFFFFFFFFu,0xF0F0F0F0u,0x0000FFFFu,0x00000001u,0};
        flash[at]=value|left[torn];
        longjmp(power,1);
    }
    ++programs; flash[at]=value;
    return true;
}
bool flash_erase(uint32_t address) {
    if(address>=STORE_BASE && address<TRIAL_BASE) {
        unsigned at=(address-STORE_BASE)/4;
        CHECK(!(at%PAGE_WORDS));
        if(failing) return false;
        if(operations++==cut_at) {
            for(unsigned i=0;i<PAGE_WORDS;++i)
                if(torn==4 || (torn && i%(unsigned)(torn+1)==0)) legacy[at+i]=0xFFFFFFFFu;
            longjmp(power,1);
        }
        ++erases; memset(legacy+at,0xFF,TRIAL_PAGE);
        return true;
    }
    unsigned at=word_of(address);
    CHECK(!(at%PAGE_WORDS));
    if(failing) return false;
    if(operations++==cut_at) {
        for(unsigned i=0;i<PAGE_WORDS;++i) if(torn==4 || (torn && i%(unsigned)(torn+1)==0)) flash[at+i]=0xFFFFFFFFu;
        longjmp(power,1);
    }
    ++erases; memset(flash+at,0xFF,TRIAL_PAGE);
    return true;
}

static Trial t;
static void blank(void) {
    memset(flash,0xFF,sizeof flash);
    memset(legacy,0xFF,sizeof legacy);
    t=(Trial){0};
    operations=programs=erases=failing=0; cut_at=-1;
}
/* A host that answers each prompt. Counted milliseconds until hand-over, or -1. */
static long run(unsigned long ms, bool answers) {
    uint8_t heard=0;
    for(unsigned long i=0;i<ms;++i) {
        unsigned verdict=trial_tick(&t,true,true,true,heard);
        if(verdict&TRIAL_HANDOVER) return (long)i;
        heard=answers && verdict&TRIAL_PROMPT ? HEARD_UP|HEARD_INIT : 0;
    }
    return -1;
}
/* Time that an answering host needs to be believed. */
enum { PROOF=TRIAL_ANSWERS*TRIAL_PROMPT_MS+10 };    /* From any point between prompts. */
/* One tick; frames arrive now and then. */
static unsigned tick(uint8_t heard, bool hosted, bool drained) { return trial_tick(&t,true,hosted,drained,heard); }
static void pass(unsigned long ms) { while(ms--) (void)tick(0,true,true); }
static uint8_t state(void) { uint8_t r[4]; trial_report(&t,r); return r[0]; }

static void expiry(void) {
    blank(); trial_init(&t,1);
    CHECK(!operations && state()==TRIAL_NEW);
    for(unsigned i=0;i<10*TRIAL_MS;++i) CHECK(!trial_tick(&t,false,true,true,HEARD_UP|HEARD_INIT));
    CHECK(!operations && state()==TRIAL_NEW);              /* Nothing counts or confirms. */
    CHECK(run(TRIAL_MS,false)==-1);
    CHECK(run(1,false)==0);
    CHECK(programs==4+TRIAL_MARKS+1 && !erases);
}
static void after_fallback(void) {
    blank(); trial_init(&t,1); CHECK(run(TRIAL_MS+1,false)>=0);
    for(int round=0;round<3;++round) {
        trial_init(&t,1); CHECK(state()==TRIAL_RETRY);
        CHECK(run(TRIAL_MS,false)==(long)(TRIAL_RETRY_MARKS*TRIAL_SLICE));
    }
    trial_init(&t,1); CHECK(run(PROOF,true)==-1); CHECK(state()==TRIAL_PASSED);
    trial_init(&t,1); CHECK(state()==TRIAL_PASSED); CHECK(run(3*TRIAL_MS,false)==-1);
}
static void confirmation(void) {
    blank(); trial_init(&t,7); CHECK(run(1000,false)==-1);
    CHECK(run(PROOF,true)==-1 && state()==TRIAL_PASSED);
    int used=operations;
    CHECK(run(3*TRIAL_MS,false)==-1 && operations==used);
    trial_init(&t,7); CHECK(state()==TRIAL_PASSED);
    trial_init(&t,8); CHECK(state()==TRIAL_NEW); CHECK(run(2*TRIAL_MS,false)==(long)TRIAL_MS);
    trial_init(&t,7); CHECK(state()==TRIAL_PASSED);
}
/* What does and does not count as proof. */
static void evidence(void) {
    const uint8_t both=HEARD_UP|HEARD_INIT;
    blank(); trial_init(&t,1);
    CHECK(tick(0,true,true)==TRIAL_PROMPT);
    /* One answer, an answer in halves or too late, or both messages unprompted. */
    (void)tick(both,true,true); CHECK(state()==TRIAL_NEW);
    pass(TRIAL_PROMPT_MS-2); CHECK(tick(0,true,true)==TRIAL_PROMPT);
    (void)tick(HEARD_UP,true,true); pass(TRIAL_ANSWER_MS); (void)tick(HEARD_INIT,true,true);
    CHECK(state()==TRIAL_NEW && t.answers==1);
    /* The host is switched off: earlier answers are forgotten. */
    (void)tick(0,false,true); CHECK(tick(both,true,true)==TRIAL_PROMPT);
    CHECK(t.answers==1 && state()==TRIAL_NEW);
    pass(TRIAL_PROMPT_MS-1); CHECK(tick(HEARD_UP,true,false)==TRIAL_PROMPT);
    (void)tick(HEARD_INIT,true,false); CHECK(t.answers==2 && state()==TRIAL_NEW);   /* Not yet sent. */
    (void)tick(0,true,true); CHECK(state()==TRIAL_PASSED);
    /* Ordinary traffic: a burst, then two kinds for long, then the third kind. */
    blank(); trial_init(&t,2); pass(TRIAL_ANSWER_MS);
    (void)tick(HEARD_UP,true,true); (void)tick(HEARD_STATE,true,true); (void)tick(HEARD_OTHER,true,true);
    pass(2*TRIAL_TALK_MS); CHECK(state()==TRIAL_NEW);                  /* Nothing still arriving. */
    (void)tick(HEARD_STATE,true,true); CHECK(state()==TRIAL_PASSED);
    blank(); trial_init(&t,3);
    for(unsigned i=0;i<TRIAL_MS;i+=TRIAL_ANSWER_MS+7) { (void)tick(i&1 ? HEARD_UP : HEARD_OTHER,true,true); pass(TRIAL_ANSWER_MS+6); if(t.spent==TRIAL_MARKS) break; }
    CHECK(state()==TRIAL_NEW);
    (void)tick(HEARD_STATE,true,true); CHECK(state()==TRIAL_PASSED);
    /* Neither of the two frames that answer a prompt is needed. */
    blank(); trial_init(&t,4);
    (void)tick(HEARD_STATE,true,true); (void)tick(HEARD_SETTING,true,true); pass(TRIAL_TALK_MS);
    (void)tick(HEARD_OTHER,true,true); CHECK(state()==TRIAL_PASSED);
}
/* Power cycles of any length end in a hand-over. */
static void short_cycles(unsigned long length) {
    blank();
    unsigned long total=0; int starts=0; bool fell=false;
    while(!fell && starts<100) {
        trial_init(&t,1); ++starts;
        long at=run(length,false);
        fell=at>=0; total+=at>=0 ? (unsigned long)at : length;
    }
    CHECK(fell); CHECK(starts<=TRIAL_MARKS+1); CHECK(total<=TRIAL_MS);
}
/* A full record stops growing but still hands over and can still be confirmed. */
static void full_page(void) {
    blank();
    for(int i=0;i<60;++i) { trial_init(&t,1); CHECK(run(2*TRIAL_MS,false)>=0); }
    CHECK(!erases);
    trial_init(&t,1); CHECK(run(PROOF,true)==-1);
    trial_init(&t,1); CHECK(state()==TRIAL_PASSED);
}
static void rotation(void) {
    blank();
    for(uint32_t id=1;id<=20;++id) { trial_init(&t,id); CHECK(run(PROOF,true)==-1); trial_init(&t,id); CHECK(state()==TRIAL_PASSED); }
    CHECK(erases==20-TRIAL_PAGES);
    for(uint32_t id=20-TRIAL_PAGES+1;id<=20;++id) { trial_init(&t,id); CHECK(state()==TRIAL_PASSED); }
}
static void old_layout(void) {
    const uint32_t id=0x12345678u;
    blank();
    legacy[0]=TRIAL_MAGIC; legacy[1]=id+1; legacy[2]=~(id+1); legacy[3]=1;
    for(unsigned page=0;page<TRIAL_PAGES;++page) {
        unsigned at=page*PAGE_WORDS;
        flash[at]=TRIAL_MAGIC; flash[at+1]=id; flash[at+2]=~id; flash[at+3]=page+1;
        for(unsigned i=4;i<PAGE_WORDS;++i) flash[at+i]=TRIAL_TICK;
        flash[at+4]=TRIAL_FELL;
        if(!page) flash[at+PAGE_WORDS-1]=TRIAL_CONFIRMED;
    }
    trial_init(&t,id);
    CHECK(state()==TRIAL_NEW && !t.page && erases==TRIAL_PAGES+1);
    for(unsigned i=0;i<WORDS;++i) CHECK(flash[i]==0xFFFFFFFFu);
    CHECK(run(1,false)==-1 && state()==TRIAL_NEW && t.spent==1);
    trial_init(&t,id);
    CHECK(erases==TRIAL_PAGES+1);                /* Cleared markers make migration one-shot. */

    blank();
    legacy[0]=TRIAL_MAGIC; legacy[1]=id+1; legacy[2]=~(id+1); legacy[3]=1;
    flash[0]=TRIAL_MAGIC; flash[1]=id; flash[2]=~id; flash[3]=1;
    flash[4]=TRIAL_CONFIRMED;
    failing=1;
    trial_init(&t,id);
    CHECK(state()==(uint8_t)(0x80|TRIAL_NEW) && !t.page);
    CHECK(trial_tick(&t,true,true,true,0)!=TRIAL_HANDOVER);
    failing=0; trial_init(&t,id);
    CHECK(!trial_old_layout() && state()==TRIAL_NEW && !t.page);

    blank();
    legacy[PAGE_WORDS]=TRIAL_MAGIC;
    legacy[PAGE_WORDS+1]=id+1; legacy[PAGE_WORDS+2]=~(id+1);
    flash[0]=TRIAL_MAGIC; flash[1]=id; flash[2]=~id; flash[3]=1;
    trial_init(&t,id);
    CHECK(state()==TRIAL_NEW && !t.page && erases==2);
    CHECK(!trial_old_layout());
}
static void foreign_data(void) {
    blank();
    for(unsigned i=0;i<WORDS;++i) flash[i]=0x12345678u+i;
    uint32_t kept[WORDS]; memcpy(kept,flash,sizeof flash);
    trial_init(&t,1);
    CHECK(run(2*TRIAL_MS,false)==(long)TRIAL_MS);          /* Still guarded, in RAM. */
    CHECK(state()==(0x80|TRIAL_NEW));
    trial_init(&t,1); CHECK(run(PROOF,true)==-1 && state()==(0x80|TRIAL_PASSED));
    CHECK(!memcmp(kept,flash,sizeof flash) && !operations);
    /* One free page among foreign ones is used, the others stay. */
    memset(flash+PAGE_WORDS,0xFF,TRIAL_PAGE);
    trial_init(&t,1); CHECK(run(PROOF,true)==-1);
    trial_init(&t,1); CHECK(state()==TRIAL_PASSED);
    for(unsigned i=0;i<WORDS;++i) if(i/PAGE_WORDS!=1) CHECK(flash[i]==kept[i]);
    /* A second image replaces only our own record. */
    trial_init(&t,2); CHECK(run(PROOF,true)==-1);
    for(unsigned i=0;i<WORDS;++i) if(i/PAGE_WORDS!=1) CHECK(flash[i]==kept[i]);
}
static void write_failure(void) {
    blank(); failing=1; trial_init(&t,1);
    CHECK(run(2*TRIAL_MS,false)==(long)TRIAL_MS);
    trial_init(&t,1); CHECK(run(PROOF,true)==-1 && state()==(0x80|TRIAL_PASSED));
    /* Transient failure on TRIAL_CONFIRMED must not mark TRIAL_PASSED or burn the reserved last slot. */
    blank(); trial_init(&t,2);
    CHECK(run(TRIAL_SLICE,false)==-1);
    failing=1;
    CHECK(run(PROOF,true)==-1 && state()!=TRIAL_PASSED);
    failing=0;
    CHECK(run(1,true)==-1 && state()==TRIAL_PASSED);
    trial_init(&t,2); CHECK(state()==TRIAL_PASSED);
    /* Fill page up to WORDS-1, fail trial_confirm once, then succeed on retry. */
    blank(); trial_init(&t,3);
    CHECK(run(TRIAL_SLICE,false)==-1);
    t.next=PAGE_WORDS-1;
    failing=1;
    CHECK(!trial_confirm(&t) && t.next==PAGE_WORDS-1 && state()!=TRIAL_PASSED);
    failing=0;
    CHECK(trial_confirm(&t) && state()==TRIAL_PASSED);
    trial_init(&t,3); CHECK(state()==TRIAL_PASSED);
}
/* Cut every operation of a script that claims pages, erases, spends, falls and confirms.
 * Image 100 is never confirmed by the host, so it must never read as confirmed. */
static void script(void) {
    for(uint32_t id=1;id<=TRIAL_PAGES;++id) { trial_init(&t,id); (void)run(PROOF,true); }
    trial_init(&t,100); (void)run(TRIAL_MS+1,false);
    trial_init(&t,100); (void)run(2*TRIAL_MS,false);
    trial_init(&t,200); (void)run(2*TRIAL_SLICE,false); (void)run(PROOF,true);
}
static void power_cuts(void) {
    blank(); script();
    int total=operations, cuts=0;
    for(int at=0;at<total;++at) for(torn=0;torn<5;++torn) {
        blank(); cut_at=at;
        if(!setjmp(power)) { script(); CHECK(false); continue; }
        cut_at=-1; ++cuts;
        trial_init(&t,100); CHECK(state()!=TRIAL_PASSED);
        /* Recovery: the unconfirmed image still falls back, another one can still be confirmed. */
        long fell=run(2*TRIAL_MS,false);
        CHECK(fell>=0 && fell<=(long)TRIAL_MS);
        trial_init(&t,100); CHECK(state()!=TRIAL_PASSED);
        trial_init(&t,300); CHECK(state()==TRIAL_NEW); CHECK(run(PROOF,true)==-1);
        trial_init(&t,300); CHECK(state()==TRIAL_PASSED);
    }
    printf("%d power cuts\n",cuts);
    CHECK(total>50);
}
int main(void) {
    expiry(); after_fallback(); confirmation(); evidence();
    short_cycles(1); short_cycles(TRIAL_SLICE-1); short_cycles(TRIAL_SLICE+1); short_cycles(3*TRIAL_SLICE);
    full_page(); rotation(); old_layout(); foreign_data(); write_failure(); power_cuts();
    if(failures) printf("%d failed\n",failures); else puts("trial: ok");
    return failures!=0;
}
