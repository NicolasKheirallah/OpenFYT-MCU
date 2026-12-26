/* Fault-injected two-slot storage for POL-001. Synthetic format only. */
#include "policy.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define CHECK(x) do { if (!(x)) { fprintf(stderr,"line %d: %s\n",__LINE__,#x); exit(1); } } while(0)

typedef enum { CUT_BEFORE, CUT_AFTER, CUT_PARTIAL } CutMode;
typedef struct {
    uint32_t cell[POLICY_SLOTS][POLICY_WORDS];
    unsigned changes, erases, reads;
    unsigned cut_at;          /* Power fails on this erase or program, counted from 1. */
    CutMode mode;
    unsigned fail_read_at;    /* This read reports failure. */
    unsigned flip_read_at;    /* This read succeeds with one wrong bit. */
    bool stuck;               /* Operations report success without changing a cell. */
    bool dead;                /* Power is gone until restart(). */
} Device;

static uint32_t seed=7870;
static uint32_t noise(void)
{
    seed^=seed<<13; seed^=seed>>17; seed^=seed<<5;
    return seed;
}

static bool dev_read(void *context, unsigned slot, unsigned index, uint32_t *value)
{
    Device *d=context;
    CHECK(slot<POLICY_SLOTS && index<POLICY_WORDS);
    if (d->dead || ++d->reads==d->fail_read_at) return false;
    *value=d->cell[slot][index];
    if (d->reads==d->flip_read_at) *value^=UINT32_C(0x10);
    return true;
}

static bool dev_erase(void *context, unsigned slot)
{
    Device *d=context;
    CHECK(slot<POLICY_SLOTS);
    if (d->dead) return false;
    d->erases++;
    bool cut=++d->changes==d->cut_at;
    for (unsigned i=0;i<POLICY_WORDS;i++) {
        if (d->stuck) continue;
        if (!cut || d->mode==CUT_AFTER) d->cell[slot][i]=UINT32_MAX;
        /* Words can be untouched, partly erased or complete independently. */
        else if (d->mode==CUT_PARTIAL && noise()%3U)
            d->cell[slot][i]|=noise()%2U ? UINT32_MAX : noise();
    }
    d->dead=cut;
    return !cut;
}

static bool dev_program(void *context, unsigned slot, unsigned index, uint32_t value)
{
    Device *d=context;
    CHECK(slot<POLICY_SLOTS && index<POLICY_WORDS);
    if (d->dead) return false;
    /* Contract check: only erased words or the retiring zero may be written. */
    CHECK(d->cell[slot][index]==UINT32_MAX || value==0);
    bool cut=++d->changes==d->cut_at;
    if (!d->stuck) {
        if (!cut || d->mode==CUT_AFTER) d->cell[slot][index]&=value;
        else if (d->mode==CUT_PARTIAL) d->cell[slot][index]&=value|noise();
    }
    d->dead=cut;
    return !cut;
}

static Device fresh(void)
{
    Device d={.changes=0};
    memset(d.cell,0xff,sizeof d.cell);
    return d;
}

static void restart(Device *d)
{
    d->changes=d->erases=d->reads=0;
    d->cut_at=d->fail_read_at=d->flip_read_at=0;
    d->stuck=d->dead=false;
}

static PolicyStorage io_for(Device *d)
{
    return (PolicyStorage){d,dev_read,dev_erase,dev_program};
}

static bool equal(SupPolicy a, SupPolicy b)
{
    return a.boot_ms==b.boot_ms && a.grace_ms==b.grace_ms &&
           a.response_ms==b.response_ms && a.retention_ms==b.retention_ms;
}

static bool has_record(PolicyStatus s)
{
    return s==POLICY_OK || s==POLICY_RECOVERED || s==POLICY_SUSPECT;
}

/* Committed records with checksums computed outside this program, by host zlib. */
static const uint32_t V1[8]={0x504f4c59,1,21,1234,100,150,12,0xf8bde414};
static const SupPolicy V1_VALUE={1234,100,150,12000};
static const SupPolicy A={3000,1000,500,5000}, B={4000,2000,600,6000}, C={1,0,1,0};

static void put_record(Device *d, unsigned slot, const uint32_t *record)
{
    memcpy(d->cell[slot],record,sizeof d->cell[slot]);
}

static Device saved(unsigned count)
{
    Device d=fresh();
    PolicyStorage io=io_for(&d);
    for (unsigned i=0;i<count;i++) CHECK(policy_save(&io,i%2 ? B : A)==POLICY_OK);
    restart(&d);
    return d;
}

static void basic(void)
{
    Device d=fresh();
    PolicyStorage io=io_for(&d);
    PolicyRecord r;
    CHECK(policy_load(&io,&r)==POLICY_EMPTY);
    CHECK(policy_save(&io,A)==POLICY_OK);
    CHECK(policy_load(&io,&r)==POLICY_OK);
    CHECK(equal(r.value,A) && r.sequence==1 && r.slot==0 && r.version==2);
    static const uint32_t v2[8]={0x504f4c59,2,1,3000,1000,500,5000,0x233f2d21};
    CHECK(!memcmp(d.cell[0],v2,sizeof v2));
    restart(&d);
    CHECK(policy_save(&io,A)==POLICY_OK && d.changes==0); /* No wear for the same value. */
    CHECK(policy_save(&io,B)==POLICY_OK && d.erases==1);
    CHECK(policy_load(&io,&r)==POLICY_OK && equal(r.value,B) && r.sequence==2 && r.slot==1);
    CHECK(policy_save(&io,C)==POLICY_OK);
    CHECK(policy_load(&io,&r)==POLICY_OK && equal(r.value,C) && r.sequence==3 && r.slot==0);

    SupPolicy bad=A;
    bad.boot_ms=0; CHECK(policy_save(&io,bad)==POLICY_INVALID);
    bad=A; bad.response_ms=0; CHECK(policy_save(&io,bad)==POLICY_INVALID);
    bad=A; bad.retention_ms=UINT32_C(0x80000000); CHECK(policy_save(&io,bad)==POLICY_INVALID);
    bad=A; bad.grace_ms=UINT32_C(0x80000000); CHECK(policy_save(&io,bad)==POLICY_INVALID);
    CHECK(policy_save(0,A)==POLICY_INVALID && policy_load(&io,0)==POLICY_INVALID);
    CHECK(policy_load(0,&r)==POLICY_INVALID && policy_discard(0,0)==POLICY_INVALID);
    io.read=0;
    CHECK(policy_save(&io,A)==POLICY_INVALID && policy_load(&io,&r)==POLICY_INVALID);
}

/* Cut power at every erase and program. Afterwards the old or new value must load,
 * the next save must succeed, and no cut may look like a foreign version. */
static void interrupted(const Device *start, const SupPolicy *before)
{
    Device d=*start;
    PolicyStorage io=io_for(&d);
    CHECK(policy_save(&io,C)==POLICY_OK);
    unsigned total=d.changes;
    CHECK(total>=9 && total<=10);
    for (unsigned cut=1;cut<=total;cut++) for (int mode=0;mode<3;mode++)
    for (unsigned round=0;round<(mode==CUT_PARTIAL ? 500U : 1U);round++) {
        d=*start;
        d.cut_at=cut;
        d.mode=(CutMode)mode;
        CHECK(policy_save(&io,C)==POLICY_IO);
        restart(&d);
        Device snapshot=d;
        PolicyRecord r;
        PolicyStatus s=policy_load(&io,&r);
        CHECK(!memcmp(d.cell,snapshot.cell,sizeof d.cell));
        CHECK(s!=POLICY_UNKNOWN && s!=POLICY_CONFLICT && s!=POLICY_IO);
        if (has_record(s)) CHECK(equal(r.value,C) || (before && equal(r.value,*before)));
        else CHECK(!before);
        if (cut==total && mode==CUT_AFTER) CHECK(s==POLICY_OK || s==POLICY_RECOVERED);
        if (s==POLICY_SUSPECT || s==POLICY_DAMAGED) {
            /* Only a marker caught between two states needs an explicit decision. */
            CHECK(mode==CUT_PARTIAL);
            CHECK(policy_save(&io,B)==s && !d.changes);
            unsigned slot=policy_discard(&io,0)==POLICY_OK ? 0U : 1U;
            if (slot) CHECK(policy_discard(&io,1)==POLICY_OK);
            PolicyRecord after;
            PolicyStatus t=policy_load(&io,&after);
            CHECK(s==POLICY_SUSPECT ? (t==POLICY_OK || t==POLICY_RECOVERED) && equal(after.value,r.value) :
                  t==POLICY_EMPTY || t==POLICY_UNCOMMITTED);
        }
        CHECK(policy_save(&io,B)==POLICY_OK);
        CHECK(policy_load(&io,&r)!=POLICY_SUSPECT && equal(r.value,B));
    }
}

static void interruptions(void)
{
    Device d=fresh();
    interrupted(&d,0);
    d=saved(1); interrupted(&d,&A);
    d=saved(2); interrupted(&d,&B);
    d=saved(3); interrupted(&d,&A);
    d=fresh(); put_record(&d,0,V1); interrupted(&d,&V1_VALUE);
    d=fresh(); put_record(&d,1,V1); interrupted(&d,&V1_VALUE);
    /* A first save already failed once, leaving either slot unfinished. */
    d=fresh(); d.cell[0][1]=2; interrupted(&d,0);
    d=fresh(); d.cell[1][1]=2; interrupted(&d,0);
    d=fresh(); d.cell[0][1]=d.cell[1][1]=2; interrupted(&d,0);

    /* Interrupted discard. The slot must stay discardable or become reusable. */
    for (unsigned cut=1;cut<=2;cut++) for (int mode=0;mode<3;mode++) for (unsigned n=0;n<500;n++) {
        d=saved(2);
        d.cell[0][3]^=1U;
        PolicyStorage io=io_for(&d);
        d.cut_at=cut; d.mode=(CutMode)mode;
        CHECK(policy_discard(&io,0)==POLICY_IO);
        restart(&d);
        PolicyRecord r;
        PolicyStatus s=policy_load(&io,&r);
        CHECK(has_record(s) && equal(r.value,B));
        if (s==POLICY_SUSPECT) CHECK(policy_discard(&io,0)==POLICY_OK);
        CHECK(policy_save(&io,A)==POLICY_OK);
    }
}

static void corruption(void)
{
    /* Every single-bit error in the newest record. Evidence stays until discarded. */
    for (unsigned word=0;word<POLICY_WORDS;word++) for (unsigned bit=0;bit<32;bit++) {
        Device d=saved(2);
        d.cell[1][word]^=UINT32_C(1)<<bit;
        Device snapshot=d;
        PolicyStorage io=io_for(&d);
        PolicyRecord r;
        PolicyStatus s=policy_load(&io,&r);
        /* A damaged version word cannot be told apart from an unsupported version. */
        CHECK(s==(word==1 && (d.cell[1][1]!=1) ? POLICY_UNKNOWN : POLICY_SUSPECT));
        if (s==POLICY_SUSPECT) CHECK(equal(r.value,A) && r.slot==0);
        CHECK(policy_save(&io,C)==s && policy_save(&io,A)==s);
        CHECK(policy_discard(&io,0)==POLICY_INVALID);
        CHECK(!memcmp(d.cell,snapshot.cell,sizeof d.cell));
        CHECK(policy_discard(&io,1)==(s==POLICY_SUSPECT ? POLICY_OK : POLICY_INVALID));
    }
    Device d=saved(1);
    PolicyStorage io=io_for(&d);
    PolicyRecord r={A,77,9,9};
    d.cell[0][7]^=1U;
    CHECK(policy_load(&io,&r)==POLICY_DAMAGED && r.sequence==77);
    CHECK(policy_save(&io,A)==POLICY_DAMAGED && !d.changes);
    CHECK(policy_discard(&io,1)==POLICY_INVALID && policy_discard(&io,2)==POLICY_INVALID);
    CHECK(policy_discard(&io,0)==POLICY_OK && policy_load(&io,&r)==POLICY_EMPTY);

    /* Valid checksum, invalid contents: zero sequence, zero boot window, v1 overflow. */
    static const uint32_t bad[][8]={
        {0x504f4c59,2,0,3000,1000,500,5000,0x46581667},
        {0x504f4c59,2,1,0,1000,500,5000,0x233dbc87},
        {0x504f4c59,1,21,1234,100,150,4294968,0x8072d5a9}};
    for (unsigned i=0;i<3;i++) {
        d=fresh(); put_record(&d,0,bad[i]);
        CHECK(policy_load(&io,&r)==POLICY_DAMAGED);
    }
}

static void versions(void)
{
    Device d=fresh();
    PolicyStorage io=io_for(&d);
    PolicyRecord r;
    put_record(&d,0,V1);
    CHECK(policy_load(&io,&r)==POLICY_OK && equal(r.value,V1_VALUE));
    CHECK(r.version==1 && r.sequence==21);
    CHECK(policy_save(&io,V1_VALUE)==POLICY_OK); /* Same value still migrates. */
    CHECK(policy_load(&io,&r)==POLICY_OK && r.version==2 && r.sequence==22 && r.slot==1);
    CHECK(!memcmp(d.cell[0],V1,sizeof V1));      /* Prior version kept as fallback. */

    static const uint32_t future[]={0,3,99,UINT32_MAX};
    for (unsigned i=0;i<4;i++) for (unsigned slot=0;slot<2;slot++) {
        d=saved(2);
        d.cell[slot][1]=future[i];
        Device snapshot=d;
        CHECK(policy_load(&io,&r)==POLICY_UNKNOWN && policy_save(&io,C)==POLICY_UNKNOWN);
        CHECK(policy_discard(&io,slot)==POLICY_INVALID);
        CHECK(!memcmp(d.cell,snapshot.cell,sizeof d.cell));
    }
    d=fresh();
    put_record(&d,0,V1); put_record(&d,1,V1);
    CHECK(policy_load(&io,&r)==POLICY_CONFLICT && policy_save(&io,A)==POLICY_CONFLICT);
    CHECK(policy_discard(&io,0)==POLICY_INVALID && !d.changes);

    static const uint32_t last[8]={0x504f4c59,2,UINT32_MAX,3000,1000,500,5000,0xb6727215};
    static const uint32_t near[8]={0x504f4c59,2,UINT32_MAX-1U,3000,1000,500,5000,0xd3154953};
    d=fresh(); put_record(&d,0,near);
    CHECK(policy_save(&io,B)==POLICY_OK && policy_load(&io,&r)==POLICY_OK);
    CHECK(r.sequence==UINT32_MAX && equal(r.value,B));
    CHECK(policy_save(&io,A)==POLICY_EXHAUSTED);
    d=fresh(); put_record(&d,1,last);
    CHECK(policy_save(&io,A)==POLICY_OK && policy_save(&io,B)==POLICY_EXHAUSTED && !d.changes);
}

static void failures(void)
{
    /* One failed or silently wrong read at every position of an update. */
    Device start=saved(2), d=start;
    PolicyStorage io=io_for(&d);
    CHECK(policy_save(&io,C)==POLICY_OK);
    unsigned reads=d.reads;
    for (unsigned at=1;at<=reads;at++) for (unsigned kind=0;kind<2;kind++) {
        d=start;
        if (kind) d.flip_read_at=at; else d.fail_read_at=at;
        PolicyStatus s=policy_save(&io,C);
        CHECK(kind ? s!=POLICY_OK : s==POLICY_IO);
        restart(&d);
        PolicyRecord r;
        s=policy_load(&io,&r);
        CHECK(s==POLICY_OK || s==POLICY_RECOVERED);
        CHECK(equal(r.value,B) || equal(r.value,C));
        CHECK(policy_save(&io,A)==POLICY_OK);
    }
    d=start;
    d.fail_read_at=1;
    PolicyRecord r;
    CHECK(policy_load(&io,&r)==POLICY_IO);
    /* A driver that reports success but changes nothing is caught by readback. */
    d=start; d.stuck=true;
    CHECK(policy_save(&io,C)==POLICY_IO);
    restart(&d);
    CHECK(policy_load(&io,&r)==POLICY_OK && equal(r.value,B));
    d=fresh();
    d.cell[0][0]=0; /* Already retired, so only the erase is left to fail. */
    d.cell[1][2]=1;
    d.stuck=true;
    CHECK(policy_save(&io,A)==POLICY_IO && d.changes==1); /* Nothing programmed. */
}

int main(void)
{
    basic();
    interruptions();
    corruption();
    versions();
    failures();
    puts("policy storage: interruption, corruption, version and read-failure cases passed");
    return 0;
}
