#ifndef OPENFYT_INPUT_H
#define OPENFYT_INPUT_H
#include <stdbool.h>
#include <stdint.h>

/* Extends a free-running 16-bit counter. Read it at least once per 65,535 counts. */
typedef struct { uint32_t total; uint16_t last; } Clock;
uint32_t clock_read(Clock *clock, uint16_t raw);

/* Accepts a level after it has been sampled unchanged for stable_ms. The level is
 * assumed constant between samples. Starts from a known accepted level. */
typedef struct {
    uint32_t stable_ms, since, rejected;
    bool level, candidate;
} Filter;
void filter_init(Filter *filter, bool level, uint32_t stable_ms, uint32_t tick);
/* True once for each accepted change. Read filter->level for its new value. */
bool filter_sample(Filter *filter, uint32_t tick, bool raw);

/* Single producer, single consumer on one core. The producer may be an interrupt
 * handler. A lost level is repaired by the next sample, a lost byte by a resend. */
typedef enum { INPUT_LEVEL, INPUT_BYTE } InputKind;
typedef struct { uint32_t tick; uint8_t kind, value; } InputEvent;
enum { INPUT_CAPACITY = 32 }; /* Power of two. */
typedef struct {
    InputEvent slot[INPUT_CAPACITY];
    uint32_t head, tail, lost;
} InputQueue;
void queue_init(InputQueue *queue);
/* On overflow the new event is dropped and lost increases. Older events are kept. */
bool queue_push(InputQueue *queue, InputEvent event);
bool queue_pop(InputQueue *queue, InputEvent *event);
#endif
