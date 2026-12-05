import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
async def body(g):
    r=await g.cmd(0x0220,[0]); print("user EQ off ->", r.hex(" ") if r else None)
    r=await g.cmd(0x02A0); print("user EQ now ->", r.hex(" ") if r else None)
    v,hx=await g.get_param(0,1); print("master", hx, "=", None if v is None else struct.unpack(">h",struct.pack(">H",v))[0]/256, "dB")
    print(fmt(await g.bands()))
asyncio.run(session(sys.argv[1], body))
