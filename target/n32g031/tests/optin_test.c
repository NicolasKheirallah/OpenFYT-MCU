/* Tests for opt-in compile-time audio/power gates and streaming F4 09 trace:
 *   - AIP-016: supply_failed -> immediate mute, amp hold-off, and flash save inhibit
 *   - AIP-017: OPENFYT_HOST_READY_LIMIT_MS -> bounded prompt + EVT_HOST_RESTART(3)
 *   - AIP-029: streaming F4 09 trace (40-entry wrapped ring + TX drop-whole)
 *   - Opt-in OPENFYT_AMP_CYCLE_MAX and OPENFYT_SOURCE_MUTE_TABLE
 */
#include "audio.h"
#include "core.h"
#include "power_mgr.h"
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include <string.h>

static void send_frame(Core *c, uint8_t op, const uint8_t *p, unsigned n) {
    uint16_t flen = (uint16_t)(n + 1u);
    uint8_t check = (uint8_t)((flen >> 8) ^ flen ^ op);
    core_byte(c, 0x88); core_byte(c, 0x55);
    core_byte(c, (uint8_t)(flen >> 8)); core_byte(c, (uint8_t)flen);
    core_byte(c, op);
    for (unsigned i = 0; i < n; ++i) { core_byte(c, p[i]); check ^= p[i]; }
    core_byte(c, check);
}

static void tick(Core *c, Inputs in, unsigned ms) {
    while (ms--) core_tick(c, &in);
}

static unsigned drain_frames(Core *c, uint8_t ops[64], uint8_t buf[64][300], unsigned lens[64]) {
    uint8_t raw[4096];
    unsigned rn = 0;
    int ch;
    while (rn < sizeof raw && (ch = core_host_tx(c)) >= 0) raw[rn++] = (uint8_t)ch;
    unsigned count = 0, i = 0;
    while (i + 6 <= rn && count < 64) {
        if (raw[i] != 0x88 || raw[i + 1] != 0x55) { ++i; continue; }
        unsigned flen = ((unsigned)raw[i + 2] << 8) | raw[i + 3];
        if (flen < 1 || i + 5 + flen > rn) break;
        uint8_t check = (uint8_t)((flen >> 8) ^ flen);
        for (unsigned k = 0; k < flen; ++k) check ^= raw[i + 4 + k];
        assert(check == raw[i + 4 + flen]);
        ops[count] = raw[i + 4];
        unsigned plen = flen - 1u;
        assert(plen <= 300);
        memcpy(buf[count], raw + i + 5, plen);
        lens[count] = plen;
        ++count;
        i += 5 + flen;
    }
    return count;
}

static void test_host_not_ready_watch(void) {
    Core c;
    core_init(&c, NULL, "optin");
    Inputs in = { .acc = true, .supply = 130, .supply_sampled = true };
    tick(&c, in, 2100);
    assert(c.power == PWR_RUN && !c.ready);
    /* Make host alive (valid non-announce frame) without ever sending 01 00 00 ready. */
    uint8_t ping[] = { 0x00 };
    send_frame(&c, 0xF0, ping, 0);
    tick(&c, in, 10);
    assert(c.alive && !c.ready);
    /* Drain initial frames and advance just shy of OPENFYT_HOST_READY_LIMIT_MS (5000 ms). */
    while (core_host_tx(&c) >= 0) {}
    tick(&c, in, 4950);
    unsigned before = 0;
    for (unsigned i = 0; i < c.event_count; ++i)
        if (c.events[i].code == EVT_HOST_RESTART && c.events[i].arg == 3) ++before;
    assert(before == 0);
    tick(&c, in, 100);
    unsigned restarts = 0;
    for (unsigned i = 0; i < c.event_count; ++i)
        if (c.events[i].code == EVT_HOST_RESTART && c.events[i].arg == 3) ++restarts;
    assert(restarts == 1);
    /* Second prompt after OPENFYT_HOST_READY_PROMPT_MS (3000 ms). */
    tick(&c, in, 3050);
    restarts = 0;
    for (unsigned i = 0; i < c.event_count; ++i)
        if (c.events[i].code == EVT_HOST_RESTART && c.events[i].arg == 3) ++restarts;
    assert(restarts == 2);
    /* Once host announces ready, no further restarts fire. */
    uint8_t ready_cmd[] = { 0x00, 0x00 };
    send_frame(&c, 0x01, ready_cmd, sizeof ready_cmd);
    tick(&c, in, 5000);
    assert(c.ready);
    unsigned after = 0;
    for (unsigned i = 0; i < c.event_count; ++i)
        if (c.events[i].code == EVT_HOST_RESTART && c.events[i].arg == 3) ++after;
    assert(after == 2);
}

static void test_adc_freshness_inhibit(void) {
    Core c;
    core_init(&c, NULL, "optin");
    Inputs in = { .acc = true, .supply = 130, .supply_sampled = true };
    tick(&c, in, 2100);
    uint8_t ready_cmd[] = { 0x00, 0x00 };
    send_frame(&c, 0x01, ready_cmd, sizeof ready_cmd);
    uint8_t unmute_cmd[] = { 0xAA, 0x60 };
    send_frame(&c, 0x01, unmute_cmd, sizeof unmute_cmd);
    uint8_t amp_on[] = { 0x00, 0x57 };
    send_frame(&c, 0x01, amp_on, sizeof amp_on);
    tick(&c, in, 7000);
    assert(c.out.unmute == PIN_HIGH && c.out.amp == PIN_HIGH);
    uint8_t amp_off_ds[] = { 0xF1, 1, 18, 5 };   /* 500 ms mute-to-amp-off hold. */
    send_frame(&c, 0xF1, amp_off_ds + 1, 3);
    tick(&c, in, 1);
    /* Supply is sampled normally; saves are allowed. */
    c.supply_at = c.now;
    tick(&c, in, 1);
    assert(core_can_save(&c));
    /* Simulate DMA ADC stall (supply_failed = true): must mute, inhibit saves, and flag adc_fault. */
    in.supply_sampled = false;
    in.supply_failed = true;
    tick(&c, in, 5);
    assert(c.out.unmute == PIN_LOW);
    assert(c.out.amp == PIN_HIGH);              /* Mute leads PB13; hold is still running. */
    assert(!core_can_save(&c));
    assert(c.pm.adc_fault);
    tick(&c, in, 300);
    assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_LOW);
    tick(&c, in, 250);
    assert(c.out.amp == PIN_LOW && c.amp_fault);
    /* Clearing the fault must not release PB6 or restart the amplifier until the host re-arms. */
    in.supply_sampled = true;
    in.supply_failed = false;
    tick(&c, in, 50);
    assert(c.out.amp == PIN_LOW && c.out.unmute == PIN_LOW && c.amp_fault);
    tick(&c, in, 10000);                 /* Stock ignores a repeated 01 00 00 for 10 s. */
    send_frame(&c, 0x01, ready_cmd, sizeof ready_cmd);
    tick(&c, in, 1);
    assert(!c.amp_fault);
    tick(&c, in, 6600);
    assert(c.out.amp == PIN_HIGH && c.out.unmute == PIN_HIGH);
}

static void test_streaming_f4_09_trace(void) {
    Core c;
    core_init(&c, NULL, "optin");
    Inputs in = { .acc = true, .supply = 130, .supply_sampled = true };
    tick(&c, in, 2100);
    /* Fill more than TRACE_MAX (40) entries to exercise ring wrap-around. */
    for (unsigned i = 0; i < 65; ++i) {
        c.now += 10;
        audio_note(&c, (uint8_t)(i % TRACE_SIGNALS), (uint8_t)i);
    }
    while (core_host_tx(&c) >= 0) {}
    uint8_t req[] = { 9 };
    send_frame(&c, 0xF4, req, sizeof req);
    tick(&c, in, 2);
    uint8_t ops[64];
    static uint8_t buf[64][300];
    unsigned lens[64];
    unsigned n = drain_frames(&c, ops, buf, lens);
    bool saw = false;
    for (unsigned i = 0; i < n; ++i) {
        if (ops[i] == 0xF4 && lens[i] >= 9 && buf[i][0] == 9) {
            saw = true;
            assert(buf[i][1] == 1);
            assert(buf[i][8] == TRACE_MAX);
            assert(lens[i] == AUDIO_TRACE);
        }
    }
    assert(saw);
    /* Fill TX ring almost completely so a 255-byte F4 09 frame must drop whole cleanly. */
    uint32_t before_drop = c.dropped;
    c.tx_head = (uint16_t)(c.tx_tail + TX_SIZE - 100);
    send_frame(&c, 0xF4, req, sizeof req);
    tick(&c, in, 2);
    assert(c.dropped > before_drop);
}

static void test_optin_amp_cycle_and_source_mute(void) {
    Core c;
    core_init(&c, NULL, "optin");
    Inputs in = { .acc = true, .supply = 130, .supply_sampled = true };
    tick(&c, in, 2100);
    uint8_t ready_cmd[] = { 0x00, 0x00 };
    send_frame(&c, 0x01, ready_cmd, sizeof ready_cmd);
    tick(&c, in, 500);
    /* Source command 0x12 maps to reported source 0x01 -> 30*10ms = 300ms mute from OPENFYT_SOURCE_MUTE_TABLE. */
    uint8_t src1[] = { 0x00, 0x12 };
    send_frame(&c, 0x01, src1, sizeof src1);
    tick(&c, in, 10);
    assert(c.source == 0x01 && (c.mute_more & MORE_SOURCE));
    tick(&c, in, 250);
    assert(c.mute_more & MORE_SOURCE);
    tick(&c, in, 60);
    assert(!(c.mute_more & MORE_SOURCE));
}

static void test_amp_cycle_protection(void) {
    Core c;
    core_init(&c, NULL, "optin");
    Inputs in = { .acc = true, .supply = 130, .supply_sampled = true };
    tick(&c, in, 2100);
    uint8_t ready_cmd[] = { 0x00, 0x00 };
    send_frame(&c, 0x01, ready_cmd, sizeof ready_cmd);
    uint8_t host_up[] = { 0xAA, 0x60 };
    send_frame(&c, 0x01, host_up, sizeof host_up);
    uint8_t amp_on[] = { 0x00, 0x57 }, amp_off[] = { 0x00, 0x56 };
    send_frame(&c, 0x01, amp_on, sizeof amp_on);
    tick(&c, in, 6600);
    assert(c.out.amp == PIN_HIGH && c.audio.cycle_count == 1);
    /* Two complete off/on cycles fill the three-edge limit. */
    for (unsigned i = 0; i < 2; ++i) {
        send_frame(&c, 0x01, amp_off, sizeof amp_off);
        tick(&c, in, 2);
        send_frame(&c, 0x01, amp_on, sizeof amp_on);
        tick(&c, in, 2);
        assert(c.out.amp == PIN_HIGH);
    }
    assert(c.audio.cycle_count == 3);
    send_frame(&c, 0x01, amp_off, sizeof amp_off);
    tick(&c, in, 2);
    send_frame(&c, 0x01, amp_on, sizeof amp_on);
    tick(&c, in, 10);
    assert(c.out.amp != PIN_HIGH && c.audio.cycle_hold && c.audio.amp_blocked >= 1);
    tick(&c, in, 20000);
    assert(c.out.amp != PIN_HIGH);
    tick(&c, in, 50000);   /* Past both the window and the first backoff. */
    assert(c.out.amp == PIN_HIGH && !c.audio.cycle_hold);
}

int main(void) {
    test_host_not_ready_watch();
    test_adc_freshness_inhibit();
    test_streaming_f4_09_trace();
    test_optin_amp_cycle_and_source_mute();
    test_amp_cycle_protection();
    puts("optin_test: all assertions passed");
    return 0;
}
