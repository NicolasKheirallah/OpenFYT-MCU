#ifndef OPENFYT_AUDIO_H
#define OPENFYT_AUDIO_H
#include "core.h"

/* Sound options, the state shown to tools, and the record of what the sound lines did.
 * The rules that switch the lines are in core.c. Nothing here changes an output. */
enum { AMP_DELAY=6500 };                         /* Observed on the original. */
bool audio_options_valid(const AudioOptions *options);
/* The ignition is on and nothing is on its way down. Only then may the amplifier start. */
bool audio_up(const Core *c);
/* The gain for the present source, call and gear. */
bool audio_reverse(const Core *c);
uint8_t audio_gain(const Core *c);
/* Milliseconds between the host's state request and the amplifier. */
uint32_t audio_amp_delay(const Core *c);
bool audio_amp_resting(const Core *c);
uint8_t audio_amp_state(const Core *c, uint32_t *remaining);
uint8_t audio_quiet_cause(const Core *c);
void audio_note(Core *c, uint8_t signal, uint8_t value);
/* Once per tick, after the outputs are decided. */
void audio_record(Core *c);
enum { AUDIO_DIAG=12, AUDIO_TRACE=9+TRACE_MAX*6, AUDIO_STATS=34 };
void audio_diag(const Core *c, uint8_t out[AUDIO_DIAG]);
unsigned audio_trace(const Core *c, uint8_t out[AUDIO_TRACE]);
void audio_stats(const Core *c, uint8_t out[AUDIO_STATS]);
void audio_clear(Core *c);
#endif
