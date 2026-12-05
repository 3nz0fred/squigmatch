import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
def s16(v): return struct.unpack(">h",struct.pack(">H",v))[0]
async def body(g):
    if True:
        tests=[("b3 gain +3 dB",3,2,180),("b3 freq 150 Hz",3,1,450),("b3 Q 2.0",3,3,8192),("b3 gain -4.5 dB",3,2,-270),("b3 freq 125 Hz (restore)",3,1,375)]
        for name,b,f,raw in tests:
            st=await g.set_param(b,f,raw,1); back,hx=await g.get_param(b,f)
            ok = back is not None and (back if f!=2 else s16(back)) == raw
            print(f"{name:26} set status={st} read={back if f!=2 else (None if back is None else s16(back))} {'OK' if ok else 'MISMATCH '+str(hx)}")
        r=await g.cmd(0x0220,[1]); print("user EQ on  ->", r.hex(" ") if r else None)
        r=await g.cmd(0x02A0); print("user EQ get ->", r.hex(" ") if r else None)
        # group write: bands 1 and 2 gain to +1.0/+2.0 dB, recalc 1
        items=[((1<<4)|2,60),((2<<4)|2,120)]
        p=list(struct.pack(">H",len(items)))
        for pid,val in items: p+= [1,pid]+list(struct.pack(">H",val&0xFFFF))
        p+=[1]
        r=await g.cmd(0x021B,p); print("group set   ->", r.hex(" ") if r else None)
        print(fmt(await g.bands()))
        print("eq bank ->", (await g.cmd(0x294)).hex(" "))
asyncio.run(session(sys.argv[1], body))
