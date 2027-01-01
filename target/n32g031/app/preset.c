#include "preset.h"
#include <stddef.h>

/* PRESET holds runs of an offset (two bytes, low first), a count and that many bytes. */
#ifdef PRESET
#define AT(field,offset,size) _Static_assert(offsetof(Settings,field)==(offset) && sizeof(((Settings *)0)->field)==(size),"Update LAYOUT in presets.py")
AT(policy,204,24); AT(macros,228,32); AT(can_cfg,260,88); AT(audio,348,24); AT(power_cfg,372,36);
_Static_assert(offsetof(PowerPolicy,cal_scale_lo)==26 && offsetof(PowerPolicy,seq_panel_ds)==31,"Update CALIBRATION in presets.py");

static const uint8_t mark[sizeof ((Settings *)0)->preset]={PRESET_ID}, runs[]={PRESET};
PresetResult preset_apply(Settings *s) {
    bool same=true;
    for(unsigned i=0;i<sizeof mark;++i) { same=same && s->preset[i]==mark[i]; s->preset[i]=mark[i]; }
    if(same) return PRESET_NONE;
    for(unsigned at=0;at<sizeof runs;) {
        uint8_t *to=(uint8_t *)s+(runs[at]|(unsigned)runs[at+1]<<8);
        uint8_t encoded=runs[at+2];
        unsigned count=encoded&0x7F;
        at+=3;
        for(;count;--count) *to++=encoded&0x80 ? 0 : runs[at++];
    }
    /* A new policy can clash with power limits that were set on the unit. The chosen settings win. */
    if(!settings_valid(s)) power_limits_default(&s->power_cfg);
    return settings_valid(s) ? PRESET_APPLIED : PRESET_REFUSED;
}
#else
PresetResult preset_apply(Settings *s) { (void)s; return PRESET_NONE; }
#endif
