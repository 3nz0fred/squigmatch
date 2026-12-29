"""A scripted FiiO device for FakeTransport: keeps bands in RAM and per saved slot, answers GETs, and can answer
out of order. Shared by test_hwpeq_fiio.py and test_hwpeq_service.py."""
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.fiio import (CODE_TYPES, TYPE_CODES, crc8_maxim, decode_band, encode_gain, encode_q,
                                   encode_freq)
from squigmatch.hwpeq.model import HwBand, HwEq


def candidate(vid=0x2972, pid=0x0104, product="FiiO KA15", serial="", usage_page=0xFF00):
    return UsbCandidate(vid, pid, product, "FiiO", serial, "path", 3, usage_page)


def reply(cmd, data, seq=1):
    """A reply framed like real hardware: BB 0B 00 <seq> <cmd> <len> <data> <CRC-8/MAXIM> EE."""
    body = bytes([0xBB, 0x0B, 0x00, seq & 0xFF, cmd, len(data)]) + bytes(data)
    return body + bytes([crc8_maxim(body), 0xEE])


class SimFiio:
    def __init__(self, active=7, bands=None, pregain=0.0, out_of_order=False, on_write=None, fixed_count=None,
                 present=None, lose_replies=0, echo_slot=False, no_pregain=False):
        flat = [HwBand("PK", 1000.0, 0.0, 1.0)]
        self.saved = {active: HwEq(tuple(bands or flat), pregain)}
        self.active = active
        self.ram = list(self.saved[active].bands)
        self.count = len(self.ram)
        self.pregain = pregain
        self.out_of_order = out_of_order
        self.on_write = on_write  # called with (cmd, is_set, data) before handling, for ordering tests
        self.tamper = None        # fn(HwEq) -> HwEq applied when saving, to fake a device that stores wrong values
        self.present = present   # slot ids this unit really has (None = any); others answer 0xF0 like the Melody
        self.fixed_count = fixed_count   # like the KA15: always this many bands, the count command is ignored
        if fixed_count:
            self.ram = (self.ram + [HwBand("PK", 1000.0, 0.0, 1.0)] * fixed_count)[:fixed_count]
            self.count = fixed_count
            self.saved[active] = HwEq(tuple(self.ram), pregain)
        # like the SnowSky Melody: GET 0x16 answers the first data byte of the previous reply or SET, not the slot
        self.echo_slot = echo_slot
        self._last_byte = active
        self.no_pregain = no_pregain   # like the Retro Nano: the pre-gain GET never gets an answer
        self.lose_replies = lose_replies   # this many GET replies go missing first (a lossy USB link)
        self.switch_on = 0 if active == 240 else 1
        self._held = []
        self.log = []

    def __call__(self, report_id, payload):
        head, cmd, n = payload[0], payload[4], payload[5]
        data = payload[6:6 + n]
        is_set = head == 0xAA
        self.log.append((cmd, is_set, bytes(data)))
        if self.on_write:
            self.on_write(cmd, is_set, bytes(data))
        if is_set:
            self._set(cmd, data)
            if data:
                self._last_byte = self.active if cmd == 0x16 else data[0]   # the SET's echo
            return []
        out = self._get(cmd, data)
        if self.echo_slot and out:
            if cmd == 0x16:
                out = [(7, reply(0x16, [self._last_byte]))]
            self._last_byte = out[0][1][6]
        if self.lose_replies > 0:
            self.lose_replies -= 1
            return []
        if self.out_of_order and cmd == 0x16:  # hold the slot reply back, then deliver it after the count reply
            self._held = out
            return []
        if self.out_of_order and cmd == 0x18:
            held, self._held = self._held, []
            return list(out) + held
        return out

    def _set(self, cmd, data):
        if cmd == 0x17:
            self.pregain = int.from_bytes(data[:2], "big", signed=True) / 10
        elif cmd == 0x18:
            if self.fixed_count:
                return
            self.count = data[0]
            self.ram = (self.ram + [HwBand("PK", 1000.0, 0.0, 1.0)] * self.count)[:self.count]
        elif cmd == 0x15:
            self.ram[data[0]] = decode_band(data)[1]
        elif cmd == 0x21:
            raise AssertionError("0x21 is the factory reset")
        elif cmd == 0x19:
            eq = HwEq(tuple(self.ram), self.pregain)
            self.saved[data[0]] = self.tamper(eq) if self.tamper else eq
        elif cmd == 0x16:
            if self.present is not None and data[0] not in self.present:
                self.active = 0xF0
                return
            self.active = data[0]
            if data[0] in self.saved:
                self.ram = list(self.saved[data[0]].bands)
                self.count = len(self.ram)
                self.pregain = self.saved[data[0]].pregain
        elif cmd == 0x1A:
            self.switch_on = data[0]

    def _get(self, cmd, data):
        if cmd == 0x16:
            return [(7, reply(0x16, [self.active]))]
        if cmd == 0x1A:
            return [(7, reply(0x1A, [self.switch_on]))]
        if cmd == 0x18:
            return [(7, reply(0x18, [self.count]))]
        if cmd == 0x17:
            if self.no_pregain:
                return []
            return [(7, reply(0x17, encode_gain(self.pregain)))]
        if cmd == 0x15:
            b = self.ram[data[0]]
            return [(7, reply(0x15, bytes([data[0]]) + encode_gain(b.gain) + encode_freq(b.fc) + encode_q(b.q)
                              + bytes([TYPE_CODES[b.type]])))]
        return []
