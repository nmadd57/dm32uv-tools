"""Five Tone settings, message codes, PTT IDs and special calls: layout (confirmed against the vendor software's saved files),
refusals, atomicity."""
import os
import subprocess
import sys

import pytest

from dm32.codeplug import FT_KEYS, TT_BLOCK, Codeplug, PlanError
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
    """The Five Tone region as the vendor software creates it (the fictional image reset to the default setup)."""
    c = cp()
    p = c.img.page(TT_BLOCK)
    p[0x730:0xE20] = bytes(0xE20 - 0x730)
    p[0x730:0x740] = hexb("01020304 05 00 00 000000 0f 0a 01 00 01 00")
    for i in range(8):
        p[0x750 + i * 16:0x760 + i * 16] = bytes([i % 7, 0, i + 1]) + b"\xff" * 11 + b"\x00\x00"
    for a in (0x7D0, 0x7F0):
        p[a:a + 16] = b"\xff" * 16
        p[a + 0x10:a + 0x12] = bytes([0, 7])
    for i in range(32):
        p[0x820 + i * 0x30:0x850 + i * 0x30] = hexb("ff 01ffffffff 00 00 03") + bytes(7) + b"\x01" + b"\xff" * 15 + b"1" + bytes(15)
    return c


def defaults(c):
    x = c.decode_five_tone()
    return x


# Every control set to a distinct value in the vendor software, and the bytes it wrote (header byte 0x73e shares side tone and first delay)
VENDOR = {"self_id": "54321", "decode_standard": "zvei2", "decode_response": "alert_tone_and_ack", "pre_carrier": 450, "auto_reset": 14,
          "delay_after_send": 60, "ptt_id_pause": 10}
VENDOR_HEADER = hexb("05 04 03 02 01 01 02 00 00 00 12 0e 06 0a")
VENDOR_MESSAGES = {0: ("squelch", "none", "1AB12", hexb("00 00 01 0a 0b 01 02 ff ff ff ff ff ff ff 00 00")),
                   1: ("all_call", "none", "2", hexb("01 00 02") + b"\xff" * 11 + b"\x00\x00"),
                   3: ("stun", "alert_tone_and_ack", "4", hexb("03 02 04") + b"\xff" * 11 + b"\x00\x00"),
                   4: ("kill", "alert_tone_and_ack", "5", hexb("04 02 05") + b"\xff" * 11 + b"\x00\x00"),
                   5: ("wake_up", "alert_tone_and_ack", "6", hexb("05 02 06") + b"\xff" * 11 + b"\x00\x00"),
                   6: ("group_call", "none", "7", hexb("06 00 07") + b"\xff" * 11 + b"\x00\x00"),
                   7: ("squelch", "alert_tone", "8", hexb("00 01 08") + b"\xff" * 11 + b"\x00\x00")}
VENDOR_BOT = hexb("09 08 07 06") + b"\xff" * 12 + hexb("01 09")
VENDOR_EOT = hexb("01 03 05 07") + b"\xff" * 12 + hexb("01 0a")
VENDOR_CALL1 = hexb("00 01 01 02 03 04 01 02 06") + bytes(7) + b"\x01" + b"\xff" * 15 + b"1Alpha".ljust(16, b"\x00")
VENDOR_CALL2 = hexb("01 01 ff ff ff ff 00 01 05") + bytes(7) + b"\x01" + b"\xff" * 15 + b"1Beta".ljust(16, b"\x00")
MAXIMUM = {"self_id": "12345", "decode_standard": "eia", "decode_response": "alert_tone_and_ack", "pre_carrier": 5000, "auto_reset": 255,
           "delay_after_send": 2550, "ptt_id_pause": 75}
MINIMUM = {"decode_standard": "zvei1", "decode_response": "none", "pre_carrier": 300, "auto_reset": 1, "delay_after_send": 10, "ptt_id_pause": 0}


def edit_vendor(c):
    x = c.decode_five_tone()
    x.update(VENDOR)
    for i, (f, r, code, _b) in VENDOR_MESSAGES.items():
        x["messages"][i] = {"function": f, "response": r, "code": code}
    x["bot"] = {"id": "9876", "standard": "zvei2", "tone_long": 90}
    x["eot"] = {"id": "1357", "standard": "zvei2", "tone_long": 100}
    x["special_calls"][0] = {"call_type": "ani", "other_side_code": "11234", "delimiter": "A", "standard": "zvei3", "tone_long": 60, "data_code": "1", "name": "1Alpha"}
    x["special_calls"][1] = {"call_type": "data", "other_side_code": "1", "delimiter": "none", "standard": "zvei2", "tone_long": 50, "data_code": "1", "name": "1Beta"}
    return x


def test_decodes_the_fictional_setup():
    x = cp().decode_five_tone()
    assert x["self_id"] == "24680" and x["decode_standard"] == "ccir1" and x["pre_carrier"] == 500 and x["ptt_id_pause"] == 15
    assert x["messages"][3] == {"function": "stun", "response": "alert_tone_and_ack", "code": "ABCDEF123456"}
    assert x["bot"] == {"id": "13579", "standard": "zvei2", "tone_long": 60} and x["eot"]["id"] == "02468ACE02468ACE"
    assert x["special_calls"][1]["call_type"] == "data" and x["special_calls"][1]["data_code"] == "0123456789ABCDEF"
    assert x["special_calls"][2]["name"] == "" and len(x["special_calls"]) == 32 and len(x["messages"]) == 8


def test_the_default_block_decodes_like_the_vendor_default():
    x = blank().decode_five_tone()
    assert (x["self_id"], x["decode_standard"], x["decode_response"], x["pre_carrier"], x["auto_reset"], x["delay_after_send"], x["ptt_id_pause"]) == \
        ("12345", "zvei1", "none", 300, 10, 10, 0)
    assert x["messages"][0] == {"function": "squelch", "response": "none", "code": "1"} and x["messages"][6]["function"] == "group_call"
    assert x["bot"] == {"id": "", "standard": "zvei1", "tone_long": 70} and x["eot"] == x["bot"]
    assert x["special_calls"][0] == {"call_type": "off", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30,
                                     "data_code": "1", "name": "1"}


def test_the_bytes_match_what_the_vendor_software_wrote():
    c = blank()
    c.apply_five_tone(edit_vendor(c))
    p = page(c)
    assert p[0x730:0x73E] == VENDOR_HEADER and p[0x73F] == 0
    for i, (_f, _r, _code, raw) in VENDOR_MESSAGES.items():
        assert p[0x750 + i * 16:0x760 + i * 16] == raw, i
    assert p[0x7D0:0x7E2] == VENDOR_BOT and p[0x7F0:0x802] == VENDOR_EOT
    assert p[0x820:0x850] == VENDOR_CALL1 and p[0x850:0x880] == VENDOR_CALL2
    assert p[0x880:0x8B0] == blank().img.page(TT_BLOCK)[0x880:0x8B0]


def test_the_extremes_match_the_vendor_software():
    c = blank()
    c.apply_five_tone(MAXIMUM)
    assert page(c)[0x730:0x73E] == hexb("01 02 03 04 05 07 02 00 00 00 6d ff ff 4b")
    c = blank()
    c.apply_five_tone(MINIMUM)
    assert page(c)[0x730:0x73E] == hexb("01 02 03 04 05 00 00 00 00 00 0f 01 01 00")
    c = blank()
    x = c.decode_five_tone()
    x["messages"][0] = {"function": "squelch", "response": "alert_tone_and_ack", "code": "10123456789A"}
    x["bot"] = {"id": "9876543210987654", "standard": "eia", "tone_long": 100}
    x["eot"] = {"id": "1122334455667788", "standard": "eia", "tone_long": 100}
    x["special_calls"][0] = {"call_type": "ani", "other_side_code": "19876", "delimiter": "F", "standard": "eia", "tone_long": 100,
                             "data_code": "1", "name": "1ABCDEFGHIJKLMNO"}
    c.apply_five_tone(x)
    p = page(c)
    assert p[0x750:0x760] == hexb("00 02 01 00 01 02 03 04 05 06 07 08 09 0a 00 00")[:2] + hexb("01 00 01 02 03 04 05 06 07 08 09 0a") + b"\x00\x00"
    assert p[0x7D0:0x7E2] == hexb("09 08 07 06 05 04 03 02 01 00 09 08 07 06 05 04 07 0a")
    assert p[0x7F0:0x802] == hexb("01 01 02 02 03 03 04 04 05 05 06 06 07 07 08 08 07 0a")
    assert p[0x820:0x850] == hexb("00 01 09 08 07 06 06 07 0a") + bytes(7) + b"\x01" + b"\xff" * 15 + b"1ABCDEFGHIJKLMNO"


def test_every_standard_and_delimiter_round_trips():
    c = blank()
    for n, std in enumerate(["zvei1", "zvei2", "zvei3", "ccir1", "ccir2", "ccir3", "eea", "eia"]):
        c.apply_five_tone({"decode_standard": std})
        assert page(c)[0x735] == n and c.decode_five_tone()["decode_standard"] == std
    for n, d in enumerate(["none", "A", "B", "C", "D", "E", "F"]):
        x = c.decode_five_tone()
        x["special_calls"][4]["delimiter"] = d
        c.apply_five_tone({"special_calls": x["special_calls"]})
        assert page(c)[0x820 + 4 * 0x30 + 6] == n


def test_a_no_op_round_trip_changes_nothing():
    c = cp()
    before = page(c)
    c.apply_five_tone(c.decode_five_tone())
    assert page(c) == before


def test_an_edit_touches_only_its_bytes():
    c = cp()
    before = page(c)
    x = c.decode_five_tone()
    x["messages"][2]["code"] = "7F"
    x["special_calls"][5]["name"] = "Zed"
    c.apply_five_tone({"auto_reset": 33, "messages": x["messages"], "special_calls": x["special_calls"]})
    after = page(c)
    changed = {i for i in range(len(before)) if before[i] != after[i]}
    allowed = {0x73B} | set(range(0x750 + 2 * 16 + 2, 0x750 + 2 * 16 + 14)) | set(range(0x820 + 5 * 0x30 + 0x20, 0x820 + 6 * 0x30))
    assert 0x73B in changed and changed <= allowed
    assert c.decode_five_tone()["messages"][2]["code"] == "7F" and c.decode_five_tone()["special_calls"][5]["name"] == "Zed"
    assert before[0x73E] == after[0x73E] and before[0x73F] == after[0x73F]
    assert page(c)[0xE20:0xFF0] == before[0xE20:0xFF0]


def test_the_shared_byte_is_never_written():
    c = blank()
    c.img.page(TT_BLOCK)[0x73E] = 0x55
    c.apply_five_tone({**MAXIMUM, "messages": c.decode_five_tone()["messages"]})
    assert page(c)[0x73E] == 0x55


def test_values_the_vendor_software_cannot_produce_survive_untouched():
    c = blank()
    p = c.img.page(TT_BLOCK)
    p[0x736] = 0xF1
    p[0x73C] = 0x00
    p[0x751] = 0xF1
    p[0x752:0x754] = b"\x01\xf0"
    p[0x820] = 0x07
    p[0x829] = 0x00
    x = c.decode_five_tone()
    assert x["decode_response"] == "raw:241" and x["delay_after_send"] == "raw:0" and x["messages"][0]["response"] == "raw:241"
    assert x["messages"][0]["code"].startswith("raw:") and x["special_calls"][0]["call_type"] == "raw:7"
    before = page(c)
    c.apply_five_tone({**x, "auto_reset": 11})
    after = page(c)
    assert [i for i in range(len(before)) if before[i] != after[i]] == [0x73B]


def test_an_unprogrammed_radio_region_reads_without_error_and_round_trips():
    c = blank()
    p = c.img.page(TT_BLOCK)
    p[0x730:0xE20] = b"\xff" * (0xE20 - 0x730)
    x = c.decode_five_tone()
    assert x["self_id"] == "" and x["special_calls"][0]["name"] == "" and x["special_calls"][0]["call_type"] == "off"
    assert x["decode_standard"] == "raw:255" and x["pre_carrier"] == "raw:255"
    before = page(c)
    c.apply_five_tone(x)
    assert page(c) == before


@pytest.mark.parametrize("key,value", [
    ("self_id", ""), ("self_id", "123456"), ("self_id", "12G"), ("self_id", 12345), ("self_id", "1 2"),
    ("decode_standard", "zvei4"), ("decode_standard", 0), ("decode_response", "ack"), ("pre_carrier", 250), ("pre_carrier", 5050), ("pre_carrier", 310),
    ("pre_carrier", True), ("auto_reset", 0), ("auto_reset", 256), ("delay_after_send", 5), ("delay_after_send", 2560), ("delay_after_send", 15),
    ("ptt_id_pause", 3), ("ptt_id_pause", 76), ("ptt_id_pause", -1), ("ptt_id_pause", 5.5),
    ("messages", []), ("messages", [{}] * 8), ("messages", "x"),
    ("messages", [{"function": "squelch", "response": "none", "code": "1"}] * 7),
    ("messages", [{"function": "ring", "response": "none", "code": "1"}] * 8), ("messages", [{"function": "squelch", "response": "yes", "code": "1"}] * 8),
    ("messages", [{"function": "squelch", "response": "none", "code": ""}] * 8), ("messages", [{"function": "squelch", "response": "none", "code": "1" * 13}] * 8),
    ("messages", [{"function": "squelch", "response": "none", "code": "1G"}] * 8),
    ("bot", {"id": "1" * 17, "standard": "zvei1", "tone_long": 70}), ("bot", {"id": "1", "standard": "zvei9", "tone_long": 70}),
    ("bot", {"id": "1", "standard": "zvei1", "tone_long": 20}), ("bot", {"id": "1", "standard": "zvei1", "tone_long": 75}), ("bot", {"id": "1", "standard": "zvei1"}),
    ("eot", {"id": "1", "standard": "zvei1", "tone_long": 110}), ("eot", "x"),
    ("special_calls", []), ("special_calls", [{}] * 32),
    ("special_calls", [{"call_type": "off", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "1"}] * 31),
    ("special_calls", [{"call_type": "ring", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "1"}] * 32),
    ("special_calls", [{"call_type": "ani", "other_side_code": "123456", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "1"}] * 32),
    ("special_calls", [{"call_type": "ani", "other_side_code": "1", "delimiter": "G", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "1"}] * 32),
    ("special_calls", [{"call_type": "ani", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1" * 17, "name": "1"}] * 32),
    ("special_calls", [{"call_type": "ani", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "A" * 17}] * 32),
    ("special_calls", [{"call_type": "ani", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "é"}] * 32),
])
def test_bad_values_are_refused_and_change_nothing(key, value):
    c = cp()
    before = page(c)
    with pytest.raises(PlanError):
        c.apply_five_tone({key: value})
    assert page(c) == before


def test_unknown_fields_and_late_errors_leave_the_image_alone():
    c = cp()
    before = page(c)
    with pytest.raises(PlanError):
        c.apply_five_tone({"auto_reset": 33, "bogus": 1})
    x = c.decode_five_tone()
    x["special_calls"][31]["name"] = "A" * 17
    with pytest.raises(PlanError):
        c.apply_five_tone({"auto_reset": 33, "special_calls": x["special_calls"]})
    assert page(c) == before


def test_a_missing_block_is_handled():
    c = cp()
    raw = bytearray(c.img.raw)
    for slot in range(len(raw) // 0x1000):
        if raw[slot * 0x1000 + 0xFFF] == TT_BLOCK:
            raw[slot * 0x1000 + 0xFFF] = 0x7E
    c2 = Codeplug(Image(bytes(raw)))
    assert c2.decode_five_tone() == {}
    c2.apply_five_tone({})
    with pytest.raises(PlanError):
        c2.apply_five_tone({"auto_reset": 33})


def test_keys_are_the_documented_set_and_the_section_is_exported():
    c = cp()
    assert set(c.decode_five_tone()) == set(FT_KEYS)
    assert c.export()["five_tone"] == c.decode_five_tone()
    assert "five_tone" in Codeplug.SECTIONS


def test_two_tone_and_five_tone_do_not_disturb_each_other():
    c = cp()
    tt = c.decode_two_tone()
    c.apply_five_tone({"auto_reset": 99})
    assert c.decode_two_tone() == tt
    ft = c.decode_five_tone()
    c.apply_two_tone({"auto_reset": 77})
    assert c.decode_five_tone() == ft


def test_the_cli_shows_and_edits(tmp_path):
    out = tmp_path / "f.img"
    env = dict(os.environ, PYTHONPATH=os.path.join(HERE, ".."))
    run = lambda *args: subprocess.run([sys.executable, "-m", "dm32", *args], capture_output=True, text=True, env=env)
    r = run("five-tone", "set", SYN, "--self-id", "9F", "--auto-reset", "40", "--message", "2=group_call,none,3A", "--bot", "7B,eea,50",
            "--special", "4=data,12,B,ccir3,40,ABCD,Delta", "-o", str(out))
    assert r.returncode == 0, r.stderr
    d = Codeplug(Image.load(str(out))).decode_five_tone()
    assert (d["self_id"], d["auto_reset"], d["messages"][1]["function"], d["messages"][1]["code"]) == ("9F", 40, "group_call", "3A")
    assert d["bot"] == {"id": "7B", "standard": "eea", "tone_long": 50} and d["special_calls"][3]["name"] == "Delta"
    assert "self id 9F" in run("five-tone", "show", str(out)).stdout
    assert run("five-tone", "set", SYN, "--auto-reset", "40").returncode == 0 and not (tmp_path / "g.img").exists()
    assert run("five-tone", "set", SYN, "--special", "40=off,1,none,zvei1,30,1,x", "-o", str(out)).returncode != 0
    assert run("five-tone", "set", SYN, "--message", "2=group_call,none", "-o", str(out)).returncode != 0
    assert run("five-tone", "set", SYN).returncode != 0
