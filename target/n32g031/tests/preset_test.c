/* Answers preset_test.py: would the firmware accept these settings? Reads lines from standard input.
 *   run HEX       runs as in app/preset.c over the default settings: prints 1 or 0
 *   profile N     prints the bytes of a power profile */
#include <stdio.h>
#include <string.h>
#include "core.h"
#include "power_mgr.h"

int main(void) {
    static char line[4096];
    while(fgets(line,sizeof line,stdin)) {
        unsigned n;
        if(sscanf(line,"profile %u",&n)==1) {
            PowerPolicy p={0}; power_policy_profile(&p,(uint8_t)n);
            for(unsigned i=0;i<sizeof p;++i) printf("%02x",((const uint8_t *)&p)[i]);
            puts(""); continue;
        }
        if(strncmp(line,"run ",4)) return 1;
        uint8_t data[2048]; unsigned size=0, v; int used;
        for(const char *at=line+4;size<sizeof data && sscanf(at,"%2x%n",&v,&used)==1;at+=used) data[size++]=(uint8_t)v;
        Settings s; settings_default(&s);
        for(unsigned at=0;at+3<=size;) {
            unsigned to=data[at]|(unsigned)data[at+1]<<8;
            unsigned count=data[at+2]&0x7F, literal=(data[at+2]&0x80)==0;
            if(to+count>sizeof s || at+3+count*literal>size) return 1;
            if(literal) memcpy((uint8_t *)&s+to,data+at+3,count);
            else memset((uint8_t *)&s+to,0,count);
            at+=3+count*literal;
        }
        printf("%d\n",settings_valid(&s));
    }
    return 0;
}
