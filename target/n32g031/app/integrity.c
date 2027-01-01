#include "image.h"

/* Defined in image.c and filled in by build.py: magic, length of the image in bytes, and
 * the CRC-32 of every byte of it except the CRC itself. The magic is for the host tools. */
extern const volatile uint32_t image_check[3];
enum { APPLICATION=0x08002000, LIMIT=0xC800, SHORTEST=0x340 };

#define STEP (crc=crc>>8^table[(uint8_t)crc])
static uint32_t over(const uint32_t *table, uint32_t crc, const uint32_t *word, const uint32_t *end) {
    while(word<end) { crc^=*word++; STEP; STEP; STEP; STEP; }
    return crc;
}

/* A byte a step: a 16-word table delays every start noticeably. The 1 KB table is made in
 * RAM because flash is short, and not on the stack because that would hide the peak in Health. */
bool image_valid(void) {
    uint32_t *table=image_scratch;
    const uint32_t *word=(const uint32_t *)APPLICATION, *stored=(const uint32_t *)&image_check[2];
    uint32_t length=image_check[1];
    if(length<SHORTEST || length>LIMIT || length&3) return false;
    for(unsigned i=0;i<256;++i) {
        uint32_t crc=i;
        for(unsigned bit=0;bit<8;++bit) crc=crc>>1^(0xEDB88320u&-(crc&1u));
        table[i]=crc;
    }
    return ~over(table,over(table,UINT32_MAX,word,stored),stored+1,word+length/4)==*stored;
}
uint32_t image_id(void) { return image_check[2]; }
