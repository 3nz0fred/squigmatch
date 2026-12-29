"""Qudelix modular USB HID (5K, 5K Plus, Link, T71 NXP) + Bluetooth SPP plugin."""
from .. import qudelix
from . import DeviceModule, register_module


def _match_bt(squashed: str, key: str, product: str, address: str):
    if "QUDELIX" in squashed:
        return qudelix.make_info_bt(key, product, address)
    return None


register_module(DeviceModule(
    family=qudelix.FAMILY, vendor="Qudelix", transports=("usb", "bluetooth"),
    driver_cls=qudelix.QudelixDriver, match_usb=qudelix.match, match_bluetooth=_match_bt, priority=10,
    settings_supported=("dev_info", "dev_config", "dac_filter", "amp_power", "volume", "xfeed", "battery_care", "bt_codec", "uac"),
))
