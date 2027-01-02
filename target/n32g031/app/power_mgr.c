#include "call_policy.h"
#include "power_mgr.h"
#include "core_internal.h"
#include <stddef.h>

void *memcpy(void *restrict, const void *restrict, size_t);

/* Implemented in core.c; shared ordered amp-off funnel for rest() and ask_suspend(). */
void core_amp_off_hold(Core *c);

enum {
    T_BUS_RUN = 30000,                          /* On after a wake by the vehicle bus, as long as the original stays on. */
    T_ACC_KEPT = 1000,                          /* On after the ignition when the vehicle has kept that line up already. */
    T_SLEEP_RECHECK_S = 1, SLEEP_BAD_MAX = 3,   /* A low sample asleep is checked again this soon, and believed the third time. */
    T_TREND = 5000, T_CRANK_WINDOW = 60000, T_CAL_ARM = 5000,
    ADC_STUCK = 50,                             /* Readings of zero in a row, awake. */
    /* A battery at rest is flat well above the reading at which a running unit gives up. By the
     * estimate that 12 V reads 136 this is about 11.2 V. */
    SLEEP_LOW = 127, SLEEP_LOW_MV = 11200,
    SLEEP_WEAK = 5,                             /* This close above the limit, about 0.4 V, sleep is cut short. */
    SLEEP_DEFAULT_M = 30, WAKE_LOCK_DOUBLINGS = 6
};
/* Strict suspend reply phases (AIP-019). One-shot edge guards live in PowerState. */
static uint8_t suspend_reply_phase;

/* -- Settings --------------------------------------------------------- */
/* Two neighbouring bytes, read through the whole object: a pointer to the first field must not reach the second. */
static uint16_t le16(const void *base, unsigned at) {
    const uint8_t *p=(const uint8_t *)base+at;
    return (uint16_t)(p[0]|p[1]<<8);
}
#define PAIR(policy,field) le16(policy,offsetof(PowerPolicy,field##_lo))
#define PAIRED(field) _Static_assert(offsetof(PowerPolicy,field##_hi)==offsetof(PowerPolicy,field##_lo)+1,"low byte first")
PAIRED(rap_s); PAIRED(fast_sleep_m); PAIRED(low_shut_mv); PAIRED(low_rec_mv); PAIRED(cal_scale); PAIRED(cal_off);
#undef PAIRED
static bool calibrated(const PowerPolicy *p) { return p->cal_flags&PWR_CAL_VALID; }
/* Both voltage limits are set together, and only with a calibration. */
STOCK_GCC_INLINE(static) bool has_mv_limits(const PowerPolicy *p) { return calibrated(p) && PAIR(p,low_shut_mv); }

void power_policy_default(PowerPolicy *p) { *p=(PowerPolicy){0}; }
bool power_policy_is_stock(const PowerPolicy *p) {
    const uint8_t *raw=(const uint8_t *)p;
    for(unsigned i=0;i<sizeof *p;++i) if(raw[i]) return false;
    return true;
}
/* The calibration describes the hardware. It and the voltage limits outlive a change of profile,
 * except to STOCK, which is all zero. */
void power_policy_profile(PowerPolicy *p, uint8_t profile) {
    enum { COMMON=PWR_FLAG_RAP_DOOR|PWR_FLAG_SLEEP_ADC|PWR_FLAG_WAKE_LOOP_GUARD|PWR_FLAG_LOW_BATT_DEEP|PWR_FLAG_CRANK_PROTECT };
    /* Only what comes before the voltage limits. The rest is zero, or kept with a calibration. */
    enum { SET=offsetof(PowerPolicy,low_shut_mv_lo) };
#define AT(field) [offsetof(PowerPolicy,field)]
    static const uint8_t presets[][SET]={
        {AT(version)=PWR_POLICY_VER, AT(profile)=PWR_PROF_ECONOMY, AT(flags)=COMMON, AT(sleep_mode)=SLEEP_MODE_IMMEDIATE,
         AT(rap_s_lo)=60, AT(rap_door_grace_ds)=2, AT(suspend_timeout_s)=45, AT(sleep_adc_s)=15,
         AT(crank_max_ds)=30, AT(crank_recover_ds)=15, AT(crank_max_retries)=4,
         AT(wake_limit_cnt)=5, AT(wake_window_m)=15, AT(wake_cooldown_s)=120, AT(adc_filter_shift)=2, AT(low_hyst_adc)=8},
        {AT(version)=PWR_POLICY_VER, AT(profile)=PWR_PROF_BALANCED, AT(flags)=COMMON|PWR_FLAG_ADAPTIVE_SLEEP, AT(sleep_mode)=SLEEP_MODE_ADAPTIVE,
         AT(rap_s_lo)=300&0xFF, AT(rap_s_hi)=300>>8, AT(rap_door_grace_ds)=2, AT(suspend_timeout_s)=60,
         AT(fast_sleep_m_lo)=30, AT(max_park_h)=48, AT(sleep_adc_s)=15,
         AT(crank_max_ds)=40, AT(crank_recover_ds)=15, AT(crank_max_retries)=5,
         AT(wake_limit_cnt)=5, AT(wake_window_m)=15, AT(wake_cooldown_s)=60, AT(adc_filter_shift)=2, AT(low_hyst_adc)=8},
        {AT(version)=PWR_POLICY_VER, AT(profile)=PWR_PROF_FAST_RESUME, AT(flags)=COMMON, AT(sleep_mode)=SLEEP_MODE_FAST_RESUME,
         AT(rap_s_lo)=600&0xFF, AT(rap_s_hi)=600>>8, AT(rap_door_grace_ds)=2, AT(suspend_timeout_s)=60,
         AT(fast_sleep_m_lo)=120, AT(max_park_h)=72, AT(sleep_adc_s)=10,
         AT(crank_max_ds)=40, AT(crank_recover_ds)=15, AT(crank_max_retries)=5,
         AT(wake_limit_cnt)=5, AT(wake_window_m)=15, AT(wake_cooldown_s)=60, AT(adc_filter_shift)=2, AT(low_hyst_adc)=8},
    };
#undef AT
    if(profile==PWR_PROF_STOCK) { power_policy_default(p); return; }
    if(profile==PWR_PROF_CUSTOM) { p->version=PWR_POLICY_VER; p->profile=PWR_PROF_CUSTOM; return; }
    unsigned keep=calibrated(p) ? offsetof(PowerPolicy,cal_flags) : 0;
    for(unsigned i=0;i<sizeof *p;++i) if(i<SET || i>keep) ((uint8_t *)p)[i]=i<SET ? presets[profile-1][i] : 0;
}
/* An edited preset is no longer that preset. Nothing but a preset name is no setting at all. */
APART static void relabel(PowerPolicy *p) {
    if(p->profile>=PWR_PROF_CUSTOM) return;
    if(!FEATURE_POWER_PROFILES && p->profile) { p->profile=PWR_PROF_CUSTOM; return; }
    PowerPolicy as_named=*p;
    if(FEATURE_POWER_PROFILES) power_policy_profile(&as_named,p->profile);
    else power_policy_default(&as_named);
    if(!p->profile) as_named.version=p->version;
    for(unsigned i=0;i<sizeof *p;++i)
        if(((const uint8_t *)p)[i]!=((const uint8_t *)&as_named)[i]) { p->profile=PWR_PROF_CUSTOM; return; }
    if(!p->profile) p->version=0;
}

/* Nearest converter reading for a voltage. It may be more than the 8 bits can hold. */
static uint32_t mv_to_adc(const PowerPolicy *p, uint16_t mv) {
    uint16_t scale=PAIR(p,cal_scale);
    int32_t n=((int32_t)mv-(int16_t)PAIR(p,cal_off))*256;
    return n<=0 ? 0 : ((uint32_t)n+(scale>>1))/scale;
}
uint16_t power_adc_to_mv(const PowerPolicy *p, uint8_t adc) {
    if(!calibrated(p)) return 0;
    int32_t mv=(int32_t)((uint32_t)adc*PAIR(p,cal_scale)>>8)+(int16_t)PAIR(p,cal_off);
    return mv<0 ? 0 : mv>30000 ? 30000 : (uint16_t)mv;
}

bool power_policy_valid(const PowerPolicy *p, const Policy *legacy) {
    /* Least and most of each byte from profile to low_sleep_adc. Zero is always allowed: the default.
     * rap_s and fast_sleep_m are checked as a whole below. */
    enum { FIRST=offsetof(PowerPolicy,profile), LAST=offsetof(PowerPolicy,low_sleep_adc) };
#define RANGE(field,least,most) [offsetof(PowerPolicy,field)-FIRST]={least,most}
    static const uint8_t ranges[LAST-FIRST+1][2]={
        RANGE(profile,0,PWR_PROF_MAX), RANGE(flags,0,PWR_FLAG_CAN_WAKE_VALID-1), RANGE(sleep_mode,0,SLEEP_MODE_MAX),
        RANGE(rap_s_lo,0,255), RANGE(rap_s_hi,0,255), RANGE(rap_door_grace_ds,0,100), RANGE(suspend_timeout_s,5,180),
        RANGE(fast_sleep_m_lo,0,255), RANGE(fast_sleep_m_hi,0,255), RANGE(max_park_h,0,168), RANGE(sleep_adc_s,5,255),
        RANGE(crank_max_ds,5,150), RANGE(crank_recover_ds,2,100), RANGE(crank_max_retries,0,10),
        RANGE(wake_limit_cnt,2,20), RANGE(wake_window_m,0,120), RANGE(wake_cooldown_s,5,255),
        RANGE(adc_filter_shift,0,4), RANGE(low_debounce_ds,2,200), RANGE(low_hyst_adc,2,40), RANGE(low_sleep_adc,40,115)
    };
#undef RANGE
    if(!FEATURE_POWER) return true;
    if(!p->version) return power_policy_is_stock(p);
    if(p->version!=PWR_POLICY_VER || p->cal_flags>PWR_CAL_VALID) return false;
    const uint8_t *raw=(const uint8_t *)p;
    for(unsigned i=0;i<sizeof ranges/sizeof *ranges;++i) {
        uint8_t v=raw[FIRST+i];
        if(v && (v<ranges[i][0] || v>ranges[i][1])) return false;
    }
    /* The reserved bytes at the end are zero. Without a calibration, so is all that depends on it. */
    for(unsigned i=calibrated(p) ? offsetof(PowerPolicy,seq_panel_ds) : offsetof(PowerPolicy,low_shut_mv_lo);i<sizeof *p;++i)
        if(raw[i]) return false;
    if(PAIR(p,rap_s)>1800 || PAIR(p,fast_sleep_m)>1440) return false;
    uint16_t low_mv=PAIR(p,low_shut_mv), ok_mv=PAIR(p,low_rec_mv);
    int16_t offset=(int16_t)PAIR(p,cal_off);
    if(calibrated(p) && (PAIR(p,cal_scale)<10000 || offset<-5000 || offset>5000)) return false;
    if(low_mv || ok_mv) {
        if(low_mv<9000 || low_mv>13000 || ok_mv<=low_mv || ok_mv>14500) return false;
        /* A limit that the converter cannot tell apart must be refused, not replaced by another. */
        uint32_t low=mv_to_adc(p,low_mv), ok=mv_to_adc(p,ok_mv);
        if(low<40 || ok<=low || ok>250) return false;
    }
    /* Calibrated mV limits carry their own hysteresis; the legacy byte is then ignored. */
    if(has_mv_limits(p)) return true;
    return !legacy || !p->low_hyst_adc || (legacy->low_off ? legacy->low_off : SUPPLY_LOW)+p->low_hyst_adc<=140;
}

void power_refresh(Core *c) {
    const PowerPolicy *pp=power_cfg(c);
    const Policy *old=&c->set.policy;
    PowerLimits *l=&c->pm.lim;
    if(has_mv_limits(pp)) {
        /* The two voltages are the hysteresis. low_hyst_adc is for the uncalibrated limits. */
        l->low_off=(uint8_t)mv_to_adc(pp,PAIR(pp,low_shut_mv));
        l->low_on=(uint8_t)mv_to_adc(pp,PAIR(pp,low_rec_mv));
    } else {
        l->low_off=old->low_off ? old->low_off : SUPPLY_LOW;
        l->low_on=old->low_on ? old->low_on : SUPPLY_OK;
        unsigned wide=pp->low_hyst_adc ? (unsigned)l->low_off+pp->low_hyst_adc : 0;
        /* Higher, and 12 V would never end a low supply. */
        if(wide>l->low_on) l->low_on=wide>SUPPLY_OK_MAX ? SUPPLY_OK_MAX : (uint8_t)wide;
    }
    uint32_t rest_low=calibrated(pp) ? mv_to_adc(pp,SLEEP_LOW_MV) : SLEEP_LOW;
    uint32_t floor_low=l->low_off<250u ? (uint32_t)l->low_off+1u : 250u;
    l->sleep_low=(uint8_t)(rest_low>l->low_off && rest_low<=250u ? rest_low : floor_low);
    if(pp->low_sleep_adc && pp->low_sleep_adc>l->low_off) l->sleep_low=pp->low_sleep_adc;
    l->sample_s=!(pp->flags&PWR_FLAG_SLEEP_ADC) ? 0 : pp->sleep_adc_s ? pp->sleep_adc_s : 15;
    /* One timer for a dip. The two older settings still count where the newest is not set. */
    uint8_t low_ds=pp->crank_max_ds ? pp->crank_max_ds : pp->low_debounce_ds ? pp->low_debounce_ds : old->crank_ds;
    l->low_ms=low_ds ? low_ds*100u : T_LOW;
    l->ok_ms=pp->crank_recover_ds ? pp->crank_recover_ds*100u : T_OK;
    /* A vehicle that keeps the ignition line up by itself needs no second delay after it. */
    bool acc_kept=pp->flags&PWR_FLAG_RAP_CAN_ACC;
    uint16_t rap_s=acc_kept ? 0 : PAIR(pp,rap_s);
    l->rap_on=rap_s!=0;
    l->rap_ms=rap_s ? rap_s*1000u : old->acc_grace_s ? old->acc_grace_s*1000u : acc_kept ? T_ACC_KEPT : T_ACC_OFF;
    l->door_ms=pp->rap_door_grace_ds ? pp->rap_door_grace_ds*100u : 100u;
    l->suspend_ms=pp->suspend_timeout_s*1000u;
}

/* Both mutes at once. Nothing is heard from the next output step on. */
APART static void quiet_now(Core *c) { c->out.unmute=PIN_LOW; silence(c,QUIET_POWER); }
/* -- Supply ----------------------------------------------------------- */
/* Statistics and the filtered reading. Nothing here switches anything. */
static void monitor(PowerState *pm, uint8_t raw, uint8_t shift, uint32_t now) {
    if(!FEATURE_POWER) return;
    if(!pm->adc_primed || !shift) { pm->adc_filt_q8=(uint16_t)(raw<<8); pm->adc_primed=true; }
    else pm->adc_filt_q8=(uint16_t)(pm->adc_filt_q8+(((int32_t)(raw<<8)-pm->adc_filt_q8)>>shift));
    /* Rounded: the shift stops a little short of a level reached from below. */
    pm->adc_filt=(uint8_t)((pm->adc_filt_q8+(pm->adc_filt_q8<0xFF80u ? 0x80u : 0))>>8);
    if(raw) {
        if(raw<pm->adc_min) pm->adc_min=raw;
        if(raw>pm->adc_max) pm->adc_max=raw;
    }
    if(now-pm->trend_at>=T_TREND) {
        int change=pm->adc_filt-pm->trend_ref;
        pm->trend=(int8_t)(!pm->trend_ref ? 0 : change<=-3 ? -1 : change>=3);
        pm->trend_at=now; pm->trend_ref=pm->adc_filt;
    }
}
static void converter_fault(PowerState *pm) { pm->adc_fault=true; core_sat_inc16(&pm->adc_fault_cnt); }
static void latch_low(PowerState *pm) {
    if(!pm->low_batt_latched) core_sat_inc16(&pm->low_batt_events);
    pm->low_batt_latched=true;
}
/* Core.low stands for a high supply, which only the L6315 has. */
static bool high_not_low(const Core *c) { return PLATFORM_L6315 && c->pm.supply_high; }
/* The battery is low and the settings ask for the host to go off because of it. */
static bool low_ends_run(const Core *c) {
    return c->pm.low_batt_latched || (c->low && !high_not_low(c) && power_cfg(c)->flags&PWR_FLAG_LOW_BATT_DEEP);
}
/* Too many starts in a short time: the battery needs what is left of it for the engine. */
CLANG_INLINE static bool crank_weak(const Core *c) {
    uint8_t most=power_cfg(c)->crank_max_retries;
    return most && c->pm.crank_win_cnt>most && age(c,c->pm.crank_win_at)<T_CRANK_WINDOW;
}
STOCK_CLANG_INLINE(static) void crank_end(Core *c) {
    PowerState *pm=&c->pm;
    uint32_t ms=age(c,pm->crank_start_at);
    pm->crank_active=false;
    pm->crank_last_ms=ms>UINT16_MAX ? UINT16_MAX : (uint16_t)ms;
    if(pm->crank_last_ms>pm->crank_max_ms) pm->crank_max_ms=pm->crank_last_ms;
}
static void crank_watch(Core *c) {
    if(!FEATURE_POWER) return;
    PowerState *pm=&c->pm;
    uint8_t v=c->in.supply;
    if(c->power!=PWR_RUN || c->low || !(power_cfg(c)->flags&PWR_FLAG_CRANK_PROTECT)) {
        if(pm->crank_active) crank_end(c);
        return;
    }
    if(v>pm->lim.low_off) {
        if(pm->crank_active && v>=pm->lim.low_on) crank_end(c);
        return;
    }
    if(!pm->crank_active && !power_dipped(c)) return;
    if(v<pm->crank_min_adc) pm->crank_min_adc=v;
    if(pm->crank_active) return;
    pm->crank_active=true; pm->crank_start_at=c->now;
    core_sat_inc16(&pm->crank_count);
    if(!pm->crank_win_cnt || age(c,pm->crank_win_at)>=T_CRANK_WINDOW) { pm->crank_win_at=c->now; pm->crank_win_cnt=0; }
    if(pm->crank_win_cnt<UINT8_MAX) ++pm->crank_win_cnt;
    if(crank_weak(c)) latch_low(pm);
}
/* Asleep the board samples now and then. Only samples count, never the time between them. */
static void supply_asleep(Core *c) {
    PowerState *pm=&c->pm;
    c->low_since=c->ok_since=c->now;
    if(c->in.supply_sampled || c->in.supply_failed) {
        bool failed=c->in.supply_failed || !c->in.supply;
        if(failed) converter_fault(pm);
        else { pm->adc_fault=false; monitor(pm,c->in.supply,power_cfg(c)->adc_filter_shift,c->now); }
        if(!failed && c->in.supply>pm->lim.sleep_low) pm->sleep_bad=0;
        else if(pm->lim.sample_s && ++pm->sleep_bad>=SLEEP_BAD_MAX) {
            /* Without a measurement nothing protects the battery, so that ends sleep as well. */
            if(failed) pm->sleep_end=SHUT_FAULT; else { pm->sleep_end=SHUT_LOW_BATT; latch_low(pm); }
            pm->sleep_ms=0;
        }
    }
    c->out.sleep_adc_s=pm->sleep_bad ? T_SLEEP_RECHECK_S : pm->lim.sample_s;
}
static bool too_high(uint8_t v) { return PLATFORM_L6315 && v>=SUPPLY_HIGH; }
void power_supply(Core *c) {
    PowerState *pm=&c->pm;
    uint8_t v=c->in.supply, low_off=pm->lim.low_off;
    bool bad=v<=low_off || too_high(v);
    if(c->out.sleep) { supply_asleep(c); return; }
    /* Opt-in awake ADC/DMA stall (board-gated): mute before dropping the amp, and block flash. */
    if(c->in.supply_failed) {
        converter_fault(pm);
        quiet_now(c);
        c->dipped=true;
        /* Keep the ordered mute/hold path: PB6 low now, PB13 after amp_hold().
         * Clearing the session blocks immediate restart until the host re-arms. */
        c->amp_fault=true;
        amp_off(c);
        return;
    }
    c->out.sleep_adc_s=pm->lim.sample_s;
    if(v) { pm->adc_zero_streak=0; pm->adc_fault=false; }
    else if(pm->adc_zero_streak<ADC_STUCK && ++pm->adc_zero_streak==ADC_STUCK) converter_fault(pm);
    monitor(pm,v,power_cfg(c)->adc_filter_shift,c->now);
    /* Held on a little, or a supply hovering at the threshold would chop the sound. */
    if(!(c->set.policy.flags&POLICY_CRANK_MUTE)) c->crank_held=false;
    else if(v<=low_off) { c->crank_held=true; c->crank_at=c->now; }
    else if(c->crank_held && age(c,c->crank_at)>=T_CRANK_HOLD) c->crank_held=false;
    /* Once low, this stays put until the supply counts as recovered. */
    if(!bad && !c->low) c->low_since=c->now;
    if(v<pm->lim.low_on || (PLATFORM_L6315 && v>SUPPLY_HIGH_OK)) c->ok_since=c->now;
    if(PLATFORM_L6315 && v<=low_off) pm->supply_high=false;
    if(!c->low && age(c,c->low_since)>=pm->lim.low_ms) {
        c->panel_low=true;
        if(c->panel_on && c->ready && !c->panel_ending) { c->panel_ending=true; c->panel_end=c->now; }
        c->low=true; c->low_at=c->now; pm->low_noticed=false; c->lost_at=c->now|1u;
        indicator_up(c,9);
        power_clear_ready(c); drop_user_mute(c); log_event(c,EVT_LOW_VOLT,v);
        /* Handled alike, but a high supply says nothing about the battery. */
        if(PLATFORM_L6315) pm->supply_high=too_high(v);
        if(!high_not_low(c)) {
            if(power_cfg(c)->flags&PWR_FLAG_LOW_BATT_DEEP) latch_low(pm); else core_sat_inc16(&pm->low_batt_events);
        }
    }
    if(c->low && bad && age(c,c->low_at)>=T_OFF_NOTICE && power_running(c) && !pm->low_noticed) {
        pm->low_noticed=true; antenna(c,false); shutdown_notice(c);
    }
    if(c->low && age(c,c->ok_since)>=pm->lim.ok_ms && age(c,c->low_at)>=T_LOW_LEAST+pm->lim.ok_ms) {
        c->low=false; pm->low_noticed=false; c->alive_since=c->now; lag(c); c->panel_at=c->now-c->panel_wait;
    }
    crank_watch(c);
    if(pm->low_batt_latched && c->power==PWR_RUN && !c->low && age(c,c->ok_since)>=pm->lim.ok_ms && !crank_weak(c)) pm->low_batt_latched=false;
}
bool power_dipped(const Core *c) { return (c->in.supply<=c->pm.lim.low_off || too_high(c->in.supply)) && age(c,c->low_since)>=T_GLITCH; }
bool power_rap_applies(const Core *c) {
    return c->pm.lim.rap_on && !c->pm.bus_run && !c->pm.rap_closing && c->power==PWR_RUN && !c->low && !c->pm.low_batt_latched &&
        !c->soft && !c->reboot && !c->soft_at;
}
bool power_rap_keep_on(const Core *c) { return !c->acc && power_rap_applies(c); }
bool power_door_open(const Core *c) {
    return c->can_door_driver || (c->veh_host_valid && (c->veh_host_flags&VEH_DOOR_DRIVER));
}

/* -- States ----------------------------------------------------------- */
/* One authority for the host lifecycle: power state, PA10 hold, RAP closing and the one-shot
 * announce intent decide the phase. c->ready is only a mirror of HOST_READY. */
void power_host_phase(Core *c) {
    uint8_t phase;
    if(c->power<=PWR_HOST || c->power>=PWR_SLEEP) phase=HOST_OFF;
    else if(c->power>=PWR_ASK || c->pm.rap_closing) phase=HOST_SUSPENDING;
    else if(c->pm.host_wake_hold) phase=HOST_PARKED_PA10;
    else if(c->ready_intent && !c->low) phase=HOST_READY;
    else phase=HOST_BOOTING;
    c->host_phase=phase;
    c->ready=(phase==HOST_READY);
}
void power_set_ready(Core *c) {
    c->ready_intent=true;
    c->pm.ready_prompts=0; c->pm.ready_prompt_at=0;
    power_host_phase(c);
}
void power_clear_ready(Core *c) {
    c->ready_intent=false;
    if(!c->lost_at) c->gate=false;
    power_host_phase(c);
}
/* Everything that belongs to a running host ends here, before a power cut and before sleep. */
static void rest(Core *c) {
    c->alive=c->soft=c->reboot=c->learning=c->panel_learning=false;
    c->pm.host_wake_hold=false; c->pm.ready_prompts=0; c->pm.ready_prompt_at=0;
    power_clear_ready(c);
    c->camera_ticks=0; c->camera_power_off=false;
    c->panel_host=c->cam_host=c->camera=c->crank_mute_logged=c->host_back=false;
    c->acc_deferred=false; c->cam_evt=c->reverse_left=0;
    c->gate=false; c->mute_timer=0; c->mute_armed=false;
    c->host_silent=c->touch_c2c=false; c->touch_delay=0; c->touch_ir=0;
    c->ir_head=c->ir_tail=c->handshake=0; c->host_hold_s=c->paused_hold_s=0;
#if OPENFYT_TV_IR
    c->tv_ir_delay=0;
#endif
    c->dvd_paused=c->dvd_playing=c->e4_cc=false; c->e4_idle=0;
    c->ind_recheck=0;
    c->soft_at=0; c->temp_mute_until=0; c->amp_on_at=0; c->amp_off_until=0;
    c->panel_late=c->resuming;
    c->muted=true; c->user_muted=c->mute_kept=c->lagging=c->resuming=false; c->mute_reason=0x41u; c->heartbeat=NONE;
    /* The source and standby come back with the panel. */
    c->paused=true; c->radio_at=c->idle_at=c->notice_at=0; c->crank_at=0; c->crank_held=false;
    quiet_now(c); amp_off(c);
    c->amp_fault=false;
    c->warm=false; c->source_until=c->reverse_until=0; c->mute_more=0;
    core_amp_off_hold(c);
}
static void enter(Core *c, Power power) {
    c->power=power; c->since=c->now;
    compiler_barrier();
    power_host_phase(c);
    suspend_reply_phase=0;
}
/* One owner of the ignition-off deadline and the reason it will end. A door event limit
 * survives unrelated settings edits until the next run begins. */
void power_set_off_limit(Core *c, uint32_t limit, uint8_t reason) {
    if(c->pm.host_grace && reason==SHUT_ACC_TIMEOUT) return;
    c->off_limit=limit;
    c->pm.host_grace=false;
    if(limit<=c->pm.event_limit) c->pm.shut_reason=reason;
}
void power_set_host_grace(Core *c, uint32_t limit) {
    c->off_limit=limit;
    c->pm.host_grace=true;
    c->pm.shut_reason=SHUT_ACC_TIMEOUT;
}
void power_set_event_limit(Core *c, uint32_t limit, uint8_t reason) {
    c->pm.event_limit=limit;
    if(limit<=c->off_limit) c->pm.shut_reason=reason;
}
static void cut(Core *c, uint16_t wait) {
    rest(c);
    c->amp_explicit_off=false;                   /* A suspended host keeps it, a restarted one asks again. */
    c->clock_due=true;
    c->out.power_key=PIN_HIGH; c->out.camera=c->out.supply=c->out.host_power=PIN_LOW;
    enter(c,PWR_OFF); c->wait=wait;
}
/* A clear bit 6 in the option mask selects full power-off instead of suspend. */
static bool suspends(const Core *c) { return c->set.mask&0x40; }

/* Each condition that speaks against keeping the host in memory halves the time. */
static uint32_t adapted_minutes(const Core *c, uint32_t minutes) {
    const PowerState *pm=&c->pm;
    unsigned against=(pm->adc_filt<=pm->lim.sleep_low+SLEEP_WEAK || pm->trend<0)+(pm->last_run_s && pm->last_run_s<180)+(pm->park_wakes>=2);
    while(against-- && minutes>2) minutes=minutes>4 ? minutes>>1 : 2;
    return c->temp_seen && c->soc_temp>=75 && minutes>10 ? 10 : minutes;
}
/* How long this sleep lasts and what will have ended it. */
STOCK_INLINE(APART static) void plan_sleep(Core *c) {
    const PowerPolicy *pp=power_cfg(c);
    PowerState *pm=&c->pm;
    uint16_t set_m=PAIR(pp,fast_sleep_m);
    pm->sleep_bad=0; pm->sleep_end=SHUT_FAST_SLEEP_EXP;
    if(!suspends(c)) { pm->sleep_ms=T_DEEP_OFF; pm->sleep_end=SHUT_IMMEDIATE; return; }
    if(pp->sleep_mode==SLEEP_MODE_IMMEDIATE) { pm->sleep_ms=0; pm->sleep_end=SHUT_IMMEDIATE; return; }
    if(pp->sleep_mode==SLEEP_MODE_STOCK && !set_m) { pm->sleep_ms=T_DEEP; return; }
    uint32_t minutes=set_m ? set_m : SLEEP_DEFAULT_M;
    if(pp->sleep_mode==SLEEP_MODE_ADAPTIVE || pp->flags&PWR_FLAG_ADAPTIVE_SLEEP) minutes=adapted_minutes(c,minutes);
    uint32_t seconds=minutes*60u, most=pp->max_park_h*3600u;
    if(most) {
        uint32_t rest_s=pm->park_total_s<most ? most-pm->park_total_s : 0;
        if(seconds>rest_s) { seconds=rest_s; pm->sleep_end=SHUT_MAX_PARK; }
    }
    pm->sleep_ms=seconds*1000u;
}
static void went_down(Core *c, uint8_t event_code, uint8_t reason) {
    c->pm.last_shutdown_reason=reason;
    log_event(c,event_code,reason);
}
/* The host loses its supply as well. Safe from PWR_SLEEP: rest() is already in effect there. */
static void power_off(Core *c) {
    c->clock_due=true; rest(c);
    c->out.supply=c->out.power_key=PIN_LOW;
    enter(c,PWR_DEEP);
}
/* The host is off or suspended. `off` also takes its supply away at once. */
static void fall_asleep(Core *c, uint8_t reason, bool off) {
    rest(c); c->panel_on=c->panel_ending=false; c->bus_ack_due=false;
    c->sleep_r6=c->sleep_lo=0;
    enter(c,PWR_SLEEP);
    c->out.camera=c->out.panel=c->out.acc_out=c->out.fan=PIN_RELEASED;
    c->out.avdd0=c->out.avdd1=PIN_RELEASED;
    c->out.antenna=c->out.amp=PIN_RELEASED;
    c->out.host_power=PIN_LOW; c->out.sleep=true;
    plan_sleep(c);
    if(off) power_off(c);
    went_down(c,EVT_SLEEP,reason);
}
static void run(Core *c) {
    c->panel_wait=c->cycles ? 0 :
        c->power==PWR_HOST && c->started ?
        T_PANEL_AGAIN+(c->panel_late ? 2000u : 0u) : T_PANEL;
    /* The wake preamble precedes the regular report rotation. */
    if(!PLATFORM_L6315 && c->power==PWR_WAKE && c->acc) {
        if(c->wait==T_KEY_WARM) ev0(c,0x20);
        ev(c,0x17,0);
        report_acc(c);
        if(c->wait==T_KEY_WARM) ev0(c,0x20);
        report_acc_off(c);
        c->ind.report_timer=0;
    }
    enter(c,PWR_RUN); c->alive_since=c->off_since=c->panel_at=c->now; c->alive=c->host_back=false; c->reboot=false;
    c->pm.ready_prompts=0; c->pm.ready_prompt_at=0;
    c->out.power_key=PIN_RELEASED;
    /* Stock's one-second flag runs free through a host restart. A silent-host
     * retry resumes the rotation where its blocking delays left it. */
    if(PLATFORM_L6315 || c->wait==T_SUPPLY_COLD || c->wait==T_SUPPLY_COLD+10) c->second_at=c->now;
    else if(c->cycles) {
        c->ind.report_timer=4;
        if(c->cycles==1) { c->second_at=c->now-800u; c->seconds=1; }
    }
    c->ind.phase=c->tick_ms;
}
/* Lead before the key phase. A fully powered-down host starts with
 * PB15 high and skips the low pulse used for retained suspend. */
enum { T_KEY_DEEP=100 };
STOCK_GCC_APART(static) void resume(Core *c, uint16_t lead) {
    /* Ignition during negotiation cycles the host for five seconds.
     * After completed suspend PB14 and PB15 instead fall together. */
    if(PLATFORM_L6315 && lead==T_KEY_WARM) {
        c->started=false;
        cut(c,T_SUPPLY_CUT);
        return;
    }
    /* The timer behind that flag restarts after a real sleep. */
    if(c->power==PWR_SLEEP && age(c,c->since)>=1000u) c->second_at=c->now-800u;
    c->started=true;
    c->out.power_key=PIN_HIGH; enter(c,PWR_WAKE); c->wait=lead;
    c->pm.wake_key_low=c->pm.wake_host_on=false;
    if(PLATFORM_L6315 && c->acc && lead==T_KEY_COLD) {
        c->out.supply=c->out.power_key=PIN_LOW;
        c->wait=1100;
        c->pm.wake_key_low=true;
    }
}
/* Shared battery and loop protection for both serial inputs. Asked once for each burst of traffic. */
static bool parked_wake_allowed(Core *c) {
    PowerState *pm=&c->pm;
    const PowerPolicy *pp=power_cfg(c);
    if(pm->low_batt_latched) return false;
    if(!(pp->flags&PWR_FLAG_WAKE_LOOP_GUARD)) return true;
    uint32_t lock=(pp->wake_cooldown_s ? pp->wake_cooldown_s : 60u)*1000u;
    if(pm->wake_lock_until) {
        /* Only a quiet bus ends the lock. One that never rests keeps it. */
        if((int32_t)(c->now+lock-pm->wake_lock_until)>0) pm->wake_lock_until=(c->now+lock)|1u;
        return false;
    }
    if(!pm->wake_win_cnt || age(c,pm->wake_win_at)>=(pp->wake_window_m ? pp->wake_window_m : 15u)*60000u) {
        pm->wake_win_at=c->now; pm->wake_win_cnt=0;
    }
    core_sat_inc16(&pm->unexpected_wakes);
    if(pm->wake_win_cnt<(pp->wake_limit_cnt ? pp->wake_limit_cnt : 5)) { ++pm->wake_win_cnt; return true; }
    /* Longer each time while the vehicle stays parked. */
    pm->wake_lock_until=(c->now+(lock<<pm->wake_locks))|1u;
    if(pm->wake_locks<WAKE_LOCK_DOUBLINGS) ++pm->wake_locks;
    core_sat_inc16(&pm->wake_loop_trips);
    went_down(c,EVT_WAKE_REFUSED,SHUT_WAKE_LOOP);
    return false;
}
static bool wake_authorize(Core *c, uint8_t source) {
    /* A settled ignition starts without the parked guard; an unsettled one waits for the debounce. */
    if(!c->acc) {
        if(c->in.acc) return false;
        if(!parked_wake_allowed(c)) return false;
    }
    c->pm.last_wake_reason=source;
    return true;
}
/* Ignition has priority over either serial wake. */
static bool woken(Core *c, uint16_t lead) {
    PowerState *pm=&c->pm;
    bool parked=!c->acc;
    /* The parking cap and wake-loop cutoff leave the MCU in PWR_SLEEP
     * with PB14 low. Ignore a pending PA10 edge on the cutoff tick. */
    bool host=parked && c->in.host_wake && c->out.supply==PIN_HIGH && c->power==PWR_SLEEP && suspends(c);
    if(parked && !host && !(c->in.bus_wake && (can_cfg(c)->flags&CAN_FLAG_WAKE_EXTI))) return false;
    if(!wake_authorize(c,host ? WAKE_HOST_SERIAL : parked ? WAKE_CAN_VALID : WAKE_IGNITION)) return false;
    if(parked) {
        if(host && ++pm->host_wakes>10) {
            /* Stock's 11th wake attempt cuts PB14 and remains in the sleep loop. */
            c->out.supply=c->out.host_power=c->out.power_key=PIN_LOW;
            pm->sleep_ms=UINT32_MAX; pm->sleep_end=SHUT_WAKE_LOOP;
            log_event(c,EVT_WAKE_REFUSED,SHUT_WAKE_LOOP);
            return false;
        }
    }
    c->cycles=0; c->out.sleep=false; c->out.camera=PIN_HIGH; c->out.fan=PIN_HIGH; c->out.panel=c->out.acc_out=PIN_LOW;
    c->temp_seen=false; c->fan_auto=true;
    /* Nobody turned the ignition: long enough for the host to be up when they do, and no longer.
     * A door opened before sleep must not shorten it. */
    pm->event_limit=UINT32_MAX; pm->off_noticed=false; pm->host_grace=false;
    power_set_off_limit(c,pm->lim.rap_ms,SHUT_ACC_TIMEOUT);
    pm->bus_run=parked;
    pm->host_wake_hold=host;
    if(parked) {
        if(c->off_limit>T_BUS_RUN || power_cfg(c)->flags&PWR_FLAG_RAP_CAN_ACC) power_set_off_limit(c,T_BUS_RUN,SHUT_ACC_TIMEOUT);
        if(pm->park_wakes<UINT8_MAX) ++pm->park_wakes;
    }
    bus_rearm(c);
    c->out.antenna=c->out.amp=PIN_LOW;
    resume(c,!PLATFORM_L6315 && c->out.supply==PIN_LOW ? T_KEY_DEEP : lead);
    log_event(c,EVT_WAKE,pm->last_wake_reason);
    return true;
}
static void ask_suspend(Core *c) {
    PowerState *pm=&c->pm;
    /* Sound first. The amplifier must never go off while it still plays. */
    if(power_rap_keep_on(c) && c->out.amp==PIN_HIGH) { pm->rap_closing=true; quiet_now(c); return; }
    if(pm->rap_closing && c->out.amp==PIN_HIGH) return;
    pm->rap_closing=false;
    quiet_now(c);
    c->out.panel=PIN_LOW; c->panel_on=false; power_clear_ready(c); c->heartbeat=NONE;
    c->out.acc_out=PIN_LOW;
    /* Final panel and ignition reports precede the suspend request. */
    ev0(c,0); off_report(c);
    for(unsigned i=0;i<2;++i) ev0(c,0x32);
    off_report(c); ev0(c,0); ev(c,0x89,0x53);
    core_amp_off_hold(c); antenna(c,false);                        /* No longer updated from here. */
    enter(c,PWR_ASK); pm->ask_at=c->learn_at=c->now; c->learning=false;
    if((c->low && !high_not_low(c)) || pm->low_batt_latched) pm->shut_reason=SHUT_LOW_BATT;
}
static uint32_t left_of(const Core *c, uint32_t since, uint32_t limit) {
    uint32_t gone=age(c,since);
    return gone<limit ? limit-gone : 0;
}
/* What the host has left to agree and finish. Set, the limit covers both; the original has one for each. */
static uint32_t suspend_left(const Core *c) {
    const PowerState *pm=&c->pm;
    if(pm->lim.suspend_ms) return left_of(c,pm->ask_at,pm->lim.suspend_ms);
    return left_of(c,c->since,c->power==PWR_ASK ? T_ASK_LIMIT : T_CONFIRM_LIMIT);
}
APART static void running(Core *c) {
    PowerState *pm=&c->pm;
    if(!c->started && age(c,c->since)>=T_FIRST) {
        c->started=true; c->out.power_key=PIN_HIGH; ev0(c,0x61);
        if(!c->acc) { report_supply_off(c); ev0(c,0x32); }
        else report_acc_off(c);
    }
    if(c->heartbeat!=NONE && age(c,c->heartbeat_at)>=c->heartbeat*1000u+T_BEAT) {
        c->heartbeat=NONE; ask_reboot(c);
    }
    if(c->reboot && age(c,c->reboot_at)>=amp_hold(c,T_SHUTDOWN)) {
        if(!c->notice_at) {
            shutdown_panel(c);
            if(!c->panel_keep && !c->panel_due) { c->panel_on=false; c->out.panel=PIN_LOW; }
            c->notice_at=(c->now+play_pause(c))|1u;
        }
        if((int32_t)(c->now-c->notice_at)>=0) {
            shutdown_notice(c);
            if(c->amp_on_at && age(c,c->amp_on_at)<2000u) {
                report_acc_off(c);
            }
            cut(c,T_SUPPLY_CUT);
        }
        return;
    }
    if(c->acc) {
        c->off_since=c->now;
        if(c->pm.host_wake_hold) {
            if(c->low) c->pm.run_start_at=c->now;
            else if(age(c,c->pm.run_start_at)>=T_PANEL_AGAIN) c->pm.host_wake_hold=false;
        }
        /* After an ignition return, sound waits for the host's next sign of life and for the panel. */
        if(c->resuming && c->host_back && settled(c) && !c->panel_ending) { c->muted=c->resuming=false; lag(c); }
        if(c->resuming && age(c,c->alive_since)>=T_ALIVE) unmute(c);
        /* After an explicit power cycle stock allows ten seconds for
         * the first reply. Later retries repeat every 13.7 s including boot. */
        unsigned timeout=c->cycles ? 6900u : c->wait==T_SUPPLY_CUT ? 10000u : T_ALIVE;
        if(!c->host_hold_s && !c->alive && !c->low && age(c,c->alive_since)>=timeout && c->cycles<CYCLE_LIMIT) {
            if(!c->cycles && !c->greeted) {
                stock_indicator(c);
                report_acc(c);
                ev0(c,1);
                ev0(c,0x21);
            }
            ++c->cycles; log_event(c,EVT_HOST_RESTART,c->cycles); cut(c,T_SUPPLY_CUT);
        }
        /* Opt-in bounded prompt while Android has not announced 01 00 00 (arg 0: prompt, not a restart). */
        if((c->set.policy.flags&POLICY_HOST_PROMPT) && !c->ready && pm->ready_prompts<3 &&
           age(c,c->alive_since)>=T_ALIVE+2000u && age(c,pm->ready_prompt_at)>=5000u) {
            core_prompt(c); log_event(c,EVT_HOST_RESTART,0);
            pm->ready_prompt_at=c->now; ++pm->ready_prompts;
        }
        return;
    }
    uint32_t limit=c->off_limit<c->pm.event_limit ? c->off_limit : c->pm.event_limit;
    if(age(c,c->off_since)>=T_OFF_NOTICE && !power_rap_keep_on(c) && !c->pm.off_noticed) {
        c->pm.off_noticed=true; antenna(c,false); shutdown_notice(c);
    }
    if(age(c,c->off_since)>=limit || low_ends_run(c)) ask_suspend(c);
}
/* The host has been asked to suspend: waiting for it to agree, then to finish. */
STOCK_GCC_INLINE(CLANG_INLINE_OR_APART static) void suspending(Core *c) {
    bool asked=c->power==PWR_ASK;
    if(c->acc && !(c->low && c->pm.low_batt_latched)) {
        if(asked) { event(c,0xFC,0xCF,1); ev(c,0x89,0x54); }
        if(wake_authorize(c,WAKE_IGNITION)) resume(c,T_KEY_WARM);
    } else if(!suspend_left(c)) {
        /* A host that never answers must not keep the vehicle battery loaded. */
        core_sat_inc16(&c->pm.suspend_failed_cnt);
        if(asked) event(c,0xFC,0xCF,0);
        fall_asleep(c,SHUT_ANDROID_TIMEOUT,true);
    } else if(age(c,c->learn_at)>=(asked ? 1000u : T_REMIND)) {
        c->learn_at=c->now; ev(c,0x89,asked ? 0x53 : c->power==PWR_SETTLE ? 0x55 : 0x54);
    }
}
void power_step(Core *c) {
    PowerState *pm=&c->pm;
    if(c->power==PWR_RUN) { running(c); return; }   /* Almost every tick. Needs no time in this state. */
    uint32_t gone=age(c,c->since);
    switch(c->power) {
    case PWR_OFF:
        if(gone>=c->wait) { c->out.supply=PIN_HIGH; enter(c,PWR_SUPPLY); }
        break;
    case PWR_SUPPLY:
        if(gone>=T_HOST) { c->out.host_power=PIN_HIGH; enter(c,PWR_HOST); }
        break;
    case PWR_HOST: if(gone>=T_KEY) run(c); break;
    case PWR_RUN: break;
    case PWR_ASK: case PWR_CONFIRM: case PWR_SETTLE: suspending(c); break;
    case PWR_SUSPEND:                            /* The host is going down. Finish even if the ignition returns. */
        if(c->acc || gone>=(suspends(c) ? T_SUSPEND : T_SUSPEND_OFF))
            fall_asleep(c,pm->shut_reason,!c->acc && (power_cfg(c)->sleep_mode==SLEEP_MODE_IMMEDIATE || pm->low_batt_latched));
        break;
    case PWR_SLEEP:
        /* Let PB3 stay low through the suspend settling interval
         * even if ignition came back while the host was going down. */
        if(c->acc && gone<350) break;
        if(!woken(c,T_KEY_COLD) && !left_of(c,c->since,pm->sleep_ms)) {
            power_off(c);
            went_down(c,EVT_DEEP,pm->sleep_end);
        }
        break;
    case PWR_DEEP:
        /* Stock 26C4 holds the rails down for a second after full off. */
        if(pm->sleep_end!=SHUT_IMMEDIATE || gone>=1000) (void)woken(c,T_KEY_DEEP);
        break;
    case PWR_WAKE:
        /* July 2026 L7870 NOR, after PB14 cutoff. PB15 stays high from
         * resume through boot. Only a retained host needs a key pulse. */
        if(!PLATFORM_L6315 && c->wait==T_KEY_DEEP) {
            if(gone>=200u) c->out.host_power=PIN_HIGH;
            if(gone>=202u) c->out.supply=PIN_HIGH;
        } else {
            if(PLATFORM_L6315 && c->wait==1100 && gone>=1000) c->out.power_key=PIN_HIGH;
            if(!pm->wake_key_low && gone>=c->wait && c->out.supply==PIN_HIGH) {
                c->out.power_key=PIN_LOW; pm->wake_key_low=true;
            }
            if(!pm->wake_host_on && gone>=c->wait+100u) {
                c->out.host_power=c->out.supply=PIN_HIGH; pm->wake_host_on=true;
            }
        }
        if(gone>=c->wait+(uint32_t)T_KEY_LOW) { run(c); c->out.power_key=PIN_HIGH; }
        break;
    }
}
void power_reply(Core *c, uint8_t code) {
    if(code==0x5F && c->power==PWR_ASK && !suspend_reply_phase) {
        uint32_t took=age(c,c->since);
        c->pm.suspend_ack_ms=took>UINT16_MAX ? UINT16_MAX : (uint16_t)took;
        event(c,0xFC,0xCF,1); ev(c,0x89,0x54);
        enter(c,PWR_CONFIRM); suspend_reply_phase=1; c->learn_at=c->now;
    } else if(code==0x61 && c->power==PWR_CONFIRM && suspend_reply_phase==1) {
        enter(c,PWR_SETTLE); suspend_reply_phase=2;
    } else if(code==0x62 && c->power==PWR_SETTLE && suspend_reply_phase==2) {
        enter(c,PWR_SUSPEND); suspend_reply_phase=3;
    } else { core_sat_inc16(&c->pm.clock_gaps); log_event(c,EVT_CLOCK_GAP,code); }
}
void power_init(Core *c) {
    PowerState *pm=&c->pm;
    suspend_reply_phase=0;
    pm->adc_min=pm->crank_min_adc=NONE;
    pm->shut_reason=SHUT_ACC_TIMEOUT;
    power_refresh(c);
    pm->event_limit=UINT32_MAX;
    power_set_off_limit(c,pm->lim.rap_ms,SHUT_ACC_TIMEOUT);
    cut(c,T_SUPPLY_COLD);
}

/* -- Ignition and door ------------------------------------------------ */
void power_on_acc(Core *c) {
    PowerState *pm=&c->pm;
    core_sat_inc16(&pm->ig_transitions);
    pm->shut_reason=SHUT_ACC_TIMEOUT;
    pm->rap_closing=false;
    if(!c->acc) { pm->last_run_s=age(c,pm->run_start_at)/1000u; return; }
    pm->run_start_at=c->now;
    pm->event_limit=UINT32_MAX; pm->off_noticed=false; pm->host_grace=false; pm->door_pending=false;
    /* A 0x7F grace applies to one ignition-off only; returning ignition restores normal RAP. */
    power_set_off_limit(c,pm->lim.rap_ms,SHUT_ACC_TIMEOUT);
    pm->adc_min=NONE;
    pm->bus_run=false;
    pm->park_total_s=0; pm->park_wakes=pm->host_wakes=0;
    pm->wake_lock_until=0; pm->wake_locks=0; pm->wake_win_cnt=0;
    if(!c->low && !crank_weak(c)) pm->low_batt_latched=false;
}
static void door_shorten(Core *c) {
    PowerState *pm=&c->pm;
    const PowerPolicy *pp=power_cfg(c);
    if(c->power!=PWR_RUN || (pp->profile!=PWR_PROF_STOCK && !(pp->flags&PWR_FLAG_RAP_DOOR))) return;
    /* It only ever shortens, so a door that opens again adds nothing. */
    uint32_t soon=age(c,c->off_since)+pm->lim.door_ms;
    uint32_t limit=pm->event_limit<c->off_limit ? pm->event_limit : c->off_limit;
    if(soon<limit) power_set_event_limit(c,soon,SHUT_RAP_DOOR);
}
void power_on_door(Core *c) {
    PowerState *pm=&c->pm;
    if(c->acc) {
        if(!pm->door_pending) { core_sat_inc16(&pm->door_events); pm->door_pending=true; }
        return;
    }
    core_sat_inc16(&pm->door_events);
    door_shorten(c);
}
void power_door_at_acc_loss(Core *c) {
    PowerState *pm=&c->pm;
    if(!pm->door_pending) return;
    bool open=power_door_open(c);
    pm->door_pending=false;
    if(open) door_shorten(c);
}

/* -- Accounting ------------------------------------------------------- */
static uint8_t logical_state(const Core *c) {
    static const uint8_t names[]={
        [PWR_OFF]=IPM_OFF, [PWR_SUPPLY]=IPM_STARTING, [PWR_HOST]=IPM_STARTING, [PWR_RUN]=IPM_RUNNING,
        [PWR_ASK]=IPM_SUSPEND_PENDING, [PWR_CONFIRM]=IPM_SUSPEND_PENDING, [PWR_SETTLE]=IPM_SUSPEND_PENDING,
        [PWR_SUSPEND]=IPM_SUSPEND_PENDING, [PWR_SLEEP]=IPM_FAST_SLEEP, [PWR_DEEP]=IPM_DEEP_SLEEP, [PWR_WAKE]=IPM_WAKE};
    const PowerState *pm=&c->pm;
    bool up=c->power==PWR_RUN;
    /* With the ignition on and the supply back, the latch only waits. */
    if(c->low && !high_not_low(c) ? power_cfg(c)->flags&PWR_FLAG_LOW_BATT_DEEP : pm->low_batt_latched && !(up && c->acc)) return IPM_LOW_BATTERY_SHUTDOWN;
    if(pm->wake_lock_until || (c->power==PWR_OFF && c->cycles)) return IPM_FAULT_RECOVERY;
    if(up && pm->crank_active) return IPM_CRANKING;
    return up && !c->acc ? IPM_RETAINED_ACCESSORY : names[c->power];
}
void power_account(Core *c) {
    power_host_phase(c);
    if(!FEATURE_POWER) return;
    PowerState *pm=&c->pm;
    if(pm->wake_lock_until && (int32_t)(c->now-pm->wake_lock_until)>=0) pm->wake_lock_until=0;
    uint8_t state=logical_state(c);
    if(state!=pm->logical) { pm->prev_logical=pm->logical; pm->logical=state; }
    if(age(c,pm->sec_at)<1000) return;
    pm->sec_at+=1000;
    ++pm->state_sec[state];
    if(c->out.sleep) ++pm->park_total_s;
}

/* -- F6 --------------------------------------------------------------- */
/* Handlers write what follows F6 and return its end. */
static uint8_t *refuse(uint8_t *to, uint8_t sub, uint8_t why) { *to++=0xFF; *to++=sub; *to++=why; return to; }
static uint8_t *done(uint8_t *to, uint8_t sub, uint8_t value) { *to++=sub; *to++=value; return to; }
static uint8_t *head(uint8_t *to, uint8_t sub) { return done(to,sub,PWR_PROTO_VER); }

/* False if the settings do not hold together. The same settings again are no change. */
static bool commit(Core *c, PowerPolicy *trial, bool *changed) {
    relabel(trial);
    if(!power_policy_valid(trial,&c->set.policy)) return false;
    const uint8_t *from=(const uint8_t *)trial;
    uint8_t *to=(uint8_t *)&c->set.power_cfg;
    for(unsigned i=0;i<sizeof *trial;++i) if(to[i]!=from[i]) { to[i]=from[i]; *changed=true; }
    if(*changed) power_refresh(c);
    return true;
}
static uint8_t *put_caps(uint8_t *to) {
    to=head(to,0);
    *to++=PWR_POLICY_VER; *to++=sizeof(PowerPolicy);
    to=core_be32(to,PWR_CAP_RAP|(FEATURE_POWER_PROFILES ? PWR_CAP_PROFILES : 0)|PWR_CAP_CALIBRATION|PWR_CAP_SLEEP_ADC|PWR_CAP_WAKE_GUARD|PWR_CAP_CRANK_STATS|
        PWR_CAP_ADAPTIVE|(FEATURE_POWER_HISTORY ? PWR_CAP_HISTORY : 0));
    return done(to,PWR_PROF_MAX,PWR_HIST_MAX);
}
static uint8_t *put_policy(const Core *c, uint8_t *to) {
    *to++=1;
    memcpy(to,&c->set.power_cfg,sizeof(PowerPolicy));
    return to+sizeof(PowerPolicy);
}
/* The requests that change settings, all through one trial copy. Returns the length of the reply, or -F6_ERR_. */
APART static int change(Core *c, const uint8_t *p, unsigned n, uint8_t *out, bool moving, bool *changed) {
    enum { ARM, COMMIT, CLEAR };
    PowerState *pm=&c->pm;
    PowerPolicy trial=c->set.power_cfg;
    uint8_t *raw=(uint8_t *)&trial;
    int length=2;
    out[0]=p[0]; out[1]=0;
    switch(p[0]) {
    case 2: {                                    /* One byte. */
        uint8_t at=p[1], value=p[2];
        if(at>=sizeof trial) return -F6_ERR_RANGE;
        if(at>=offsetof(PowerPolicy,cal_scale_lo) && at<=offsetof(PowerPolicy,cal_flags)) return -F6_ERR_ARM;
        if(at>=offsetof(PowerPolicy,low_shut_mv_lo) && at<=offsetof(PowerPolicy,low_rec_mv_hi) && value && !calibrated(&trial))
            return -F6_ERR_UNCAL;
        /* A preset's name alone would claim settings that are not in force. F6 08 selects one. */
        if(!at && value) return -F6_ERR_RANGE;    /* The version follows the policy, never a direct write. */
        if(at==offsetof(PowerPolicy,profile) && value!=trial.profile && value!=PWR_PROF_CUSTOM) return -F6_ERR_RANGE;
        if(at) trial.version=PWR_POLICY_VER;
        raw[at]=value;
        out[1]=at; out[2]=value; length=3;
        break;
    }
    case 3: {                                    /* All of them. */
        bool cal_differs=false;
        for(unsigned i=0;i<sizeof trial;++i) {
            if(i>=offsetof(PowerPolicy,cal_scale_lo) && i<=offsetof(PowerPolicy,cal_flags) && raw[i]!=p[1+i]) cal_differs=true;
            raw[i]=p[1+i];
        }
        if(cal_differs) {
            if(!power_policy_is_stock(&trial)) return -F6_ERR_ARM;
            if(moving) return -F6_ERR_MOVING;
        }
        if(!calibrated(&trial) && (PAIR(&trial,low_shut_mv) || PAIR(&trial,low_rec_mv))) return -F6_ERR_UNCAL;
        break;
    }
    case 10:                                     /* Calibration: armed first, then set or cleared. */
        if(moving) return -F6_ERR_MOVING;
        if(n>1 && p[1]>CLEAR) return -F6_ERR_RANGE;
        if(n!=(n>1 && p[1]==COMMIT ? 6 : 2)) return -F6_ERR_LEN;
        if(p[1]==ARM) { pm->cal_armed=true; pm->cal_arm_at=c->now; out[1]=2; return 2; }
        if(!pm->cal_armed || age(c,pm->cal_arm_at)>T_CAL_ARM) return -F6_ERR_ARM;
        pm->cal_armed=false;
        if(p[1]==COMMIT) {
            trial.version=PWR_POLICY_VER;
            trial.cal_scale_hi=p[2]; trial.cal_scale_lo=p[3]; trial.cal_off_hi=p[4]; trial.cal_off_lo=p[5];
            trial.cal_flags=PWR_CAL_VALID;
        } else for(unsigned i=offsetof(PowerPolicy,low_shut_mv_lo);i<=offsetof(PowerPolicy,cal_flags);++i) raw[i]=0;
        break;
    default: {                                   /* 8: a profile. 11: STOCK. */
        uint8_t profile=p[0]==8 ? p[1] : PWR_PROF_STOCK;
        if(profile>PWR_PROF_MAX) return -F6_ERR_RANGE;
        /* STOCK takes the calibration too, so not while driving. */
        if(!profile && moving && calibrated(&trial)) return -F6_ERR_MOVING;
        if(FEATURE_POWER_PROFILES) power_policy_profile(&trial,profile);
        else power_policy_default(&trial);
        out[1]=profile;
    }
    }
    return commit(c,&trial,changed) ? length : -F6_ERR_RANGE;
}
static uint8_t *put_status(const Core *c, uint8_t *to) {
    const PowerState *pm=&c->pm;
    const PowerPolicy *pp=&c->set.power_cfg;
    bool door=c->can_door_driver || c->veh_host_flags&VEH_DOOR_DRIVER;
    to=head(to,4);
    *to++=pm->logical; *to++=pm->prev_logical; *to++=(uint8_t)c->power; *to++=pp->profile;
    *to++=(uint8_t)(c->low|pm->crank_active<<1|(c->power==PWR_RUN && !c->acc)<<2|pm->low_batt_latched<<3|pm->adc_fault<<4|
        (pm->wake_lock_until!=0)<<5|calibrated(pp)<<6);
    *to++=pm->last_wake_reason; *to++=pm->last_shutdown_reason;
    *to++=c->acc; *to++=door; *to++=c->in.supply; *to++=pm->adc_filt;
    to=core_be16(to,power_adc_to_mv(pp,pm->adc_filt));
    return done(to,(uint8_t)pm->trend,calibrated(pp));
}
static uint8_t *put_supply(const Core *c, uint8_t *to) {
    const PowerState *pm=&c->pm;
    const PowerPolicy *pp=&c->set.power_cfg;
    enum { FIRST=offsetof(PowerState,adc_filt), COUNT=4 };
    _Static_assert(offsetof(PowerState,adc_min)==FIRST+1 && offsetof(PowerState,adc_max)==FIRST+2 &&
                   offsetof(PowerState,crank_min_adc)==FIRST+3,"F6 supply reading order");
    const uint8_t *readings=(const uint8_t *)pm+FIRST;
    to=head(to,5);
    *to++=c->in.supply;
    for(unsigned i=0;i<COUNT;++i) *to++=readings[i];
    /* No minimum yet: reported as 0 mV. */
    for(unsigned i=0;i<COUNT;++i) to=core_be16(to,i&1 && readings[i]==NONE ? 0 : power_adc_to_mv(pp,readings[i]));
    to=done(to,(uint8_t)pm->trend,calibrated(pp));
    *to++=pm->adc_fault;
    return core_be16(core_be16(to,pm->adc_fault_cnt),pm->low_batt_events);
}
static uint8_t *put_statistics(const Core *c, uint8_t *to) {
    enum { FIRST=offsetof(PowerState,ig_transitions), COUNTS=9 };     /* ig_transitions to wake_loop_trips. */
    _Static_assert(offsetof(PowerState,wake_loop_trips)==FIRST+(COUNTS-1)*sizeof(uint16_t),"only counts in between");
    to=head(to,6);
    for(unsigned i=0;i<COUNTS;++i) to=core_be16(to,le16(&c->pm,FIRST+i*sizeof(uint16_t)));
    to=core_be32(to,c->pm.park_total_s);
    for(unsigned i=0;i<IPM_STATES;++i) to=core_be32(to,c->pm.state_sec[i]);
    return to;
}
static uint8_t history_kind(uint8_t code) {
    /* EVT_WAKE_REFUSED is a refused wake, not a shutdown: it stays in the F3 event log only. */
    return code==EVT_WAKE ? PWR_HIST_WAKE : code==EVT_SLEEP || code==EVT_DEEP ? PWR_HIST_SHUT : 0;
}
/* The latest entries of the event log that are about power, oldest first. */
static uint8_t *put_history(const Core *c, uint8_t *to) {
    unsigned at=c->event_head, left=c->event_count, found=0;
    while(left && found<PWR_HIST_MAX) {
        at=(at ? at : EVENTS_MAX)-1; --left;
        if(history_kind(c->events[at].code)) ++found;
    }
    to=head(to,7);
    *to++=(uint8_t)found;
    while(found) {
        const EventLog *e=&c->events[at];
        if(++at==EVENTS_MAX) at=0;
        uint8_t kind=history_kind(e->code);
        if(!kind) continue;
        to=core_be32(to,e->up_s); *to++=kind; *to++=e->arg; *to++=e->state; *to++=e->adc;
        --found;
    }
    return to;
}
static uint8_t *put_calibration(const Core *c, uint8_t *to) {
    const PowerPolicy *pp=&c->set.power_cfg;
    to=head(to,9);
    *to++=calibrated(pp);
    /* F6 09 sends the calibration block before the limits, high byte first.
     * Toggle bit 2 to swap four-byte blocks and bit 0 to swap byte order. */
    enum { FIRST=offsetof(PowerPolicy,low_shut_mv_lo) };
    _Static_assert(offsetof(PowerPolicy,low_rec_mv_lo)==FIRST+2 &&
                   offsetof(PowerPolicy,cal_scale_lo)==FIRST+4 &&
                   offsetof(PowerPolicy,cal_off_lo)==FIRST+6,"F6 calibration order");
    const uint8_t *fields=(const uint8_t *)pp+FIRST;
    for(unsigned i=0;i<8;++i) *to++=fields[i^5u];
    *to++=c->in.supply;
    return core_be16(to,power_adc_to_mv(pp,c->in.supply));
}
STOCK_GCC_INLINE(static) uint8_t *put_timers(const Core *c, uint8_t *to) {
    const PowerState *pm=&c->pm;
    bool off=c->power==PWR_RUN && !c->acc, asked=c->power>=PWR_ASK && c->power<=PWR_SUSPEND, asleep=c->power==PWR_SLEEP;
    uint32_t most_s=c->set.power_cfg.max_park_h*3600u, crank=pm->crank_active ? age(c,pm->crank_start_at) : 0;
    uint32_t limit=c->off_limit<pm->event_limit ? c->off_limit : pm->event_limit;
    uint32_t lock_left=pm->wake_lock_until && (int32_t)(pm->wake_lock_until-c->now)>0 ? pm->wake_lock_until-c->now : 0;
    to=head(to,12);
    *to++=pm->logical;
    to=core_be32(to,off ? left_of(c,c->off_since,limit) : 0);
    to=core_be32(to,asked ? suspend_left(c) : 0);
    to=core_be32(to,asleep ? left_of(c,c->since,pm->sleep_ms) : 0);
    to=core_be32(to,pm->park_total_s<most_s ? most_s-pm->park_total_s : 0);
    to=core_be16(to,crank>UINT16_MAX ? UINT16_MAX : crank);
    to=core_be32(to,lock_left);
    *to++=(uint8_t)(off|asked<<1|asleep<<2|pm->crank_active<<3|(pm->wake_lock_until!=0)<<4);
    return to;
}
unsigned power_command_f6(Core *c, const uint8_t *p, unsigned n, uint8_t *out, bool moving, bool *changed) {
    /* Length of each request. 0: the handler checks it. */
    static const uint8_t lengths[]={1,1,3,1+sizeof(PowerPolicy),1,1,1,1,2,1,0,1,1};
    uint8_t *to=out;
    if(!n) return 0;
    if(p[0]>=sizeof lengths || (!FEATURE_POWER_PROFILES && p[0]==8)) to=refuse(to,p[0],F6_ERR_RANGE);
    else if(lengths[p[0]] && n!=lengths[p[0]]) to=refuse(to,p[0],F6_ERR_LEN);
    else switch(p[0]) {
    case 0: to=put_caps(to); break;
    case 1: to=put_policy(c,to); break;
    case 4: to=put_status(c,to); break;
    case 5: to=put_supply(c,to); break;
    case 6: to=put_statistics(c,to); break;
    case 7: to=FEATURE_POWER_HISTORY ? put_history(c,to) : refuse(to,7,F6_ERR_RANGE); break;
    case 9: to=put_calibration(c,to); break;
    case 12: to=put_timers(c,to); break;
    default: {
        int length=change(c,p,n,out,moving,changed);
        to=length>0 ? out+length : refuse(out,p[0],(uint8_t)-length);
    }
    }
    return (unsigned)(to-out);
}
