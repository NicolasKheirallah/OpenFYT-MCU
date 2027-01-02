"""Read a settings file for build.py --settings and turn it into the bytes that the image applies.

A section of the file replaces that whole group of settings; a name left out of it gets the original's
value. Groups without a section, the learned keys and the voltage calibration are not touched. The
ranges repeat those of the firmware, and tests/preset_test.py checks that both agree.
"""
import json
import zlib
from pathlib import Path

SCHEMA = 'openfyt.settings/1'
# Where each group starts in Settings (app/core.h) and its size. app/preset.c checks the same numbers.
LAYOUT = {'policy': (204, 24), 'macros': (228, 32), 'can': (260, 88), 'audio': (348, 24), 'power': (372, 36)}
FEATURE = {'power': 'power', 'can': 'can', 'macros': 'macros'}      # The build.py --without part a section needs.
KEYS, MACROS, CAN_RULES, CAN_FILTERS, GAIN_SLOTS = 18, 8, 6, 8, 7

# Name, highest value, original value. In the order of the struct.
POLICY = (('low_off', 105, 0), ('low_on', 115, 0), ('crank_ds', 100, 0), ('acc_grace_s', 120, 0), ('fan_on_c', 120, 0),
          ('fan_off_c', 120, 0), ('mute_lead_ds', 255, 0), ('unmute_lag_ds', 255, 0), ('night_floor', 100, 0),
          ('fade_ms_10', 50, 0), ('key_tol', 100, 0), ('dblclick_ds', 50, 0), ('rgb', 255, [255, 255, 255]),
          ('rgb_night_pct', 100, 0), ('flags', 255, 0), ('amp_on_ds', 50, 0), ('amp_off_ds', 50, 0),
          ('temp_mute_ds', 100, 0), ('beep_ms_10', 50, 0), ('bus_sum', 4, 0), ('fan_failsafe_s', 255, 0),
          ('overtemp_c', 150, 0))
POLICY_FLAGS = 'gamma', 'crank_mute', 'recovery_chord', 'can_checksum', 'amp_always_on', 'reverse_mute', 'delayed_click', 'host_prompt'
AUDIO = (('gain_mute_10ms', 50), ('source_mute_10ms', 100), ('amp_rest_ds', 100), ('amp_start_ds', 150),
         ('amp_warm_ds', 150), ('reverse_lag_ds', 50), ('flags', 7))
AUDIO_FLAGS = 'keep_beep', 'beep_long', 'beep_warn'
# Name, lowest value other than 0, highest value, bytes.
POWER = (('profile', 0, 4, 1), ('flags', 0, 127, 1), ('sleep_mode', 0, 4, 1), ('rap_s', 0, 1800, 2),
         ('rap_door_grace_ds', 0, 100, 1), ('suspend_timeout_s', 5, 180, 1), ('fast_sleep_m', 0, 1440, 2),
         ('max_park_h', 0, 168, 1), ('sleep_adc_s', 5, 255, 1), ('crank_max_ds', 5, 150, 1),
         ('crank_recover_ds', 2, 100, 1), ('crank_max_retries', 0, 10, 1), ('wake_limit_cnt', 2, 20, 1),
         ('wake_window_m', 0, 120, 1), ('wake_cooldown_s', 5, 255, 1), ('adc_filter_shift', 0, 4, 1),
         ('low_debounce_ds', 2, 200, 1), ('low_hyst_adc', 2, 40, 1), ('low_sleep_adc', 40, 115, 1))
POWER_TAIL = ('seq_panel_ds', 0, 0, 1), ('seq_ant_ds', 0, 0, 1), ('seq_fan_off_s', 0, 0, 1)
CALIBRATION = 26, 31     # These bytes of the power group are measured on one unit and always stay.
POWER_FLAGS = ('rap_door', 'rap_can_acc', 'adaptive_sleep', 'sleep_adc', 'wake_loop_guard', 'low_batt_deep',
               'crank_protect')
PROFILES = 'stock', 'economy', 'balanced', 'fast_resume', 'custom'
SLEEP_MODES = 'stock', 'immediate', 'fast_resume', 'timed_deep', 'adaptive'
GUARDS = ['rap_door', 'sleep_adc', 'wake_loop_guard', 'low_batt_deep', 'crank_protect']
COMMON = dict(rap_door_grace_ds=2, suspend_timeout_s=60, sleep_adc_s=15, crank_max_ds=40, crank_recover_ds=15,
              crank_max_retries=5, wake_limit_cnt=5, wake_window_m=15, wake_cooldown_s=60, adc_filter_shift=2, low_hyst_adc=8)
# As power_policy_profile() in app/power_mgr.c.
PROFILE_VALUES = {
    'economy': dict(COMMON, flags=GUARDS, sleep_mode='immediate', rap_s=60, suspend_timeout_s=45, crank_max_ds=30,
                    crank_max_retries=4, wake_cooldown_s=120),
    'balanced': dict(COMMON, flags=[*GUARDS, 'adaptive_sleep'], sleep_mode='adaptive', rap_s=300, fast_sleep_m=30, max_park_h=48),
    'fast_resume': dict(COMMON, flags=GUARDS, sleep_mode='fast_resume', rap_s=600, fast_sleep_m=120, max_park_h=72, sleep_adc_s=10),
}
CAN = (('profile', 12), ('uart_mode', 3), ('auto_ack_ms', 200), ('flags', 63), ('silent_s', 255), ('stuck_key_ds', 200))
CAN_PROFILES = ('auto', '2e', '5aa5', 'aa55_lt', 'aa55_tl', '55aa_lt', '55aa_tl', 'fd', 'raw', 'slcan', 'a55a', 'stx_etx', 'bin_can')
UART_MODES = '8n1', '8e1', '8o1', '8n2'
CAN_FLAGS = 'pa14_low_sleep', 'auto_baud', 'liveness_reinit', 'pdc_beep', 'wake_exti', 'stuck_key'
RULE = (('profile', 12), ('type', 255), ('offset', 15), ('mask', 255), ('match', 255), ('target', 7), ('arg', 255), ('flags', 3))
TARGETS = 'none', 'reverse', 'illumination', 'handbrake', 'driver_door', 'steering_key', 'parking', 'night_panel'
FILTER = ('type', 255), ('action', 3), ('interval', 255)
FILTER_ACTIONS = 'none', 'priority', 'dedup', 'drop'
MACRO = ('key', KEYS - 1), ('trigger', 3), ('action', 6), ('arg', 255)
TRIGGERS = 'none', 'short', 'long', 'double'
ACTIONS = 'none', 'mute', 'fan', 'backlight', 'infrared', 'ignore', 'remap'
STORAGE = ('empty', 'ok', 'failed', 'other version kept', 'imported from original', 'set by the image')      # StoreStatus in app/store.h


def fail(where, text):
    raise ValueError('%s: %s' % (where, text))


def number(where, value, high, names=None, low=0):
    """A whole number, or one of the names that stand for 0, 1, 2..."""
    if names and type(value) is str:
        if value not in names:
            fail(where, 'unknown value %r: use one of %s' % (value, ', '.join(names)))
        value = names.index(value)
    if type(value) is not int or not 0 <= value <= high or value and value < low:
        fail(where, 'must be %s%d to %d' % ('0 or ' if low else '', low, high))
    return value


def mask(where, value, high, names):
    """Flags: a list of names, or the number they add up to."""
    if type(value) is not list:
        return number(where, value, high)
    if not all(type(name) is str for name in value) or len(set(value)) != len(value):
        fail(where, 'must be a list of different names')
    return sum(1 << number(where, name, len(names) - 1, names) for name in value)


def table(where, value, names):
    if type(value) is not dict:
        fail(where, 'must be an object with names and values')
    for name in value:
        if name not in names:
            fail(where, 'unknown name %r' % name)
    return value


def items(where, value, most):
    if type(value) is not list or len(value) > most:
        fail(where, 'must be a list with at most %d entries' % most)
    return value


def policy(given):
    given, out = table('policy', given, [name for name, _, _ in POLICY]), bytearray()
    for name, high, stock in POLICY:
        value, where = given.get(name, stock), 'policy.' + name
        if name == 'rgb':
            if type(value) is not list or len(value) != 3:
                fail(where, 'must be a list of three numbers')
            out += bytes(number(where, part, high) for part in value)
        else:
            out.append(mask(where, value, high, POLICY_FLAGS) if name == 'flags' else number(where, value, high))
    low, ok, fan_on, fan_off = out[0] or 64, out[1] or 70, out[4], out[5]
    if low >= ok:
        fail('policy.low_on', 'must be above low_off (%d counts here, not above %d)' % (ok, low))
    if fan_off > fan_on:
        fail('policy.fan_off_c', 'must not be above fan_on_c')
    return bytes(out)


def macros(given):
    out = bytearray()
    for i, macro in enumerate(items('macros', given, MACROS)):
        where = 'macros[%d]' % i
        table(where, macro, [name for name, _ in MACRO])
        for name in 'key', 'trigger', 'action':
            if name not in macro:
                fail(where, 'needs %s' % name)
        names = {'trigger': TRIGGERS, 'action': ACTIONS}
        key, trigger, action, arg = (number(where + '.' + name, macro.get(name, 0), high, names.get(name)) for name, high in MACRO)
        if not trigger or not action:
            fail(where, 'needs a trigger and an action other than none')
        number(where + '.arg', arg, {'fan': 1, 'backlight': 100, 'remap': KEYS - 1}.get(ACTIONS[action], 255))
        out += bytes((key, trigger, action, arg))
    return bytes(out).ljust(LAYOUT['macros'][1], b'\0')


def can(given):
    given = table('can', given, [*(name for name, _ in CAN), 'rules', 'filters'])
    out = bytearray()
    for name, high in CAN:
        value, where = given.get(name, 0), 'can.' + name
        out.append(mask(where, value, high, CAN_FLAGS) if name == 'flags' else
                   number(where, value, high, {'profile': CAN_PROFILES, 'uart_mode': UART_MODES}.get(name)))
    out += bytes(2)
    for i, rule in enumerate(items('can.rules', given.get('rules', []), CAN_RULES)):
        where, names = 'can.rules[%d]' % i, {'profile': CAN_PROFILES, 'target': TARGETS}
        table(where, rule, [name for name, _ in RULE])
        values = bytes(number(where + '.' + name, rule.get(name, 0), high, names.get(name)) for name, high in RULE)
        if not values[5]:
            fail(where, 'needs a target other than none')
        if TARGETS[values[5]] == 'steering_key':
            number(where + '.arg', values[6], KEYS - 1)
        out += values
    out = out.ljust(8 + 8 * CAN_RULES, b'\0')
    for i, entry in enumerate(items('can.filters', given.get('filters', []), CAN_FILTERS)):
        where = 'can.filters[%d]' % i
        table(where, entry, [name for name, _ in FILTER])
        values = [number(where + '.' + name, entry.get(name, 0), high, FILTER_ACTIONS if name == 'action' else None) for name, high in FILTER]
        if not values[1]:
            fail(where, 'needs an action other than none')
        out += bytes((*values, 0))
    return bytes(out).ljust(LAYOUT['can'][1], b'\0')


def audio(given):
    given = table('audio', given, ['source_gain', 'call_gain', 'reverse_gain', *(name for name, _ in AUDIO)])
    out = bytearray()
    slots = items('audio.source_gain', given.get('source_gain', []), GAIN_SLOTS)
    for i, slot in enumerate(slots):
        where = 'audio.source_gain[%d]' % i
        table(where, slot, ['source', 'gain'])
        out += bytes((number(where + '.source', slot.get('source'), 255), number(where + '.gain', slot.get('gain'), 3) + 1))
    if len(set(out[::2])) != len(slots):
        fail('audio.source_gain', 'names a source twice')
    out = out.ljust(2 * GAIN_SLOTS, b'\0')
    for name in 'call_gain', 'reverse_gain':     # null: the ordinary gain.
        value = given.get(name)
        out.append(0 if value is None else number('audio.' + name, value, 3) + 1)
    for name, high in AUDIO:
        value, where = given.get(name, 0), 'audio.' + name
        out.append(mask(where, value, high, AUDIO_FLAGS) if name == 'flags' else number(where, value, high))
    return bytes(out).ljust(LAYOUT['audio'][1], b'\0')


def power(given, low_off):
    """low_off: the policy's value in the same file, or None without a policy section."""
    for name in given if type(given) is dict else ():
        if name.startswith('cal_') or name.endswith('_mv'):
            fail('power.' + name, 'depends on the voltage calibration of one unit, so set it there with F6')
    given = table('power', given, [name for name, *_ in POWER + POWER_TAIL])
    profile = PROFILES[number('power.profile', given.get('profile', 'custom' if given else 'stock'), 4, PROFILES)]
    if profile == 'stock' and any(given.get(name) for name in given if name != 'profile'):
        fail('power.profile', 'stock has no other values: leave the profile out or use custom')
    values = {**PROFILE_VALUES.get(profile, {}), **given, 'profile': profile}

    def pack(fields):
        out = bytearray()
        for name, low, high, size in fields:
            value, where = values.get(name, 0), 'power.' + name
            value = (mask(where, value, high, POWER_FLAGS) if name == 'flags' else
                     number(where, value, high, {'profile': PROFILES, 'sleep_mode': SLEEP_MODES}.get(name), low))
            out += value.to_bytes(size, 'little')
        return out

    if profile == 'stock':
        return bytes(LAYOUT['power'][1])
    out = b'\x01' + pack(POWER)
    margin = out[20]
    if margin and (105 if low_off is None else low_off or 64) + margin > 140:
        fail('power.low_hyst_adc', 'with low_off it must not exceed 140' if low_off is not None else
             'above 35 it needs a policy section, because it depends on low_off')
    return (out.ljust(CALIBRATION[1], b'\0') + pack(POWER_TAIL)).ljust(LAYOUT['power'][1], b'\0')


def once(pairs):
    names = [name for name, _ in pairs]
    if len(set(names)) != len(names):
        raise ValueError('%s: given twice' % next(name for name in names if names.count(name) > 1))
    return dict(pairs)


def groups(text):
    """The bytes of each group that the file has a section for."""
    data = json.loads(text, object_pairs_hook=once)
    if type(data) is not dict or data.get('schema') != SCHEMA:
        raise ValueError('not a settings file: "schema" must be "%s"' % SCHEMA)
    table('settings', data, ['schema', 'note', *LAYOUT])
    readers = {'policy': policy, 'macros': macros, 'can': can, 'audio': audio}
    out = {name: reader(data[name]) for name, reader in readers.items() if name in data}
    if 'power' in data:
        out['power'] = power(data['power'], out['policy'][0] if 'policy' in out else None)
    if not out:
        raise ValueError('no section: add at least one of ' + ', '.join(LAYOUT))
    return out


def runs(chosen):
    """What app/preset.c reads: offset, a count, then literal bytes; bit 7 fills with zero."""
    out = bytearray()
    for name, data in chosen.items():
        start, size = LAYOUT[name]
        assert len(data) == size, name
        for a, b in ((0, CALIBRATION[0]), (CALIBRATION[1], size)) if name == 'power' else ((0, size),):
            at=a
            while at<b:
                if data[at]:
                    end=at+1
                    while end<b and end-at<127 and (data[end] or end+3>=b or data[end:end+4]!=bytes(4)):
                        end+=1
                    out += (start+at).to_bytes(2,'little') + bytes([end-at]) + data[at:end]
                else:
                    end=at+1
                    while end<b and not data[end] and end-at<127:
                        end+=1
                    if end-at>=4:
                        out += (start+at).to_bytes(2,'little') + bytes([0x80|(end-at)])
                    else:
                        out += (start+at).to_bytes(2,'little') + bytes([end-at]) + data[at:end]
                at=end
    return bytes(out)


def defines(path, left_out=()):
    """Preprocessor defines for the settings in a file, and the names of its sections."""
    chosen = groups(Path(path).read_text(encoding='utf-8'))
    for name in chosen:
        if FEATURE.get(name) in left_out:
            raise ValueError('%s: this build leaves that part out (--without)' % name)
    data = runs(chosen)
    # Never 0, which stands for no settings.
    mark = (zlib.crc32(data) or 1).to_bytes(4, 'little')
    return ('PRESET=' + ','.join(map(str, data)), 'PRESET_ID=' + ','.join(map(str, mark))), list(chosen)
