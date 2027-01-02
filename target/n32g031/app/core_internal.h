#ifndef OPENFYT_CORE_INTERNAL_H
#define OPENFYT_CORE_INTERNAL_H
#include "core.h"
#include <stddef.h>

/* What core.c, power_mgr.c and audio.c share with each other. Nothing else includes this. */
/* Kept out of the caller, whose stack would otherwise hold the buffers of all of them at once. */
#if defined(__GNUC__) || defined(__clang__)
#define APART __attribute__((noinline))
static inline void compiler_barrier(void) { __asm__ __volatile__("" ::: "memory"); }
#else
#define APART
static inline void compiler_barrier(void) {}
#endif

enum { NONE = 0xFF, IDLE = 0xFF };
/* Opt-in amplifier cycling protection. 0 leaves stock timing and pin parity untouched.
 * With a positive limit, at most OPENFYT_AMP_CYCLE_MAX rising edges in
 * OPENFYT_AMP_CYCLE_WINDOW_MS are allowed; the next start is inhibited and the off/rest
 * interval is extended by OPENFYT_AMP_CYCLE_BACKOFF_MS. The ring holds at most 4 edges. */
#ifndef OPENFYT_AMP_CYCLE_MAX
#define OPENFYT_AMP_CYCLE_MAX 0
#endif
#ifndef OPENFYT_AMP_CYCLE_WINDOW_MS
#define OPENFYT_AMP_CYCLE_WINDOW_MS 60000u
#endif
#ifndef OPENFYT_AMP_CYCLE_BACKOFF_MS
#define OPENFYT_AMP_CYCLE_BACKOFF_MS 30000u
#endif
/* Bounded grace after a source change before an uncommitted DSP route
 * releases the warm amplifier and lets the normal mute/off sequence run. */
#ifndef OPENFYT_DSP_ROUTE_GRACE_MS
#define OPENFYT_DSP_ROUTE_GRACE_MS 1500u
#endif
/* Opt-in per-source mute durations in 0.1 s, as {source_code, tenths} pairs with a
 * trailing comma, e.g. -DOPENFYT_SOURCE_MUTE_TABLE="{0x01,30},{0x04,15},". Empty by default.
 * source_code is the reported source in 01 00 04 (ev(c,4,code)), not the 01 00 <cmd>
 * byte that selects it: core.c's src_map maps command 0x12 to reported source 0x01 and
 * command 0x14 to 0x04. Integrators must identify their vehicle's reported source codes
 * on hardware (AIP-002/bench gate) before populating this: a source number alone does
 * not identify radio, Bluetooth or media (specifications/head-unit.md:159-177). A
 * matching code replaces the global source_mute_10ms; unmatched codes keep the global
 * value. No settings/wire format change. */
#ifndef OPENFYT_SOURCE_MUTE_TABLE
#define OPENFYT_SOURCE_MUTE_TABLE
#endif
/* Milliseconds. Values marked (observed) were measured by running the original
 * firmware as a black box in the machine model. */
enum {
    T_ACC = 20, T_ACC_LOST = 500, T_REVERSE = 5,
    T_REVERSE_SHOWN = 2500, T_BRAKE = 50, T_MUTE_PIN = 10000,
    T_SOUND = 3000, T_AMP_FREE = 4500, T_AMP_OFF = 90, T_SOUND_BACK = 3900, T_SOUND_REVERSE = 900,                                               /* observed */
    T_SUPPLY_COLD = 200, T_SUPPLY_CUT = 5000, T_HOST = 1000, T_KEY = 800,       /* observed */
    T_ALIVE = 7000, CYCLE_LIMIT = 10,                                           /* observed */
    T_ACC_OFF = 30000, T_OFF_SOON = 1400, T_ASK_LIMIT = 120000, T_REMIND = 3000,                    /* observed */
    T_CONFIRM_LIMIT = 125000, T_SUSPEND = 5100, T_SUSPEND_OFF = 100,            /* observed */
    T_DEEP_OFF = 11920, T_FIRST = 85, T_OFF_NOTICE = 3090,                                          /* observed */
    T_DEEP = 117300, T_KEY_COLD = 250, T_KEY_WARM = 2250, T_KEY_LOW = 300,      /* observed */
    T_UNMUTE = 900, T_TEMP_MUTE = 2900, T_TEMP_SOUND = 2050, T_PANEL = 880, T_PANEL_AGAIN = 1230, T_PANEL_OFF = 1100, T_SHUTDOWN = 1000, T_BEEP = 60,              /* observed */
    T_RADIO = 112, T_RADIO_MUTE = 1910,                      /* observed */
    T_IDLE_FIRST = 1314, T_IDLE_NEXT = 1000, T_IDLE_HOLD = 2000, T_LOSS_SEEN = 900,          /* observed */
    T_RADIO_NEXT = 910, T_LOW_LEAST = 1110, T_BEEP_AGAIN = 100, T_GLITCH = 5,    /* observed */
    T_CRANK_HOLD = 300,
    T_BEAT = 500, T_COLOR = 100,                                                /* observed */
    T_STEER = 30, T_PRESS = 40, T_PANEL_KEY = 25, T_LOW = 500, T_OK = 1200,
    T_BUS_FLUSH = 6, T_SAVE = 4000, SAVE_RETRIES = 3,
    T_SAVE_RETRY = 15000, T_SAVE_RETRY_SLOW = 60000,
    T_LIGHT = 100, LIGHT_NIGHT = 116, LIGHT_DAY = 140, BUS_BATCH = 12, BUS_BACKLOG = 128, BUS_TX_LIMIT = 896, T_FRAME = 100
};

/* One reply field: where it is in Core, and how it goes out. A list of these is far smaller than code. */
enum { AS_8, AS_16, AS_32, AS_LOW16, AS_CAP16, AS_CAP8 };     /* The last three shorten: 32 to 16 bits, 32 to 16 and 16 to 8 with a limit. */
#define FIELD(kind,member) (uint16_t)((kind)<<13|offsetof(Core,member))
_Static_assert(sizeof(Core)<1u<<13,"FIELD has 13 bits for the place");
#define PACK(c,to,list) core_pack(c,to,list,sizeof(list)/sizeof *(list))
uint8_t *core_pack(const Core *c, uint8_t *to, const uint16_t *list, unsigned count);

/* The adapter options in force: none in a build without them, whatever is stored. */
static inline const CanConfig *can_cfg(const Core *c) {
    static const CanConfig none;
    return FEATURE_CAN ? &c->set.can_cfg : &none;
}
static inline uint32_t age(const Core *c, uint32_t since) { return c->now - since; }
static inline bool power_running(const Core *c) { return c->power >= PWR_RUN && c->power <= PWR_SETTLE; }

/* Reports to the host: 01 a b d, 01 00 b d and 01 00 00 d. */
void event(Core *c, uint8_t a, uint8_t b, uint8_t d);
void ev(Core *c, uint8_t b, uint8_t d);
void ev0(Core *c, uint8_t d);
void log_event(Core *c, uint8_t code, uint8_t arg);

/* Sound, panel and switched lines. The rules for them stay in core.c. */
enum { AMP_HOST = 0, AMP_ON = 1, AMP_POWER = 2 }; /* EVT_AMP argument: 1 for on, otherwise why it went off. */
void amp_drive(Core *c, bool on, uint8_t why);
void amp_off(Core *c);
uint32_t amp_hold(const Core *c, uint32_t least);
void antenna(Core *c, bool on);
void silence(Core *c, uint8_t why);
void lag(Core *c);
void unmute(Core *c);
bool settled(const Core *c);
void drop_user_mute(Core *c);
void panel_refresh(Core *c);
void off_report(Core *c);
void report_acc(Core *c);
void report_levels(Core *c);
void report_acc_off(Core *c);
void report_supply_off(Core *c);
void stock_indicator(Core *c);
void indicator_up(Core *c, uint8_t most);
void shutdown_panel(Core *c);
void shutdown_notice(Core *c);
uint16_t play_pause(Core *c);                    /* Returns how much longer the shutdown takes. */
void ask_reboot(Core *c);
void bus_rearm(Core *c);
#if OPENFYT_AMP_CYCLE_MAX > 0
void audio_amp_cycle_edge(Core *c);             /* Record an AMP ON rising edge. */
void audio_amp_cycle_gate(Core *c, bool wish);  /* Inhibit and back off when the window is full. */
#endif
#endif
