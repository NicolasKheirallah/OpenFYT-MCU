#ifndef OPENFYT_CORE_H
#define OPENFYT_CORE_H
#include <stdbool.h>
#include <stdint.h>

/* Head-unit controller logic without hardware access. The board calls core_byte for
 * host bytes, core_bus for vehicle-adapter bytes, and core_tick once per millisecond,
 * then applies core->out. See specifications/head-unit.md. */
enum { KEYS=18, CHANNELS=6, PANEL_ROWS=2, PANEL_KEYS=14, FRAME_MAX=300, TX_SIZE=1024, BUS_SIZE=512, EVENTS_MAX=16, SOURCE_NONE=0x0E };

/* OpenFYT extended policy (24 bytes; defaults keep 100% stock-identical behavior). */
typedef struct {
    uint8_t low_off, low_on;                    /* Supply ADC low/recover thresholds (0 = stock 64/70). */
    uint8_t crank_ds;                           /* Crank-dip ride-through in 0.1 s (0 = stock 0.5 s). */
    uint8_t acc_grace_s;                        /* ACC-off suspend grace in seconds (0 = stock 30 s). */
    uint8_t fan_on_c, fan_off_c;                /* Closed-loop SoC fan ON/OFF °C (0 = manual/stock). */
    uint8_t mute_lead_ds, unmute_lag_ds;        /* Pop-free mute lead / unmute lag in 0.1 s (0 = stock). */
    uint8_t night_floor;                        /* Min backlight % when headlights on (0 = stock). */
    uint8_t fade_ms_10;                         /* Backlight fade step in 10 ms units (0 = instant). */
    uint8_t key_tol;                            /* Steering ADC tolerance override (0 = stock 25). */
    uint8_t dblclick_ds;                        /* Steering double-click window in 0.1 s (0 = off). */
    uint8_t rgb[3];                             /* Custom button RGB (0xFF = stock cross-fade). */
    uint8_t rgb_night_pct;                      /* RGB dim % when headlights on (0 or 100 = no dim). */
    uint8_t flags;                              /* Bit 0: gamma, 1: crank mute, 2: hw recovery, 3: CAN checksum, 4: amp always on, 5: rev mute. */
    uint8_t amp_on_ds;                          /* Pop-free unmute delay after AMP ON in 0.1 s (0 = stock/off). */
    uint8_t amp_off_ds;                         /* Pop-free AMP OFF delay after mute in 0.1 s (0 = stock/off). */
    uint8_t temp_mute_ds;                       /* 01 AA 71 temp-mute duration in 0.1 s (0 = stock 2.9 s). */
    uint8_t beep_ms_10;                         /* Key-beep duration in 10 ms units (0 = stock 60 ms). */
    uint8_t reserved[3];
} Policy;
void policy_default(Policy *policy);

/* Bytes only, so the stored layout has no padding. */
typedef struct {
    uint8_t steering[KEYS][CHANNELS];           /* 0xFF: not learned. */
    uint8_t mode[KEYS];                         /* 0 press, 1 repeat, 2-6 long press. */
    uint8_t panel[PANEL_ROWS][PANEL_KEYS][2];   /* Level, key id. Id 0xFF: free. */
    uint8_t mask, bits[2], backlight, gain;
    uint8_t window[4], tuple[4], threshold[2], protocol[2], baud[3];
    uint8_t can_opt;
    uint8_t lines;                              /* LINE_ bits. */
    Policy policy;
} Settings;
/* The original's own bit numbers, so an import copies them. */
enum { LINE_AMP=1, LINE_ANTENNA=2, LINE_HANDBRAKE=0x10, LINES=LINE_AMP|LINE_ANTENNA|LINE_HANDBRAKE };
void settings_default(Settings *settings);
bool settings_valid(const Settings *settings);

typedef struct {
    bool acc, reverse, handbrake;               /* True when active. */
    uint8_t supply, light, panel[PANEL_ROWS], knob, steering[CHANNELS];
} Inputs;

typedef enum { PIN_LOW, PIN_HIGH, PIN_RELEASED } Pin;
typedef struct {
    Pin supply, host_power, power_key, camera, unmute, panel, acc_out, fan, gain0, gain1, antenna, amp;
    Pin mute;                                   /* High silences the sound. Released: still a debug pin. */
    bool beep, sleep, bootloader, save;
    uint8_t backlight;                          /* Percent. */
    uint8_t color[3];                           /* Button lights, 0 to 254. */
    uint32_t baud;
    uint32_t infrared;                          /* NEC word, first bit lowest. 0: none. */
} Outputs;

/* Filled in by the board and reported when the host asks for it. */
typedef struct {
    uint8_t reset_cause, storage;
    uint16_t boots, faults, stack_free, bus_errors;
    uint32_t fault_pc, fault_lr;
    uint16_t bus_ore, bus_fe, bus_ne, bus_ovf;
    bool bus_tx_on;                             /* PA14 carries USART2_TX. */
} Health;

typedef struct { uint16_t up_s; uint8_t code, arg; } EventLog;
enum {
    EVT_BOOT=1, EVT_ACC_ON=2, EVT_ACC_OFF=3, EVT_LOW_VOLT=4, EVT_SLEEP=5,
    EVT_WAKE=6, EVT_HOST_RESTART=7, EVT_FAN_ON=8, EVT_FAN_OFF=9, EVT_BOOTLOADER=10,
    EVT_BUS_ERR=11, EVT_CRANK_MUTE=12, EVT_AMP=13, EVT_MUTE=14
};
enum { POLICY_GAMMA=1, POLICY_CRANK_MUTE=2, POLICY_HW_RECOVERY=4, POLICY_BUS_CHECK=8, POLICY_AMP_ALWAYS_ON=16, POLICY_REV_MUTE=32 };

typedef enum {
    PWR_OFF, PWR_SUPPLY, PWR_HOST, PWR_RUN, PWR_ASK, PWR_CONFIRM, PWR_SETTLE, PWR_SUSPEND, PWR_SLEEP, PWR_DEEP, PWR_WAKE
} Power;

typedef struct { uint8_t raw, stable; uint16_t age; } Debounce;
typedef struct { uint8_t key; bool sent; uint16_t held; uint8_t repeats; } Press;

typedef struct {
    Settings set;
    Inputs in;
    Outputs out;
    Health health;
    Power power;
    uint32_t now, since, off_since, low_since, ok_since, alive_since, second_at;
    uint32_t reverse_at, reverse_since, dirty_at, mute_at, sound_at, amp_at, amp_on_at, amp_off_until, temp_mute_until, panel_at, beep_until, soft_at, reboot_at, learn_at, bus_at, heartbeat_at, color_at, panel_end;
    uint32_t off_limit, dropped, bad_frames;
    uint16_t wait, panel_wait;
    uint8_t cycles, seconds, reverse_left;
    bool panel_ending, resuming, acc, reverse, reverse_shown, reverse_due, low, started, alive, ready, soft, muted, user_muted, dirty, reboot, panel_on;
    bool beep_off, rtc_set, crank_mute_logged;
    bool call;
    uint8_t source, acc_pulse, mute_reason, rtc[6];
    bool panel_host, panel_keep, cam_host;      /* Asked for by the host. Kept until it takes that back. */
    bool camera, panel_low;
    bool silent, dipped, sound_due, host_silent, amp_due, amp_want, amp_explicit_off, handbrake;
    bool greeted;                               /* The host has been told that this controller started. */
    bool host_back, crank_held;                 /* host_back: spoke since the ignition returned, or it was away only briefly. */
    uint32_t ready_at, crank_at, radio_at, lost_at;
    bool learning, panel_learning;
    uint8_t panel_pending, panel_down;
    Debounce acc_filter, reverse_filter, brake_filter, steer_filter, panel_filter[PANEL_ROWS];
    Press press;
    uint8_t steering_seen, knob, baseline[CHANNELS], base_count;
    uint8_t heartbeat;                          /* Seconds in which the host must repeat it. 0xFF: off. */
    uint8_t color_step, color_phase;
    uint8_t rx[FRAME_MAX + 5];
    uint16_t rx_length;
    uint32_t rx_at;
    uint8_t tx[TX_SIZE];
    uint16_t tx_head, tx_tail;
    uint8_t bus_rx[100], bus_tx[BUS_SIZE];
    uint8_t bus_length, bus_frame;              /* Bytes held, and how many of them are complete frames. */
    uint16_t bus_head, bus_tail;
    uint16_t baud_mark;                         /* Bytes from here on wait for the new speed. */
    bool baud_hold;                             /* The board clears it once the speed has changed. */
    bool bus_resync;                            /* Dropping what follows a damaged frame. */
    bool bus_clear;                             /* The board zeroes its error counters and clears it. */
    uint8_t heard;                              /* HEARD_ bits of new frames. The board clears them. */
    uint8_t trial[4];                           /* Filled in by the board for the health report. */
    bool steady;                                /* Do not power-cycle a silent host. */
    /* OpenFYT extended runtime state (zero/inert under default policy). */
    uint8_t soc_temp, bl_shown, last_key;
    bool temp_seen, fan_auto, bus_fe_logged;
    uint32_t bus_last, bus_rx_bytes, bus_tx_bytes, bus_sent;
    uint16_t bus_rx_dropped, bus_tx_dropped, bus_bad;
    uint16_t bus_base[3];                       /* Overflow, overrun and framing counts already reported. */
    uint32_t temp_at, bl_at, last_key_at, chord_since;
    EventLog events[EVENTS_MAX];
    uint8_t event_head, event_count;
} Core;
enum { HEARD_UP=1, HEARD_INIT=2, HEARD_STATE=4, HEARD_SETTING=8, HEARD_OTHER=16 };

void core_init(Core *core, const Settings *settings, const char *version);
void core_byte(Core *core, uint8_t value);
void core_bus(Core *core, uint8_t value);
/* Forgets received bytes that are not queued for the host yet. */
void core_bus_reset(Core *core);
void core_tick(Core *core, const Inputs *in);
/* Sends a frame of the original's that a running host answers with HEARD_UP and HEARD_INIT. */
void core_prompt(Core *core);
/* Next byte to transmit, or -1. */
int core_host_tx(Core *core);
int core_bus_tx(Core *core);
/* True when every byte meant for the present speed has been taken. */
bool core_baud_due(const Core *core);
#endif
