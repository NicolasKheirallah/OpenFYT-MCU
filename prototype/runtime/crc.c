#include "crc.h"

uint32_t crc_byte(uint32_t crc, uint32_t byte)
{
    crc ^= byte & 0xffU;
    for (unsigned i=0;i<8;i++)
        crc = (crc>>1) ^ ((crc&1U) ? UINT32_C(0xedb88320) : 0U);
    return crc;
}
