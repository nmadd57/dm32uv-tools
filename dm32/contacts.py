"""The DMR contact database (V-frame 0x0F region): decode, edit, CSV import/export, verified write.

Layout (spec: DMR Contact Database, checked against a real radio): 4 KB blocks starting at the region start.
Block 0 begins with a 16-byte header (uint32 LE count, 12 more bytes kept as they are); entries are 92 bytes,
44 to a block, none straddling a block boundary (block 0's start at +0x10, later blocks at +0x00).
Entry: name[16] | dmr_id uint24 LE | flag | callsign[8] | city[16] | state[16] | country[16] | remark[16];
strings are NUL-terminated and 0xFF-padded.

Edits patch: an entry whose decoded value is unchanged keeps its exact bytes, so unknown bits survive
and only the 4 KB blocks that really change are written.
"""
import csv, io
from .link import LinkError

PAGE = 4096
REC = 92
PER = 44
HDR = 0x10
MAX_CONTACTS = 150000                              # the largest any firmware allows (stock: 50000, "L01": 150000)
MAX_ID = 0xFFFFFF
FIELDS = ("name", "dmr_id", "callsign", "city", "state", "country", "remark")
_STR = {"name": (0, 16), "callsign": (20, 8), "city": (28, 16), "state": (44, 16), "country": (60, 16), "remark": (76, 16)}


class ContactError(ValueError):
    pass


def entry_offset(i):
    page = i // PER
    return page * PAGE + (HDR if page == 0 else 0) + (i % PER) * REC


def blocks_for(count):
    return max(1, -(-count // PER))


def _cstr(b):
    out = bytearray()
    for x in b:
        if x in (0x00, 0xFF):
            break
        out.append(x)
    return out.decode("latin-1")


def count_of(data):
    if len(data) < HDR:
        raise ContactError("contact data too short")
    n = int.from_bytes(data[:4], "little")
    if n == 0xFFFFFFFF:                                # a blank region: no contacts yet
        return 0
    if n > MAX_CONTACTS:
        raise ContactError(f"implausible contact count {n}")
    if entry_offset(n - 1) + REC > len(data) if n else False:
        raise ContactError("contact data is shorter than its count says")
    return n


def decode_entry(data, i):
    o = entry_offset(i)
    e = data[o:o + REC]
    c = {k: _cstr(e[a:a + n]) for k, (a, n) in _STR.items()}
    c["dmr_id"] = int.from_bytes(e[16:19], "little")
    c["flag"] = e[19]                                  # purpose unknown: carried along unchanged
    return {k: c[k] for k in ("name", "dmr_id", "callsign", "city", "state", "country", "remark", "flag")}


def decode(data):
    return [decode_entry(data, i) for i in range(count_of(data))]


def _clean(c):
    """Validate one contact and return it with every field normalised."""
    out = {}
    for k, (_, n) in _STR.items():
        v = c.get(k, "")
        v = "" if v is None else str(v).strip()
        if len(v) > n - 1:
            raise ContactError(f"{k} {v!r} is longer than {n - 1} characters")
        if any(ord(ch) < 32 or ord(ch) > 126 for ch in v):
            raise ContactError(f"{k} {v!r} must be plain ASCII")
        out[k] = v
    if not out["name"]:
        raise ContactError("a contact needs a name")
    try:
        i = int(c.get("dmr_id"))
    except (TypeError, ValueError):
        raise ContactError(f"bad DMR ID {c.get('dmr_id')!r}")
    if not 1 <= i <= MAX_ID:
        raise ContactError(f"DMR ID {i} is outside 1..{MAX_ID}")
    out["dmr_id"] = i
    f = c.get("flag", 0)
    out["flag"] = f if isinstance(f, int) and 0 <= f <= 255 else 0
    return out


def validate(contacts):
    seen = {}
    out = []
    for n, c in enumerate(contacts, 1):
        cc = _clean(c)
        if cc["dmr_id"] in seen:
            raise ContactError(f"DMR ID {cc['dmr_id']} appears twice (contacts {seen[cc['dmr_id']]} and {n})")
        seen[cc["dmr_id"]] = n
        out.append(cc)
    if len(out) > MAX_CONTACTS:
        raise ContactError(f"too many contacts ({len(out)}; the radio holds {MAX_CONTACTS})")
    return out


def encode_entry(c):
    e = bytearray(b"\xff" * REC)
    for k, (a, n) in _STR.items():
        v = c[k].encode("ascii")
        e[a:a + len(v)] = v
        e[a + len(v)] = 0
    e[16:19] = c["dmr_id"].to_bytes(3, "little")
    e[19] = c["flag"]
    return bytes(e)


def _same(a, b):
    return all(a.get(k) == b.get(k) for k in FIELDS)


def apply(data, contacts):
    """Return `data` patched so the database holds exactly `contacts` (blocks are only ever added at the end)."""
    old_n = count_of(data)
    new = validate(contacts)
    if len(new) == old_n and all(_same(decode_entry(data, i), c) for i, c in enumerate(new)):
        return bytes(data)                              # nothing changed (also keeps a blank region blank)
    out = bytearray(data)
    need = blocks_for(len(new)) * PAGE
    if len(out) < need:
        out += b"\xff" * (need - len(out))
    for i, c in enumerate(new):
        if i < old_n and _same(decode_entry(data, i), c):
            continue
        o = entry_offset(i)
        out[o:o + REC] = encode_entry(c)
    for i in range(len(new), old_n):                    # slots freed by removals
        o = entry_offset(i)
        out[o:o + REC] = b"\xff" * REC
    out[:4] = len(new).to_bytes(4, "little")
    return bytes(out)


def changed_blocks(old, new):
    n = max(len(old), len(new)) // PAGE
    ch = []
    for k in range(n):
        a = old[k * PAGE:(k + 1) * PAGE]
        b = new[k * PAGE:(k + 1) * PAGE]
        if a != b:
            ch.append(k)
    return ch


# ------------------------------------------------------------------ editing helpers
def add(contacts, name, dmr_id, **fields):
    contacts = list(contacts)
    contacts.append({"name": name, "dmr_id": dmr_id, **fields})
    validate(contacts)
    return contacts


def remove(contacts, refs):
    """Remove by DMR ID (int) or exact name (str); unknown references are an error."""
    contacts = list(contacts)
    for r in refs:
        hit = [c for c in contacts if (isinstance(r, int) and c["dmr_id"] == r) or (isinstance(r, str) and c["name"] == r)]
        if not hit:
            raise ContactError(f"no contact {r!r}")
        for h in hit:
            contacts.remove(h)
    return contacts


def run_steps(contacts, steps):
    """JSON-friendly edit steps (used for the cross-language golden vectors):
    {"op":"add", "name":.., "dmr_id":.., <fields>} | {"op":"rm", "refs":[..]} | {"op":"csv", "text":.., "replace":bool}"""
    for st in steps:
        op = st["op"]
        if op == "add":
            contacts = add(contacts, st["name"], st["dmr_id"], **{k: st[k] for k in ("callsign", "city", "state", "country", "remark") if k in st})
        elif op == "rm":
            contacts = remove(contacts, st["refs"])
        elif op == "csv":
            contacts, _ = import_csv(contacts, st["text"], replace=st.get("replace", False))
        else:
            raise ContactError(f"unknown step {op!r}")
    return contacts


def merge_shared(contacts, items):
    """Merge contacts from a share (dicts with name, dmr_id, ...) on the DMR ID. Returns (list, report)."""
    from .codeplug import PlanError
    out = [dict(c) for c in contacts]
    by_id = {c["dmr_id"]: c for c in out}
    added = updated = unchanged = 0
    for it in items:
        if not isinstance(it, dict) or not {"name", "dmr_id"} <= set(it) or set(it) - {"name", "dmr_id", "callsign", "city", "state", "country", "remark"}:
            raise PlanError("malformed contact in share")
        if type(it["dmr_id"]) is not int or any(not isinstance(it[k], str) for k in it if k != "dmr_id"):
            raise PlanError("malformed contact in share")
        rec = _clean(it)
        cur = by_id.get(rec["dmr_id"])
        if cur is None:
            out.append(rec); by_id[rec["dmr_id"]] = rec; added += 1
        elif _same(cur, rec):
            unchanged += 1
        else:
            rec["flag"] = cur.get("flag", 0)
            cur.update(rec); updated += 1
    validate(out)
    return out, {"added": added, "updated": updated, "unchanged": unchanged}


# ------------------------------------------------------------------ CSV
_ALIASES = {
    "dmr_id": ("radio id", "radioid", "dmr id", "dmrid", "id", "dmr_id", "radio_id"),
    "callsign": ("callsign", "call sign", "call", "callsign/name"),
    "name": ("name", "contact name", "first name", "firstname", "fname"),
    "city": ("city", "town"),
    "state": ("state", "province", "state/province", "region", "state/prov"),
    "country": ("country",),
    "remark": ("remarks", "remark", "comment", "comments", "notes", "note"),
}


_FORMULA = "=+-@\t\r"


def _defuse(v):
    """A spreadsheet would run a cell that starts with = + - @ as a formula: prefix it with a quote on export."""
    return "'" + v if v and v[0] in _FORMULA else v


def _undefuse(v):
    return v[1:] if len(v) > 1 and v[0] == "'" and v[1] in _FORMULA else v


def _columns(header):
    idx = {}
    low = [h.strip().lower() for h in header]
    for key, names in _ALIASES.items():
        for n in names:
            if n in low:
                idx[key] = low.index(n)
                break
    return idx


def import_csv(contacts, text, replace=False):
    """Merge CSV rows (matched on DMR ID) into `contacts`. Returns (new list, report dict).
    Needs a DMR ID column and a name or callsign column; rows that are invalid are listed, never half-applied."""
    rows = list(csv.reader(io.StringIO(text.lstrip("\ufeff"))))
    if not rows:
        raise ContactError("the CSV is empty")
    idx = _columns(rows[0])
    if "dmr_id" not in idx or not ({"name", "callsign"} & idx.keys()):
        raise ContactError("the CSV needs a header row with a DMR/Radio ID column and a Name or Callsign column")
    out = [] if replace else [dict(c) for c in contacts]
    by_id = {c["dmr_id"]: c for c in out}
    added = updated = unchanged = 0
    rejects = []
    for ln, row in enumerate(rows[1:], 2):
        if not any(x.strip() for x in row):
            continue
        g = lambda k: _undefuse(row[idx[k]].strip()) if k in idx and idx[k] < len(row) else ""
        try:
            cs = g("callsign")
            nm = g("name")
            rec = {"dmr_id": g("dmr_id"), "callsign": cs, "city": g("city"), "state": g("state"),
                   "country": g("country"), "remark": g("remark")}
            rec["name"] = (f"{cs} {nm}".strip() if cs and nm else (cs or nm))[:15].strip()
            rec = _clean(rec)
        except ContactError as e:
            rejects.append((ln, str(e)))
            continue
        cur = by_id.get(rec["dmr_id"])
        if cur is None:
            out.append(rec)
            by_id[rec["dmr_id"]] = rec
            added += 1
        elif _same(cur, rec):
            unchanged += 1
        else:
            rec["flag"] = cur.get("flag", 0)
            cur.update(rec)
            updated += 1
    validate(out)
    return out, {"added": added, "updated": updated, "unchanged": unchanged, "rejected": rejects}


def export_csv(contacts):
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(["Radio ID", "Callsign", "Name", "City", "State", "Country", "Remarks"])
    for c in contacts:
        nm = c["name"]
        if c["callsign"] and nm.startswith(c["callsign"] + " "):      # import joins them as "CALL Name"
            nm = nm[len(c["callsign"]) + 1:]
        w.writerow([c["dmr_id"]] + [_defuse(v) for v in (c["callsign"], nm, c["city"], c["state"], c["country"], c["remark"])])
    return buf.getvalue()


# ------------------------------------------------------------------ radio
def write_changes(r, start, old, new, log=lambda *a: None):
    """Write the changed blocks of `new` (data blocks first, block 0 with the count last), each verified.
    Blocks that existed in `old` must still match the radio, otherwise nothing is written."""
    ch = changed_blocks(old, new)
    if not ch:
        return []
    for k in ch:
        if (k + 1) * PAGE <= len(old):
            if r.read(start + k * PAGE) != old[k * PAGE:(k + 1) * PAGE]:
                raise LinkError(f"contacts block {k} on the radio differs from the last read; read again")
    order = [k for k in ch if k != 0] + ([0] if 0 in ch else [])
    for n, k in enumerate(order, 1):
        blk = new[k * PAGE:(k + 1) * PAGE]
        r.write_page(start + k * PAGE, blk)
        if r.read(start + k * PAGE) != blk:
            raise LinkError(f"verify failed for contacts block {k}")
        log(f"  [{n}/{len(order)}] contacts block {k} written and verified")
    return order
