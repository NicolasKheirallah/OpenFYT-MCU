#ifndef OPENFYT_IMAGE_H
#define OPENFYT_IMAGE_H
#include <stdbool.h>
#include <stdint.h>

/* True when the application in flash has the length and CRC-32 that build.py stored in it. */
bool image_valid(void);
/* The stored CRC-32. It differs from build to build, so it identifies the installed image. */
uint32_t image_id(void);
#endif
