"""Channel and zone lists as CSV, using the vendor programming software's column names and wording.

The column names and the wording of the choice values (Low / Middle / High, Slot 1, 12.5KHz and so on) come
from the vendor software's own text. They have not been checked against a CSV file it wrote, so import is
tolerant: headers match regardless of case and spacing, unknown columns are ignored (and reported), and
a few alternative spellings of each value are accepted.

Everything works on the exported document (see Codeplug.export); nothing here touches an image or a radio.
Import is all or nothing: the first bad row stops it with that row's number.
"""
import copy, csv, io, re
from .codeplug import MAX_CHANNELS, MAX_ZONES, PlanError
from .contacts import _defuse, _undefuse
from . import ops

# (CSV header, document key, kind). kind: s text, f frequency, i integer, b on/off, t tone, sl scan list,
# tg talk group, rg receive group, or the name of a choice table below.
CHANNEL_COLUMNS = [
    ("No.", "number", "skip"),
    ("Channel Name", "name", "s"),
    ("Channel Type", "mode", "mode"),
    ("RX Frequency[MHz]", "rx", "f"),
    ("TX Frequency[MHz]", "tx", "f"),
    ("Power", "power", "power"),
    ("Band Width", "bandwidth", "bandwidth"),
    ("Scan List", "scan_list", "sl"),
    ("Emergency System", "emergency_system", "i"),
    ("Squelch Level", "squelch", "i"),
    ("APRS Report Type", "aprs_report", "aprs"),
    ("Forbid TX", "forbid_tx", "b"),
    ("APRS Receive", "aprs_rx", "b"),
    ("Forbid Talkaround", "forbid_talkaround", "b"),
    ("Auto Scan", "scan_add", "b"),
    ("Lone Work", "lone_worker", "b"),
    ("Emergency Indicator", "emergency_indicator", "b"),
    ("Emergency ACK", "emergency_ack", "b"),
    ("TX Contact", "tx_contact", "tg"),
    ("RX Group List", "rx_group", "rg"),
    ("Color Code", "color_code", "i"),
    ("Time Slot", "timeslot", "slot"),
    ("Encryption", "encryption", "b"),
    ("Encryption ID", "encryption_key", "i"),
    ("Direct Dual Mode", "tdma_direct", "b"),
    ("Private Confirm", "private_confirm", "b"),
    ("Short Data Confirm", "short_data_confirm", "b"),
    ("DMR ID", "radio_id_index", "i"),
    ("CTC/DCS Decode", "rx_tone", "t"),
    ("CTC/DCS Encode", "tx_tone", "t"),
    ("Scramble", "scramble", "b"),
    ("RX Squelch Mode", "rx_squelch_mode", "sqm"),
    ("Signaling Type", "signaling", "sig"),
    ("PTT ID", "ptt_id_type", "pttid"),
    ("VOX Function", "vox", "b"),
    ("PTT ID Display", "ptt_id_display", "b"),
]

# choice tables: document value -> label written on export. Import also accepts the document value itself.
CHOICES = {
    "mode": {"analog": "Analog", "digital": "Digital", "fixed_analog": "Fixed Analog", "fixed_digital": "Fixed Digital"},
    "power": {"low": "Low", "mid": "Middle", "high": "High"},
    "bandwidth": {"12.5k": "12.5KHz", "25k": "25KHz"},
    "aprs": {"off": "Off", "digital": "Digital", "analog": "Analog"},
    "slot": {"TS1": "Slot 1", "TS2": "Slot 2"},
    "sqm": {"carrier/ctc": "Carrier/CTC", "optional": "Optional Signaling", "ctc&optional": "CTC & Optional Signaling",
            "ctc|optional": "CTC | Optional Signaling"},
    "sig": {"none": "None", "dtmf": "DTMF", "two_tone": "Two Tone", "five_tone": "Five Tone", "mdc1200": "BDC1200"},
    "pttid": {"off": "OFF", "bot": "BOT", "eot": "EOT", "both": "BOTH"},
}
EXTRA_SPELLINGS = {"sig": {"mdc1200": "mdc1200", "mdc-1200": "mdc1200", "bdc-1200": "mdc1200"},
                   "power": {"medium": "mid"}, "slot": {"ts1": "TS1", "ts2": "TS2", "1": "TS1", "2": "TS2"}}
FLOAT_RE = re.compile(r"[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?")
INT_RE = re.compile(r"[+-]?\d+")
TRUE, FALSE = {"on", "yes", "true", "1"}, {"off", "no", "false", "0"}
FAMILY = {"analog": "analog", "fixed_analog": "analog", "digital": "digital", "fixed_digital": "digital"}


class CsvListError(PlanError):
    pass


def _norm(h):
    return " ".join(h.strip().lower().split())


def _fmt_freq(v):
    return "" if v is None else f"{v:.5f}"


def _lookup(table, label):
    """Document value for a label (or for the document value itself); None when it is neither."""
    t = _norm(label)
    for doc_v, lab in CHOICES[table].items():
        if t == _norm(lab) or t == _norm(str(doc_v)):
            return doc_v
    return EXTRA_SPELLINGS.get(table, {}).get(t)


def _name_of(items, idx, key="index"):
    for it in items:
        if it.get(key) == idx:
            return it["name"]
    return None


# ------------------------------------------------------------------ channels: export
def channels_to_csv(doc):
    scans, tgs, rxgs = doc.get("scan_lists", []), doc.get("talk_groups", []), doc.get("rx_groups", [])
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow([h for h, _, _ in CHANNEL_COLUMNS])
    for c in doc["channels"]:
        row = []
        for _, key, kind in CHANNEL_COLUMNS:
            v = c.get(key)
            if key not in c and kind != "skip":
                cell = ""
            elif kind == "skip":
                cell = str(c["number"])
            elif kind == "s":
                cell = v
            elif kind == "f":
                cell = _fmt_freq(v)
            elif kind == "i":
                cell = "" if v is None else str(v)
            elif kind == "b":
                cell = "On" if v else "Off"
            elif kind == "t":
                cell = "None" if v is None else str(v)
            elif kind == "sl":
                cell = "None" if not v else (_name_of(scans, v) or str(v))
            elif kind == "tg":
                cell = "None" if not v else (v if isinstance(v, str) else (_name_of(tgs, v) or str(v)))
            elif kind == "rg":
                cell = "None" if not v else (v if isinstance(v, str) else (_name_of(rxgs, v) or str(v)))
            else:
                cell = CHOICES[kind].get(v, str(v))
            row.append(_defuse(cell) if isinstance(cell, str) else cell)
        w.writerow(row)
    return buf.getvalue()


# ------------------------------------------------------------------ channels: import
def _parse_cell(kind, text, doc, what):
    """Document value for one non-blank cell. Raises CsvListError(what + reason)."""
    t = text.strip()
    if kind == "s":
        return t
    if kind == "f":
        if not FLOAT_RE.fullmatch(t):
            raise CsvListError(f"{what}: {t!r} is not a frequency in MHz")
        return float(t)
    if kind == "i":
        if _norm(t) == "none":
            return 0
        if not INT_RE.fullmatch(t):
            raise CsvListError(f"{what}: {t!r} is not a whole number")
        return int(t)
    if kind == "b":
        if _norm(t) in TRUE:
            return True
        if _norm(t) in FALSE:
            return False
        raise CsvListError(f"{what}: {t!r} is not On or Off")
    if kind == "t":
        return None if _norm(t) == "none" else t
    if kind in ("sl", "tg", "rg"):
        if _norm(t) == "none":
            return 0
        sect, label = {"sl": ("scan_lists", "scan list"), "tg": ("talk_groups", "talk group"), "rg": ("rx_groups", "receive group")}[kind]
        hits = [x for x in doc.get(sect, []) if x["name"] == t]
        if not hits:
            raise CsvListError(f"{what}: no {label} named {t!r}")
        if len(hits) > 1:
            raise CsvListError(f"{what}: more than one {label} is named {t!r}")
        return hits[0]["index"] if kind == "sl" else t
    v = _lookup(kind, t)
    if v is None:
        raise CsvListError(f"{what}: {t!r} is not one of {', '.join(CHOICES[kind].values())}")
    return v


def channels_from_csv(doc, text, replace=False):
    """Merge a channel CSV into `doc`: rows are matched on channel name (an existing channel gets the cells
    that are filled in, a new name adds a channel). With replace=True the existing channels are removed first.
    Returns a report dict."""
    rows = list(csv.reader(io.StringIO(text.lstrip("\ufeff"))))
    if not rows:
        raise CsvListError("the CSV is empty")
    cols, ignored = {}, []
    by_header = {_norm(h): (k, kind) for h, k, kind in CHANNEL_COLUMNS}
    for i, h in enumerate(rows[0]):
        if _norm(h) in by_header and by_header[_norm(h)][1] != "skip":
            cols[i] = by_header[_norm(h)]
        elif h.strip() and _norm(h) != "no.":
            ignored.append(h.strip())
    if not any(k == "name" for k, _ in cols.values()):
        raise CsvListError("the CSV needs a header row with a 'Channel Name' column")
    work = copy.deepcopy(doc)
    if replace and work["channels"]:
        ops.remove_channels(work, [c["number"] for c in work["channels"]])
    added = updated = unchanged = 0
    for ln, row in enumerate(rows[1:], 2):
        if not any(x.strip() for x in row):
            continue
        given = {}
        for i, (key, kind) in cols.items():
            cell = _undefuse(row[i].strip()) if i < len(row) else ""
            if cell != "":
                given[key] = _parse_cell(kind, cell, work, f"row {ln}, '{next(h for h, k, _ in CHANNEL_COLUMNS if k == key)}'")
        name = given.get("name")
        if not name:
            raise CsvListError(f"row {ln}: the channel name is empty")
        hits = [c for c in work["channels"] if c["name"] == name]
        if len(hits) > 1:
            raise CsvListError(f"row {ln}: more than one channel is named {name!r}; rename them first")
        if hits:
            ch = hits[0]
            fam = FAMILY.get(given.get("mode", ch["mode"]))
            if fam != FAMILY.get(ch["mode"]):
                raise CsvListError(f"row {ln}: {name!r} is {ch['mode']}; changing a channel between analog and digital is not supported (remove it first)")
            before = copy.deepcopy(ch)
            ch.update(given)
            if ch == before:
                unchanged += 1
            else:
                updated += 1
            continue
        if "rx" not in given:
            raise CsvListError(f"row {ln}: a new channel needs an RX Frequency")
        if len(work["channels"]) >= MAX_CHANNELS:
            raise CsvListError(f"row {ln}: the channel table is full ({MAX_CHANNELS})")
        mode = given.get("mode", "analog")
        base = copy.deepcopy(ops.DEFAULT_DIGITAL if FAMILY[mode] == "digital" else ops.DEFAULT_ANALOG)
        ch = {**base, **given}
        ch.setdefault("tx", ch["rx"])
        if FAMILY[mode] == "digital":
            ch.setdefault("tx_contact", 0)
            ch.setdefault("rx_group", 0)
        if work.get("radio_ids"):
            ch.setdefault("radio_id_index", 0)
        work["channels"].append(ch)
        ops._renumber(work)
        added += 1
    doc.clear()
    doc.update(work)
    return {"added": added, "updated": updated, "unchanged": unchanged, "ignored_columns": ignored}


# ------------------------------------------------------------------ zones
ZONE_HEADERS = ["No.", "Zone Name", "Channel Members"]


def zones_to_csv(doc):
    names = [c["name"] for c in doc["channels"]]
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(ZONE_HEADERS)
    for z in doc.get("zones", []):
        members = []
        for n in z["channels"]:
            nm = names[n - 1] if 1 <= n <= len(names) else None
            members.append(f"#{n}" if nm is None or names.count(nm) != 1 or "|" in nm else nm)
        w.writerow([z["number"], _defuse(z["name"]), _defuse("|".join(members))])
    return buf.getvalue()


def _member(token, chans, ln):
    t = token.strip()
    hits = [c["number"] for c in chans if c["name"] == t]
    if len(hits) == 1:
        return hits[0]
    if len(hits) > 1:
        raise CsvListError(f"row {ln}: more than one channel is named {t!r}; use #number instead")
    digits = t[1:] if t.startswith("#") else t
    if re.fullmatch(r"\d+", digits) and 1 <= int(digits) <= len(chans):
        return int(digits)
    raise CsvListError(f"row {ln}: no channel {t!r}")


def zones_from_csv(doc, text, replace=False):
    """Merge a zone CSV into `doc`, matching zones on name. Members are channel names separated by '|'
    (or #number). With replace=True the existing zones are removed first."""
    rows = list(csv.reader(io.StringIO(text.lstrip("\ufeff"))))
    if not rows:
        raise CsvListError("the CSV is empty")
    low = [_norm(h) for h in rows[0]]
    if "zone name" not in low:
        raise CsvListError("the CSV needs a header row with a 'Zone Name' column")
    ni = low.index("zone name")
    mi = low.index("channel members") if "channel members" in low else None
    work = copy.deepcopy(doc)
    if replace:
        work["zones"] = []
    added = updated = unchanged = 0
    for ln, row in enumerate(rows[1:], 2):
        if not any(x.strip() for x in row):
            continue
        name = _undefuse(row[ni].strip()) if ni < len(row) else ""
        if not name:
            raise CsvListError(f"row {ln}: the zone name is empty")
        members = None
        if mi is not None:
            cell = _undefuse(row[mi].strip()) if mi < len(row) else ""
            members = []
            for tok in (cell.split("|") if cell else []):
                n = _member(tok, work["channels"], ln)
                if n not in members:
                    members.append(n)
        hits = [z for z in work.get("zones", []) if z["name"] == name]
        if len(hits) > 1:
            raise CsvListError(f"row {ln}: more than one zone is named {name!r}")
        if hits:
            if members is None or members == hits[0]["channels"]:
                unchanged += 1
            else:
                hits[0]["channels"] = members
                updated += 1
        else:
            if len(work.get("zones", [])) >= MAX_ZONES:
                raise CsvListError(f"row {ln}: the zone table is full ({MAX_ZONES})")
            ops.add_zone(work, name, members or [])
            added += 1
    doc.clear()
    doc.update(work)
    return {"added": added, "updated": updated, "unchanged": unchanged}
