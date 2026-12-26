"""Execute a freestanding test image and compare it to the native implementation."""
import argparse
import ctypes
import random
import struct
import zlib
from pathlib import Path
from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_HOOK_CODE, UC_HOOK_BLOCK, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_PROT_READ, UC_PROT_WRITE, UC_PROT_EXEC
from unicorn.arm_const import UC_CPU_ARM_CORTEX_M0, UC_ARM_REG_PC, UC_ARM_REG_SP

ROM, RAM, STORAGE = 0x00100000, 0x20100000, 0x30100000
ROM_SIZE, RAM_SIZE = 32768, 8192
LIMIT = 100000
FIELDS = ("result now phase remaining token starts wakes stale timeouts ignition lost count "
          "last_ms last_from last_to last_cause last_token version storage sequence record "
          "boot_ms grace_ms response_ms retention_ms newest_record "
          "sent0 sent1 sent2 sent3 session warm phase_known prior_phase frames corrupt foreign "
          "gaps ignition_level bounces").split()
REPLY = struct.Struct("<"+"I"*len(FIELDS))
WORD = struct.Struct("<I")
HEAD = 32 # Request, tick, kind, token and four arguments.
SAVE, DISCARD, LEVEL, BYTES = 16, 17, 32, 33
OK, EMPTY, RECOVERED, SUSPECT, UNCOMMITTED, DAMAGED, UNKNOWN, CONFLICT = range(8)
ERASED = 0xffffffff

def check(condition, message):
    if not condition:
        raise AssertionError(message)

class PowerCut(Exception):
    pass

class Store:
    """Two erase units that outlive a processor reset. Programming only clears bits."""
    def __init__(self):
        self.cells=[[ERASED]*8,[ERASED]*8]
        self.changes=self.cut=0
        self.after=self.dead=False

    def change(self,slot,index=None,value=0):
        """Return true when the operation completed with power still present."""
        if self.dead:
            return False
        check(slot<2 and (index is None or index<8),"storage address out of range")
        self.changes+=1
        cut=self.changes==self.cut
        if not cut or self.after:
            if index is None:
                self.cells[slot]=[ERASED]*8
            else:
                check(self.cells[slot][index]==ERASED or value==0,"programmed a used word")
                self.cells[slot][index]&=value
        self.dead=cut
        return not cut

    def arm(self,cut,after=False):
        self.changes,self.cut,self.after,self.dead=0,cut,after,False

class Machine:
    def __init__(self, path):
        self.store=Store()
        self.regs=[0]*5
        self.executed=set()
        cpu = self.cpu = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
        cpu.ctl_set_cpu_model(UC_CPU_ARM_CORTEX_M0)
        cpu.mem_map(ROM,ROM_SIZE,UC_PROT_READ|UC_PROT_EXEC)
        cpu.mem_map(RAM,RAM_SIZE,UC_PROT_READ|UC_PROT_WRITE)
        cpu.mmio_map(STORAGE,4096,self.load,None,self.command,None)
        with path.open("rb") as f:
            elf = ELFFile(f)
            check(elf["e_machine"]=="EM_ARM" and elf["e_flags"]>>24==5,"not an ARM EABI5 image")
            table = list(elf.get_section_by_name(".symtab").iter_symbols())
            check(not [s.name for s in table if s.name and s["st_shndx"]=="SHN_UNDEF"],"undefined symbols")
            self.syms = {s.name:s["st_value"] for s in table}
            self.functions = {s.name:(s["st_value"]&~1,s["st_size"]) for s in table
                              if s["st_info"]["type"]=="STT_FUNC"}
            self.rom_used = sum(s["p_filesz"] for s in elf.iter_segments() if s["p_type"]=="PT_LOAD")
            for seg in elf.iter_segments():
                if seg["p_type"]=="PT_LOAD" and seg["p_filesz"]:
                    addr = seg["p_paddr"]
                    check(ROM <= addr and addr+seg["p_filesz"]<=ROM+ROM_SIZE,"unexpected load region")
                    cpu.mem_write(addr,seg.data())
        self.mail = self.syms["mailbox"]
        self.idle = self.syms["idle_checkpoint"] & ~1
        self.skip_idle = False
        cpu.hook_add(UC_HOOK_CODE,self.pause,begin=self.idle,end=self.idle)
        cpu.hook_add(UC_HOOK_BLOCK,lambda c,address,size,data:self.executed.add(address))
        self.low_water=RAM_SIZE
        self.reset()

    def load(self,cpu,offset,size,data):
        check(size==4 and offset%4==0,"storage access width")
        if offset==16:
            return self.regs[4]
        slot,index=divmod((offset-256)//4,8)
        check(offset>=256 and slot<2,"unmapped storage read")
        return self.store.cells[slot][index]

    def command(self,cpu,offset,size,value,data):
        check(size==4 and offset in (0,4,8,12),"unmapped storage write")
        self.regs[offset//4]=value
        if offset==0:
            check(value in (1,2),"unknown storage command")
            _,slot,index,word,_=self.regs
            done=self.store.change(slot) if value==1 else self.store.change(slot,index,word)
            self.regs[4]=int(done)
            if not done:
                cpu.emu_stop()

    def pause(self,cpu,address,size,user_data):
        if self.skip_idle:
            self.skip_idle=False
        else:
            cpu.emu_stop()

    def reset(self,warm=False):
        """Storage is kept. A power cycle loses RAM and a warm reset leaves it as it was."""
        self.store.arm(0)
        self.cpu.mem_write(self.syms["_guard"],b"\xa5"*(self.syms["_stack"]-self.syms["_guard"]))
        if not warm:
            self.cpu.mem_write(RAM,b"\xa5"*RAM_SIZE)
        sp,pc = struct.unpack("<II",self.cpu.mem_read(ROM,8))
        check(sp==RAM+RAM_SIZE and pc==self.syms["reset_handler"] and pc&1,"invalid initial vectors")
        self.cpu.reg_write(UC_ARM_REG_SP,sp)
        self.cpu.emu_start(pc,0,count=LIMIT)
        self.checkpoint()
        check(not any(self.cpu.mem_read(self.mail,HEAD+REPLY.size+4)),"reset did not clear mailbox")
        self.seq=0

    def checkpoint(self):
        check(self.cpu.reg_read(UC_ARM_REG_PC)==self.idle,"instruction limit or unexpected halt")
        sp = self.cpu.reg_read(UC_ARM_REG_SP)
        check(self.syms["_guard"] < sp <= self.syms["_stack"] and sp%8==0,"invalid stack pointer")
        stack = self.cpu.mem_read(self.syms["_guard"],self.syms["_stack"]-self.syms["_guard"])
        check(stack[:32]==b"\xa5"*32,"stack guard changed")
        self.low_water=min(self.low_water,len(stack)-len(stack.lstrip(b"\xa5")))

    def send(self,tick,kind,token,args=(0,0,0,0)):
        self.seq+=1
        self.cpu.mem_write(self.mail,struct.pack("<8I",self.seq,tick,kind,token,*args))
        self.skip_idle=True
        self.cpu.emu_start(self.idle|1,0,count=LIMIT)
        if self.store.dead:
            raise PowerCut
        self.checkpoint()
        raw = self.cpu.mem_read(self.mail+HEAD,REPLY.size+4)
        check(WORD.unpack_from(raw,REPLY.size)[0]==self.seq,"missing response")
        return dict(zip(FIELDS, REPLY.unpack_from(raw)))

READ=ctypes.CFUNCTYPE(ctypes.c_bool,ctypes.c_void_p,ctypes.c_uint,ctypes.c_uint,ctypes.POINTER(ctypes.c_uint32))
ERASE=ctypes.CFUNCTYPE(ctypes.c_bool,ctypes.c_void_p,ctypes.c_uint)
PROGRAM=ctypes.CFUNCTYPE(ctypes.c_bool,ctypes.c_void_p,ctypes.c_uint,ctypes.c_uint,ctypes.c_uint32)

class Callbacks(ctypes.Structure):
    _fields_=[("context",ctypes.c_void_p),("read",READ),("erase",ERASE),("program",PROGRAM)]

class Native:
    def __init__(self, path):
        self.store=Store()
        self.io=Callbacks(None,READ(self.load),ERASE(lambda c,slot:self.store.change(slot)),
                          PROGRAM(lambda c,*args:self.store.change(*args)))
        self.lib=ctypes.CDLL(str(path.resolve()))
        self.lib.virtual_reset.argtypes=[ctypes.POINTER(Callbacks),ctypes.POINTER(ctypes.c_uint32)]
        self.lib.virtual_reset.restype=None
        words=ctypes.POINTER(ctypes.c_uint32)
        self.lib.virtual_event.argtypes=[ctypes.c_uint32]*3+[words,words]
        self.retained=(ctypes.c_uint32*4)()
        self.lib.virtual_event.restype=None
        self.reset()

    def load(self,context,slot,index,value):
        if self.store.dead:
            return False
        value[0]=self.store.cells[slot][index]
        return True

    def reset(self,warm=False):
        self.store.arm(0)
        if not warm:
            ctypes.memset(self.retained,0xa5,16)
        self.lib.virtual_reset(ctypes.byref(self.io),self.retained)

    def send(self,tick,kind,token,args=(0,0,0,0)):
        buf=(ctypes.c_uint32*len(FIELDS))()
        self.lib.virtual_event(tick,kind,token,(ctypes.c_uint32*4)(*args),buf)
        if self.store.dead:
            raise PowerCut
        return dict(zip(FIELDS,buf))

def verify(machine,host):
    count=0
    def step(tick,kind,reply_token=0,**expect):
        nonlocal count
        args=(tick,kind,reply_token)
        a=machine.send(*args)
        b=host.send(*args)
        check(a==b,(count,args,a,b))
        for key,value in expect.items():
            check(a[key]==value,(args,key,value,a))
        count+=1
        return a

    step(0,1,phase=1,remaining=3000,starts=1)
    step(100,3,1,phase=2)
    step(110,2,phase=3)
    step(1110,0,phase=4,token=2)
    step(1150,1,phase=6,token=3)
    step(1160,5,2,result=2,stale=1)
    step(1200,3,3,phase=2)
    step(1300,2,phase=3)
    step(2301,5,4,phase=5)
    step(2500,1,phase=6,wakes=1)
    step(2750,3,5,phase=2)
    step(2800,4,phase=1)
    step(5800,3,6,phase=7,timeouts=1,result=2)
    step(5900,4,phase=1)
    step(5901,3,7,phase=2)
    step(6000,2,phase=3)
    step(8000,0,phase=7,last_ms=7500,timeouts=2)
    step(8001,0xffffffff,result=3,now=8000)
    step(7999,0,result=4,now=8000)
    machine.reset()
    host.reset()
    step(0,0,phase=0,count=0,stale=0,timeouts=0,starts=0,wakes=0,lost=0)
    step(0x7fffffff,0)
    step(0xfffffffe,1)
    previous=step(10,3,1,phase=2)
    rng=random.Random(7870)
    for _ in range(3000):
        tick=(previous["now"]+rng.choice([0,1,5,20,500,1000,3000,6000]))&0xffffffff
        kind=rng.randrange(6)
        token=rng.choice([previous["token"],previous["token"]+1]) if kind in (3,5) else 0
        previous=step(tick,kind,token)
    check(previous["lost"]>0 and previous["count"]==16,"history saturation untested")
    print(f"{count} matching virtual/host responses. Reset, deadlines, cancellation, stale replies, rollover and loss verified.")

DEFAULTS=(3000,1000,500,5000)
V1=[0x504f4c59,1,21,1234,100,150,12,0xf8bde414]

def verify_storage(machine,host):
    """Persistence across resets, with power removed at every storage operation."""
    count=0
    def both(action):
        nonlocal count
        results=[]
        for side in (machine,host):
            try:
                results.append(action(side))
            except PowerCut:
                results.append("power cut")
        check(results[0]==results[1],results)
        check(machine.store.cells==host.store.cells,"storage contents differ")
        count+=1
        return results[0]
    def expect(reply,**fields):
        for key,value in fields.items():
            check(reply[key]==value,(key,value,reply))
        return reply
    def reboot():
        both(lambda x:x.reset())
        return both(lambda x:x.send(0,0,0))
    def save(values):
        return both(lambda x:x.send(0,SAVE,0,values))
    def fill(cells):
        for side in (machine,host):
            side.store.cells=[list(row) for row in cells]
    def policy(reply):
        return tuple(reply[k] for k in ("boot_ms","grace_ms","response_ms","retention_ms"))
    empty=[ERASED]*8

    first,second,third=(700,200,300,4000),(800,0,400,0),(900,1,1,1)
    fill([empty,empty])
    check(policy(expect(reboot(),storage=EMPTY,sequence=0,record=0,newest_record=2))==DEFAULTS,"defaults")
    expect(both(lambda x:x.send(0,SAVE,1,first)),result=3,storage=EMPTY)
    expect(save((0,0,1,0)),storage=9)
    reply=expect(save(first),storage=OK)
    check(policy(reply)==DEFAULTS,"saved policy applied before reset")
    check(policy(expect(reboot(),storage=OK,sequence=1,record=2))==first,"policy not restored")
    # The restored value must drive an actual deadline, not only the report.
    both(lambda x:x.send(0,1,0))
    expect(both(lambda x:x.send(699,0,0)),phase=1,remaining=1)
    expect(both(lambda x:x.send(700,0,0)),phase=7,timeouts=1)
    expect(save(second),storage=OK)
    one=[list(row) for row in machine.store.cells]

    recovered=0
    starts=(([empty,empty],None),(one,second),([V1,empty],(1234,100,150,12000)))
    for cells,before in starts:
        fill(cells)
        reboot()
        for side in (machine,host):
            side.store.arm(0)
        expect(save(third),storage=OK)
        operations=machine.store.changes
        check(operations==host.store.changes and operations>=9,"unexpected operation count")
        for cut in range(1,operations+1):
            for after in (False,True):
                fill(cells)
                reboot()
                for side in (machine,host):
                    side.store.arm(cut,after)
                check(save(third)=="power cut","save finished without power")
                reply=reboot()
                check(reply["storage"] in (OK,EMPTY,RECOVERED,UNCOMMITTED),reply)
                check(policy(reply) in (before or DEFAULTS,third),reply)
                expect(save(first),storage=OK)
                check(policy(expect(reboot()))==first,"save after recovery was lost")
                recovered+=1

    damaged=[list(row) for row in one]
    damaged[1][3]^=1
    fill(damaged)
    check(policy(expect(reboot(),storage=SUSPECT))==first,"older record not used")
    expect(save(third),storage=SUSPECT)
    check(machine.store.cells==damaged,"evidence was modified")
    expect(both(lambda x:x.send(0,DISCARD,0,(0,0,0,0))),storage=9)
    expect(both(lambda x:x.send(0,DISCARD,0,(1,0,0,0))),storage=OK)
    expect(save(third),storage=OK)
    check(policy(expect(reboot(),storage=OK))==third,"save after discard was lost")
    for version,status in ((3,UNKNOWN),(99,UNKNOWN)):
        foreign=[list(row) for row in one]
        foreign[0][1]=version
        fill(foreign)
        check(policy(expect(reboot(),storage=status))==DEFAULTS,"unsupported version was used")
        expect(save(third),storage=status)
        check(machine.store.cells==foreign,"unsupported record was modified")
    fill([V1,V1])
    check(policy(expect(reboot(),storage=CONFLICT))==DEFAULTS,"conflicting record was used")
    print(f"{count} matching storage steps. {recovered} power cuts recovered.")

READY, ACK, RESTART, NEED_READY, NEED_SLEEP = 1, 2, 3, 65, 66
OFF, BOOT, ACTIVE, GRACE, PENDING, SLEEP, RESUME, DEGRADED = range(8)

def encode(kind,session,token):
    """Written separately from link.c."""
    body=struct.pack("<BBII",1,kind,session,token)
    body+=WORD.pack(zlib.crc32(body))
    return b"".join(bytes([len(part)+1])+part for part in body.split(b"\0"))+b"\0"

def decode(frame):
    check(len(frame)==16 and frame[-1]==0 and 0 not in frame[:-1],"malformed controller frame")
    body,rest=b"",frame[:-1]
    while rest:
        code,rest=rest[0],rest[1:]
        body,rest=body+rest[:code-1]+(b"\0" if rest[code-1:] else b""),rest[code-1:]
    version,kind,session,token,crc=struct.unpack("<BBIII",body)
    check(version==1 and zlib.crc32(body[:10])==crc,"bad controller frame")
    return kind,session,token

class Bench:
    """One virtual timeline shared by both builds, a synthetic host and a lossy link."""
    def __init__(self,machine,host,rng,loss):
        self.sides,self.rng,self.loss=(machine,host),rng,loss
        self.silent=False
        self.steps=0
        self.boots=0
        self.power_on()

    def power_on(self,warm=False):
        for side in self.sides:
            side.reset(warm)
        self.now=0
        self.level=0
        self.noise=0
        self.wire=[] # Pending (time, bytes) toward the controller.
        self.answered=set()
        self.last=None

    def both(self,kind,args=(0,0,0,0)):
        a,b=[side.send(self.now,kind,0,args) for side in self.sides]
        check(a==b,(self.now,kind,args,a,b))
        check(a["result"]==0,a)
        self.steps+=1
        self.observe(a)
        frame=struct.pack("<4I",*[a[f"sent{i}"] for i in range(4)])
        if any(frame):
            self.reply(*decode(frame))
        return a

    def observe(self,r):
        """Safety rules that must hold however the link behaves."""
        prior,self.last=self.last,r
        if prior is None or r["phase"]==prior["phase"]:
            return
        if r["phase"]==ACTIVE:
            check((READY,r["session"],r["last_token"]) in self.answered,"active without a matching reply")
        if r["phase"]==SLEEP:
            check((ACK,r["session"],r["last_token"]) in self.answered,"sleep without a matching reply")
            check(not r["ignition_level"],"sleep with ignition on")

    def reply(self,kind,session,token):
        check(session==self.last["session"] and token==self.last["token"],"request for another state")
        if self.silent or self.rng.random()<self.loss:
            return # The host never saw the request.
        answer=READY if kind==NEED_READY else ACK
        self.answered.add((answer,session,token))
        self.transmit(encode(answer,session,token))

    def announce(self):
        self.boots+=1
        self.transmit(encode(RESTART,0,self.boots))

    def transmit(self,frame):
        rng=self.rng
        copies=1+(rng.random()<self.loss)
        for _ in range(copies):
            data=bytearray(frame)
            if rng.random()<self.loss:
                fault=rng.randrange(3)
                at=rng.randrange(len(data))
                if fault==0:
                    del data[at]
                elif fault==1:
                    data[at]^=1<<rng.randrange(8)
                else:
                    data=bytearray(rng.randbytes(rng.randrange(1,30)))+data
            delay=rng.randrange(1,8) if rng.random()>=self.loss else rng.randrange(8,400)
            self.wire.append((self.now+delay,bytes(data)))

    def run(self,duration,step=10):
        end=self.now+duration
        while self.now<end:
            self.now+=step
            ready=sorted((x for x in self.wire if x[0]<=self.now),key=lambda x:x[0])
            self.wire=[x for x in self.wire if x[0]>self.now]
            data=b"".join(x[1] for x in ready)
            for i in range(0,len(data),12):
                part=data[i:i+12]
                self.both(BYTES,(len(part),*struct.unpack("<3I",part.ljust(12,b"\0"))))
            level=self.level
            if self.noise>0:
                self.noise-=1
                level=self.rng.randrange(2)
            self.both(LEVEL,(level,0,0,0))
        return self.last

def verify_link_cycle(machine,host):
    # Clean link: the complete cycle, then a warm reset that leaves old replies in flight.
    for side in (machine,host):
        side.store.cells=[[ERASED]*8,[ERASED]*8]
    bench=Bench(machine,host,random.Random(1),0)
    r=bench.run(50)
    check(r["phase"]==OFF and not r["warm"] and r["session"]==1,r)
    bench.level=1
    r=bench.run(200)
    check(r["phase"]==ACTIVE and r["starts"]==1,r)
    bench.level=0
    check(bench.run(1200)["phase"]==SLEEP,bench.last)
    bench.level=1
    r=bench.run(200)
    check(r["phase"]==ACTIVE and r["wakes"]==1 and r["starts"]==1,r)
    old=encode(READY,1,1)
    bench.power_on(warm=True)
    bench.level=1
    r=bench.both(LEVEL,(1,0,0,0))
    check(r["warm"] and r["phase_known"] and r["prior_phase"]==ACTIVE and r["session"]==2,r)
    bench.now=20
    bench.both(LEVEL,(1,0,0,0))
    for part in (old[:12],old[12:]):
        r=bench.both(BYTES,(len(part),*struct.unpack("<3I",part.ljust(12,b"\0"))))
    check(r["phase"]==BOOT and r["foreign"]==1,"reply from an earlier run was accepted")
    check(bench.run(200)["phase"]==ACTIVE,bench.last)
    print(f"{bench.steps} matching steps for sleep, wake, warm reset and an old reply.")

def verify_link_faults(machine,host,seeds):
    """Safety holds at every step of a faulty link, then a clean link always recovers."""
    steps=0
    totals=dict(corrupt=0,stale=0,foreign=0,bounces=0,timeouts=0,wakes=0)
    for seed in seeds:
        rng=random.Random(seed)
        bench=Bench(machine,host,rng,0.4)
        for _ in range(12):
            action=rng.randrange(6)
            if action<3:
                bench.level^=1
                bench.noise=rng.randrange(6)
            elif action==3:
                bench.announce()
            elif action==4:
                for key in totals:
                    totals[key]+=bench.last[key] if bench.last else 0
                wire=[(delay-bench.now,data) for delay,data in bench.wire]
                answered=bench.answered
                bench.power_on(warm=True)
                bench.wire,bench.answered=wire,answered # Replies already on the wire arrive later.
            elif action==5:
                bench.silent=not bench.silent # The host stops answering altogether.
            bench.run(rng.choice((30,150,900,1600)))
        bench.loss=0
        bench.silent=False
        bench.level=0
        bench.run(9000)
        check(bench.last["phase"] in (OFF,DEGRADED),bench.last)
        bench.level=1
        bench.run(500)
        check(bench.last["phase"]==ACTIVE,(seed,bench.last))
        for key in totals:
            totals[key]+=bench.last[key]
        steps+=bench.steps
    check(all(totals.values()),("a fault class was never exercised",totals))
    print(f"{steps} matching link steps. Fault totals: "+", ".join(f"{k} {v}" for k,v in totals.items())+".")

CORE=("policy_load","sup_init","sup_input","sup_edge","retained_start","controller_init")
LINK=("link_feed","link_encode","filter_sample","queue_push","queue_pop","controller_event","controller_poll")
SUITES={
    "lifecycle":(verify,CORE),
    "storage":(verify_storage,CORE+("policy_save","policy_discard")),
    "link":(verify_link_cycle,CORE+LINK),
    "faults-a":(lambda m,h:verify_link_faults(m,h,range(0,30)),CORE+LINK),
    "faults-b":(lambda m,h:verify_link_faults(m,h,range(30,60)),CORE+LINK),
}

def report(machine,functions):
    """Prove that the image ran the code under test, and record its size."""
    for name in functions:
        start,size=machine.functions[name]
        check(any(start<=a<start+size for a in machine.executed),name+" never executed on target")
    fault,size=machine.functions.get("fault_handler",(machine.syms["fault_handler"]&~1,4))
    check(not any(fault<=a<fault+4 for a in machine.executed),"fault handler ran")
    ram=machine.syms["_enoinit"]-RAM
    stack=machine.syms["_stack"]-machine.syms["_guard"]-machine.low_water
    print(f"Emulated image: {machine.rom_used} bytes ROM, {ram} bytes static RAM, {stack} bytes deepest observed stack.")

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("elf",type=Path)
    parser.add_argument("host",type=Path)
    parser.add_argument("suite",nargs="*",help="default: all of "+", ".join(SUITES))
    args=parser.parse_args()
    for name in args.suite or SUITES:
        run,functions=SUITES[name]
        target=Machine(args.elf)
        run(target,Native(args.host))
        report(target,functions)
