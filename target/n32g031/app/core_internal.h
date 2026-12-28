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
/* Milliseconds. Values marked (observed) were measured by running the original
 * firmware as a black box in the machine model. */
enum {
    T_ACC = 20, T_ACC_LOST = 500, T_REVERSE = 5,
    T_REVERSE_SHOWN = 2500, T_BRAKE = 50, T_MUTE_PIN = 10055,
    T_SOUND = 3000, T_AMP_FREE = 4500, T_AMP_OFF = 90, T_SOUND_BACK = 3900, T_SOUND_REVERSE = 900,                                               /* observed */
    T_SUPPLY_COLD = 200, T_SUPPLY_CUT = 5000, T_HOST = 1000, T_KEY = 800,       /* observed */
    T_ALIVE = 7100, CYCLE_LIMIT = 10,                                           /* observed */
    T_ACC_OFF = 30000, T_OFF_SOON = 1400, T_ASK_LIMIT = 120000, T_REMIND = 3000,                    /* observed */
    T_CONFIRM_LIMIT = 125000, T_SUSPEND = 5100, T_SUSPEND_OFF = 100,            /* observed */
    T_DEEP_OFF = 11850, T_FIRST = 85, T_OFF_NOTICE = 3090,                                          /* observed */
    T_DEEP = 120000, T_KEY_COLD = 250, T_KEY_WARM = 2250, T_KEY_LOW = 300,      /* observed */
    T_UNMUTE = 900, T_TEMP_MUTE = 2900, T_TEMP_SOUND = 2050, T_PANEL = 880, T_PANEL_AGAIN = 1230, T_PANEL_OFF = 1100, T_SHUTDOWN = 1000, T_BEEP = 60,              /* observed */
    T_RADIO = 112, T_RADIO_MUTE = 1910,                      /* observed */
    T_IDLE_FIRST = 1314, T_IDLE_NEXT = 1000, T_IDLE_HOLD = 2000, T_LOSS_SEEN = 900,          /* observed */
    T_RADIO_NEXT = 910, T_LOW_LEAST = 1110, T_BEEP_AGAIN = 100, T_GLITCH = 5,    /* observed */
    T_CRANK_HOLD = 300,
    T_BEAT = 500, T_COLOR = 100,                                                /* observed */
    T_STEER = 30, T_PRESS = 40, T_PANEL_KEY = 25, T_LOW = 500, T_OK = 1200,
    T_SAVE = 2000, T_BUS_FLUSH = 6, T_SAVE_GAP = 10000, SAVE_RETRIES = 3, T_LIGHT = 100, LIGHT_NIGHT = 116, LIGHT_DAY = 140, BUS_BATCH = 21, BUS_BACKLOG = 128, BUS_TX_LIMIT = 896, T_FRAME = 100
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
uint16_t play_pause(Core *c);                    /* Returns how much longer the shutdown takes. */
void ask_reboot(Core *c);
void bus_rearm(Core *c);
#endif
