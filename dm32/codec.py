"""Low-level value codecs (frequency BCD, CTCSS/DCS, strings, bit fields)."""
from decimal import Decimal, ROUND_HALF_UP

class CodecError(ValueError):
    pass

# ---- frequency -------------------------------------------------------------
NO_TX = b"\xff\xff\xff\xff"

def decode_freq(b):
    """4 bytes BCD little-endian, 10 Hz resolution -> float MHz (None for FF FF FF FF)."""
    b = bytes(b)
    if b == NO_TX:
        return None
    digits = "".join(f"{x:02x}" for x in reversed(b))
    if not digits.isdigit():
        raise CodecError(f"invalid BCD frequency {b.hex()}")
    return float(Decimal(int(digits)) / 100000)

def encode_freq(mhz):
    if mhz is None:
        return NO_TX
    n = int((Decimal(str(mhz)) * 100000).to_integral_value(ROUND_HALF_UP))
    if not 0 <= n <= 99999999:
        raise CodecError(f"frequency out of range: {mhz}")
    return bytes(reversed(bytes.fromhex(f"{n:08d}")))

# ---- CTCSS / DCS -----------------------------------------------------------
def decode_tone(b):
    """2 bytes -> None | '127.3' (CTCSS) | 'D023N' / 'D023I' (DCS) | 'raw:XXXX'."""
    lo, hi = b[0], b[1]
    if (lo, hi) in ((0xFF, 0xFF), (0, 0)):
        return None
    if hi >= 0x80:
        h, t, o = hi & 0x0F, lo >> 4, lo & 0x0F
        if hi & 0x30 or max(h, t, o) > 7:
            return f"raw:{lo:02x}{hi:02x}"
        return f"D{h}{t}{o}{'I' if hi >= 0xC0 else 'N'}"
    s = f"{hi:02x}{lo:02x}"
    if not s.isdigit():
        return f"raw:{lo:02x}{hi:02x}"
    return f"{int(s) / 10:.1f}"

def encode_tone(v):
    if v is None or v == "" or str(v).lower() in ("none", "off"):
        return b"\xff\xff"
    v = str(v)
    if v.startswith("raw:"):
        r = bytes.fromhex(v[4:])
        if len(r) != 2:
            raise CodecError(f"bad raw tone {v}")
        return r
    if v[0] in "Dd":
        code, pol = v[1:-1], v[-1].upper()
        if len(code) != 3 or not code.isdigit() or any(c > "7" for c in code) or pol not in "NI":
            raise CodecError(f"bad DCS code {v!r} (use e.g. D023N or D023I)")
        hi = (0xC0 if pol == "I" else 0x80) | int(code[0])
        return bytes([(int(code[1]) << 4) | int(code[2]), hi])
    try:
        n = int((Decimal(v) * 10).to_integral_value(ROUND_HALF_UP))
    except Exception:
        raise CodecError(f"bad tone {v!r}")
    if not 0 < n <= 2999:
        raise CodecError(f"CTCSS tone out of range: {v}")
    w = bytes.fromhex(f"{n:04d}")
    return bytes([w[1], w[0]])

# ---- strings ---------------------------------------------------------------
def decode_str(b):
    b = bytes(b)
    i = b.find(b"\x00")
    if i >= 0:
        b = b[:i]
    return b.replace(b"\xff", b"").decode("ascii", "replace").strip()

def check_ascii(s, size, what="name"):
    if not all(0x20 <= ord(c) <= 0x7E for c in s):
        raise CodecError(f"{what} {s!r}: only printable ASCII is allowed")
    if len(s) > size:
        raise CodecError(f"{what} {s!r} is {len(s)} chars, max {size}")

def encode_str(s, size, pad=0x00, terminate=True):
    """Fixed-size field. `size` is the full field width."""
    s = "" if s is None else str(s)
    maxlen = size - 1 if terminate else size
    check_ascii(s, maxlen, "text")
    raw = s.encode("ascii")
    return raw + (b"\x00" if len(raw) < size else b"") + bytes([pad]) * (size - len(raw) - (1 if len(raw) < size else 0))

# ---- bit fields ------------------------------------------------------------
def shift_of(mask):
    return (mask & -mask).bit_length() - 1

def get_bits(buf, off, mask):
    return (buf[off] & mask) >> shift_of(mask)

def set_bits(buf, off, mask, val):
    sh = shift_of(mask)
    if val < 0 or val > (mask >> sh):
        raise CodecError(f"value {val} does not fit in mask 0x{mask:02X}")
    buf[off] = (buf[off] & ~mask & 0xFF) | ((val << sh) & mask)
