import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia_spp import Spp
V=0x001D
def band(r,i):
    p=r[8:]; return struct.unpack(">HHBh", p[2+7*i:9+7*i])
async def main(mac):
    s=Spp(); await s.open(mac, 0)
    print("SET band 2 gain +3 dB"); await s.gaia((5<<9)|6, bytes([2,2])+struct.pack(">h",180), ver=3, vendor=V)
    await asyncio.sleep(0.3)
    r=await s.gaia((5<<9)|5, bytes([2,2]), ver=3, vendor=V); 
    if r and r[6]&1: print("   band 2 now:", band(r,0))
    print("SET bands 0-9 to a shaped curve (gains only)")
    gains=[240,120,-60,-150,0,60,180,-120,90,-60]
    await s.gaia((5<<9)|6, bytes([0,9])+b"".join(struct.pack(">h",g) for g in gains), ver=3, vendor=V)
    await asyncio.sleep(0.3)
    r=await s.gaia((5<<9)|5, bytes([0,9]), ver=3, vendor=V)
    if r and r[6]&1: print("   gains read:", [band(r,i)[3] for i in range(10)], "match:", [band(r,i)[3] for i in range(10)]==gains)
    print("eq state:"); await s.gaia((5<<9)|0, b"", ver=3, vendor=V)
    print("RESTORE all gains 0"); await s.gaia((5<<9)|6, bytes([0,9])+b"\0\0"*10, ver=3, vendor=V)
    r=await s.gaia((5<<9)|5, bytes([0,9]), ver=3, vendor=V)
    if r and r[6]&1: print("   gains read:", [band(r,i)[3] for i in range(10)])
    s.close()
asyncio.run(main(sys.argv[1]))
