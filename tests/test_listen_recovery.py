"""Listening after the sound device is lost, and playing the user's own file. No real sound device is opened."""
from __future__ import annotations

import json
import sys
import time
import types

import numpy as np
import pytest

from squigmatch import audio
from squigmatch.hwpeq import bt_windows, discovery
from squigmatch_mobile import bridge

EQ = json.dumps({"preamp": -2.0, "bands": [{"type": "PK", "fc": 1000, "gain": 2.0, "q": 1.0, "enabled": True}]})


class FakeSound:
    """The parts of `sounddevice` the engine uses. `lost` makes opening fail until PortAudio is started again."""

    def __init__(self):
        self.streams: list = []
        self.lost = False
        self.restarts = 0
        outer = self

        class Stream:
            def __init__(self, **_kw):
                if outer.lost:
                    raise RuntimeError("Error opening OutputStream: Invalid device")
                self.active = False
                self.dead = False
                self.closed = False
                outer.streams.append(self)

            def start(self):
                self.active = True

            def stop(self):
                if self.dead:
                    raise RuntimeError("Unanticipated host error")
                self.active = False

            def close(self):
                self.closed = True

        self.OutputStream = Stream

    def die(self):
        self.streams[-1].active = False
        self.streams[-1].dead = True

    def _terminate(self):
        pass

    def _initialize(self):
        self.restarts += 1
        self.lost = False


@pytest.fixture
def sound(monkeypatch):
    fake = FakeSound()
    monkeypatch.setattr(audio, "sd", fake)
    monkeypatch.setattr(audio, "sf", types.SimpleNamespace(
        read=lambda path, **_kw: (np.zeros((4800, 2), np.float32) + 0.1, 48000)))
    monkeypatch.setattr(audio, "AUDIO_AVAILABLE", True)
    monkeypatch.setattr(bridge, "_ab_player", None)
    return fake


def start(**kw):
    return json.loads(bridge.ab_desk_start(EQ, **kw))


def test_a_dead_stream_does_not_count_as_playing_and_play_opens_a_new_one(sound):
    assert start()["playing"] is True
    sound.die()
    assert json.loads(bridge.ab_desk_state())["playing"] is False
    assert start()["playing"] is True
    assert len(sound.streams) == 2 and sound.streams[0].closed and sound.streams[1].active


def test_stop_after_the_device_is_lost_does_not_fail(sound):
    start()
    sound.die()
    assert json.loads(bridge.ab_desk_stop())["playing"] is False
    assert sound.streams[0].closed
    assert start()["playing"] is True


def test_play_starts_the_sound_system_again_when_the_device_list_is_old(sound):
    start()
    sound.die()
    sound.lost = True
    assert start()["playing"] is True
    assert sound.restarts == 1


def test_the_loaded_file_can_be_chosen_again(sound):
    start()
    st = json.loads(bridge.ab_desk_load_file(r"some\folder\My song.wav"))
    assert (st["source"], st["file"]) == ("custom_file", "My song.wav")
    assert json.loads(bridge.ab_desk_set(source="pink_noise"))["source"] == "pink_noise"
    st = json.loads(bridge.ab_desk_set(source="custom_file"))
    assert (st["source"], st["file"]) == ("custom_file", "My song.wav")
    bridge.ab_desk_set(source="pink_noise")
    assert start(source="custom_file")["source"] == "custom_file"


def test_choosing_the_file_with_none_loaded_says_so(sound):
    assert json.loads(bridge.ab_desk_state())["file"] == ""
    with pytest.raises(ValueError, match="Load an audio file first"):
        bridge.ab_desk_set(source="custom_file", mode="orig")
    assert json.loads(bridge.ab_desk_state())["mode"] == "eq"      # nothing else was changed
    with pytest.raises(ValueError, match="Load an audio file first"):
        bridge.ab_desk_start(EQ, source="custom_file")
    assert sound.streams == []


def test_a_failed_restart_of_the_sound_system_is_tried_again(sound, monkeypatch):
    running = [True]

    def terminate():
        if not running[0]:
            raise RuntimeError("PortAudio not initialized")     # what sounddevice does
        running[0] = False

    def initialize():
        sound.restarts += 1
        if sound.restarts == 1:
            raise RuntimeError("Error initializing PortAudio")
        running[0], sound.lost = True, False

    monkeypatch.setattr(sound, "_terminate", terminate)
    monkeypatch.setattr(sound, "_initialize", initialize)
    start()
    sound.die()
    sound.lost = True
    with pytest.raises(Exception, match="Invalid device"):
        start()
    assert start()["playing"] is True


def test_play_never_restarts_the_sound_system_under_another_stream(sound):
    start()
    sound.die()
    sound.lost = True
    with discovery.SD_LOCK:
        discovery.hold_stream(1)
    try:
        with pytest.raises(Exception, match="Invalid device"):
            start()
        assert sound.restarts == 0
    finally:
        with discovery.SD_LOCK:
            discovery.hold_stream(-1)
    assert start()["playing"] is True


def test_the_bluetooth_silent_stream_is_held_until_it_is_closed(monkeypatch):
    class Stream:
        def __init__(self, **_kw):
            pass

        def start(self):
            pass

        def write(self, _data):
            time.sleep(0.01)

        def stop(self):
            pass

        def close(self):
            pass

    fake = types.SimpleNamespace(
        OutputStream=Stream, _terminate=lambda: None, _initialize=lambda: None,
        query_devices=lambda i=None: {"default_samplerate": 48000} if i is not None else [],
        query_hostapis=lambda i: {"name": "Windows WASAPI"})
    monkeypatch.setitem(sys.modules, "sounddevice", fake)
    monkeypatch.setattr(bt_windows, "_pick_wasapi_output", lambda *a: 0)
    silent = bt_windows.SilentStream("Made-up buds")
    try:
        assert silent.running
        with discovery.SD_LOCK:
            assert discovery.restart_portaudio(fake) is False
    finally:
        silent.close()
    with discovery.SD_LOCK:
        assert discovery.restart_portaudio(fake) is True


def test_the_silent_stream_and_the_device_names_recover_from_a_restart_that_failed(monkeypatch):
    """Play ended PortAudio and could not start it again: the next user of it, not only Play, starts it first."""
    class Stream:
        def __init__(self, **_kw):
            pass

        def start(self):
            pass

        def write(self, _data):
            time.sleep(0.01)

        stop = close = start

    class Sound:
        OutputStream = Stream
        up, fail = True, True

        def _terminate(self):
            if not self.up:
                raise RuntimeError("PortAudio not initialized")
            self.up = False

        def _initialize(self):
            if self.fail:
                raise RuntimeError("Unanticipated host error")
            self.up = True

        def query_devices(self, i=None):
            if not self.up:
                raise RuntimeError("PortAudio not initialized")
            d = {"name": "Headphones (RETRO NANO)", "max_output_channels": 2, "hostapi": 0, "default_samplerate": 48000}
            return d if i is not None else [d]

        def query_hostapis(self, _i):
            return {"name": "Windows WASAPI"}

    def break_it():
        fake.fail = True
        with discovery.SD_LOCK, pytest.raises(RuntimeError):
            discovery.restart_portaudio(fake)
        fake.fail = False

    fake = Sound()
    monkeypatch.setitem(sys.modules, "sounddevice", fake)
    monkeypatch.setattr(discovery, "_portaudio_down", False, raising=False)
    break_it()
    silent = bt_windows.SilentStream("RETRO NANO")
    try:
        assert silent.error == ""
        assert silent.running
    finally:
        silent.close()
    break_it()
    assert discovery.audio_output_names() == ["Headphones (RETRO NANO)"]
