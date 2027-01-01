#ifndef OPENFYT_PARTS_H
#define OPENFYT_PARTS_H

/* Optional parts of the application, all included unless build.py --without leaves one out.
 *
 * Without a part, the application behaves as if that part's settings were all zero, and its
 * requests get no answer, as in a build from before it existed. What an earlier build stored
 * for it is kept in flash but neither checked nor used. The layout of Settings, the size of
 * each record and the length of each reply are the same in every build.
 *
 * The code is excluded by constant conditions and not by #if, so that every build compiles
 * all of it. The linker then drops what is not called. */
#ifndef FEATURE_POWER
#define FEATURE_POWER 1                          /* F6: power profiles, retained power, calibration, history. */
#endif
#ifndef FEATURE_CAN
#define FEATURE_CAN 1                            /* F5: adapter profiles, rules, filters, tap, speed search. */
#endif
#ifndef FEATURE_MACROS
#define FEATURE_MACROS 1                         /* F4 06 and 07: key macros. */
#endif
#ifndef FEATURE_AUDIO_LOG
#define FEATURE_AUDIO_LOG 1                      /* F4 09 and 0A: sound timeline and counters. */
#endif

/* The head-unit platform, set by build.py --platform. Zero is L7870 (UIS7870), one is L6315 (FYT UIS7862). */
#ifndef PLATFORM_L6315
#define PLATFORM_L6315 0
#endif

#ifndef OPENFYT_DSP_GATE
#define OPENFYT_DSP_GATE 0
#endif
#ifndef OPENFYT_TV_IR
#define OPENFYT_TV_IR 1                          /* Stock source-0x11 23-code PA11 encoder. */
#endif

/* Fine-grained exclusions leave stored data and wire layouts intact. */
#ifndef FEATURE_CAN_AUTOBAUD
#define FEATURE_CAN_AUTOBAUD 1
#endif
#ifndef FEATURE_CAN_TAP
#define FEATURE_CAN_TAP 1
#endif
#ifndef FEATURE_CAN_INJECT
#define FEATURE_CAN_INJECT 1
#endif
#ifndef FEATURE_CAN_LOOPBACK
#define FEATURE_CAN_LOOPBACK 1
#endif
#ifndef FEATURE_CAN_RULES
#define FEATURE_CAN_RULES 1
#endif
#ifndef FEATURE_CAN_FILTERS
#define FEATURE_CAN_FILTERS 1
#endif
#ifndef FEATURE_CAN_PDC
#define FEATURE_CAN_PDC 1
#endif
#ifndef FEATURE_TOUCH_IR
#define FEATURE_TOUCH_IR 1
#endif
#ifndef FEATURE_FIXED_IR
#define FEATURE_FIXED_IR 1
#endif
#ifndef FEATURE_DVD_KEYS
#define FEATURE_DVD_KEYS 1
#endif
#ifndef FEATURE_AUDIO_TRACE
#define FEATURE_AUDIO_TRACE 1
#endif
#ifndef FEATURE_POWER_HISTORY
#define FEATURE_POWER_HISTORY 1
#endif
#ifndef FEATURE_POWER_PROFILES
#define FEATURE_POWER_PROFILES 1
#endif
#ifndef FEATURE_RGB_EFFECTS
#define FEATURE_RGB_EFFECTS 1
#endif
#ifndef FEATURE_GM_TELEMETRY
#define FEATURE_GM_TELEMETRY 1
#endif
#ifndef FEATURE_PANEL_LEARNING
#define FEATURE_PANEL_LEARNING 1
#endif

/* The answer to F4 02. A bit that stands for several requests is clear if any of them is missing.
 * Bit 6 was gamma and fade. They moved the panel's VCOM voltage and are gone. */
#define FEATURE_BITS ((OPENFYT_DSP_GATE ? 1u<<24 : 0u) \
    | (0x00FFFFBFu \
    & ~(FEATURE_MACROS ? 0u : 1u<<14) \
    & ~(FEATURE_CAN ? 0u : 1u<<18|1u<<19|1u<<21) \
    & ~(FEATURE_AUDIO_LOG ? 0u : 1u<<22) \
    & ~(FEATURE_POWER ? 0u : 1u<<23)))
#endif
