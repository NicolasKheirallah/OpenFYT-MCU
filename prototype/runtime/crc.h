#ifndef OPENFYT_CRC_H
#define OPENFYT_CRC_H
#include <stdint.h>

/* CRC-32 as in zlib. Start with UINT32_MAX and invert the final value. */
uint32_t crc_byte(uint32_t crc, uint32_t byte);
#endif
