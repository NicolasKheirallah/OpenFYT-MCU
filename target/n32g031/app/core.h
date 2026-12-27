#ifndef OPENFYT_CORE_H
#define OPENFYT_CORE_H
#include <stdbool.h>
#include <stdint.h>

/* Head-unit controller logic without hardware access. The board calls core_byte for
 * host bytes, core_bus for vehicle-adapter bytes, and core_tick once per millisecond,
 * then applies core->out. See specifications/head-unit.md. */
enum { KEYS=18, CHANNELS=6, PANEL_ROWS=2, PANEL_KEYS=14, MACROS=8, CAN_RULES=6, CAN_FILTERS=8, BAUD_QUEUE=4, FRAME_MAX=300, TX_SIZE=1024, BUS_SIZE=512, BUS_RX_SIZE=264, EVENTS_MAX=16, SOURCE_NONE=0x0E };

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
    uint8_t flags;                              /* Bit 0: gamma, 1: crank mute, 2: hw recovery, 3: CAN checksum, 4: amp always on, 5: rev mute, 6: delayed single click. */
    uint8_t amp_on_ds;                          /* Pop-free unmute delay after AMP ON in 0.1 s (0 = stock/off). */
    uint8_t amp_off_ds;                         /* Pop-free AMP OFF delay after mute in 0.1 s (0 = stock/off). */
    uint8_t temp_mute_ds;                       /* 01 AA 71 temp-mute duration in 0.1 s (0 = stock 2.9 s). */
    uint8_t beep_ms_10;                         /* Key-beep duration in 10 ms units (0 = stock 60 ms). */
    uint8_t bus_sum;                            /* CAN checksum rule: 0 sum-1, 1 not checked, 2 plain sum, 3 XOR, 4 ~sum. */
    uint8_t fan_failsafe_s;                     /* Fan on after this long without a temperature (0 = 60 s). */
    uint8_t overtemp_c;                         /* Report a SoC temperature from here up (0 = off). */
} Policy;
void policy_default(Policy *policy);

/* What a learned steering key does instead of being reported. Action 0: free slot. */
typedef struct { uint8_t key, trigger, action, arg; } Macro;
enum { TRIGGER_SHORT=1, TRIGGER_LONG=2, TRIGGER_DOUBLE=3 };
enum { MACRO_NONE, MACRO_MUTE, MACRO_FAN, MACRO_BACKLIGHT, MACRO_INFRARED, MACRO_IGNORE, MACRO_REMAP };

/* Sound options beyond the policy. All zero: as the original. Gains are stored plus one, 0: not used. */
enum { GAIN_SLOTS=7 };
typedef struct {
    uint8_t source_gain[GAIN_SLOTS][2];         /* Source as in 01 00 04, gain + 1. */
    uint8_t call_gain, reverse_gain;            /* Gain + 1 during a call, and in reverse. */
    uint8_t gain_mute_10ms;                     /* PB6 mutes this long before and after a gain change. */
    uint8_t source_mute_10ms;                   /* PB6 mutes this long when the source changes. */
    uint8_t amp_rest_ds;                        /* The amplifier stays off at least this long (0.1 s). */
    uint8_t amp_start_ds;                       /* Wait after the state request, host just powered (0 = 6.5 s). */
    uint8_t amp_warm_ds;                        /* The same when the host kept its power (0 = amp_start_ds). */
    uint8_t reverse_lag_ds;                     /* The mute in reverse lasts this much longer (0.1 s). */
    uint8_t flags;                              /* AUDIO_ bits. */
    uint8_t spare;                              /* 0. */
} AudioOptions;
/* AUDIO_BEEP_IS_OFF is the remembered state, the others are options. */
enum { AUDIO_KEEP_BEEP=1, AUDIO_BEEP_LONG=2, AUDIO_BEEP_WARN=4, AUDIO_BEEP_IS_OFF=8 };

/* CAN-box framing profiles (0 = auto/stock-compatible). */
enum {
    CAN_PROF_AUTO=0, CAN_PROF_2E=1, CAN_PROF_5AA5=2, CAN_PROF_AA55_LT=3, CAN_PROF_AA55_TL=4,
    CAN_PROF_55AA_LT=5, CAN_PROF_55AA_TL=6, CAN_PROF_FD=7, CAN_PROF_RAW=8, CAN_PROF_SLCAN=9,
    CAN_PROF_A55A=10, CAN_PROF_STX_ETX=11, CAN_PROF_BIN_CAN=12, CAN_PROF_MAX=12
};
enum { CAN_UART_8N1=0, CAN_UART_8E1=1, CAN_UART_8O1=2, CAN_UART_8N2=3 };
enum {
    CAN_FLAG_PA14_LOW_SLEEP=1, CAN_FLAG_AUTO_BAUD=2, CAN_FLAG_LIVENESS_REINIT=4,
    CAN_FLAG_PDC_BEEP=8, CAN_FLAG_WAKE_EXTI=16, CAN_FLAG_STUCK_KEY=32, CAN_FLAGS_ALL=63
};
enum { CAN_SIG_NONE=0, CAN_SIG_REVERSE=1, CAN_SIG_ILLUM=2, CAN_SIG_HANDBRAKE=3, CAN_SIG_DOOR_DRIVER=4, CAN_SIG_SWC=5, CAN_SIG_PDC=6 };
enum { CAN_FILT_NONE=0, CAN_FILT_PRIORITY=1, CAN_FILT_DEDUP=2, CAN_FILT_DROP=3 };
enum { VEH_NIGHT=1, VEH_REVERSE=2, VEH_HANDBRAKE=4, VEH_DOOR_DRIVER=8, VEH_MOVING=16, VEH_ACC=32 };

/* CAN-to-MCU signal extraction / SWC macro rule (8 bytes). target==0: free slot. */
typedef struct { uint8_t profile, type, offset, mask, match, target, arg, flags; } CanRule;
/* Per-type CAN RX traffic shaping slot (4 bytes). action==0: free slot. */
typedef struct { uint8_t type, action, interval, reserved; } CanFilter;
/* Persistent CAN-box extended configuration (88 bytes; all-zero = stock defaults). */
typedef struct {
    uint8_t profile;                            /* CAN_PROF_* (0 = auto/stock). */
    uint8_t uart_mode;                          /* CAN_UART_* (0 = 8N1). */
    uint8_t auto_ack_ms;                        /* 0=off, 1=immediate+dedup, 2..200=fallback ms. */
    uint8_t flags;                              /* CAN_FLAG_* bits. */
    uint8_t silent_s;                           /* Liveness watchdog timeout in seconds (0 = off). */
    uint8_t stuck_key_ds;                       /* Stuck CAN SWC guard in 0.1 s (0 = 5.0 s if enabled). */
    uint8_t reserved[2];
    CanRule rules[CAN_RULES];                   /* 48 B */
    CanFilter filters[CAN_FILTERS];             /* 32 B */
} CanConfig;
void can_config_default(CanConfig *cfg);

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
    Macro macros[MACROS];                       /* Offset 228. What is all zero at the end is not stored. */
    CanConfig can_cfg;                          /* Offset 260, 88 bytes. */
    AudioOptions audio;                         /* Offset 348, 24 bytes. */
} Settings;
/* The original's own bit numbers, so an import copies them. */
enum { LINE_AMP=1, LINE_ANTENNA=2, LINE_HANDBRAKE=0x10, LINES=LINE_AMP|LINE_ANTENNA|LINE_HANDBRAKE };
/* The steering option of 01 10 50/51, kept with the lines. The original stores it on its own. */
enum { LINE_STEER_OPT=0x40 };
void settings_default(Settings *settings);
bool settings_valid(const Settings *settings);

typedef struct {
    bool acc, reverse, handbrake;               /* True when active. */
    bool bus_wake;                              /* True when PA15 EXTI15 detected a CAN wake burst. */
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
    uint8_t bus_uart_mode;                      /* CAN_UART_* applied by board.c. */
    bool bus_pa14_low_sleep;                    /* Drive PA14 low in PWR_DEEP instead of Hi-Z. */
    bool bus_wake_exti;                         /* Enable PA15 EXTI15 wake in sleep. */
    uint32_t infrared;                          /* NEC word, first bit lowest. 0: none. */
} Outputs;

/* Filled in by the board and reported when the host asks for it. */
typedef struct {
    uint8_t reset_cause, storage;
    uint16_t boots, faults, stack_free, bus_errors;
    uint32_t fault_pc, fault_lr;
    uint16_t bus_ore, bus_fe, bus_ne, bus_ovf;
    uint16_t bus_dma_hwm;                       /* Peak unread bytes in DMA CH4 RX ring. */
    uint32_t bus_hw_baud;                       /* Actual hardware USART2 baud rate. */
    bool bus_tx_on;                             /* PA14 carries USART2_TX. */
    uint8_t reset_flags, fault_ipsr;            /* Raw RCC flags; exception number of the last fault. */
    uint32_t fault_sp, image_id;
    uint16_t uart_ore, uart_fe, uart_ovf;       /* Host link receive errors. */
} Health;

typedef struct { uint32_t up_s; uint8_t code, arg; } EventLog;
enum {
    EVT_BOOT=1, EVT_ACC_ON=2, EVT_ACC_OFF=3, EVT_LOW_VOLT=4, EVT_SLEEP=5,
    EVT_WAKE=6, EVT_HOST_RESTART=7, EVT_FAN_ON=8, EVT_FAN_OFF=9, EVT_BOOTLOADER=10,
    EVT_BUS_ERR=11, EVT_CRANK_MUTE=12, EVT_AMP=13, EVT_MUTE=14, EVT_OVERTEMP=15,
    EVT_BUS_LOST=16, EVT_BUS_BAUD=17
};
enum { POLICY_GAMMA=1, POLICY_CRANK_MUTE=2, POLICY_HW_RECOVERY=4, POLICY_BUS_CHECK=8, POLICY_AMP_ALWAYS_ON=16, POLICY_REV_MUTE=32, POLICY_DBL_DELAY=64 };

typedef enum {
    PWR_OFF, PWR_SUPPLY, PWR_HOST, PWR_RUN, PWR_ASK, PWR_CONFIRM, PWR_SETTLE, PWR_SUSPEND, PWR_SLEEP, PWR_DEEP, PWR_WAKE
} Power;

typedef struct { uint8_t raw, stable; uint16_t age; } Debounce;
typedef struct { uint8_t key; bool sent; uint16_t held; uint8_t repeats; } Press;

/* What the sound lines did, by the millisecond. Signals are the TRACE_ numbers. */
enum { TRACE_MAX=40 };
enum {
    TRACE_POWER, TRACE_ACC, TRACE_LOW, TRACE_CRANK, TRACE_REVERSE, TRACE_READY, TRACE_SOURCE, TRACE_CALL,
    TRACE_USER_MUTE, TRACE_CAUSES, TRACE_MORE, TRACE_PB6, TRACE_PA13, TRACE_PA13_CAUSE, TRACE_AMP_STATE,
    TRACE_PB13, TRACE_GAIN, TRACE_BUZZER, TRACE_SIGNALS,
    TRACE_AMP_REQUEST=32, TRACE_AMP_BLOCKED=33  /* Commands, not levels. */
};
typedef struct { uint32_t at; uint8_t signal, value; } TraceEntry;
typedef struct {
    TraceEntry trace[TRACE_MAX];
    uint16_t traced;                            /* Entries written so far. See audio_note. */
    uint8_t level[TRACE_SIGNALS];
    bool primed;
    uint16_t amp_starts, amp_stops, amp_blocked, crank_mutes, gain_changes;
    uint32_t amp_ms, muted_at, longest_mute;    /* Muted while the unit was up. */
    bool muted_up;
    uint8_t supply_min, supply_amp;             /* Lowest since the ignition came on; within 2 s of the last amplifier start. */
} AudioLog;
/* Why PA13 is silent. */
enum { QUIET_NONE, QUIET_DEBUG, QUIET_POWER, QUIET_HOST, QUIET_START, QUIET_TEMP, QUIET_SOURCE, QUIET_PULSE, QUIET_REVERSE, QUIET_DIP };
enum { AMP_IS_OFF, AMP_PENDING, AMP_WARMING, AMP_IS_ON, AMP_STOPPING, AMP_INHIBITED };
/* Mutes that have no bit of their own in mute_reason, where they count as the unmute lag or reverse. */
enum { MORE_GAIN=1, MORE_SOURCE=2, MORE_REVERSE_LAG=4, MORE_BUZZER=8 };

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
    uint32_t idle_at;                           /* Next idle-source notice. 0: none. */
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
    uint8_t bus_rx[BUS_RX_SIZE], bus_tx[BUS_SIZE];
    uint16_t bus_length, bus_frame;             /* Bytes held, and how many of them are complete frames. */
    uint16_t bus_head, bus_tail;
    uint16_t baud_mark[BAUD_QUEUE];             /* Queued byte positions where speed changes take effect. */
    uint32_t baud_next[BAUD_QUEUE];             /* Target baud for each queued mark. */
    uint8_t baud_q_head, baud_q_tail;           /* FIFO of pending 0x67 baud changes. */
    bool baud_hold;                             /* True while a baud change is pending. */
    bool bus_resync;                            /* Dropping what follows a damaged frame. */
    bool bus_clear;                             /* The board zeroes its error counters and clears it. */
    uint8_t heard;                              /* HEARD_ bits of new frames. The board clears them. */
    uint8_t trial[4];                           /* Filled in by the board for the health report. */
    bool steady;                                /* Do not power-cycle a silent host. */
    /* OpenFYT extended runtime state (zero/inert under default policy). */
    uint8_t soc_temp, bl_shown, last_key;
    bool temp_seen, fan_auto, bus_fe_logged;
    uint32_t bus_last, bus_last_valid, bus_rx_bytes, bus_tx_bytes, bus_sent;
    uint32_t bus_rx_frames, bus_valid_frames, bus_tx_frames;
    uint16_t bus_rx_dropped, bus_rx_dropped_bytes, bus_tx_dropped, bus_tx_swd_dropped, bus_bad;
    uint16_t bus_auto_acks, bus_dedup_dropped, bus_filtered_dropped, bus_tx_hwm;
    uint16_t bus_base[4];                       /* Overflow, overrun, framing and noise counts already reported. */
    /* CAN-box auto-detection, auto-ACK, dedup, tap, vehicle state, and liveness. */
    uint8_t bus_det_profile, bus_tap_mask, bus_last_len, bus_last_frame[8];
    bool bus_baud_mismatch, bus_lost, bus_ever_rx, bus_ack_due, bus_probe_queried, bus_has_filters, bus_has_rules;
    uint8_t bus_ack_dedup_cnt;
    uint32_t bus_ack_at, bus_ack_dedup_until, bus_reinit_at;
    uint8_t bus_probe_state, bus_probe_idx;     /* 0=idle, 1=probing, 2=locked, 3=failed */
    uint32_t bus_probe_at, bus_probe_baud, bus_probe_saved_baud;
    uint16_t bus_probe_fe0;
    uint32_t bus_probe_valid0;
    bool bus_lb_active;                         /* F5 09 hardware loopback self-test active. */
    uint8_t bus_lb_pos;
    uint32_t bus_lb_at;
    uint16_t dedup_crc[CAN_FILTERS];
    uint8_t dedup_len[CAN_FILTERS];
    uint32_t dedup_at[CAN_FILTERS];
    /* Host-reported (F1 06) and MCU-extracted CAN vehicle state. */
    uint8_t veh_host_flags, veh_speed_kmh, veh_illum_pct;
    uint32_t veh_host_at;
    bool veh_host_valid, can_reverse, can_night, can_handbrake, can_handbrake_valid, can_door_driver, can_door_prev, can_swc_latched;
    uint8_t can_swc_key, can_pdc_level;
    uint32_t can_swc_at, can_pdc_at, can_rev_at, can_hb_at, can_sig_at;
    uint32_t temp_at, bl_at, last_key_at, chord_since;
    uint32_t low_at, saved_at;                  /* When the supply was declared low; last flash save. */
    uint16_t rtc_ms;
    Debounce light_filter;                      /* Stable 1: the headlight line says night. */
    bool booted, saved, click_pending, overtemp;
    bool started_long;                          /* Past the start-up window of the recovery chord. */
    bool amp_off_host;                          /* amp_off_until was set while the host was still up. */
    uint32_t temp_sound_at;                     /* When the second mute of 01 AA 71 ends. 0: none. */
    bool lagging;                               /* mute_at started an unmute lag that still runs. */
    uint8_t save_failures;
    uint16_t saves;                             /* Successful flash saves since boot (wear telemetry). */
    bool confirm_armed, confirm_request;        /* F4 04 two-step bench confirm. The board clears confirm_request. */
    uint32_t confirm_id, confirm_arm_at;
    uint8_t quiet_why, gain_now, mute_more, beep_more;
    bool mute_kept;                             /* The user's mute, lifted for reverse, returns after it. */
    bool warm;                                  /* The host kept its power since the amplifier was last on. */
    uint32_t gain_from, gain_until, source_until, reverse_until, amp_off_at, beep_next, beep_from; /* 0: not running. */
    AudioLog audio;
    uint32_t ir_q[4];                           /* Pending NEC infrared words so back-to-back commands do not overwrite. */
    uint8_t ir_head, ir_tail;
    EventLog events[EVENTS_MAX];
    uint8_t event_head, event_count;
} Core;
enum { HEARD_UP=1, HEARD_INIT=2, HEARD_STATE=4, HEARD_SETTING=8, HEARD_OTHER=16 };

void core_init(Core *core, const Settings *settings, const char *version);
void core_byte(Core *core, uint8_t value);
void core_bus(Core *core, uint8_t value);
/* Forgets received bytes that are not queued for the host yet. */
void core_bus_reset(Core *core);
/* Forgets a partly received host frame, after bytes were lost. */
void core_host_reset(Core *core);
/* The result of the flash write that out.save asked for. A failed one is tried again. */
void core_saved(Core *core, bool ok);
/* The answer to F4 04. */
void core_confirmed(Core *core, bool ok);
void core_tick(Core *core, const Inputs *in);
/* Sends a frame of the original's that a running host answers with HEARD_UP and HEARD_INIT. */
void core_prompt(Core *core);
/* Next byte to transmit, or -1. */
int core_host_tx(Core *core);
int core_bus_tx(Core *core);
/* Advance past the front pending 0x67 baud change once hardware has switched. */
void core_baud_applied(Core *core);
/* True when every byte meant for the present speed has been taken. */
bool core_baud_due(const Core *core);
/* Notify core that an early TX byte was discarded because PA14 is still SWCLK. */
void core_bus_swd_dropped(Core *core);
/* Flush complete buffered CAN frames (e.g. before baud switch) without discarding them. */
void core_bus_flush(Core *core);
#endif
