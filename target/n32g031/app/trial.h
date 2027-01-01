#ifndef OPENFYT_TRIAL_H
#define OPENFYT_TRIAL_H
#include "store.h"   /* The flash seams, and through core.h the HEARD_ bits. */

/* Trial mode: a new image must hear from the host within a limited time, or the board
 * hands the unit to the resident bootloader. No hardware access; uses the flash seams.
 *
 * One page holds the record of one image: a header, then a log of words that are only
 * ever appended. A TICK is written before each slice of time that it pays for, so a
 * power cut cannot give that time back. FELL marks a hand-over, CONFIRMED ends the
 * trial for good. */
#ifndef TRIAL_MS
#define TRIAL_MS 300000u              /* Counted time for a new image to be confirmed. */
#endif
enum {
    TRIAL_PAGES=2, TRIAL_PAGE=512,
    TRIAL_MARKS=20,                   /* Slices in the first trial. */
    TRIAL_RETRY_MARKS=8,              /* Slices after each later hand-over: 2 of 5 minutes. */
};
#define TRIAL_SLICE (TRIAL_MS/TRIAL_MARKS)
#define TRIAL_BASE 0x0800EC00u
#define TRIAL_MAGIC 0x314C5254u
#define TRIAL_TICK 0xFFFF0000u
#define TRIAL_FELL 0xFFFF5AA5u
#define TRIAL_CONFIRMED 0x434F4E46u

/* The link is proven by a host that answers our prompt: it can only do that if it hears
 * us. Failing that, by well-formed frames of several kinds that keep arriving. */
enum {
    TRIAL_PROMPT_MS=5000, TRIAL_ANSWER_MS=1500, TRIAL_ANSWERS=2,
    TRIAL_KINDS=3,
    TRIAL_TALK_MS=TRIAL_MS/5,         /* 60 of 300 s: a burst at start-up is not enough. */
};
enum { TRIAL_HANDOVER=1, TRIAL_PROMPT=2 };

typedef enum { TRIAL_NEW, TRIAL_PASSED, TRIAL_RETRY } TrialState;
typedef struct {
    uint32_t id, elapsed;             /* Image on trial; ms used of the paid slice. */
    uint32_t page;                    /* Address of its record. 0: none, count in RAM only. */
    uint16_t next;                    /* First free log word of the page. */
    uint8_t state, spent, fallbacks;
    bool claimed;                     /* A record was looked for or made. */
    /* Evidence from the host, dropped when it is switched off. */
    uint32_t talked;                  /* ms since its first frame. */
    uint16_t until_prompt, window;    /* ms to the next prompt, and left to answer the last. */
    uint8_t kinds, answer, answers;
    bool proven;
} Trial;

/* Also discards records left by the older 4-page layout. A save-driven retry may finish a
 * failed first attempt; meanwhile the trial continues in RAM without repeated flash writes. */
void trial_init(Trial *trial, uint32_t id);
bool trial_old_layout(void);
/* Once per millisecond. counting: ignition on and supply good. hosted: the host is powered
 * and running. drained: nothing waits to be transmitted. heard: HEARD_ bits of new frames.
 * Returns TRIAL_HANDOVER (go to the bootloader now) or TRIAL_PROMPT (call core_prompt). */
unsigned trial_tick(Trial *trial, bool counting, bool hosted, bool drained, uint8_t heard);
/* State (0x80 added: no record can be kept), slices spent, slices allowed, hand-overs. */
void trial_report(const Trial *trial, uint8_t out[4]);
/* Ends the trial on a tool's say. False if that could not be stored. */
bool trial_confirm(Trial *trial);
#endif
