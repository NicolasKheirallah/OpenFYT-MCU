"""Audit the synthetic simulator against an absolute-deadline oracle. Python 3."""
import json
import random
import subprocess
import sys

binary = sys.argv[1] if len(sys.argv)>1 else "./build/openfyt-sim"

def run(lines, grace=1000, sleep=5000, expected=0):
    proc = subprocess.run([binary,str(grace),str(sleep)], input=lines.encode(),
                          capture_output=True, timeout=10)
    if proc.returncode != expected:
        raise AssertionError((expected,proc.returncode,proc.stderr[:100]))
    return [json.loads(row) for row in proc.stdout.splitlines()]

def oracle(commands, grace, sleep):
    now = starts = wakes = 0
    active = False
    released = None
    def phase():
        if active:
            return 'active', 0
        if released is not None:
            if now < released+grace:
                return 'grace', released+grace-now
            if now < released+grace+sleep:
                return 'sleeping', released+grace+sleep-now
        return 'off', 0
    for cmd in commands:
        if cmd == 'on':
            prior = phase()[0]
            starts += prior == 'off'
            wakes += prior == 'sleeping'
            active = True
        elif cmd == 'off':
            if active:
                released = now
            active = False
        else:
            now += int(cmd.split()[1])
        mode,left=phase()
        yield dict(ms=now,phase=mode,remaining_ms=left,starts=starts,wakes=wakes)

rng = random.Random(7870)
total=0
for g in (0,1,7,1000,65536):
    for s in (0,1,19,5000,65535):
        options=['on','off']+['wait '+str(x) for x in (0,1,g,g+s,max(0,g-1),s,100000)]
        cmds=[rng.choice(options) for _ in range(4000)]
        result=run('\n'.join(cmds),g,s)
        if len(result)!=len(cmds):
            raise AssertionError((g,s,len(result)))
        for i,(a,b) in enumerate(zip(result,oracle(cmds,g,s))):
            if a!=b:
                raise AssertionError((g,s,i,a,b))
        total+=len(cmds)
print(total,'synthetic snapshots matched over 25 duration pairs')
def require(test):
    if not test:
        raise AssertionError('probe failed')
require(run('on\nwait 0')==run('on\non'))
require(run('on\noff\nwait 6000')==run('on\noff\nwait 6000',1000,4000))
print('Confirmed identical snapshots for distinct inputs and distinct policies')
maximum=2**64-1
require(run(f'wait {maximum}\nwait 1',expected=2)[0]['ms']==maximum)
require(run('wait 9223372036854775808')[0]['ms']==2**63)
require(run('wait '+'0'*74+'\n')[0]['ms']==0)
require(run('wait '+'0'*74+'\r\n')==run('wait '+'0'*74+'\n'))
print('Confirmed unsigned range, overflow refusal and LF/CRLF boundary parity')
