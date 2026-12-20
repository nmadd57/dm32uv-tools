import os, sys
import pytest
from dm32 import splash
from dm32.link import Radio, LinkError
from dm32.sim import SimSerial
from dm32.image import Image


def _radio(**kw):
    raw = open(os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img"), "rb").read()
    s = SimSerial(raw, **kw)
    r = Radio(serial_obj=s, settle=False)
    r.connect(); r.program()
    return r, s


def _picture(layout):
    rgb = bytearray()
    for y in range(splash.H):
        for x in range(splash.W):
            rgb += bytes((x * 255 // 239, y * 255 // 319, (x + y) * 255 // 558))
    return splash.pack(bytes(rgb), layout)


def test_pack_unpack_roundtrip_all_layouts():
    raw = bytes((i * 37 + 11) & 0xFF for i in range(2000))
    for lay in splash.LAYOUTS:
        assert splash.pack(splash.unpack(raw, lay), lay) == raw


def test_known_pixels():
    # pure red, green, blue as BGR565 little-endian: blue in the top 5 bits
    assert splash.pack(bytes([255, 0, 0]), ("bgr", "le")) == (0x001F).to_bytes(2, "little")
    assert splash.pack(bytes([0, 0, 255]), ("bgr", "le")) == (0xF800).to_bytes(2, "little")
    assert splash.pack(bytes([0, 255, 0]), ("bgr", "be")) == (0x07E0).to_bytes(2, "big")
    assert splash.pack(bytes([255, 0, 0]), ("rgb", "le")) == (0xF800).to_bytes(2, "little")
    assert splash.unpack((0xFFFF).to_bytes(2, "little")) == bytes([255, 255, 255])


@pytest.mark.parametrize("endian", ["le", "be"])
def test_byte_order_is_detected(endian):
    assert splash.detect_endian(_picture(("bgr", endian))) == (endian, True)


def test_flat_picture_is_not_confident():
    assert splash.detect_endian(bytes(splash.IMAGE_BYTES)) == ("le", False)


def test_read_write_roundtrip_leaves_the_tail_alone():
    r, s = _radio()
    tail = bytes(s.boot[splash.IMAGE_BYTES:])
    old = splash.read(r)
    assert old == bytes(s.boot[:splash.IMAGE_BYTES])
    new = _picture(("rgb", "le"))
    splash.write(r, new)
    assert bytes(s.boot[:splash.IMAGE_BYTES]) == new
    assert bytes(s.boot[splash.IMAGE_BYTES:]) == tail
    assert [w for w in s.writes if w[1] == "boot"][-1][0] == splash.REGION_START + 37 * 4096
    assert splash.read(r) == new


def test_write_failure_is_reported_and_verify_catches_corruption():
    r, s = _radio(fail_write_at=5)
    with pytest.raises(LinkError):
        splash.write(r, _picture(("bgr", "le")))
    r2, s2 = _radio()
    orig = s2.write
    # corrupt a block on its way into the radio's memory
    def evil(data):
        orig(data)
        if s2.writes and s2.writes[-1][1] == "boot" and s2.writes[-1][0] == splash.REGION_START + 3 * 4096:
            s2.boot[3 * 4096 + 10] ^= 0xFF
    s2.write = evil
    with pytest.raises(LinkError, match="verify failed"):
        splash.write(r2, _picture(("bgr", "le")))


def test_wrong_size_and_wrong_region_are_refused():
    r, s = _radio()
    with pytest.raises(ValueError):
        splash.write(r, b"\x00" * 100)
    s2 = SimSerial(open(os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img"), "rb").read())
    r2 = Radio(serial_obj=s2, settle=False); r2.connect(); r2.program()
    r2.vframes[0xE] = bytes.fromhex("00001600ff5f1700")
    with pytest.raises(LinkError, match="not touching"):
        splash.read(r2)


def test_png_is_valid():
    p = splash.png(splash.unpack(_picture(("bgr", "le"))))
    assert p[:8] == b"\x89PNG\r\n\x1a\n" and b"IEND" in p[-12:]


def test_region_is_asked_during_the_handshake_and_not_after_program():
    r, s = _radio()
    assert r.vframes[0xE] == bytes.fromhex("00001500ff5f1700")
    assert r.vframe(0xE) == b""          # after PROGRAM the radio answers V-frames with nothing, as the real one does


def test_default_layout_is_the_one_confirmed_on_a_real_radio():
    # red in the top 5 bits: a radio picture of blue text looked yellow when read the other way round
    assert splash.pack(bytes([255, 0, 0])) == (0xF800).to_bytes(2, "little")
    assert splash.unpack((0xF800).to_bytes(2, "little"))[:3] == bytes([255, 0, 0])
