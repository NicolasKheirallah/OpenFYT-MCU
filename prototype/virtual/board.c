#include "board.h"

enum { STABLE_MS = 20, REPEAT_MS = 50 };
static Controller controller;
static InputQueue queue;
static ResetEvidence evidence;
static const PolicyStorage *storage;
static PolicyStatus storage_status;
static uint32_t restored_sequence, restored_version;
static volatile uint32_t boot_ms = 3000;

void virtual_reset(const PolicyStorage *io, Retained *retained)
{
    PolicyRecord r;
    SupPolicy p = {boot_ms, 1000, 500, 5000};
    storage = io;
    restored_sequence = restored_version = 0;
    storage_status = policy_load(io,&r);
    if (storage_status==POLICY_OK || storage_status==POLICY_RECOVERED ||
        storage_status==POLICY_SUSPECT) {
        p.boot_ms = r.value.boot_ms;
        p.grace_ms = r.value.grace_ms;
        p.response_ms = r.value.response_ms;
        p.retention_ms = r.value.retention_ms;
        restored_sequence = r.sequence;
        restored_version = r.version;
    }
    evidence = retained_start(retained);
    queue_init(&queue);
    (void)controller_init(&controller,p,retained,evidence.session,STABLE_MS,REPEAT_MS,0);
}

/* The queue stands in for interrupt handlers. Here it is filled, then drained. */
static bool enqueue(uint32_t tick, uint32_t kind, const volatile uint32_t *args)
{
    uint32_t count = args[0];
    if (kind == VIRTUAL_LEVEL)
        return count <= 1 && queue_push(&queue,(InputEvent){tick,INPUT_LEVEL,(uint8_t)count});
    if (count > 12) return false;
    for (uint32_t i=0;i<count;i++) {
        uint8_t byte = (uint8_t)(args[1U+i/4U] >> (8U*(i%4U)));
        if (!queue_push(&queue,(InputEvent){tick,INPUT_BYTE,byte})) return false;
    }
    return true;
}

static SupResult dispatch(uint32_t tick, uint32_t kind, uint32_t token,
                          const volatile uint32_t *args, uint32_t sent[4])
{
    if ((kind == VIRTUAL_LEVEL || kind == VIRTUAL_BYTES) && !token) {
        InputEvent event;
        uint8_t frame[LINK_FRAME];
        if (!enqueue(tick,kind,args)) return SUP_BAD_INPUT;
        while (queue_pop(&queue,&event)) controller_event(&controller,event);
        if (controller_poll(&controller,tick,frame))
            for (uint32_t i=0;i<LINK_FRAME;i++) sent[i/4U] |= (uint32_t)frame[i] << (8U*(i%4U));
        return SUP_OK;
    }
    if (kind == VIRTUAL_SAVE && !token) {
        SupPolicy p = {args[0], args[1], args[2], args[3]};
        storage_status = policy_save(storage,p);
        return SUP_OK;
    }
    if (kind == VIRTUAL_DISCARD && !token) {
        storage_status = policy_discard(storage,args[0]);
        return SUP_OK;
    }
    return kind > SUP_ACK ? SUP_BAD_INPUT :
        sup_input(&controller.sup,tick,(SupInput)kind,token);
}

void virtual_event(uint32_t tick, uint32_t kind, uint32_t token,
                   const volatile uint32_t args[VIRTUAL_ARGS],
                   volatile uint32_t out[VIRTUAL_REPLY_WORDS])
{
    Supervisor *s = &controller.sup;
    uint32_t sent[4];
    for (unsigned i=0;i<4;i++) sent[i] = 0;
    out[0] = dispatch(tick,kind,token,args,sent);
    out[1] = s->now;
    out[2] = s->phase;
    out[3] = s->remaining;
    out[4] = s->token;
    out[5] = s->starts;
    out[6] = s->wakes;
    out[7] = s->stale;
    out[8] = s->timeouts;
    out[9] = s->ignition;
    out[10] = s->lost;
    out[11] = s->count;
    SupEdge last;
    bool valid = s->count && sup_edge(s,s->count-1,&last);
    out[12] = valid ? last.tick : 0;
    out[13] = valid ? last.from : 0;
    out[14] = valid ? last.to : 0;
    out[15] = valid ? last.cause : 0;
    out[16] = valid ? last.token : 0;
    out[17] = VIRTUAL_REVISION;
    out[18] = storage_status;
    out[19] = restored_sequence;
    out[20] = restored_version;
    out[21] = s->policy.boot_ms;
    out[22] = s->policy.grace_ms;
    out[23] = s->policy.response_ms;
    out[24] = s->policy.retention_ms;
    out[25] = POLICY_VERSION;
    for (unsigned i=0;i<4;i++) out[26+i] = sent[i]; /* All zero when nothing was sent. */
    out[30] = controller.session;
    out[31] = evidence.warm;
    out[32] = evidence.phase_known;
    out[33] = evidence.phase;
    out[34] = controller.rx.accepted;
    out[35] = controller.rx.corrupt;
    out[36] = controller.foreign;
    out[37] = controller.gaps;
    out[38] = controller.ignition.level;
    out[39] = controller.ignition.rejected;
}
