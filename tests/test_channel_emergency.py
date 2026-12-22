"""Per-channel emergency fields: indicator, acknowledge and the emergency system (0 = none, else a digital emergency system's number)."""
import copy
import os
import sys

import pytest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from dm32 import ops  # noqa: E402
from dm32.codeplug import Codeplug, PlanError  # noqa: E402
from dm32.image import Image  # noqa: E402

SYN = os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(SYN))


def applied(doc):
    c = cp()
    c.apply(doc)
    return c


def ch(doc, n):
    return doc["channels"][n - 1]


def test_fictional_channels_carry_their_settings():
    d = cp().export()
    assert (ch(d, 1)["emergency_indicator"], ch(d, 1)["emergency_ack"], ch(d, 1)["emergency_system"]) == (True, True, 1)
    assert ch(d, 2)["emergency_system"] == 3 and ch(d, 3)["emergency_system"] == 0


def test_round_trip_changes_nothing():
    c = cp()
    before = c.export()
    c.apply(copy.deepcopy(before))
    assert c.export() == before


@pytest.mark.parametrize("v", [0, 1, 2, 3])
def test_system_numbers_in_range_are_stored(v):
    d = cp().export(); ch(d, 3)["emergency_system"] = v
    assert ch(applied(d).export(), 3)["emergency_system"] == v


def test_the_unknown_bit_of_the_flag_byte_is_kept():
    c = cp(); rec = c._ch_rec(3); rec[0x1B] |= 0x20
    d = c.export(); ch(d, 3)["emergency_system"] = 2
    c.apply(d)
    assert c._ch_rec(3)[0x1B] & 0x20


@pytest.mark.parametrize("v", [4, -1, 32, True, 1.5, "1", None])
def test_bad_systems_are_refused(v):
    d = cp().export(); ch(d, 3)["emergency_system"] = v
    with pytest.raises(PlanError):
        applied(d)


def test_an_analog_channel_cannot_take_a_system():
    d = cp().export(); ch(d, 5)["emergency_system"] = 1
    with pytest.raises(PlanError):
        applied(d)


def test_flags_must_be_booleans():
    d = cp().export(); ch(d, 3)["emergency_indicator"] = 1
    with pytest.raises(PlanError):
        applied(d)


def test_a_system_and_its_channel_can_be_added_together():
    d = cp().export()
    sys_ = d["digital_emergency"]["systems"]; sys_.append({**copy.deepcopy(sys_[0]), "name": "Added"})
    ch(d, 3)["emergency_system"] = 4
    assert ch(applied(d).export(), 3)["emergency_system"] == 4


def test_removing_a_system_renumbers_the_channels():
    d = cp().export()
    assert ops.remove_emergency_systems(d, [1])
    assert ch(d, 1)["emergency_system"] == 0 and ch(d, 2)["emergency_system"] == 2
    with pytest.raises(PlanError):
        ops.remove_emergency_systems(d, [9])


def test_check_reports_a_channel_on_a_missing_system():
    c = cp()
    assert not any("emergency system" in p for p in c.check())
    c._ch_rec(3)[0x1B] = 7
    assert any("emergency system 7 does not exist" in p for p in c.check())


def test_set_channel_emergency_op_and_new_channels_start_clear():
    d = cp().export()
    assert ops.set_channel_emergency(d, [3, 4], indicator=True, system=2) == 2
    assert ch(d, 4)["emergency_system"] == 2
    with pytest.raises(PlanError):
        ops.set_channel_emergency(d, [5], system=1)
    ops.add_channel(d, "New", 146.5, 146.5)
    assert d["channels"][-1]["emergency_system"] == 0 and d["channels"][-1]["emergency_indicator"] is False
