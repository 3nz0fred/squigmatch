import asyncio, sys
from winrt.windows.devices.bluetooth import BluetoothDevice, BluetoothCacheMode
from winrt.windows.storage.streams import DataReader
async def main(mac):
    d = await BluetoothDevice.from_bluetooth_address_async(int(mac,16))
    r = await d.get_rfcomm_services_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
    for s in r.services:
        u=str(s.service_id.uuid)
        attrs = await s.get_sdp_raw_attributes_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
        info={}
        for k in (0x0001,0x0004,0x0100,0x0101,0x0102):
            if attrs.has_key(k):
                buf=attrs.lookup(k); rd=DataReader.from_buffer(buf); b=bytes(rd.read_bytes(buf.length)) if False else None
                try:
                    arr=bytearray(buf.length); rd.read_bytes(arr); b=bytes(arr)
                except Exception as e: b=repr(e)
                info[hex(k)]=b if isinstance(b,str) else b.hex(" ")
        print(u, s.connection_service_name.split("#")[-1], info)
asyncio.run(main(sys.argv[1]))
