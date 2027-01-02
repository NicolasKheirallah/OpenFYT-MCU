#ifndef OPENFYT_CORE_H
#define OPENFYT_CORE_H
#include "parts.h"
#include <stdbool.h>
#include <stdint.h>

/* Mirrored defaults for the opt-in macros documented in core_internal.h, so the
 * AudioLog layout below sees them before core_internal.h is included. */
#ifndef OPENFYT_AMP_CYCLE_MAX
#define OPENFYT_AMP_CYCLE_MAX 0
#endif
#ifndef OPENFYT_AMP_CYCLE_WINDOW_MS
#define OPENFYT_AMP_CYCLE_WINDOW_MS 60000u
#endif
#ifndef OPENFYT_AMP_CYCLE_BACKOFF_MS
#define OPENFYT_AMP_CYCLE_BACKOFF_MS 30000u
#endif
#ifndef OPENFYT_DSP_GATE
#define OPENFYT_DSP_GATE 0
#endif
#ifndef OPENFYT_DSP_ROUTE_GRACE_MS
#define OPENFYT_DSP_ROUTE_GRACE_MS 1500u
#endif

/* Head-unit controller logic without hardware access. The board calls core_byte for
 * host bytes, core_bus for vehicle-adapter bytes, and core_tick once per millisecond,
 * then applies core->out. See specifications/head-unit.md. */
enum { KEYS=18, CHANNELS=6, PANEL_ROWS=2, PANEL_KEYS=14, MACROS=8, CAN_RULES=6, CAN_FILTERS=8, BAUD_QUEUE=4, FRAME_MAX=300, TX_SIZE=1024, BUS_SIZE=512, BUS_RX_SIZE=264, EVENTS_MAX=24, SOURCE_NONE=0x0E };
/* Supply converter levels: the original's thresholds, and the highest that a setting may reach.
 * A healthy battery (12 V reads about 136) must always count as recovered. */
enum { SUPPLY_LOW=64, SUPPLY_OK=70, SUPPLY_LOW_MAX=105, SUPPLY_OK_MAX=115 };
/* The L6315 original also stops at a high supply: from 168, until 162 or less. The L7870 one has no such limit. */
enum { SUPPLY_HIGH=168, SUPPLY_HIGH_OK=162 };

/* OpenFYT extended policy (24 bytes; defaults keep 100% stock-identical behavior). */
typedef struct {
    uint8_t low_off, low_on;                    /* Supply ADC low/recover thresholds (0 = stock 64/70). */
    uint8_t crank_ds;                           /* Crank-dip ride-through in 0.1 s (0 = stock 0.5 s). */
    uint8_t acc_grace_s;                        /* ACC-off suspend grace in seconds (0 = stock 30 s). */
    uint8_t fan_on_c, fan_off_c;                /* Closed-loop SoC fan ON/OFF °C (0 = manual/stock). */
    uint8_t mute_lead_ds, unmute_lag_ds;        /* Pop-free mute lead / unmute lag in 0.1 s (0 = stock). */
    uint8_t night_floor, fade_ms_10;            /* Stored, no effect: they moved the panel's VCOM voltage. */
    uint8_t key_tol;                            /* Steering ADC tolerance override (0 = stock 25). */
    uint8_t dblclick_ds;                        /* Steering double-click window in 0.1 s (0 = off). */
    uint8_t rgb[3];                             /* Custom button RGB (0xFF = stock cross-fade). */
    uint8_t rgb_night_pct;                      /* RGB dim % when headlights on (0 or 100 = no dim). */
    uint8_t flags;                              /* Bit 0: no effect, 1: crank mute, 2: hw recovery, 3: CAN checksum, 4: amp always on, 5: rev mute, 6: delayed single click. */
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
enum { MACRO_NONE, MACRO_MUTE, MACRO_FAN, MACRO_VCOM, MACRO_INFRARED, MACRO_IGNORE, MACRO_REMAP };

/* Sound options beyond the policy. All zero: as the original. */
enum { GAIN_SLOTS=7 };
typedef struct {
    uint8_t source_gain[GAIN_SLOTS][2];         /* This and the next three: stored, no effect. They switched */
    uint8_t call_gain, reverse_gain;            /* PF0 and PF1, the panel's AVDD supply. */
    uint8_t gain_mute_10ms;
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
enum { CAN_SIG_NONE=0, CAN_SIG_REVERSE=1, CAN_SIG_ILLUM=2, CAN_SIG_HANDBRAKE=3, CAN_SIG_DOOR_DRIVER=4, CAN_SIG_SWC=5, CAN_SIG_PDC=6, CAN_SIG_NIGHT_PANEL=7 };
enum { CAN_FILT_NONE=0, CAN_FILT_PRIORITY=1, CAN_FILT_DEDUP=2, CAN_FILT_DROP=3 };
enum { VEH_NIGHT=1, VEH_REVERSE=2, VEH_HANDBRAKE=4, VEH_DOOR_DRIVER=8, VEH_MOVING=16 };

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

/* Versioned Intelligent Power Management policy (36 bytes; all-zero = STOCK, 100% stock-identical). */
typedef struct {
    uint8_t version, profile, flags, sleep_mode;
    uint8_t rap_s_lo, rap_s_hi, rap_door_grace_ds, suspend_timeout_s;
    uint8_t fast_sleep_m_lo, fast_sleep_m_hi, max_park_h, sleep_adc_s;
    uint8_t crank_max_ds, crank_recover_ds, crank_max_retries;
    uint8_t wake_limit_cnt, wake_window_m, wake_cooldown_s;
    uint8_t adc_filter_shift, low_debounce_ds, low_hyst_adc, low_sleep_adc;
    uint8_t low_shut_mv_lo, low_shut_mv_hi, low_rec_mv_lo, low_rec_mv_hi;
    uint8_t cal_scale_lo, cal_scale_hi, cal_off_lo, cal_off_hi, cal_flags;
    uint8_t seq_panel_ds, seq_ant_ds, seq_fan_off_s;    /* Reserved, 0. Nothing ever used them. */
    uint8_t reserved[2];
} PowerPolicy;
_Static_assert(sizeof(PowerPolicy)==36,"stored layout and F6 01/03");

/* Bytes only, so the stored layout has no padding. */
typedef struct {
    uint8_t steering[KEYS][CHANNELS];           /* 0xFF: not learned. */
    uint8_t mode[KEYS];                         /* 0 press, 1 repeat, 2-6 long press; stock stores any byte. */
    uint8_t panel[PANEL_ROWS][PANEL_KEYS][2];   /* Level, key id. Id 0xFF: free. */
    uint8_t mask, bits[2], vcom, avdd;           /* Panel supplies: VCOM percent (0B 03), AVDD step (0B 05). */
    uint8_t window[4], tuple[4], threshold[2], protocol[2], baud[3];
    uint8_t can_opt;
    uint8_t lines;                              /* LINE_ bits. */
    Policy policy;
    Macro macros[MACROS];                       /* Offset 228. What is all zero at the end is not stored. */
    CanConfig can_cfg;                          /* Offset 260, 88 bytes. */
    AudioOptions audio;                         /* Offset 348, 24 bytes. */
    PowerPolicy power_cfg;                      /* Offset 372, 36 bytes. */
    uint8_t preset[4];                          /* Offset 408. Which built-in settings were applied, see preset.h. */
#if PLATFORM_L6315
    /* Preserve offsets in pre-existing OpenFYT records. */
    uint8_t extra_steering[6][CHANNELS];
#endif
} Settings;
enum { WHEEL_KEYS=PLATFORM_L6315 ? 24 : KEYS };
#if PLATFORM_L6315
uint8_t *wheel_slot(Settings *s, unsigned k);
#else
static inline uint8_t *wheel_slot(Settings *s, unsigned k) { return s->steering[k]; }
#endif
/* The original's own bit numbers, so an import copies them. Key 0 bits 2/3/5 are
 * kept in the same positions (bit 2 is inverted: 1 means beep off in OpenFYT). */
enum { LINE_AMP=1, LINE_ANTENNA=2, LINE_BEEP_OFF=4, LINE_TOGGLE=8, LINE_HANDBRAKE=0x10, LINE_PANEL=0x20,
       LINES=LINE_AMP|LINE_ANTENNA|LINE_BEEP_OFF|LINE_TOGGLE|LINE_HANDBRAKE|LINE_PANEL };
/* The steering option of 01 10 50/51, kept with the lines. The original stores it on its own. */
enum { LINE_STEER_OPT=0x40 };
void settings_default(Settings *settings);
/* The limits that must agree with the policy. The calibration stays. */
void power_limits_default(PowerPolicy *policy);
bool settings_valid(const Settings *settings);

typedef struct {
    bool acc, reverse, handbrake;               /* True when active. */
    bool illumination;
    uint8_t indicators;                          /* PF6 and PF7 active bits. */
    bool host_wake;                             /* Seven low-going PA10 edges during suspend. */
    bool bus_wake;                              /* True when PA15 EXTI15 detected a CAN wake burst. */
    bool supply_sampled;                        /* True on ticks when board sampled supply during sleep. */
    bool supply_failed;                         /* True when a sleep ADC conversion timed out. */
    uint8_t supply, light, panel[PANEL_ROWS], knob, steering[CHANNELS];
    bool host_armed;                            /* PA3 qualified the PA10 sleep monitor. */
} Inputs;

typedef enum { PIN_LOW, PIN_HIGH, PIN_RELEASED } Pin;
typedef struct {
    Pin supply, host_power, power_key, camera, unmute, panel, acc_out, fan, avdd0, avdd1, antenna, amp;
    Pin mute;                                   /* High silences the sound. Released: still a debug pin. */
    bool beep, sleep, bootloader, save;
    uint8_t vcom;                               /* Percent. */
    uint8_t color[3];                           /* Button lights, 0 to 254. */
    uint32_t baud;
    uint8_t bus_uart_mode;                      /* CAN_UART_* applied by board.c. */
    bool bus_pa14_low_sleep;                    /* Drive PA14 low in PWR_DEEP instead of Hi-Z. */
    bool bus_wake_exti;                         /* Enable PA15 EXTI15 wake in sleep. */
    uint8_t sleep_adc_s;                        /* Periodic PA1 supply sample interval in PWR_SLEEP (0 = off). */
    /* Low byte 04 tags fixed FF00 requests for acknowledgement after TIM6
     * completes. The board restores 00 before shifting out the NEC word. */
    uint32_t infrared;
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

typedef struct { uint32_t up_s; uint8_t code, arg, state, adc; } EventLog;   /* IPM_ state and supply at the time. */
enum {
    EVT_BOOT=1, EVT_ACC_ON=2, EVT_ACC_OFF=3, EVT_LOW_VOLT=4, EVT_SLEEP=5,
    EVT_WAKE=6, EVT_HOST_RESTART=7, EVT_FAN_ON=8, EVT_FAN_OFF=9, EVT_BOOTLOADER=10,
    EVT_BUS_ERR=11, EVT_CRANK_MUTE=12, EVT_AMP=13, EVT_MUTE=14, EVT_OVERTEMP=15,
    EVT_BUS_LOST=16, EVT_BUS_BAUD=17, EVT_BUS_DROP=18, EVT_BUS_BAD=19, EVT_DEEP=20, EVT_WAKE_REFUSED=21,
    EVT_CLOCK_GAP=22
};
enum { POLICY_GAMMA=1, POLICY_CRANK_MUTE=2, POLICY_HW_RECOVERY=4, POLICY_BUS_CHECK=8, POLICY_AMP_ALWAYS_ON=16,
       POLICY_REV_MUTE=32, POLICY_DBL_DELAY=64, POLICY_HOST_PROMPT=128 };

typedef enum {
    PWR_OFF, PWR_SUPPLY, PWR_HOST, PWR_RUN, PWR_ASK, PWR_CONFIRM, PWR_SETTLE, PWR_SUSPEND, PWR_SLEEP, PWR_DEEP, PWR_WAKE
} Power;
/* Derived host lifecycle. c->ready is a read-only mirror of HOST_READY. */
enum { HOST_OFF=0, HOST_BOOTING=1, HOST_PARKED_PA10=2, HOST_READY=3, HOST_SUSPENDING=4 };

typedef struct { uint8_t raw, stable; uint16_t age; } Debounce;
typedef struct { uint8_t key; bool sent; uint16_t held; uint8_t repeats; } Press;
typedef struct {
    uint8_t report_timer, phase, t_low[2], t_hi[2], act[3], rep[3], hz_age;
} Indicator;

/* What the sound lines did, by the millisecond. Signals are the TRACE_ numbers. */
enum { TRACE_MAX=40 };
enum {
    TRACE_POWER, TRACE_ACC, TRACE_LOW, TRACE_CRANK, TRACE_REVERSE, TRACE_READY, TRACE_SOURCE, TRACE_CALL,
    TRACE_USER_MUTE, TRACE_CAUSES, TRACE_MORE, TRACE_PB6, TRACE_PA13, TRACE_PA13_CAUSE, TRACE_AMP_STATE,
    TRACE_PB13, TRACE_GAIN, TRACE_BUZZER, TRACE_SIGNALS,
    TRACE_AMP_REQUEST=32, TRACE_AMP_BLOCKED=33  /* Commands, not levels. */
};
typedef struct {
    uint32_t trace_at[TRACE_MAX];
    uint32_t amp_ms, muted_at, longest_mute;    /* Muted while the unit was up. */
    uint16_t traced;                            /* Entries written so far. See audio_note. */
    uint16_t amp_starts, amp_stops, amp_blocked, crank_mutes, gain_changes;
    uint8_t trace_sig[TRACE_MAX], trace_val[TRACE_MAX];
    uint8_t level[TRACE_SIGNALS];
    uint8_t supply_min, supply_amp;             /* Lowest since the ignition came on; within 2 s of the last amplifier start. */
    uint8_t wpos;                               /* Next ring write slot in 0..TRACE_MAX-1 (avoids % division). */
    bool primed, muted_up;
    /* Opt-in amplifier cycling protection (0 B when OPENFYT_AMP_CYCLE_MAX == 0). */
#if OPENFYT_AMP_CYCLE_MAX > 0
    uint32_t cycle_at[4];                       /* Recent AMP ON rising edges, ring. */
    uint8_t cycle_count;                        /* Filled slots in cycle_at. */
    bool cycle_hold;                            /* Backoff extension is active. */
#endif
} AudioLog;
/* Why PA13 is silent. */
enum { QUIET_NONE, QUIET_DEBUG, QUIET_POWER, QUIET_HOST, QUIET_START, QUIET_TEMP, QUIET_SOURCE, QUIET_PULSE, QUIET_REVERSE, QUIET_DIP };
enum { AMP_IS_OFF, AMP_PENDING, AMP_WARMING, AMP_IS_ON, AMP_STOPPING, AMP_INHIBITED };
/* Mutes that have no bit of their own in mute_reason, where they count as the unmute lag or reverse. */
enum { MORE_DSP=1, MORE_SOURCE=2, MORE_REVERSE_LAG=4, MORE_BUZZER=8 };

enum { IPM_STATES=11 };
/* What the settings amount to. power_refresh works it out when they change. */
typedef struct {
    uint32_t low_ms, ok_ms;                     /* How long the supply must be low, or good again. */
    uint32_t rap_ms, door_ms;                   /* On after the ignition; after the driver's door. */
    uint32_t suspend_ms;                        /* For the whole suspend exchange. 0: the original's two limits. */
    uint8_t low_off, low_on;                    /* Converter readings: low at or below, good at or above. */
    uint8_t sleep_low, sample_s;                /* The same asleep, and how often to look. 0: never. */
    bool rap_on;                                /* Panel and sound stay on after the ignition. */
} PowerLimits;
typedef struct {
    /* Hot scalars first for Cortex-M0 Thumb-1 immediate offsets. */
    PowerLimits lim;
    uint8_t logical, prev_logical, last_wake_reason, last_shutdown_reason;
    uint8_t shut_reason;                        /* Why the run in progress will end. */
    uint8_t sleep_end;                          /* Why the sleep in progress will end. */
    uint8_t adc_filt, adc_min, adc_max, crank_min_adc, trend_ref, adc_zero_streak;
    uint8_t crank_win_cnt, wake_win_cnt, park_wakes, wake_locks, host_wakes;
    uint8_t sleep_bad, ready_prompts;           /* Low or failed samples in a row, asleep; bounded host prompts. */
    bool off_noticed, low_noticed, wake_key_low, wake_host_on;  /* Fired guards for one-shot timers. */
    bool host_grace;                            /* 01 7F host deadline: policy edits must not reset it. */
    int8_t trend;
    bool adc_primed, adc_fault, crank_active, low_batt_latched, cal_armed;
    bool rap_closing;                           /* Retained power has ended: muted, waiting for the amplifier to go off. */
    bool door_pending;                          /* Door-open edge was counted while ACC was still on. */
    bool bus_run;                               /* The vehicle bus started this run, not the ignition. */
    bool supply_high;                           /* Core.low stands for a high supply. L6315 only. */
    bool host_wake_hold;                        /* PA10 wake: table commands wait for ACC settle. */
    uint16_t adc_filt_q8, adc_fault_cnt, low_batt_events, clock_gaps, host_arm_faults;
    uint16_t ig_transitions, door_events, crank_count, crank_last_ms, crank_max_ms;
    uint16_t suspend_ack_ms, suspend_failed_cnt, unexpected_wakes, wake_loop_trips;
    uint32_t park_total_s, last_run_s, sleep_ms, ask_at;
    uint32_t event_limit;                       /* Door-shortened deadline, independent of policy edits. */
    uint32_t sec_at, run_start_at, trend_at, crank_start_at, crank_win_at;
    uint32_t wake_win_at, wake_lock_until, cal_arm_at, ready_prompt_at;         /* wake_lock_until 0: not locked. */
    uint32_t state_sec[IPM_STATES];
} PowerState;

/* Ordered for code size on the Cortex-M0, where a load reaches 31 bytes, halfwords or words from its
 * base: the most used fields first, then `out` and `in`, then every other byte within offset 255, then
 * halfwords and words. Measure both compilers after moving anything. */
typedef struct {
    uint32_t now;
    Power power;
    bool reboot;
    bool acc, low, ready;
    uint8_t quiet_why;
    bool soft, alive, reverse, muted, user_muted, silent, host_silent, sound_due;
    bool panel_on, panel_ending, panel_keep, gate, resuming, standby;
    bool resting;                               /* Asleep and nothing changed in this tick. */
    volatile bool baud_hold;
    bool bus_resync, camera, lagging;
    bool mute_kept;                             /* The user's mute, lifted for reverse, returns after it. */
    uint8_t source, veh_host_flags;
    bool ready_intent;
    uint8_t host_phase;
    uint16_t rx_length, tx_head, tx_tail, bus_length, bus_frame;
    uint16_t bus_searched;                      /* Bytes of the waiting frame already searched for others. */
    volatile uint16_t bus_head, bus_tail;
    uint16_t wait, panel_wait, acc_back_ms;
    uint32_t since, off_since, off_limit, idle_at, soft_at, panel_at;
    uint32_t alive_since;
    uint32_t notice_at;                         /* When a soft off or host restart completes. 0: none. */
    uint32_t amp_off_until, amp_on_at, amp_off_at, learn_at, sound_at, second_at;
#ifdef OPENFYT_STOCK_SIZE
    uint32_t radio_at, lost_at, bus_baud;   /* Runtime USART2 baud in the first 128 bytes. */
#else
    uint32_t radio_at, lost_at, bus_probe_baud;
#endif
    Outputs out;
    Inputs in;
    bool dirty, handbrake, dipped, amp_due, amp_want, amp_explicit_off, amp_session;
    uint8_t mute_reason, mute_more, beep_more;
    bool beep_off;
    bool warm;                                  /* The host kept its power since the amplifier was last on. */
    bool amp_fault;                             /* Supply/ADC fault: hold PB6 muted until the host re-arms. */
    uint32_t gm_beat_at;
    uint8_t gm_ack_mode;
    uint8_t gm_telemetry;                       /* 0 off, 1..4 full, 5..8 reduced, 9 immediate, 10/11 periodic pending/armed. */
    bool native_reply, native_tap;              /* FYT module 8 callback routing, never persisted. */
    bool greeted;
#if OPENFYT_DSP_GATE
    uint8_t dsp_source, dsp_state;             /* 0 held, 1 route grace, 2 routed. */
#endif
    bool steady, bus_clear, booted, saved, save_outstanding;
    bool confirm_armed, confirm_request;        /* F4 04 two-step bench confirm. The board clears confirm_request. */
    uint8_t heard, trial[4], save_failures;
    volatile uint8_t baud_q_head, baud_q_tail;
    uint8_t cycles, seconds, reverse_left, acc_pulse, rtc[6], camera_ticks;
    uint8_t panel_pending, panel_down, knob, baseline[CHANNELS], base_count;
    uint8_t heartbeat;                          /* Seconds in which the host must repeat it. 0xFF: off. */
    uint8_t color_step, color_phase, soc_temp, last_key;
    uint8_t bus_det_profile, bus_tap_mask, bus_last_len, bus_ack_dedup_cnt;
    uint8_t bus_probe_state, bus_probe_idx;     /* 0=idle, 1=probing, 2=locked, 3=failed */
    uint8_t bus_lb_pos, veh_speed_kmh, veh_illum_pct, can_swc_key, can_pdc_level;
    uint8_t ir_head, ir_tail, event_head, event_count;
    bool reverse_shown, reverse_due, started, rtc_set, crank_mute_logged;
    bool cam_host, panel_low, host_back, crank_held, learning, panel_learning;
    bool temp_seen, fan_auto, bus_fe_logged, bus_drop_logged, bus_bad_logged;
    bool bus_baud_mismatch, bus_lost, bus_ever_rx, bus_probe_queried, bus_has_filters, bus_has_rules, bus_lb_active;
    bool veh_host_valid;                        /* When false, flags and speed are 0. */
    bool can_reverse, can_night, can_handbrake, can_handbrake_valid, can_door_driver, can_door_prev, can_swc_latched;
    bool can_night_panel, night_dark;          /* Edge-latched Night Panel state and its display-dark output. */
    bool click_pending, overtemp, started_long, amp_off_host;
    bool paused;                                /* Standby or the DVD source is suspended until the panel returns. */
    bool camera_power_off, acc_hold_mute, losing, acc_held;
    bool panel_late;                            /* The host was cut while it still resumed. */
    bool panel_wish, panel_due;                 /* What PC13 last followed, and a change held back by 0C 0F 01. */
    bool bus_ack_due;
    bool clock_due;                             /* The host lost its supply: the next full state starts with 0D. */
    /* Group the host timers with the other byte fields for Thumb addressing. */
    bool panel_host;
    uint8_t mute_timer;                         /* PA13 release timer, 100 ms ticks. */
    uint8_t tick_ms;                            /* 10/100/1000 ms scheduler phase. */
    uint16_t amp_phase_ms;                      /* Elapsed report phase at the first state request. */
    uint16_t acc_off_min;                       /* 7F next-ignition-off delay, RAM only. */
    uint8_t bt_toggle, sound_arg;
    bool mute_armed;
    uint8_t b91;
    bool acc_deferred;                         /* Start-stop waits for PC13 before publishing ACC off. */
    uint8_t handshake;                          /* 56 AA/55/11 or AA 5A/5B/5C progress. */
    uint16_t host_hold_s;                       /* Completed 56 sequence inhibits automatic host restart. */
    uint16_t paused_hold_s;                     /* Remaining ticks while the handshake is inactive. */
    /* Only the stock shadows' externally visible state is retained. */
    uint8_t e4_idle;
    uint8_t player_flags;                       /* FD status byte at stock 0x20000BEC. */
    uint16_t player_time, player_track;
    bool e4_cc, dvd_playing, dvd_paused;
    uint8_t cam_evt;                            /* Pending 0x23 event code, 0 none. */

    uint8_t touch_delay;                        /* Ticks until touch_ir may be emitted. */
    bool touch_c2c;                             /* 01 00 77 direct/corner-touch mode. */
    uint32_t cam_at;                            /* Delayed camera apply. */
    uint16_t parked_min;                        /* Stock 72 h parked-minute counter (RAM). */
    uint16_t sleep_r6;                          /* Stock sleep 10 ms counter. */
    uint8_t sleep_lo;                           /* Samples below 114 in the current 200-tick block. */
    Indicator ind;
    uint8_t ind_recheck;
    bool second_due;                            /* A report the last hold kept back. */
    uint8_t bus_last_frame[8];
    uint8_t dedup_len[CAN_FILTERS];
    /* F4 03 clears from bus_rx_dropped to bus_probe_fe0 in one go. */
    uint16_t bus_rx_dropped, bus_rx_dropped_bytes, bus_tx_dropped, bus_tx_swd_dropped, bus_bad;
    uint16_t bus_auto_acks, bus_dedup_dropped, bus_filtered_dropped, bus_tx_hwm;
    uint16_t bus_base[4];                       /* Overflow, overrun, framing and noise counts already reported. */
    uint16_t bus_drop_base[2], bus_bad_base;    /* RX/TX drop and damaged-frame baselines for black-box logging. */
    uint16_t bus_probe_fe0, rtc_ms, saves;      /* Successful flash saves since boot (wear telemetry). */
    Debounce illumination_filter;
    Debounce acc_filter, reverse_filter, brake_filter, steer_filter, panel_filter[PANEL_ROWS], light_filter;
    Press press;
    volatile uint16_t baud_mark[BAUD_QUEUE];    /* Queued byte positions where speed changes take effect. */
    uint16_t dedup_crc[CAN_FILTERS];
    uint32_t bus_rx_bytes, bus_tx_bytes;
    volatile uint32_t bus_sent;
    uint32_t bus_rx_frames, bus_valid_frames, bus_tx_frames;
    uint32_t low_since, ok_since;
    uint32_t loss_ticks;                        /* Seconds since the ignition line dropped, while `losing`. */
    uint32_t mute_at, supply_at, temp_mute_until, amp_at;
    uint32_t bus_at, bus_last, bus_quiet_at, bus_last_valid, reverse_since;
    uint32_t dirty_at, beep_until, reboot_at, heartbeat_at, color_at, panel_end;
    uint32_t dropped, bad_frames, crank_at, rx_at;
    uint32_t bus_ack_at, bus_ack_dedup_until, bus_reinit_at, bus_probe_at, bus_probe_saved_baud, bus_probe_valid0, bus_lb_at;
#if OPENFYT_DSP_GATE
    uint32_t dsp_seen, dsp_settle, dsp_preamp;
#endif
    uint32_t veh_host_at, can_swc_at, can_pdc_at, can_rev_at, can_hb_at, can_sig_at;
    uint32_t temp_at, last_key_at, chord_since, low_at, saved_at, confirm_id, confirm_arm_at;
#if OPENFYT_TV_IR
    uint8_t tv_c89, tv_ir_delay;
#endif
    uint32_t source_until, reverse_until, beep_next, beep_from;     /* 0: not running. */
    uint32_t baud_next[BAUD_QUEUE];             /* Target baud for each queued mark. */
    uint32_t dedup_at[CAN_FILTERS];
    uint32_t ir_q[4];                           /* Pending NEC infrared words so back-to-back commands do not overwrite. */
    uint32_t touch_ir;                          /* Latest coalesced E6 touch word; 0 means none. */
    PowerState pm;
    Settings set;
    AudioLog audio;
    Health health;
    EventLog events[EVENTS_MAX];
    uint8_t rx[FRAME_MAX + 5];
    uint8_t tx[TX_SIZE];
    uint8_t bus_rx[BUS_RX_SIZE], bus_tx[BUS_SIZE];
    uint8_t bus_end_bits[BUS_RX_SIZE/8+1];      /* One bit for each length of the waiting data at which a frame in it may end. */
#ifdef OPENFYT_STOCK_SIZE
    uint32_t bus_probe_baud;
#else
    uint32_t bus_baud;                          /* Runtime USART2 baud (0x67 RAM only). */
#endif
#if PLATFORM_L6315
    uint8_t wheel_sample[CHANNELS];
#endif
} Core;
enum { HEARD_UP=1, HEARD_INIT=2, HEARD_STATE=4, HEARD_SETTING=8, HEARD_OTHER=16 };

/* Shared monotonic-age, big-endian packers, and saturating 16-bit counter (used by core, audio, power_mgr). */
static inline uint32_t core_age(const Core *c, uint32_t since) { return c->now - since; }
uint8_t *core_be16(uint8_t *to, uint32_t v);
uint8_t *core_be32(uint8_t *to, uint32_t v);
void core_sat_inc16(uint16_t *v);

void core_init_loaded(Core *c, const char *version);
void core_init(Core *core, const Settings *settings, const char *version);
void core_byte(Core *core, uint8_t value);
void core_bus(Core *core, uint8_t value);
/* Forgets received bytes that are not queued for the host yet. */
void core_bus_reset(Core *core);
/* Forgets a partly received host frame, after bytes were lost. */
void core_host_reset(Core *core);
/* The result of the flash write that out.save asked for. A failed one is tried again. */
void core_saved(Core *core, bool ok);
/* The supply is good enough to write flash. */
bool core_can_save(const Core *core);
/* All gates that outputs() applies before PB13 may go high. */
bool core_amp_start_allowed(const Core *core);
/* The answer to F4 04. */
void core_confirmed(Core *core, bool ok);
void core_tick(Core *core, const Inputs *in);
void core_tick_sampled(Core *core);               /* core->in already filled in. The caller drives the pins, then calls audio_record. */
/* Sends a frame of the original's that a running host answers with HEARD_UP and HEARD_INIT. */
void core_prompt(Core *core);
/* Next byte to transmit, or -1. */
void core_ir_complete(Core *c, uint32_t word);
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
