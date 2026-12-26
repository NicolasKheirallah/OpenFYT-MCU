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

bool model_valid(const Model *s)
{
    if (!s) return false;
    switch (s->phase) {
    case OFF:
    case ACTIVE: return s->remaining_ms == 0;
    case GRACE: return s->remaining_ms && s->remaining_ms <= s->grace_ms;
    case SLEEPING: return s->remaining_ms && s->remaining_ms <= s->sleep_ms;
    default: return false;
    }
}

static void enter(Model *s, Phase phase, uint64_t duration, Changes *out)
{
    if (out && phase != s->phase)
        out->edges[out->count++] = (Transition){s->now_ms, s->phase, phase};
    s->phase = phase;
    s->remaining_ms = duration;
}

const char *model_error(ModelResult result)
{
    switch (result) {
    case MODEL_OK: return "ok";
    case MODEL_BAD_STATE: return "invalid state";
    case MODEL_BAD_INPUT: return "invalid event";
    case MODEL_TIME_OVERFLOW: return "time overflow";
    case MODEL_COUNTER_FULL: return "counter full";
    default: return "unknown";
    }
}

ModelResult model_try(Model *s, Event event, uint64_t delta, Changes *out)
{
    if (!model_valid(s)) return MODEL_BAD_STATE;
    if (event != IGNITION_ON && event != IGNITION_OFF && event != ADVANCE) return MODEL_BAD_INPUT;
    if (event != ADVANCE && delta != 0) return MODEL_BAD_INPUT;
    if (delta > UINT64_MAX - s->now_ms) return MODEL_TIME_OVERFLOW;
    if (event == IGNITION_ON &&
        ((s->phase == OFF && s->starts == UINT64_MAX) ||
         (s->phase == SLEEPING && s->wakes == UINT64_MAX))) return MODEL_COUNTER_FULL;
    if (out) out->count = 0;
    if (event == IGNITION_ON) {
        if (s->phase == OFF) s->starts++;
        if (s->phase == SLEEPING) s->wakes++;
        enter(s, ACTIVE, 0, out);
    } else if (event == IGNITION_OFF && s->phase == ACTIVE) {
        enter(s, GRACE, s->grace_ms, out);
    }

    /* Deadlines advance only GRACE -> SLEEPING -> OFF. */
    while (s->phase == GRACE || s->phase == SLEEPING) {
        if (delta < s->remaining_ms) {
            s->remaining_ms -= delta;
            break;
        }
        delta -= s->remaining_ms;
        s->now_ms += s->remaining_ms;
        if (s->phase == GRACE) enter(s, SLEEPING, s->sleep_ms, out);
        else enter(s, OFF, 0, out);
    }
    s->now_ms += delta;
    return MODEL_OK;
}

bool model_step(Model *s, Event event, uint64_t delta, Changes *out)
{
    return model_try(s, event, delta, out) == MODEL_OK;
}

bool model_apply(Model *s, Event event, uint64_t delta)
{
    return model_step(s, event, delta, 0);
}
