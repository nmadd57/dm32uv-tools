"""Moving data to/from the radio: verified page writes, contacts region, backup bundles, restore planning."""
import hashlib, io, json, time, zipfile
import yaml
from .image import Image, PAGE, SENTINEL
from .link import LinkError
from .codeplug import Codeplug

CONTACT_PER_BLOCK = 44
CAL_BLOCK = 0x02


def write_pages(r, changes, log=lambda *a: None):
    """Write [(id, addr_or_SENTINEL, data)] one 4 KB page at a time, verifying each by read-back.
    Pages that do not exist yet are written to the sentinel address and located afterwards."""
    ids = r.id_map
    for i, (pid, addr, data) in enumerate(changes, 1):
        r.write_page(addr, data)
        if addr == SENTINEL:
            ids = r.scan_ids()
            addr = ids.get(pid)
            if addr is None:
                raise LinkError(f"block 0x{pid:02X} did not appear after write")
        if r.read(addr) != bytes(data):
            raise LinkError(f"verify failed for block 0x{pid:02X} at 0x{addr:06X}")
        log(f"  [{i}/{len(changes)}] block 0x{pid:02X} written and verified")


# ---------------------------------------------------------------- contacts region
def contacts_range(r):
    d = r.vframes.get(0x0F, b"")      # asked during the handshake: the radio doesn't answer V-frames after PROGRAM
    if len(d) != 8:
        raise LinkError("radio did not report a contacts region")
    start, end = int.from_bytes(d[:4], "little"), int.from_bytes(d[4:], "little")
    return start, end


def read_contacts(r, log=lambda *a: None):
    """Return (start_addr, bytes of the used 4 KB blocks)."""
    start, end = contacts_range(r)
    if start == 0 and end == 0:
        return start, b""
    count = int.from_bytes(r.read(start, 4), "little")
    if count == 0xFFFFFFFF:
        count = 0                                       # a blank region: no contacts yet
    if count > 150000:
        raise LinkError(f"implausible contact count {count}")
    blocks = max(1, -(-count // CONTACT_PER_BLOCK))
    out = bytearray()
    for k in range(blocks):
        out += r.read(start + k * PAGE)
        log(f"  contacts block {k + 1}/{blocks}")
    return start, bytes(out)


def write_contacts(r, start, data, log=lambda *a: None):
    for k in range(len(data) // PAGE):
        blk = data[k * PAGE:(k + 1) * PAGE]
        r.write_page(start + k * PAGE, blk)
        if r.read(start + k * PAGE) != blk:
            raise LinkError(f"verify failed for contacts block {k}")
        log(f"  contacts block {k + 1}/{len(data) // PAGE} written and verified")


# ---------------------------------------------------------------- bundle (.dm32bak = zip)
def make_bundle(img, contacts=None, contacts_start=None):
    meta = dict(img.meta)
    man = {"format": "dm32bak", "version": 1, "created": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
           "model": meta.get("model"), "firmware": meta.get("firmware"),
           "codeplug_version": meta.get("codeplug_version"),
           "config_sha256": img.sha256()}
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("config.img", bytes(img.raw))
        if img.new_pages:
            raise ValueError("cannot back up an image with unwritten new pages")
        if contacts is not None:
            z.writestr("contacts.bin", contacts)
            man["contacts"] = {"start": contacts_start, "bytes": len(contacts),
                               "sha256": hashlib.sha256(contacts).hexdigest()}
        try:
            z.writestr("codeplug.yaml", yaml.safe_dump(Codeplug(img).export(), sort_keys=False))
        except Exception:
            pass                                    # the YAML copy is a convenience only
        z.writestr("manifest.json", json.dumps(man, indent=1))
    return buf.getvalue()


def open_bundle(path_or_bytes):
    z = zipfile.ZipFile(io.BytesIO(path_or_bytes) if isinstance(path_or_bytes, bytes) else path_or_bytes)
    names = set(z.namelist())
    if "manifest.json" not in names or "config.img" not in names:
        raise ValueError("not a dm32 backup bundle")
    man = json.loads(z.read("manifest.json"))
    if man.get("format") != "dm32bak" or man.get("version") != 1:
        raise ValueError("unsupported backup bundle version")
    cfg = z.read("config.img")
    if hashlib.sha256(cfg).hexdigest() != man["config_sha256"]:
        raise ValueError("backup is corrupt (config checksum mismatch)")
    img = Image(cfg, {"model": man.get("model"), "firmware": man.get("firmware"),
                      "codeplug_version": man.get("codeplug_version")})
    contacts = None
    if "contacts" in man:
        contacts = z.read("contacts.bin")
        if hashlib.sha256(contacts).hexdigest() != man["contacts"]["sha256"]:
            raise ValueError("backup is corrupt (contacts checksum mismatch)")
    return man, img, contacts


# ---------------------------------------------------------------- restore planning
def plan_restore(backup, live, include_calibration=False):
    """Pages to write so that `live` ends up with `backup`'s content. Matched by logical block id (the
    radio may have moved pages since the backup). Returns (changes, skipped_notes)."""
    changes, notes = [], []
    for pid in sorted(backup.addr):
        data = bytes(backup.page(pid))
        if pid == CAL_BLOCK and not include_calibration:
            if live.has(pid) and bytes(live.page(pid)) != data:
                notes.append("calibration (block 0x02) differs but is never restored without --include-calibration")
            continue
        if live.has(pid):
            if bytes(live.page(pid)) != data:
                changes.append((pid, live.addr[pid], data))
        else:
            changes.append((pid, SENTINEL, data))
    for pid in sorted(set(live.addr) - set(backup.addr)):
        notes.append(f"block 0x{pid:02X} exists on the radio but not in the backup: left unchanged")
    return changes, notes
