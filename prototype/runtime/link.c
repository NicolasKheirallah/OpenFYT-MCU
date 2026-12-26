#include "link.h"
#include "crc.h"

static void increment(uint32_t *value)
{
    if (*value < UINT32_MAX) (*value)++;
}

static void store(uint8_t *p, uint32_t v)
{
    for (unsigned i=0;i<4;i++) p[i] = (uint8_t)(v >> (8U*i));
}

static uint32_t fetch(const uint8_t *p)
{
    uint32_t v = 0;
    for (unsigned i=0;i<4;i++) v |= (uint32_t)p[i] << (8U*i);
    return v;
}

static uint32_t checksum(const uint8_t *body)
{
    uint32_t crc = UINT32_MAX;
    for (unsigned i=0;i<LINK_BODY-4;i++) crc = crc_byte(crc,body[i]);
    return ~crc;
}

void link_encode(LinkMessage m, uint8_t frame[LINK_FRAME])
{
    uint8_t body[LINK_BODY];
    body[0] = LINK_VERSION;
    body[1] = m.kind;
    store(body+2,m.session);
    store(body+6,m.token);
    store(body+10,checksum(body));
    unsigned code = 0;
    for (unsigned i=0;i<LINK_BODY;i++) {
        frame[i+1U] = body[i];
        if (!body[i]) {
            frame[code] = (uint8_t)(i+1U-code);
            code = i+1U;
        }
    }
    frame[code] = (uint8_t)(LINK_BODY+1U-code);
    frame[LINK_FRAME-1] = 0;
}

void link_init(LinkParser *p)
{
    p->accepted = p->corrupt = p->unsupported = 0;
    p->used = 0;
}

/* Decodes in place. Every valid frame has exactly LINK_FRAME-1 nonzero bytes. */
static bool decode(uint8_t *data)
{
    unsigned code = 0;
    while (code < LINK_FRAME-1) {
        unsigned next = code + data[code];
        if (next > LINK_FRAME-1) return false;
        data[code] = 0;
        code = next;
    }
    return true;
}

bool link_feed(LinkParser *p, uint8_t byte, LinkMessage *m)
{
    if (byte) {
        if (p->used < LINK_FRAME-1) p->data[p->used++] = byte;
        else p->used = LINK_FRAME;
        return false;
    }
    unsigned used = p->used;
    p->used = 0;
    if (!used) return false;
    const uint8_t *body = p->data+1;
    if (used != LINK_FRAME-1 || !decode(p->data) || fetch(body+10) != checksum(body)) {
        increment(&p->corrupt);
        return false;
    }
    if (body[0] != LINK_VERSION) {
        increment(&p->unsupported);
        return false;
    }
    increment(&p->accepted);
    m->kind = body[1];
    m->session = fetch(body+2);
    m->token = fetch(body+6);
    return true;
}
