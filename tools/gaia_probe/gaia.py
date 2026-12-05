"""Small GAIA-over-BLE test client for FiiO/Qualcomm devices. Usage: py gaia.py ADDR script.json"""
import asyncio, json, struct, sys, time
from bleak import BleakClient
CMD="00001101-d102-11e1-9b23-00025b00a5a5"; RSP="00001102-d102-11e1-9b23-00025b00a5a5"
FILT="BYPASS LP1 HP1 AP1 LS1 HS1 TILT1 LP2 HP2 AP2 LS2 HS2 TILT2 PEQ".split()
class Gaia:
    def __init__(s, c): s.c=c; s.q=asyncio.Queue(); s.log=[]
    async def start(s): await s.c.start_notify(RSP, lambda h,d: s.q.put_nowait(bytes(d)))
    async def cmd(s, cmd, payload=b"", timeout=2.0):
        pkt=bytes([0,0x0a,cmd>>8,cmd&0xff])+bytes(payload)
        while not s.q.empty(): s.log.append(("stray", s.q.get_nowait().hex(" ")))
        await s.c.write_gatt_char(CMD, pkt, response=True)
        end=time.monotonic()+timeout
        while True:
            try: r=await asyncio.wait_for(s.q.get(), max(0.05,end-time.monotonic()))
            except asyncio.TimeoutError: s.log.append((pkt.hex(" "),None)); return None
            s.log.append((pkt.hex(" "), r.hex(" ")))
            if ((r[2]<<8)|r[3]) == (cmd|0x8000): return r
    async def get_param(s, band, field):
        r=await s.cmd(0x029A, [1,(band<<4)|field])
        if not r or len(r)<9 or r[4]!=0: return None, (r.hex(" ") if r else None)
        return struct.unpack(">H", r[7:9])[0], r.hex(" ")
    async def set_param(s, band, field, raw, recalc=1):
        r=await s.cmd(0x021A, [1,(band<<4)|field]+list(struct.pack(">H", raw & 0xFFFF))+[recalc])
        return r[4] if r else None
    async def bands(s, n=10):
        out=[]
        for b in range(1,n+1):
            v=[ (await s.get_param(b,f))[0] for f in range(4)]
            out.append({"band":b,"filter":v[0],"hz":None if v[1] is None else v[1]/3,
                        "db":None if v[2] is None else struct.unpack(">h",struct.pack(">H",v[2]))[0]/60,
                        "q":None if v[3] is None else v[3]/4096,"raw":v})
        return out
def fmt(bs):
    out=[]
    for x in bs:
        if None in x["raw"]: out.append(f"  b{x['band']:>2} unreadable {x['raw']}"); continue
        f=x["filter"]; out.append(f"  b{x['band']:>2} {FILT[f] if f<len(FILT) else f:>6} {x['hz']:>8.1f} Hz {x['db']:+6.2f} dB Q {x['q']:.3f}")
    return chr(10).join(out)
async def session(addr, fn, tries=4):
    from bleak.exc import BleakError
    for i in range(tries):
        try:
            async with BleakClient(addr, timeout=25, winrt=dict(use_cached_services=False)) as c:
                await asyncio.sleep(1.5)          # let Windows finish LE service setup
                g=Gaia(c); await g.start(); return await fn(g)
        except (BleakError, OSError, asyncio.TimeoutError) as e:
            print(f"[attempt {i+1} failed: {e}]"); await asyncio.sleep(8)
    raise SystemExit("could not hold a connection")
