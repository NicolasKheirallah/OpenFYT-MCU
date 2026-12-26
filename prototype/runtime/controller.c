#include "controller.h"

static void increment(uint32_t *value)
{
    if (*value < UINT32_MAX) (*value)++;
}

static void record(Retained *r, SupPhase phase)
{
    r->phase = (uint32_t)phase;
    r->phase_inverse = ~(uint32_t)phase;
}

ResetEvidence retained_start(Retained *r)
{
    ResetEvidence e;
    e.warm = r->boots == ~r->boots_inverse && r->boots;
    e.phase_known = e.warm && r->phase == ~r->phase_inverse && r->phase <= SUP_DEGRADED;
    e.phase = e.phase_known ? (SupPhase)r->phase : SUP_OFF;
    e.session = e.warm && r->boots < UINT32_MAX ? r->boots+1U : 1U;
    r->boots = e.session;
    r->boots_inverse = ~e.session;
    record(r,SUP_OFF);
    return e;
}

bool controller_init(Controller *c, SupPolicy policy, Retained *retained, uint32_t session,
                     uint32_t stable_ms, uint32_t repeat_ms, uint32_t tick)
{
    if (!c || !retained || !session || !repeat_ms || stable_ms > INT32_MAX ||
        !sup_init(&c->sup,policy,tick)) return false;
    filter_init(&c->ignition,false,stable_ms,tick);
    link_init(&c->rx);
    c->retained = retained;
    c->session = session;
    c->repeat_ms = repeat_ms;
    c->host = c->sent_tick = c->sent_token = 0;
    c->foreign = c->gaps = 0;
    record(retained,SUP_OFF);
    return true;
}

static void send(Controller *c, uint32_t tick, SupInput input, uint32_t token)
{
    if (sup_input(&c->sup,tick,input,token) == SUP_CLOCK_GAP) increment(&c->gaps);
    if (c->retained->phase != (uint32_t)c->sup.phase) record(c->retained,c->sup.phase);
}

static void receive(Controller *c, uint32_t tick, LinkMessage m)
{
    if (!m.token || (m.kind != LINK_READY && m.kind != LINK_ACK && m.kind != LINK_RESTART)) {
        increment(&c->rx.unsupported);
    } else if (m.kind == LINK_RESTART) {
        /* A repeated announcement of one host start is a single event. */
        if (m.token == c->host) return;
        c->host = m.token;
        send(c,tick,SUP_HOST_RESTART,0);
    } else if (m.session != c->session) {
        increment(&c->foreign);
    } else {
        send(c,tick,m.kind == LINK_READY ? SUP_READY : SUP_ACK,m.token);
    }
}

void controller_event(Controller *c, InputEvent e)
{
    LinkMessage m;
    if (e.kind == INPUT_LEVEL) {
        if (filter_sample(&c->ignition,e.tick,e.value != 0))
            send(c,e.tick,c->ignition.level ? SUP_ON : SUP_OFF_INPUT,0);
    } else if (e.kind == INPUT_BYTE && link_feed(&c->rx,e.value,&m)) {
        receive(c,e.tick,m);
    }
}

bool controller_poll(Controller *c, uint32_t tick, uint8_t frame[LINK_FRAME])
{
    send(c,tick,SUP_TICK,0);
    SupPhase phase = c->sup.phase;
    bool ready = phase == SUP_BOOT || phase == SUP_RESUME;
    if (!ready && phase != SUP_PENDING) return false;
    if (c->sent_token == c->sup.token && tick - c->sent_tick < c->repeat_ms) return false;
    c->sent_token = c->sup.token;
    c->sent_tick = tick;
    LinkMessage m;
    m.kind = ready ? LINK_NEED_READY : LINK_NEED_SLEEP;
    m.session = c->session;
    m.token = c->sup.token;
    link_encode(m,frame);
    return true;
}
