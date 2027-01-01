/* Optional MainServer DSP readiness gate: state, diagnostics and races. */
#include "audio.h"
#include "core.h"
#include "power_mgr.h"
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include <string.h>

static Core c;
static Inputs in;
static uint8_t tx[4096];
static unsigned tx_len;

static void tick(unsigned ms) { while (ms--) { c.supply_at = c.now; core_tick(&c, &in); } }
static void sendp(uint8_t op, const uint8_t *p, unsigned n) {
    uint16_t flen = (uint16_t)(n + 1u);
    uint8_t check = (uint8_t)((flen >> 8) ^ flen ^ op);
    core_byte(&c, 0x88); core_byte(&c, 0x55);
    core_byte(&c, (uint8_t)(flen >> 8)); core_byte(&c, (uint8_t)flen); core_byte(&c, op);
    for (unsigned i = 0; i < n; ++i) { core_byte(&c, p[i]); check ^= p[i]; }
    core_byte(&c, check);
}
static void drain(void) { tx_len = 0; int ch; while (tx_len < sizeof tx && (ch = core_host_tx(&c)) >= 0) tx[tx_len++] = (uint8_t)ch; }
static const uint8_t *reply(uint8_t op, uint8_t sub, unsigned *payload_len) {
    unsigned at = 0;
    while (at + 6 <= tx_len) {
        if (tx[at] != 0x88 || tx[at + 1] != 0x55) { ++at; continue; }
        unsigned flen = ((unsigned)tx[at + 2] << 8) | tx[at + 3];
        if (flen < 1 || at + 5 + flen > tx_len) break;
        if (tx[at + 4] == op && tx[at + 5] == sub) {
            if (payload_len) *payload_len = flen;
            return tx + at + 4;
        }
        at += 5 + flen;
    }
    return NULL;
}
static void gate(uint8_t op, uint8_t src) { sendp(0xF1, (uint8_t[]){0x7D, op, src}, 3); }
static void source(uint8_t code) { sendp(0x01, (uint8_t[]){0x00, code}, 2); }
static void amp(bool on) { sendp(0x01, (uint8_t[]){0x00, (uint8_t)(on ? 0x57 : 0x56)}, 2); }

static void boot_playing(uint8_t source_command) {
    memset(&c, 0, sizeof c); memset(&in, 0, sizeof in);
    in.acc = true; in.supply = 200; in.light = 200;
    in.panel[0] = in.panel[1] = 0xFF; in.knob = 0xFF;
    memset(in.steering, 0xFF, sizeof in.steering);
    core_init(&c, NULL, "dsp-gate");
    tick(4000);
    sendp(0x01, (uint8_t[]){0xAA, 0x60}, 2); tick(50);
    sendp(0x01, (uint8_t[]){0x00, 0x00}, 2); tick(50);
    source(source_command); tick(2);
    amp(true); tick(7000);
    sendp(0x01, (uint8_t[]){0x00, 0xA0}, 2); tick(2);
    drain();
}

static void gate_is_diagnosable(void) {
    boot_playing(0x12); /* reported source 1 */
    assert(!c.dsp_state);
    assert(c.out.amp != PIN_HIGH && c.out.unmute == PIN_LOW);
    assert(audio_amp_state(&c, &(uint32_t){0}) == AMP_INHIBITED);
    uint8_t dsp = audio_dsp_diag(&c);
    assert(dsp == 0);                 /* Held before any route heartbeat. */
    sendp(0xF2, NULL, 0); drain();
    unsigned plen = 0; const uint8_t *f2 = reply(0xF2, 1, &plen);
    assert(f2 && plen == 70);          /* Unchanged F2 wire length. */
    assert(f2[59] == AMP_INHIBITED);
    assert(f2[59] == AMP_INHIBITED && (f2[69] & 0x30) == 0); /* Held DSP state (0). */
}

static void release_orders_preamp_amp_and_unmute(void) {
    boot_playing(0x12);
    gate(1, 1); tick(1);
    assert(c.dsp_state == 2 && c.dsp_source == 1);
    assert(c.out.amp != PIN_HIGH);
    assert(audio_amp_state(&c, &(uint32_t){0}) == AMP_INHIBITED);
    tick(50); assert(c.out.amp != PIN_HIGH);
    tick(70); assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_LOW);
    tick(310); assert(c.out.unmute == PIN_HIGH);
}

static void status_is_read_only(void) {
    boot_playing(0x12);
    gate(1, 1); tick(450);
    assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_HIGH);
    for (unsigned i = 0; i < 8; ++i) { gate(2, 0xFF); tick(400); }
    assert(!c.dsp_state);
    assert(c.out.amp != PIN_HIGH && c.out.unmute == PIN_LOW);
}

static void source_change_and_release_same_tick(void) {
    boot_playing(0x12);
    gate(1, 1); tick(450);
    assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_HIGH);
    source(0x15);          /* reported source 5 */
    gate(1, 5);            /* no tick between source change and release */
    assert(c.dsp_state == 2 && c.dsp_source == 5);
    drain();
    gate(2, 0xFF); drain();
    unsigned plen = 0; const uint8_t *f1 = reply(0xF1, 0x7D, &plen);
    assert(f1 && plen == 5 && (f1[4] & 4) != 0);
    tick(1); assert(c.dsp_state == 2 && c.dsp_source == 5);
    tick(120); assert(c.out.unmute == PIN_HIGH);
}

static void missing_route_grace_turns_amp_off(void) {
    boot_playing(0x12);
    gate(1, 1); tick(450);
    assert(c.out.amp == PIN_HIGH);
    source(0x15); tick(1);
    assert(c.dsp_state == 1);
    tick(OPENFYT_DSP_ROUTE_GRACE_MS - 100);
    assert(c.dsp_state == 1 && c.out.amp == PIN_HIGH);
    tick(300);
    assert(!c.dsp_state && c.out.amp != PIN_HIGH);
}

static void hold_and_power_loss_clear_the_gate(void) {
    boot_playing(0x12);
    gate(1, 1); tick(450);
    assert(c.out.amp == PIN_HIGH);
    gate(0, 0xFF); tick(1);
    assert(!c.dsp_state && c.out.unmute == PIN_LOW);
    tick(200); assert(c.out.amp != PIN_HIGH);
    gate(1, 1); tick(450);
    assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_HIGH);
    in.acc = false; tick(1100);
    assert(!c.dsp_state);
    tick(100); assert(c.out.amp != PIN_HIGH);
}

#if OPENFYT_AMP_CYCLE_MAX == 3
static void dsp_releases_respect_cycle_limit(void) {
    boot_playing(0x12);
    for (unsigned edge = 1; edge <= 3; ++edge) {
        gate(1, 1); tick(450);
        assert(c.out.amp == PIN_HIGH && c.audio.cycle_count == edge);
        gate(0, 0xFF); tick(250);
        assert(c.out.amp != PIN_HIGH);
    }
    gate(1, 1); tick(450);
    assert(c.dsp_state == 2 && c.audio.cycle_hold && c.audio.amp_blocked);
    assert(c.out.amp != PIN_HIGH && c.out.unmute == PIN_LOW);
}
#endif

int main(void) {
#if OPENFYT_AMP_CYCLE_MAX == 3
    assert(FEATURE_BITS==0x01FFFFBFu);
    dsp_releases_respect_cycle_limit();
#endif
    assert(FEATURE_BITS & (1u << 24));
    gate_is_diagnosable();
    release_orders_preamp_amp_and_unmute();
    status_is_read_only();
    source_change_and_release_same_tick();
    missing_route_grace_turns_amp_off();
    hold_and_power_loss_clear_the_gate();
    puts("dsp_gate_test: all assertions passed");
    return 0;
}
