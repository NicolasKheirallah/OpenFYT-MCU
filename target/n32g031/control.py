"""Watch, control and update the head-unit controller from a computer.

    python3 control.py PORT watch
    python3 control.py PORT report
    python3 control.py PORT set brightness 40
    python3 control.py PORT install Stm32ud.bin --original ORIGINAL_Stm32ud.bin

PORT is a 3.3 V serial adapter in place of the head unit's processor, for example
/dev/cu.usbserial-1, or sim:openfyt.bin to use the built image in the machine model.
Nothing here has been used on a physical board. Bench use only. See README.md.
"""
import argparse
import json
import os
import select
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import presets  # noqa: E402
from build import CHECK_AT, CHECK_END, MAGIC
from update import Updater, UpdateError, blocks_of, frame, frames  # noqa: E402

SETTINGS = {                                     # Name: command, allowed values, reply.
    # Supplies of the LCD panel, not brightness and not sound. A wrong value can spoil the picture.
    'panel-vcom': (b'\x0b\x03', range(101), b'\x0b\x04'),
    'panel-avdd': (b'\x0b\x05', range(4), b'\x0b\x06'),
}
KEEP_ALIVE = b'\x01\xaa\x60'
EVENTS = {
    b'\x01\0\0\x31': 'ignition on', b'\x01\0\0\x32': 'ignition off',
    b'\x01\0\x23\x03': 'reverse on', b'\x01\0\x23\x02': 'reverse off',
    b'\x01\0\0\x02': 'user muted', b'\x01\0\0\x03': 'user mute cleared',
    b'\x01\0\x12\0': 'panel line off', b'\x01\0\x89\x53': 'asks the host to suspend',
}
STORAGE = ('empty', 'ok', 'failed', 'other version kept', 'imported from original', 'set by the image')   # StoreStatus in app/store.h


MUTE_BITS = ('user_or_host', 'temporary', 'crank', 'reverse', 'amp_warming', 'amp_stopping',
             'power_or_host_down', 'unmute_lag')
AUDIO_FLAGS = ('user_muted', 'waiting_host', 'pa13_released', 'host_silent', 'beep_enabled',
               'amp_saved', 'explicit_off', 'amp_released')
AMP_PHASES = ('off', 'pending', 'warming', 'on', 'stopping', 'inhibited')
PA13_CAUSES = ('clear', 'debug', 'power_or_dip', 'host', 'startup', 'temporary', 'source',
               'pulse', 'reverse', 'dip_recovery')
MUTE_MORE = ('dsp_gate', 'source_change', 'reverse_lag', 'buzzer_active')
DSP_STATES = ('held', 'settling', 'ready', 'route_lost')
PINS = ('low', 'high', 'released')
POWER = ('off', 'supply', 'host', 'run', 'ask', 'confirm', 'settle', 'suspend', 'sleep', 'deep', 'wake')
SAVES = ('clean', 'pending', 'save_failed')
TRACE = {0: ('power', POWER), 1: ('acc', None), 2: ('low_supply', None), 3: ('crank', None), 4: ('reverse', None),
         5: ('host_ready', None), 6: ('source', hex), 7: ('standby', None), 8: ('user_mute', None),
         9: ('mute_causes', MUTE_BITS), 10: ('more_causes', MUTE_MORE), 11: ('PB6', PINS), 12: ('PA13', PINS),
         13: ('PA13_cause', PA13_CAUSES), 14: ('amp_state', AMP_PHASES), 15: ('PB13', PINS), 16: ('panel_avdd', None),
         17: ('buzzer', None), 32: ('amp_request', None), 33: ('amp_request_refused', None)}
# AudioOptions in app/core.h: shared with presets.py; the seven source slots come first.
SOURCE_SLOTS = presets.GAIN_SLOTS
AUDIO_FIELDS = (('call_gain', 4), ('reverse_gain', 4), *presets.AUDIO)
AUDIO_SIZE = 2 * SOURCE_SLOTS + len(AUDIO_FIELDS) + 1
CAN_PROFILES = ('auto', '2E(Raise/XP)', '5AA5(Hiworld)', 'AA55[len,type]', 'AA55[type,len]',
                '55AA[len,type]', '55AA[type,len]', 'FD/FC/FE', 'raw', 'SLCAN',
                'A55A(RevHiworld)', 'STX..ETX', 'BinCAN-FD')
CAN_UART_MODES = tuple(mode.upper() for mode in presets.UART_MODES)
BUS_ERR_CLASSES = ('ovf', 'ore', 'fe', 'ne')
IPM_STATES = ('off', 'starting', 'running', 'cranking', 'retained_accessory', 'suspend_pending',
              'fast_sleep', 'deep_sleep', 'low_battery_shutdown', 'wake', 'fault_recovery')
PWR_PROFILES = presets.PROFILES
WAKE_REASONS = ('none', 'power_on', 'ignition', 'can_valid', 'watchdog', 'unexpected')
SHUT_REASONS = ('none', 'acc_timeout', 'rap_door', 'immediate', 'fast_sleep_exp', 'max_park',
                'low_batt', 'android_timeout', 'host_soft', 'wake_loop', 'fault')
_POWER_QUERIES = {
    'power-caps': 0, 'power-policy': 1, 'power-status': 4, 'power-voltage': 5,
    'power-stats': 6, 'power-history': 7, 'power-cal-read': 9, 'power-timers': 12,
}


def _can_crc_ok(body, got):
    s = sum(body) & 0xFF
    xr = 0
    for b in body:
        xr ^= b
    return got in ((s - 1) & 0xFF, s, xr, (~s) & 0xFF)


def decode_can_frame(data):
    """Best-effort human-readable decode of any supported FYT CAN-box or SLCAN payload."""
    if not data:
        return ''
    if len(data) == 1 and data[0] in (0xFF, 0xF0, 0xF1, 0xF2, 0xF3, 0xFC):
        return {0xFF: 'ACK(FF)', 0xF0: 'NACK_CRC(F0)', 0xF1: 'NACK(F1)',
                0xF2: 'NACK(F2)', 0xF3: 'NACK_BUSY(F3)', 0xFC: 'NACK(FC)'}[data[0]]
    if len(data) >= 4 and data[0] == 0x2E and data[2] + 4 == len(data):
        ok = data[-1] == (~sum(data[1:-1]) & 0xFF)
        return '2E type=0x%02X len=%d data=%s crc=%s' % (
            data[1], data[2], data[3:-1].hex(' '), 'ok' if ok else 'BAD')
    if len(data) >= 5 and data[:2] in (b'\x5a\xa5', b'\xa5\x5a', b'\xaa\x55', b'\x55\xaa'):
        tag = data[:2].hex().upper()
        ok = _can_crc_ok(data[2:-1], data[-1])
        if data[2] + 5 == len(data):
            return '%s type=0x%02X len=%d data=%s crc=%s' % (
                tag, data[3], data[2], data[4:-1].hex(' '), 'ok' if ok else 'BAD')
        if data[3] + 5 == len(data):
            return '%s[TL] type=0x%02X len=%d data=%s crc=%s' % (
                tag, data[2], data[3], data[4:-1].hex(' '), 'ok' if ok else 'BAD')
    if len(data) >= 4 and data[0] >= 0xFC:
        if data[1] + 1 == len(data):
            ok = _can_crc_ok(data[1:-1], data[-1])
            return '%02X type=0x%02X len=%d data=%s crc=%s' % (
                data[0], data[2], len(data) - 4, data[3:-1].hex(' '), 'ok' if ok else 'BAD')
        if data[1] >= 3 and data[1] + 2 == len(data):
            s1 = sum(data[1:data[1]]) & 0xFFFF
            s0 = (s1 + data[0]) & 0xFFFF
            got = int.from_bytes(data[data[1]:data[1] + 2], 'big')
            ok = got in (s1, s0)
            return '%02X16 type=0x%02X len=%d data=%s crc16=%s' % (
                data[0], data[2], len(data) - 5, data[3:data[1]].hex(' '), 'ok' if ok else 'BAD')
    if len(data) >= 3 and data[0] == 0x02 and data[-1] == 0x03:
        return 'STX type=0x%02X data=%s' % (data[1], data[2:-1].hex(' '))
    if len(data) >= 6 and data[-1] == 0x0D and data[0] in (ord('t'), ord('T'), ord('r'), ord('R')):
        try:
            line = data[:-1].decode('ascii')
            return 'SLCAN ' + line
        except UnicodeDecodeError:
            pass
    return ''


def pack_can_frame(fmt, raw):
    """Wrap raw bytes (type + payload) into a checksummed CAN-box frame."""
    if fmt == 'raw':
        return raw
    if fmt == '2e':
        if len(raw) < 1:
            raise ValueError('2e requires at least a type byte')
        body = bytes([raw[0], len(raw) - 1]) + raw[1:]
        return bytes([0x2E]) + body + bytes([~sum(body) & 0xFF])
    if fmt in ('5aa5', 'aa55'):
        if len(raw) < 1:
            raise ValueError('%s requires at least a type byte' % fmt)
        hdr = b'\x5a\xa5' if fmt == '5aa5' else b'\xaa\x55'
        body = bytes([len(raw) - 1, raw[0]]) + raw[1:]
        return hdr + body + bytes([(sum(body) - 1) & 0xFF])
    raise ValueError('unknown format: ' + fmt)


def bits(mask, names):
    return '|'.join(name for i, name in enumerate(names) if mask & (1 << i)) or 'none'


def label(value, names):
    return names[value] if value < len(names) else 'unknown(%d)' % value


def audio_diag(payload):
    flags = payload[58] if len(payload) >= 68 else 0
    pa13 = 'released' if flags & 4 else 'MUTE' if payload[13] & 8 else 'low'
    text = ' audio(panel_avdd=%d mute_mask=0x%02X causes=%s pa13=%s' % (
        payload[56], payload[57], bits(payload[57], MUTE_BITS), pa13)
    if len(payload) >= 68:
        text += (' flags=%s amp_state=%s source=0x%02X standby=%d amp_remaining=%dms '
                 'pa13_remaining=%dms pa13_cause=%s settings=%s') % (
            bits(flags, AUDIO_FLAGS), label(payload[59], AMP_PHASES), payload[60], payload[61],
            int.from_bytes(payload[62:64], 'big'), int.from_bytes(payload[64:66], 'big'),
            label(payload[66], PA13_CAUSES), label(payload[67], SAVES))
    if len(payload) >= 70:
        text += ' more=%s' % bits(payload[69], MUTE_MORE)
        dsp = (payload[69] >> 4) & 3
        if dsp or (payload[69] & 1):
            text += ' dsp_state=%s' % DSP_STATES[dsp]
    return text + ')'


def trace_entries(payload):
    """The entries of an F4 09 reply as (milliseconds, signal, value)."""
    if payload[:3] != b'\xf4\x09\x01' or len(payload) < 10 or len(payload) != 10 + 6 * payload[9]:
        raise ValueError('Unexpected audio trace')
    return [(int.from_bytes(payload[i:i + 4], 'big'), payload[i + 4], payload[i + 5]) for i in range(10, len(payload), 6)]


def trace_text(signal, value):
    name, meaning = TRACE.get(signal, ('signal_%d' % signal, None))
    if signal in (9, 10):
        return '%s %s' % (name, bits(value, meaning))
    if meaning is hex:
        return '%s 0x%02X' % (name, value)
    return '%s %s' % (name, label(value, meaning) if meaning else value)


def audio_stats(payload):
    number = lambda at, size: int.from_bytes(payload[at:at + size], 'big')  # noqa: E731
    return {'amp_starts': number(3, 2), 'amp_stops': number(5, 2), 'amp_requests_refused': number(7, 2),
            'crank_mutes': number(9, 2), 'panel_avdd_changes': number(11, 2), 'amp_on_seconds': number(13, 4),
            'muted_now_ms': number(17, 4), 'longest_mute_ms': number(21, 4), 'lowest_supply_adc': payload[25],
            'lowest_supply_at_amp_start_adc': payload[26], 'panel_avdd': payload[27],
            'amp_on_for_ms': number(29, 4), 'source': payload[33], 'standby': payload[34]}


def audio_fields(values):
    slots = [{'source': values[2 * i], 'gain': values[2 * i + 1] - 1} for i in range(SOURCE_SLOTS) if values[2 * i + 1]]
    fields = {name: values[2 * SOURCE_SLOTS + i] for i, (name, _) in enumerate(AUDIO_FIELDS)}
    for name in ('call_gain', 'reverse_gain'):
        fields[name] = fields[name] - 1 if fields[name] else None
    fields['flags'] &= 7
    return {'source_gain': slots, **fields}


def audio_bytes(fields):
    """The opposite of audio_fields. Missing names are as the original."""
    unknown = set(fields) - {'source_gain', *(name for name, _ in AUDIO_FIELDS)}
    if unknown:
        raise ValueError('Unknown audio option: ' + ', '.join(sorted(unknown)))
    slots = fields.get('source_gain', [])
    if len(slots) > SOURCE_SLOTS:
        raise ValueError('At most %d sources can have their own gain' % SOURCE_SLOTS)
    values = []
    for slot in slots:
        if not 0 <= slot['source'] <= 255 or not 0 <= slot['gain'] <= 3:
            raise ValueError('Source 0..255 and gain 0..3')
        values += [slot['source'], slot['gain'] + 1]
    values += [0] * (2 * SOURCE_SLOTS - len(values))
    for name, limit in AUDIO_FIELDS:
        value = fields.get(name)
        if name in ('call_gain', 'reverse_gain'):
            value = 0 if value is None else value + 1
            if fields.get(name) is not None and value < 1:
                raise ValueError('%s: 0..3' % name)
        value = value or 0
        if type(value) is not int or not 0 <= value <= limit:
            raise ValueError('%s: 0..%d' % (name, limit))
        values.append(value)
    return bytes(values + [0])


def why_silent(payload):
    """Plain sentences for everything that keeps the sound off, from an F2 reply."""
    if len(payload) < 68:
        return ['This firmware does not report the audio state.']
    cause, flags = payload[57], payload[58]
    more = payload[69] if len(payload) >= 70 else 0
    text = []
    if flags & 1:
        text.append('The user mute is on.')
    if flags & 2:
        text.append('Waiting for Android after a start or an ignition return.')
    for bit, words in ((2, 'Android asked for a short mute (01 AA 71).'), (4, 'The supply dipped, as when cranking.'),
                       (16, 'The amplifier is warming up.'), (32, 'The amplifier is about to be switched off.'),
                       (64, 'The ignition, the supply or Android is not up.')):
        if cause & bit:
            text.append(words)
    if cause & 8:
        text.append('The mute after reverse still runs.' if more & 4 else 'Reverse is engaged and set to mute.')
    if more & 1:
        dsp = (payload[69] >> 4) & 3 if len(payload) > 69 else 0
        text.append({3: 'The DSP audio route was lost; waiting for a matching release.',
                     1: 'The DSP audio route is settling or waiting for its preamp mute.',
                     2: 'The DSP route is ready; waiting for amplifier and unmute timing.',
                     0: 'The DSP audio gate is held or has no route heartbeat.'}[dsp])
    if more & 2:
        text.append('The source just changed.')
    if cause & 128 and not more & 2:
        text.append('The unmute delay still runs.')
    if payload[13] & 8:
        text.append('The second mute, PA13, is on. Cause: %s.' % label(payload[66], PA13_CAUSES).replace('_', ' '))
    elif flags & 4:
        text.append('PA13 is not driven yet, so its level depends on the board.')
    if payload[59] != 3:
        text.append('The amplifier output is %s. That matters only if an amplifier is wired to it.' % label(payload[59], AMP_PHASES))
    return text or ['The controller has nothing muted and the amplifier output is on. Look at the Android volume, '
                    'the source, the wiring and the amplifier.']


def describe(payload):
    """One line of text for a payload from the controller. Unknown ones stay hexadecimal."""
    text = EVENTS.get(payload)
    if payload[:2] == b'\xf0\x01' and len(payload) in (19, 23):
        h = report(payload)
        text = ('OpenFYT up %(uptime)d s, %(boots)d starts, %(faults)d faults, storage %(storage)s, '
                '%(stack_free)d bytes of stack free, %(dropped)d frames dropped, %(bad)d damaged') % h
        if 'trial' in h:
            text += ', ' + h['trial']
    elif payload[:2] == b'\x0b\x04' and len(payload) == 3:
        text = 'panel VCOM %d%%' % payload[2]
    elif payload[:2] == b'\x0b\x06' and len(payload) == 3:
        text = 'panel AVDD step %d' % payload[2]
    elif payload[:1] == b'\x34' and len(payload) == 3:
        kind = {1: 'short', 2: 'long', 3: 'double-click'}.get(payload[2], str(payload[2]))
        text = 'key %d %s' % (payload[1], kind)
    elif payload[:2] == b'\xf1\x00' and len(payload) >= 26:
        p = payload[2:]
        bus_sum = ('sum-1', 'unchecked', 'sum', 'xor', '~sum')[p[21]] if p[21] < 5 else str(p[21])
        text = ('policy low=%d/%d crank=%.1fs grace=%ds fan=%d/%dC mute_lead=%s unmute_lag=%s floor=%d%% fade=%dms '
                'tol=%d dbl=%.1fs rgb=%d,%d,%d(%d%%) flags=0x%02X amp=%.1f/%.1fs tmute_pb6=%dms tmute_pa13=%dms beep=%dms '
                'bus_sum=%s failsafe=%ds overtemp=%dC') % (
            p[0] or 64, p[1] or 70, (p[2] or 5) / 10, p[3] or 30, p[4], p[5],
            '%.1fs' % (p[6] / 10) if p[6] else 'stock',
            '%.1fs' % (p[7] / 10) if p[7] else 'stock(0.9s,immediate_on_alive)',
            p[8], p[9] * 10, p[10] or 25, p[11] / 10,
            p[12], p[13], p[14], p[15], p[16], p[17] / 10, p[18] / 10, (p[19] or 29) * 100,
            (p[19] or 29) * 100 + 2050, (p[20] or 6) * 10, bus_sum, p[22] or 60, p[23])
    elif payload[:2] == b'\xf1\x06' and len(payload) == 5:
        text = 'vehicle flags=0x%02X speed=%dkmh illum=%d%%' % (payload[2], payload[3], payload[4])
    elif payload[:2] == b'\xf1\x01' and len(payload) == 4:
        text = 'policy[%d] = %d' % (payload[2], payload[3])
    elif payload[:2] == b'\xf1\x02' and len(payload) == 4:
        text = 'soc temp %d C, fan %s' % (payload[2], 'ON' if payload[3] else 'OFF')
    elif payload[:2] == b'\xf1\x03' and len(payload) == 6:
        text = 'rgb (%d,%d,%d) night %d%%' % tuple(payload[2:6])
    elif payload[:2] == b'\xf1\x05' and len(payload) == 3 and payload[2] < 2:
        text = 'user muted' if payload[2] else 'user mute cleared'
    elif payload[:2] == b'\xf2\x01' and len(payload) >= 19:
        bus_err = int.from_bytes(payload[17:19], 'big')
        dig_out = payload[14]
        text = ('diag supply=%d light=%d panel=%d,%d knob=%d steer=%s in=0x%02X out=0x%02X '
                'unmute=%s amp=%s ant=%s bl=%d%% temp=%dC bus_err=%d') % (
            payload[2], payload[3], payload[4], payload[5], payload[6],
            ','.join(str(x) for x in payload[7:13]), payload[13], dig_out,
            'ON' if dig_out & 32 else 'MUTE', 'released' if len(payload) >= 68 and payload[58] & 128 else 'ON' if dig_out & 64 else 'OFF', 'ON' if dig_out & 128 else 'OFF',
            payload[15], payload[16], bus_err)
        if len(payload) >= 29:
            rx_b = int.from_bytes(payload[19:21], 'big')
            tx_b = int.from_bytes(payload[21:23], 'big')
            baud = int.from_bytes(payload[27:29], 'big') * 100
            text += ' can(rx=%d tx=%d ore=%d fe=%d ne=%d ovf=%d baud=%d)' % (
                rx_b, tx_b, payload[23], payload[24], payload[25], payload[26], baud)
        if len(payload) >= 56:
            number = lambda at, size: int.from_bytes(payload[at:at + size], 'big')
            rx_tot, q_tot, sent_tot = number(37, 4), number(41, 4), number(45, 4)
            ore, fe, ne, ovf = number(29, 2), number(31, 2), number(33, 2), number(35, 2)
            rdrop, tdrop, dmg = number(49, 2), number(51, 2), number(53, 2)
            tx_pin = bool(payload[55])
            if bus_err or ovf or rdrop or tdrop or dmg:
                link_st = 'fault'
            elif not tx_pin and q_tot:
                link_st = 'tx_pin_off'
            elif rx_tot == 0:
                link_st = 'no_data'
            elif q_tot == 0:
                link_st = 'android_silent'
            else:
                link_st = 'active'
            text += (' can_total(rx=%d queued=%d sent=%d ore=%d fe=%d ne=%d ovf=%d '
                     'rx_dropped=%d tx_dropped=%d damaged=%d tx_pin=%s link=%s)') % (
                rx_tot, q_tot, sent_tot, ore, fe, ne, ovf,
                rdrop, tdrop, dmg, 'on' if tx_pin else 'off', link_st)
        if len(payload) >= 58:
            text += audio_diag(payload)
    elif payload[:2] == bytes([244, 5]) and len(payload) >= 21:
        text = 'image=%s reset=%02x ipsr=%d sp=%s uart=%d/%d/%d fan=%s hot=%d save_errors=%d' % (
            payload[2:6].hex(), payload[6], payload[7], payload[8:12].hex(),
            *(int.from_bytes(payload[i:i+2], 'big') for i in (12, 14, 16)),
            {0:'manual', 1:'auto', 2:'fail-safe'}.get(payload[18], '?'), payload[19], payload[20])
        if len(payload) >= 23:
            text += ' saves=%d' % int.from_bytes(payload[21:23], 'big')
    elif payload[:2] in (bytes([243, 1]), bytes([243, 2])) and len(payload) >= 13:
        pc = int.from_bytes(payload[2:6], 'big')
        lr = int.from_bytes(payload[6:10], 'big')
        bus_err = int.from_bytes(payload[10:12], 'big')
        count = payload[12]
        names = {1: 'boot', 2: 'acc_on', 3: 'acc_off', 4: 'low_v', 5: 'sleep',
                 6: 'wake', 7: 'restart', 8: 'fan_on', 9: 'fan_off', 10: 'bl', 11: 'bus_err',
                 12: 'crank_mute', 13: 'amp', 14: 'mute', 15: 'overtemp', 16: 'bus_lost', 17: 'bus_baud',
                 18: 'bus_drop', 19: 'bus_bad', 20: 'deep', 21: 'wake_refused'}
        evts = []
        for i in range(count):
            width = 6 if payload[1] == 2 else 4
            off = 13 + width * i
            if off + width <= len(payload):
                up_s = int.from_bytes(payload[off:off + width - 2], 'big')
                off += width - 4
                code = payload[off + 2]
                arg = payload[off + 3]
                detail = str(arg)
                if code == 11:
                    detail = '%s:%d' % (label(arg >> 6, BUS_ERR_CLASSES), arg & 0x3F)
                elif code == 13:
                    detail = label(arg, ('host_off', 'on', 'power_off'))
                elif code == 14:
                    detail = bits(arg, MUTE_BITS) if arg else 'PB6_high'
                elif code == 18:
                    detail = '%s:%d' % ('tx' if arg & 0x80 else 'rx', arg & 0x7F)
                elif code == 19:
                    detail = 'bad:%d' % arg
                elif code == 6 and arg:
                    detail = label(arg, WAKE_REASONS)
                elif code in (5, 20, 21) and arg:
                    detail = label(arg, SHUT_REASONS)
                evts.append('%ds:%s(%s)' % (up_s, names.get(code, 'e%d' % code), detail))
        text = 'blackbox fault_pc=0x%08X fault_lr=0x%08X bus_err=%d events=%d [%s]' % (
            pc, lr, bus_err, count, ', '.join(evts))
    elif payload[:2] == b'\xf4\x02' and len(payload) >= 6:
        mask = int.from_bytes(payload[2:6], 'big')
        ver = payload[6:].decode('ascii', 'replace')
        text = 'features=0x%08X %s' % (mask, ver)
    elif payload[:3] == b'\xf4\x09\x01' and len(payload) >= 10 and len(payload) == 10 + 6 * payload[9]:
        text = 'audio trace, %d entries' % payload[9]
    elif payload[:3] == b'\xf4\x0a\x01' and len(payload) == 35:
        text = 'audio statistics ' + ' '.join('%s=%s' % item for item in audio_stats(payload).items())
    elif payload[:2] == b'\xf4\x0b' and len(payload) == 2 + AUDIO_SIZE:
        text = 'audio options ' + json.dumps(audio_fields(payload[2:]))
    elif payload[:2] == b'\xf4\x0c' and len(payload) == 3:
        text = 'audio options ' + ('refused' if payload[2] else 'accepted')
    elif payload == b'\xf4\x03\x00':
        text = 'CAN-box counters cleared'
    elif payload[:2] == b'\xf5\x00' and len(payload) >= 56:
        n = lambda at, sz: int.from_bytes(payload[at:at + sz], 'big')
        text = ('can_status proto=%02X%02X opt=%d hw_baud=%d req_baud=%d hold=%d prof=%s det=%s uart=%s '
                'auto_ack=%dms flags=0x%02X st=0x%02X frames(rx=%d tx=%d) auto_acks=%d drop_rx_b=%d '
                'swd_drop=%d dedup=%d filt=%d hwm(dma=%d tx=%d) age(rx=%dms valid=%dms) last(%dB)=%s') % (
            payload[2], payload[3], payload[4], n(5, 4), n(9, 4), payload[13],
            label(payload[14], CAN_PROFILES), label(payload[15], CAN_PROFILES), label(payload[16], CAN_UART_MODES),
            payload[17], payload[18], payload[19], n(20, 4), n(24, 4), n(28, 2), n(30, 2),
            n(32, 2), n(34, 2), n(36, 2), n(38, 2), n(40, 2), n(42, 2), n(44, 2),
            payload[46], payload[47:55].hex(' '))
    elif payload[:2] == b'\xf5\x01' and len(payload) >= 6:
        d = 'TX' if payload[2] else 'RX'
        ts = int.from_bytes(payload[3:5], 'big')
        dec = decode_can_frame(payload[6:])
        text = 'can_tap %s t=%dms flags=0x%02X %s' % (d, ts, payload[5], dec or payload[6:].hex(' '))
    elif payload[:2] == b'\xf5\x08' and len(payload) >= 8:
        st = ('idle', 'probing', 'locked', 'failed')[payload[2]] if payload[2] < 4 else str(payload[2])
        b = int.from_bytes(payload[3:7], 'big')
        text = 'can_autobaud state=%s baud=%d det=%s' % (st, b, label(payload[7], CAN_PROFILES))
    elif payload[:2] == b'\xf6\x00' and len(payload) >= 10:
        caps = int.from_bytes(payload[5:9], 'big')
        text = 'power_caps proto=%d policy_ver=%d size=%d caps=0x%08X max_prof=%d hist=%d' % (
            payload[2], payload[3], payload[4], caps, payload[9], payload[10] if len(payload) > 10 else 0)
    elif payload[:2] == b'\xf6\x01' and len(payload) == 38:
        p = payload[2:]
        rap_s = int.from_bytes(p[4:6], 'little')
        fast_m = int.from_bytes(p[8:10], 'little')
        text = 'power_policy ver=%d prof=%s flags=0x%02X sleep_mode=%d rap=%ds fast=%dm max_park=%dh sleep_adc=%ds cal=%d' % (
            p[0], label(p[1], PWR_PROFILES), p[2], p[3], rap_s, fast_m, p[10], p[11], p[30] & 1)
    elif payload[:2] == b'\xf6\x04' and len(payload) >= 18:
        mv = int.from_bytes(payload[14:16], 'big')
        tr = payload[16] - 256 if payload[16] >= 128 else payload[16]
        text = ('power_status state=%s prev=%s raw=%s prof=%s live=0x%02X wake=%s shut=%s '
                'acc=%d door=%d adc=%d/%d mv=%d trend=%+d cal=%d') % (
            label(payload[3], IPM_STATES), label(payload[4], IPM_STATES), label(payload[5], POWER),
            label(payload[6], PWR_PROFILES), payload[7], label(payload[8], WAKE_REASONS),
            label(payload[9], SHUT_REASONS), payload[10], payload[11], payload[12], payload[13], mv, tr, payload[17])
    elif payload[:2] == b'\xf6\x05' and len(payload) >= 23:
        n2 = lambda i: int.from_bytes(payload[i:i + 2], 'big')
        tr = payload[16] - 256 if payload[16] >= 128 else payload[16]
        text = ('power_voltage adc(raw=%d filt=%d min=%d max=%d crank=%d) '
                'mv(now=%d min=%d max=%d crank=%d) trend=%+d cal=%d fault=%d(%d) low_evts=%d') % (
            payload[3], payload[4], payload[5], payload[6], payload[7],
            n2(8), n2(10), n2(12), n2(14), tr, payload[17], payload[18], n2(19), n2(21))
    elif payload[:2] == b'\xf6\x06' and len(payload) >= 69:
        n2 = lambda i: int.from_bytes(payload[i:i + 2], 'big')
        n4 = lambda i: int.from_bytes(payload[i:i + 4], 'big')
        text = ('power_stats ig=%d door=%d cranks=%d(%d/%dms) susp(ack=%dms fail=%d) '
                'unexp_wakes=%d wake_loops=%d park=%ds') % (
            n2(3), n2(5), n2(7), n2(9), n2(11), n2(13), n2(15), n2(17), n2(19), n4(21))
    elif payload[:2] == b'\xf6\x07' and len(payload) >= 4:
        cnt = payload[3]
        items = []
        for i in range(cnt):
            o = 4 + i * 8
            if o + 8 <= len(payload):
                up = int.from_bytes(payload[o:o + 4], 'big')
                k, r, st, adc = payload[o + 4], payload[o + 5], payload[o + 6], payload[o + 7]
                rname = label(r, WAKE_REASONS if k == 1 else SHUT_REASONS)
                items.append('%ds:%s(%s,st=%s,adc=%d)' % (up, 'wake' if k == 1 else 'shut', rname, label(st, IPM_STATES), adc))
        text = 'power_history count=%d [%s]' % (cnt, ', '.join(items))
    elif payload[:2] == b'\xf6\x08' and len(payload) == 3:
        text = 'power_profile %s' % label(payload[2], PWR_PROFILES)
    elif payload[:2] == b'\xf6\x09' and len(payload) >= 15:
        n2 = lambda i: int.from_bytes(payload[i:i + 2], 'big')
        off = int.from_bytes(payload[6:8], 'big', signed=True)
        text = 'power_cal valid=%d scale=%d offset=%+dmV shut=%dmV rec=%dmV adc=%d mv=%d' % (
            payload[3], n2(4), off, n2(8), n2(10), payload[12], n2(13))
    elif payload[:2] == b'\xf6\x0a' and len(payload) == 3:
        text = 'power_cal %s' % ({0: 'committed', 2: 'armed'}.get(payload[2], str(payload[2])))
    elif payload[:2] == b'\xf6\x0b' and len(payload) == 3:
        text = 'power_policy reset to stock'
    elif payload[:2] == b'\xf6\x02' and len(payload) == 4:
        text = 'power_policy[%d] = %d' % (payload[2], payload[3])
    elif payload[:2] == b'\xf6\x03' and len(payload) == 3:
        text = 'power_policy written'
    elif payload[:2] == b'\xf6\x0c' and len(payload) >= 27:
        n4 = lambda i: int.from_bytes(payload[i:i + 4], 'big')
        n2 = lambda i: int.from_bytes(payload[i:i + 2], 'big')
        text = 'power_timers state=%s rap=%dms susp=%dms sleep=%dms park_rem=%ds crank=%dms lock=%dms pend=0x%02X' % (
            label(payload[3], IPM_STATES), n4(4), n4(8), n4(12), n4(16), n2(20), n4(22), payload[26])
    elif payload[:2] == b'\xf6\xff' and len(payload) == 4:
        errs = ('none', 'bad_len', 'out_of_range', 'arm_required', 'blocked_moving', 'uncalibrated')
        text = 'power_error sub=0x%02X err=%s(%d)' % (payload[2], label(payload[3], errs), payload[3])
    elif payload[:1] == b'\xea' and len(payload) == 3:
        text = 'bootloader status %04X' % int.from_bytes(payload[1:], 'big')
    elif payload[:1] == b'\xe9':
        dec = decode_can_frame(payload[1:])
        text = 'vehicle adapter: ' + (dec if dec else payload[1:].hex(' '))
    return payload.hex(' ') + ('   ' + text if text else '')


def trial(state, spent, limit, fallbacks):
    """Trial mode of the installed image. See app/trial.h."""
    text = 'image confirmed'
    if state & 0x7F != 1:
        text = 'image on trial, %d of %d slices used, %d hand-overs' % (spent, limit, fallbacks)
    return text + (', not stored' if state & 0x80 else '')


def report(payload):
    number = lambda at, size: int.from_bytes(payload[at:at + size], 'big')  # noqa: E731
    more = {'trial': trial(*payload[19:23])} if len(payload) >= 23 else {}
    return {**more, 'cause': payload[2], 'storage': STORAGE[payload[3]] if payload[3] < len(STORAGE) else payload[3],
            'power': payload[4], 'boots': number(5, 2), 'faults': number(7, 2), 'stack_free': number(9, 2),
            'uptime': number(11, 4), 'dropped': number(15, 2), 'bad': number(17, 2)}


class Serial:
    def __init__(self, path):
        import termios
        self.fd = os.open(path, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
        try:
            mode = termios.tcgetattr(self.fd)
            mode[0] = mode[1] = mode[3] = 0
            mode[2] = termios.CS8 | termios.CREAD | termios.CLOCAL
            mode[4] = mode[5] = termios.B115200
            termios.tcsetattr(self.fd, termios.TCSANOW, mode)
            termios.tcflush(self.fd, termios.TCIOFLUSH)
        except BaseException:
            os.close(self.fd)
            raise

    def exchange(self, data, ms):
        """Send data, then return what arrives, waiting at most ms for the first bytes."""
        while data:
            if not select.select([], [self.fd], [], 2)[1]:
                raise OSError('serial port does not accept data')
            data = data[os.write(self.fd, data):]
        if not select.select([self.fd], [], [], ms / 1000)[0]:
            return b''
        got = os.read(self.fd, 4096)
        if not got:
            raise OSError('serial port closed')
        return got

    def now(self):
        return time.monotonic()

    def close(self):
        os.close(self.fd)


class Simulated:
    def __init__(self, image, flash=None):
        sys.path.insert(0, str(Path(__file__).resolve().parent / 'tests'))
        import rig
        self.machine = rig.ready(rig.Machine(flash or rig.standalone(Path(image).read_bytes())))
        self.machine.take()

    def exchange(self, data, ms):
        self.machine.host(data)
        for _ in range(max(1, ms // 5)):
            self.machine.run(5)
            data = bytes(self.machine.sent)
            if frames(data)[0]:                  # A frame that is still arriving goes along. Client joins it.
                self.machine.sent.clear()
                return data
        return b''

    def now(self):
        return self.machine.now / 1000

    def close(self):
        pass


class Client:
    """Request and reply over a link. Keeps the controller from restarting its host."""

    def __init__(self, link):
        self.link, self.received, self.alive = link, b'', None

    def poll(self, data=b'', ms=50):
        if self.alive is None or self.link.now() - self.alive > 2:
            self.alive = self.link.now()
            data += frame(KEEP_ALIVE)
        payloads, self.received = frames(self.received + self.link.exchange(data, ms))
        self.received = self.received[-400:]
        return payloads

    def ask(self, payload, prefix, seconds=1.5):
        end, data = self.link.now() + seconds, frame(payload)
        while self.link.now() < end:
            for reply in self.poll(data):
                if reply[:len(prefix)] == prefix:
                    return reply
            data = b''
        return None


def install(link, update_file, progress=lambda text: None):
    """Update until the bootloader confirms. Safe to repeat after a failure."""
    updater = Updater(update_file)
    data, last, end, asked = updater.start(), None, link.now() + 15, link.now()
    while updater.state not in ('done', 'failed'):
        if link.now() > end:
            raise UpdateError('no progress. The bootloader stays in control, so repeat the installation')
        data = updater.feed(link.exchange(data, 50))
        if data:
            if (updater.state, updater.sent) != last:
                last, end = (updater.state, updater.sent), link.now() + 15
                progress('%s %s of %d' % (updater.state, updater.sent, len(updater.blocks)))
        elif updater.state == 'waiting' and link.now() - asked > 1:
            data, asked = updater.start(), link.now()
    if updater.state == 'failed':
        raise UpdateError(updater.error)
    link.exchange(data, 50)


def verify_install(client, update_file):
    """Check a validated OpenFYT transfer without manually confirming its trial."""
    if update_file[CHECK_AT:CHECK_AT + len(MAGIC)] != MAGIC:
        return 'Transfer finished. Verify the original firmware version after restart.'
    expected = update_file[CHECK_END - 4:CHECK_END][::-1]
    for _ in range(5):
        status = client.ask(b'\xf4\x05', b'\xf4\x05', seconds=1)
        if status and len(status) >= 21:
            if status[2:6] != expected:
                raise UpdateError('transfer finished but a different image is running')
            health = client.ask(b'\xf0', b'\xf0\x01')
            if health and len(health) >= 23:
                return 'Running %s. %s.' % (expected.hex(), trial(*health[19:23]))
    raise UpdateError('transfer finished but boot or trial status could not be verified')


CONFIRM = 'BENCH UNIT'


def policy_snapshot(client):
    reply = client.ask(bytes([241, 0]), bytes([241, 0]))
    if not reply or len(reply) != 26:
        raise ValueError('Cannot read 24-byte policy')
    return list(reply[2:])


def save_policy(path, values):
    with path.open('x') as out:
        json.dump({'schema': 'openfyt.policy/1', 'bytes': values}, out, indent=2)
        out.write('\n')


def policy_action(client, args):
    current = policy_snapshot(client)
    if args.action == 'policy-export':
        save_policy(args.file, current)
        return {'file': str(args.file), 'bytes': current}
    reset = args.action == 'policy-reset'
    if reset:
        desired = [0]*12 + [255]*3 + [0]*9
    else:
        obj = json.loads(args.file.read_text())
        if not isinstance(obj, dict) or obj.get('schema') != 'openfyt.policy/1':
            raise ValueError('Unsupported policy format')
        desired = obj.get('bytes')
        if not isinstance(desired, list) or len(desired) != 24 or any(
                type(x) is not int or not 0 <= x <= 255 for x in desired):
            raise ValueError('Expected 24 unsigned bytes')
    changes = [{'offset': i, 'from': a, 'to': b} for i, (a, b) in enumerate(zip(current, desired)) if a != b]
    result = {'changes': changes, 'applied': False}
    if args.apply and changes:
        save_policy(args.backup, current)
        op, sub = (244, 1) if reset else (241, 4)
        request = bytes([op, sub]) + (b'' if reset else bytes(desired))
        if client.ask(request, bytes([op, sub])) != bytes([op, sub, 0]):
            raise ValueError('No success acknowledgement. Check policy before retrying.')
        if policy_snapshot(client) != desired:
            raise ValueError('Policy read-back mismatch')
        result['applied'] = True
    return result


def audio_options(client):
    reply = client.ask(b'\xf4\x0b', b'\xf4\x0b')
    if not reply or len(reply) != 2 + AUDIO_SIZE:
        raise ValueError('This firmware has no audio options')
    return reply[2:]


def audio_config(client, args):
    """Show, back up or change the audio options. Changes are read back."""
    before = audio_fields(audio_options(client))
    if args.export:
        with args.export.open('x') as out:
            json.dump({'schema': 'openfyt.audio/1', 'options': before}, out, indent=2)
            out.write('\n')
    wanted = dict(before)
    if args.load:
        data = json.loads(args.load.read_text())
        if not isinstance(data, dict) or data.get('schema') != 'openfyt.audio/1' or not isinstance(data.get('options'), dict):
            raise ValueError('Unsupported audio options file')
        wanted = data['options']
    if args.reset:
        wanted = {}
    for item in args.change:
        name, _, value = item.partition('=')
        if name in ('call_gain', 'reverse_gain', 'gain_mute_10ms') or name.startswith('source_gain:'):
            raise ValueError('%s is retired: it controls the panel AVDD pins only in old builds and has no effect now' % name)
        wanted[name] = None if value == 'off' else int(value, 0)
    data = audio_bytes(wanted)
    if audio_fields(data) == before:
        return {'options': before, 'changed': False}
    if client.ask(b'\xf4\x0c' + data, b'\xf4\x0c') != b'\xf4\x0c\0':
        raise ValueError('The controller refused the audio options')
    after = audio_fields(audio_options(client))
    if after != audio_fields(data):
        raise ValueError('Audio options read back differently')
    return {'options': after, 'changed': True}


# PF0 and PF1 are not among these: they select the LCD panel's AVDD supply.
SELF_TEST = (('user mute on', b'\xf1\x05\x01', 'PB6 goes low'), ('user mute off', b'\xf1\x05\x00', 'PB6 goes high after the unmute delay'),
             ('host silence', b'\x01\0\xa2', 'PA13 goes high'), ('host silence ends', b'\x01\0\xa0', 'PA13 goes low'),
             ('amplifier off', b'\x01\0\x56', 'PB13 goes low'), ('amplifier on', b'\x01\0\x57', 'PB13 goes high'),
             ('beep', b'\x01\0\x52', 'one short tone'))


def self_test(client, pause):
    """Switch each sound line in turn, then put back what was set."""
    start = client.ask(b'\xf2', b'\xf2\x01')
    if not start or len(start) < 68:
        raise ValueError('This firmware does not report the audio state')
    try:
        for name, command, expected in SELF_TEST:
            client.poll(frame(command))
            end = client.link.now() + 1.2
            while client.link.now() < end:
                client.poll()
            state = client.ask(b'\xf2', b'\xf2\x01')
            if not state:
                raise ValueError('No answer after "%s"' % name)
            yield {'step': name, 'expected': expected, 'PB6': bool(state[14] & 32), 'PA13': bool(state[13] & 8),
                   'PB13': bool(state[14] & 64)}
            pause(name)
    finally:
        client.poll(frame(bytes([1, 0, 0x57 if start[58] & 32 else 0x56])))
        client.poll(frame(bytes([1, 0, 0xA2 if start[58] & 8 else 0xA0])))
        client.poll(frame(bytes([0xF1, 5, start[58] & 1])))


def ranged_int(low, high, base=10):
    def parse(text):
        try:
            value = int(text, base)
        except ValueError as err:
            raise argparse.ArgumentTypeError(str(err)) from None
        if not low <= value <= high:
            raise argparse.ArgumentTypeError('must be %d..%d' % (low, high))
        return value
    return parse


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--json', action='store_true')
    parser.add_argument('port')
    actions = parser.add_subparsers(dest='action', required=True)
    watch = actions.add_parser('watch', help='print everything the controller sends')
    watch.add_argument('--seconds', type=float)
    watch.add_argument('--jsonl', type=Path, help='write structured JSONL capture to file')
    actions.add_parser('report', help='health of the replacement firmware')
    actions.add_parser('diag', help='live ADC, GPIO and UART2 diagnostics (F2)')
    actions.add_parser('blackbox', help='fault PC/LR and event black-box log (F3)')
    actions.add_parser('features', help='query OpenFYT feature bitmask and version (F4 02)')
    actions.add_parser('can-clear', help='zero the CAN-box counters shown by diag (F4 03)')
    actions.add_parser('can-status', help='extended CAN-box telemetry and config summary (F5 00)')
    actions.add_parser('can-reset', help='reset extended CAN configuration to stock defaults (F5 07)')
    actions.add_parser('can-loopback', help='run USART2 hardware loopback self-test (F5 09)')
    cf = actions.add_parser('can-filter', help='configure CAN traffic-shaping filter slot (F5 05)')
    cf.add_argument('slot', type=ranged_int(0, 7))
    cf.add_argument('type', type=ranged_int(0, 255, 0))
    cf.add_argument('filter_action', metavar='action', type=ranged_int(0, 3), help='0=off, 1=priority, 2=dedup, 3=drop')
    cf.add_argument('--interval', type=ranged_int(0, 255), default=10, help='dedup interval in 0.1 s')
    cr = actions.add_parser('can-rule', help='configure MCU CAN signal/SWC rule slot (F5 06)')
    cr.add_argument('slot', type=ranged_int(0, 5))
    cr.add_argument('profile', type=ranged_int(0, 12))
    cr.add_argument('type', type=ranged_int(0, 255, 0))
    cr.add_argument('offset', type=ranged_int(0, 15))
    cr.add_argument('mask', type=ranged_int(0, 255, 0))
    cr.add_argument('match', type=ranged_int(0, 255, 0))
    cr.add_argument('target', type=ranged_int(0, 7), help='0=off 1=reverse 2=illum 3=handbrake 4=door 5=SWC 6=parking 7=night_panel')
    cr.add_argument('--arg', type=ranged_int(0, 255), default=0)
    cr.add_argument('--flags', type=ranged_int(0, 3), default=0)
    cre = actions.add_parser('can-replay', help='replay 0xE9 frames from a JSONL capture file')
    cre.add_argument('file', type=Path)
    cre.add_argument('--inject', action='store_true', help='inject via F5 02 (RX) instead of sending 0xE9 (TX)')
    cre.add_argument('--limit', type=ranged_int(0, 1000000), default=0, help='max frames to replay (0=all)')
    cre.add_argument('--speed', type=float, default=1.0, help='replay timing multiplier (0=no delay, default 1.0)')
    cre.add_argument('--allow-unknown-dir', action='store_true', help='allow records that omit the dir field')
    cb = actions.add_parser('can-baud', help='set CAN-box USART2 baud rate (0x67, 1200..921600)')
    cb.add_argument('baud', type=ranged_int(1200, 921600))
    cp = actions.add_parser('can-protocol', help='set stored CAN protocol bytes (0x61)')
    cp.add_argument('hi', type=ranged_int(0, 255, 0))
    cp.add_argument('lo', type=ranged_int(0, 255, 0))
    co = actions.add_parser('can-opt', help='set stored CAN option byte (01 7A)')
    co.add_argument('value', type=ranged_int(0, 255, 0))
    cprof = actions.add_parser('can-profile', help='configure CAN profile, UART mode, auto-ACK and flags (F5 04)')
    cprof.add_argument('profile', type=ranged_int(0, 12))
    cprof.add_argument('--uart', type=ranged_int(0, 3), default=0)
    cprof.add_argument('--auto-ack', type=ranged_int(0, 200), default=0)
    cprof.add_argument('--flags', type=ranged_int(0, 63, 0), default=0)
    cprof.add_argument('--silent', type=ranged_int(0, 255), default=0)
    cprof.add_argument('--stuck', type=ranged_int(0, 200), default=0)
    cs = actions.add_parser('can-send', help='send CAN-box payload over 0xE9 with optional framing/checksum')
    cs.add_argument('--format', choices=('raw', '2e', '5aa5', 'aa55'), default='raw')
    cs.add_argument('data', type=bytes.fromhex)
    ci = actions.add_parser('can-inject', help='inject synthetic RX (default) or TX CAN frame (F5 02)')
    ci.add_argument('--tx', action='store_true')
    ci.add_argument('data', type=bytes.fromhex)
    ct = actions.add_parser('can-tap', help='set CAN tap mirror mask (0=off, 1=RX, 2=TX, 3=RX+TX)')
    ct.add_argument('mask', type=int, choices=(0, 1, 2, 3))
    cab = actions.add_parser('can-autobaud', help='start or stop passive CAN auto-baud probe (F5 08)')
    cab.add_argument('--stop', action='store_true')
    cv = actions.add_parser('can-vehicle', help='send host-reported vehicle state bridge (F1 06)')
    cv.add_argument('flags', type=ranged_int(0, 255, 0))
    cv.add_argument('speed', type=ranged_int(0, 255))
    cv.add_argument('illum', type=ranged_int(0, 100))
    actions.add_parser('power-caps', help='query IPM capabilities and protocol version (F6 00)')
    actions.add_parser('power-policy', help='read complete 36-byte PowerPolicy (F6 01)')
    pset = actions.add_parser('power-set', help='update one PowerPolicy byte (F6 02)')
    pset.add_argument('offset', type=ranged_int(0, 35))
    pset.add_argument('value', type=ranged_int(0, 255))
    actions.add_parser('power-status', help='read live IPM power status (F6 04)')
    actions.add_parser('power-voltage', help='read supply voltage diagnostics (F6 05)')
    actions.add_parser('power-stats', help='read IPM power statistics (F6 06)')
    actions.add_parser('power-history', help='read wake and shutdown history (F6 07)')
    pprof = actions.add_parser('power-profile', help='select IPM power profile (F6 08)')
    pprof.add_argument('profile', choices=PWR_PROFILES)
    actions.add_parser('power-cal-read', help='read supply ADC calibration (F6 09)')
    pcal = actions.add_parser('power-cal', help='set or clear supply ADC calibration in maintenance mode (F6 0A)')
    pcal.add_argument('--scale', type=ranged_int(10000, 65535), help='fixed-point scale (mV = adc * scale / 256 + offset, 10000..65535)')
    pcal.add_argument('--offset', type=ranged_int(-5000, 5000), default=0, help='signed offset in mV (-5000..+5000)')
    pcal.add_argument('--clear', action='store_true', help='clear calibration and disable mV thresholds')
    actions.add_parser('power-reset', help='reset PowerPolicy to stock defaults (F6 0B)')
    actions.add_parser('power-timers', help='read active IPM timers and pending transitions (F6 0C)')
    actions.add_parser('status', help='image ID, fault, UART and fan status')
    actions.add_parser('policy-export').add_argument('file', type=Path)
    for name in ('policy-import', 'policy-reset'):
        action = actions.add_parser(name, help='preview changes or apply with a backup')
        if name == 'policy-import':
            action.add_argument('file', type=Path)
        action.add_argument('--apply', action='store_true')
        action.add_argument('--backup', type=Path, help='new file for pre-change policy')
    actions.add_parser('why', help='explain in words what keeps the sound off')
    actions.add_parser('audio-trace', help='recent changes of the sound lines, by the millisecond (F4 09)')
    count = actions.add_parser('audio-stats', help='amplifier and mute counters (F4 0A)')
    count.add_argument('--clear', action='store_true')
    sound = actions.add_parser('audio-config', help='show or change active audio options; retired gain fields are preserved but not editable')
    sound.add_argument('change', nargs='*', help='NAME=VALUE, for example amp_rest_ds=20. off unsets')
    sound.add_argument('--export', type=Path, help='save the present options to a new file')
    sound.add_argument('--load', type=Path, help='start from a saved file')
    sound.add_argument('--reset', action='store_true', help='start from the defaults, which follow the original')
    test = actions.add_parser('audio-test', help='switch each sound line in turn. Bench only')
    test.add_argument('--step', action='store_true', help='wait for Enter after each step')
    test.add_argument('--bench', action='store_true', help='allow audio-test while F5 00 reports a moving vehicle (isolated bench only)')
    cfg = actions.add_parser('config', help='read or set an OpenFYT policy byte (F1)')
    cfg.add_argument('offset', type=int, nargs='?')
    cfg.add_argument('value', type=int, nargs='?')
    tmp = actions.add_parser('temp', help='send SoC temperature in Celsius for thermal fan (F1 02)')
    tmp.add_argument('celsius', type=int)
    rgb = actions.add_parser('rgb', help='set custom RGB button lighting (F1 03, 255=stock fade)')
    rgb.add_argument('r', type=int)
    rgb.add_argument('g', type=int)
    rgb.add_argument('b', type=int)
    rgb.add_argument('--night', type=int, default=100, help='night dim percentage (0-100)')
    change = actions.add_parser('set', help='change a setting')
    change.add_argument('name', choices=SETTINGS)
    change.add_argument('value', type=int)
    raw = actions.add_parser('send', help='send one payload given in hexadecimal')
    raw.add_argument('payload', type=bytes.fromhex)
    put = actions.add_parser('install', help='write an application through the resident bootloader')
    put.add_argument('file', type=Path)
    put.add_argument('--original', type=Path, required=True, help='original update file, needed to go back')
    args = parser.parse_args(argv)
    if getattr(args, 'apply', False) and not args.backup:
        parser.error('--apply requires --backup FILE')
    if args.json and args.action == 'install':
        parser.error('install requires interactive output')
    if args.action == 'watch' and args.seconds is not None and args.seconds < 0:
        parser.error('--seconds must be >= 0')
    if args.action == 'set' and args.value not in SETTINGS[args.name][1]:
        parser.error('value out of range')
    if args.action == 'config' and args.offset is not None:
        if args.value is None or not (0 <= args.offset < 24 and 0 <= args.value <= 255):
            parser.error('config requires offset 0..23 and value 0..255')
    if args.action == 'temp' and not 0 <= args.celsius <= 150:
        parser.error('celsius out of range (0..150)')
    if args.action == 'rgb' and not (all(0 <= v <= 255 for v in (args.r, args.g, args.b)) and 0 <= args.night <= 100):
        parser.error('rgb values 0..255 and --night 0..100')
    if args.action == 'can-replay' and args.speed < 0:
        parser.error('--speed must be >= 0')
    if args.action == 'power-cal' and not args.clear and args.scale is None:
        parser.error('power-cal requires --scale or --clear')
    if args.action == 'can-inject':
        if not 1 <= len(args.data) <= 297:
            parser.error('can-inject payload must have 1 to 297 bytes')
    if args.action == 'power-set':
        if not (0 <= args.offset < 36 and 0 <= args.value <= 255):
            parser.error('power-set requires offset 0..35 and value 0..255')
    if args.action == 'power-cal':
        if args.clear and args.scale is not None:
            parser.error('power-cal --clear cannot be combined with --scale')
        if not args.clear:
            if args.scale is None or not (10000 <= args.scale <= 65535):
                parser.error('power-cal requires --scale 10000..65535 (or --clear)')
            if not (-5000 <= args.offset <= 5000):
                parser.error('power-cal --offset must be -5000..5000')
    if args.action == 'send':
        if not 0 < len(args.payload) <= 300:
            parser.error('payload must have 1 to 300 bytes')
        if args.payload[0] in (0xEB, 0xEC):
            parser.error('update commands are only sent by install')
    if args.action == 'install':
        try:
            new = args.file.read_bytes()
            blocks_of(new)
            blocks_of(args.original.read_bytes())
        except (OSError, UpdateError, ValueError) as error:
            parser.error(str(error))
        print('This replaces the application in the controller. Continue only with a bench unit whose\n'
              'complete flash you have read out and already restored once with a debug probe.')
        try:
            typed = input('Type %s to continue: ' % CONFIRM)
        except EOFError:
            typed = ''
        if typed != CONFIRM:
            print('Nothing sent.')
            return 1
    try:
        link = Simulated(args.port[4:]) if args.port.startswith('sim:') else Serial(args.port)
    except OSError as error:
        parser.error(str(error))
    try:
        client = Client(link)
        if args.action.startswith('policy-'):
            print(json.dumps(policy_action(client, args), indent=None if args.json else 2))
            return 0
        if args.action == 'audio-config':
            print(json.dumps(audio_config(client, args), indent=None if args.json else 2))
            return 0
        if args.action == 'why':
            reply = client.ask(b'\xf2', b'\xf2\x01')
            if not reply:
                raise ValueError('No answer')
            print(json.dumps(why_silent(reply)) if args.json else '\n'.join(why_silent(reply)))
            return 0
        if args.action == 'audio-trace':
            reply = client.ask(b'\xf4\x09', b'\xf4\x09')
            if not reply:
                raise ValueError('This firmware has no audio trace')
            for at, signal, value in trace_entries(reply):
                print(json.dumps({'ms': at, 'signal': signal, 'value': value, 'text': trace_text(signal, value)})
                      if args.json else '%10d ms  %s' % (at, trace_text(signal, value)))
            return 0
        if args.action == 'audio-test':
            if not args.bench:
                status = client.ask(b'\xf5\x00', b'\xf5\x00')
                if status and len(status) >= 20 and status[19] & 16:
                    raise ValueError('Vehicle is moving according to F5 00; stop before testing audio lines (use --bench only on an isolated bench)')
            wait = (lambda name: input('Measured. Enter for the next step: ')) if args.step else (lambda name: None)
            for step in self_test(client, wait):
                print(json.dumps(step) if args.json else '%(step)-18s expected: %(expected)-38s PB6=%(PB6)d PA13=%(PA13)d PB13=%(PB13)d' % step, flush=True)
            return 0
        if args.action == 'watch':
            end = link.now() + args.seconds if args.seconds is not None else None
            log_fh = args.jsonl.open('a', encoding='utf-8') if args.jsonl else None
            try:
                while end is None or link.now() < end:
                    for payload in client.poll():
                        now = link.now()
                        if log_fh is not None:
                            log_fh.write(json.dumps({'time': now, 'hex': payload.hex(), 'payload': list(payload), 'text': describe(payload)}) + '\n')
                            log_fh.flush()
                        print(json.dumps({'time': now, 'payload': list(payload)}) if args.json else '%10.3f  %s' % (now, describe(payload)), flush=True)
            finally:
                if log_fh is not None:
                    log_fh.close()
            return 0
        if args.action == 'install':
            install(link, new, print)
            print(verify_install(client, new))
            return 0
        if args.action == 'send':
            for payload in client.poll(frame(args.payload), 500):
                print(json.dumps({'payload': list(payload)}) if args.json else describe(payload))
            return 0
        if args.action == 'status':
            reply = client.ask(bytes([244, 5]), bytes([244, 5]))
        elif args.action == 'report':
            reply = client.ask(b'\xf0', b'\xf0\x01')
        elif args.action == 'diag':
            reply = client.ask(b'\xf2', b'\xf2\x01')
        elif args.action == 'blackbox':
            reply = client.ask(bytes([243, 2]), bytes([243]))
        elif args.action == 'features':
            reply = client.ask(b'\xf4\x02', b'\xf4\x02')
        elif args.action == 'audio-stats':
            reply = client.ask(b'\xf4\x0a\x01' if args.clear else b'\xf4\x0a', b'\xf4\x0a')
        elif args.action == 'can-clear':
            reply = client.ask(b'\xf4\x03', b'\xf4\x03')
        elif args.action == 'can-status':
            reply = client.ask(b'\xf5\x00', b'\xf5\x00')
        elif args.action == 'can-reset':
            reply = client.ask(b'\xf5\x07', b'\xf5\x07')
        elif args.action == 'can-loopback':
            reply = client.ask(b'\xf5\x09', b'\xf5\x09', seconds=0.5)
        elif args.action == 'can-filter':
            reply = client.ask(bytes([0xF5, 5, args.slot, args.type, args.filter_action,
                                      args.interval, 0]), b'\xf5\x05')
        elif args.action == 'can-rule':
            reply = client.ask(bytes([0xF5, 6, args.slot, args.profile, args.type,
                                      args.offset, args.mask, args.match,
                                      args.target, args.arg, args.flags]), b'\xf5\x06')
        elif args.action == 'can-replay':
            sent = 0
            skipped = 0
            want_dirs = ('mcu', 'rx') if args.inject else ('host', 'tx')
            prev_time = None
            with args.file.open(encoding='utf-8') as rows:
                for line_no, line in enumerate(rows, 1):
                    line = line.strip()
                    if not line:
                        continue
                    rec = json.loads(line)
                    rec_dir = rec.get('dir')
                    if rec_dir is None:
                        if not args.allow_unknown_dir:
                            raise ValueError('line %d: missing dir field (pass --allow-unknown-dir to allow)' % line_no)
                    elif str(rec_dir).lower() not in want_dirs:
                        skipped += 1
                        continue
                    raw_p = bytes.fromhex(rec['hex']) if 'hex' in rec else bytes(rec.get('payload', []))
                    if raw_p[:1] == b'\xe9' and len(raw_p) > 1:
                        body = raw_p[1:]
                    elif raw_p and raw_p[0] in (0x2E, 0x5A, 0xA5, 0xAA, 0x55, 0xFD, 0x02):
                        body = raw_p
                    else:
                        continue
                    rec_time = rec.get('time')
                    if args.speed > 0 and prev_time is not None and isinstance(rec_time, (int, float)):
                        dt = (rec_time - prev_time) / args.speed
                        if dt > 0:
                            target = link.now() + dt
                            while link.now() < target:
                                rem = max(1, int(round((target - link.now()) * 1000)))
                                client.poll(b'', min(50, rem))
                    if isinstance(rec_time, (int, float)):
                        prev_time = rec_time
                    if args.inject:
                        client.ask(b'\xf5\x02\x00' + body, b'\xf5\x02', seconds=0.3)
                    else:
                        client.poll(frame(b'\xe9' + body), 10)
                    sent += 1
                    if args.limit and sent >= args.limit:
                        break
            print(json.dumps({'replayed': sent, 'skipped': skipped}) if args.json
                  else 'replayed %d CAN frame(s) (%d skipped)' % (sent, skipped))
            return 0
        elif args.action == 'can-baud':
            b = args.baud.to_bytes(3, 'big')
            reply = client.ask(b'\x67' + b, b'\x67')
        elif args.action == 'can-protocol':
            reply = client.ask(bytes([0x61, args.hi, args.lo]), b'\x61')
        elif args.action == 'can-opt':
            reply = client.ask(bytes([0x01, 0x7A, args.value]), b'\x01\x00\x7a')
        elif args.action == 'can-profile':
            req = bytes([0xF5, 4, args.profile, args.uart, args.auto_ack,
                         args.flags, args.silent, args.stuck, 0, 0])
            reply = client.ask(req, b'\xf5\x04')
        elif args.action == 'can-send':
            packed = pack_can_frame(args.format, args.data)
            for payload in client.poll(frame(b'\xe9' + packed), 300):
                print(json.dumps({'payload': list(payload)}) if args.json else describe(payload))
            return 0
        elif args.action == 'can-inject':
            reply = client.ask(bytes([0xF5, 2, 1 if args.tx else 0]) + args.data, b'\xf5\x02')
        elif args.action == 'can-tap':
            reply = client.ask(bytes([0xF5, 1, args.mask]), b'\xf5\x01')
        elif args.action == 'can-autobaud':
            reply = client.ask(bytes([0xF5, 8, 0 if args.stop else 1]), b'\xf5\x08')
        elif args.action == 'can-vehicle':
            reply = client.ask(bytes([0xF1, 6, args.flags, args.speed, args.illum]), b'\xf1\x06')
        elif args.action in _POWER_QUERIES:
            req = bytes([0xF6, _POWER_QUERIES[args.action]])
            reply = client.ask(req, req)
        elif args.action == 'power-set':
            reply = client.ask(bytes([0xF6, 2, args.offset, args.value]), b'\xf6')
        elif args.action == 'power-profile':
            reply = client.ask(bytes([0xF6, 8, PWR_PROFILES.index(args.profile)]), b'\xf6')
        elif args.action == 'power-cal':
            arm = client.ask(b'\xf6\x0a\x00', b'\xf6')
            if arm != b'\xf6\x0a\x02':
                reply = arm
            elif args.clear:
                reply = client.ask(b'\xf6\x0a\x02', b'\xf6')
            else:
                req = b'\xf6\x0a\x01' + args.scale.to_bytes(2, 'big') + args.offset.to_bytes(2, 'big', signed=True)
                reply = client.ask(req, b'\xf6')
        elif args.action == 'power-reset':
            reply = client.ask(b'\xf6\x0b', b'\xf6')
        elif args.action == 'config':
            if args.offset is None:
                reply = client.ask(b'\xf1\x00', b'\xf1\x00')
            else:
                reply = client.ask(bytes([0xF1, 1, args.offset, args.value]), bytes([0xF1, 1, args.offset]))
        elif args.action == 'temp':
            reply = client.ask(bytes([0xF1, 2, args.celsius]), b'\xf1\x02')
        elif args.action == 'rgb':
            reply = client.ask(bytes([0xF1, 3, args.r, args.g, args.b, args.night]), b'\xf1\x03')
        else:
            command, _, prefix = SETTINGS[args.name]
            reply = client.ask(command + bytes([args.value]), prefix + bytes([args.value]))
        ok = bool(reply) and reply[:2] != b'\xf6\xff'
        if args.json:
            print(json.dumps({'ok': ok, 'payload': list(reply or b''), 'description': describe(reply) if reply else None}))
            return 0 if ok else 1
        print(describe(reply) if reply else 'No answer. The original firmware does not know the report request.'
              if args.action == 'report' else 'Not confirmed.')
        return 0 if ok else 1
    except KeyboardInterrupt:
        return 0
    except (OSError, UpdateError, ValueError) as error:
        print('Failed: %s' % error, file=sys.stderr)
        return 1
    finally:
        link.close()


if __name__ == '__main__':
    raise SystemExit(main())
