#ifndef OPENFYT_POWER_MGR_H
#define OPENFYT_POWER_MGR_H
#include "core.h"

/* Everything that decides when the host, the panel and this controller have power: the state
 * machine, the supply monitor, the PowerPolicy settings and the F6 commands.
 *
 * An all-zero PowerPolicy gives the original's timing. F6 is absent without FEATURE_POWER.
 */
enum { PWR_PROTO_VER = 1, PWR_POLICY_VER = 1, PWR_HIST_MAX = 8, PWR_REPLY_MAX = 80 };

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

/* Sleep modes. TIMED_DEEP does the same as FAST_RESUME and is kept for stored settings. */
enum {
    SLEEP_MODE_STOCK = 0,
    SLEEP_MODE_IMMEDIATE = 1,
    SLEEP_MODE_FAST_RESUME = 2,
    SLEEP_MODE_TIMED_DEEP = 3,
    SLEEP_MODE_ADAPTIVE = 4,
    SLEEP_MODE_MAX = 4
};

/* PowerPolicy.flags bitmask. ADAPTIVE_SLEEP is the older way to ask for SLEEP_MODE_ADAPTIVE.
 * CAN_WAKE_VALID never did anything and is refused. */
enum {
    PWR_FLAG_RAP_DOOR        = 1u << 0,
    PWR_FLAG_RAP_CAN_ACC     = 1u << 1,
    PWR_FLAG_ADAPTIVE_SLEEP  = 1u << 2,
    PWR_FLAG_SLEEP_ADC       = 1u << 3,
    PWR_FLAG_WAKE_LOOP_GUARD = 1u << 4,
    PWR_FLAG_LOW_BATT_DEEP   = 1u << 5,
    PWR_FLAG_CRANK_PROTECT   = 1u << 6,
    PWR_FLAG_CAN_WAKE_VALID  = 1u << 7
};

/* PowerPolicy.cal_flags bitmask. */
enum { PWR_CAL_VALID = 1u << 0 };

/* Wake and shutdown reason codes. */
enum {
    WAKE_NONE = 0, WAKE_POWER_ON = 1, WAKE_IGNITION = 2,
    WAKE_CAN_VALID = 3, WAKE_WATCHDOG = 4, WAKE_HOST_SERIAL = 5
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

/* A reading in millivolts, or 0 without a calibration. */
uint16_t power_adc_to_mv(const PowerPolicy *p, uint8_t adc);
static inline uint8_t power_eff_low_off(const Core *c) { return c->pm.lim.low_off; }
static inline uint8_t power_eff_low_on(const Core *c) { return c->pm.lim.low_on; }
/* How long the host stays on after the ignition. */
static inline uint32_t power_eff_rap_ms(const Core *c) { return c->pm.lim.rap_ms; }
/* Call after any change to Settings.policy or Settings.power_cfg. */
void power_refresh(Core *c);

/* Panel and sound outlive the ignition in this run, unless something else ends them. */
bool power_rap_applies(const Core *c);
/* The same, and the ignition is off. */
bool power_rap_keep_on(const Core *c);
/* Driver door is currently reported open by the host bridge or a CAN rule. */
bool power_door_open(const Core *c);
/* The supply is low right now, for longer than a glitch. */
bool power_dipped(const Core *c);
/* True while a PA10 wake is waiting for ACC and power-on settle (stock 0x20000AA5 != 0). */
static inline bool power_table_held(const Core *c) { return c->pm.host_wake_hold; }

/* In the order in which core_tick uses them. */
void power_init(Core *c);
void power_supply(Core *c);
void power_step(Core *c);
void power_account(Core *c);
/* Single authority for host_phase and its c->ready mirror; announce/cancel route through the mutators. */
void power_host_phase(Core *c);
void power_set_ready(Core *c);
void power_clear_ready(Core *c);

void power_on_acc(Core *c);                     /* c->acc has just changed. */
void power_on_door(Core *c);                    /* The driver's door has just opened. */
void power_door_at_acc_loss(Core *c);          /* ACC dropped with the driver's door already open. */
/* The single owner of the ignition-off deadline and the reason it will end. */
void power_set_off_limit(Core *c, uint32_t limit, uint8_t reason);
/* Event-shortened deadline (door): independent of policy edits, applied via min(). */
void power_set_event_limit(Core *c, uint32_t limit, uint8_t reason);
/* 01 7F host-requested ignition-off deadline; survives unrelated policy edits. */
void power_set_host_grace(Core *c, uint32_t limit);
void power_reply(Core *c, uint8_t code);        /* 5F, 61, 62: the host agrees, prepares, is done. */

/* F6 00..0C. Writes at most PWR_REPLY_MAX bytes to out and returns how many. */
unsigned power_command_f6(Core *c, const uint8_t *p, unsigned n, uint8_t *out, bool moving, bool *changed);
#endif
