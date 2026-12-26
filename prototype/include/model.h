#ifndef OPENFYT_MODEL_H
#define OPENFYT_MODEL_H
#include <stdbool.h>
#include <stdint.h>

typedef enum { OFF, ACTIVE, GRACE, SLEEPING } Phase;
typedef enum { IGNITION_ON, IGNITION_OFF, ADVANCE } Event;
typedef struct {
    Phase phase;
    uint64_t now_ms;
    uint64_t remaining_ms;
    uint64_t grace_ms;
    uint64_t sleep_ms;
    uint64_t wakes;
    uint64_t starts;
} Model;

Model model_new(uint64_t grace_ms, uint64_t sleep_ms);
bool model_apply(Model *state, Event event, uint64_t delta_ms);
const char *phase_name(Phase phase);
#endif
