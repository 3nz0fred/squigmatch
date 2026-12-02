"""Scripted WalkPlay and KT Micro devices for FakeTransport. Shared by test_hwpeq_walkplay.py and
test_hwpeq_ktmicro.py."""
from squigmatch.hwpeq import ktmicro, walkplay
from squigmatch.hwpeq.discovery import UsbCandidate


def wp_candidate(vid=0x3302, pid=0x43CC, product="CrinEar Protocol Max", serial=""):
    return UsbCandidate(vid, pid, product, "", serial, "path", 3, 0xFF00)


def kt_candidate(pid=0x0113, product="Chu2 DSP", serial=""):
    return UsbCandidate(0x31B2, pid, product, "", serial, "path", 3, 0xFF00)


class SimWalkPlay:
    """Keeps raw band records. Bands at or beyond `real_bands` answer with junk (`junk`: ff, zero or copy0)."""

    def __init__(self, real_bands=10, junk="ff", pregain=0, bands=()):
        self.real = real_bands
        self.junk = junk
        self.records = [None] * real_bands   # (biquad bytes, freq, q256, gain256, type, slot)
        for i in range(real_bands):
            self._store(walkplay.band_payload(i, bands[i] if i < len(bands) else walkplay.pad_band(i)))
        self.pregain = pregain
        self.dac = {0x11: 3, 0x19: 0}
        self.enabled = True
        self.log = []

    def _store(self, p):
        idx = p[4]
        if idx < self.real:
            self.records[idx] = (p[7:27], p[27:29], p[29:31], p[31:33], p[33], p[35])

    def __call__(self, rid, p):
        assert rid == 0x4B
        self.log.append(bytes(p))
        d, cmd = p[0], p[1]
        if d == 0x01:
            if cmd == 0x09:
                self._store(p)
            elif cmd == 0x03:
                v = p[4]
                self.pregain = v - 256 if v > 127 else v
            elif cmd == 0x01 and len(p) == 5:
                self.enabled = bool(p[2])
            elif cmd in (0x11, 0x19):
                self.dac[cmd] = p[3]
            return []
        if cmd == 0x09:
            return [(0x4B, self._band_reply(p[4]))]
        if cmd == 0x03:
            return [(0x4B, bytes([0x80, 0x03, 0x02, 0x00, self.pregain & 0xFF]).ljust(63, b"\0"))]
        if cmd in self.dac:
            return [(0x4B, bytes([0x80, cmd, 0x01, self.dac[cmd]]).ljust(63, b"\0"))]
        return []

    def _band_reply(self, idx):
        out = bytearray(63)
        out[0], out[1], out[4] = 0x80, 0x09, idx
        if idx < self.real:
            rec = self.records[idx]
        elif self.junk == "ff":
            rec = (b"\xFF" * 20, b"\xFF\xFF", b"\xFF\xFF", b"\xFF\xFF", 0xFF, 0xFF)
        elif self.junk == "zero":
            rec = (b"\0" * 20, b"\0\0", b"\0\0", b"\0\0", 0, 0)
        else:
            rec = self.records[0]
        bi, f, q, g, t, s = rec
        out[7:27], out[27:29], out[29:31], out[31:33], out[33], out[35] = bi, f, q, g, t, s
        return bytes(out)


class SimKt:
    """Registers of a KT Micro part. Writes get no reply (unless ack_writes); reads echo the request with data."""

    def __init__(self, model, slot=0x03, pregain=0, bands=(), ack_writes=False):
        self.m = model
        self.regs = {ktmicro.REG_SLOT: bytes([slot, 0, 0, 0]), ktmicro.REG_PREGAIN: bytes([pregain & 0xFF, 0, 0, 0])}
        for i in range(model.bands):
            b = bands[i] if i < len(bands) else ktmicro.pad_band()
            g, q = model.band_regs(i)
            self.regs[g] = ktmicro.encode_gain_freq(b.gain, b.fc, model.compensate2x)
            self.regs[q] = ktmicro.encode_q_type(b.q, b.type)
        self.commits = 0
        self.log = []
        self.ack_writes = ack_writes

    def __call__(self, rid, p):
        assert rid == 0x4B and len(p) == 10
        self.log.append(bytes(p))
        reg, op = p[0], p[4]
        if op == 0x57:
            self.regs[reg] = bytes(p[6:10])
            return [(0x4B, bytes(p))] if self.ack_writes else []
        if op == 0x53:
            self.commits += 1
            return []
        if op == 0x52:
            return [(0x4B, bytes(p[:6]) + self.regs.get(reg, b"\0\0\0\0"))]
        return []
