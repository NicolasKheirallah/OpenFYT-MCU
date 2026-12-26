"""Replay a synthetic trace or exercise the trace interface."""
import json
import re
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from trace_check import check  # noqa: E402

sim = sys.argv[1]
def run(commands, grace="1000", sleep="5000"):
    p = subprocess.run([sim,"--trace",grace,sleep],input=commands,
                       text=True,capture_output=True,check=True,timeout=10)
    return p.stdout

def replay(text):
    rows = text.splitlines()
    if len(rows)<2:
        raise ValueError("incomplete")
    header=json.loads(rows[0])
    if header["schema"]!="openfyt.trace/1" or header["source"]!="synthetic":
        raise ValueError("unsupported source")
    commands=[]
    for row in rows[1:-1]:
        cmd=json.loads(row)["input"]
        if not re.fullmatch(r"on|off|wait [0-9]+",cmd):
            raise ValueError("invalid input")
        commands.append(cmd+"\n")
    actual=run("".join(commands),header["grace_ms"],header["sleep_ms"])
    if actual.splitlines()!=rows:
        raise ValueError("trace mismatch or missing completion record")

if len(sys.argv)==3:
    replay(Path(sys.argv[2]).read_text())
    print("Trace replay matched")
else:
    text=run("on\noff\nwait 6000\non\n")
    replay(text)
    assert json.loads(text.splitlines()[3])["edges"]==[
        {"ms":"1000","from":"grace","to":"sleeping"},
        {"ms":"6000","from":"sleeping","to":"off"}]
    assert len(json.loads(run("on\noff\n","0","0").splitlines()[2])["edges"])==3
    assert run("on\non\n")!=run("on\nwait 0\n")
    assert run("on\noff\nwait 6000\n","1000","4000")!=run("on\noff\nwait 6000\n")
    for bad in (text.replace('synthetic','live'),text.replace('"seq":2','"seq":4'),
                '\n'.join(text.splitlines()[:-1]),text.replace('6000','5999',1)):
        try:
            replay(bad)
        except (ValueError, KeyError):
            continue
        raise AssertionError("accepted corrupt trace")
    # The published schema accepts every producer's output and nothing else.
    assert check(text)=="synthetic, 4 steps, complete"
    for n in (2**53-1,2**53+1,2**63-1,2**63,2**64-1):
        big=run("wait %d\n"%n)
        check(big)
        assert '"ms":"%d"'%n in big
    lines=text.splitlines()
    end='{"complete":false,"steps":4,"dropped":2,"interrupted":false}'
    point='{"checkpoint":2,"phase":"grace","ms":"0","remaining_ms":"1000","starts":"1","wakes":"0"}'
    short="\n".join([lines[0],point,*lines[3:5],end])
    assert check(short)=="synthetic, 4 steps, first 2 dropped"
    for bad in (text.replace("synthetic","live"),text.replace("trace/1","trace/2"),"\n".join(lines[:-1]),
                "\n".join(lines[1:]),"\n".join(lines[:2]+lines[3:]),text.replace('"ms":"0"','"ms":0'),
                text.replace('"wakes":"0"','"wakes":"0","extra":"1"',1),text.replace('"seq":1','"seq":true'),
                text.replace('"seq":1','"seq":1,"seq":1'),text.replace('"0"','"18446744073709551616"',1),
                text.replace('"0"','null',1),short.replace(point+"\n",""),short.replace('"dropped":2','"dropped":1'),""):
        try:
            check(bad)
        except ValueError:
            continue
        raise AssertionError("schema accepted: "+bad[:120])
