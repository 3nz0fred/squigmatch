import asyncio, sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from gaia_spp import Spp
async def main(mac):
    s=Spp(); await s.open(mac, 0)
    r=await s.gaia((5<<9)|5, bytes([0,9]), ver=3, vendor=0x001D)
    if r and len(r)>10 and r[6]&0x01:
        p=r[8:]; print("start",p[0],"end",p[1])
        for i in range(10):
            fq,q,t,g=struct.unpack(">HHBh", p[2+7*i:9+7*i])
            print(f"  band {i}: raw freq {fq} (/3={fq/3:.1f} Hz)  q {q} (/4096={q/4096:.3f})  type {t}  gain {g} (/60={g/60:+.2f} dB)")
    s.close()
asyncio.run(main(sys.argv[1]))
