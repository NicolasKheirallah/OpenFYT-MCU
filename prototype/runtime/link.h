#ifndef OPENFYT_LINK_H
#define OPENFYT_LINK_H
#include <stdbool.h>
#include <stdint.h>

/* Synthetic host link LNK-001. Not a vendor protocol and not wire compatible with one.
 * Body: version, kind, session (4), token (4), CRC-32 of the first ten bytes (4).
 * Integers are little endian. The body is COBS encoded and ends with a zero byte. */
enum { LINK_VERSION = 1, LINK_BODY = 14, LINK_FRAME = LINK_BODY + 2 };
typedef enum {
    LINK_READY = 1,       /* Host: answers NEED_READY. */
    LINK_ACK = 2,         /* Host: answers NEED_SLEEP. */
    LINK_RESTART = 3,     /* Host: token is a nonzero number new for each host start. */
    LINK_NEED_READY = 65, /* Controller. */
    LINK_NEED_SLEEP = 66  /* Controller. */
} LinkKind;
typedef struct { uint32_t session, token; uint8_t kind; } LinkMessage;
typedef struct {
    uint32_t accepted, corrupt, unsupported;
    unsigned used;          /* LINK_FRAME means the frame is already too long. */
    uint8_t data[LINK_FRAME];
} LinkParser;

void link_encode(LinkMessage message, uint8_t frame[LINK_FRAME]);
void link_init(LinkParser *parser);
/* True when this byte completes a valid frame. */
bool link_feed(LinkParser *parser, uint8_t byte, LinkMessage *message);
#endif
