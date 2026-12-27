#ifndef OPENFYT_POWER_MGR_H
#define OPENFYT_POWER_MGR_H
#include "core.h"

/* Intelligent Power Management (IPM) subsystem for OpenFYT-MCU (N32G031 / L7870).
 *
 * Extends the stock power state machine with:
 * - 11 logical operating states (IPM_OFF .. IPM_FAULT_RECOVERY)
 * - Configurable Retained Accessory Power (RAP) with driver-door acceleration
 * - Configurable sleep policy (immediate, fast-resume, timed deep, adaptive, max-park)
 * - Fixed-point calibrated supply monitoring, EMA filtering, trend, ADC fault detection
 * - Extended crank-dip ride-through, retry guard, and crank statistics
 * - Wake-loop protection and wake/shutdown history
 * - F6 00..0C host protocol extension
 *
 * All-zero PowerPolicy preserves 100% stock-identical behavior.
 */
enum {
    PWR_PROTO_VER = 1,
    PWR_POLICY_VER = 1,
    PWR_HIST_MAX = POWER_HIST_MAX,
    PWR_STATES = POWER_LOGICAL_STATES
};

/* Logical operating states (distinct from wire-level Power enum in core.h). */
enum {
    IPM_OFF = 0,
    IPM_STARTING = 1,
    IPM_RUNNING = 2,
    IPM_CRANKING = 3,
    IPM_RETAINED_ACCESSORY = 4,
    IPM_SUSPEND_PENDING = 5,
    IPM_FAST_SLEEP = 6,
    IPM_DEEP_SLEEP = 7,
    IPM_LOW_BATTERY_SHUTDOWN = 8,
    IPM_WAKE = 9,
    IPM_FAULT_RECOVERY = 10
};

/* Adaptive power profiles. */
enum {
    PWR_PROF_STOCK = 0,
    PWR_PROF_ECONOMY = 1,
    PWR_PROF_BALANCED = 2,
    PWR_PROF_FAST_RESUME = 3,
    PWR_PROF_CUSTOM = 4,
    PWR_PROF_MAX = 4
};

/* Sleep modes. */
enum {
    SLEEP_MODE_STOCK = 0,
    SLEEP_MODE_IMMEDIATE = 1,
    SLEEP_MODE_FAST_RESUME = 2,
    SLEEP_MODE_TIMED_DEEP = 3,
    SLEEP_MODE_ADAPTIVE = 4,
    SLEEP_MODE_MAX = 4
};

/* PowerPolicy.flags bitmask. */
enum {
    PWR_FLAG_RAP_DOOR        = 1u << 0,
    PWR_FLAG_RAP_CAN_ACC     = 1u << 1,
    PWR_FLAG_ADAPTIVE_SLEEP  = 1u << 2,
    PWR_FLAG_SLEEP_ADC       = 1u << 3,
    PWR_FLAG_WAKE_LOOP_GUARD = 1u << 4,
    PWR_FLAG_LOW_BATT_DEEP   = 1u << 5,
    PWR_FLAG_CRANK_PROTECT   = 1u << 6,
    PWR_FLAG_CAN_WAKE_VALID  = 1u << 7  /* Reserved; rejected if set. */
};

/* PowerPolicy.cal_flags bitmask. */
enum { PWR_CAL_VALID = 1u << 0 };

/* Wake and shutdown reason codes. */
enum {
    WAKE_NONE = 0, WAKE_POWER_ON = 1, WAKE_IGNITION = 2,
    WAKE_CAN_VALID = 3, WAKE_WATCHDOG = 4, WAKE_UNEXPECTED = 5
};
enum {
    SHUT_NONE = 0, SHUT_ACC_TIMEOUT = 1, SHUT_RAP_DOOR = 2,
    SHUT_IMMEDIATE = 3, SHUT_FAST_SLEEP_EXP = 4, SHUT_MAX_PARK = 5,
    SHUT_LOW_BATT = 6, SHUT_ANDROID_TIMEOUT = 7, SHUT_HOST_SOFT = 8,
    SHUT_WAKE_LOOP = 9, SHUT_FAULT = 10
};
enum { PWR_HIST_WAKE = 1, PWR_HIST_SHUT = 2 };

/* F6 error codes (F6 FF <sub> <err>). */
enum {
    F6_ERR_LEN = 1, F6_ERR_RANGE = 2, F6_ERR_ARM = 3,
    F6_ERR_MOVING = 4, F6_ERR_UNCAL = 5
};

/* Capabilities bitmask reported by F6 00. */
enum {
    PWR_CAP_RAP          = 1u << 0,
    PWR_CAP_PROFILES     = 1u << 1,
    PWR_CAP_CALIBRATION  = 1u << 2,
    PWR_CAP_SLEEP_ADC    = 1u << 3,
    PWR_CAP_WAKE_GUARD   = 1u << 4,
    PWR_CAP_CRANK_STATS  = 1u << 5,
    PWR_CAP_ADAPTIVE     = 1u << 6,
    PWR_CAP_HISTORY      = 1u << 7
};

/* Policy helpers & validation. */
void power_policy_default(PowerPolicy *p);
void power_policy_profile(PowerPolicy *p, uint8_t profile);
bool power_policy_valid(const PowerPolicy *p, const Policy *legacy);
bool power_policy_is_stock(const PowerPolicy *p);

/* The policy in force: the stock one in a build without this part, whatever is stored. */
static inline const PowerPolicy *power_cfg(const Core *c) {
    static const PowerPolicy stock;
    return FEATURE_POWER ? &c->set.power_cfg : &stock;
}

/* Supply conversion & thresholds (fixed-point, no float). */
uint16_t power_adc_to_mv(const PowerPolicy *p, uint8_t adc);
uint8_t power_eff_low_off(const Core *c);
uint8_t power_eff_low_on(const Core *c);
uint32_t power_eff_crank_ms(const Core *c);
uint32_t power_eff_recover_ms(const Core *c);
uint32_t power_eff_rap_ms(const Core *c);
uint32_t power_eff_suspend_limit_ms(const Core *c);
uint32_t power_eff_fast_sleep_ms(const Core *c);
uint32_t power_eff_door_grace_ms(const Core *c);
uint8_t power_eff_sleep_adc_s(const Core *c);
bool power_rap_keep_on(const Core *c);

/* Runtime lifecycle hooks called from core.c. */
void power_mgr_init(Core *c);
void power_mgr_set_reset_cause(Core *c, uint8_t cause);
void power_mgr_tick(Core *c);
void power_mgr_on_acc_change(Core *c, bool acc_on);
void power_mgr_on_door_change(Core *c, bool door_open);
void power_mgr_on_suspend_ack(Core *c, uint32_t ack_ms);
void power_mgr_on_suspend_fail(Core *c);
void power_mgr_on_sleep_enter(Core *c, uint8_t reason);
void power_mgr_on_deep_enter(Core *c, uint8_t reason);
void power_mgr_on_wake(Core *c, uint8_t reason);
bool power_mgr_can_wake_allowed(Core *c);
void power_mgr_record_hist(Core *c, uint8_t kind, uint8_t reason);

/* F6 00..0C command handler. Returns reply length written to out, or 0.
 * Note: coupled 16-bit mV thresholds (low_shut_mv/low_rec_mv) must be written atomically via F6 03. */
unsigned power_mgr_command(Core *c, const uint8_t *p, unsigned n, uint8_t *out, unsigned out_cap, bool moving, bool *settings_changed);
#endif
