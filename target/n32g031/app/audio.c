#include "audio.h"
#include "power_mgr.h"
#include "core_internal.h"

static uint32_t left(const Core *c, uint32_t until) { return (int32_t)(until-c->now)>0 ? until-c->now : 0; }

bool audio_options_valid(const AudioOptions *o) {
    for(unsigned i=0;i<GAIN_SLOTS;++i) if(o->source_gain[i][1]>4) return false;
    return o->call_gain<=4 && o->reverse_gain<=4 && o->gain_mute_10ms<=50 && o->source_mute_10ms<=100 &&
        o->amp_rest_ds<=100 && o->amp_start_ds<=150 && o->amp_warm_ds<=150 && o->reverse_lag_ds<=50 &&
        o->flags<16 && !o->spare;
}
bool audio_up(const Core *c) {
    return c->power==PWR_RUN && (c->acc || power_rap_keep_on(c)) && !c->soft && !c->low && !c->reboot && !c->soft_at;
}
bool audio_reverse(const Core *c) {
    return c->reverse || c->can_reverse || (c->veh_host_flags&VEH_REVERSE);
}
uint8_t audio_gain(const Core *c) {
    const AudioOptions *o=&c->set.audio;
    if(audio_reverse(c) && o->reverse_gain) return (uint8_t)(o->reverse_gain-1);
    if(c->call && o->call_gain) return (uint8_t)(o->call_gain-1);
    for(unsigned i=0;i<GAIN_SLOTS;++i)
        if(o->source_gain[i][1] && o->source_gain[i][0]==c->source) return (uint8_t)(o->source_gain[i][1]-1);
    return c->set.gain;
}
uint32_t audio_amp_delay(const Core *c) {
    const AudioOptions *o=&c->set.audio;
    uint8_t wait=c->warm && o->amp_warm_ds ? o->amp_warm_ds : o->amp_start_ds;
    return wait ? wait*100u : AMP_DELAY;
}
bool audio_amp_resting(const Core *c) {
    return c->amp_off_at && core_age(c,c->amp_off_at)<c->set.audio.amp_rest_ds*100u;
}
uint8_t audio_amp_state(const Core *c, uint32_t *remaining) {
    const Policy *p=&c->set.policy;
    uint32_t warm=p->amp_on_ds*100u;
    *remaining=0;
    if(c->out.amp==PIN_HIGH) {
        if(c->amp_off_until) { *remaining=left(c,c->amp_off_until); return AMP_STOPPING; }
        if(core_age(c,c->amp_on_at)<warm) { *remaining=warm-core_age(c,c->amp_on_at); return AMP_WARMING; }
        return AMP_IS_ON;
    }
    bool always=(p->flags&POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off;
    if(!(c->set.lines&LINE_AMP) && !always) return AMP_IS_OFF;
    if(!audio_up(c)) return AMP_INHIBITED;
    uint32_t delay=audio_amp_delay(c);
    if(c->amp_due && core_age(c,c->amp_at)<delay) *remaining=delay-core_age(c,c->amp_at);
    if(audio_amp_resting(c)) {
        uint32_t rest=c->set.audio.amp_rest_ds*100u-core_age(c,c->amp_off_at);
        if(rest>*remaining) *remaining=rest;
    }
    return AMP_PENDING;
}
uint8_t audio_quiet_cause(const Core *c) {
    if(c->out.mute==PIN_RELEASED) return QUIET_DEBUG;
    if(c->out.mute!=PIN_HIGH) return QUIET_NONE;
    return c->host_silent ? QUIET_HOST : c->quiet_why;
}

/* -- Record ----------------------------------------------------------- */
void audio_note(Core *c, uint8_t signal, uint8_t value) {
    if(!FEATURE_AUDIO_LOG) return;
    AudioLog *a=&c->audio;
    unsigned slot=a->traced%TRACE_MAX;
    a->trace_at[slot]=c->now; a->trace_sig[slot]=signal; a->trace_val[slot]=value;
    /* Keeps its place in the ring when the count wraps. */
    if(++a->traced>=60000u) a->traced=(uint16_t)(a->traced-TRACE_MAX*1000u);
}
/* Asleep the lines rest from the tick on that changed the power state. Only these can still change. */
static bool audio_resting(const Core *c) {
    const uint8_t *was=c->audio.level;
    return c->out.sleep && was[TRACE_POWER]==(uint8_t)c->power && was[TRACE_ACC]==c->acc &&
        was[TRACE_LOW]==c->low && was[TRACE_REVERSE]==audio_reverse(c);
}
void audio_record(Core *c) {
    if(!FEATURE_AUDIO_LOG) return;
    AudioLog *a=&c->audio;
    if(audio_resting(c)) return;
    /* In the order of the TRACE_ numbers. The three zeros and the gain are worked out below. */
    static const uint16_t signals[]={
        FIELD(AS_8,power), FIELD(AS_8,acc), FIELD(AS_8,low), FIELD(AS_8,crank_held), 0, FIELD(AS_8,ready),
        FIELD(AS_8,source), FIELD(AS_8,call), FIELD(AS_8,user_muted), FIELD(AS_8,mute_reason), FIELD(AS_8,mute_more),
        FIELD(AS_8,out.unmute), FIELD(AS_8,out.mute), 0, 0, FIELD(AS_8,out.amp), FIELD(AS_8,gain_now), FIELD(AS_8,out.beep) };
    _Static_assert(sizeof signals/sizeof *signals==TRACE_SIGNALS && TRACE_REVERSE==4 && TRACE_PA13_CAUSE==13 && TRACE_AMP_STATE==14 &&
        TRACE_GAIN==16,"same order as TRACE_");
    uint32_t remaining;
    uint8_t before=a->level[TRACE_PB13], now[TRACE_SIGNALS];
    (void)PACK(c,now,signals);
    now[TRACE_REVERSE]=audio_reverse(c); now[TRACE_PA13_CAUSE]=audio_quiet_cause(c); now[TRACE_AMP_STATE]=audio_amp_state(c,&remaining);
    if(c->out.gain0==PIN_RELEASED) now[TRACE_GAIN]=0xFF;
    bool rise=now[TRACE_PB13]==PIN_HIGH && before!=PIN_HIGH, fall=now[TRACE_PB13]!=PIN_HIGH && before==PIN_HIGH;
    if(a->primed) {
        if(rise) core_sat_inc16(&a->amp_starts);
        if(fall) core_sat_inc16(&a->amp_stops);
        if(now[TRACE_CRANK] && !a->level[TRACE_CRANK]) core_sat_inc16(&a->crank_mutes);
        if(now[TRACE_GAIN]!=a->level[TRACE_GAIN] && now[TRACE_GAIN]!=0xFF && a->level[TRACE_GAIN]!=0xFF) core_sat_inc16(&a->gain_changes);
    }
    if(now[TRACE_ACC] && (!a->primed || !a->level[TRACE_ACC])) a->supply_min=0xFF;
    if(!c->out.sleep && c->in.supply<a->supply_min) a->supply_min=c->in.supply;
    if(rise) a->supply_amp=0xFF;
    if(now[TRACE_PB13]==PIN_HIGH) {
        ++a->amp_ms;
        if(core_age(c,c->amp_on_at)<2000u && c->in.supply<a->supply_amp) a->supply_amp=c->in.supply;
    }
    bool muted=audio_up(c) && (now[TRACE_PB6]!=PIN_HIGH || now[TRACE_PA13]==PIN_HIGH);
    if(muted && !a->muted_up) a->muted_at=c->now;
    a->muted_up=muted;
    if(muted && core_age(c,a->muted_at)>a->longest_mute) a->longest_mute=core_age(c,a->muted_at);
    for(uint8_t i=0;i<TRACE_SIGNALS;++i) {
        if(!a->primed || now[i]!=a->level[i]) audio_note(c,i,now[i]);
        a->level[i]=now[i];
    }
    a->primed=true;
}
void audio_clear(Core *c) {
    AudioLog *a=&c->audio;
    a->amp_starts=a->amp_stops=a->amp_blocked=a->crank_mutes=a->gain_changes=0;
    a->amp_ms=a->longest_mute=0; a->muted_at=c->now;
    a->supply_min=a->supply_amp=0xFF;
}

/* -- Reports ---------------------------------------------------------- */
void audio_diag(const Core *c, uint8_t out[AUDIO_DIAG]) {
    uint32_t amp, quiet=0;
    uint8_t state=audio_amp_state(c,&amp);
    if(c->out.mute==PIN_HIGH && c->sound_due && c->ready && !c->host_silent) quiet=left(c,c->sound_at);
    out[0]=(uint8_t)((c->user_muted ? 1 : 0)|(c->muted ? 2 : 0)|(c->out.mute==PIN_RELEASED ? 4 : 0)
        |(c->host_silent ? 8 : 0)|(c->beep_off ? 0 : 16)|(c->set.lines&LINE_AMP ? 32 : 0)
        |(c->amp_explicit_off ? 64 : 0)|(c->out.amp==PIN_RELEASED ? 128 : 0));
    out[1]=state; out[2]=c->source; out[3]=c->call;
    (void)core_be16(core_be16(out+4,amp>UINT16_MAX ? UINT16_MAX : amp),quiet>UINT16_MAX ? UINT16_MAX : quiet);
    out[8]=audio_quiet_cause(c);
    out[9]=c->save_failures ? 2 : c->dirty || c->save_outstanding ? 1 : 0;
    out[10]=c->gain_now; out[11]=(uint8_t)(c->mute_more|(c->out.beep || c->beep_more ? MORE_BUZZER : 0));
}
unsigned audio_trace(const Core *c, uint8_t out[AUDIO_TRACE]) {
    const AudioLog *a=&c->audio;
    unsigned count=a->traced<TRACE_MAX ? a->traced : TRACE_MAX;
    uint8_t *to=out;
    *to++=9; *to++=1;
    to=core_be32(to,c->now); to=core_be16(to,a->traced); *to++=(uint8_t)count;
    unsigned slot=(a->traced-count)%TRACE_MAX;
    for(unsigned i=0;i<count;++i) {
        to=core_be32(to,a->trace_at[slot]); *to++=a->trace_sig[slot]; *to++=a->trace_val[slot];
        if(++slot==TRACE_MAX) slot=0;
    }
    return (unsigned)(to-out);
}
void audio_stats(const Core *c, uint8_t out[AUDIO_STATS]) {
    static const uint16_t counts[]={
        FIELD(AS_16,audio.amp_starts), FIELD(AS_16,audio.amp_stops), FIELD(AS_16,audio.amp_blocked),
        FIELD(AS_16,audio.crank_mutes), FIELD(AS_16,audio.gain_changes) };
    static const uint16_t levels[]={
        FIELD(AS_8,audio.supply_min), FIELD(AS_8,audio.supply_amp), FIELD(AS_8,set.gain), FIELD(AS_8,gain_now) };
    const AudioLog *a=&c->audio;
    uint8_t *to=out;
    *to++=10; *to++=1;
    to=PACK(c,to,counts);
    to=core_be32(to,a->amp_ms/1000u);
    to=core_be32(to,a->muted_up ? core_age(c,a->muted_at) : 0); to=core_be32(to,a->longest_mute);
    to=PACK(c,to,levels);
    to=core_be32(to,c->out.amp==PIN_HIGH ? core_age(c,c->amp_on_at) : 0);
    *to++=c->source; *to=c->call;
}
