/* The few support routines that the compiler expects from a C library. */
#include <stddef.h>
#include <stdint.h>

void *memcpy(void *restrict to, const void *restrict from, size_t n) {
    uint8_t *d=to; const uint8_t *s=from;
    while(n--) *d++=*s++;
    return to;
}
void *memset(void *to, int value, size_t n) {
    uint8_t *d=to;
    while(n--) *d++=(uint8_t)value;
    return to;
}
void __aeabi_memcpy(void *to, const void *from, size_t n) { memcpy(to,from,n); }
void __aeabi_memcpy4(void *to, const void *from, size_t n) {
    uint32_t *d=to; const uint32_t *s=from;
    for(;n>=4;n-=4) *d++=*s++;
    if(n) memcpy(d,s,n);
}
void __aeabi_memclr(void *to, size_t n) { memset(to,0,n); }
void __aeabi_memclr4(void *to, size_t n) {
    uint32_t *d=to;
    for(;n>=4;n-=4) *d++=0;
    if(n) memset(d,0,n);
}
void __aeabi_memset(void *to, size_t n, int value) { memset(to,value,n); }
/* Quotient in r0 and remainder in r1, which is what both calls below must return. */
uint64_t __aeabi_uidivmod(uint32_t n, uint32_t d) {
    uint32_t q=0, r=0;
    if(d) for(int i=31;i>=0;--i) {
        r=r<<1|(n>>i&1);
        if(r>=d) { r-=d; q|=1u<<i; }
    }
    return (uint64_t)r<<32|q;
}
uint32_t __aeabi_uidiv(uint32_t n, uint32_t d) { return (uint32_t)__aeabi_uidivmod(n,d); }
/* The M0 cannot load a word directly from an unaligned wire record. */
uint32_t __aeabi_uread4(const volatile uint8_t *p) {
    return p[0] | (uint32_t)p[1]<<8 | (uint32_t)p[2]<<16 | (uint32_t)p[3]<<24;
}
uint64_t __aeabi_uread8(const volatile uint8_t *p) {
    return (uint64_t)__aeabi_uread4(p) | (uint64_t)__aeabi_uread4(p+4)<<32;
}
uint64_t __aeabi_uwrite8(uint64_t v, volatile uint8_t *p) {
    uint64_t rest=v;
    for(unsigned i=0;i<8;++i) { p[i]=(uint8_t)rest; rest>>=8; }
    return v;
}
