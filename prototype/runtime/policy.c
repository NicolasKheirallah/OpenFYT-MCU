#include "policy.h"
#include "crc.h"

/* Marker lifecycle: erased, committed, retired, erased. Retiring before the erase
 * keeps a partly erased record from looking like one from another version. */
#define ERASED UINT32_MAX
#define COMMITTED UINT32_C(0x504f4c59)
#define RETIRED UINT32_C(0)
enum { MARK, FORMAT, SEQ, BOOT, GRACE, RESPONSE, RETAIN, SUM };

static uint32_t checksum(const uint32_t *words)
{
    uint32_t crc = UINT32_MAX;
    for (unsigned i=FORMAT;i<SUM;i++)
        for (unsigned j=0;j<32;j+=8) crc = crc_byte(crc,words[i]>>j);
    return ~crc;
}

bool policy_allowed(SupPolicy p)
{
    return p.boot_ms && p.response_ms && p.boot_ms <= INT32_MAX &&
           p.grace_ms <= INT32_MAX && p.response_ms <= INT32_MAX &&
           p.retention_ms <= INT32_MAX;
}

static PolicyStatus inspect(const PolicyStorage *io, unsigned slot, PolicyRecord *r)
{
    uint32_t w[POLICY_WORDS];
    bool empty=true;
    for (unsigned i=0;i<POLICY_WORDS;i++) {
        if (!io->read(io->context,slot,i,&w[i])) return POLICY_IO;
        if (w[i]!=ERASED) empty=false;
    }
    if (empty) return POLICY_EMPTY;
    if (w[MARK]==ERASED || w[MARK]==RETIRED) return POLICY_UNCOMMITTED;
    if (w[MARK]!=COMMITTED) return POLICY_DAMAGED;
    if (w[FORMAT]!=1 && w[FORMAT]!=POLICY_VERSION) return POLICY_UNKNOWN;
    if (!w[SEQ] || w[SUM]!=checksum(w)) return POLICY_DAMAGED;
    r->value.boot_ms=w[BOOT];
    r->value.grace_ms=w[GRACE];
    r->value.response_ms=w[RESPONSE];
    /* Prototype v1 stored retention in whole seconds. */
    if (w[FORMAT]==1 && w[RETAIN]>INT32_MAX/1000U) return POLICY_DAMAGED;
    r->value.retention_ms=w[FORMAT]==1 ? w[RETAIN]*1000U : w[RETAIN];
    if (!policy_allowed(r->value)) return POLICY_DAMAGED;
    r->sequence=w[SEQ];
    r->slot=slot;
    r->version=w[FORMAT];
    return POLICY_OK;
}

PolicyStatus policy_load(const PolicyStorage *io, PolicyRecord *out)
{
    if (!io || !io->read || !out) return POLICY_INVALID;
    PolicyRecord a,b;
    PolicyStatus x=inspect(io,0,&a), y=inspect(io,1,&b);
    if (x==POLICY_IO || y==POLICY_IO) return POLICY_IO;
    if (x==POLICY_UNKNOWN || y==POLICY_UNKNOWN) return POLICY_UNKNOWN;
    bool damaged=x==POLICY_DAMAGED || y==POLICY_DAMAGED;
    bool unfinished=x==POLICY_UNCOMMITTED || y==POLICY_UNCOMMITTED;
    if (x!=POLICY_OK && y!=POLICY_OK)
        return damaged ? POLICY_DAMAGED : unfinished ? POLICY_UNCOMMITTED : POLICY_EMPTY;
    if (x==POLICY_OK && y==POLICY_OK && a.sequence==b.sequence) return POLICY_CONFLICT;
    PolicyRecord *r=x==POLICY_OK && (y!=POLICY_OK || a.sequence>b.sequence) ? &a : &b;
    out->sequence=r->sequence;
    out->slot=r->slot;
    out->version=r->version;
    out->value.boot_ms=r->value.boot_ms;
    out->value.grace_ms=r->value.grace_ms;
    out->value.response_ms=r->value.response_ms;
    out->value.retention_ms=r->value.retention_ms;
    return damaged ? POLICY_SUSPECT : unfinished ? POLICY_RECOVERED : POLICY_OK;
}

static bool same(SupPolicy a, SupPolicy b)
{
    return a.boot_ms==b.boot_ms && a.response_ms==b.response_ms &&
           a.grace_ms==b.grace_ms && a.retention_ms==b.retention_ms;
}

static bool put(const PolicyStorage *io, unsigned slot, unsigned index, uint32_t value)
{
    uint32_t v;
    return io->program(io->context,slot,index,value) &&
           io->read(io->context,slot,index,&v) && v==value;
}

static bool blank(const PolicyStorage *io, unsigned slot)
{
    if (!io->erase(io->context,slot)) return false;
    for (unsigned i=0;i<POLICY_WORDS;i++) {
        uint32_t v;
        if (!io->read(io->context,slot,i,&v) || v!=ERASED) return false;
    }
    return true;
}

PolicyStatus policy_discard(const PolicyStorage *io, unsigned slot)
{
    if (!io || !io->read || !io->erase || !io->program || slot>=POLICY_SLOTS)
        return POLICY_INVALID;
    PolicyRecord ignored;
    PolicyStatus status=inspect(io,slot,&ignored);
    if (status==POLICY_IO) return POLICY_IO;
    if (status!=POLICY_DAMAGED) return POLICY_INVALID;
    return put(io,slot,MARK,RETIRED) && blank(io,slot) ? POLICY_OK : POLICY_IO;
}

PolicyStatus policy_save(const PolicyStorage *io, SupPolicy value)
{
    if (!io || !io->read || !io->erase || !io->program || !policy_allowed(value))
        return POLICY_INVALID;
    PolicyRecord current;
    PolicyStatus status=policy_load(io,&current);
    unsigned target=0;
    uint32_t sequence=1;
    if (status==POLICY_OK || status==POLICY_RECOVERED) {
        if (current.version==POLICY_VERSION && same(value,current.value)) return POLICY_OK;
        if (current.sequence==UINT32_MAX) return POLICY_EXHAUSTED;
        sequence=current.sequence+1U;
        target=1U-current.slot;
        PolicyRecord old;
        PolicyStatus previous=inspect(io,target,&old);
        if (previous==POLICY_OK) {
            if (!put(io,target,MARK,RETIRED)) return POLICY_IO;
        } else if (previous!=POLICY_EMPTY && previous!=POLICY_UNCOMMITTED) {
            return POLICY_IO; /* Two reads of one slot disagree. */
        }
    } else if (status!=POLICY_EMPTY && status!=POLICY_UNCOMMITTED) return status;
    uint32_t w[POLICY_WORDS];
    w[MARK]=COMMITTED;
    w[FORMAT]=POLICY_VERSION;
    w[SEQ]=sequence;
    w[BOOT]=value.boot_ms;
    w[GRACE]=value.grace_ms;
    w[RESPONSE]=value.response_ms;
    w[RETAIN]=value.retention_ms;
    w[SUM]=checksum(w);
    if (!blank(io,target)) return POLICY_IO;
    for (unsigned i=FORMAT;i<POLICY_WORDS;i++)
        if (!put(io,target,i,w[i])) return POLICY_IO;
    if (!put(io,target,MARK,COMMITTED)) return POLICY_IO;
    status=policy_load(io,&current);
    /* An older unfinished save can remain in the other slot after first provisioning. */
    if ((status!=POLICY_OK && status!=POLICY_RECOVERED) || current.sequence!=sequence ||
        current.slot!=target || !same(current.value,value)) return POLICY_IO;
    return POLICY_OK;
}
