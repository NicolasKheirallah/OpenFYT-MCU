#ifndef OPENFYT_POLICY_H
#define OPENFYT_POLICY_H
#include "supervisor.h"

/* Two independent virtual erase units. The storage driver owns physical layout.
 * Erased words read as all ones. Programming only clears bits, and programming
 * zero over an already programmed word must be allowed. Each callback returns
 * false when the operation failed or its outcome is unknown. */
enum { POLICY_SLOTS=2, POLICY_WORDS=8, POLICY_VERSION=2 };
typedef struct {
    void *context;
    bool (*read)(void *context, unsigned slot, unsigned index, uint32_t *value);
    bool (*erase)(void *context, unsigned slot);
    bool (*program)(void *context, unsigned slot, unsigned index, uint32_t value);
} PolicyStorage;

typedef enum {
    POLICY_OK,          /* Record available. */
    POLICY_EMPTY,       /* Both slots erased. */
    POLICY_RECOVERED,   /* Record available. The other slot holds an unfinished save. */
    POLICY_SUSPECT,     /* Record available, but the other slot is damaged and may be newer. */
    POLICY_UNCOMMITTED, /* No record. Only unfinished saves were found. */
    POLICY_DAMAGED,     /* No record. At least one slot is damaged. */
    POLICY_UNKNOWN,     /* A slot was committed by an unsupported version. */
    POLICY_CONFLICT,    /* Two valid records share one sequence number. */
    POLICY_IO,          /* Storage failed. After a save, load again to learn the outcome. */
    POLICY_INVALID,
    POLICY_EXHAUSTED
} PolicyStatus;

typedef struct {
    SupPolicy value;
    uint32_t sequence;
    unsigned slot, version;
} PolicyRecord;

bool policy_allowed(SupPolicy value);
/* Writes record only for OK, RECOVERED and SUSPECT. Never modifies storage. */
PolicyStatus policy_load(const PolicyStorage *storage, PolicyRecord *record);
/* Refuses SUSPECT, DAMAGED, UNKNOWN and CONFLICT without modifying storage. */
PolicyStatus policy_save(const PolicyStorage *storage, SupPolicy value);
/* Erases one slot only if it is damaged. Copy its contents first if needed.
 * Returns INVALID for a slot in any other condition. */
PolicyStatus policy_discard(const PolicyStorage *storage, unsigned slot);
#endif
