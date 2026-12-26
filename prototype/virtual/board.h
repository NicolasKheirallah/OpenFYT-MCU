#ifndef OPENFYT_VIRTUAL_BOARD_H
#define OPENFYT_VIRTUAL_BOARD_H
#include "controller.h"
#include "policy.h"

/* Stable word layout. No enum widths, pointers or packed structs on the boundary. */
enum { VIRTUAL_REPLY_WORDS = 40, VIRTUAL_ARGS = 4, VIRTUAL_REVISION = 2 };
/* Request kinds below 16 are SupInput values. */
enum { VIRTUAL_SAVE = 16, VIRTUAL_DISCARD = 17, VIRTUAL_LEVEL = 32, VIRTUAL_BYTES = 33 };

/* Restores the saved policy, or the built-in defaults when none can be loaded. */
void virtual_reset(const PolicyStorage *storage, Retained *retained);
/* Saved settings apply at the next reset. For discard, args[0] is the slot. For level,
 * args[0] is the ignition sample. For bytes, args[0] is a count up to 12 and the rest
 * holds received bytes. Only level and bytes poll the controller for a frame to send. */
void virtual_event(uint32_t tick, uint32_t kind, uint32_t token,
                   const volatile uint32_t args[VIRTUAL_ARGS],
                   volatile uint32_t out[VIRTUAL_REPLY_WORDS]);
#endif
