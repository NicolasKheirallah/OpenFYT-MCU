"""Exercise the trace comparison tool and the simulator's error reporting."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

sim = sys.argv[1]
tool = Path(__file__).resolve().parent.parent/"tools"/"trace_diff.py"
BASE = "on\noff\nwait 6000\non\n"

def trace(commands, grace="1000", sleep="5000"):
    return subprocess.run([sim,"--trace",grace,sleep],input=commands,text=True,
                          capture_output=True,check=True,timeout=10).stdout

with tempfile.TemporaryDirectory() as folder:
    a, b = Path(folder)/"a", Path(folder)/"b"
    def diff(left, right, code, words, *options):
        a.write_text(left)
        b.write_text(right)
        p = subprocess.run([sys.executable,str(tool),str(a),str(b),*options],
                           text=True,capture_output=True,timeout=10)
        assert p.returncode==code and words in p.stdout+p.stderr,(p.returncode,p.stdout,p.stderr)
    good = trace(BASE)
    diff(good,good,0,"4 records match")
    diff(good,trace(BASE,"1000","4000"),1,"header, sleep_ms: 5000 != 4000")
    diff(good,trace(BASE.replace("wait 6000","wait 5000")),1,"record 3, input")
    diff(good,trace("on\noff\nwait 6000\n"),1,"record 4, record count: 4 != 3")
    late = good.replace('"ms":"1000","from"','"ms":"1007","from"')
    assert late!=good
    diff(good,late,1,"record 3, edge 1 time: 1000 != 1007")
    diff(good,late,1,"2: off -> grace at 0 ms")
    diff(good,late,1,"edge 1 time","--tolerance-ms","6")
    diff(good,late,0,"match within 7 ms","--tolerance-ms","7")
    # A missing intermediate state is visible although the final snapshot is equal.
    rows = good.splitlines()
    row = json.loads(rows[3])
    del row["edges"][1]
    diff(good,"\n".join(rows[:3]+[json.dumps(row)]+rows[4:]),1,"record 3, edge count: 2 != 1")
    diff(good,good.replace('"wakes":"0"}\n{"complete"','"wakes":"1"}\n{"complete"'),1,"record 4, wakes: 0 != 1")
    for bad in ("",good.replace("trace/1","trace/2"),"\n".join(rows[:-1]),
                "\n".join(rows[:2]+rows[3:]),good.replace('"seq":2','"seq":4'),"[]\n[]\n"):
        diff(good,bad,2,str(b))

for commands, reason in (("on\nbogus\n","syntax"),("on\nwait -1\n","syntax"),("on\n\n","syntax"),
                         ("on\nwait 18446744073709551616\n","number out of range"),
                         ("on\nwait "+"0"*80+"\n","line too long"),
                         (f"wait {2**64-1}\nwait 1\n","time overflow")):
    p = subprocess.run([sim],input=commands,text=True,capture_output=True,timeout=10)
    assert p.returncode==2 and len(p.stdout.splitlines())==1,(commands,p)
    assert p.stderr==f"invalid input or overflow on line 2: {reason}\n",(commands,p.stderr)
