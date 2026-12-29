"""Tanchjim modular Bluetooth TWS plugin (MINO, REVO/SOVA, RITA, ECHO GAIA v4)."""
from .. import tanchjim_bt
from . import DeviceModule, register_module

register_module(DeviceModule(
    family=tanchjim_bt.FAMILY, vendor="Tanchjim", transports=("bluetooth",),
    driver_cls=tanchjim_bt.TanchjimBtDriver, match_bluetooth=tanchjim_bt.match_bluetooth, priority=35,
    settings_supported=("anc", "touch", "voice_prompt", "game_mode", "ldac", "peq"),
))
