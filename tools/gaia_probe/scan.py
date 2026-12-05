import asyncio
from bleak import BleakScanner
async def main():
    found = await BleakScanner.discover(timeout=12, return_adv=True)
    for addr,(d,adv) in sorted(found.items(), key=lambda x:-x[1][1].rssi):
        name = adv.local_name or d.name or ""
        mfr = {hex(k): v.hex() for k,v in adv.manufacturer_data.items()}
        if any(t in name.upper() for t in ("FIIO","BTR","RETRO")) or "0x2a8" in str(mfr) or adv.rssi > -60:
            print(addr, repr(name), adv.rssi, "uuids", adv.service_uuids, "mfr", mfr)
asyncio.run(main())
