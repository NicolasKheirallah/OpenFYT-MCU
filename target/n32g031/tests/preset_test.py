"""Check the settings that build.py --settings puts into an image.

    python3 preset_test.py host PRESET_TEST     compare the ranges of presets.py with the firmware's
    python3 preset_test.py image OUT            build images and run them in the model
"""
import json
import random
import struct
import subprocess
import sys
import zlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import build as builder  # noqa: E402
import presets  # noqa: E402

EXAMPLE = ROOT / 'settings.example.json'
SIZE, MARK = 412, 408                   # Settings, and where the mark of the applied settings is.


def text(**sections):
    return json.dumps({'schema': presets.SCHEMA, **sections})


def refused(content, part):
    try:
        presets.groups(content)
    except ValueError as err:
        assert part in str(err), (part, str(err))
    else:
        raise AssertionError('accepted: %s' % content)


# -- The file against the firmware's own checks ------------------------------
def pick(rng, low, high):
    return rng.choice((0, low, high, rng.randint(low, high)))


def sample(rng):
    """A random file. Most are valid, some break a rule that couples two values."""
    out = {'policy': {name: [rng.randrange(256) for _ in range(3)] if name == 'rgb' else pick(rng, 0, high)
                      for name, high, _ in presets.POLICY if rng.random() < .5},
           'audio': {name: pick(rng, 0, high) for name, high in presets.AUDIO if rng.random() < .5},
           'power': {name: pick(rng, low, high) for name, low, high, _ in presets.POWER + presets.POWER_TAIL if rng.random() < .5},
           'can': {name: pick(rng, 0, high) for name, high in presets.CAN},
           'macros': [dict(key=rng.randrange(18), trigger=rng.randint(1, 3), action=rng.randint(1, 6), arg=pick(rng, 0, 255))
                      for _ in range(rng.randrange(9))]}
    if rng.random() < .5:
        out['power']['profile'] = rng.choice(presets.PROFILES[1:])
    out['audio']['source_gain'] = [dict(source=s, gain=rng.randrange(4)) for s in rng.sample(range(256), rng.randrange(8))]
    out['can']['rules'] = [{name: rng.randint(1 if name == 'target' else 0, high) for name, high in presets.RULE} for _ in range(rng.randrange(7))]
    out['can']['filters'] = [dict(type=rng.randrange(256), action=rng.randint(1, 3), interval=rng.randrange(256)) for _ in range(rng.randrange(9))]
    return {name: value for name, value in out.items() if rng.random() < .7}


def host(program):
    asked, wanted = [], []

    def expect(data, valid, what):
        asked.append('run ' + presets.runs(data).hex())
        wanted.append((valid, what))

    rng, good = random.Random(5), 0
    for _ in range(4000):
        file = sample(rng)
        try:
            data = presets.groups(text(**file))
        except ValueError:
            continue
        good += 1
        expect(data, True, file)
    assert good > 500, good
    # Each number on its own, over the whole byte: the file and the firmware draw the same line.
    single = [('policy', 0, [(name, 3 if name == 'rgb' else 1) for name, *_ in presets.POLICY]),
              ('audio', 16, [(name, 1) for name, _ in presets.AUDIO]),
              ('can', 0, [(name, 1) for name, _ in presets.CAN]),
              ('power', 1, [(name, size) for name, _, _, size in presets.POWER]),
              ('power', 31, [(name, size) for name, _, _, size in presets.POWER_TAIL])]
    for section, at, fields in single:
        for name, size in fields:
            for value in range(256) if size == 1 else (0, 1439, 1440, 1441, 1799, 1800, 1801, 65535) if size == 2 else ():
                bare = bytearray(presets.groups(text(**{section: {}}))[section])
                if section == 'power':
                    bare[0:2] = 1, 4
                bare[at:at + size] = value.to_bytes(size, 'little')
                file = {section: {name: value}, **({'policy': {}} if section == 'power' else {})}
                try:
                    data = presets.groups(text(**file))
                    if name != 'profile':        # A profile brings its other values.
                        assert data[section] == bare or not value, (file, data[section].hex(), bare.hex())
                    valid = True
                except ValueError:
                    valid = False
                # Where the file is stricter on purpose: a state that is no option, and a fan limit without the other.
                if valid or (name, value) not in [('flags', v) for v in range(8, 16) if section == 'audio'] + [('fan_off_c', v) for v in range(1, 121)]:
                    expect({section: bytes(bare)}, valid, file)
            at += size
    asked += ['profile %d' % n for n in (1, 2, 3)]
    done = subprocess.run([program], input='\n'.join(asked) + '\n', capture_output=True, text=True, timeout=60)
    assert done.returncode == 0, done
    answers = done.stdout.split()
    assert len(answers) == len(asked), (len(answers), len(asked))
    for answer, (valid, what) in zip(answers, wanted):
        assert answer == '01'[valid], 'firmware says %s: %s' % (answer, what)
    for name, answer in zip(presets.PROFILES[1:4], answers[-3:]):
        got = presets.groups(text(power={'profile': name}))['power'].hex()
        assert got == answer, (name, got, answer)
    print('preset ranges: %d files and %d single values agree' % (good, len(wanted) - good))
    mistakes()


def mistakes():
    """What a person gets wrong must be refused with the name of the culprit."""
    stock = presets.groups(EXAMPLE.read_text())
    assert set(stock) == set(presets.LAYOUT)
    for name, data in stock.items():
        assert data == (bytes(12) + b'\xff' * 3 + bytes(9) if name == 'policy' else bytes(len(data))), name
    policy, _, _ = EXAMPLE.read_text().partition('"audio"')
    assert all('"%s"' % name in policy for name, *_ in presets.POLICY), 'the example lacks a policy name'
    for content, part in (
            ('{}', 'schema'), ('[]', 'schema'), (text(), 'no section'), (text(polcy={}), "'polcy'"),
            (text(policy={'fan_on': 60}), "'fan_on'"), (text(policy={'fan_on_c': 121}), 'policy.fan_on_c'),
            (text(policy={'fan_on_c': '60'}), 'policy.fan_on_c'), (text(policy={'fan_on_c': True}), 'policy.fan_on_c'),
            (text(policy={'fan_on_c': 60.0}), 'policy.fan_on_c'), (text(policy={'fan_on_c': 60, 'fan_off_c': 61}), 'policy.fan_off_c'),
            (text(policy={'low_off': 80}), 'policy.low_on'), (text(policy={'rgb': [1, 2]}), 'policy.rgb'),
            (text(policy={'flags': ['gama']}), "'gama'"), (text(policy={'flags': ['gamma', 'gamma']}), 'policy.flags'),
            (text(policy={'flags': [1]}), 'policy.flags'), (text(policy=[]), 'policy'),
            (text(power={'cal_scale': 20000}), 'calibration'), (text(power={'low_shut_mv': 11000}), 'calibration'),
            (text(power={'low_hyst_adc': 36}), 'policy section'), (text(power={'low_hyst_adc': 40}, policy={'low_off': 105, 'low_on': 110}), 'low_hyst_adc'),
            (text(power={'profile': 'stock', 'rap_s': 60}), 'power.profile'), (text(power={'profile': 'fast'}), "'fast'"),
            (text(power={'suspend_timeout_s': 3}), '0 or 5 to 180'),
            (text(audio={'source_gain': [{'source': 1}]}), 'source_gain[0].gain'),
            (text(audio={'source_gain': [{'source': 1, 'gain': 1}, {'source': 1, 'gain': 2}]}), 'twice'),
            (text(macros=[{'key': 1, 'trigger': 'short'}]), 'needs action'), (text(macros=[{'key': 18, 'trigger': 1, 'action': 1}]), 'macros[0].key'),
            (text(macros=[{'key': 1, 'trigger': 'none', 'action': 'mute'}]), 'needs a trigger'),
            (text(macros=[{'key': 1, 'trigger': 1, 'action': 'fan', 'arg': 2}]), 'macros[0].arg'),
            (text(macros=[{}] * 9), 'at most 8'), (text(can={'rules': [{'type': 1}]}), 'needs a target'),
            (text(can={'rules': [{'target': 'steering_key', 'arg': 18}]}), 'can.rules[0].arg'),
            (text(can={'filters': [{'type': 1}]}), 'needs an action'),
            ('{"schema": "%s", "policy": {"key_tol": 1, "key_tol": 2}}' % presets.SCHEMA, 'key_tol: given twice')):
        refused(content, part)
    for text_only in ('{', ''):
        refused(text_only, 'Expecting')
    print('preset mistakes: ok')


# -- Images in the model -----------------------------------------------------
FIRST = dict(policy={'fan_on_c': 65, 'fan_off_c': 55, 'flags': ['crank_mute', 'reverse_mute']},
             audio={'source_gain': [{'source': 5, 'gain': 2}], 'reverse_gain': 0},
             power={'profile': 'balanced', 'rap_s': 600},
             can={'profile': '2e', 'stuck_key_ds': 20, 'flags': ['stuck_key'], 'filters': [{'type': 0x21, 'action': 'dedup', 'interval': 5}]},
             macros=[{'key': 3, 'trigger': 'long', 'action': 'mute'}])
SECOND = dict(policy={'low_off': 105, 'low_on': 112})      # One section, and one that clashes with a wide margin.
EMPTY, OK, FAILED, IMPORTED, PRESET = 0, 1, 2, 4, 5
OWN = slice(0xE800, 0xEC00)
WORKERS = 4
CAL = struct.pack('<HhB', 23000, 100, 1)


def stored(**fields):
    """Settings of a unit in use: a learned key, a brightness and a calibration."""
    s = bytearray(b'\xff' * 108 + bytes(18) + b'\xff' * 56)
    s += bytes((0x40, 0, 0x20, 50, 0, 19, 0, 7, 0, 2, 0, 0, 255, 0, 0, 0, 0, 0, 0x96, 0, 0, 0))
    s += bytes(12) + b'\xff' * 3 + bytes(9)
    s += bytes(SIZE - len(s))
    assert len(s) == SIZE
    s[3 * 6 + 2] = 0x40                          # Key 3 on the third input.
    s[185] = 63
    s[372:374] = 1, 4
    s[372 + 26:372 + 31] = CAL
    for at, value in fields.items():
        s[int(at[1:])] = value
    return s


def flash_with(image, settings=None):
    from rig import standalone
    flash = bytearray(standalone(image))
    if settings is not None:
        body = struct.pack('<II', 1 << 16 | len(settings), 7) + bytes(settings)
        flash[0xE800:0xE800 + len(body) + 8] = struct.pack('<I', 0x31535946) + body + struct.pack('<I', zlib.crc32(body))
    return bytes(flash)



def machine(flash, supply=None):
    from rig import Machine
    m = Machine(flash, uart_rate=11.5, tim6_per_slice=8)
    if supply is not None:
        m.analog[1] = supply << 4
    return m


def ask(m, *request):
    m.take()
    m.send(*request)
    m.run(200)
    return next(p for p in m.take() if p[0] == request[0])


def state(m):
    """What the unit reports about each group, as in Settings."""
    return {'policy': ask(m, 0xF1, 0)[2:], 'audio': ask(m, 0xF4, 0x0B)[2:], 'power': ask(m, 0xF6, 1)[2:], 'macros': ask(m, 0xF4, 6)[2:],
            'can': ask(m, 0xF5, 3, 0)[3:11]}


def storage(m):
    return ask(m, 0xF0)[3]


def newest(m):
    """The settings in the newest record, filled up with zeros."""
    best = None
    for page in range(0xE800, 0xEC00, 512):
        magic, head, sequence = struct.unpack_from('<III', m.flash, page)
        size = head & 0xFFFF
        if magic == 0x31535946 and zlib.crc32(bytes(m.flash[page + 4:page + 12 + size])) == struct.unpack_from('<I', m.flash, page + 12 + size)[0]:
            if best is None or sequence > best[0]:
                best = sequence, bytes(m.flash[page + 12:page + 12 + size]).ljust(SIZE, b'\0')
    return best and best[1]


def expected(sections, before):
    """The settings before, with the runs of a file over them."""
    out, data = bytearray(before), presets.runs(presets.groups(text(**sections)))
    at = 0
    while at < len(data):
        to, encoded = struct.unpack_from('<HB', data, at)
        count, literal = encoded & 0x7F, not encoded & 0x80
        out[to:to + count] = data[at + 3:at + 3 + count] if literal else bytes(count)
        at += 3 + count * literal
    out[MARK:SIZE] = struct.pack('<I', zlib.crc32(data))
    return bytes(out)


def restart(m):
    from rig import ready
    m.power_on()
    return ready(m)


def applied(images):
    from rig import ready
    before = stored()
    m = ready(machine(flash_with(images['first'], before)))
    assert storage(m) == PRESET
    want = expected(FIRST, before)
    assert newest(m) == want, 'stored settings are not the old ones with the file over them'
    assert want[3 * 6 + 2] == 0x40 and want[185] == 63 and want[398:403] == CAL and want[260] == 1
    got = state(m)
    for name in ('policy', 'audio', 'power', 'macros'):
        at, size = presets.LAYOUT[name]
        assert got[name] == want[at:at + size], (name, got[name].hex(), want[at:at + size].hex())
    assert got['can'] == want[260:268], got['can'].hex()
    writes = bytes(m.flash)[OWN]
    restart(m)
    assert storage(m) == OK and state(m) == got and bytes(m.flash)[OWN] == writes, 'applied or saved again'
    # A change on the unit is saved with the mark, so it stays.
    # Gated edits commit on the fifth second boundary after the request.
    since_boot = m.now - m.resets[-1][0]
    deadline = (int(since_boot // 1000) + 5) * 1000
    assert ask(m, 0xF1, 4, *bytes(4), 70, 60, *bytes(6), 255, 255, 255, *bytes(9))[2] == 0
    m.run(int(deadline - (m.now - m.resets[-1][0])) - 1)
    assert bytes(m.flash)[OWN] == writes, 'saved before the fifth boundary'
    m.run(21)  # Allow the model to finish programming the record.
    assert newest(m) == bytes(in_use())
    return 'applied once, over stored settings'


def in_use():
    """The first settings, applied and then changed on the unit."""
    s = bytearray(expected(FIRST, stored()))
    s[204:228] = bytes((0, 0, 0, 0, 70, 60, 0, 0, 0, 0, 0, 0, 255, 255, 255)) + bytes(9)
    return s


def next_image(images, name):
    """What another image does to settings that were changed after the first ones were applied."""
    from rig import ready
    flash = flash_with(images[name], in_use())
    m = ready(machine(flash))
    if name == 'second':
        assert storage(m) == PRESET and newest(m) == expected(SECOND, in_use()), 'more than its section changed'
    else:
        assert storage(m) == OK and state(m)['policy'][4] == 70 and bytes(m.flash)[OWN] == flash[OWN], 'a later change was lost'
    return 'then an image with ' + {'first-newer': 'the same settings', 'none': 'no settings', 'second': 'others'}[name]


def fresh_unit(images):
    from rig import ready
    m = ready(machine(flash_with(images['first'])))
    assert storage(m) == PRESET
    m.run(3000)
    saved = newest(m)
    assert saved and saved[MARK:] != bytes(4) and saved[185] == 50
    restart(m)
    assert storage(m) == OK and state(m)['policy'][4] == 65
    m = ready(machine(flash_with(images['none'])))
    blank = bytes(m.flash)[OWN]
    m.run(4000)
    assert storage(m) == EMPTY and bytes(m.flash)[OWN] == blank == b'\xff' * 0x400
    return 'blank unit'


def clash(images):
    """The file's policy wins over a margin and voltage limits set on the unit; the calibration stays."""
    from rig import ready
    before = stored(b392=40)
    m = ready(machine(flash_with(images['second'], before)))
    assert storage(m) == PRESET
    m.run(3000)
    want = bytearray(expected(SECOND, before))
    want[392] = 0
    assert newest(m) == bytes(want)
    return 'clash with stored limits'


def not_applied(images):
    from rig import ready
    before = flash_with(images['broken'], stored())
    m = ready(machine(before))
    assert storage(m) == OK and state(m)['power'][26:31] == CAL
    m.run(4000)
    assert bytes(m.flash)[OWN] == before[OWN], 'settings that do not fit were saved'
    # Records that cannot be used are not written over without need.
    before = flash_with(images['first'], stored(b185=200))
    m = ready(machine(before))
    m.run(4000)
    assert storage(m) == FAILED and state(m)['policy'][4] == 65 and bytes(m.flash)[OWN] == before[OWN]
    return 'refused and failed storage'


def low_supply(images):
    from rig import ready
    before = flash_with(images['first'], stored())
    m = ready(machine(before, supply=0x30))
    m.run(4000)
    assert storage(m) == PRESET and bytes(m.flash)[OWN] == before[OWN], 'saved while the supply was low'
    m.power_on()
    ready(m)
    assert storage(m) == PRESET
    m.analog[1] = 0xFFF
    m.run(3000)
    assert newest(m) == expected(FIRST, stored())
    return 'low supply'


def cuts(images):
    """Power lost at each flash operation of the first save: the old settings or the new, never a mix."""
    from rig import PowerCut, forked
    before, want = bytes(stored()), expected(FIRST, stored())
    m = machine(flash_with(images['first'], stored()))
    m.run(990)                                   # Each cut continues from here in a process of its own.
    start = m.flash_ops
    assert newest(m) == before
    # Size, sequence, 103 words of data, checksum and magic.
    total = 107

    def lost(after):
        m.cut_after = start + after
        try:
            m.run(1000)
            assert after == total, 'the save took fewer operations'
        except PowerCut:
            assert after < total, 'the save took more operations'
        m.cut_after = None
        # A cut rolls back the interrupted word, including the final commit marker.
        committed = after == total
        assert m.flash_ops == start + min(after + 1, total)
        assert m.flash[0xEA00:0xEA04] == (struct.pack('<I', 0x31535946) if committed else b'\xff' * 4)
        assert newest(m) == (want if committed else before), 'a mix'
        m.power_on()
        m.run(1500)
        assert newest(m) == want, 'not applied again'

    results = forked([('cut %d' % n, lambda n=n: lost(n)) for n in range(total + 1)], limit=WORKERS)
    bad = [(name, result) for name, result in results if not result.startswith('ok')]
    assert not bad, bad[:3]
    return 'power cut at each of %d operations' % total


def imported(images):
    from rig import ready
    table = bytearray(b'\xff' * 248)
    table[3], table[4], table[5], table[158], table[159], table[245], table[244] = 0x40, 0, 0x20, 63, 2, 0x56, 0x56
    table[7 + 18 * 2 + 5] = 0x40
    table[224:242] = bytes(18)
    words = [0xEEEE, 0] + [k << 16 | table[2 * k] << 8 | table[2 * k + 1] for k in range(124)]
    flash = bytearray(flash_with(images['first']))
    flash[0xF000:0xF000 + 4 * len(words)] = struct.pack('<126I', *words)
    m = ready(machine(bytes(flash)))
    assert storage(m) == PRESET
    m.run(3000)
    saved = newest(m)
    assert saved[185] == 63 and saved[5 * 6 + 2] == 0x40 and saved[204 + 4] == 65
    assert bytes(m.flash)[0xF000:] == bytes(flash[0xF000:]), 'the original settings changed'
    return 'over imported settings'


def command_line(out):
    """build.py takes the file, names a mistake and leaves no image behind."""
    out.mkdir(parents=True, exist_ok=True)
    good, bad = out / 'good.json', out / 'bad.json'
    good.write_text(text(**FIRST))
    bad.write_text(text(policy={'fan_on': 1}))

    def run(name, *arguments):
        return subprocess.run([sys.executable, ROOT / 'build.py', out / name,
                               '--max-size', str(builder.APP_LIMIT), *arguments],
                              capture_output=True, text=True)
    with ThreadPoolExecutor() as pool:
        fine, wrong, missing, trimmed, example = pool.map(lambda a: run(*a), (
            ('a', '--settings', good), ('b', '--settings', bad), ('c', '--settings', out / 'none.json'),
            ('d', '--settings', good, '--without', 'macros'), ('e', '--settings', EXAMPLE)))
    assert fine.returncode == 0 and 'policy' in fine.stdout and (out / 'a/openfyt.bin').exists(), fine
    assert example.returncode == 0, example
    for done, part, name in ((wrong, "'fan_on'", 'b'), (missing, 'none.json', 'c'), (trimmed, 'macros: this build leaves', 'd')):
        assert done.returncode == 2 and part in done.stderr and not (out / name / 'openfyt.bin').exists(), done
    return 'command line: ' + fine.stdout.splitlines()[-1]


def image(out):
    files = {}
    for name, sections in ('first', FIRST), ('second', SECOND):
        files[name] = out / (name + '.json')
        out.mkdir(parents=True, exist_ok=True)
        files[name].write_text(text(**sections))
    first, second = (presets.defines(files[name])[0] for name in ('first', 'second'))
    damaged = bytearray(24)
    damaged[21] = 99                             # A checksum rule that does not exist.
    choices = {'none': (), 'first': first, 'first-newer': (*first, 'VERSION_TEXT="newer"'), 'second': second,
               'broken': ('PRESET=204,0,24,' + ','.join(map(str, damaged)), 'PRESET_ID=1,2,3,4')}
    with ThreadPoolExecutor() as pool:
        command = pool.submit(command_line, out / 'command')
        images = dict(zip(choices, pool.map(
            lambda name: builder.build(out / name, choices[name], max_size=builder.APP_LIMIT), choices)))
        print(command.result(), flush=True)
    print('built-in settings take %d bytes here' % (len(images['first']) - len(images['none'])))
    from rig import forked
    jobs = [(job.__name__, lambda job=job: job(images)) for job in (applied, fresh_unit, clash, not_applied, low_supply, imported)]
    jobs += [(name, lambda name=name: next_image(images, name)) for name in ('first-newer', 'none', 'second')]
    results = forked(jobs, limit=WORKERS) + [('cuts', 'ok ' + cuts(images))]
    for name, result in results:
        print('preset %s: %s' % (name, result), flush=True)
    if any(not result.startswith('ok') for _, result in results):
        raise SystemExit(1)


if __name__ == '__main__':
    if sys.argv[1] == 'host':
        host(sys.argv[2])
    else:
        image(Path(sys.argv[2]))
