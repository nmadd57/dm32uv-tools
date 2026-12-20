"""Channel sharing via QR codes (format "DM32:1").

  text    := "DM32:1:" part "/" total ":" chunk        (one per QR code)
  payload := base45( zlib( canonical-json ) )          (chunks concatenated in order)
  json    := {"v": 1, "ch": [channel, ...]}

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


def encode(payload, max_chunk=800):
    raw = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("ascii")
    data = b45encode(zlib.compress(raw, 9))
    parts = [data[i:i + max_chunk] for i in range(0, len(data), max_chunk)] or [""]
    return [f"{PREFIX}{k}/{len(parts)}:{p}" for k, p in enumerate(parts, 1)]


# ---------------------------------------------------------------- import
def decode(strings):
    """Reassemble parts (any order, duplicates ok) and return the payload dict."""
    parts, total = {}, None
    for s in strings:
        s = s.strip()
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
    if not isinstance(payload, dict) or payload.get("v") != 1 or not isinstance(payload.get("ch"), list):
        raise PlanError("unsupported share version")
    if not 1 <= len(payload["ch"]) <= MAX_CHANNELS_PER_SHARE:
        raise PlanError("share must contain 1..64 channels")
    return payload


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
