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
void __aeabi_memcpy4(void *to, const void *from, size_t n) { memcpy(to,from,n); }
void __aeabi_memclr(void *to, size_t n) { memset(to,0,n); }
void __aeabi_memclr4(void *to, size_t n) { memset(to,0,n); }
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
