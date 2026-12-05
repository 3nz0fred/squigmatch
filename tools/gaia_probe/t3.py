import asyncio, sys, os, struct, time
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
def s16(v): return struct.unpack(">h",struct.pack(">H",v))[0]
# a realistic fit: (filter, Hz, dB, Q). 10=LS2 11=HS2 13=PEQ
FIT=[(10,105,4.0,0.70),(13,180,-2.5,1.2),(13,450,1.5,0.9),(13,1200,-1.0,2.0),(13,2900,3.0,1.6),
     (13,4800,-3.5,3.0),(13,6300,2.0,4.0),(13,8500,-4.0,2.5),(13,11000,1.5,1.5),(11,12000,-2.0,0.70)]
async def body(g):
    for f in range(4):
        v,hx=await g.get_param(0,f); print("band0 field",f,"->",hx)
    t=time.monotonic(); bad=0
    for i,(ft,hz,db,q) in enumerate(FIT,1):
        for field,raw in ((0,ft),(1,round(hz*3)),(2,round(db*60)),(3,round(q*4096))):
            st=await g.set_param(i,field,raw,1); bad+= st!=0
    print(f"wrote 40 params in {time.monotonic()-t:.1f}s, non-OK statuses: {bad}")
    bs=await g.bands(); print(fmt(bs))
    worst=max((abs(b['hz']-hz)/hz*100, abs(b['db']-db), abs(b['q']-q)) for b,(ft,hz,db,q) in zip(bs,FIT))
    print("filters match:", [b['filter'] for b in bs]==[x[0] for x in FIT])
    print("max errors (Hz %, dB, Q) per band:", [ (round(abs(b['hz']-hz)/hz*100,2), round(abs(b['db']-db),3), round(abs(b['q']-q),4)) for b,(ft,hz,db,q) in zip(bs,FIT)])
asyncio.run(session(sys.argv[1], body))
