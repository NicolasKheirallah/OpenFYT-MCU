#ifndef OPENFYT_SUPERVISOR_H
#define OPENFYT_SUPERVISOR_H
#include <stdbool.h>
#include <stdint.h>

typedef enum {
    SUP_OFF, SUP_BOOT, SUP_ACTIVE, SUP_GRACE, SUP_PENDING, SUP_SLEEP,
    SUP_RESUME, SUP_DEGRADED
} SupPhase;
typedef enum {
    SUP_TICK, SUP_ON, SUP_OFF_INPUT, SUP_READY, SUP_HOST_RESTART, SUP_ACK
} SupInput;
typedef enum {
    SUP_OK, SUP_IGNORED, SUP_STALE, SUP_BAD_INPUT, SUP_CLOCK_GAP
} SupResult;
typedef enum {
    CAUSE_START, CAUSE_READY, CAUSE_HOST_LOST, CAUSE_ACC_LOST,
    CAUSE_CANCEL, CAUSE_REQUEST, CAUSE_ACK, CAUSE_WAKE,
    CAUSE_TIMEOUT, CAUSE_EXPIRED, CAUSE_EXHAUSTED
} SupCause;

typedef struct {
    uint32_t boot_ms, grace_ms, response_ms, retention_ms;
} SupPolicy;
typedef struct {
    uint32_t tick, token;
    SupPhase from, to;
    SupCause cause;
} SupEdge;
enum { SUP_HISTORY = 16 };
typedef struct {
    SupPolicy policy;
    SupPhase phase;
    uint32_t now, remaining, token, starts, wakes, stale, timeouts, lost;
    bool ignition;
    unsigned next, count;
    SupEdge history[SUP_HISTORY];
} Supervisor;

bool sup_init(Supervisor *s, SupPolicy policy, uint32_t tick);
SupResult sup_input(Supervisor *s, uint32_t tick, SupInput input, uint32_t token);
bool sup_edge(const Supervisor *s, unsigned oldest_index, SupEdge *out);
#endif
