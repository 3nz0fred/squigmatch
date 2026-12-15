import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
async def body(g):
    st=await g.set_param(0,1,-600,1); v,hx=await g.get_param(0,1)
    print("set master -10 dB status",st,"read",hx,"=",struct.unpack(">h",struct.pack(">H",v))[0]/256,"dB")
asyncio.run(session(sys.argv[1], body))
