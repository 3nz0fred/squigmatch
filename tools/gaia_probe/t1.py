import asyncio, json, sys, os
sys.path.insert(0, os.path.dirname(__file__))
from gaia import *
async def main(addr):
    async with BleakClient(addr, timeout=20) as c:
        g=Gaia(c); await g.start()
        st={}
        for name,cmd in (("eq_bank",0x294),("user_eq_on",0x2A0),("bass",0x295),("3d",0x296)):
            r=await g.cmd(cmd); st[name]=r.hex(" ") if r else None
        st["band0"]={f: (await g.get_param(0,f))[1] for f in range(6)}
        bs=await g.bands(); st["bands"]=bs
        json.dump(st, open(os.path.join(os.path.dirname(__file__),"snapshot_before.json"),"w"), indent=1)
        print(json.dumps({k:v for k,v in st.items() if k!="bands"}, indent=1)); print(fmt(bs))
        # band 11/12 probe: does an 11th band exist?
        print("band 11 filter:", await g.get_param(11,0))
asyncio.run(main(sys.argv[1]))
