"""WalkPlay / KT Micro modular USB HID plugins."""
from .. import ktmicro, walkplay
from . import DeviceModule, register_module

register_module(DeviceModule(
    family=walkplay.FAMILY, vendor="WalkPlay / Tanchjim TTGK", transports=("usb",),
    driver_cls=walkplay.WalkPlayDriver, match_usb=walkplay.match, priority=40,
    settings_supported=("firmware_version", "dac_filter", "dac_mode", "gain", "balance", "volume", "adc_mic_eq"),
))
register_module(DeviceModule(
    family=ktmicro.FAMILY, vendor="KT Micro / Tanchjim DSP", transports=("usb",),
    driver_cls=ktmicro.KtMicroDriver, match_usb=ktmicro.match, priority=45,
    settings_supported=("eq_registers", "adc_mic_gain", "flash_save"),
))
