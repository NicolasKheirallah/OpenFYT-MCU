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

typedef struct {
    uint64_t at_ms;
    Phase from, to;
} Transition;

/* An off request can enter grace and expire both intervals at one instant. */
typedef struct {
    unsigned count;
    Transition edges[3];
} Changes;

typedef enum {
    MODEL_OK, MODEL_BAD_STATE, MODEL_BAD_INPUT, MODEL_TIME_OVERFLOW, MODEL_COUNTER_FULL
} ModelResult;

/* Every result except MODEL_OK leaves the state and changes untouched. */
ModelResult model_try(Model *state, Event event, uint64_t delta_ms, Changes *changes);
const char *model_error(ModelResult result);
bool model_valid(const Model *state);
bool model_step(Model *state, Event event, uint64_t delta_ms, Changes *changes);
Model model_new(uint64_t grace_ms, uint64_t sleep_ms);
bool model_apply(Model *state, Event event, uint64_t delta_ms);
const char *phase_name(Phase phase);
#endif
