"""Dump for support: the facts needed to add a USB device to the device list, gathered without changing it.

For any plugged-in USB device (supported or not) this reads the HID report descriptor, parses it into report ids,
runs READ-ONLY protocol probes of the families the descriptor (or, without one, the USB vendor id) says it could
speak, and suggests a device-list entry (devices/catalogue.json format) when something answered.

Safety: every packet goes through Prober._send, which refuses anything that is not on the per-family read
whitelist below (is_read). The whitelists only contain commands the family drivers themselves use for reading:

    walkplay  report 0x4B, payload 80 09 00 00 <idx 0..19> 00 (band read) or 80 03 00 (pre-gain read)
    fiio      report 7/1/2, payload BB 0B 00 00 <cmd> <len> <data> 00 EE, cmd 0x15 (band, data idx 0..31),
              0x16 (slot), 0x17 (pre-gain), 0x18 (band count)
    ktmicro   report 0x4B, 10 bytes [reg 0 0 0 0x52 0 d0 0 0 0], reg 0x24 (slot, d0 = 3), 0x66, or a
              gain/freq or Q/type register 0x26..0x39

No writes, saves, slot switches or resets are ever sent. Short timeouts, a total time cap, and an exception in one
family is recorded and never propagated. Pure Python, no Qt (hidapi is imported lazily by the desktop helpers).
"""
from __future__ import annotations

import base64
import binascii
import time
from datetime import date

from . import ktmicro, walkplay
from . import fiio as fiio_mod
from .model import DeviceError, HwBand

REPLY_TIMEOUT_MS = 600
TOTAL_BUDGET_S = 15.0
MAX_PUMPS = 16
MAX_DESCRIPTOR = 4096
WALKPLAY_BANDS = 20
FIIO_REPORT_IDS = (7, 1, 2)
FIIO_BANDS = 3
KT_BANDS = 5
FIIO_GETS = (fiio_mod.CMD_BAND, fiio_mod.CMD_SLOT, fiio_mod.CMD_PREGAIN, fiio_mod.CMD_COUNT)
TYPE_ORDER = ("PK", "LSC", "HSC", "LPQ", "HPQ")
KT_REGS = frozenset({ktmicro.REG_SLOT, ktmicro.REG_PREGAIN} | set(range(ktmicro.BASE_REG, ktmicro.BASE_REG + 20)))


class ProbeRefused(Exception):
    """Something other than a whitelisted read was about to be sent. Never happens unless the code is wrong."""


class _OutOfTime(Exception):
    pass


# ---------------------------------------------------------------------------------------------- descriptor
_KIND = {0x8: "input", 0x9: "output", 0xB: "feature"}


def parse_report_descriptor(desc: bytes) -> list[dict]:
    """HID report descriptor -> [{"id", "kind": input|output|feature, "usage_page", "bytes"}], one per (id, kind),
    in order of first appearance. Short items only; a long item is skipped. Never raises: garbage or a truncated
    descriptor gives whatever parsed before the problem (at most 4096 bytes are read). `bytes` is the report's
    data size without the id byte; `usage_page` is the page in effect at the first main item of that report."""
    reports: dict = {}
    try:
        data = bytes(desc)[:MAX_DESCRIPTOR]
        i, n = 0, len(data)
        page = rid = size = count = 0
        stack: list = []
        while i < n:
            prefix = data[i]
            if prefix == 0xFE:                                  # long item: skip it
                i += 3 + (data[i + 1] if i + 1 < n else 0)
                continue
            nbytes = (0, 1, 2, 4)[prefix & 3]
            if i + 1 + nbytes > n:
                break
            val = int.from_bytes(data[i + 1:i + 1 + nbytes], "little")
            typ, tag = (prefix >> 2) & 3, prefix >> 4
            i += 1 + nbytes
            if typ == 1:                                        # global
                if tag == 0:
                    page = val
                elif tag == 7:
                    size = val
                elif tag == 8:
                    rid = val
                elif tag == 9:
                    count = val
                elif tag == 0xA:
                    stack.append((page, rid, size, count))
                elif tag == 0xB and stack:
                    page, rid, size, count = stack.pop()
            elif typ == 0 and tag in _KIND:                     # main: input / output / feature
                key = (rid, _KIND[tag])
                r = reports.setdefault(key, {"id": rid, "kind": _KIND[tag], "usage_page": page, "bits": 0})
                r["bits"] += size * count
    except Exception:  # noqa: BLE001 - garbage in, whatever parsed so far out
        pass
    return [{"id": r["id"], "kind": r["kind"], "usage_page": r["usage_page"], "bytes": (r["bits"] + 7) // 8}
            for r in reports.values()]


def descriptor_table(reports: list[dict]) -> list[str]:
    if not reports:
        return ["  (no reports parsed)"]
    return [f"  id 0x{r['id']:02X}  {r['kind']:<7}  usage page 0x{r['usage_page']:04X}  {r['bytes']} bytes" for r in reports]


# ---------------------------------------------------------------------------------------------- whitelists
def _is_read_walkplay(rid: int, p: bytes) -> bool:
    if rid != walkplay.REPORT_ID:
        return False
    if len(p) == 6 and p[0] == walkplay.READ and p[1] == walkplay.CMD_BAND and p[2:4] == b"\0\0" and p[5] == 0:
        return p[4] < WALKPLAY_BANDS
    return p == walkplay.pregain_read_payload()


def _is_read_fiio(rid: int, p: bytes) -> bool:
    if rid not in FIIO_REPORT_IDS or len(p) < 8 or p[:4] != fiio_mod.GET_HEAD:
        return False
    cmd, n = p[4], p[5]
    if cmd not in FIIO_GETS or len(p) != 8 + n or p[-2:] != b"\0\xEE":
        return False
    if cmd == fiio_mod.CMD_BAND:
        return n == 1 and p[6] < 32
    return n == 0


def _is_read_ktmicro(rid: int, p: bytes) -> bool:
    if rid != ktmicro.REPORT_ID or len(p) != 10 or p[1:4] != b"\0\0\0" or p[4] != ktmicro.OP_READ or p[5] != 0:
        return False
    if p[0] not in KT_REGS:
        return False
    return p[7:10] == b"\0\0\0" and (p[6] == 0 or (p[0] == ktmicro.REG_SLOT and p[6] == ktmicro.SLOT_ON))


WHITELIST = {"walkplay": _is_read_walkplay, "fiio": _is_read_fiio, "ktmicro": _is_read_ktmicro}


def is_read(family: str, report_id: int, payload: bytes) -> bool:
    """Is this packet on the family's read whitelist?"""
    fn = WHITELIST.get(family)
    return bool(fn and fn(int(report_id), bytes(payload)))


# ---------------------------------------------------------------------------------------------- gating
def plan(vid: int, reports: list[dict] | None) -> list[tuple[str, list[int]]]:
    """[(family, report ids to try)] that this device could take. With a descriptor (`reports`, possibly empty)
    the output report ids decide; without one (None) the vendor id lists of the families do. A vendor id that
    belongs to one family never runs another family's probe."""
    wp, kt, fi = vid in walkplay.WALKPLAY_VIDS, vid == ktmicro.KT_VID, vid in fiio_mod.FIIO_VIDS
    known = wp or kt or fi
    out = []
    if reports is None:
        if wp:
            out.append(("walkplay", [walkplay.REPORT_ID]))
        if fi:
            out.append(("fiio", list(FIIO_REPORT_IDS)))
        if kt:
            out.append(("ktmicro", [ktmicro.REPORT_ID]))
        return out
    outs = {r["id"] for r in reports if r["kind"] == "output"}
    if walkplay.REPORT_ID in outs:
        if wp or not known:
            out.append(("walkplay", [walkplay.REPORT_ID]))
    if fi:
        ids = [i for i in FIIO_REPORT_IDS if i in outs]
        if ids:
            out.append(("fiio", ids))
    if ktmicro.REPORT_ID in outs and (kt or not known):
        out.append(("ktmicro", [ktmicro.REPORT_ID]))
    return out


# ---------------------------------------------------------------------------------------------- prober
def _hex(b) -> str:
    return bytes(b).hex(" ").upper()


class Prober:
    """Sends whitelisted reads through `transport` and keeps the exchange log. One family at a time."""

    def __init__(self, transport, budget_s: float = TOTAL_BUDGET_S, clock=time.monotonic):
        self.tr = transport
        self._clock = clock
        self._end = clock() + budget_s
        self.family = ""
        self.log: list[dict] = []

    def left_ms(self) -> int:
        return int((self._end - self._clock()) * 1000)

    def drain(self) -> None:
        for _ in range(64):
            if self.tr.read(0) is None:
                break

    def _send(self, rid: int, payload: bytes, label: str) -> dict:
        if not is_read(self.family, rid, payload):
            raise ProbeRefused(f"{self.family}: refused to send {rid:02X}: {_hex(payload)}")
        if self.left_ms() <= 0:
            raise _OutOfTime()
        self.tr.write(rid, payload)
        ex = {"label": label, "report": rid, "tx": _hex(payload), "rx": None}
        self.log.append(ex)
        return ex

    def _recv(self, ex: dict, match):
        """The first reply for which match(payload) is true, else None after one timeout. Others are kept in ex."""
        for _ in range(MAX_PUMPS):
            wait = min(REPLY_TIMEOUT_MS, self.left_ms())
            if wait <= 0:
                raise _OutOfTime()
            r = self.tr.read(wait)
            if r is None:
                return None
            payload = bytes(r[1])
            if match(payload):
                ex["rx"] = _hex(payload)
                ex["rx_report"] = r[0]
                return payload
            ex.setdefault("other", []).append(f"{r[0]:02X}: {_hex(payload)}")
        return None

    def ask(self, rid: int, payload: bytes, label: str, match):
        ex = self._send(rid, payload, label)
        return self._recv(ex, match)


def _band_dict(r: walkplay.RawBand) -> dict:
    return {"idx": r.idx, "fc": r.fc, "q": round(r.q, 3), "gain": round(r.gain, 2),
            "type": walkplay.CODE_TYPES.get(r.type_code, f"?{r.type_code}"), "slot_byte": r.slot, "valid": r.valid}


def _walkplay_count(raws: list) -> tuple[int, str]:
    """(band count, how sure). The same boundary rule as WalkPlayDriver.probe_bands (a junk record, or a copy of
    band 0), plus: a flat run whose frequency starts over lower than the band before it is a second, unused set."""
    n, first = 0, None
    for raw in raws:
        if not raw.valid or (first is not None and raw.key == first.key):
            break
        first = first or raw
        n += 1
    why = "boundary found (junk or a copy of band 0)" if n < len(raws) else "every band read was valid"
    for k in range(1, n):
        tail = raws[k:n]
        if raws[k].fc < raws[k - 1].fc and all(b.gain == 0 for b in tail) and len(tail) >= 2:
            return k, "a flat second set starts at band %d" % k
    return n, why


def probe_walkplay(p: Prober, rid: int) -> dict:
    res = {"family": "walkplay", "report": rid, "answered": False, "exchanges": [], "bands": [], "band_count": 0,
           "types": [], "pregain": None, "slot_byte": None, "count_basis": ""}
    p.drain()
    raws, timeouts, start = [], 0, len(p.log)
    for idx in range(WALKPLAY_BANDS):
        got = p.ask(rid, walkplay.band_read_payload(idx), f"band {idx} read",
                    lambda d, idx=idx: len(d) > 4 and d[0] == walkplay.READ and d[1] == walkplay.CMD_BAND and d[4] == idx)
        if got is None:
            timeouts += 1
            if timeouts >= 2:
                break
            continue
        timeouts = 0
        try:
            raws.append(walkplay.parse_band(got))
        except DeviceError as e:
            p.log[-1]["parse_error"] = str(e)
    got = p.ask(rid, walkplay.pregain_read_payload(), "pre-gain read",
                lambda d: len(d) > 4 and d[0] == walkplay.READ and d[1] == walkplay.CMD_PREGAIN)
    if got is not None:
        res["pregain"] = walkplay.parse_pregain(got)
        p.log[-1]["parsed"] = f"pre-gain {res['pregain']:g} dB"
    res["exchanges"] = p.log[start:]
    res["answered"] = bool(raws) or got is not None
    res["bands"] = [_band_dict(r) for r in raws]
    if raws:
        n, why = _walkplay_count(raws)
        res["band_count"], res["count_basis"] = n, why
        res["types"] = sorted({walkplay.CODE_TYPES[r.type_code] for r in raws[:n] if r.type_code in walkplay.CODE_TYPES},
                              key=lambda t: TYPE_ORDER.index(t))
        res["slot_byte"] = raws[0].slot
        for ex, r in zip((e for e in res["exchanges"] if e["label"].startswith("band") and e["rx"]), raws):
            ex["parsed"] = (f"{walkplay.CODE_TYPES.get(r.type_code, '?')} {r.fc} Hz  Q {r.q:.2f}  {r.gain:+.2f} dB"
                            + ("" if r.valid else "  (junk)"))
    return res


def probe_fiio(p: Prober, rids: list[int]) -> dict:
    res = {"family": "fiio", "report": None, "answered": False, "exchanges": [], "bands": [], "band_count": None,
           "slot": None, "pregain": None}
    start = len(p.log)

    def get(rid, cmd, data=b"", label=""):
        key = lambda pl: len(pl) > 5 and pl[0] == fiio_mod.REPLY_HEADER and pl[4] == cmd and (  # noqa: E731
            cmd != fiio_mod.CMD_BAND or (len(pl) > 6 and pl[6] == data[0]))
        got = p.ask(rid, fiio_mod.get_packet(cmd, data), label, key)
        return None if got is None else fiio_mod.parse_reply(got)[1]

    for rid in rids:
        p.drain()
        count = get(rid, fiio_mod.CMD_COUNT, label=f"band count (report {rid})")
        if count:
            res["report"], res["answered"], res["band_count"] = rid, True, count[0]
            p.log[-1]["parsed"] = f"band count {count[0]}"
            break
    if res["report"] is not None:
        rid = res["report"]
        slot = get(rid, fiio_mod.CMD_SLOT, label="active slot")
        if slot:
            res["slot"] = slot[0]
            p.log[-1]["parsed"] = f"slot {slot[0]}"
        pre = get(rid, fiio_mod.CMD_PREGAIN, label="pre-gain")
        if pre and len(pre) >= 2:
            res["pregain"] = fiio_mod.decode_gain(pre)
            p.log[-1]["parsed"] = f"pre-gain {res['pregain']:g} dB"
        for idx in range(min(FIIO_BANDS, res["band_count"] or FIIO_BANDS)):
            data = get(rid, fiio_mod.CMD_BAND, bytes([idx]), f"band {idx} read")
            if data is None:
                continue
            try:
                _i, b = fiio_mod.decode_band(data)
            except DeviceError as e:
                p.log[-1]["parse_error"] = str(e)
                continue
            p.log[-1]["parsed"] = f"{b.type} {b.fc:g} Hz  Q {b.q:g}  {b.gain:+.1f} dB"
            res["bands"].append({"idx": idx, "type": b.type, "fc": b.fc, "q": b.q, "gain": b.gain})
    res["exchanges"] = p.log[start:]
    return res


def probe_ktmicro(p: Prober, rid: int) -> dict:
    res = {"family": "ktmicro", "report": rid, "answered": False, "exchanges": [], "bands": [], "slot": None,
           "pregain": None}
    p.drain()
    start = len(p.log)

    def read(reg, label):
        data = bytes([ktmicro.SLOT_ON]) if reg == ktmicro.REG_SLOT else b""
        got = p.ask(rid, ktmicro.packet(reg, ktmicro.OP_READ, data), label,
                    lambda d, reg=reg: len(d) >= 10 and d[0] == reg and d[4] == ktmicro.OP_READ)
        return None if got is None else bytes(got[6:10])

    slot = read(ktmicro.REG_SLOT, "slot register")
    if slot is not None:
        res["slot"] = slot[0]
        p.log[-1]["parsed"] = f"slot register {slot[0]:#04x}"
    misses = 0
    for i in range(KT_BANDS):
        gf_reg, qt_reg = ktmicro.Model("probe", ()).band_regs(i)
        gf, qt = read(gf_reg, f"band {i} gain/freq"), read(qt_reg, f"band {i} Q/type")
        if gf is None or qt is None:
            misses += 1
            if misses >= 2:
                break
            continue
        misses = 0
        try:
            gain, fc = ktmicro.decode_gain_freq(gf)
            q, typ = ktmicro.decode_q_type(qt)
        except DeviceError as e:
            p.log[-1]["parse_error"] = str(e)
            continue
        p.log[-1]["parsed"] = f"{typ} {fc:g} Hz  Q {q:g}  {gain:+.1f} dB"
        res["bands"].append({"idx": i, "type": typ, "fc": fc, "q": q, "gain": gain})
    pre = read(ktmicro.REG_PREGAIN, "pre-gain register")
    if pre is not None:
        res["pregain"] = float(pre[0] - 256 if pre[0] > 127 else pre[0])
        p.log[-1]["parsed"] = f"pre-gain {res['pregain']:g} dB"
    res["exchanges"] = p.log[start:]
    res["answered"] = res["slot"] is not None or bool(res["bands"]) or pre is not None
    return res


def run_probes(transport, vid: int, reports: list[dict] | None, budget_s: float = TOTAL_BUDGET_S,
               clock=time.monotonic) -> list[dict]:
    """Every probe the device is gated into. Never raises; a problem in one family is in its result's "error"."""
    out = []
    p = Prober(transport, budget_s, clock)
    for family, rids in plan(vid, reports):
        p.family = family
        first = len(p.log)
        try:
            if family == "walkplay":
                res = probe_walkplay(p, rids[0])
            elif family == "fiio":
                res = probe_fiio(p, rids)
            else:
                res = probe_ktmicro(p, rids[0])
        except _OutOfTime:
            res = {"family": family, "answered": False, "exchanges": p.log[first:],
                   "error": "The time limit for probing ran out."}
        except Exception as e:  # noqa: BLE001 - recorded, never propagated
            res = {"family": family, "answered": False, "exchanges": p.log[first:],
                   "error": f"{type(e).__name__}: {e}"}
        res.setdefault("gated_by", "report descriptor" if reports is not None else "USB vendor id")
        out.append(res)
    return out


# ---------------------------------------------------------------------------------------------- suggestion
def _name_of(c: dict) -> str:
    name = " ".join(str(c.get("product") or "").split()) or f"USB {int(c['vid']):04X}:{int(c['pid']):04X}"
    return "".join(ch for ch in name if ch.isprintable())[:60].strip() or "USB device"


def _pick_scheme(vid: int, pid: int, n: int, types: list[str]):
    """(scheme number, note) for a WalkPlay device that stored n bands of `types`."""
    seen = set(types)
    existing = walkplay._lookup(vid, pid)
    if existing is not None and existing[0].bands == n and seen <= set(existing[0].types):
        return existing[0].no, f"Scheme {existing[0].no} is what the built-in list already uses for this id."
    ok = [s for s in walkplay.SCHEMES.values() if s.bands == n and seen <= set(s.types)]
    if not ok:
        return None, ""
    ok.sort(key=lambda s: (len(set(s.types) - seen), s.no))
    best = ok[0]
    exact = [s.no for s in ok if set(s.types) == seen]
    if exact:
        conf = f"{n} bands with types {', '.join(types)} match scheme {best.no}" + (
            f" (also fits {', '.join(str(x) for x in exact if x != best.no)})" if len(exact) > 1 else "") + ". "
        conf += "Confidence: fairly high" if len(exact) == 1 else "Confidence: medium, the schemes differ only in details this probe can't see"
    else:
        conf = f"{n} bands fit scheme {best.no}, which also allows filter types not seen in the data. Confidence: medium"
    if existing is not None:
        conf += f" (the built-in list says scheme {existing[0].no} for this id, which doesn't match what was read)"
    return best.no, conf + "."


def suggest(result: dict) -> dict | None:
    """A schema-2 device-list entry draft from a dump result ({"candidate", "families"}) that passes
    catalogue.build_entry(entry, schema=2), or None when nothing answered (or nothing usable was learned)."""
    from . import catalogue
    c = result.get("candidate") or {}
    try:
        vid, pid = int(c["vid"]), int(c["pid"])
    except (KeyError, TypeError, ValueError):
        return None
    name = _name_of(c)
    entry = None
    for fam in result.get("families") or []:
        if not fam.get("answered"):
            continue
        f = fam["family"]
        if f == "walkplay" and fam.get("band_count"):
            no, note = _pick_scheme(vid, pid, fam["band_count"], fam["types"])
            if no is None:
                continue
            sch = walkplay.SCHEMES[no]
            note = f"Suggested by Dump for support: {note} Not verified on a write."
            entry = {
                "family": "walkplay", "vid": vid, "pid": pid, "name": name, "scheme": no,
                "bands": sch.bands, "filters": list(sch.types),
                "gain": [-10, 10], "q": [0.1, 10], "freq": [20, 20000],
                "preamp": [int(sch.pregain[0]), int(sch.pregain[1])], "preamp_step": 1.0,
                "slots": 1, "verified": False, "note": note,
            }
        elif f == "fiio" and fam.get("band_count"):
            slot = fam.get("slot")
            users = "USERS_B" if isinstance(slot, int) and 160 <= slot <= 169 else "USERS_A"
            entry = {
                "family": "fiio", "vid": vid, "pid": pid, "name": name, "report_id": fam["report"],
                "bands": max(1, min(31, int(fam["band_count"]))),
                "filters": ["PK", "LSC", "HSC"], "gain": [-12, 12], "q": [0.1, 10], "freq": [20, 20000],
                "preamp": [-12, 12], "preamp_step": 0.1, "slots": 3, "users": users,
                "verified": False,
                "note": "Suggested by Dump for support: band count and report id were read; slot ids and "
                        "the save command are the defaults and not confirmed.",
            }
        elif f == "ktmicro" and fam.get("bands"):
            n = len(fam["bands"])
            types = {b["type"] for b in fam["bands"]}
            entry = {
                "family": "ktmicro", "vid": vid, "pid": pid, "name": name, "bands": KT_BANDS,
                "filters": ["PK", "LSC", "HSC"] if types - {"PK"} else ["PK"],
                "gain": [-12, 12], "q": [0.2, 10], "freq": [20, 20000],
                "preamp": [0, 0], "slots": 1, "verified": False, "quirks": {"no_preamp": True},
                "note": f"Suggested by Dump for support: {n} band registers answered at the default "
                        "layout; the real band count was not probed (5 assumed).",
            }
        if entry:
            break
    if entry is None:
        return None
    try:
        catalogue.build_entry(entry, schema=catalogue.SCHEMA_V2)
    except ValueError:
        return None
    return entry


# ---------------------------------------------------------------------------------------------- the dump text
def _candidate_obj(c: dict):
    from .discovery import UsbCandidate
    return UsbCandidate(int(c.get("vid", 0)), int(c.get("pid", 0)), str(c.get("product") or ""),
                        str(c.get("manufacturer") or ""), str(c.get("serial") or ""), "dump",
                        int(c.get("interface", -1)), int(c.get("usage_page", 0)))


def _text(result: dict, suggestion, verdict: str) -> str:
    from .. import __version__
    c = result["candidate"]
    L = [f"SquigMatch {__version__} device dump, {date.today().isoformat()}", "",
         "USB device",
         f"  ID: {int(c.get('vid', 0)):04X}:{int(c.get('pid', 0)):04X}",
         f"  Product: {c.get('product') or '(none)'}",
         f"  Manufacturer: {c.get('manufacturer') or '(none)'}",
         f"  Serial: {c.get('serial') or '(none)'}",
         f"  Registry verdict: {verdict}", ""]
    ifaces = c.get("interfaces") or []
    if ifaces:
        L.append("HID interfaces")
        for i in ifaces:
            L.append(f"  interface {i.get('interface', '?')}: usage page 0x{int(i.get('usage_page', 0)):04X}, usage "
                     f"0x{int(i.get('usage', 0)):04X}" + (", probed" if i.get("probed") else "")
                     + ("" if i.get("descriptor") else ", no descriptor"))
            if i.get("descriptor") and not i.get("probed"):
                L.append(f"    descriptor: {_hex(i['descriptor'])}")
                L += ["  " + t for t in descriptor_table(parse_report_descriptor(i["descriptor"]))]
        L.append("")
    reports = result["reports"]
    L.append("Report descriptor of the probed interface")
    if result["descriptor"]:
        L += descriptor_table(reports)
        L.append(f"  raw: {_hex(result['descriptor'])}")
    else:
        L.append("  (not available: probes were chosen by USB vendor id)")
    L.append("")
    L.append("Probes (read-only: nothing is written to the device)")
    if not result["probed"]:
        L.append("  No device connection: nothing was probed.")
    elif not result["families"]:
        L.append("  No known protocol fits this device's report descriptor or vendor id, so nothing was sent.")
    for fam in result["families"]:
        L.append(f"  {fam['family']} (chosen by {fam.get('gated_by')}): "
                 + ("answered" if fam.get("answered") else "nothing answered"))
        if fam.get("error"):
            L.append(f"    problem: {fam['error']}")
        for ex in fam.get("exchanges", []):
            L.append(f"    {ex['label']}: report {ex['report']:02X}")
            L.append(f"      sent     {ex['tx']}")
            L.append(f"      received {ex['rx'] if ex['rx'] else '(no answer)'}")
            for o in ex.get("other", []):
                L.append(f"      other    {o}")
            if ex.get("parsed"):
                L.append(f"      = {ex['parsed']}")
            if ex.get("parse_error"):
                L.append(f"      ! {ex['parse_error']}")
        if fam["family"] == "walkplay" and fam.get("bands"):
            L.append(f"    bands answered: {len(fam['bands'])}; band count inferred: {fam['band_count']} "
                     f"({fam['count_basis']}); filter types: {', '.join(fam['types'])}; "
                     f"slot byte: {fam['slot_byte']}; pre-gain: {fam['pregain']}")
        if fam["family"] == "fiio" and fam.get("answered"):
            L.append(f"    report id {fam['report']}, band count {fam['band_count']}, slot {fam['slot']}, "
                     f"pre-gain {fam['pregain']}")
    L.append("")
    if suggestion:
        import json
        L += ["Suggested device-list entry", "  " + json.dumps(suggestion, ensure_ascii=False), "",
              "To add it: put this entry in devices/catalogue-v2.json (or attach this dump to an issue)."]
    else:
        L += ["Suggested device-list entry: none (nothing answered, so there is nothing to suggest).", "",
              "To get this device added: attach this dump to an issue."]
    return "\n".join(L)


def dump(candidate: dict, descriptor: bytes | None, transport, budget_s: float = TOTAL_BUDGET_S,
         clock=time.monotonic) -> dict:
    """The support dump of one device: {"text", "suggestion", "families"}. `candidate` has vid, pid and (optional)
    product, manufacturer, serial, interface, usage_page and "interfaces" (a list of {interface, usage_page, usage,
    descriptor, probed}); `descriptor` is the probed interface's report descriptor (None if unknown); `transport`
    is open on that interface (None: nothing is probed). Never raises."""
    candidate = dict(candidate or {})
    try:
        vid = int(candidate.get("vid", 0))
    except (TypeError, ValueError):
        vid = 0
    desc = bytes(descriptor)[:MAX_DESCRIPTOR] if descriptor else None
    reports = parse_report_descriptor(desc) if desc else None
    result = {"candidate": candidate, "descriptor": desc, "reports": reports or [], "probed": transport is not None,
              "families": []}
    try:
        if transport is not None:
            result["families"] = run_probes(transport, vid, reports, budget_s, clock)
    except Exception as e:  # noqa: BLE001
        result["families"] = [{"family": "probe", "answered": False, "exchanges": [], "error": f"{type(e).__name__}: {e}"}]
    try:
        suggestion = suggest(result)
    except Exception:  # noqa: BLE001
        suggestion = None
    try:
        from .registry import identify
        info = identify(_candidate_obj(candidate))
        verdict = f"{info.family} / {info.model}" + (f" ({info.note})" if info.note else "")
    except Exception as e:  # noqa: BLE001
        verdict = f"unknown ({type(e).__name__})"
    try:
        text = _text(result, suggestion, verdict)
    except Exception as e:  # noqa: BLE001
        text = f"The dump text could not be built ({type(e).__name__}: {e})."
    return {"text": text, "suggestion": suggestion, "families": result["families"]}


# ---------------------------------------------------------------------------------------------- desktop helpers
def descriptor_from_b64(b64: str) -> bytes | None:
    try:
        raw = base64.b64decode(b64 or "", validate=False) if b64 else b""
    except (binascii.Error, ValueError):
        return None
    return raw or None


def desktop_interfaces(vid: int, pid: int) -> list[dict]:
    """Every HID interface of a device: {path, interface, usage_page, usage, descriptor (bytes|None)}. The
    descriptor needs hidapi 0.14 or newer; [] when hidapi is missing. Never raises."""
    try:
        import hid
        found = hid.enumerate(vid, pid)
    except Exception:  # noqa: BLE001
        return []
    out = []
    for d in found:
        path = d.get("path")
        desc = None
        try:
            dev = hid.device()
            dev.open_path(path)
            try:
                fn = getattr(dev, "get_report_descriptor", None)
                if fn is not None:
                    desc = bytes(fn()) or None
            finally:
                dev.close()
        except Exception:  # noqa: BLE001
            desc = None
        out.append({"path": path, "interface": int(d.get("interface_number", -1)),
                    "usage_page": int(d.get("usage_page", 0)), "usage": int(d.get("usage", 0)), "descriptor": desc})
    return out


def choose_interface(interfaces: list[dict], vid: int, own_path=None) -> dict | None:
    """The interface to probe: the one whose descriptor gates into the most families (the vendor page first),
    else the one the tab already uses (`own_path`), else the first."""
    def score(i):
        reports = parse_report_descriptor(i["descriptor"]) if i.get("descriptor") else None
        return (len(plan(vid, reports)) if reports is not None else 0, i.get("usage_page", 0) >= 0xFF00)
    best = max(interfaces, key=score, default=None)
    if best is not None and score(best)[0] > 0:
        return best
    return next((i for i in interfaces if own_path is not None and i.get("path") == own_path), None) or best
