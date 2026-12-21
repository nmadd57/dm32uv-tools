"""Roaming zones and channels (blocks 0x65/0x66)."""
import copy
import os
import pytest
from dm32.image import Image
from dm32.codeplug import Codeplug, PlanError, RZ_BLOCK, RC_BLOCK, PAGE
from dm32 import ops, cli

SYN = os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(SYN))


def raw(c, pid):
    return bytes(c.img.page(pid))


def test_decode_synthetic():
    r = cp().decode_roaming()
    assert r["auto_roaming"] is True and r["timer"] == 5 and r["zone"] == 2
    assert [c["name"] for c in r["channels"]] == ["Site North", "Site South", "Site East"]
    assert r["channels"][1] == {"index": 2, "name": "Site South", "rx": 439.7625, "tx": 434.7625, "color_code": 2, "slot": 2}
    assert r["zones"][1] == {"index": 2, "name": "Region B", "channels": [3, 2, 1]}


def test_layout_bytes():
    c = cp()
    z, ch = raw(c, RZ_BLOCK), raw(c, RC_BLOCK)
    assert z[:4] == bytes([2, 1, 5, 2])                                  # zone count, auto, timer, selected zone
    assert z[0x10:0x18] == b"Region A" and z[0x20] == 2 and z[0x21:0x23] == b"\x01\x02"
    assert z[0x31:0x39] == b"Region B" and z[0x41] == 3 and z[0x42:0x45] == b"\x03\x02\x01"
    assert ch[0:10] == b"Site North" and ch[10:16] == bytes(6)
    assert ch[16:20] == bytes.fromhex("00009543") and ch[20:24] == bytes.fromhex("00004543")   # 439.50000 and 434.50000 MHz
    assert ch[24] == 1 and ch[25] == 0 and ch[26 + 24] == 2 and ch[26 + 25] == 1      # colour code, slot 1 -> 0 and slot 2 -> 1
    assert ch[0xFF0] == 3


def test_frequency_bcd_is_reversed():
    ch = raw(cp(), RC_BLOCK)
    # 439.7625 MHz -> digits 43976250, stored with the least significant pair first
    assert ch[26 + 16:26 + 20] == bytes.fromhex("50629743")


def test_roundtrip_is_a_no_op():
    c = cp()
    c.apply(c.export())
    assert c.img.changed_pages() == []


def test_edit_touches_only_changed_bytes():
    c = cp()
    before = {p: raw(c, p) for p in (RZ_BLOCK, RC_BLOCK)}
    d = c.export()
    d["roaming"]["channels"][0]["color_code"] = 9
    c.apply(d)
    a = raw(c, RC_BLOCK)
    diff = [i for i in range(PAGE) if a[i] != before[RC_BLOCK][i]]
    assert diff == [24] and a[24] == 9
    assert raw(c, RZ_BLOCK) == before[RZ_BLOCK]


def test_unknown_header_bytes_survive():
    c = cp()
    page = c.img.page(RZ_BLOCK)
    page[5], page[0x0F] = 0xAB, 0xCD
    d = c.export()
    d["roaming"]["timer"] = 60
    c.apply(d)
    assert raw(c, RZ_BLOCK)[5] == 0xAB and raw(c, RZ_BLOCK)[0x0F] == 0xCD and raw(c, RZ_BLOCK)[2] == 60


def test_refused_edit_changes_nothing():
    c = cp()
    before = {p: raw(c, p) for p in (RZ_BLOCK, RC_BLOCK)}
    d = c.export()
    d["roaming"]["channels"][0]["name"] = "Fine"
    d["roaming"]["timer"] = 300                                          # refused after the channel edit above
    with pytest.raises(PlanError):
        c.apply(d)
    assert {p: raw(c, p) for p in (RZ_BLOCK, RC_BLOCK)} == before


def test_remove_channel_renumbers_members():
    c = cp()
    d = c.export()
    ops.remove_roaming_channels(d, [2])
    assert d["roaming"]["zones"][0]["channels"] == [1]
    assert d["roaming"]["zones"][1]["channels"] == [2, 1]
    c.apply(d)
    r = c.decode_roaming()
    assert [x["name"] for x in r["channels"]] == ["Site North", "Site East"] and r["zones"][1]["channels"] == [2, 1]
    assert raw(c, RC_BLOCK)[0xFF0] == 2 and raw(c, RC_BLOCK)[2 * 26:3 * 26] == bytes(26)     # the vacated entry is cleared


def test_remove_selected_zone_selects_first():
    d = cp().export()
    ops.remove_roaming_zones(d, [2])
    assert d["roaming"]["zone"] == 1 and len(d["roaming"]["zones"]) == 1


def test_new_zone_entry_and_member_padding():
    c = cp()
    d = c.export()
    ops.add_roaming_zone(d, "Region C", [1])
    c.apply(d)
    z = raw(c, RZ_BLOCK)
    o = 0x10 + 2 * 33
    assert z[0] == 3 and z[o:o + 8] == b"Region C" and z[o + 16] == 1 and z[o + 17] == 1 and z[o + 18:o + 33] == b"\xff" * 15


def test_missing_blocks_are_created_blank():
    c = cp()
    for pid in (RZ_BLOCK, RC_BLOCK):
        slot = c.img.addr.pop(pid)
        assert slot
    assert c.decode_roaming() == {"auto_roaming": False, "timer": 1, "zone": 1, "channels": [], "zones": []}
    d = c.export()
    ops.add_roaming_channel(d, "First", 439.0, 434.0)
    ops.add_roaming_zone(d, "Zone", [1])
    c.apply(d)
    assert c.decode_roaming()["channels"][0]["name"] == "First" and c.decode_roaming()["zones"][0]["channels"] == [1]
    assert raw(c, RZ_BLOCK)[0xFFF] == RZ_BLOCK


def test_check_reports_dangling_members():
    c = cp()
    c.img.page(RC_BLOCK)[0xFF0] = 1                                      # radio now claims one channel, zones still list 2 and 3
    probs = c.check()
    assert any("roaming zone" in p and "channel 3" in p for p in probs)


def test_writable_set_includes_roaming():
    assert 0x65 in cli.WRITABLE and 0x66 in cli.WRITABLE and 0x02 not in cli.WRITABLE


def test_cli_roam(tmp_path, capsys):
    out = tmp_path / "o.img"
    import sys
    for argv in (["roam", "set", SYN, "--timer", "20", "--auto", "off", "-o", str(out)],
                 ["roam", "ch", "add", str(out), "Hill", "440.5", "--tx", "435.5", "--cc", "4", "--slot", "2", "-o", str(out)],
                 ["roam", "zone", "set", str(out), "1", "--channels", "4,1", "-o", str(out)]):
        sys.argv = ["dm32"] + argv
        cli.main()
    r = Codeplug(Image.load(str(out))).decode_roaming()
    assert r["timer"] == 20 and r["auto_roaming"] is False
    assert r["channels"][3] == {"index": 4, "name": "Hill", "rx": 440.5, "tx": 435.5, "color_code": 4, "slot": 2}
    assert r["zones"][0]["channels"] == [4, 1]
    sys.argv = ["dm32", "roam", "show", str(out)]
    cli.main()
    assert "Hill" in capsys.readouterr().out
