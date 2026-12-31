#include "audio.h"
#include "power_mgr.h"
#include "core_internal.h"

static uint32_t left(const Core *c, uint32_t until) { return (int32_t)(until-c->now)>0 ? until-c->now : 0; }

bool audio_options_valid(const AudioOptions *o) {
    static const uint8_t lim[10]={4,4,50,100,100,150,150,50,15,0};
    for(unsigned i=0;i<GAIN_SLOTS;++i) if(o->source_gain[i][1]>4) return false;
    const uint8_t *raw=(const uint8_t *)o+14;
    for(unsigned i=0;i<10;++i) if(raw[i]>lim[i]) return false;
    return true;
}
bool audio_up(const Core *c) {
    return c->power==PWR_RUN && (c->acc || power_rap_keep_on(c)) && !c->soft && !c->low && !c->reboot && !c->soft_at;
}
bool audio_reverse(const Core *c) {
    return c->reverse || c->can_reverse || (c->veh_host_flags&VEH_REVERSE);
}
uint32_t audio_amp_delay(const Core *c) {
    const AudioOptions *o=&c->set.audio;
    uint8_t wait=c->warm && o->amp_warm_ds ? o->amp_warm_ds : o->amp_start_ds;
    return wait ? wait*100u : AMP_DELAY;
}
static uint32_t amp_rest_left(const Core *c) {
    if(!c->amp_off_at) return 0;
    uint32_t gone=core_age(c,c->amp_off_at);
    if(gone>0x40000000u) return 0;
    uint32_t rest=c->set.audio.amp_rest_ds*100u;
#if OPENFYT_AMP_CYCLE_MAX > 0
    if(c->audio.cycle_hold) {
        rest+=OPENFYT_AMP_CYCLE_BACKOFF_MS;
        if(rest>0x40000000u) rest=0x40000000u;
    }
#endif
    return gone<rest ? rest-gone : 0;
}
#if OPENFYT_AMP_CYCLE_MAX > 0
enum { AMP_CYCLE_SLOTS=4 };
static unsigned amp_cycle_limit(void) {
    return OPENFYT_AMP_CYCLE_MAX<AMP_CYCLE_SLOTS ? OPENFYT_AMP_CYCLE_MAX : AMP_CYCLE_SLOTS;
}
/* Wrap-safe count of rising edges still inside the window. */
static unsigned amp_cycle_recent(const Core *c) {
    const AudioLog *a=&c->audio;
    unsigned n=0;
    for(unsigned i=0;i<a->cycle_count;++i) {
        uint32_t gone=core_age(c,a->cycle_at[i]);
        if(gone<=0x40000000u && gone<OPENFYT_AMP_CYCLE_WINDOW_MS) ++n;
    }
    return n;
}
static void amp_cycle_prune(Core *c) {
    AudioLog *a=&c->audio;
    uint8_t keep=0;
    for(unsigned i=0;i<a->cycle_count;++i) {
        uint32_t gone=core_age(c,a->cycle_at[i]);
        if(gone<=0x40000000u && gone<OPENFYT_AMP_CYCLE_WINDOW_MS) a->cycle_at[keep++]=a->cycle_at[i];
    }
    a->cycle_count=keep;
    if(a->cycle_hold && !amp_rest_left(c)) a->cycle_hold=false;
}
void audio_amp_cycle_edge(Core *c) {
    AudioLog *a=&c->audio;
    amp_cycle_prune(c);
    if(a->cycle_count<AMP_CYCLE_SLOTS) ++a->cycle_count;
    for(unsigned i=a->cycle_count-1;i>0;--i) a->cycle_at[i]=a->cycle_at[i-1];
    a->cycle_at[0]=c->now;
}
void audio_amp_cycle_gate(Core *c, bool wish) {
    AudioLog *a=&c->audio;
    amp_cycle_prune(c);
    if(a->cycle_count<amp_cycle_limit() || c->out.amp==PIN_HIGH) {
        a->cycle_hold=false;
        return;
    }
    if(!wish || a->cycle_hold || !audio_up(c) || !c->alive || !c->ready) return;
    if(!c->amp_off_at) c->amp_off_at=c->now ? c->now : UINT32_MAX;
    a->cycle_hold=true;
    core_sat_inc16(&a->amp_blocked);
}
#endif
bool audio_amp_resting(const Core *c) { return amp_rest_left(c)!=0; }
bool audio_amp_start_allowed(const Core *c) {
    if(!(c->power==PWR_RUN && c->alive && c->ready && !c->amp_off_at && audio_up(c)) || c->amp_fault) return false;
#if OPENFYT_AMP_CYCLE_MAX > 0
    if(amp_cycle_recent(c)>=amp_cycle_limit()) return false;
#endif
#if OPENFYT_DSP_GATE
    if(!c->dsp_run || !c->dsp_routed || core_age(c,c->dsp_preamp)<100u) return false;
#endif
    return true;
}
uint8_t audio_amp_state(const Core *c, uint32_t *remaining) {
    const Policy *p=&c->set.policy;
    uint32_t warm=p->amp_on_ds*100u;
    *remaining=0;
    if(c->out.amp==PIN_HIGH) {
        if(c->amp_off_until) { *remaining=left(c,c->amp_off_until); return AMP_STOPPING; }
        uint32_t gone=core_age(c,c->amp_on_at);
        if(gone>warm) gone=warm+1;
        if(gone<warm) { *remaining=warm-gone; return AMP_WARMING; }
        return AMP_IS_ON;
    }
    bool always=(p->flags&POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off;
    if(!(c->set.lines&LINE_AMP) && !always) return AMP_IS_OFF;
    if(!audio_amp_start_allowed(c)) {
        if(c->amp_off_at) *remaining=amp_rest_left(c);
        return AMP_INHIBITED;
    }
    uint32_t delay=audio_amp_delay(c), gone=core_age(c,c->amp_at);
    if(c->amp_due && gone<delay) *remaining=delay-gone;
    uint32_t rest=amp_rest_left(c);
    if(rest>*remaining) *remaining=rest;
    return AMP_PENDING;
}
uint8_t audio_quiet_cause(const Core *c) {
    if(c->out.mute==PIN_RELEASED) return QUIET_DEBUG;
    if(c->out.mute!=PIN_HIGH) return QUIET_NONE;
    uint8_t why=c->host_silent ? QUIET_HOST : c->quiet_why;
    return why==QUIET_REVERSE && !audio_reverse(c) ? QUIET_NONE : why;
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
static bool audio_resting(const Core *c, bool rev) {
    const uint8_t *was=c->audio.level;
    return c->out.sleep && was[TRACE_POWER]==(uint8_t)c->power && was[TRACE_ACC]==c->acc &&
        was[TRACE_LOW]==c->low && was[TRACE_REVERSE]==rev;
}
void audio_record(Core *c) {
    if(!FEATURE_AUDIO_LOG) return;
    AudioLog *a=&c->audio;
    bool rev=audio_reverse(c);
    if(audio_resting(c,rev)) return;
    if(c->quiet_why==QUIET_REVERSE && !rev) c->quiet_why=QUIET_NONE;
    /* In the order of the TRACE_ numbers. The three zeros and AVDD are worked out below. */
    static const uint16_t signals[]={
        FIELD(AS_8,power), FIELD(AS_8,acc), FIELD(AS_8,low), FIELD(AS_8,crank_held), 0, FIELD(AS_8,ready),
        FIELD(AS_8,source), FIELD(AS_8,standby), FIELD(AS_8,user_muted), FIELD(AS_8,mute_reason), FIELD(AS_8,mute_more),
        FIELD(AS_8,out.unmute), FIELD(AS_8,out.mute), 0, 0, FIELD(AS_8,out.amp), FIELD(AS_8,set.avdd), FIELD(AS_8,out.beep) };
    _Static_assert(sizeof signals/sizeof *signals==TRACE_SIGNALS && TRACE_REVERSE==4 && TRACE_PA13_CAUSE==13 && TRACE_AMP_STATE==14 &&
        TRACE_GAIN==16,"same order as TRACE_");
    uint32_t remaining;
    uint8_t before=a->level[TRACE_PB13], now[TRACE_SIGNALS];
    (void)PACK(c,now,signals);
    now[TRACE_REVERSE]=rev; now[TRACE_PA13_CAUSE]=audio_quiet_cause(c); now[TRACE_AMP_STATE]=audio_amp_state(c,&remaining);
    if(c->out.avdd0==PIN_RELEASED) now[TRACE_GAIN]=0xFF;
    bool primed=a->primed, amp_was=before==PIN_HIGH, amp_is=now[TRACE_PB13]==PIN_HIGH, rise=amp_is && !amp_was;
    /* Before the first complete tick there is no previous pin level to count an edge from. */
    if(primed) {
        if(rise) core_sat_inc16(&a->amp_starts);
        if(!amp_is && amp_was) core_sat_inc16(&a->amp_stops);
        if(now[TRACE_CRANK] && !a->level[TRACE_CRANK]) core_sat_inc16(&a->crank_mutes);
        uint8_t g_now=now[TRACE_GAIN], g_was=a->level[TRACE_GAIN];
        if(g_now!=g_was && g_now!=0xFF && g_was!=0xFF) core_sat_inc16(&a->gain_changes);
    }
    if(now[TRACE_ACC] && (!primed || !a->level[TRACE_ACC])) a->supply_min=0xFF;
    if(!c->out.sleep && c->in.supply<a->supply_min) a->supply_min=c->in.supply;
    if(rise) a->supply_amp=0xFF;
    if(amp_is) {
        ++a->amp_ms;
        if(core_age(c,c->amp_on_at)<2000u && c->in.supply<a->supply_amp) a->supply_amp=c->in.supply;
    }
    bool muted=audio_up(c) && (now[TRACE_PB6]!=PIN_HIGH || now[TRACE_PA13]==PIN_HIGH);
    if(muted) {
        if(!a->muted_up) a->muted_at=c->now;
        else if(core_age(c,a->muted_at)>0x40000000u) a->muted_at=c->now-0x40000000u;
        uint32_t dur=core_age(c,a->muted_at);
        if(dur>a->longest_mute) a->longest_mute=dur;
    }
    a->muted_up=muted;
    for(uint8_t i=0;i<TRACE_SIGNALS;++i) {
        if(!primed || now[i]!=a->level[i]) audio_note(c,i,now[i]);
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
static uint8_t *put_be16_sat(uint8_t *to, uint32_t v) { return core_be16(to,v>UINT16_MAX ? UINT16_MAX : v); }
void audio_diag(const Core *c, uint8_t out[AUDIO_DIAG]) {
    uint32_t amp, quiet=0;
    uint8_t state=audio_amp_state(c,&amp);
    if(c->out.mute==PIN_HIGH && c->sound_due && c->ready && !c->host_silent) quiet=left(c,c->sound_at);
    uint8_t f=0;
    if(c->user_muted) f|=1;
    if(c->muted) f|=2;
    if(c->out.mute==PIN_RELEASED) f|=4;
    if(c->host_silent) f|=8;
    if(!c->beep_off) f|=16;
    if(c->set.lines&LINE_AMP) f|=32;
    if(c->amp_explicit_off) f|=64;
    if(c->out.amp==PIN_RELEASED) f|=128;
    out[0]=f; out[1]=state; out[2]=c->source; out[3]=c->standby;
    (void)put_be16_sat(put_be16_sat(out+4,amp),quiet);
    out[8]=audio_quiet_cause(c);
    out[9]=c->save_failures ? 2 : c->dirty || c->save_outstanding ? 1 : 0;
    out[10]=c->set.avdd;
    uint8_t more=(uint8_t)(c->mute_more|(c->out.beep || c->beep_more ? MORE_BUZZER : 0));
#if OPENFYT_DSP_GATE
    more|=(uint8_t)(audio_dsp_diag(c)<<4);
#endif
    out[11]=more;
}
void audio_stats(const Core *c, uint8_t out[AUDIO_STATS]) {
    static const uint16_t counts[]={
        FIELD(AS_16,audio.amp_starts), FIELD(AS_16,audio.amp_stops), FIELD(AS_16,audio.amp_blocked),
        FIELD(AS_16,audio.crank_mutes), FIELD(AS_16,audio.gain_changes) };
    static const uint16_t levels[]={
        FIELD(AS_8,audio.supply_min), FIELD(AS_8,audio.supply_amp), FIELD(AS_8,set.avdd), FIELD(AS_8,set.avdd) };
    const AudioLog *a=&c->audio;
    uint8_t *to=out;
    *to++=10; *to++=1;
    to=PACK(c,to,counts);
    to=core_be32(to,a->amp_ms/1000u);
    to=core_be32(to,a->muted_up ? core_age(c,a->muted_at) : 0); to=core_be32(to,a->longest_mute);
    to=PACK(c,to,levels);
    to=core_be32(to,c->out.amp==PIN_HIGH ? core_age(c,c->amp_on_at) : 0);
    *to++=c->source; *to=c->standby;
}
#if OPENFYT_DSP_GATE
uint8_t audio_dsp_diag(const Core *c) {
    /* 0 held/off, 1 settling/preamp wait, 2 ready, 3 route lost (grace). */
    uint32_t now=c->now;
    if(!c->dsp_run) return 0;
    if(!c->dsp_routed) return 3;
    if(now-c->dsp_settle<100u) return 1;
    if(c->out.amp==PIN_HIGH) return now-c->amp_on_at<300u ? 1 : 2;
    return now-c->dsp_preamp<100u ? 1 : 2;
}
#endif
