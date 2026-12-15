"""looks_like_audio: hide mice and keyboard receivers, keep DACs."""
from squigmatch.hwpeq import discovery
from squigmatch.hwpeq.discovery import UsbCandidate, looks_like_audio
from squigmatch.hwpeq.registry import identify


def check(c, outputs=()):
    return looks_like_audio(c, identify(c), outputs)


def test_supported_fiio_devices_are_audio():
    for c in (UsbCandidate(0x2972, 0x0104, "FIIO KA15", "FIIO", "", "p", 0, 0x000C),
              UsbCandidate(0x2972, 0x0126, "SNOWSKY Melody", "FIIO", "", "p", 0, 0x000C),
              UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "FiiO", "ABCDEF0123456789", "p", 2, 0xFFA0),
              UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "GuangZhou FiiO Electronics Co.,Ltd", "", "p", 3, 0x0001)):
        assert check(c)


def test_known_unsupported_audio_devices_stay_listed():
    duyou = UsbCandidate(0x3302, 0x3349, "DUYOU CX31993+97220PROMAX", "TTGK Technology Co.,Ltd", "", "p", 2, 0x000C)
    info = identify(duyou)
    assert info.family == "unsupported" and info.params.get("audio")
    assert check(duyou)
    assert check(UsbCandidate(0x152A, 0x8750, "Some Topping thing", "", "", "p", 0, 0))
    assert check(UsbCandidate(0x35D8, 0x1496, "Moondrop FreeDSP", "", "", "p", 0, 0))


def test_mouse_receivers_are_hidden():
    assert not check(UsbCandidate(0x046D, 0xC52B, "USB Receiver", "Logitech", "", "p", 0, 0x0001))
    assert not check(UsbCandidate(0x1234, 0x0001, "Gaming Mouse", "", "", "p", 0, 0x0001))
    assert not check(UsbCandidate(0x1234, 0x0002, "USB Audio Keyboard", "", "", "p", 0, 0x0001))


def test_audio_words_and_output_names():
    assert check(UsbCandidate(0x1234, 0x0003, "Shiny HiFi Box", "", "", "p", 0, 0))
    assert check(UsbCandidate(0x1234, 0x0004, "XDUOO DAC-1", "", "", "p", 0, 0))
    assert not check(UsbCandidate(0x1234, 0x0005, "Mystery Dongle", "", "", "p", 0, 0))
    assert check(UsbCandidate(0x1234, 0x0005, "Mystery Dongle", "", "", "p", 0, 0), ["Speakers (Mystery Dongle)"])
    assert not check(UsbCandidate(0x1234, 0x0006, "", "", "", "p", 0, 0), ["Speakers (Realtek)"])


def test_audio_output_names_never_raises(monkeypatch):
    import sys
    monkeypatch.setitem(sys.modules, "sounddevice", None)
    assert discovery.audio_output_names() == []

    class Fake:
        @staticmethod
        def query_devices():
            return [{"name": "Speakers (X)", "max_output_channels": 2}, {"name": "Mic", "max_output_channels": 0}]
    monkeypatch.setitem(sys.modules, "sounddevice", Fake)
    assert discovery.audio_output_names() == ["Speakers (X)"]

    class Broken:
        @staticmethod
        def query_devices():
            raise OSError("no audio")
    monkeypatch.setitem(sys.modules, "sounddevice", Broken)
    assert discovery.audio_output_names() == []


class FakeReg:
    def __init__(self, endpoints):
        self.endpoints = endpoints

    def subkeys(self, path):
        return list(self.endpoints)

    def values(self, path):
        guid = path.split("\\")[-2]
        return {discovery.USB_PATH_PROP: self.endpoints[guid]} if self.endpoints.get(guid) else {}


def test_dac_with_a_plain_name_is_found_by_its_windows_audio_output():
    nk1 = UsbCandidate(0x3302, 0x3347, "NICEHCK NK1 MAX", "TTGK Technology Co.,Ltd", "", "p", 2, 0x000C)
    assert not check(nk1)
    reg = FakeReg({"{a}": r"{1}.USB\VID_3302&PID_3347&MI_00\7&2B3B&0&0000", "{b}": "", "{c}": r"{2}.SWD\MMDEVAPI"})
    ids = discovery.audio_usb_ids(reg)
    assert ids == {(0x3302, 0x3347)}
    assert looks_like_audio(nk1, identify(nk1), (), ids)


def test_audio_usb_ids_never_raises():
    class Broken:
        def subkeys(self, path):
            raise OSError("no registry")
    assert discovery.audio_usb_ids(Broken()) == set()


def test_pick_interfaces_prefers_bidirectional_peq_collection_over_feature_or_media():
    # BTR17 exposes Feature-only 0xFF00 MQA (or Input-only 0x0C media keys) alongside bidirectional Report ID 7 PEQ
    mqa = UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "FiiO", "", "p_mqa", 3, 0xFF00, 1)
    media = UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "FiiO", "", "p_media", 4, 0x000C, 1)
    peq = UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "FiiO", "", "p_peq", 4, 0x0001, 0)
    descs = {
        "p_mqa": [{"id": 0, "kind": "feature", "usage_page": 0xFF00, "bytes": 64}],
        "p_media": [{"id": 2, "kind": "input", "usage_page": 0x000C, "bytes": 1}],
        "p_peq": [
            {"id": 7, "kind": "input", "usage_page": 0x0001, "bytes": 32},
            {"id": 7, "kind": "output", "usage_page": 0x0001, "bytes": 32},
        ],
    }
    picked = discovery.pick_interfaces([mqa, media, peq], identify, descriptor_fn=descs.get)
    assert len(picked) == 1 and picked[0][0].path == "p_peq"
