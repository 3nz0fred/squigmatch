import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
async def body(g):
    for f in (1,3):
        st=await g.set_param(0,f,-2600,1); print("set band0 field",f,"-> status",st)
        for rf in (1,3):
            print("   read field",rf,(await g.get_param(0,rf))[1])
        st=await g.set_param(0,f,-2560,1); print("restore field",f,"status",st)
    print("after restore:", (await g.get_param(0,1))[1])
asyncio.run(session(sys.argv[1], body))
