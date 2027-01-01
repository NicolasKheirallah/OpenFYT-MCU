"""Run the shared scenarios and check that broken ones are refused.

    python3 scenario_test.py openfyt-scenario
"""
import subprocess
import sys
import tempfile
from pathlib import Path

runner = sys.argv[1]
files = sorted(p for p in (Path(__file__).resolve().parents[1] / 'scenarios').glob('*.txt'))
assert len(files) >= 6


def run(text):
    with tempfile.NamedTemporaryFile('w', suffix='.txt') as file:
        file.write(text)
        file.flush()
        return subprocess.run([runner, file.name], capture_output=True, text=True, timeout=30)


for path in files:
    done = subprocess.run([runner, str(path)], capture_output=True, text=True, timeout=30)
    assert done.returncode == 0, path.name + '\n' + '\n'.join(done.stdout.splitlines()[-5:])
    again = subprocess.run([runner, str(path)], capture_output=True, text=True, timeout=30)
    assert again.stdout == done.stdout, path.name + ' is not repeatable'

# With PA3 unqualified the same high input must not wake the parked host.
park = (files[0].parent / 'park-wake.txt').read_text()
unarmed = run(park.replace('host_armed on', 'host_armed off'))
assert unarmed.returncode == 1 and '143680 ' in unarmed.stdout.splitlines()[-2]
assert 'expectation failed (power sleep)' in unarmed.stdout

# The output also includes power-transition messages and a summary. Keep only
# inputs and audio assertions, then test both replay and a deliberately bad edge.
trace = run((files[0].parent / 'audio.txt').read_text())
replay = ''.join(line + '\n' for line in trace.stdout.splitlines()
                 if line.split()[1] not in ('power', 'passed,', 'trace'))
assert 'expect mute_mask' in replay and 'expect amp on' in replay
assert run(replay).returncode == 0
assert run(replay.replace('expect amp on', 'expect amp off', 1)).returncode == 1

good = '0 acc on\n3000 expect power run\n'
assert run(good).returncode == 0 and run(good.replace('\n', '\r\n')).returncode == 0
for bad, reason in (
        ('0 acc on\n3000 expect power sleep\n', 'line 2: expectation failed'),
        ('10 acc on\n9 acc off\n', 'line 2: time goes back'),
        ('0 acc maybe\n', 'on or off'), ('x acc on\n', 'bad time'), ('0 fly\n', 'unknown command'),
        ('-1 acc on\n', 'bad time'), ('99999999999 acc on\n', 'bad time'), ('0\n', 'time and command'),
        ('0 send 1ff\n', 'bad byte'), ('0 send\n', 'no payload'), ('0 supply 256\n', '0 to 255'),
        ('0 steering 6 1\n', 'channel and level'), ('0 expect door on\n', 'unknown line'),
        ('0 expect power up\n', 'unknown power'), ('0 send ' + '01 ' * 80 + '\n', 'line too long'),
        ('0 acc on\n', '0 checks'), ('', '0 checks')):
    done = run(bad)
    assert done.returncode == 1 and reason in done.stdout, (bad[:40], done.stdout)
print('scenarios: ok, %d files' % len(files))
