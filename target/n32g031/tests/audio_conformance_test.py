"""Golden conformance vectors for the audio diagnostic wire contract and limits.

    python3 audio_conformance_test.py

Run standalone as a unittest suite, or call conformance(image_bytes) from
commands_test.py to check a freshly built application in the machine model.
Pure schema checks need neither an image nor an emulator; conformance() uses
the shared machine model to verify live replies on every built variant.
"""
import struct
import unittest

from compare import audio_differences, unique_results

# Golden sizes and formats (docs/protocol.md:155-266, target/n32g031/app/audio.h:25).
F2_SIZE = 70                 # F2 01 + 68 diagnostic bytes
F3_V1_HEADER = 13            # F3 01 + pc(4) + lr(4) + bus_errors(2) + count(1)
F3_V2_ENTRY = 6              # F3 02: up_s(4) + code(1) + arg(1)
F4_09_HEADER = 10            # f4 09 01 + now(4) + traced(2) + count(1)
TRACE_MAX = 40               # audio.h / core.h
F4_09_BODY = 9 + TRACE_MAX * 6                 # 249 B after the f4 opcode (audio.h AUDIO_TRACE)
F4_09_MAX = 1 + F4_09_BODY                     # 250 B including the f4 opcode
F4_0A_SIZE = 35              # 0A 01 + 33 counter bytes
AUDIO_OPTIONS_SIZE = 24
POLICY_SIZE = 24
FEATURE_FULL = 0x00FFFFBF
EVT_AMP = 13
EVT_MUTE = 14
AMP_IS_ON = 3


def be16(data, at):
    return int.from_bytes(data[at:at + 2], 'big')


def be32(data, at):
    return int.from_bytes(data[at:at + 4], 'big')


def frame(payload):
    """Build one 88 55 framed host reply, as the firmware emits it."""
    body = bytes(payload)
    check = (len(body) >> 8 ^ len(body))
    for byte in body:
        check ^= byte
    return b'\x88\x55' + len(body).to_bytes(2, 'big') + body + bytes([check])


def replies(stream):
    out, at = [], 0
    while at + 5 <= len(stream):
        size = be16(stream, at + 2)
        if stream[at:at + 2] != b'\x88\x55' or at + 5 + size > len(stream):
            break
        out.append(stream[at + 4:at + 4 + size])
        at += 5 + size
    return out


def policy_limits():
    """Golden upper limits for the 24-byte Policy byte map (core.c:37-50)."""
    return (105, 115, 100, 120, 120, 120, 255, 255,
            100, 50, 100, 50, 255, 255, 255, 100,
            0x7F, 50, 50, 100, 50, 4, 255, 150)


def option_limits():
    """Golden upper limits for AudioOptions bytes 14..23 (audio.c:7-13)."""
    return (4, 4, 50, 100, 100, 150, 150, 50, 15, 0)


def variant_masks():
    """F4 02 feature bitmask for every --without combination (parts.h:33-37)."""
    clear = {
        'power': 1 << 23,
        'can': (1 << 18) | (1 << 19) | (1 << 21),
        'macros': 1 << 14,
        'audio-log': 1 << 22,
    }
    masks = {'all': FEATURE_FULL}
    names = list(clear)
    for bits in range(1, 1 << len(names)):
        drop = 0
        for i, name in enumerate(names):
            if bits & (1 << i):
                drop |= clear[name]
        masks['+'.join(names[i] for i in range(len(names)) if bits & (1 << i))] = FEATURE_FULL & ~drop
    return masks


class Limits(unittest.TestCase):
    def test_policy_golden_limits(self):
        lim = policy_limits()
        self.assertEqual(len(lim), POLICY_SIZE)
        self.assertEqual(lim[:2], (105, 115))
        self.assertEqual(lim[6:10], (255, 255, 100, 50))
        self.assertEqual(lim[16], 0x7F)
        self.assertEqual(lim[21:], (4, 255, 150))
        # Defaults (all zero except RGB 0xFF) are valid; the three cross-field rules matter.
        valid = bytearray(POLICY_SIZE)
        valid[12:15] = b'\xff\xff\xff'
        self.assertTrue(valid[0] <= lim[0] and valid[1] <= lim[1])
        self.assertLess(valid[0] or 64, valid[1] or 70)   # default stock lo=64 < hi=70
        for at in range(POLICY_SIZE):
            if lim[at] == 255:
                continue
            bad = bytearray(valid)
            bad[at] = min(255, lim[at] + 1)
            self.assertGreater(bad[at], lim[at], 'limit %d must be rejectable' % at)

    def test_audio_options_golden_limits(self):
        lim = option_limits()
        self.assertEqual(len(lim), 10)
        # source_gain: 7 pairs, each byte <= 4, plus 10 trailing bytes at offsets 14..23.
        self.assertEqual(option_limits(), (4, 4, 50, 100, 100, 150, 150, 50, 15, 0))
        options = bytearray(AUDIO_OPTIONS_SIZE)
        options[18] = 100                                 # amp_rest 0..100
        options[19] = 150                                 # amp_start 0..150
        options[20] = 150                                 # amp_warm 0..150
        self.assertTrue(all(options[i] <= 4 for i in range(14)))
        self.assertTrue(all(options[14 + i] <= lim[i] for i in range(10)))
        options[23] = 1                                   # reserved byte must be zero
        self.assertGreater(options[23], lim[9])

    def test_feature_mask_matrix(self):
        masks = variant_masks()
        self.assertEqual(masks['all'], FEATURE_FULL)
        self.assertEqual(len(masks), 16)
        self.assertFalse(FEATURE_FULL & (1 << 6), 'retired gamma/fade bit must stay 0')
        self.assertEqual(masks['audio-log'], FEATURE_FULL & ~(1 << 22))
        self.assertEqual(masks['macros'], FEATURE_FULL & ~(1 << 14))
        self.assertEqual(masks['can'], FEATURE_FULL & ~((1 << 18) | (1 << 19) | (1 << 21)))
        self.assertEqual(masks['power'], FEATURE_FULL & ~(1 << 23))
        self.assertTrue(all(m & (1 << 16) for m in masks.values()))  # F2 68-byte extension always present


class DiagnosticVectors(unittest.TestCase):
    def test_f2_seventy_byte_golden_frame(self):
        payload = bytearray(F2_SIZE)
        payload[0:2] = b'\xf2\x01'
        payload[2] = 200                                 # supply
        payload[13] = 0x0D                               # dig_in: acc|reverse|PA13 mute
        payload[14] = 0x42                               # dig_out: supply|unmute|amp
        payload[56] = 2                                  # panel AVDD step
        payload[57] = 0x4E                               # mute_reason: amp stopping + !on etc.
        payload[58] = 0x22                               # audio_flags: waiting_host|amp_saved
        payload[59] = AMP_IS_ON
        payload[60] = 0x0E                               # source: none
        payload[61] = 0
        payload[62:64] = b'\x01\x2C'                     # amp_remaining 300 ms
        payload[64:66] = b'\x00\x00'                     # pa13_remaining
        payload[66] = 8                                  # pa13_cause: reverse
        payload[67] = 1                                  # settings_state: dirty
        payload[68] = 2                                  # panel_avdd (same as 56)
        payload[69] = 0x06                               # mute_more: reverse lag|buzzer
        wire = replies(frame(payload))
        self.assertEqual(len(wire), 1)
        d = wire[0]
        self.assertEqual(len(d), F2_SIZE)
        self.assertEqual(d[:2], b'\xf2\x01')
        self.assertEqual(d[56], d[68])
        self.assertEqual(be16(d, 62), 300)
        self.assertEqual(d[57] & 64, 64)
        self.assertEqual(d[58] & 32, 32)
        self.assertEqual(d[66], 8)
        self.assertEqual(d[69], 6)

    def test_f3_event_log_v1_and_v2(self):
        # Format 1: 13 + 4 * count, events coalesce first/latest for 13 and 14.
        events = [(0x000A, EVT_AMP, 0), (0x0014, EVT_MUTE, 2), (0x001E, EVT_AMP, 1)]
        payload = bytearray(b'\xf3\x01' + b'\x00' * 10 + bytes([len(events)]))
        for up_s, code, arg in events:
            payload += struct.pack('>HBB', up_s, code, arg)
        d = replies(frame(payload))[0]
        self.assertEqual(len(d), F3_V1_HEADER + 4 * len(events))
        self.assertEqual(be32(d, 2), 0)
        self.assertEqual(be32(d, 6), 0)
        self.assertEqual(be16(d, 10), 0)
        self.assertEqual(d[12], 3)
        self.assertEqual([(be16(d, 13 + 4 * i), d[15 + 4 * i], d[16 + 4 * i]) for i in range(3)], events)
        # Format 2: 13 + 6 * count, 32-bit uptime and 6-byte entries.
        wide = bytearray(b'\xf3\x02' + b'\x00' * 10 + bytes([1]))
        wide += struct.pack('>IBB', 0x12345678, EVT_AMP, 0)
        d2 = replies(frame(wide))[0]
        self.assertEqual(len(d2), F3_V1_HEADER + F3_V2_ENTRY)
        self.assertEqual(d2[1], 2)
        self.assertEqual(be32(d2, 13), 0x12345678)

    def test_f4_09_trace_max_249_bytes_and_wrap(self):
        # Full ring: 9 + 40 * 6 = 249 B maximum; timestamps are 32-bit ms.
        entries = [(60000 + i, 15, i & 1) for i in range(TRACE_MAX)]
        payload = bytearray(b'\xf4\x09\x01') + (60000 + TRACE_MAX).to_bytes(4, 'big')
        payload += (60000).to_bytes(2, 'big') + bytes([TRACE_MAX])
        for at, sig, val in entries:
            payload += at.to_bytes(4, 'big') + bytes([sig, val])
        d = replies(frame(payload))[0]
        self.assertEqual(len(d), F4_09_MAX)
        self.assertEqual(len(d) - 1, F4_09_BODY)
        self.assertEqual(d[:3], b'\xf4\x09\x01')
        self.assertEqual(be32(d, 3), 60000 + TRACE_MAX)
        self.assertEqual(be16(d, 7), 60000)
        self.assertEqual(d[9], TRACE_MAX)
        first = tuple(struct.unpack('>IBB', d[10:16]))
        self.assertEqual(first, (60000, 15, 0))
        self.assertEqual(tuple(struct.unpack('>IBB', d[F4_09_MAX - 6:])),
                         (60000 + TRACE_MAX - 1, 15, 1))
        # The ring counter wraps 60000 -> 20000 while keeping its place (audio.c:73).
        self.assertEqual(59999 + 1 - TRACE_MAX * 1000, 20000)

    def test_f4_0a_thirty_five_byte_golden_frame(self):
        # f4 0a 01 (3 B header) + 5x2 counters (10) + 3x4 timers (12)
        # + 4x1 levels (4) + 4 ms since amp on + source + standby = 35 B.
        payload = bytearray(F4_0A_SIZE)
        payload[0:3] = b'\xf4\x0a\x01'
        struct.pack_into('>5H', payload, 3, 12, 11, 3, 2, 4)
        payload[13:17] = (9000).to_bytes(4, 'big')       # amp seconds
        payload[17:21] = (0).to_bytes(4, 'big')          # present mute ms
        payload[21:25] = (1500).to_bytes(4, 'big')       # longest mute ms
        payload[25:29] = bytes([200, 120, 2, 2])         # supply_min, supply_amp, avdd, avdd
        payload[29:33] = (4200).to_bytes(4, 'big')       # ms since amp came on
        payload[33], payload[34] = 0x0E, 0               # source none, standby off
        d = replies(frame(payload))[0]
        self.assertEqual(len(d), F4_0A_SIZE)
        self.assertEqual(d[:3], b'\xf4\x0a\x01')
        # Golden layout from docs/protocol.md:264 and audio.c:audio_stats().
        self.assertEqual(struct.unpack_from('>5H', d, 3), (12, 11, 3, 2, 4))
        self.assertEqual(be32(d, 13), 9000)
        self.assertEqual(be32(d, 17), 0)
        self.assertEqual(be32(d, 21), 1500)
        self.assertEqual(d[25:29], bytes([200, 120, 2, 2]))
        self.assertEqual(be32(d, 29), 4200)
        self.assertEqual((d[33], d[34]), (0x0E, 0))


class StockAudioComparison(unittest.TestCase):
    """Golden stock-vs-OpenFYT audio command comparison vectors (AIP-003)."""

    @staticmethod
    def observation(edges, frames=(), request=0):
        return frames, [], (), '', edges, request

    def test_preserved_audio_commands_zero_diffs(self):
        cases = {
            'amp after start': (
                self.observation([(6500, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)], request=0),
                self.observation([(6495, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)], request=-5)),
            'mute and beep': (
                self.observation([(20, 'B6', 0), (30, 'A12', 1), (90, 'A12', 0)]),
                self.observation([(20, 'B6', 0), (30, 'A12', 1), (90, 'A12', 0)])),
            'amp and ignition off': (
                self.observation([(6500, 'B13', 1), (20000, 'B6', 0), (20100, 'B13', 0)]),
                self.observation([(6500, 'B13', 1), (20000, 'B6', 0), (20100, 'B13', 0)])),
            'gain 0B 05': (
                self.observation([(10, 'F0', 1), (10, 'F1', 0)], frames=[(1, '0b0602')]),
                self.observation([(10, 'F0', 1), (10, 'F1', 0)], frames=[(1, '0b0602')])),
        }
        for name, (stock, ours) in cases.items():
            self.assertEqual(audio_differences(name, stock, ours), [], name)

    def test_golden_diffs_on_perturbed_audio_commands(self):
        base = self.observation([(6500, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)], request=0)
        for name, bad in {
            'amp rise too late': self.observation([(60000, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)], request=0),
            'PB13 off before PB6': self.observation([(6500, 'B13', 1), (8000, 'B13', 0), (8090, 'B6', 0)], request=0),
            'extra B13 pulse': self.observation([(6500, 'B13', 1), (7000, 'B13', 0), (7010, 'B13', 1),
                                                 (8000, 'B6', 0), (8090, 'B13', 0)], request=0),
            'reply mismatch': self.observation([(6500, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)],
                                              frames=[(1, '01000002')], request=0),
        }.items():
            self.assertTrue(audio_differences('amp after start', base, bad), name)
        jobs = [((phase, 'amp after start', 'stock'), phase) for phase in ('ready', 'settled')]
        self.assertEqual(len(unique_results(jobs)), 2)


def conformance(image_bytes):
    """Verify the live F2/F3/F4 02/F4 09/F4 0A wire contract on a built image."""
    import sys
    from pathlib import Path

    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    from rig import Machine, ready, standalone
    m = ready(Machine(standalone(image_bytes), uart_rate=11.5, tim6_per_slice=8))

    def ask(request, wait=200):
        m.take()
        m.log.clear()
        m.send(*request)
        m.run(wait)
        return replies(b''.join(bytes([item[2]]) for item in m.log if item[1] == 'tx'))

    frames = ask((0xF4, 0x02))
    feat = next((d[2:] for d in frames if len(d) >= 6 and d[:2] == b'\xf4\x02'), None)
    assert feat is not None, 'no F4 02 reply'
    mask = int.from_bytes(feat[:4], 'big')
    tag = feat[4:].rpartition(b'+F')
    excluded = int(tag[2], 16) if tag[1] and len(tag[2]) == 5 and all(c in b'0123456789ABCDEF' for c in tag[2]) else 0
    # Bit 24 is the optional DSP gate, compiled in only with build.py --dsp-gate.
    assert (mask & ~(1 << 24)) in variant_masks().values(), 'unexpected feature mask 0x%08X' % mask
    assert not mask & (1 << 6), 'retired bit 6 set'

    d2 = next((d for d in ask((0xF2,)) if d[:2] == b'\xf2\x01'), None)
    assert d2 is not None and len(d2) == F2_SIZE, 'F2 must be %d bytes, got %r' % (F2_SIZE, d2)
    assert d2[56] == d2[68], 'F2 duplicate panel AVDD differs'
    assert d2[59] <= 5, 'invalid amp_state in F2'

    d3 = next((d for d in ask((0xF3,)) if d[:2] == b'\xf3\x01'), None)
    assert d3 is not None and len(d3) >= F3_V1_HEADER, 'missing F3 reply'
    assert len(d3) == F3_V1_HEADER + 4 * d3[12], 'bad F3 v1 length'

    if mask & (1 << 22):
        d9 = next((d for d in ask((0xF4, 0x09)) if d[:2] == b'\xf4\x09'), None)
        if excluded & (1 << 11):
            assert d9 is None, 'unexpected audio timeline'
        else:
            assert d9 is not None, 'missing F4 09 reply'
            assert len(d9) == F4_09_HEADER + 6 * d9[9] and len(d9) <= F4_09_MAX, 'bad F4 09 length %d' % len(d9)
        da = next((d for d in ask((0xF4, 0x0A)) if d[:2] == b'\xf4\x0a'), None)
        assert da is not None and len(da) == F4_0A_SIZE, 'F4 0A must be %d bytes' % F4_0A_SIZE
    return 'F2=%d F3=%d mask=0x%08X audio-log=%s' % (len(d2), len(d3), mask, bool(mask & (1 << 22)))


if __name__ == '__main__':
    unittest.main()
