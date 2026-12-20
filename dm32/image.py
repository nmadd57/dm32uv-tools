"""The radio's config region as 4 KB pages keyed by logical block ID."""
import hashlib, json, os

PAGE = 0x1000
BASE = 0x001000
NPAGES = 200
SIZE = PAGE * NPAGES
SENTINEL = 0xFFF001

class ImageError(Exception):
    pass

class Image:
    """Raw copy of 0x001000-0x0C8FFF plus any pages newly created by edits.

    Pages are addressed by *logical block id* (the byte at +0xFFF). Physical
    addresses are assigned by the radio and must never be assumed.
    """
    def __init__(self, raw, meta=None):
        if len(raw) != SIZE:
            raise ImageError(f"image must be {SIZE} bytes, got {len(raw)}")
        self.raw = bytearray(raw)
        self.orig = bytes(raw)
        self.meta = meta or {}
        self.new_pages = {}               # id -> bytearray (no physical page yet)
        self.addr = {}
        for i in range(NPAGES):
            pid = self.raw[i * PAGE + 0xFFF]
            if pid in (0x00, 0xFF):
                continue
            if pid in self.addr:
                raise ImageError(f"duplicate logical block id 0x{pid:02X}")
            self.addr[pid] = BASE + i * PAGE

    # -- io
    @classmethod
    def load(cls, path):
        meta = {}
        side = os.path.join(os.path.dirname(path) or ".", "manifest.json")
        if os.path.exists(side):
            meta = json.load(open(side))
            vf = meta.get("vframes", {})
            if "firmware" not in meta and "01" in vf:
                meta["firmware"] = bytes.fromhex(vf["01"]).rstrip(b"\0").decode("ascii", "replace")
        with open(path, "rb") as f:
            img = cls(f.read(), meta)
        side = path + ".newpages"
        if os.path.exists(side):
            for k, v in json.load(open(side)).items():
                img.new_pages[int(k)] = bytearray.fromhex(v)
        return img

    def save(self, path):
        with open(path, "wb") as f:
            f.write(self.raw)
        side = path + ".newpages"
        if self.new_pages:
            json.dump({str(k): bytes(v).hex() for k, v in self.new_pages.items()}, open(side, "w"))
        elif os.path.exists(side):
            os.remove(side)

    def sha256(self):
        return hashlib.sha256(self.raw).hexdigest()

    # -- pages
    def has(self, pid):
        return pid in self.addr or pid in self.new_pages

    def page(self, pid, create=False):
        """Mutable view of a page (bytearray-like). `create` makes a blank 0xFF page."""
        if pid in self.addr:
            a = self.addr[pid] - BASE
            return memoryview(self.raw)[a:a + PAGE]
        if pid in self.new_pages:
            return memoryview(self.new_pages[pid])
        if not create:
            raise ImageError(f"block 0x{pid:02X} is not present in this image")
        p = bytearray(b"\xff" * PAGE)
        p[0xFFF] = pid
        self.new_pages[pid] = p
        return memoryview(p)

    def changed_pages(self):
        """[(id, physical_addr_or_SENTINEL, bytes)] for every page that differs from load time."""
        out = []
        for pid, a in sorted(self.addr.items()):
            o = a - BASE
            if self.raw[o:o + PAGE] != self.orig[o:o + PAGE]:
                out.append((pid, a, bytes(self.raw[o:o + PAGE])))
        for pid, p in sorted(self.new_pages.items()):
            out.append((pid, SENTINEL, bytes(p)))
        return sorted(out)

    def original_page(self, pid):
        a = self.addr[pid] - BASE
        return self.orig[a:a + PAGE]

    def diff(self, base):
        """Pages that differ from `base` -> [(id, addr_or_SENTINEL, new_bytes)]."""
        out = []
        for pid in sorted(set(self.addr) | set(self.new_pages)):
            new = bytes(self.page(pid))
            if pid in base.addr:
                if pid not in self.addr or self.addr[pid] != base.addr[pid]:
                    raise ImageError(f"block 0x{pid:02X} moved between images; refusing")
                if bytes(base.page(pid)) == new:
                    continue
                out.append((pid, base.addr[pid], new))
            elif pid in base.new_pages:
                if bytes(base.page(pid)) != new:
                    out.append((pid, SENTINEL, new))
            else:
                out.append((pid, SENTINEL, new))
        return out
