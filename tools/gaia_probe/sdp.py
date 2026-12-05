import asyncio, sys
from winrt.windows.devices.bluetooth import BluetoothDevice, BluetoothCacheMode, BluetoothLEDevice
from winrt.windows.devices.bluetooth.rfcomm import RfcommServiceId
NAMES = {0x1101:"SPP serial port",0x110B:"A2DP sink",0x110C:"AVRCP target",0x110E:"AVRCP",0x111E:"Handsfree",0x1108:"Headset",0x1200:"PnP info",0x1112:"Headset AG"}
async def main(mac):
    addr = int(mac.replace(":",""),16)
    d = await BluetoothDevice.from_bluetooth_address_async(addr)
    print("classic:", d.name, "connected" if d.connection_status==1 else "not connected")
    r = await d.get_rfcomm_services_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
    print("rfcomm query status", r.error)
    for s in r.services:
        u = str(s.service_id.uuid); short = int(u[4:8],16) if u.endswith("-0000-1000-8000-00805f9b34fb") else None
        print("  RFCOMM", u, NAMES.get(short,""), "svc", s.connection_service_name)
    try:
        le = await BluetoothLEDevice.from_bluetooth_address_async(addr)
        if le:
            g = await le.get_gatt_services_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
            print("LE gatt status", g.status)
            for s in g.services:
                print("  GATT", s.uuid)
                c = await s.get_characteristics_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
                for ch in c.characteristics: print("     char", ch.uuid, int(ch.characteristic_properties))
        else: print("no LE device at this address")
    except Exception as e: print("LE error", e)
asyncio.run(main(sys.argv[1]))
