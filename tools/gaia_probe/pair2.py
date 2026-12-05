import asyncio, sys
from winrt.windows.devices.bluetooth import BluetoothLEDevice
from winrt.windows.devices.enumeration import DevicePairingKinds, DevicePairingProtectionLevel
async def main(mac):
    le = await BluetoothLEDevice.from_bluetooth_address_async(int(mac,16))
    cp = le.device_information.pairing.custom
    def on_req(sender, args):
        print("pairing kind", args.pairing_kind, "pin", args.pin); args.accept()
    tok = cp.add_pairing_requested(on_req)
    kinds = DevicePairingKinds.CONFIRM_ONLY | DevicePairingKinds.CONFIRM_PIN_MATCH | DevicePairingKinds.DISPLAY_PIN
    for lvl in (DevicePairingProtectionLevel.ENCRYPTION, DevicePairingProtectionLevel.NONE):
        r = await cp.pair_with_protection_level_async(kinds, lvl)
        print(lvl, "->", r.status)
        if str(r.status).endswith(("PAIRED","ALREADY_PAIRED")): break
    cp.remove_pairing_requested(tok)
asyncio.run(main(sys.argv[1]))
