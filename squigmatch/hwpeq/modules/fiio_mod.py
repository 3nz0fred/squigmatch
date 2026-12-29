"""FiiO / JadeAudio / SnowSky modular USB + Bluetooth protocol plugins."""
from .. import fiio, fiio_bt, gaia1, gaia3
from . import DeviceModule, register_module

register_module(DeviceModule(
    family=fiio.FAMILY, vendor="FiiO / JadeAudio / SnowSky", transports=("usb",),
    driver_cls=fiio.FiioDriver, match_usb=fiio.match, priority=20,
    settings_supported=("dac_filter", "gain", "led_rgb", "uac_mode", "volume_balance", "mic", "screen"),
))
register_module(DeviceModule(
    family=fiio_bt.FAMILY, vendor="FiiO / JadeAudio / SnowSky", transports=("bluetooth",),
    driver_cls=fiio_bt.FiioBtDriver, match_bluetooth=fiio_bt.match_bluetooth, priority=20,
    settings_supported=("eq_switch", "presets", "multi_slot_peq", "master_gain", "dac_filter", "gain", "led"),
))
register_module(DeviceModule(
    family=gaia1.FAMILY, vendor="FiiO / Qualcomm GAIA v1", transports=("bluetooth",),
    driver_cls=gaia1.GaiaV1Driver, priority=80,
))
register_module(DeviceModule(
    family=gaia3.FAMILY, vendor="FiiO / Qualcomm GAIA v3", transports=("bluetooth",),
    driver_cls=gaia3.GaiaV3Driver, priority=81,
))
