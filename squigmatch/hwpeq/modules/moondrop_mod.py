"""Moondrop modular USB (FreeDSP v2/v3) + Bluetooth (GAIA v3/v4 TWS) protocol plugins."""
from .. import moondrop, moondrop_bt
from . import DeviceModule, register_module

register_module(DeviceModule(
    family=moondrop.FAMILY, vendor="Moondrop / ddHiFi", transports=("usb",),
    driver_cls=moondrop.MoondropDriver, match_usb=moondrop.match, priority=25,
    settings_supported=("firmware_version", "sku_sn", "dac", "gain", "led", "volume", "mic_offset"),
))
register_module(DeviceModule(
    family=moondrop_bt.FAMILY, vendor="Moondrop", transports=("bluetooth",),
    driver_cls=moondrop_bt.MoondropBtDriver, match_bluetooth=moondrop_bt.match_bluetooth, priority=30,
    settings_supported=("anc", "touch", "gain", "game_mode", "voice_prompt", "peq"),
))
