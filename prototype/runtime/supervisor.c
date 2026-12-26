#include "supervisor.h"

static void increment(uint32_t *value)
{
    if (*value < UINT32_MAX) (*value)++;
}

bool sup_init(Supervisor *s, SupPolicy policy, uint32_t tick)
{
    if (!s || !policy.boot_ms || !policy.response_ms) return false;
    s->policy = policy;
    s->phase = SUP_OFF;
    s->now = tick;
    s->remaining = s->token = s->starts = s->wakes = 0;
    s->stale = s->timeouts = s->lost = 0;
    s->ignition = false;
    s->next = s->count = 0;
    return true;
}

bool sup_edge(const Supervisor *s, unsigned i, SupEdge *out)
{
    if (!s || !out || i >= s->count) return false;
    const SupEdge *e = &s->history[(s->next + SUP_HISTORY - s->count + i) % SUP_HISTORY];
    out->tick = e->tick;
    out->token = e->token;
    out->from = e->from;
    out->to = e->to;
    out->cause = e->cause;
    return true;
}

static void enter(Supervisor *s, SupPhase phase, SupCause cause, uint32_t delay)
{
    SupEdge *e = &s->history[s->next];
    e->tick = s->now;
    e->from = s->phase;
    e->to = phase;
    e->cause = cause;
    e->token = s->token;
    s->next = (s->next+1U) % SUP_HISTORY;
    if (s->count < SUP_HISTORY) s->count++;
    else increment(&s->lost);
    s->phase = phase;
    s->remaining = delay;
}

/* Tokens are unique within one initialized session. No silent reuse on wrap. */
static void request(Supervisor *s, SupPhase phase, SupCause cause)
{
    if (s->token == UINT32_MAX) {
        enter(s,SUP_DEGRADED,CAUSE_EXHAUSTED,0);
        return;
    }
    s->token++;
    enter(s,phase,cause,phase == SUP_PENDING ? s->policy.response_ms : s->policy.boot_ms);
}

static bool timed(SupPhase p)
{
    return p == SUP_GRACE || p == SUP_PENDING || p == SUP_SLEEP ||
           p == SUP_BOOT || p == SUP_RESUME;
}

static void advance(Supervisor *s, uint32_t elapsed)
{
    /* At most grace -> pending -> degraded, or one other deadline. */
    while (timed(s->phase) && elapsed >= s->remaining) {
        elapsed -= s->remaining;
        s->now += s->remaining;
        if (s->phase == SUP_GRACE) request(s,SUP_PENDING,CAUSE_REQUEST);
        else if (s->phase == SUP_SLEEP) enter(s,SUP_OFF,CAUSE_EXPIRED,0);
        else {
            increment(&s->timeouts);
            enter(s,SUP_DEGRADED,CAUSE_TIMEOUT,0);
        }
    }
    s->now += elapsed;
    if (timed(s->phase)) s->remaining -= elapsed;
}

SupResult sup_input(Supervisor *s, uint32_t tick, SupInput in, uint32_t token)
{
    if (!s || (unsigned)in > SUP_ACK ||
        ((in == SUP_ACK || in == SUP_READY) != (token != 0))) return SUP_BAD_INPUT;
    uint32_t delta = tick - s->now;
    if (delta > INT32_MAX) return SUP_CLOCK_GAP;
    advance(s,delta);
    if (in == SUP_TICK) return SUP_OK;
    if (in == SUP_READY || in == SUP_ACK) {
        bool waiting = in == SUP_ACK ? s->phase == SUP_PENDING :
            (s->phase == SUP_BOOT || s->phase == SUP_RESUME);
        if (!waiting || token != s->token) {
            increment(&s->stale);
            return SUP_STALE;
        }
        if (in == SUP_READY) enter(s,SUP_ACTIVE,CAUSE_READY,0);
        else enter(s,SUP_SLEEP,CAUSE_ACK,s->policy.retention_ms);
    } else if (in == SUP_HOST_RESTART) {
        if (s->ignition) request(s,SUP_BOOT,CAUSE_HOST_LOST);
        else if (s->phase == SUP_PENDING || s->phase == SUP_SLEEP || s->phase == SUP_GRACE)
            enter(s,SUP_DEGRADED,CAUSE_HOST_LOST,0);
        else return SUP_IGNORED;
    } else if (in == SUP_ON) {
        if (s->ignition) return SUP_IGNORED;
        s->ignition = true;
        if (s->phase == SUP_OFF) {
            increment(&s->starts);
            request(s,SUP_BOOT,CAUSE_START);
        } else if (s->phase == SUP_SLEEP) {
            increment(&s->wakes);
            request(s,SUP_RESUME,CAUSE_WAKE);
        } else request(s,SUP_RESUME,CAUSE_CANCEL);
    } else {
        if (!s->ignition) return SUP_IGNORED;
        s->ignition = false;
        enter(s,SUP_GRACE,CAUSE_ACC_LOST,s->policy.grace_ms);
    }
    advance(s,0);
    return SUP_OK;
}
