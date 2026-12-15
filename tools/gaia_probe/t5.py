import asyncio, sys, os
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
async def body(g):
    for n,c in (("eq bank",0x294),("user eq on",0x2A0)):
        r=await g.cmd(c); print(n, r.hex(" ") if r else None)
    print(fmt(await g.bands()))
asyncio.run(session(sys.argv[1], body))
