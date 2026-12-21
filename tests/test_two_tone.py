"""Two Tone settings, decode table and encode entries: layout (confirmed against the vendor software's saved files),
refusals, atomicity."""
import os
import subprocess
import sys

import pytest

from dm32.codeplug import TT_BLOCK, TT_KEYS, Codeplug, PlanError
from dm32.image import Image

HERE = os.path.dirname(__file__)
SYN = os.path.join(HERE, "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(SYN))


def page(c):
    return bytes(c.img.page(TT_BLOCK))


def hexb(s):
    return bytes.fromhex(s.replace(" ", ""))


def blank():
    """A Two Tone block as the vendor software creates it: the fictional image reset to the default setup."""
    c = cp()
    p = c.img.page(TT_BLOCK)
    p[:0xFFF] = bytes(0xFFF)
    p[1] = 1
    p[0x30:0x37] = hexb("05050505 000000")
    p[0x37:0x3F] = hexb("910c 4124 ca17 d64f")
    p[0x3F:0x41] = hexb("0101")
    for r in range(4):
        p[0x41 + r * 4:0x45 + r * 4] = hexb("ff000000")
    p[0x220:0x240] = "Encode 1".encode("utf-16-le").ljust(32, b"\x00")
    p[0x242:0x246] = hexb("8813 1027")
    return c


# Every control set to a distinct value in the vendor software, and the header bytes it wrote.
VENDOR = {"pre_carrier": 700, "first_tone": 800, "second_tone": 900, "long_tone": 1000, "interval": 600, "polite_wait": 700,
          "freq_a": 400.5, "freq_b": 1000.0, "freq_c": 700.5, "freq_d": 1500.0, "idle_ack": False, "side_tone": True, "auto_reset": 3,
          "decode": [{"format": "A-B", "call_type": "select_call", "reply": "yes"}, {"format": "B-C", "call_type": "call_alert", "reply": "yes"},
                     {"format": "C-A", "call_type": "voice_call_alert", "reply": "no"}, {"format": "A-C", "call_type": "select_call", "reply": "yes"}],
          "encode": [{"name": "ToneOnekeyReturn", "type": "dual", "first": 600.1, "second": 1200.0},
                     {"name": "Beta", "type": "single", "first": 888.8, "second": 1000.0}]}
VENDOR_HEADER = hexb("07 08 09 0a 06 00 07 a5 0f 10 27 5d 1b 98 3a 02 03")
VENDOR_DECODE = hexb("01 03 01 00 12 01 01 00 20 02 00 00 02 03 01 00")
# entry bytes: 32-byte UTF-16LE name, type and unused byte, first and second frequency, two unused bytes
VENDOR_ENTRIES = ("ToneOnekeyReturn".encode("utf-16-le") + hexb("0000 7117 e02e 0000")
                  + "Beta".encode("utf-16-le").ljust(32, b"\x00") + hexb("0100 b822 1027 0000"))
MAXIMUM = {"pre_carrier": 5000, "first_tone": 4000, "second_tone": 4000, "long_tone": 10000, "interval": 2000, "polite_wait": 5000,
           "freq_a": 3106.8, "freq_b": 3106.8, "freq_c": 3106.8, "freq_d": 3106.8, "idle_ack": True, "side_tone": False, "auto_reset": 255}
MINIMUM = {"pre_carrier": 0, "first_tone": 500, "second_tone": 500, "long_tone": 500, "interval": 0, "polite_wait": 0,
           "freq_a": 288.5, "freq_b": 288.5, "freq_c": 288.5, "freq_d": 288.5, "idle_ack": True, "side_tone": False, "auto_reset": 1}


def test_decodes_the_fictional_setup():
    x = cp().decode_two_tone()
    assert x["pre_carrier"] == 700 and x["freq_a"] == 400.5 and x["side_tone"] is True and x["idle_ack"] is False
    assert x["decode"][1] == {"format": "B-C", "call_type": "call_alert", "reply": "yes"}
    assert [e["name"] for e in x["encode"]] == ["Alpha", "Beta", "Gamma"]
    assert x["encode"][1]["type"] == "single" and x["encode"][1]["first"] == 888.8


def test_the_default_block_decodes_like_the_vendor_default():
    x = blank().decode_two_tone()
    assert (x["pre_carrier"], x["first_tone"], x["interval"], x["freq_a"], x["freq_d"], x["auto_reset"]) == (500, 500, 0, 321.7, 2043.8, 1)
    assert x["idle_ack"] is True and x["side_tone"] is False
    assert x["decode"][0] == {"format": "none", "call_type": "none", "reply": "no"}
    assert x["encode"] == [{"name": "Encode 1", "type": "dual", "first": 500.0, "second": 1000.0}]


def test_the_bytes_match_what_the_vendor_software_wrote():
    c = blank()
    c.apply_two_tone(VENDOR)
    p = page(c)
    assert p[0x30:0x41] == VENDOR_HEADER
    assert p[0x41:0x51] == VENDOR_DECODE
    assert p[0x220:0x220 + 80] == VENDOR_ENTRIES
    assert p[1] == 2
    assert c.decode_two_tone() == VENDOR


def test_the_extremes_match_the_vendor_software():
    c = blank()
    c.apply_two_tone(MAXIMUM)
    assert page(c)[0x30:0x41] == hexb("32 28 28 64 14 00 32 5c 79 5c 79 5c 79 5c 79 01 ff")
    c = blank()
    c.apply_two_tone(MINIMUM)
    assert page(c)[0x30:0x41] == hexb("00 05 05 05 00 00 00 45 0b 45 0b 45 0b 45 0b 01 01")


def test_the_last_vendor_decode_option_is_long_d():
    c = blank()
    c.apply_two_tone({"decode": [{"format": "long_d", "call_type": "select_call", "reply": "yes"}] * 4})
    assert page(c)[0x41:0x51] == hexb("3f 03 01 00") * 4


def test_all_twelve_letter_pairs_round_trip():
    c = blank()
    pairs = [a + "-" + b for a in "ABCD" for b in "ABCD" if a != b]
    for i in range(0, 12, 4):
        c.apply_two_tone({"decode": [{"format": f, "call_type": "none", "reply": "no"} for f in pairs[i:i + 4]]})
        assert [r["format"] for r in c.decode_two_tone()["decode"]] == pairs[i:i + 4]


def test_a_no_op_round_trip_changes_nothing():
    c = cp()
    before = page(c)
    c.apply_two_tone(c.decode_two_tone())
    assert page(c) == before


def test_an_edit_touches_only_its_bytes():
    c = cp()
    before = page(c)
    c.apply_two_tone({"interval": 800, "encode": c.decode_two_tone()["encode"][:2] + [{"name": "Gamma", "type": "single", "first": 321.7, "second": 928.1}]})
    after = page(c)
    changed = [i for i in range(len(before)) if before[i] != after[i]]
    assert changed == [0x34] + [0x220 + 2 * 40 + 32]


def test_adding_and_removing_entries_moves_the_count_and_blanks_the_slot():
    c = blank()
    x = c.decode_two_tone()
    x["encode"].append({"name": "Second", "type": "single", "first": 400.0, "second": 500.0})
    c.apply_two_tone({"encode": x["encode"]})
    assert page(c)[1] == 2 and c.decode_two_tone()["encode"][1]["name"] == "Second"
    pad = page(c)[0x220 + 31 * 40:0x220 + 32 * 40]
    c.apply_two_tone({"encode": x["encode"][:1]})
    assert page(c)[1] == 1 and page(c)[0x220 + 40:0x220 + 80] == pad
    assert len(c.decode_two_tone()["encode"]) == 1


def test_a_full_list_can_be_shrunk():
    c = blank()
    full = [{"name": f"E{i}", "type": "dual", "first": 500.0, "second": 1000.0} for i in range(32)]
    c.apply_two_tone({"encode": full})
    assert page(c)[1] == 32
    c.apply_two_tone({"encode": full[:3]})
    assert page(c)[1] == 3 and page(c)[0x220 + 3 * 40:0x220 + 32 * 40] == bytes(29 * 40)


def test_values_the_vendor_software_cannot_produce_survive_untouched():
    c = cp()
    p = c.img.page(TT_BLOCK)
    p[0x30] = 0x99
    p[0x37:0x39] = b"\x01\x00"
    p[0x43] = 0x07
    p[0x41] = 0x77
    p[0x220 + 32] = 0x05
    x = c.decode_two_tone()
    assert x["pre_carrier"] == "raw:153" and x["freq_a"] == "raw:1" and x["decode"][0]["reply"] == "raw:7"
    assert x["decode"][0]["format"] == "raw:119" and x["encode"][0]["type"] == "raw:5"
    before = page(c)
    c.apply_two_tone({**x, "interval": 700})
    after = page(c)
    assert [i for i in range(len(before)) if before[i] != after[i]] == [0x34]


def test_a_radio_that_pads_with_ff_reads_as_the_vendor_values():
    c = blank()
    p = c.img.page(TT_BLOCK)
    p[0x43] = 0xFF
    p[0x220 + 32:0x220 + 34] = b"\xfe\xff"
    x = c.decode_two_tone()
    assert x["decode"][0]["reply"] == "no" and x["encode"][0]["type"] == "dual"
    before = page(c)
    c.apply_two_tone(x)
    assert page(c) == before


@pytest.mark.parametrize("key,value", [
    ("pre_carrier", 750), ("pre_carrier", 5100), ("pre_carrier", -100), ("pre_carrier", True), ("pre_carrier", 800.5), ("first_tone", 400),
    ("long_tone", 10100), ("interval", 2100), ("polite_wait", 5100), ("freq_a", 288.4), ("freq_a", 3106.9), ("freq_b", 400.55), ("freq_c", "400"),
    ("freq_d", True), ("idle_ack", 1), ("side_tone", "on"), ("auto_reset", 0), ("auto_reset", 256), ("auto_reset", 1.5),
    ("decode", []), ("decode", [{}] * 4), ("decode", [{"format": "A-A", "call_type": "none", "reply": "no"}] * 4),
    ("decode", [{"format": "A-B", "call_type": "ring", "reply": "no"}] * 4), ("decode", [{"format": "A-B", "call_type": "none", "reply": "maybe"}] * 4),
    ("decode", [{"format": "long_a", "call_type": "none", "reply": "no"}] * 4), ("decode", [{"format": "A-B", "call_type": "none", "reply": "no", "x": 1}] * 4),
    ("encode", []), ("encode", "x"), ("encode", [{"name": "A", "type": "dual", "first": 500.0, "second": 1000.0}] * 33),
    ("encode", [{"name": "", "type": "dual", "first": 500.0, "second": 1000.0}]), ("encode", [{"name": "A" * 17, "type": "dual", "first": 500.0, "second": 1000.0}]),
    ("encode", [{"name": "é", "type": "dual", "first": 500.0, "second": 1000.0}]), ("encode", [{"name": "A", "type": "triple", "first": 500.0, "second": 1000.0}]),
    ("encode", [{"name": "A", "type": "dual", "first": 100.0, "second": 1000.0}]), ("encode", [{"name": "A", "type": "dual", "first": 500.0}]),
])
def test_bad_values_are_refused_and_change_nothing(key, value):
    c = cp()
    before = page(c)
    with pytest.raises(PlanError):
        c.apply_two_tone({key: value})
    assert page(c) == before


def test_unknown_fields_and_late_errors_leave_the_image_alone():
    c = cp()
    before = page(c)
    with pytest.raises(PlanError):
        c.apply_two_tone({"interval": 800, "bogus": 1})
    with pytest.raises(PlanError):
        c.apply_two_tone({"interval": 800, "auto_reset": 0})
    assert page(c) == before


def test_a_missing_block_is_handled():
    c = cp()
    img = c.img
    raw = bytearray(img.raw)
    for slot in range(len(raw) // 0x1000):
        if raw[slot * 0x1000 + 0xFFF] == TT_BLOCK:
            raw[slot * 0x1000 + 0xFFF] = 0x7E
    c2 = Codeplug(Image(bytes(raw)))
    assert c2.decode_two_tone() == {}
    c2.apply_two_tone({})
    with pytest.raises(PlanError):
        c2.apply_two_tone({"interval": 800})


def test_keys_are_the_documented_set():
    assert set(cp().decode_two_tone()) == set(TT_KEYS)


def test_the_block_is_writable_and_protected_blocks_are_not():
    from dm32.cli import PROTECTED, WRITABLE
    assert TT_BLOCK in WRITABLE and 0x02 in PROTECTED


def test_the_cli_shows_and_edits(tmp_path):
    out = tmp_path / "t.img"
    env = dict(os.environ, PYTHONPATH=os.path.join(HERE, ".."))
    run = lambda *args: subprocess.run([sys.executable, "-m", "dm32", *args], capture_output=True, text=True, env=env)
    r = run("two-tone", "set", SYN, "--interval", "800", "--freq-a", "500.5", "--idle-ack", "on", "--decode", "4=D-A,call_alert,yes",
            "--encode", "2=Beta2,dual,450.5,950.5", "--encode", "4=Delta,single,444.4,500", "--encode-rm", "1", "-o", str(out))
    assert r.returncode == 0, r.stderr
    d = Codeplug(Image.load(str(out))).decode_two_tone()
    assert (d["interval"], d["freq_a"], d["idle_ack"], d["decode"][3]) == (800, 500.5, True, {"format": "D-A", "call_type": "call_alert", "reply": "yes"})
    assert [e["name"] for e in d["encode"]] == ["Beta2", "Gamma", "Delta"]
    assert "interval 800 ms" in run("two-tone", "show", str(out)).stdout
    assert run("two-tone", "set", SYN, "--interval", "850").returncode != 0
    assert run("two-tone", "set", SYN, "--encode", "9=X,dual,500,600").returncode != 0
    assert run("two-tone", "set", SYN).returncode != 0
