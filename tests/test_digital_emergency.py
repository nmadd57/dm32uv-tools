"""Digital emergency systems (block 0x10): layout, validation, atomicity, neighbours left alone."""
import copy
import os
import sys

import pytest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from dm32.codeplug import Codeplug, DE_BASE, DE_SIZE, PlanError  # noqa: E402
from dm32.image import Image  # noqa: E402

FICT = os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(FICT))


def page(c):
    return bytearray(c.img.page(0x10))


def test_decodes_the_fictional_systems():
    s = cp().decode_digital_emergency()["systems"]
    assert [e["name"] for e in s] == ["Sys 1", "Field team", "Quiet"]
    assert s[0]["hot_mic"] == 40 and s[0]["rx_duration"] == 60 and s[0]["alarm_call_number"] == 5 and s[0]["auto_emergency_call"] is True
    assert s[1]["hot_mic"] == 120 and s[2]["retries"] == 15 and s[2]["alarm_call_number"] == 255


def test_vendor_bytes_for_each_field():
    c = cp()
    p = page(c)
    e = p[:DE_SIZE]
    assert bytes(e[:5]) == b"Sys 1" and e[0x0A] == 2 and e[0x0B] == 2 and e[0x0E] == 7 and e[0x10] == 3 and e[0x11] & 1 and e[0x12] == 5 and e[0x13] == 5


def test_round_trip_changes_nothing():
    c = cp()
    before = bytes(c.img.page(0x10))
    c.apply_digital_emergency(c.decode_digital_emergency())
    assert bytes(c.img.page(0x10)) == before


def test_single_field_edit_touches_one_byte():
    c = cp()
    before = bytes(c.img.page(0x10))
    d = c.decode_digital_emergency()
    d["systems"][1]["retries"] = 9
    c.apply_digital_emergency(d)
    diff = [i for i, (a, b) in enumerate(zip(before, c.img.page(0x10))) if a != b]
    assert diff == [DE_BASE + DE_SIZE + 0x0E]


def test_keys_and_analog_region_are_never_touched():
    c = cp()
    p = page(c)
    p[0x300:0x330] = bytes(range(48))
    p[0x0AC:0x0D0] = bytes(range(36))
    c.img.page(0x10)[:] = p
    d = c.decode_digital_emergency()
    d["systems"].append(dict(d["systems"][0], name="Another"))
    del d["systems"][0]
    c.apply_digital_emergency(d)
    q = c.img.page(0x10)
    assert bytes(q[0x300:0x330]) == bytes(range(48)) and bytes(q[0x0AC:0x0D0]) == bytes(range(36))


def test_auto_call_keeps_the_other_bits_of_the_flag_byte():
    c = cp()
    c.img.page(0x10)[DE_BASE + 0x11] = 0xFE
    d = c.decode_digital_emergency()
    assert d["systems"][0]["auto_emergency_call"] is False
    d["systems"][0]["auto_emergency_call"] = True
    c.apply_digital_emergency(d)
    assert c.img.page(0x10)[DE_BASE + 0x11] == 0xFF


def test_add_uses_the_vendor_defaults_and_remove_blanks_the_slot():
    c = cp()
    d = c.decode_digital_emergency()
    d["systems"].append({"name": "Sys 4", "alarm_type": "none", "alarm_mode": "emergency_call", "revert_channel": 0, "retries": 5, "hot_mic": 10,
                         "alarm_call_number": 1, "rx_duration": 10, "auto_emergency_call": False})
    c.apply_digital_emergency(d)
    e = bytes(c.img.page(0x10)[3 * DE_SIZE:4 * DE_SIZE])
    assert e == b"Sys 4" + bytes(5) + bytes([0, 3, 0, 0, 5, 5, 0, 0, 1, 0])
    d = c.decode_digital_emergency()
    del d["systems"][2]
    c.apply_digital_emergency(d)
    assert len(c.decode_digital_emergency()["systems"]) == 3
    assert bytes(c.img.page(0x10)[3 * DE_SIZE:4 * DE_SIZE]) == b"\xff" * DE_SIZE


def test_a_ninth_system_is_refused():
    c = cp()
    d = c.decode_digital_emergency()
    for i in range(5):
        d["systems"].append(dict(d["systems"][0], name=f"X{i}"))
    c.apply_digital_emergency(d)
    d["systems"].append(dict(d["systems"][0], name="Nine"))
    with pytest.raises(PlanError):
        c.apply_digital_emergency(d)


@pytest.mark.parametrize("field,value", [
    ("name", ""), ("name", "ELEVENCHARS"), ("name", "Quiet"), ("name", "é"), ("alarm_type", "loud"), ("alarm_mode", "x"),
    ("revert_channel", 999), ("revert_channel", True), ("revert_channel", 40), ("retries", 0), ("retries", 16), ("retries", True),
    ("hot_mic", 5), ("hot_mic", 15), ("hot_mic", 130), ("alarm_call_number", 0), ("alarm_call_number", 256),
    ("rx_duration", 0), ("rx_duration", 125), ("auto_emergency_call", 1),
])
def test_bad_values_are_refused_and_change_nothing(field, value):
    c = cp()
    before = bytes(c.img.page(0x10))
    d = c.decode_digital_emergency()
    d["systems"][0][field] = value
    with pytest.raises(PlanError):
        c.apply_digital_emergency(d)
    assert bytes(c.img.page(0x10)) == before


def test_revert_channel_must_be_a_digital_channel():
    c = cp()
    chans = c.decode_channels()
    analog = next(ch["number"] for ch in chans if ch["mode"] == "analog")
    d = c.decode_digital_emergency()
    d["systems"][1]["revert_channel"] = analog
    with pytest.raises(PlanError):
        c.apply_digital_emergency(d)


def test_values_the_vendor_cannot_produce_are_kept_until_changed():
    c = cp()
    c.img.page(0x10)[DE_BASE + 0x0E] = 0
    d = c.decode_digital_emergency()
    assert d["systems"][0]["retries"] == "raw:0"
    d["systems"][0]["name"] = "Renamed"
    c.apply_digital_emergency(d)
    assert c.img.page(0x10)[DE_BASE + 0x0E] == 0


def test_the_unmapped_byte_is_never_written():
    c = cp()
    c.img.page(0x10)[DE_BASE + 0x0F] = 0x77
    d = c.decode_digital_emergency()
    for k, v in (("retries", 3), ("hot_mic", 90), ("alarm_call_number", 9)):
        d["systems"][0][k] = v
    c.apply_digital_emergency(d)
    assert c.img.page(0x10)[DE_BASE + 0x0F] == 0x77


def test_removing_a_channel_resets_the_revert_channel():
    from dm32 import ops
    c = cp()
    doc = c.export()
    first = doc["digital_emergency"]["systems"][0]["revert_channel"]
    assert first
    ops.remove_channels(doc, [first])
    assert doc["digital_emergency"]["systems"][0]["revert_channel"] == 0
    third = doc["digital_emergency"]["systems"][2]["revert_channel"]
    assert third == 1                    # it moved up by one


def test_export_apply_round_trip():
    c = cp()
    doc = c.export()
    c2 = cp()
    c2.apply(copy.deepcopy(doc))
    assert c2.export()["digital_emergency"] == doc["digital_emergency"]
