"""Compare the replacement with an original firmware image, both in the machine model.

    python3 compare.py openfyt.bin ORIGINAL.hex [--detail]

The original image is supplied by the person running this and is never stored here.
Both applications start through the original's own bootloader. A difference is a
failure unless it is listed in ACCEPTED together with the reason.
"""
import argparse
import re
from pathlib import Path

from rig import Machine, forked, heard, installed, pins, read_hex, ready

# Repeated by either firmware without any stimulus. Compared separately by 'idle'.
PERIODIC = re.compile(r'^(010000(01|20|21|22|31|32)|01001700|01008800|010005f2|0100d1..|0100d2..|'
                      r'01000601|0a..0000|01012101|01002302|01000406)$')


def send(*payload):
    return lambda m: m.send(*payload)


def wait(ms):
    return lambda m: m.run(ms)


def level(port, number, value):
    return lambda m: m.set_input(port, number, value)


def analog(channel, value):
    def apply(m):
        m.analog[channel] = value << 4
    return apply


COMMANDS = {
    'alive': (1, 0xAA, 0x60), 'state56': (1, 0xAA, 0x56), 'state80': (1, 0xAA, 0x80),
    'init': (1, 0, 0), 'mute': (1, 0, 5), 'query1c': (1, 0, 0x1C), 'beep': (1, 0, 0x52),
    'a0': (1, 0, 0xA0), 'a1': (1, 0, 0xA1), 'a2': (1, 0, 0xA2), 'f5': (1, 0, 0xF5), 'f6': (1, 0, 0xF6),
    'learn': (1, 0x10, 1), 'learn-off': (1, 0x10, 0), 'learn-clear': (1, 0x10, 2), 'state7a': (1, 0x7A, 5),
    'window-hour': (6, 0x23, 7), 'window-bad': (6, 0x23, 24), 'window-minute': (6, 0x24, 59),
    'window-end': (6, 0x25, 6), 'window-end2': (6, 0x26, 30), 'mask': (0x0A, 0x55, 0, 0),
    'backlight0': (0x0B, 3, 0), 'backlight75': (0x0B, 3, 75), 'backlight100': (0x0B, 3, 100),
    'backlight-bad': (0x0B, 3, 101), 'gain1': (0x0B, 5, 1), 'gain2': (0x0B, 5, 2), 'gain-bad': (0x0B, 5, 4),
    'bit3': (0x0C, 3, 1), 'bit13off': (0x0C, 13, 0), 'bit-bad': (0x0C, 16, 1),
    'clock': (0x0D, 26, 7, 21, 12, 30, 0), 'keymode': (0x32, 3, 2), 'keymode-bad': (0x32, 18, 2),
    'protocol': (0x61, 1, 2), 'baud': (0x67, 0, 0x4B, 0), 'fan-off': (0x7C, 0), 'fan-on': (0x7C, 1),
    'threshold': (0x7E, 2, 1, 0x40), 'tuple': (0xB6, 0, 1, 2, 3), 'tuple-mode': (0xB6, 2, 9, 9, 9),
    'panel-on': (0xC1, 1), 'panel-off': (0xC1, 2), 'panel-list': (0xC1, 4), 'e7': (0xE7, 1, 0),
    'noop40': (0x40, 1), 'noop42': (0x42, 1), 'unknown': (0x99, 1),
}
SCENARIOS = {'cmd ' + name: [send(*payload), wait(700)] for name, payload in COMMANDS.items()}
for code in (0, 3, 10, 11, 16, 22, 23):
    SCENARIOS['infrared %d' % code] = [send(1, 9, code), wait(150)]
LEARN = [send(1, 0x10, 1), wait(200), analog(6, 0x40), wait(300), send(0x35, 4), wait(100),
         analog(6, 0xFF), wait(200), send(1, 0x10, 0), wait(400)]
# The host's side of the shutdown handshake.
SUSPEND = [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(100), send(1, 0xAA, 0x61), wait(3100),
           send(1, 0xAA, 0x62)]
SCENARIOS.update({
    'mute then unmute': [send(1, 0, 5), wait(500), send(1, 0, 6), wait(1500)],
    'mute toggle': [send(1, 0, 5), wait(500), send(1, 0, 5), wait(1500)],
    'temp mute': [send(1, 0xAA, 0x71), wait(3200)],
    'amp on off': [send(1, 0, 0x57), wait(200), send(1, 0, 0x56), wait(200)],
    'audio sources': [send(1, 0, 0x1B), wait(100), send(1, 0, 0x12), wait(100), send(1, 0, 0x1E), wait(100), send(1, 0, 0xDE), wait(100)],
    'soft off': [send(1, 0, 1), wait(2500)],
    'host power cycle': [send(1, 0xAA, 0x70), wait(14000)],
    'reverse': [wait(3000), level('B', 2, 0), wait(3000), level('B', 2, 1), wait(3000)],
    'adapter send': [wait(3000), send(0xE9, 0x2E, 1, 2, 3), wait(200)],
    'adapter receive': [wait(3000), send(0xE9, 1), wait(100), lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(200)],
    'adapter long send': [wait(3000), send(0xE9, *(i & 0xFF for i in range(270))), wait(300)],
    'protocol repeated': [send(0x61, 1, 2), wait(100), send(1, 0x7A, 5), wait(100), send(0x61, 1, 2), wait(700)],
    'steering learn': LEARN,
    'steering press': LEARN + [analog(6, 0x40), wait(300), analog(6, 0xFF), wait(300)],
    'steering repeat': LEARN + [send(0x32, 4, 1), wait(50), analog(6, 0x40), wait(1000), analog(6, 0xFF), wait(300)],
    'steering long': LEARN + [send(0x32, 4, 2), wait(50), analog(6, 0x40), wait(2500), analog(6, 0xFF), wait(300)],
    'steering short': LEARN + [send(0x32, 4, 2), wait(50), analog(6, 0x40), wait(500), analog(6, 0xFF), wait(500)],
    'panel key': [send(0xC1, 1), wait(100), send(0xC2, 9), wait(50), analog(0, 0x38), wait(300), analog(0, 0xFF),
                  wait(200), send(0xC1, 2), wait(200), analog(0, 0x38), wait(300), analog(0, 0xFF), wait(300)],
    'knob up': [analog(4, 0x55), wait(40), analog(4, 0x70), wait(40), analog(4, 0x98), wait(40), analog(4, 0xFF), wait(300)],
    'knob down': [analog(4, 0x98), wait(40), analog(4, 0x70), wait(40), analog(4, 0x55), wait(40), analog(4, 0xFF), wait(300)],
    'heartbeat missed': [send(6, 0x20, 3), wait(10000)],
    'heartbeat kept': [send(6, 0x20, 3), wait(2000), send(6, 0x20, 3), wait(2500), send(6, 0x20, 0xFF), wait(700)],
    'heartbeat and ignition off': [send(6, 0x20, 3), wait(1000), level('B', 12, 1), wait(4000), level('B', 12, 0), wait(3000)],
    'suspend delay applies once': [send(0x7F, 0, 1), wait(500), level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000),
                                   level('B', 12, 1), wait(34000)],
    'suspend delay with ignition off': [level('B', 12, 1), wait(5000), send(0x7F, 0, 3), wait(4000)],
    'long delay with ignition off': [level('B', 12, 1), wait(5000), send(0x7F, 1, 0), wait(4000)],
    'low supply': [analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(3000)],
    'ignition off and suspend': SUSPEND + [wait(9500)],
    'ignition back while asked': [level('B', 12, 1), wait(31500), level('B', 12, 0), wait(4500)],
    'ignition back while confirming': [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(1500),
                                       level('B', 12, 0), wait(4500)],
    'ignition back while settling': SUSPEND + [wait(4000), level('B', 12, 0), wait(5500)],
    'wake from suspend': SUSPEND + [wait(12000), level('B', 12, 0), wait(3500)],
    'wake without key pulse': [send(0x0A, 0, 0, 0)] + SUSPEND + [wait(12000), level('B', 12, 0), wait(3500)],
})
COLD = {'cold start': [wait(3500)], 'button lights': [level('B', 12, 0), wait(3000), send(1, 0xAA, 0x60), wait(17000)],
        'cold start, silent host': [level('B', 12, 0), wait(26000)]}
# Minutes of simulated time each. Run with --slow.
SLOW = {
    'low supply for long': [analog(1, 0x30), wait(45000), analog(1, 0xFF), wait(6000)],
    'button lights cycle': [send(1, 0, 1), level('B', 12, 1), wait(3000), level('B', 12, 0), wait(60000)],
    'host agrees but never finishes': [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(130000)],
    'host never answers': [level('B', 12, 1), wait(155000)],
    'deep off and wake': SUSPEND + [wait(130000), level('B', 12, 0), wait(3500)],
    'silent host retry limit': [level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000), send(1, 0xAA, 0x70), wait(150000)],
}
# Scenario: (pattern that a whole problem line must match, reason).
ACCEPTED = {
    'cmd init': (r'frames only in original: \[\]; only here: .*',
                 'a restarted host gets the full state again instead of silence'),
    'host never answers': (r'final pins .*|frames only in original: .*|.* at \d+/\d+ ms',
                           'the unit switches fully off instead of power-cycling the host for as long as '
                           'the ignition stays off'),
    'silent host retry limit': (r'(B15|C13)=[01] at \d+/\d+ ms', 'each step up to 3 s earlier, same number of retries'),
    'host power cycle': (r'A13=1 at .*', 'the line shared with the debug port is driven 1.3 s earlier'),
}


def observe(machine, steps):
    start = machine.now
    machine.log.clear()
    for step in steps:
        step(machine)
    seen = [(at, text) for at, text in heard(machine, start) if not PERIODIC.match(text)]
    moves, last = [], {}
    for at, name, value in pins(machine, start):
        if name in ('A12', 'A11'):               # Waveforms: keep bursts, not edges.
            if at - last.get(name, -99) > 6:
                moves.append((at, name + ' burst'))
            last[name] = at
        else:
            moves.append((at, '%s=%s' % (name, value)))
    pwm = tuple(machine.regs.get(a) for a in (0x40000434, 0x40000438, 0x40013434, 0x40013438))
    return seen, moves, pwm, bytes(machine.sent2).hex()


def steady(moves):
    """Drop levels that last under 15 ms, and changes back to the level before them."""
    out, level = [], {}
    for index, (at, item) in enumerate(moves):
        name = item.split('=')[0]
        if '=' not in item:
            out.append((at, item))
            continue
        if any(t - at < 15 and i != item for t, i in moves[index + 1:] if i.split('=')[0] == name):
            continue
        if level.get(name) != item:
            level[name] = item
            out.append((at, item))
    return out


def settle(moves):
    return dict(item.split('=') for _, item in moves if '=' in item)


def describe(name, stock, ours):
    problems = []
    version = re.compile('^e0')
    a = [t for _, t in stock[0] if not version.match(t)]
    b = [t for _, t in ours[0] if not version.match(t)]
    if sorted(set(a)) != sorted(set(b)):
        problems.append('frames only in original: %s; only here: %s' %
                        (sorted(set(a) - set(b)), sorted(set(b) - set(a))))
    before, after = steady(stock[1]), steady(ours[1])
    first, second = settle(before), settle(after)
    keys = sorted(k for k in set(first) | set(second) if str(first.get(k)) != str(second.get(k)))
    if keys:
        problems.append('final pins ' + ', '.join('%s %s/%s' % (k, first.get(k), second.get(k)) for k in keys))
    for item in sorted({i for _, i in before} & {i for _, i in after}):
        x = [t for t, i in before if i == item]
        y = [t for t, i in after if i == item]
        if abs(x[0] - y[0]) > max(60, x[0] * 0.03):
            problems.append('%s at %d/%d ms' % (item, x[0], y[0]))
    cuts = [sum(item == 'B14=0' for _, item in side) for side in (before, after)]
    if cuts[0] != cuts[1]:
        problems.append('host supply cut %d/%d times' % tuple(cuts))
    # The three color duties may be a few steps of a slow fade apart. Elsewhere only brightness counts.
    if stock[2][0] != ours[2][0] or 'lights' in name and any(abs(a - b) > 40 for a, b in zip(stock[2], ours[2])):
        problems.append('light duty %s/%s' % (stock[2], ours[2]))
    if stock[3] != ours[3]:
        problems.append('adapter bytes %s/%s' % (stock[3], ours[3]))
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('app', type=Path)
    parser.add_argument('original', type=Path)
    parser.add_argument('--only', default='')
    parser.add_argument('--slow', action='store_true', help='run only the long scenarios')
    parser.add_argument('--detail', action='store_true')
    args = parser.parse_args()
    original = read_hex(args.original)
    make = {'original': lambda: Machine(original),
            'replacement': lambda: Machine(installed(original, args.app.read_bytes()), uart_rate=11.5, tim6_per_slice=8)}
    jobs = []
    for table, prepare in ((SLOW, ready),) if args.slow else ((COLD, lambda m: m), (SCENARIOS, ready)):
        chosen = {n: s for n, s in table.items() if args.only in n}
        machines = {side: prepare(build()) for side, build in make.items()} if chosen else {}
        for name, steps in chosen.items():
            for side, machine in machines.items():
                jobs.append(((name, side), lambda m=machine, s=steps: repr(observe(m, s))))
    results, failures = dict(forked(jobs)), 0
    for name in dict.fromkeys(key[0] for key in results):
        pair = [results[name, side] for side in make]
        if any(not p.startswith('ok ') for p in pair):
            problems = [p[:300] for p in pair if not p.startswith('ok ')]
        else:
            pair = [eval(p[3:], {}) for p in pair]     # Text written by this script itself.
            problems = describe(name, *pair)
        pattern, reason = ACCEPTED.get(name, ('(?!)', ''))
        accepted = reason if problems and all(re.fullmatch(pattern, p) for p in problems) else None
        verdict = 'same' if not problems else 'accepted' if accepted else 'DIFFERENT'
        failures += verdict == 'DIFFERENT'
        print('%-9s %s%s' % (verdict, name, ': ' + accepted if verdict == 'accepted' else ''))
        if problems and (args.detail or not accepted):
            for problem in problems:
                print('          ' + problem[:700])
        if args.detail and problems:
            for side, result in zip(make, pair):
                print('          %s %s' % (side, repr(result)[:1500]))
    print('%d scenarios, %d different' % (len(results) // 2, failures))
    raise SystemExit(bool(failures))


if __name__ == '__main__':
    main()
