#include "input.h"

uint32_t clock_read(Clock *c, uint16_t raw)
{
    c->total += (uint16_t)(raw - c->last);
    c->last = raw;
    return c->total;
}

void filter_init(Filter *f, bool level, uint32_t stable_ms, uint32_t tick)
{
    f->stable_ms = stable_ms;
    f->since = tick;
    f->rejected = 0;
    f->level = f->candidate = level;
}

bool filter_sample(Filter *f, uint32_t tick, bool raw)
{
    if (raw != f->candidate) {
        if (f->candidate != f->level && f->rejected < UINT32_MAX) f->rejected++;
        f->candidate = raw;
        f->since = tick;
    }
    if (f->candidate == f->level || tick - f->since < f->stable_ms) return false;
    f->level = f->candidate;
    return true;
}

/* Each index has one writer. Aligned word accesses are indivisible on the target and
 * the fence stops the compiler moving slot accesses. Single core only. */
static uint32_t acquire(const uint32_t *p)
{
    uint32_t v = *(const volatile uint32_t *)p;
    __atomic_signal_fence(__ATOMIC_ACQUIRE);
    return v;
}

static void release(uint32_t *p, uint32_t v)
{
    __atomic_signal_fence(__ATOMIC_RELEASE);
    *(volatile uint32_t *)p = v;
}

void queue_init(InputQueue *q)
{
    q->head = q->tail = q->lost = 0;
}

bool queue_push(InputQueue *q, InputEvent event)
{
    uint32_t head = q->head;
    if (head - acquire(&q->tail) >= INPUT_CAPACITY) {
        if (q->lost < UINT32_MAX) q->lost++;
        return false;
    }
    q->slot[head % INPUT_CAPACITY] = event;
    release(&q->head,head+1U);
    return true;
}

bool queue_pop(InputQueue *q, InputEvent *event)
{
    uint32_t tail = q->tail;
    if (acquire(&q->head) == tail) return false;
    *event = q->slot[tail % INPUT_CAPACITY];
    release(&q->tail,tail+1U);
    return true;
}
