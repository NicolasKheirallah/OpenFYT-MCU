#ifndef OPENFYT_AUDIO_H
#define OPENFYT_AUDIO_H
#include "core.h"
#include <stddef.h>

/* Sound options, the state shown to tools, and the record of what the sound lines did.
 * The rules that switch the lines are in core.c. Nothing here changes an output. */
enum { AMP_DELAY=6500 };                         /* Observed on the original. */
bool audio_options_valid(const AudioOptions *options);
/* The ignition is on and nothing is on its way down. Only then may the amplifier start. */
bool audio_up(const Core *c);
bool audio_reverse(const Core *c);
/* Milliseconds between the host's state request and the amplifier. */
uint32_t audio_amp_delay(const Core *c);
/* All gates that outputs() applies before PB13 may go high. */
bool audio_amp_start_allowed(const Core *c);
/* Timestamps clamped by core.c's hold_ages() across the 2^32 ms wrap. */
#define AUDIO_AGE_OFFSETS (offsetof(Core,audio)+offsetof(AudioLog,muted_at)), offsetof(Core,amp_off_at)
bool audio_amp_resting(const Core *c);
uint8_t audio_amp_state(const Core *c, uint32_t *remaining);
uint8_t audio_quiet_cause(const Core *c);
void audio_note(Core *c, uint8_t signal, uint8_t value);
/* Once per tick, after the outputs are decided. */
void audio_record(Core *c);
enum { AUDIO_DIAG=12, AUDIO_TRACE=9+TRACE_MAX*6, AUDIO_STATS=34 };
void audio_diag(const Core *c, uint8_t out[AUDIO_DIAG]);
void audio_stats(const Core *c, uint8_t out[AUDIO_STATS]);
#if OPENFYT_DSP_GATE
/* Low two bits of the F2 mute_more high nibble when the DSP gate is built. */
uint8_t audio_dsp_diag(const Core *c);
#endif
void audio_clear(Core *c);
#endif
