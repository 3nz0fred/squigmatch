import asyncio, sys, os
sys.path.insert(0, os.path.dirname(__file__))
from gaia_spp import Spp
def v3(feature, pdu, typ=0): return (feature<<9)|(typ<<7)|pdu
async def main(mac):
    s=Spp(); await s.open(mac, 0)
    async def q(name, cmd, payload=b"", vendor=0x001D):
        print(name); return await s.gaia(cmd, payload, ver=3, vendor=vendor)
    for vend in (0x001D,):
        r=await q(f"core get_api_version (v3, vendor {vend:04x})", v3(0,0), vendor=vend)
        if r and r[6]&0x01==0 and len(r)>8: break
    await q("core get_supported_features", v3(0,1), vendor=vend)
    await q("core get_supported_features_next", v3(0,2), vendor=vend)
    for name,pdu,pl in (("mp get_eq_state",0,b""),("mp get_available_presets",1,b""),("mp get_eq_set",2,b""),("mp get_number_of_bands",4,b"")):
        await q(name, v3(5,pdu), pl, vendor=vend)
    s.close()
asyncio.run(main(sys.argv[1]))
