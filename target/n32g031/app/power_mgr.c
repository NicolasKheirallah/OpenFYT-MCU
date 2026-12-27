#include "power_mgr.h"
#include <stddef.h>

enum { SLEEP_LOW_SAMPLES = 3 };                 /* Low samples in a row that end sleep. */

static uint16_t get_u16_le(uint8_t lo, uint8_t hi) { return (uint16_t)((uint16_t)lo | ((uint16_t)hi << 8)); }
static void set_u16_le(uint8_t *lo, uint8_t *hi, uint16_t v) { *lo = (uint8_t)v; *hi = (uint8_t)(v >> 8); }
static int16_t get_i16_le(uint8_t lo, uint8_t hi) { return (int16_t)get_u16_le(lo, hi); }
static uint32_t rem_ms(const Core *c, uint32_t since, uint32_t lim) {
    uint32_t el = core_age(c, since);
    return el < lim ? lim - el : 0u;
}
static void clear_cal_and_mv(PowerPolicy *p) {
    uint8_t *raw = (uint8_t *)p;
    for (unsigned i = offsetof(PowerPolicy, low_shut_mv_lo); i <= offsetof(PowerPolicy, cal_flags); ++i) raw[i] = 0u;
}

void power_policy_default(PowerPolicy *p) {
    *p = (PowerPolicy){0};
}

bool power_policy_is_stock(const PowerPolicy *p) {
    const uint8_t *raw = (const uint8_t *)p;
    for (unsigned i = 0; i < sizeof *p; ++i) if (raw[i]) return false;
    return true;
}

void power_policy_profile(PowerPolicy *p, uint8_t profile) {
    /* 22-byte non-zero prefix per preset; offsets 22..35 (mV, cal, seq, reserved) handled below. */
    static const uint8_t presets[3][22] = {
        /* PWR_PROF_ECONOMY */
        {PWR_POLICY_VER, PWR_PROF_ECONOMY,
         PWR_FLAG_RAP_DOOR | PWR_FLAG_SLEEP_ADC | PWR_FLAG_WAKE_LOOP_GUARD | PWR_FLAG_LOW_BATT_DEEP | PWR_FLAG_CRANK_PROTECT,
         SLEEP_MODE_IMMEDIATE, 60u, 0u, 2u, 45u, 0u, 0u, 0u, 15u, 30u, 15u, 4u, 5u, 15u, 120u, 2u, 0u, 8u, 0u},
        /* PWR_PROF_BALANCED */
        {PWR_POLICY_VER, PWR_PROF_BALANCED,
         PWR_FLAG_RAP_DOOR | PWR_FLAG_ADAPTIVE_SLEEP | PWR_FLAG_SLEEP_ADC | PWR_FLAG_WAKE_LOOP_GUARD | PWR_FLAG_LOW_BATT_DEEP | PWR_FLAG_CRANK_PROTECT,
         SLEEP_MODE_ADAPTIVE, (uint8_t)(300u & 0xFFu), (uint8_t)(300u >> 8), 2u, 60u, 30u, 0u, 48u, 15u, 40u, 15u, 5u, 5u, 15u, 60u, 2u, 0u, 8u, 0u},
        /* PWR_PROF_FAST_RESUME */
        {PWR_POLICY_VER, PWR_PROF_FAST_RESUME,
         PWR_FLAG_RAP_DOOR | PWR_FLAG_SLEEP_ADC | PWR_FLAG_WAKE_LOOP_GUARD | PWR_FLAG_LOW_BATT_DEEP | PWR_FLAG_CRANK_PROTECT,
         SLEEP_MODE_FAST_RESUME, (uint8_t)(600u & 0xFFu), (uint8_t)(600u >> 8), 2u, 60u, 120u, 0u, 72u, 10u, 40u, 15u, 5u, 5u, 15u, 60u, 2u, 0u, 8u, 0u},
    };
    if (profile == PWR_PROF_STOCK) { power_policy_default(p); return; }
    if (profile == PWR_PROF_CUSTOM) { p->version = PWR_POLICY_VER; p->profile = PWR_PROF_CUSTOM; return; }
    /* Preserve existing validated calibration (offsets 22..30) in place across preset switches. */
    uint8_t *raw = (uint8_t *)p;
    for (unsigned i = 0; i < 22u; ++i) raw[i] = presets[profile - 1u][i];
    if (!(p->cal_flags & PWR_CAL_VALID)) clear_cal_and_mv(p);
    for (unsigned i = 31u; i < sizeof *p; ++i) raw[i] = 0u;
}

/* Nearest converter reading for a voltage. It may be more than the 8 bits can hold. */
static uint32_t mv_to_adc(const PowerPolicy *p, uint16_t target_mv) {
    uint16_t scale = get_u16_le(p->cal_scale_lo, p->cal_scale_hi);
    int32_t num = ((int32_t)target_mv - get_i16_le(p->cal_off_lo, p->cal_off_hi)) * 256;
    return num <= 0 ? 0u : ((uint32_t)num + (scale >> 1)) / scale;
}
/* Both voltage limits are set together, and only with a calibration. */
static bool has_mv_limits(const PowerPolicy *p) {
    return (p->cal_flags & PWR_CAL_VALID) && (p->low_shut_mv_lo || p->low_shut_mv_hi);
}

bool power_policy_valid(const PowerPolicy *p, const Policy *legacy) {
    static const struct { uint8_t off, min, max; } ranges[] = {
        {offsetof(PowerPolicy, profile), 0, PWR_PROF_MAX},
        {offsetof(PowerPolicy, sleep_mode), 0, SLEEP_MODE_MAX},
        {offsetof(PowerPolicy, reserved[0]), 0, 0},
        {offsetof(PowerPolicy, reserved[1]), 0, 0},
        {offsetof(PowerPolicy, rap_door_grace_ds), 0, 100},
        {offsetof(PowerPolicy, suspend_timeout_s), 5, 180},
        {offsetof(PowerPolicy, max_park_h), 0, 168},
        {offsetof(PowerPolicy, sleep_adc_s), 5, 255},
        {offsetof(PowerPolicy, crank_max_ds), 5, 150},
        {offsetof(PowerPolicy, crank_recover_ds), 2, 100},
        {offsetof(PowerPolicy, crank_max_retries), 0, 10},
        {offsetof(PowerPolicy, wake_limit_cnt), 2, 20},
        {offsetof(PowerPolicy, wake_window_m), 0, 120},
        {offsetof(PowerPolicy, wake_cooldown_s), 5, 255},
        {offsetof(PowerPolicy, adc_filter_shift), 0, 4},
        {offsetof(PowerPolicy, low_debounce_ds), 2, 200},
        {offsetof(PowerPolicy, low_hyst_adc), 2, 40},
        {offsetof(PowerPolicy, low_sleep_adc), 40, 115},
        {offsetof(PowerPolicy, seq_panel_ds), 0, 0},
        {offsetof(PowerPolicy, seq_ant_ds), 0, 0},
        {offsetof(PowerPolicy, seq_fan_off_s), 0, 0},
    };
    if (!FEATURE_POWER || power_policy_is_stock(p)) return true;
    if (p->version != PWR_POLICY_VER) return false;
    if (p->flags & PWR_FLAG_CAN_WAKE_VALID) return false;
    const uint8_t *raw = (const uint8_t *)p;
    for (unsigned i = 0; i < sizeof ranges / sizeof *ranges; ++i) {
        uint8_t v = raw[ranges[i].off];
        if (v && (v < ranges[i].min || v > ranges[i].max)) return false;
    }
    if (get_u16_le(p->rap_s_lo, p->rap_s_hi) > 1800u || get_u16_le(p->fast_sleep_m_lo, p->fast_sleep_m_hi) > 1440u) return false;
    if (p->cal_flags & ~PWR_CAL_VALID) return false;
    uint16_t scale = get_u16_le(p->cal_scale_lo, p->cal_scale_hi);
    int16_t off = get_i16_le(p->cal_off_lo, p->cal_off_hi);
    uint16_t shut_mv = get_u16_le(p->low_shut_mv_lo, p->low_shut_mv_hi);
    uint16_t rec_mv = get_u16_le(p->low_rec_mv_lo, p->low_rec_mv_hi);
    if (p->cal_flags & PWR_CAL_VALID) {
        if (scale < 10000u || off < -5000 || off > 5000) return false;
    } else {
        /* Uncalibrated: mV thresholds must stay disabled (0). */
        if (scale || off || shut_mv || rec_mv) return false;
    }
    if (shut_mv || rec_mv) {
        if (shut_mv < 9000u || shut_mv > 13000u || rec_mv <= shut_mv || rec_mv > 14500u) return false;
        /* A limit that the converter cannot tell apart must be refused, not replaced by another. */
        uint32_t shut = mv_to_adc(p, shut_mv), rec = mv_to_adc(p, rec_mv);
        if (shut < 40u || rec <= shut || rec > 250u) return false;
    }
    /* Coupled check: ensure recovery threshold stays within safe 8-bit ADC range. */
    if (legacy && p->low_hyst_adc) {
        uint8_t lo = legacy->low_off ? legacy->low_off : SUPPLY_LOW;
        if ((unsigned)lo + p->low_hyst_adc > 140u) return false;
    }
    return true;
}

uint16_t power_adc_to_mv(const PowerPolicy *p, uint8_t adc) {
    if (!(p->cal_flags & PWR_CAL_VALID)) return 0u;
    uint16_t scale = get_u16_le(p->cal_scale_lo, p->cal_scale_hi);
    int16_t off = get_i16_le(p->cal_off_lo, p->cal_off_hi);
    int32_t mv = (int32_t)(((uint32_t)adc * scale) >> 8) + off;
    if (mv < 0) return 0u;
    if (mv > 30000) return 30000u;
    return (uint16_t)mv;
}

uint8_t power_eff_low_off(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    if (has_mv_limits(pp)) return (uint8_t)mv_to_adc(pp, get_u16_le(pp->low_shut_mv_lo, pp->low_shut_mv_hi));
    return c->set.policy.low_off ? c->set.policy.low_off : SUPPLY_LOW;
}

uint8_t power_eff_low_on(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    /* The two voltages are the hysteresis. low_hyst_adc is for the uncalibrated limits. */
    if (has_mv_limits(pp)) return (uint8_t)mv_to_adc(pp, get_u16_le(pp->low_rec_mv_lo, pp->low_rec_mv_hi));
    uint8_t lo = power_eff_low_off(c);
    uint8_t hi = c->set.policy.low_on ? c->set.policy.low_on : SUPPLY_OK;
    if (pp->low_hyst_adc && (unsigned)lo + pp->low_hyst_adc > hi) {
        unsigned v = (unsigned)lo + pp->low_hyst_adc;
        hi = v > SUPPLY_OK_MAX ? SUPPLY_OK_MAX : (uint8_t)v;    /* Higher, and 12 V would never end a low supply. */
    }
    return hi > lo ? hi : (uint8_t)(lo + 1u);
}

uint32_t power_eff_crank_ms(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    if (pp->crank_max_ds) return (uint32_t)pp->crank_max_ds * 100u;
    if (pp->low_debounce_ds) return (uint32_t)pp->low_debounce_ds * 100u;
    return c->set.policy.crank_ds ? (uint32_t)c->set.policy.crank_ds * 100u : 500u;
}

uint32_t power_eff_recover_ms(const Core *c) {
    return power_cfg(c)->crank_recover_ds ? (uint32_t)power_cfg(c)->crank_recover_ds * 100u : 1200u;
}

uint32_t power_eff_rap_ms(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    if (pp->flags & PWR_FLAG_RAP_CAN_ACC)
        return c->set.policy.acc_grace_s ? (uint32_t)c->set.policy.acc_grace_s * 1000u : 1000u;
    uint16_t rap_s = get_u16_le(pp->rap_s_lo, pp->rap_s_hi);
    if (rap_s) return (uint32_t)rap_s * 1000u;
    return c->set.policy.acc_grace_s ? (uint32_t)c->set.policy.acc_grace_s * 1000u : 30000u;
}

uint32_t power_eff_suspend_limit_ms(const Core *c) {
    return power_cfg(c)->suspend_timeout_s ? (uint32_t)power_cfg(c)->suspend_timeout_s * 1000u : 120000u;
}

uint32_t power_eff_door_grace_ms(const Core *c) {
    return power_cfg(c)->rap_door_grace_ds ? (uint32_t)power_cfg(c)->rap_door_grace_ds * 100u : 100u;
}

uint8_t power_eff_sleep_adc_s(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    if (!(pp->flags & PWR_FLAG_SLEEP_ADC)) return 0u;
    if (c->pm.sleep_low_cnt || c->pm.sleep_adc_fail_cnt) return 1u; /* Confirms or clears a low/failed sample soon. */
    return pp->sleep_adc_s ? pp->sleep_adc_s : 15u;
}

/* Also true before the end of the ignition is certain, so that the sound has no gap there. */
bool power_rap_keep_on(const Core *c) {
    if (!FEATURE_POWER) return false;
    const PowerPolicy *pp = power_cfg(c);
    return c->power == PWR_RUN && !c->low && !c->pm.low_batt_latched && !c->pm.rap_closing &&
           !c->soft && !c->reboot && !c->soft_at &&
           !power_policy_is_stock(pp) && (pp->rap_s_lo || pp->rap_s_hi) &&
           !(pp->flags & PWR_FLAG_RAP_CAN_ACC);
}

uint32_t power_eff_fast_sleep_ms(const Core *c) {
    const PowerPolicy *pp = power_cfg(c);
    if (pp->sleep_mode == SLEEP_MODE_IMMEDIATE) return 0u;
    uint16_t fast_m = get_u16_le(pp->fast_sleep_m_lo, pp->fast_sleep_m_hi);
    if (pp->sleep_mode == SLEEP_MODE_STOCK && !fast_m) return 120000u;
    uint32_t mins = fast_m ? fast_m : 30u;
    if (pp->sleep_mode == SLEEP_MODE_ADAPTIVE || (pp->flags & PWR_FLAG_ADAPTIVE_SLEEP)) {
        uint8_t lo = power_eff_low_off(c);
        if (c->pm.adc_primed && (c->pm.adc_filt <= (unsigned)lo + 15u || c->pm.trend < 0))
            mins = mins > 4u ? mins >> 1 : 2u;
        if (c->pm.last_run_s && c->pm.last_run_s < 180u)
            mins = mins > 4u ? mins >> 1 : 2u;
        if (c->pm.wake_win_cnt >= 2u)
            mins = mins > 4u ? mins >> 1 : 2u;
        if (c->temp_seen && c->soc_temp >= 75u && mins > 10u)
            mins = 10u;
    }
    if (pp->max_park_h) {
        uint32_t max_s = (uint32_t)pp->max_park_h * 3600u;
        if (c->pm.park_total_s >= max_s) return 0u;
        uint32_t rem_s = max_s - c->pm.park_total_s;
        if (mins * 60u > rem_s) return rem_s * 1000u;
    }
    return mins * 60000u;
}

static uint8_t compute_logical(const Core *c) {
    if (c->pm.low_batt_latched || (c->low && (power_cfg(c)->flags & PWR_FLAG_LOW_BATT_DEEP)))
        return IPM_LOW_BATTERY_SHUTDOWN;
    if (c->pm.wake_lock_until) return IPM_FAULT_RECOVERY;
    switch (c->power) {
    case PWR_OFF:     return c->cycles ? IPM_FAULT_RECOVERY : IPM_OFF;
    case PWR_SUPPLY:
    case PWR_HOST:    return IPM_STARTING;
    case PWR_RUN:
        if (c->pm.crank_active) return IPM_CRANKING;
        return c->acc ? IPM_RUNNING : IPM_RETAINED_ACCESSORY;
    case PWR_ASK:
    case PWR_CONFIRM:
    case PWR_SETTLE:
    case PWR_SUSPEND: return IPM_SUSPEND_PENDING;
    case PWR_SLEEP:   return IPM_FAST_SLEEP;
    case PWR_DEEP:    return IPM_DEEP_SLEEP;
    case PWR_WAKE:    return IPM_WAKE;
    }
    return IPM_OFF;
}

void power_mgr_record_hist(Core *c, uint8_t kind, uint8_t reason) {
    if (!FEATURE_POWER) return;
    PowerState *pm = &c->pm;
    pm->hist[pm->hist_head] = (PowerHist){
        .up_s = c->now / 1000u, .kind = kind, .reason = reason,
        .state = pm->logical, .adc = pm->adc_filt ? pm->adc_filt : c->in.supply
    };
    pm->hist_head = (uint8_t)((pm->hist_head + 1u) % PWR_HIST_MAX);
    if (pm->hist_count < PWR_HIST_MAX) ++pm->hist_count;
}

void power_mgr_set_reset_cause(Core *c, uint8_t cause) {
    c->pm.last_wake_reason = cause == 2u ? WAKE_WATCHDOG : WAKE_POWER_ON;
}

void power_mgr_init(Core *c) {
    PowerState *pm = &c->pm;
    pm->logical = IPM_OFF;
    pm->prev_logical = IPM_OFF;
    pm->adc_min = 0xFFu;
    pm->crank_min_adc = 0xFFu;
    pm->adc_max = 0u;
    power_mgr_set_reset_cause(c, c->health.reset_cause);
    pm->active_fast_sleep_ms = 120000u;
}

void power_mgr_on_acc_change(Core *c, bool acc_on) {
    PowerState *pm = &c->pm;
    core_sat_inc16(&pm->ig_transitions);
    if (acc_on) {
        pm->rap_door_triggered = false;
        pm->rap_active = false;
        pm->rap_closing = false;
        pm->park_total_s = 0u;
        pm->run_start_at = c->now ? c->now : 1u;
        pm->adc_min = 0xFFu;
        pm->wake_win_cnt = 0u;
        pm->wake_win_at = 0u;
        pm->low_batt_latched = false;
        pm->wake_lock_until = 0u;
        pm->last_wake_reason = WAKE_IGNITION;
        power_mgr_record_hist(c, PWR_HIST_WAKE, WAKE_IGNITION);
    } else {
        if (pm->run_start_at) pm->last_run_s = core_age(c, pm->run_start_at) / 1000u;
        pm->rap_door_triggered = false;
        pm->rap_closing = false;
        pm->rap_active = (c->power == PWR_RUN) && !power_policy_is_stock(power_cfg(c)) &&
                         !(power_cfg(c)->flags & PWR_FLAG_RAP_CAN_ACC);
    }
}

void power_mgr_on_door_change(Core *c, bool door_open) {
    PowerState *pm = &c->pm;
    if (!door_open) return;
    core_sat_inc16(&pm->door_events);
    if (c->acc || c->power != PWR_RUN) return;
    /* Repeated door events must never extend an already-shortened timeout. */
    if (pm->rap_door_triggered) return;
    const PowerPolicy *pp = power_cfg(c);
    bool enabled = power_policy_is_stock(pp) || (pp->flags & PWR_FLAG_RAP_DOOR);
    if (!enabled) return;
    pm->rap_door_triggered = true;
    uint32_t soon = core_age(c, c->off_since) + power_eff_door_grace_ms(c);
    if (soon < c->off_limit) c->off_limit = soon;
    pm->last_shutdown_reason = SHUT_RAP_DOOR;
}

void power_mgr_on_suspend_ack(Core *c, uint32_t ack_ms) {
    c->pm.suspend_ack_ms = ack_ms > UINT16_MAX ? UINT16_MAX : (uint16_t)ack_ms;
}

static void record_shut(Core *c, uint8_t reason, uint8_t fallback) {
    PowerState *pm = &c->pm;
    pm->rap_active = false;
    pm->rap_closing = false;
    if (reason != SHUT_NONE) pm->last_shutdown_reason = reason;
    power_mgr_record_hist(c, PWR_HIST_SHUT, pm->last_shutdown_reason ? pm->last_shutdown_reason : fallback);
}

void power_mgr_on_suspend_fail(Core *c) {
    core_sat_inc16(&c->pm.suspend_failed_cnt);
    record_shut(c, SHUT_ANDROID_TIMEOUT, SHUT_ANDROID_TIMEOUT);
}

void power_mgr_on_sleep_enter(Core *c, uint8_t reason) {
    PowerState *pm = &c->pm;
    pm->active_fast_sleep_ms = power_eff_fast_sleep_ms(c);
    pm->sleep_low_cnt = 0u;
    pm->sleep_adc_fail_cnt = 0u;
    if (reason != SHUT_NONE || (power_cfg(c)->sleep_mode != SLEEP_MODE_IMMEDIATE && !pm->low_batt_latched))
        record_shut(c, reason, SHUT_ACC_TIMEOUT);
    else { pm->rap_active = false; pm->rap_closing = false; }
}

void power_mgr_on_deep_enter(Core *c, uint8_t reason) {
    record_shut(c, reason, SHUT_FAST_SLEEP_EXP);
}

void power_mgr_on_wake(Core *c, uint8_t reason) {
    PowerState *pm = &c->pm;
    pm->last_wake_reason = reason;
    power_mgr_record_hist(c, PWR_HIST_WAKE, reason);
}

bool power_mgr_can_wake_allowed(Core *c) {
    if (!FEATURE_POWER) return true;
    PowerState *pm = &c->pm;
    const PowerPolicy *pp = power_cfg(c);
    if (pm->low_batt_latched) return false;
    if (pm->wake_lock_until) return false;
    if (pp->flags & PWR_FLAG_WAKE_LOOP_GUARD) {
        uint8_t lim = pp->wake_limit_cnt ? pp->wake_limit_cnt : 5u;
        uint32_t win_ms = (pp->wake_window_m ? (uint32_t)pp->wake_window_m : 15u) * 60000u;
        if (!pm->wake_win_at || core_age(c, pm->wake_win_at) >= win_ms) {
            pm->wake_win_at = c->now ? c->now : 1u;
            pm->wake_win_cnt = 0u;
        }
        core_sat_inc16(&pm->unexpected_wakes);
        if (++pm->wake_win_cnt > lim) {
            core_sat_inc16(&pm->wake_loop_trips);
            uint32_t cd = (pp->wake_cooldown_s ? (uint32_t)pp->wake_cooldown_s : 60u) * 1000u;
            pm->wake_lock_until = (c->now + cd) | 1u;
            pm->last_shutdown_reason = SHUT_WAKE_LOOP;
            power_mgr_record_hist(c, PWR_HIST_SHUT, SHUT_WAKE_LOOP);
            return false;
        }
    }
    return true;
}

void power_mgr_tick(Core *c) {
    if (!FEATURE_POWER) return;
    PowerState *pm = &c->pm;
    const PowerPolicy *pp = power_cfg(c);

    /* 1. Supply ADC filtering, min/max, trend, and implausible reading detection. */
    if (!c->out.sleep || c->in.supply_sampled) {
        uint8_t raw = c->in.supply;
        /* Implausible reading: stuck at 0x00 or 0xFF when running is suspicious; count consecutive extremes. */
        if (!c->out.sleep && raw == 0u) {
            if (pm->adc_zero_streak < 255u) ++pm->adc_zero_streak;
            if (pm->adc_zero_streak >= 50u && !pm->adc_fault) {
                pm->adc_fault = true;
                core_sat_inc16(&pm->adc_fault_cnt);
            }
        } else {
            pm->adc_zero_streak = 0u;
            pm->adc_fault = false;
        }
        uint8_t shift = pp->adc_filter_shift;
        if (!pm->adc_primed || !shift) {
            pm->adc_filt_q8 = (uint16_t)((uint16_t)raw << 8);
            pm->adc_primed = true;
        } else {
            int32_t diff = (int32_t)((uint16_t)raw << 8) - (int32_t)pm->adc_filt_q8;
            pm->adc_filt_q8 = (uint16_t)((int32_t)pm->adc_filt_q8 + (diff >> shift));
        }
        pm->adc_filt = (uint8_t)(pm->adc_filt_q8 >> 8);
        if (raw > 0u) {
            if (raw < pm->adc_min) pm->adc_min = raw;
            if (raw > pm->adc_max) pm->adc_max = raw;
        }
        /* Trend evaluation once every 5 seconds. */
        if (core_age(c, pm->trend_at) >= 5000u) {
            pm->trend_at = c->now;
            if (pm->trend_ref) {
                int16_t delta = (int16_t)pm->adc_filt - (int16_t)pm->trend_ref;
                pm->trend = delta <= -3 ? -1 : delta >= 3 ? 1 : 0;
            }
            pm->trend_ref = pm->adc_filt;
        }
        /* Sleep-mode battery protection when periodic sleep ADC sampling is opted in. */
        if (c->out.sleep && c->power == PWR_SLEEP && c->in.supply_sampled && (pp->flags & PWR_FLAG_SLEEP_ADC)) {
            pm->sleep_adc_fail_cnt = 0u;
            uint8_t sl_lo = pp->low_sleep_adc ? pp->low_sleep_adc : power_eff_low_off(c);
            if (raw <= sl_lo) {
                if (++pm->sleep_low_cnt >= SLEEP_LOW_SAMPLES) {
                    pm->low_batt_latched = true;
                    core_sat_inc16(&pm->low_batt_events);
                    pm->last_shutdown_reason = SHUT_LOW_BATT;
                }
            } else {
                pm->sleep_low_cnt = 0u;
            }
        }
    } else if (c->out.sleep && c->power == PWR_SLEEP && c->in.supply_failed && (pp->flags & PWR_FLAG_SLEEP_ADC)) {
        pm->adc_fault = true;
        core_sat_inc16(&pm->adc_fault_cnt);
        if (++pm->sleep_adc_fail_cnt >= SLEEP_LOW_SAMPLES) {
            pm->low_batt_latched = true;
            pm->last_shutdown_reason = SHUT_FAULT;
        }
    }

    /* 2. Extended crank-dip tracking and retry protection (in PWR_RUN). */
    uint8_t s_low = power_eff_low_off(c);
    uint8_t s_ok = power_eff_low_on(c);
    bool crank_end = false;
    if ((pp->flags & PWR_FLAG_CRANK_PROTECT) && c->power == PWR_RUN && !c->low) {
        if (c->in.supply <= s_low) {
            if (pm->crank_dip_ms < 255u) ++pm->crank_dip_ms;
            if (!pm->crank_active && pm->crank_dip_ms >= 5u) {
                pm->crank_active = true;
                pm->crank_start_at = c->now;
                core_sat_inc16(&pm->crank_count);
                if (!pm->crank_win_at || core_age(c, pm->crank_win_at) >= 60000u) {
                    pm->crank_win_at = c->now ? c->now : 1u;
                    pm->crank_win_cnt = 0u;
                }
                if (pm->crank_win_cnt < 255u) ++pm->crank_win_cnt;
                if (pp->crank_max_retries && pm->crank_win_cnt > pp->crank_max_retries) {
                    pm->low_batt_latched = true;
                    pm->last_shutdown_reason = SHUT_LOW_BATT;
                    core_sat_inc16(&pm->low_batt_events);
                }
            }
            if (pm->crank_active && c->in.supply < pm->crank_min_adc) pm->crank_min_adc = c->in.supply;
        } else {
            pm->crank_dip_ms = 0u;
            if (pm->crank_active && c->in.supply >= s_ok) crank_end = true;
        }
    } else {
        pm->crank_dip_ms = 0u;
        if (pm->crank_active) crank_end = true;
    }
    if (crank_end) {
        uint32_t dur = core_age(c, pm->crank_start_at);
        pm->crank_last_ms = dur > UINT16_MAX ? UINT16_MAX : (uint16_t)dur;
        if (pm->crank_last_ms > pm->crank_max_ms) pm->crank_max_ms = pm->crank_last_ms;
        pm->crank_active = false;
    }

    /* Count low-battery events on rising edge of c->low. */
    if (c->low && !pm->low_prev) {
        core_sat_inc16(&pm->low_batt_events);
        if (pp->flags & PWR_FLAG_LOW_BATT_DEEP) {
            pm->low_batt_latched = true;
            pm->last_shutdown_reason = SHUT_LOW_BATT;
        }
    }
    pm->low_prev = c->low;
    if (!c->low && pm->low_batt_latched && c->power == PWR_RUN && c->in.supply >= s_ok &&
        core_age(c, c->ok_since) >= power_eff_recover_ms(c))
        pm->low_batt_latched = false;

    /* Cleared when over so 32-bit wraparound cannot re-arm or re-lock. */
    if (pm->wake_lock_until && (int32_t)(c->now - pm->wake_lock_until) >= 0) pm->wake_lock_until = 0u;
    if (pm->cal_armed && core_age(c, pm->cal_arm_at) > 5000u) pm->cal_armed = false;

    /* 3. Per-second state residence and cumulative parking accounting. */
    uint8_t next_logical = compute_logical(c);
    if (next_logical != pm->logical) {
        pm->prev_logical = pm->logical;
        pm->logical = next_logical;
    }
    if (!pm->sec_primed) { pm->sec_at = c->now; pm->trend_at = c->now; pm->sec_primed = true; }
    if (core_age(c, pm->sec_at) >= 1000u) {
        pm->sec_at += 1000u;
        if (pm->logical < PWR_STATES) ++pm->state_sec[pm->logical];
        if (c->power == PWR_SLEEP || c->power == PWR_DEEP) ++pm->park_total_s;
    }

    /* 4. Hold long-idle sentinel timestamps safely below 32-bit wraparound (trend_at is in core.c hold_ages). */
    if (!(c->now & 0xFFFFFu)) {
        if (pm->wake_win_at && core_age(c, pm->wake_win_at) > 0x40000000u) pm->wake_win_at = 0u;
        if (pm->crank_win_at && core_age(c, pm->crank_win_at) > 0x40000000u) pm->crank_win_at = 0u;
        if (pm->run_start_at && core_age(c, pm->run_start_at) > 0x40000000u) pm->run_start_at = c->now - 0x40000000u;
    }
}

static unsigned f6_err(uint8_t *out, uint8_t sub, uint8_t code) {
    out[0] = 0xFF; out[1] = sub; out[2] = code;
    return 3u;
}

static bool commit_policy(Core *c, const PowerPolicy *trial, bool *changed) {
    if (!power_policy_valid(trial, &c->set.policy)) return false;
    uint8_t *to = (uint8_t *)&c->set.power_cfg;
    const uint8_t *from = (const uint8_t *)trial;
    /* Writing what is stored already must not cost a flash erase. */
    for (unsigned i = 0; i < sizeof *trial; ++i) if (to[i] != from[i]) { to[i] = from[i]; *changed = true; }
    return true;
}

unsigned power_mgr_command(Core *c, const uint8_t *p, unsigned n, uint8_t *out, unsigned out_cap, bool moving, bool *settings_changed) {
    *settings_changed = false;
    if (n < 1u || out_cap < 80u) return 0u;
    uint8_t sub = p[0];
    if (sub <= 0x0Cu && (0x1AF3u & (1u << sub)) && n != 1u) return f6_err(out, sub, F6_ERR_LEN);
    PowerPolicy *pp = &c->set.power_cfg;
    const PowerState *pm = &c->pm;
    bool cal_locked = moving && (pp->cal_flags & PWR_CAL_VALID);
    uint8_t *to = out;

    switch (sub) {
    case 0x00: { /* Get capabilities & protocol version */
        uint32_t caps = PWR_CAP_RAP | PWR_CAP_PROFILES | PWR_CAP_CALIBRATION | PWR_CAP_SLEEP_ADC |
                        PWR_CAP_WAKE_GUARD | PWR_CAP_CRANK_STATS | PWR_CAP_ADAPTIVE | PWR_CAP_HISTORY;
        *to++ = 0x00; *to++ = PWR_PROTO_VER; *to++ = PWR_POLICY_VER; *to++ = sizeof(PowerPolicy);
        to = core_be32(to, caps);
        *to++ = PWR_PROF_MAX; *to++ = PWR_HIST_MAX;
        return (unsigned)(to - out);
    }
    case 0x01: { /* Read complete PowerPolicy (36 B) */
        *to++ = 0x01;
        const uint8_t *src = (const uint8_t *)pp;
        for (unsigned i = 0; i < sizeof *pp; ++i) *to++ = src[i];
        return (unsigned)(to - out);
    }
    case 0x02: { /* Update individual setting: F6 02 <offset> <val> */
        if (n != 3u) return f6_err(out, sub, F6_ERR_LEN);
        uint8_t off = p[1], val = p[2];
        if (off >= sizeof(PowerPolicy)) return f6_err(out, sub, F6_ERR_RANGE);
        /* Calibration bytes 26..30 must only be changed via F6 0A maintenance mode. */
        if (off >= offsetof(PowerPolicy, cal_scale_lo) && off <= offsetof(PowerPolicy, cal_flags))
            return f6_err(out, sub, F6_ERR_ARM);
        if (off >= offsetof(PowerPolicy, low_shut_mv_lo) && off <= offsetof(PowerPolicy, low_rec_mv_hi) &&
            !(pp->cal_flags & PWR_CAL_VALID) && val)
            return f6_err(out, sub, F6_ERR_UNCAL);
        PowerPolicy trial = *pp;
        if (off != offsetof(PowerPolicy, version) && off != offsetof(PowerPolicy, profile)) {
            trial.version = PWR_POLICY_VER;
            trial.profile = PWR_PROF_CUSTOM;
        }
        ((uint8_t *)&trial)[off] = val;
        if (!commit_policy(c, &trial, settings_changed)) return f6_err(out, sub, F6_ERR_RANGE);
        *to++ = 0x02; *to++ = off; *to++ = val;
        return 3u;
    }
    case 0x03: { /* Write complete validated PowerPolicy: F6 03 <36 B> */
        if (n != 1u + sizeof(PowerPolicy)) return f6_err(out, sub, F6_ERR_LEN);
        PowerPolicy trial;
        uint8_t *dst = (uint8_t *)&trial;
        for (unsigned i = 0; i < sizeof trial; ++i) dst[i] = p[1u + i];
        bool stock_reset = power_policy_is_stock(&trial);
        if (stock_reset && cal_locked) return f6_err(out, sub, F6_ERR_MOVING);
        /* Calibration bytes cannot be modified via F6 03 unless matching current calibration. */
        const uint8_t *cur = (const uint8_t *)pp;
        for (unsigned i = offsetof(PowerPolicy, cal_scale_lo); !stock_reset && i <= offsetof(PowerPolicy, cal_flags); ++i)
            if (dst[i] != cur[i]) return f6_err(out, sub, F6_ERR_ARM);
        if (!(trial.cal_flags & PWR_CAL_VALID) &&
            (trial.low_shut_mv_lo || trial.low_shut_mv_hi || trial.low_rec_mv_lo || trial.low_rec_mv_hi))
            return f6_err(out, sub, F6_ERR_UNCAL);
        if (!commit_policy(c, &trial, settings_changed)) return f6_err(out, sub, F6_ERR_RANGE);
        *to++ = 0x03; *to++ = 0u;
        return 2u;
    }
    case 0x04: { /* Live power status */
        uint8_t door = (c->can_door_driver || (c->veh_host_flags & VEH_DOOR_DRIVER)) ? 1u : 0u;
        uint8_t live = (uint8_t)((c->low ? 1u : 0u) | (pm->crank_active ? 2u : 0u) |
            (pm->rap_active ? 4u : 0u) | (pm->low_batt_latched ? 8u : 0u) |
            (pm->adc_fault ? 16u : 0u) | (pm->wake_lock_until ? 32u : 0u) |
            ((pp->cal_flags & PWR_CAL_VALID) ? 64u : 0u));
        uint16_t mv = power_adc_to_mv(pp, pm->adc_filt);
        *to++ = 0x04; *to++ = PWR_PROTO_VER;
        *to++ = pm->logical; *to++ = pm->prev_logical; *to++ = (uint8_t)c->power;
        *to++ = pp->profile; *to++ = live;
        *to++ = pm->last_wake_reason; *to++ = pm->last_shutdown_reason;
        *to++ = c->acc ? 1u : 0u; *to++ = door;
        *to++ = c->in.supply; *to++ = pm->adc_filt;
        to = core_be16(to, mv);
        *to++ = (uint8_t)pm->trend;
        *to++ = (pp->cal_flags & PWR_CAL_VALID) ? 1u : 0u;
        return (unsigned)(to - out);
    }
    case 0x05: { /* Supply voltage diagnostics */
        const uint8_t adcs[4] = {pm->adc_filt, pm->adc_min, pm->adc_max, pm->crank_min_adc};
        *to++ = 0x05; *to++ = PWR_PROTO_VER;
        *to++ = c->in.supply;
        for (unsigned i = 0; i < 4u; ++i) *to++ = adcs[i];
        for (unsigned i = 0; i < 4u; ++i)
            to = core_be16(to, (i == 1u || i == 3u) && adcs[i] == 0xFFu ? 0u : power_adc_to_mv(pp, adcs[i]));
        *to++ = (uint8_t)pm->trend;
        *to++ = (pp->cal_flags & PWR_CAL_VALID) ? 1u : 0u;
        *to++ = pm->adc_fault ? 1u : 0u;
        to = core_be16(to, pm->adc_fault_cnt);
        to = core_be16(to, pm->low_batt_events);
        return (unsigned)(to - out);
    }
    case 0x06: { /* Power statistics */
        const uint16_t *u = &pm->ig_transitions;
        *to++ = 0x06; *to++ = PWR_PROTO_VER;
        for (unsigned i = 0; i < 9u; ++i) to = core_be16(to, u[i]);
        to = core_be32(to, pm->park_total_s);
        for (unsigned i = 0; i < PWR_STATES; ++i) to = core_be32(to, pm->state_sec[i]);
        return (unsigned)(to - out);
    }
    case 0x07: { /* Wake and shutdown history */
        *to++ = 0x07; *to++ = PWR_PROTO_VER;
        *to++ = pm->hist_count;
        unsigned start = (pm->hist_head + PWR_HIST_MAX - pm->hist_count) % PWR_HIST_MAX;
        for (unsigned i = 0; i < pm->hist_count; ++i) {
            const PowerHist *h = &pm->hist[(start + i) % PWR_HIST_MAX];
            to = core_be32(to, h->up_s);
            *to++ = h->kind; *to++ = h->reason; *to++ = h->state; *to++ = h->adc;
        }
        return (unsigned)(to - out);
    }
    case 0x08: { /* Select power profile: F6 08 <profile> */
        if (n != 2u) return f6_err(out, sub, F6_ERR_LEN);
        if (p[1] > PWR_PROF_MAX) return f6_err(out, sub, F6_ERR_RANGE);
        if (p[1] == PWR_PROF_STOCK && cal_locked) return f6_err(out, sub, F6_ERR_MOVING);
        PowerPolicy trial = *pp;
        power_policy_profile(&trial, p[1]);
        if (!commit_policy(c, &trial, settings_changed)) return f6_err(out, sub, F6_ERR_RANGE);
        *to++ = 0x08; *to++ = p[1];
        return 2u;
    }
    case 0x09: { /* Read calibration */
        *to++ = 0x09; *to++ = PWR_PROTO_VER;
        *to++ = (pp->cal_flags & PWR_CAL_VALID) ? 1u : 0u;
        to = core_be16(to, get_u16_le(pp->cal_scale_lo, pp->cal_scale_hi));
        to = core_be16(to, (uint16_t)get_i16_le(pp->cal_off_lo, pp->cal_off_hi));
        to = core_be16(to, get_u16_le(pp->low_shut_mv_lo, pp->low_shut_mv_hi));
        to = core_be16(to, get_u16_le(pp->low_rec_mv_lo, pp->low_rec_mv_hi));
        *to++ = c->in.supply;
        to = core_be16(to, power_adc_to_mv(pp, c->in.supply));
        return (unsigned)(to - out);
    }
    case 0x0A: { /* Configure calibration via maintenance mode */
        if (moving) return f6_err(out, sub, F6_ERR_MOVING);
        if (n < 2u) return f6_err(out, sub, F6_ERR_LEN);
        if (p[1] > 2u) return f6_err(out, sub, F6_ERR_RANGE);
        if (p[1] == 0u) {
            if (n != 2u) return f6_err(out, sub, F6_ERR_LEN);
            c->pm.cal_armed = true;
            c->pm.cal_arm_at = c->now;
            *to++ = 0x0A; *to++ = 2u; /* Armed */
            return 2u;
        }
        bool is_clear = (p[1] == 2u), is_commit = (p[1] == 1u);
        if ((is_clear && n != 2u) || (is_commit && n != 6u)) return f6_err(out, sub, F6_ERR_LEN);
        if (!c->pm.cal_armed || core_age(c, c->pm.cal_arm_at) > 5000u)
            return f6_err(out, sub, F6_ERR_ARM);
        c->pm.cal_armed = false;
        PowerPolicy trial = *pp;
        if (is_clear) {
            clear_cal_and_mv(&trial);
        } else {
            uint16_t scale = (uint16_t)(((uint16_t)p[2] << 8) | p[3]);
            int16_t off = (int16_t)(((uint16_t)p[4] << 8) | p[5]);
            if (power_policy_is_stock(&trial)) {
                trial.version = PWR_POLICY_VER;
                trial.profile = PWR_PROF_CUSTOM;
            }
            set_u16_le(&trial.cal_scale_lo, &trial.cal_scale_hi, scale);
            set_u16_le(&trial.cal_off_lo, &trial.cal_off_hi, (uint16_t)off);
            trial.cal_flags = PWR_CAL_VALID;
        }
        if (!commit_policy(c, &trial, settings_changed)) return f6_err(out, sub, F6_ERR_RANGE);
        *to++ = 0x0A; *to++ = 0u;
        return 2u;
    }
    case 0x0B: { /* Reset PowerPolicy to stock */
        if (cal_locked) return f6_err(out, sub, F6_ERR_MOVING);
        PowerPolicy stock = {0};
        (void)commit_policy(c, &stock, settings_changed);
        *to++ = 0x0B; *to++ = 0u;
        return 2u;
    }
    case 0x0C: { /* Active timers & pending transitions */
        uint32_t rap_rem = 0u, susp_rem = 0u, sleep_rem = 0u, park_rem_s = 0u, lock_rem = 0u;
        uint16_t crank_ms = 0u;
        uint8_t pend = 0u;
        if (c->power == PWR_RUN && !c->acc) {
            rap_rem = rem_ms(c, c->off_since, c->off_limit);
            pend |= 1u;
        }
        if (c->power == PWR_ASK || c->power == PWR_CONFIRM || c->power == PWR_SETTLE) {
            susp_rem = rem_ms(c, c->since, power_eff_suspend_limit_ms(c));
            pend |= 2u;
        }
        if (c->power == PWR_SLEEP) {
            sleep_rem = rem_ms(c, c->since, pm->active_fast_sleep_ms);
            pend |= 4u;
        }
        if (pp->max_park_h) {
            uint32_t max_s = (uint32_t)pp->max_park_h * 3600u;
            park_rem_s = pm->park_total_s < max_s ? max_s - pm->park_total_s : 0u;
        }
        if (pm->crank_active) {
            uint32_t el = core_age(c, pm->crank_start_at);
            crank_ms = el > UINT16_MAX ? UINT16_MAX : (uint16_t)el;
            pend |= 8u;
        }
        if (pm->wake_lock_until && (int32_t)(pm->wake_lock_until - c->now) > 0) {
            lock_rem = pm->wake_lock_until - c->now;
            pend |= 16u;
        }
        *to++ = 0x0C; *to++ = PWR_PROTO_VER; *to++ = pm->logical;
        to = core_be32(to, rap_rem);
        to = core_be32(to, susp_rem);
        to = core_be32(to, sleep_rem);
        to = core_be32(to, park_rem_s);
        to = core_be16(to, crank_ms);
        to = core_be32(to, lock_rem);
        *to++ = pend;
        return (unsigned)(to - out);
    }
    default:
        return f6_err(out, sub, F6_ERR_RANGE);
    }
}
