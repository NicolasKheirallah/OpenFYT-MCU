#include "model.h"

Model model_new(uint64_t grace_ms, uint64_t sleep_ms)
{
    return (Model){.phase=OFF, .grace_ms=grace_ms, .sleep_ms=sleep_ms};
}

const char *phase_name(Phase phase)
{
    switch (phase) {
    case OFF: return "off";
    case ACTIVE: return "active";
    case GRACE: return "grace";
    case SLEEPING: return "sleeping";
    default: return "invalid";
    }
}

/* At most two timed transitions. Zero-length phases expire immediately. */
static void advance(Model *s, uint64_t delta)
{
    s->now_ms += delta;
    if (s->phase == GRACE && delta >= s->remaining_ms) {
        delta -= s->remaining_ms;
        s->phase = SLEEPING;
        s->remaining_ms = s->sleep_ms;
    }
    if (s->phase == SLEEPING && delta >= s->remaining_ms) {
        s->phase = OFF;
        s->remaining_ms = 0;
    } else if (s->phase == GRACE || s->phase == SLEEPING) {
        s->remaining_ms -= delta;
    }
}

bool model_apply(Model *s, Event event, uint64_t delta)
{
    if (!s || (event != ADVANCE && delta != 0)) return false;
    switch (event) {
    case IGNITION_ON:
        if (s->phase == OFF) {
            if (s->starts == UINT64_MAX) return false;
            s->starts++;
        } else if (s->phase == SLEEPING) {
            if (s->wakes == UINT64_MAX) return false;
            s->wakes++;
        }
        s->phase = ACTIVE;
        s->remaining_ms = 0;
        break;
    case IGNITION_OFF:
        if (s->phase == ACTIVE) {
            s->phase = GRACE;
            s->remaining_ms = s->grace_ms;
            advance(s, 0);
        }
        break;
    case ADVANCE:
        if (delta > UINT64_MAX - s->now_ms) return false;
        advance(s, delta);
        break;
    default: return false;
    }
    return true;
}
