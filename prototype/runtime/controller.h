#ifndef OPENFYT_CONTROLLER_H
#define OPENFYT_CONTROLLER_H
#include "input.h"
#include "link.h"
#include "supervisor.h"

/* Evidence kept in RAM that startup code does not clear. Each value has an inverted
 * copy, so lost or half-written contents read as unknown. */
typedef struct { uint32_t boots, boots_inverse, phase, phase_inverse; } Retained;
typedef struct {
    uint32_t session;     /* Differs from the previous one when warm is true. */
    bool warm;            /* The session record survived the reset. */
    bool phase_known;
    SupPhase phase;       /* Last recorded phase. Valid only with phase_known. */
} ResetEvidence;
ResetEvidence retained_start(Retained *retained);

typedef struct {
    Supervisor sup;
    Filter ignition;
    LinkParser rx;
    Retained *retained;
    uint32_t session, host, repeat_ms, sent_tick, sent_token;
    uint32_t foreign, gaps;
} Controller;

/* Single owner. Pass events in the order they occurred, then poll. */
bool controller_init(Controller *c, SupPolicy policy, Retained *retained, uint32_t session,
                     uint32_t stable_ms, uint32_t repeat_ms, uint32_t tick);
void controller_event(Controller *c, InputEvent event);
/* True when frame holds a request to send. Repeats until answered or timed out. */
bool controller_poll(Controller *c, uint32_t tick, uint8_t frame[LINK_FRAME]);
#endif
