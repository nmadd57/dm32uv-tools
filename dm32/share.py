"""Sharing channels, talk groups, contacts and zones via QR codes (frame format "DM32:1").

  text    := "DM32:1:" part "/" total ":" chunk        (one per QR code)
  payload := base45( zlib( canonical-json ) )          (chunks concatenated in order)
  json    := {"v": 1, "ch": [channel, ...]}                                    channels only
           | {"v": 2, "ch": [...], "tg": [...], "ct": [...], "zn": [...]}      any mix, each list optional

A shared channel carries *values*, never slot numbers: the transmit talk group is
{"name","id","type"}, the RX group {"name","ids"}. Per-radio fields (radio-ID index, scan list,
scan membership) and anything secret (encryption flag/key) are stripped on export and ignored on import.
Imported data is untrusted: sizes are capped, unknown fields rejected, and the normal codeplug
validation still applies when the result is written.
"""
import json, zlib
from .codeplug import CH_ALLOWED, PlanError
from . import ops

PREFIX = "DM32:1:"
B45 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
MAX_CHANNELS_PER_SHARE = 64
MAX_TG_PER_SHARE = 64
MAX_CT_PER_SHARE = 200
MAX_ZN_PER_SHARE = 16
CONTACT_KEYS = {"name", "dmr_id", "callsign", "city", "state", "country", "remark"}
MAX_JSON = 64 * 1024
STRIP = {"number", "radio_id_index", "scan_list", "scan_add", "encryption", "encryption_key"}


# ---------------------------------------------------------------- base45 (RFC 9285)
def b45encode(b):
    out = []
    for i in range(0, len(b) - 1, 2):
        n = b[i] * 256 + b[i + 1]
        out += [B45[n % 45], B45[n // 45 % 45], B45[n // 2025]]
    if len(b) % 2:
        out += [B45[b[-1] % 45], B45[b[-1] // 45]]
    return "".join(out)


def b45decode(s):
    try:
        v = [B45.index(c) for c in s]
    except ValueError:
        raise PlanError("invalid share data (bad character)")
    out = bytearray()
    for i in range(0, len(v) - 2, 3):
        n = v[i] + v[i + 1] * 45 + v[i + 2] * 2025
        if n > 0xFFFF:
            raise PlanError("invalid share data")
        out += n.to_bytes(2, "big")
    if len(v) % 3 == 2:
        n = v[-2] + v[-1] * 45
        if n > 0xFF:
            raise PlanError("invalid share data")
        out.append(n)
    elif len(v) % 3 == 1:
        raise PlanError("invalid share data (length)")
    return bytes(out)


# ---------------------------------------------------------------- export
def _ref(doc, section, v):
    if v in (None, 0):
        return None
    idx = ops.ref_index(doc, section, v, section)
    return next((r for r in doc.get(section, []) if r["index"] == idx), None)


def export_channels(doc, numbers):
    chans = []
    for n in numbers:
        if not 1 <= n <= len(doc["channels"]):
            raise PlanError(f"no such channel {n}")
        c = {k: v for k, v in doc["channels"][n - 1].items() if k not in STRIP}
        tg = _ref(doc, "talk_groups", c.pop("tx_contact", None))
        if tg:
            c["tx_contact"] = {"name": tg["name"], "id": tg["id"], "type": tg["type"]}
        rg = _ref(doc, "rx_groups", c.pop("rx_group", None))
        if rg:
            c["rx_group"] = {"name": rg["name"], "ids": rg["ids"]}
        chans.append(c)
    return {"v": 1, "ch": chans}


def export(doc, channels=(), talk_groups=(), zones=(), contacts=()):
    """Build a share payload. `channels`: channel numbers; `talk_groups`: indexes or names; `zones`: numbers or
    names (their channels travel with them); `contacts`: contact dicts (name, dmr_id, ...). Channel-only
    shares keep the original v1 shape."""
    numbers = list(dict.fromkeys(channels))
    zn = []
    for z in zones:
        zz = ops.zone_by(doc, z)
        for n in zz["channels"]:
            if n not in numbers:
                numbers.append(n)
        zn.append({"name": zz["name"], "members": [numbers.index(n) for n in zz["channels"]]})
    payload = export_channels(doc, numbers)
    tg = []
    for ref in dict.fromkeys(talk_groups):
        idx = ops.ref_index(doc, "talk_groups", ref, "talk group")
        t = next(t for t in doc["talk_groups"] if t["index"] == idx)
        tg.append({"name": t["name"], "id": t["id"], "type": t["type"]})
    ct = [{k: c[k] for k in sorted(CONTACT_KEYS) if k in c} for c in contacts]
    if not tg and not ct and not zn:
        if not payload["ch"]:
            raise PlanError("nothing selected to share")
        return payload
    out = {"v": 2}
    for key, val in (("ch", payload["ch"]), ("tg", tg), ("ct", ct), ("zn", zn)):
        if val:
            out[key] = val
    _check_sizes(out)
    return out


def _check_sizes(p):
    if len(p.get("ch", [])) > MAX_CHANNELS_PER_SHARE:
        raise PlanError(f"a share holds at most {MAX_CHANNELS_PER_SHARE} channels")
    if len(p.get("tg", [])) > MAX_TG_PER_SHARE:
        raise PlanError(f"a share holds at most {MAX_TG_PER_SHARE} talk groups")
    if len(p.get("ct", [])) > MAX_CT_PER_SHARE:
        raise PlanError(f"a share holds at most {MAX_CT_PER_SHARE} contacts")
    if len(p.get("zn", [])) > MAX_ZN_PER_SHARE:
        raise PlanError(f"a share holds at most {MAX_ZN_PER_SHARE} zones")


def encode(payload, max_chunk=800):
    raw = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("ascii")
    data = b45encode(zlib.compress(raw, 9))
    # Base45 has a space in its alphabet: never end a part with one, or tools that trim text would corrupt it
    parts, i = [], 0
    while i < len(data):
        j = min(i + max_chunk, len(data))
        while j < len(data) and data[j - 1] == " ":
            j += 1
        parts.append(data[i:j])
        i = j
    parts = parts or [""]
    return [f"{PREFIX}{k}/{len(parts)}:{p}" for k, p in enumerate(parts, 1)]


# ---------------------------------------------------------------- import
def decode(strings):
    """Reassemble parts (any order, duplicates ok) and return the payload dict."""
    parts, total = {}, None
    for s in strings:
        s = s.strip("\r\n")                     # not .strip(): a part may legitimately end with a space
        if not s.startswith(PREFIX):
            raise PlanError("not a DM32 share code")
        try:
            kn, chunk = s[len(PREFIX):].split(":", 1)
            k, n = (int(x) for x in kn.split("/"))
        except ValueError:
            raise PlanError("malformed share code")
        if not 1 <= k <= n <= 64 or (total not in (None, n)):
            raise PlanError("inconsistent share parts")
        total = n
        parts[k] = chunk
    if total is None or len(parts) != total:
        missing = sorted(set(range(1, (total or 0) + 1)) - set(parts))
        raise PlanError(f"incomplete share: missing part(s) {missing}")
    comp = b45decode("".join(parts[k] for k in range(1, total + 1)))
    d = zlib.decompressobj()
    try:
        raw = d.decompress(comp, MAX_JSON + 1)
    except zlib.error:
        raise PlanError("corrupt share data")
    if len(raw) > MAX_JSON or d.unconsumed_tail:
        raise PlanError("share data too large")
    try:
        payload = json.loads(raw)
    except ValueError:
        raise PlanError("corrupt share data")
    if not isinstance(payload, dict) or payload.get("v") not in (1, 2):
        raise PlanError("unsupported share version")
    if payload["v"] == 1:
        if not isinstance(payload.get("ch"), list):
            raise PlanError("unsupported share version")
        if not 1 <= len(payload["ch"]) <= MAX_CHANNELS_PER_SHARE:
            raise PlanError("share must contain 1..64 channels")
        return payload
    if set(payload) - {"v", "ch", "tg", "ct", "zn"}:
        raise PlanError(f"share contains unsupported part(s): {sorted(set(payload) - {'v', 'ch', 'tg', 'ct', 'zn'})}")
    for k in ("ch", "tg", "ct", "zn"):
        if k in payload and not isinstance(payload[k], list):
            raise PlanError(f"malformed share ({k} is not a list)")
    if not any(payload.get(k) for k in ("ch", "tg", "ct", "zn")):
        raise PlanError("the share is empty")
    _check_sizes(payload)
    for z in payload.get("zn", []):
        if (not isinstance(z, dict) or set(z) != {"name", "members"} or not isinstance(z["name"], str)
                or not isinstance(z["members"], list) or len(z["members"]) > 64
                or any(type(i) is not int or not 0 <= i < len(payload.get("ch", [])) for i in z["members"])):
            raise PlanError("malformed zone in share")
    return payload


def import_all(doc, payload):
    """Apply the talk groups, channels and zones of a decoded share to `doc` (contacts live elsewhere: see
    contacts.merge_shared). Returns {"channels": [new numbers], "talk_groups_added": n, "talk_groups_existing": n,
    "zones": [names]}; a zone whose name is taken is imported under a numbered variant."""
    rep = {"channels": [], "talk_groups_added": 0, "talk_groups_existing": 0, "zones": []}
    for t in payload.get("tg", []):
        if not isinstance(t, dict) or set(t) != {"name", "id", "type"} or type(t["id"]) is not int \
                or not isinstance(t["name"], str) or t["type"] not in ("group", "private", "all"):
            raise PlanError("malformed talk group in share")
        before = len(doc.get("talk_groups", []))
        ops.find_or_add_talk_group(doc, t["name"], t["id"], t["type"])
        if len(doc["talk_groups"]) > before:
            rep["talk_groups_added"] += 1
        else:
            rep["talk_groups_existing"] += 1
    new = import_channels(doc, {"ch": payload.get("ch", [])})
    rep["channels"] = new
    for z in payload.get("zn", []):
        name, k = z["name"], 1
        taken = {zz["name"] for zz in doc.get("zones", [])}
        while name in taken:
            k += 1
            name = f"{z['name'][:11 - len(str(k)) - 1]} {k}"
        ops.add_zone(doc, name, [new[i] for i in z["members"]])
        rep["zones"].append(name)
    return rep


def import_channels(doc, payload, zone=None):
    """Append the shared channels to `doc`. Returns the new channel numbers."""
    new = []
    for c in payload["ch"]:
        if not isinstance(c, dict):
            raise PlanError("malformed channel in share")
        bad = (set(c) - (CH_ALLOWED | {"tx_contact", "rx_group"})) | (set(c) & STRIP)
        if bad:
            raise PlanError(f"share contains unsupported field(s): {sorted(bad)}")
        c = dict(c)
        tg, rg = c.pop("tx_contact", None), c.pop("rx_group", None)
        if len(doc["channels"]) >= 4000:
            raise PlanError("channel table is full")
        if tg is not None:
            if not isinstance(tg, dict) or set(tg) != {"name", "id", "type"} or not isinstance(tg["id"], int):
                raise PlanError("malformed talk group in share")
            c["tx_contact"] = ops.find_or_add_talk_group(doc, tg["name"], tg["id"], tg["type"])
        if rg is not None:
            if not isinstance(rg, dict) or set(rg) != {"name", "ids"} or not isinstance(rg["ids"], list):
                raise PlanError("malformed rx group in share")
            c["rx_group"] = ops.find_or_add_rx_group(doc, rg["name"] if isinstance(rg["name"], str) else "RXG", rg["ids"])
        digital = c.get("mode", "analog") in ("digital", "fixed_digital")
        base = ops.DEFAULT_DIGITAL if digital else ops.DEFAULT_ANALOG
        ch = {**{k: v for k, v in base.items()}, **c}
        if doc.get("radio_ids"):
            ch.setdefault("radio_id_index", 0)
        doc["channels"].append(ch)
        ops._renumber(doc)
        new.append(len(doc["channels"]))
    if zone is not None:
        ops.zone_add_channels(doc, zone, new)
    return new
