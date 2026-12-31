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

/* The head-unit platform, set by build.py --platform. Zero is L7870 (UIS7870), one is L6315 (UIS7862, TS10). */
#ifndef PLATFORM_L6315
#define PLATFORM_L6315 0
#endif

#ifndef OPENFYT_DSP_GATE
#define OPENFYT_DSP_GATE 0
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
