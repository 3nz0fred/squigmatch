"""GAIA over classic RFCOMM via WinRT. Frame: FF ver flags len vendor(2) cmd(2) payload."""
import asyncio, sys
from winrt.windows.devices.bluetooth import BluetoothDevice, BluetoothCacheMode
from winrt.windows.networking.sockets import StreamSocket
from winrt.windows.storage.streams import DataWriter, DataReader, InputStreamOptions
class Spp:
    async def open(s, mac, idx=0):
        d=await BluetoothDevice.from_bluetooth_address_async(int(mac,16))
        r=await d.get_rfcomm_services_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
        svcs=[x for x in r.services if str(x.service_id.uuid).startswith("00001101")]
        sv=svcs[idx]; s.sock=StreamSocket()
        await s.sock.connect_async(sv.connection_host_name, sv.connection_service_name)
        s.w=DataWriter(s.sock.output_stream); s.r=DataReader(s.sock.input_stream); s.r.input_stream_options=InputStreamOptions.PARTIAL
        print("connected to", sv.connection_service_name.split("#")[-1])
    async def send(s, b):
        s.w.write_bytes(bytes(b)); await s.w.store_async()
    async def recv(s, timeout=2.0):
        try: n=await asyncio.wait_for(s.r.load_async(256), timeout)
        except asyncio.TimeoutError: return None
        arr=bytearray(n); s.r.read_bytes(arr); return bytes(arr)
    async def gaia(s, cmd, payload=b"", ver=1, vendor=0x000A):
        pkt=bytes([0xFF,ver,0,len(payload),vendor>>8,vendor&0xff,cmd>>8,cmd&0xff])+bytes(payload)
        await s.send(pkt); r=await s.recv(); print(f"  -> {pkt.hex(' ')}\n  <- {r.hex(' ') if r else None}"); return r
    def close(s): s.sock.close()
async def main(mac, idx):
    s=Spp(); await s.open(mac, idx)
    print("GAIA v1 get API version:"); r=await s.gaia(0x0300)
    if not r:
        print("GAIA v1 app version:"); r=await s.gaia(0x0304)
    if not r:
        for vend in (0x001D, 0x000A):
            print(f"GAIA v3 core get API version, vendor {vend:04x}:"); r=await s.gaia(0x0000, ver=3, vendor=vend)
            if r: break
    s.close()
if __name__=="__main__": asyncio.run(main(sys.argv[1], int(sys.argv[2]) if len(sys.argv)>2 else 0))
