"""High-level codeplug operations on the exported document (a plain dict).

These are what a UI calls: add/remove channels, add DMR channels, manage talk groups and zones.
They keep cross-references consistent (zones / scan lists follow channel renumbering; talk-group
and RX-group references are resolved by name or number) and never touch bytes themselves -
the result is a document that `Codeplug.apply` validates and patches into an image.
"""
import copy
from .codeplug import MAX_CHANNELS, MAX_ZONES, PlanError, RC_MAX as ROAM_CH_MAX, RZ_MAX as ROAM_ZONE_MAX

DEFAULT_ANALOG = dict(mode="analog", forbid_tx=False, power="high", lone_worker=False, bandwidth="25k",
                      scan_add=False, scan_list=0, forbid_talkaround=False, aprs_rx=False,
                      emergency_indicator=False, emergency_ack=False, emergency_system=0,
                      squelch=3, rx_squelch_mode="carrier/ctc", ptt_id_type="off", ptt_id=0,
                      vox=False, scramble=False, compander=False, talkback=False, ptt_id_display=False,
                      rx_tone=None, tx_tone=None)
DEFAULT_DIGITAL = dict(mode="digital", forbid_tx=False, power="high", lone_worker=False, bandwidth="12.5k",
                       scan_add=False, scan_list=0, forbid_talkaround=False, aprs_rx=False, squelch=3,
                       emergency_indicator=False, emergency_ack=False, emergency_system=0, aprs_report_channel=0,
                       rx_squelch_mode="carrier/ctc", ptt_id_type="off", color_code=1, timeslot="TS1",
                       encryption=False, short_data_confirm=False, tdma_direct=False,
                       private_confirm=False, rx_group=0, rx_tone=None, tx_tone=None)


def _sec(doc, name):
    return doc.setdefault(name, [])


def _renumber(doc):
    for i, c in enumerate(doc["channels"], 1):
        c["number"] = i
    for i, z in enumerate(doc.get("zones", []), 1):
        z["number"] = i


def ref_index(doc, section, v, what):
    """Resolve a reference (name or number) against doc[section] -> index."""
    if isinstance(v, int) and not isinstance(v, bool):
        return v
    hits = [r["index"] for r in doc.get(section, []) if r.get("name") == v]
    if len(hits) != 1:
        raise PlanError(f"{what} {v!r}: {'no such name' if not hits else 'ambiguous, use the number'}")
    return hits[0]


def free_index(items, limit, what):
    used = {r["index"] for r in items if "index" in r}
    for i in range(1, limit + 1):
        if i not in used:
            return i
    raise PlanError(f"no free {what} slot")


# ------------------------------------------------------------------ quick text messages
MAX_QUICK = 20


def add_quick_message(doc, text):
    msgs = _sec(doc, "quick_messages")
    if len(msgs) >= MAX_QUICK:
        raise PlanError(f"all {MAX_QUICK} quick message slots are used")
    msgs.append({"index": len(msgs) + 1, "text": text})
    return len(msgs)


def remove_quick_message(doc, slot):
    """Remove a message; later ones move up so the slots stay contiguous."""
    msgs = doc.get("quick_messages", [])
    keep = [m for m in msgs if m["index"] != slot]
    if len(keep) == len(msgs):
        raise PlanError(f"no quick message in slot {slot}")
    doc["quick_messages"] = [{"index": i, "text": m["text"]} for i, m in enumerate(keep, 1)]


# ------------------------------------------------------------------ DTMF
def _dtmf(doc):
    d = doc.get("dtmf")
    if not d:
        raise PlanError("this image has no DTMF block (0x06)")
    return d


# ------------------------------------------------------------------ Two Tone
def _two_tone(doc):
    d = doc.get("two_tone")
    if not d:
        raise PlanError("this image has no Two Tone block (0x03)")
    return d


# ------------------------------------------------------------------ Five Tone
def _five_tone(doc):
    d = doc.get("five_tone")
    if not d:
        raise PlanError("this image has no Five Tone block (0x03)")
    return d


# ------------------------------------------------------------------ MDC1200
def _mdc1200(doc):
    d = doc.get("mdc1200")
    if not d:
        raise PlanError("this image has no MDC1200 block (0x06)")
    return d


# ------------------------------------------------------------------ Analog Contacts
def set_channel_emergency(doc, numbers, indicator=None, ack=None, system=None):
    """Set the emergency fields of channels (numbers None = every channel). `system` is 0 (none) or an emergency system number and only a
    digital channel can take one; the document is checked as a whole when it is applied. Returns the number of channels changed."""
    chans = doc["channels"]
    nums = None if numbers is None else set(numbers)
    if nums is not None:
        bad = sorted(x for x in nums if not 1 <= x <= len(chans))
        if bad:
            raise PlanError(f"no such channel(s): {bad}")
    n = 0
    for c in chans:
        if nums is not None and c["number"] not in nums:
            continue
        if system and c.get("mode") not in ("digital", "fixed_digital"):
            raise PlanError(f"channel {c['number']} '{c['name']}' is analog: only a digital channel can use an emergency system")
        for k, v in (("emergency_indicator", indicator), ("emergency_ack", ack), ("emergency_system", system)):
            if v is not None:
                c[k] = v
        n += 1
    return n


def remove_emergency_systems(doc, numbers):
    """Remove digital emergency systems (1-based) and keep the channels that use them right: a channel on a removed system goes to none,
    and a channel on a later system follows its system up."""
    systems = _digital_emergency(doc)["systems"]
    gone = sorted(set(numbers))
    bad = [x for x in gone if not 1 <= x <= len(systems)]
    if bad:
        raise PlanError(f"no such emergency system(s): {bad}")
    newnum, k = {}, 0
    for old in range(1, len(systems) + 1):
        if old not in gone:
            k += 1
            newnum[old] = k
    removed = [systems[x - 1]["name"] for x in gone]
    doc["digital_emergency"]["systems"] = [s for i, s in enumerate(systems, 1) if i not in gone]
    for c in doc.get("channels", []):
        v = c.get("emergency_system")
        if isinstance(v, int) and not isinstance(v, bool) and v:
            c["emergency_system"] = newnum.get(v, 0)
    return removed


def _keys(doc):
    d = doc.get("encryption_keys")
    if not d:
        raise PlanError("this image has no key block (0x10)")
    return d["keys"]


def add_encryption_key(doc, name, type_, key=None):
    """Append a key slot (up to 8). `key` is hex digits and is required for every type but none; it stays write-only."""
    keys = _keys(doc)
    if len(keys) >= 8:
        raise PlanError("all 8 key slots are in use")
    e = {"name": name, "type": type_}
    if key is not None:
        e["key"] = key
    keys.append(e)


def set_encryption_key(doc, number, key):
    """Replace the key of slot `number` (1-based); the type stays as it is."""
    keys = _keys(doc)
    if not 1 <= number <= len(keys) or keys[number - 1].get("slot") == "unused":
        raise PlanError(f"no encryption key in slot {number}")
    keys[number - 1]["key"] = key


def remove_encryption_keys(doc, numbers):
    """Remove key slots (1-based). Later keys move up and keep their key bytes (each carries a `from` pointer, never the key itself).
    A channel that used a removed key stops encrypting (key none, encryption off); a channel on a later key follows its key up."""
    keys = _keys(doc)
    gone = sorted(set(numbers))
    bad = [x for x in gone if not 1 <= x <= len(keys) or keys[x - 1].get("slot") == "unused"]
    if bad:
        raise PlanError(f"no such encryption key slot(s): {bad}")
    newnum, k = {}, 0
    for old in range(1, len(keys) + 1):
        if old not in gone:
            k += 1
            newnum[old] = k
    kept = []
    for old in range(1, len(keys) + 1):
        if old in gone:
            continue
        e = dict(keys[old - 1])
        if e.get("slot") != "unused":
            e.setdefault("from", old)
        kept.append(e)
    while kept and kept[-1].get("slot") == "unused":
        kept.pop()
    doc["encryption_keys"]["keys"] = kept
    for c in doc.get("channels", []):
        v = c.get("encryption_key")
        if isinstance(v, int) and not isinstance(v, bool) and v:
            if v in gone or v not in newnum:
                c["encryption_key"] = 0
                if "encryption" in c:
                    c["encryption"] = False
            else:
                c["encryption_key"] = newnum[v]
    return [keys[x - 1]["name"] for x in gone]


def _digital_emergency(doc):
    d = doc.get("digital_emergency")
    if not d:
        raise PlanError("this image has no emergency block (0x10)")
    return d


def _analog_contacts(doc):
    d = doc.get("analog_contacts")
    if not d:
        raise PlanError("this image has no analog contact block (0x06)")
    return d


# ------------------------------------------------------------------ APRS
def _aprs(doc):
    a = doc.get("aprs")
    if not a:
        raise PlanError("this image has no APRS settings (it has no settings block)")
    return a


# ------------------------------------------------------------------ roaming zones and channels
def _roam(doc):
    return doc.setdefault("roaming", {"auto_roaming": False, "timer": 1, "zone": 1, "channels": [], "zones": []})


def add_roaming_channel(doc, name, rx, tx=None, color_code=0, slot=1):
    """Append a roaming channel. Returns its number."""
    r = _roam(doc)
    if len(r["channels"]) >= ROAM_CH_MAX:
        raise PlanError(f"all {ROAM_CH_MAX} roaming channel slots are used")
    n = len(r["channels"]) + 1
    r["channels"].append({"index": n, "name": name, "rx": rx, "tx": rx if tx is None else tx, "color_code": color_code, "slot": slot})
    return n


def remove_roaming_channels(doc, numbers):
    """Remove roaming channels and renumber; zones drop them and follow the renumbering."""
    r = _roam(doc)
    n = len(r["channels"])
    numbers = sorted(set(numbers))
    bad = [x for x in numbers if not isinstance(x, int) or isinstance(x, bool) or not 1 <= x <= n]
    if bad:
        raise PlanError(f"no such roaming channel(s): {bad}")
    gone = set(numbers)
    newnum, k = {}, 0
    for old in range(1, n + 1):
        if old not in gone:
            k += 1
            newnum[old] = k
    removed = [c["name"] for c in r["channels"] if c["index"] in gone]
    r["channels"] = [{**c, "index": newnum[c["index"]]} for c in r["channels"] if c["index"] not in gone]
    for z in r["zones"]:
        z["channels"] = [newnum[c] for c in z["channels"] if c in newnum]
    return removed


def add_roaming_zone(doc, name, channels=None):
    """Append a roaming zone with the given member channel numbers. Returns its number."""
    r = _roam(doc)
    if len(r["zones"]) >= ROAM_ZONE_MAX:
        raise PlanError(f"all {ROAM_ZONE_MAX} roaming zone slots are used")
    n = len(r["zones"]) + 1
    r["zones"].append({"index": n, "name": name, "channels": list(channels or [])})
    return n


def remove_roaming_zones(doc, numbers):
    """Remove roaming zones and renumber. The selected zone follows its zone; if it was removed, zone 1 is selected."""
    r = _roam(doc)
    n = len(r["zones"])
    numbers = sorted(set(numbers))
    bad = [x for x in numbers if not isinstance(x, int) or isinstance(x, bool) or not 1 <= x <= n]
    if bad:
        raise PlanError(f"no such roaming zone(s): {bad}")
    gone = set(numbers)
    newnum, k = {}, 0
    for old in range(1, n + 1):
        if old not in gone:
            k += 1
            newnum[old] = k
    removed = [z["name"] for z in r["zones"] if z["index"] in gone]
    r["zones"] = [{**z, "index": newnum[z["index"]]} for z in r["zones"] if z["index"] not in gone]
    r["zone"] = newnum.get(r["zone"], 1)
    return removed


# ------------------------------------------------------------------ channels
def add_channel(doc, name, rx, tx=None, **fields):
    """Append an analog channel (digital ones: use add_dmr_channel). Returns its number."""
    if len(doc["channels"]) >= MAX_CHANNELS:
        raise PlanError("channel table is full")
    fields.setdefault("mode", "analog")
    if fields["mode"] in ("digital", "fixed_digital"):
        raise PlanError("use add_dmr_channel for digital channels")
    ch = {**copy.deepcopy(DEFAULT_ANALOG), **{k: v for k, v in fields.items() if v is not None}}
    ch.update(name=name, rx=rx, tx=rx if tx is None else tx)
    if doc.get("radio_ids"):
        ch.setdefault("radio_id_index", 0)
    doc["channels"].append(ch)
    _renumber(doc)
    return len(doc["channels"])


def remove_channels(doc, numbers):
    """Remove channels and renumber. Zones and scan lists drop the removed channels and follow the
    renumbering, so no reference is left pointing at the wrong channel."""
    numbers = sorted(set(numbers))
    n = len(doc["channels"])
    bad = [x for x in numbers if not 1 <= x <= n]
    if bad:
        raise PlanError(f"no such channel(s): {bad}")
    gone = set(numbers)
    newnum, k = {}, 0
    for old in range(1, n + 1):
        if old not in gone:
            k += 1
            newnum[old] = k
    removed = [c["name"] for c in doc["channels"] if c["number"] in gone]
    doc["channels"] = [c for c in doc["channels"] if c["number"] not in gone]
    for sec in ("zones", "scan_lists"):
        for item in doc.get(sec, []):
            item["channels"] = [newnum[c] for c in item.get("channels", []) if c in newnum]
    rc = (doc.get("aprs") or {}).get("report_channels")        # APRS report channels: a removed channel becomes "current channel" (0)
    if rc:
        doc["aprs"]["report_channels"] = [newnum.get(c, 0) if c else 0 for c in rc]
    for e in (doc.get("digital_emergency") or {}).get("systems", []):     # emergency revert channels: a removed channel becomes "none" (0)
        c = e.get("revert_channel")
        if isinstance(c, int) and not isinstance(c, bool) and c:
            e["revert_channel"] = newnum.get(c, 0)
    _renumber(doc)
    return removed


# ------------------------------------------------------------------ talk groups / rx groups
def find_or_add_talk_group(doc, name, dmr_id, call_type="group"):
    tgs = _sec(doc, "talk_groups")
    for t in tgs:
        if t["id"] == dmr_id and t["type"] == call_type:
            return t["index"]
    idx = free_index(tgs, 169, "talk group")
    tgs.append({"index": idx, "name": name, "id": dmr_id, "type": call_type})
    tgs.sort(key=lambda t: t["index"])
    return idx


def remove_talk_group(doc, ref, reassign=None):
    """Remove a talk group. Channels using it must be reassigned (or refused)."""
    idx = ref_index(doc, "talk_groups", ref, "talk group")
    users = [c for c in doc["channels"]
             if c.get("tx_contact") not in (None, 0) and ref_index(doc, "talk_groups", c["tx_contact"], "tx_contact") == idx]
    if users and reassign is None:
        raise PlanError(f"talk group {idx} is used by channel(s) "
                        f"{[c['number'] for c in users]}; pass a replacement or remove them first")
    for c in users:
        c["tx_contact"] = reassign if reassign is not None else 0
    doc["talk_groups"] = [t for t in doc["talk_groups"] if t["index"] != idx]
    return len(users)


def find_or_add_rx_group(doc, name, ids):
    groups = _sec(doc, "rx_groups")
    for g in groups:
        if g["ids"] == ids:
            return g["index"]
    idx = free_index(groups, 32, "rx group")
    groups.append({"index": idx, "name": name[:11], "ids": list(ids)})
    groups.sort(key=lambda g: g["index"])
    return idx


# ------------------------------------------------------------------ DMR channel
def add_dmr_channel(doc, name, rx, tx=None, color_code=1, timeslot="TS1", tg_name=None, tg_id=None,
                    tg_type="group", tg=None, rx_group=None, **fields):
    """Add a digital channel. The transmit talk group is given either as an existing one (`tg`: name or
    number) or as (tg_name, tg_id[, tg_type]) which is created if no talk group has that ID/type yet."""
    if len(doc["channels"]) >= MAX_CHANNELS:
        raise PlanError("channel table is full")
    if tg is not None:
        tg_idx = ref_index(doc, "talk_groups", tg, "talk group")
    elif tg_id is not None:
        tg_idx = find_or_add_talk_group(doc, tg_name or f"TG {tg_id}", tg_id, tg_type)
    else:
        tg_idx = 0
    rxg = 0
    if rx_group is not None:
        if isinstance(rx_group, (list, tuple)):
            rxg = find_or_add_rx_group(doc, f"RXG {name}"[:11], list(rx_group))
        else:
            rxg = ref_index(doc, "rx_groups", rx_group, "rx group")
    elif tg_idx and tg_id is not None:
        rxg = 0
    ch = {**copy.deepcopy(DEFAULT_DIGITAL), **{k: v for k, v in fields.items() if v is not None}}
    ch.update(name=name, rx=rx, tx=rx if tx is None else tx, color_code=color_code, timeslot=timeslot,
              rx_group=rxg, tx_contact=tg_idx)
    if doc.get("radio_ids"):
        ch.setdefault("radio_id_index", 0)
    doc["channels"].append(ch)
    _renumber(doc)
    return len(doc["channels"])


# ------------------------------------------------------------------ zones
def add_zone(doc, name, channels=()):
    zones = _sec(doc, "zones")
    if len(zones) >= MAX_ZONES:
        raise PlanError("zone table is full")
    zones.append({"number": len(zones) + 1, "name": name, "channels": list(channels)})
    return len(zones)


def zone_by(doc, ref):
    zs = doc.get("zones", [])
    if isinstance(ref, int) and not isinstance(ref, bool):
        if not 1 <= ref <= len(zs):
            raise PlanError(f"no zone {ref}")
        return zs[ref - 1]
    hits = [z for z in zs if z["name"] == ref]
    if len(hits) != 1:
        raise PlanError(f"zone {ref!r}: {'no such zone' if not hits else 'ambiguous'}")
    return hits[0]


def zone_add_channels(doc, ref, channels):
    z = zone_by(doc, ref)
    for c in channels:
        if not 1 <= c <= len(doc["channels"]):
            raise PlanError(f"no such channel {c}")
        if c not in z["channels"]:
            z["channels"].append(c)
    if len(z["channels"]) > 64:
        raise PlanError("a zone holds at most 64 channels")


def remove_zone(doc, ref):
    z = zone_by(doc, ref)
    doc["zones"].remove(z)
    for i, zz in enumerate(doc["zones"], 1):
        zz["number"] = i


# ------------------------------------------------------------------ scan lists
def add_scan_list(doc, name, channels=()):
    sl = _sec(doc, "scan_lists")
    sl.append({"index": len(sl) + 1, "name": name, "channels": list(channels)})
    return len(sl)


# ------------------------------------------------------------------ CSV lists (see csvlists.py)
def import_channels_csv(doc, text, replace=False):
    from . import csvlists
    return csvlists.channels_from_csv(doc, text, replace)


def import_zones_csv(doc, text, replace=False):
    from . import csvlists
    return csvlists.zones_from_csv(doc, text, replace)


# ------------------------------------------------------------------ transmit block
def _tx_targets(doc, numbers):
    chans = {c["number"]: c for c in doc.get("channels", [])}
    if numbers is None:                                  # every channel
        return list(chans.values())
    nums = list(dict.fromkeys(numbers))
    bad = [n for n in nums if isinstance(n, bool) or not isinstance(n, int) or n not in chans]
    if bad:
        raise PlanError(f"no such channel(s): {bad}")
    return [chans[n] for n in nums]


def _set_forbid_tx(doc, numbers, value):
    changed = 0
    for c in _tx_targets(doc, numbers):
        if c.get("forbid_tx") is not value:
            c["forbid_tx"] = value
            changed += 1
    return changed


def block_transmit(doc, numbers=None):
    """Set the "forbid transmit" flag on channels (every channel when `numbers` is None). Frequencies are kept, so
    allow_transmit puts a channel back exactly as it was. Unknown channel numbers are refused before anything changes.
    Returns how many channels were changed."""
    return _set_forbid_tx(doc, numbers, True)


def allow_transmit(doc, numbers=None):
    """Clear the "forbid transmit" flag on channels (every channel when `numbers` is None): the manual allow after a
    global block. Returns how many channels were changed."""
    return _set_forbid_tx(doc, numbers, False)
