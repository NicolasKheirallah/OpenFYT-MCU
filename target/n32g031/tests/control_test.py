"""Check control.py against the built image and over a pseudo terminal.

    python3 control_test.py openfyt.bin Stm32ud.bin [ORIGINAL.hex ORIGINAL_Stm32ud.bin]
"""
import builtins
import contextlib
import io
import json
import os
import sys
import tempfile
import tty
from pathlib import Path

import rig
import control
from control import Client, Serial, Simulated, frame

image, update = sys.argv[1:3]


def run(*args, answer=''):
    out, real = io.StringIO(), builtins.input
    builtins.input = lambda prompt='': answer
    try:
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            try:
                code = control.main(args)
            except SystemExit as stop:
                code = stop.code
    finally:
        builtins.input = real
    return code, out.getvalue()


sim = 'sim:' + image
code, text = run(sim, 'report')
assert code == 0 and 'OpenFYT up' in text and '0 faults, storage empty' in text, text
code, text = run(sim, 'diag')
assert code == 0 and 'diag supply=' in text and 'bus_err=0' in text, text
code, text = run(sim, 'blackbox')
assert code == 0 and 'blackbox fault_pc=0x00000000' in text and 'events=' in text, text
code, text = run(sim, 'features')
assert code == 0 and 'features=0x007FFFFF' in text, text
code, text = run(sim, 'diag')
assert code == 0 and 'can_total(rx=0 queued=0 sent=0 ' in text and 'damaged=0 tx_pin=' in text, text
code, text = run(sim, 'can-status')
assert code == 0 and 'can_status proto=' in text and 'hw_baud=38400' in text, text
code, text = run(sim, 'can-baud', '57600')
assert code == 0, text
code, text = run(sim, 'can-profile', '1', '--auto-ack', '1')
assert code == 0, text
code, text = run(sim, 'can-vehicle', '3', '25', '50')
assert code == 0 and 'vehicle flags=0x03 speed=25kmh illum=50%' in text, text
code, text = run(sim, 'can-reset')
assert code == 0, text
code, text = run(sim, 'can-clear')
assert code == 0 and 'CAN-box counters cleared' in text, text
code, text = run(sim, 'config')
assert code == 0 and 'policy low=' in text and 'bus_sum=' in text, text
code, text = run(sim, 'temp', '68')
assert code == 0 and 'soc temp 68 C' in text, text
code, text = run(sim, 'rgb', '200', '100', '50', '--night', '40')
assert code == 0 and 'rgb (200,100,50) night 40%' in text, text
code, text = run(sim, 'set', 'brightness', '40')
assert code == 0 and 'brightness 40' in text, text
code, text = run(sim, 'watch', '--seconds', '0')
assert code == 0, text
code, text = run(sim, 'watch', '--seconds', '3')
assert code == 0, text
import tempfile
with tempfile.TemporaryDirectory() as tmp:
    jpath = Path(tmp) / 'capture.jsonl'
    code, _ = run(sim, 'watch', '--seconds', '1', '--jsonl', str(jpath))
    assert code == 0 and jpath.is_file(), code
assert control.describe(b'\x01\0\0\x32').endswith('ignition off')
assert control.describe(b'\x34\x05\x02').endswith('key 5 long')
assert control.describe(b'\x34\x05\x03').endswith('key 5 double-click')
code, text = run(sim, 'why')
assert code == 0 and 'PA13 is not driven yet' in text, text
code, text = run(sim, 'audio-trace')
assert code == 0 and 'PB13 low' in text and 'power run' in text, text
code, text = run(sim, 'audio-stats', '--clear')
assert code == 0 and 'amp_starts=0' in text, text
with tempfile.TemporaryDirectory() as folder:
    saved = str(Path(folder, 'audio.json'))
    code, text = run(sim, 'audio-config', '--export', saved, 'amp_rest_ds=20', 'source_gain:1=2', 'reverse_gain=0')
    assert code == 0 and json.loads(text)['options']['source_gain'] == [{'source': 1, 'gain': 2}] and json.loads(text)['changed'], text
    assert json.loads(text)['options']['reverse_gain'] == 0 and json.loads(text)['options']['call_gain'] is None, text
    assert run(sim, 'audio-config', '--load', saved)[0] == 0
    assert run(sim, 'audio-config', '--export', saved)[0] == 1          # Never overwrites a backup.
assert run(sim, 'audio-config', 'amp_rest_ds=101')[0] == 1 and run(sim, 'audio-config', 'nonsense=1')[0] == 1
code, text = run(sim, '--json', 'audio-test')
steps = [json.loads(line) for line in text.splitlines()]
assert code == 0 and len(steps) == len(control.SELF_TEST), text
assert [step['gain'] for step in steps[6:10]] == [0, 1, 2, 3], text
for values in (bytes(24), bytes([1, 4, 7, 1]) + bytes(10) + bytes([3, 1, 5, 20, 20, 90, 20, 5, 7, 0])):
    assert control.audio_bytes(control.audio_fields(values)) == values
for bad in (('set', 'brightness', '101'), ('set', 'gain', '-1'), ('send', 'eb0001'), ('send', ''),
            ('config', '24', '1'), ('temp', '200'), ('rgb', '300', '0', '0'), ('watch', '--seconds', '-1')):
    assert run(sim, *bad)[0] == 2, bad
# Installation needs both files to be valid and the typed confirmation, before anything is opened.
assert run('/nonexistent', 'install', update)[0] == 2
assert run('/nonexistent', 'install', image, '--original', update)[0] == 2
code, text = run('/nonexistent', 'install', update, '--original', update, answer='yes')
assert code == 1 and 'Nothing sent' in text, text

# The tool must keep the controller satisfied for longer than its host timeout.
link = Simulated(image)
client, seen = Client(link), []
while link.now() < 30:
    seen += client.poll()
assert link.machine.pin('B', 3) and b'\x01\x00\x12\x00' not in seen

# Serial port settings and framing, with split and damaged input.
ours, theirs = os.openpty()
try:
    tty.setraw(theirs)
    port = Serial(os.ttyname(theirs))
except OSError as err:
    print('control: skipping pty test (%s)' % err)
else:
    client = Client(port)
    reply = frame(b'\x0b\x04\x07')
    os.write(ours, b'noise' + reply[:3])
    assert client.poll(frame(b'\x0b\x03\x07')) == []
    assert frame(b'\x0b\x03\x07') in os.read(ours, 100)
    os.write(ours, reply[3:])
    assert client.poll() == [b'\x0b\x04\x07']
    port.close()
finally:
    os.close(ours)
    os.close(theirs)

if len(sys.argv) > 3:
    stock, original = rig.read_hex(sys.argv[3]), Path(sys.argv[4]).read_bytes()
    link = Simulated(None, stock)
    before = bytes(link.machine.flash)
    control.install(link, Path(update).read_bytes())
    link.machine.run(6000)
    link.machine.take()
    assert Client(link).ask(b'\xf0', b'\xf0\x01'), 'replacement does not answer after installation'
    control.install(link, original)
    link.machine.run(6000)
    after = bytes(link.machine.flash)
    size = len(original) - 1
    assert after[0x2000:0x2000 + size] == original[:size] and after[:0x1E00] == before[:0x1E00]
    print('installed and restored')
print('control: ok')
