"""The start-up picture: 240 x 320 pixels, raw 16-bit colour, no header, at 0x150000 (V-frame 0x0E).

Reading is plain memory reads. Writing replaces the 153,600 picture bytes only (37 full 4 KB blocks and a final
2 KB one); the last 2 KB of the region is never touched. The picture's pixel layout is only partly confirmed, so the
byte order is detected from the picture that is already on the radio and the colour order can be flipped by the user.
"""
import struct
import zlib

from .link import LinkError

W, H = 240, 320
IMAGE_BYTES = W * H * 2                 # 153,600
REGION_START = 0x150000
REGION_END = 0x175FFF
BLOCK = 4096
TAIL = IMAGE_BYTES - (IMAGE_BYTES // BLOCK) * BLOCK     # 2048
LAYOUTS = [(o, e) for o in ("bgr", "rgb") for e in ("le", "be")]


def _words(raw, endian):
    fmt = "<%dH" if endian == "le" else ">%dH"
    return struct.unpack(fmt % (len(raw) // 2), raw)


def unpack(raw, layout=("rgb", "le")):
    """Raw bytes -> RGB bytes (3 per pixel). `layout` = (colour order of the 565 value from its top bits, byte order)."""
    order, endian = layout
    out = bytearray()
    for v in _words(raw, endian):
        hi, g, lo = v >> 11, (v >> 5) & 0x3F, v & 0x1F
        r5, b5 = (lo, hi) if order == "bgr" else (hi, lo)
        out += bytes(((r5 << 3) | (r5 >> 2), (g << 2) | (g >> 4), (b5 << 3) | (b5 >> 2)))
    return bytes(out)


def pack(rgb, layout=("rgb", "le")):
    order, endian = layout
    out = bytearray()
    for i in range(0, len(rgb), 3):
        r5, g, b5 = rgb[i] >> 3, rgb[i + 1] >> 2, rgb[i + 2] >> 3
        hi, lo = (b5, r5) if order == "bgr" else (r5, b5)
        v = (hi << 11) | (g << 5) | lo
        out += v.to_bytes(2, "little" if endian == "le" else "big")
    return bytes(out)


def _roughness(raw, endian):
    """Mean absolute difference between neighbouring pixels along rows (lower = more like a real picture)."""
    px = unpack(raw, ("bgr", endian))
    tot = n = 0
    for y in range(0, H, 2):
        base = y * W * 3
        for x in range(0, W - 1, 1):
            o = base + x * 3
            tot += abs(px[o] - px[o + 3]) + abs(px[o + 1] - px[o + 4]) + abs(px[o + 2] - px[o + 5])
            n += 3
    return tot / max(1, n)


def detect_endian(raw):
    """('le'|'be', confident). A flat or blank picture can't tell, and then little-endian is assumed."""
    if len(raw) != IMAGE_BYTES:
        raise ValueError("not a start-up picture")
    le, be = _roughness(raw, "le"), _roughness(raw, "be")
    if min(le, be) == 0 and max(le, be) == 0:
        return "le", False
    if abs(le - be) < 0.15 * max(le, be) or max(le, be) < 1.0:
        return "le", False
    return ("le" if le < be else "be"), True


def png(rgb, w=W, h=H):
    """A minimal PNG encoder (no imaging library needed)."""
    raw = b"".join(b"\x00" + rgb[y * w * 3:(y + 1) * w * 3] for y in range(h))
    def chunk(t, d): c = struct.pack(">I", len(d)) + t + d; return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")


def check_region(r):
    d = r.vframes.get(0x0E, b"")          # asked during the handshake: after PROGRAM the radio answers V-frames with nothing
    if len(d) != 8 or int.from_bytes(d[:4], "little") != REGION_START or int.from_bytes(d[4:], "little") != REGION_END:
        raise LinkError("this radio doesn't report the start-up picture region where expected; not touching it")


def read(r, progress=None, log=lambda *a: None):
    check_region(r)
    out = bytearray()
    for k in range(IMAGE_BYTES // BLOCK):
        out += r.read(REGION_START + k * BLOCK, BLOCK)
        if progress: progress(k + 1, IMAGE_BYTES // BLOCK + 1)
    out += r.read(REGION_START + (IMAGE_BYTES // BLOCK) * BLOCK, TAIL)
    if progress: progress(IMAGE_BYTES // BLOCK + 1, IMAGE_BYTES // BLOCK + 1)
    if len(out) != IMAGE_BYTES:
        raise LinkError("incomplete read of the start-up picture")
    return bytes(out)


def write(r, data, progress=None, log=lambda *a: None):
    """Write the picture and verify it by reading it back. The caller is responsible for having saved the old one."""
    if len(data) != IMAGE_BYTES:
        raise ValueError(f"a start-up picture is exactly {IMAGE_BYTES} bytes")
    check_region(r)
    steps = IMAGE_BYTES // BLOCK
    for k in range(steps):
        r.write_block(REGION_START + k * BLOCK, data[k * BLOCK:(k + 1) * BLOCK])
        if progress: progress(k + 1, steps + 1)
    r.write_block(REGION_START + steps * BLOCK, data[steps * BLOCK:])
    if progress: progress(steps + 1, steps + 1)
    back = read(r)
    if back != bytes(data):
        bad = next(i for i in range(IMAGE_BYTES) if back[i] != data[i])
        raise LinkError(f"verify failed: the picture read back differs (first difference at byte {bad}). "
                        "Restore the backup of the old picture.")
