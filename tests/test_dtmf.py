"""DTMF settings and encode entries: layout (confirmed against the vendor software's saved files), refusals, atomicity."""
import os
import subprocess
import sys

import pytest

from dm32.codeplug import DT_BLOCK, DT_KEYS, Codeplug, PlanError
from dm32.image import Image

HERE = os.path.dirname(__file__)
SYN = os.path.join(HERE, "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(SYN))


def page(c):
    return bytes(c.img.page(DT_BLOCK))


def hexb(s):
    return bytes.fromhex(s.replace(" ", ""))


# Every field set to a distinct value in the vendor software, and the bytes it wrote (unset bytes in the page stay 0xFF).
VENDOR = {"side_tone": True, "pre_carrier": 400, "first_digit": 250, "send_duration": 120, "send_interval": 130, "auto_reset": 16,
          "self_id": "123", "ptt_id_up": "4567", "ptt_id_down": "89", "stun_code": "0A", "kill_code": "B", "group_code": "C",
          "interval_sign": "C", "auto_answer": "alert_tone", "ptt_id_pause": 8, "dial_min_duration": 100,
          "encode": ["1", "ABCD"] + [""] * 13 + ["*#0"]}
# The same with every dropdown on its last option and 16-character codes.
MAXIMUM = {"side_tone": False, "pre_carrier": 5000, "first_digit": 1000, "send_duration": 2000, "send_interval": 2000, "auto_reset": 255,
           "self_id": "987", "ptt_id_up": "0123456789ABCD*#", "ptt_id_down": "0123456789ABCD*#", "stun_code": "0123456789ABCD*#",
           "kill_code": "0123456789ABCD*#", "group_code": "#", "interval_sign": "#", "auto_answer": "alert_tone_and_ack",
           "ptt_id_pause": 75, "dial_min_duration": 2500, "encode": ["0123456789ABCD*#"] + [""] * 15}
# ...and on its first option.
MINIMUM = {"side_tone": False, "pre_carrier": 300, "first_digit": 100, "send_duration": 80, "send_interval": 80, "auto_reset": 1,
           "self_id": "000", "ptt_id_up": "", "ptt_id_down": "", "stun_code": "", "kill_code": "", "group_code": "off",
           "interval_sign": "A", "auto_answer": "off", "ptt_id_pause": 0, "dial_min_duration": 25, "encode": ["1"] + [""] * 15}


def test_decodes_the_fictional_setup():
    d = cp().decode_dtmf()
    assert d["side_tone"] is True and d["pre_carrier"] == 350 and d["first_digit"] == 150 and d["send_duration"] == 100 and d["send_interval"] == 90
    assert d["auto_reset"] == 12 and d["self_id"] == "246" and d["ptt_id_up"] == "135*" and d["ptt_id_down"] == "79#"
    assert (d["stun_code"], d["kill_code"], d["group_code"], d["interval_sign"], d["auto_answer"]) == ("A1B2", "0D", "B", "#", "alert_tone")
    assert d["ptt_id_pause"] == 10 and d["dial_min_duration"] == 50
    assert d["encode"][:5] == ["1", "ABCD", "5551234", "", "*0#"] and d["encode"][15] == "0123456789ABCD*#"


def test_the_bytes_match_what_the_vendor_software_wrote():
    c = cp(); c.apply({"dtmf": VENDOR}); p = page(c)
    assert p[0x100:0x110] == hexb("11 03 04 05 10 ff 01 02 03 0c 0c 01 08 ff 03 ff")
    assert p[0x00:0x02] == hexb("01 ff") and p[0x10:0x14] == hexb("0a 0b 0c 0d") and p[0xF0:0xF3] == hexb("0e 0f 00")
    assert p[0x110:0x114] == hexb("04 05 06 07") and p[0x120:0x122] == hexb("08 09") and p[0x130:0x132] == hexb("00 0a") and p[0x140] == 0x0B
    assert p[0x114:0x120] == b"\xff" * 12 and p[0x122:0x130] == b"\xff" * 14


def test_the_extremes_match_the_vendor_software():
    c = cp(); c.apply({"dtmf": MAXIMUM}); p = page(c)
    assert p[0x100:0x110] == hexb("6d 12 c0 c0 ff fe 09 08 07 0f 0f 02 4b ff 63 ff")
    assert p[0x00:0x10] == bytes(range(16)) and p[0x110:0x120] == bytes(range(16)) and p[0x140:0x150] == bytes(range(16))
    c = cp(); c.apply({"dtmf": MINIMUM}); p = page(c)
    assert p[0x100:0x110] == hexb("0f 00 00 00 01 fe 00 00 00 ff 0a 00 00 ff 00 ff")


def test_a_code_ends_at_the_first_byte_above_0f():
    c = cp(); p = c.img.page(DT_BLOCK)
    p[0x60:0x70] = hexb("ff 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")     # how a radio marks an unused entry
    p[0x70:0x80] = hexb("01 02 ff 05 06 ff ff ff ff ff ff ff ff ff ff ff")
    d = c.decode_dtmf()
    assert d["encode"][6] == "" and d["encode"][7] == "12"


def test_a_no_op_round_trip_changes_nothing():
    c = cp(); c.apply({"dtmf": c.decode_dtmf()})
    assert c.img.diff(Image.load(SYN)) == []


def test_an_edit_touches_only_its_bytes_and_keeps_unknown_ones():
    c = cp(); p = c.img.page(DT_BLOCK)
    p[0x10D] = 0xAB; p[0x10F] = 0xCD; p[0x150] = 0xEF; p[0x105] |= 0x80       # unknown bytes, and a bit next to the side tone flag
    before = page(c)
    d = c.decode_dtmf(); d["side_tone"] = False; d["kill_code"] = "999"; d["encode"][3] = "*#"
    c.apply({"dtmf": d})
    after = page(c)
    changed = [i for i in range(len(after)) if after[i] != before[i]]
    assert set(changed) <= {0x105, 0x140, 0x141, 0x142, 0x143, 0x30, 0x31, 0x32} and 0x105 in changed
    assert after[0x105] & 0xFE == before[0x105] & 0xFE and after[0x10D] == 0xAB and after[0x10F] == 0xCD and after[0x150] == 0xEF


def test_values_the_vendor_software_cannot_produce_survive_untouched():
    c = cp(); p = c.img.page(DT_BLOCK); p[0x100] = 0x00; p[0x109] = 0x33; p[0x10C] = 0x03
    d = c.decode_dtmf()
    assert (d["pre_carrier"], d["group_code"], d["ptt_id_pause"]) == ("raw:0", "raw:51", "raw:3")
    before = page(c); d["auto_reset"] = 30
    c.apply({"dtmf": d})
    assert page(c)[0x100] == 0 and page(c)[0x109] == 0x33 and page(c)[0x10C] == 3 and page(c)[0x104] == 30 and before != page(c)


BAD = [("side_tone", 1), ("side_tone", "on"),
       ("pre_carrier", 250), ("pre_carrier", 5050), ("pre_carrier", 310), ("pre_carrier", True), ("pre_carrier", "300"), ("pre_carrier", 400.5),
       ("first_digit", 50), ("first_digit", 1050), ("first_digit", 125), ("send_duration", 70), ("send_duration", 2010), ("send_duration", 85),
       ("send_interval", 70), ("send_interval", 2010), ("send_interval", 85), ("auto_reset", 0), ("auto_reset", 256), ("auto_reset", -1), ("auto_reset", False),
       ("self_id", ""), ("self_id", "12"), ("self_id", "1234"), ("self_id", "12A"), ("self_id", 123), ("self_id", "١٢٣"),
       ("ptt_id_up", "01234567890123456"), ("ptt_id_up", "12E"), ("ptt_id_up", "a"), ("ptt_id_up", 5), ("ptt_id_down", "x"), ("stun_code", "1 2"), ("kill_code", None),
       ("group_code", "E"), ("group_code", "a"), ("group_code", None), ("group_code", 1), ("interval_sign", "off"), ("interval_sign", "E"), ("interval_sign", None),
       ("auto_answer", "ack"), ("auto_answer", 1), ("auto_answer", "Alert Tone"), ("ptt_id_pause", 1), ("ptt_id_pause", 4), ("ptt_id_pause", 76), ("ptt_id_pause", True),
       ("dial_min_duration", 0), ("dial_min_duration", 30), ("dial_min_duration", 2525), ("encode", [""] * 15), ("encode", [""] * 17), ("encode", "x"),
       ("encode", ["Z"] + [""] * 15), ("encode", ["0123456789ABCD*#0"] + [""] * 15), ("encode", [5] + [""] * 15)]


@pytest.mark.parametrize("key,value", BAD)
def test_bad_values_are_refused_and_change_nothing(key, value):
    c = cp(); before = page(c); d = c.decode_dtmf(); d[key] = value
    with pytest.raises(PlanError):
        c.apply({"dtmf": d})
    assert page(c) == before


def test_unknown_fields_and_late_errors_leave_the_image_alone():
    c = cp(); before = page(c)
    with pytest.raises(PlanError):
        c.apply({"dtmf": {"auto_reset": 20, "bogus": 1}})
    d = c.decode_dtmf(); d["auto_reset"] = 20; d["kill_code"] = "Q"
    with pytest.raises(PlanError):
        c.apply({"dtmf": d})
    assert page(c) == before


def test_a_missing_block_is_handled():
    c = cp()
    if c.img.has(DT_BLOCK):
        c.img.addr.pop(DT_BLOCK, None) if hasattr(c.img, "addr") else None
    if not c.img.has(DT_BLOCK):
        assert c.decode_dtmf() == {}
        with pytest.raises(PlanError):
            c.apply({"dtmf": {"auto_reset": 20}})


def test_keys_are_the_documented_set():
    assert set(cp().decode_dtmf()) == set(DT_KEYS)


def test_the_block_is_writable_and_protected_blocks_are_not():
    from dm32.cli import PROTECTED, WRITABLE
    assert DT_BLOCK in WRITABLE and 0x02 in PROTECTED


def test_the_cli_shows_and_edits(tmp_path):
    out = tmp_path / "d.img"
    env = dict(os.environ, PYTHONPATH=os.path.join(HERE, ".."))
    run = lambda *args: subprocess.run([sys.executable, "-m", "dm32", *args], capture_output=True, text=True, env=env)
    r = run("dtmf", "set", SYN, "--pre-carrier", "400", "--self-id", "135", "--group", "off", "--code", "4=9*9", "--code", "1=", "-o", str(out))
    assert r.returncode == 0, r.stderr
    d = Codeplug(Image.load(str(out))).decode_dtmf()
    assert (d["pre_carrier"], d["self_id"], d["group_code"], d["encode"][3], d["encode"][0]) == (400, "135", "off", "9*9", "")
    assert "pre-carrier 400 ms" in run("dtmf", "show", str(out)).stdout
    assert run("dtmf", "set", SYN, "--pre-carrier", "310").returncode != 0
    assert run("dtmf", "set", SYN).returncode != 0
    assert run("dtmf", "set", SYN, "--code", "17=1").returncode != 0
