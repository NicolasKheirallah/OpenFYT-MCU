#ifndef OPENFYT_IMAGE_H
#define OPENFYT_IMAGE_H
#include <stdbool.h>
#include <stdint.h>

/* True when the application in flash has the length and CRC-32 that build.py stored in it.
 * Overwrites image_scratch, so call it only before the receive buffers there are in use. */
extern uint32_t image_scratch[256];
bool image_valid(void);
/* The stored CRC-32. It differs from build to build, so it identifies the installed image. */
uint32_t image_id(void);
#endif
