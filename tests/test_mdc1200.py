"""MDC1200 (BDC1200 in the vendor menu) IDs, timing and contact table: layout (confirmed against the vendor software's saved files),
refusals, atomicity."""
import os
import subprocess
import sys

import pytest

from dm32.codeplug import MD_BLOCK, MD_KEYS, Codeplug, PlanError
from dm32.image import Image

HERE = os.path.dirname(__file__)
SYN = os.path.join(HERE, "..", "vectors", "synthetic.img")


def hexb(s):
    return bytes.fromhex(s.replace(" ", ""))


def blank():
    """The MDC1200 region as the vendor software creates it (the fictional image reset to the default setup)."""
    c = Codeplug(Image.load(SYN))
    p = c.img.page(MD_BLOCK)
    p[0xA20:0xFFF] = b"\xff" * (0xFFF - 0xA20)
    p[0xA20:0xA29] = hexb("0100 01e0 0f fc 00 01 00")
    p[0xA90:0xA94] = hexb("01000100")
    p[0xAA0:0xAB4] = b"BDC Cotnacts 1\x00\xff" + hexb("01e0ff01")
    return c


def page(c):
    return bytes(c.img.page(MD_BLOCK))


def edit(c, **kw):
    x = c.decode_mdc1200()
    x.update(kw)
    c.apply_mdc1200(x)
    return c


def diff(a, b):
    return {i: (a[i], b[i]) for i in range(len(a)) if a[i] != b[i]}


def test_default_setup_decodes_to_the_vendor_defaults():
    x = blank().decode_mdc1200()
    assert x == {"personal_id": "0001", "group_id": "001", "ptt_beep_tone": False, "ptt_id_decode": False, "pre_carrier": 300,
                 "bit_sync_length": 0, "auto_reset": 1, "ptt_id_pause": 0,
                 "contacts": [{"name": "BDC Cotnacts 1", "type": "group", "id": "E001"}]}


def test_distinct_values_write_the_bytes_the_vendor_software_wrote():
    # both checkboxes on, pre-carrier 450, bit sync 3, auto reset 5, pause 6
    c = blank()
    before = page(c)
    edit(c, ptt_beep_tone=True, ptt_id_decode=True, pre_carrier=450, bit_sync_length=3, auto_reset=5, ptt_id_pause=6)
    assert diff(before, page(c)) == {0xA24: (0x0F, 0x12), 0xA25: (0xFC, 0xFF), 0xA26: (0x00, 0x03), 0xA27: (0x01, 0x05), 0xA28: (0x00, 0x06)}


def test_each_checkbox_has_its_own_bit():
    c = blank(); before = page(c); edit(c, ptt_beep_tone=True)
    assert diff(before, page(c)) == {0xA25: (0xFC, 0xFD)}
    c = blank(); before = page(c); edit(c, ptt_id_decode=True)
    assert diff(before, page(c)) == {0xA25: (0xFC, 0xFE)}


def test_extreme_values_match_the_vendor_software():
    c = blank(); before = page(c)
    edit(c, personal_id="9999", group_id="999", pre_carrier=5000, bit_sync_length=96, auto_reset=255, ptt_id_pause=75)
    assert diff(before, page(c)) == {0xA20: (0x01, 0x99), 0xA21: (0x00, 0x99), 0xA22: (0x01, 0x99), 0xA23: (0xE0, 0xE9), 0xA24: (0x0F, 0x6D),
                                     0xA26: (0x00, 0x60), 0xA27: (0x01, 0xFF), 0xA28: (0x00, 0x4B)}
    c = blank(); before = page(c)
    edit(c, group_id="000")
    assert diff(before, page(c)) == {0xA22: (0x01, 0x00)}


def test_personal_id_is_little_endian_and_limited():
    c = blank(); before = page(c)
    edit(c, personal_id="1234")
    assert diff(before, page(c)) == {0xA20: (0x01, 0x34), 0xA21: (0x00, 0x12)}
    edit(c, personal_id="DEEE")
    assert page(c)[0xA20:0xA22] == hexb("ee de")
    for bad in ("DEEF", "E000", "FFFF", "0000", "123", "12345", "12G4", 1234, None):
        with pytest.raises(PlanError):
            edit(blank(), personal_id=bad)


def test_group_id_uses_twelve_bits_and_keeps_the_high_nibble():
    c = blank(); before = page(c)
    edit(c, group_id="9FF")
    assert diff(before, page(c)) == {0xA22: (0x01, 0xFF), 0xA23: (0xE0, 0xE9)}
    edit(c, group_id="EEE")
    assert page(c)[0xA22:0xA24] == hexb("ee ee")
    for bad in ("EEF", "F00", "FFF", "12", "1234", "XYZ"):
        with pytest.raises(PlanError):
            edit(blank(), group_id=bad)
    c = blank()                                  # a radio that holds 0 in the high nibble keeps it
    c.img.page(MD_BLOCK)[0xA23] = 0x00
    edit(c, group_id="123")
    assert page(c)[0xA22:0xA24] == hexb("23 01")


def test_other_ranges_are_refused():
    for k, bad in (("pre_carrier", 299), ("pre_carrier", 325), ("pre_carrier", 5050), ("pre_carrier", "300"), ("bit_sync_length", 97),
                   ("bit_sync_length", -1), ("auto_reset", 0), ("auto_reset", 256), ("ptt_id_pause", 4), ("ptt_id_pause", 76),
                   ("ptt_beep_tone", 1), ("ptt_id_decode", "on")):
        with pytest.raises(PlanError):
            edit(blank(), **{k: bad})


def test_contacts_add_edit_and_remove_like_the_vendor_software():
    c = blank(); before = page(c)
    x = c.decode_mdc1200()
    x["contacts"].append({"name": "BDC Cotnacts 2", "type": "group", "id": "E002"})
    c.apply_mdc1200(x)
    assert diff(before, page(c)) == {0xA90: (1, 2), **{0xAB4 + i: (0xFF, b) for i, b in enumerate(b"BDC Cotnacts 2\x00")},
                                     0xAC3: (0xFF, 0x00),            # the vendor software leaves 0xFF after the name's end; we zero-fill the 16 bytes
                                     0xAC4: (0xFF, 0x02), 0xAC5: (0xFF, 0xE0), 0xAC7: (0xFF, 0x01)}
    c = blank(); before = page(c)
    edit(c, contacts=[{"name": "BDC Cotnacts 1", "type": "private", "id": "0001"}])
    assert diff(before, page(c)) == {0xAB1: (0xE0, 0x00), 0xAB3: (0x01, 0x00)}
    c = blank(); before = page(c)
    edit(c, contacts=[{"name": "BDC Cotnacts 1", "type": "all", "id": "EFFF"}])
    assert diff(before, page(c)) == {0xAB0: (0x01, 0xFF), 0xAB1: (0xE0, 0xEF), 0xAB3: (0x01, 0x02)}
    c = blank(); before = page(c)
    edit(c, contacts=[{"name": "BDC Cotnacts 1", "type": "private", "id": "1234"}])
    assert diff(before, page(c)) == {0xAB0: (0x01, 0x34), 0xAB1: (0xE0, 0x12), 0xAB3: (0x01, 0x00)}
    c = blank(); before = page(c)
    edit(c, contacts=[{"name": "BDC Cotnacts 1", "type": "group", "id": "E123"}])
    assert diff(before, page(c)) == {0xAB0: (0x01, 0x23), 0xAB1: (0xE0, 0xE1)}


def test_names_hold_16_characters_and_are_zero_padded():
    c = blank()
    edit(c, contacts=[{"name": "ABCDEFGHIJKLMNOP", "type": "group", "id": "E001"}])
    assert page(c)[0xAA0:0xAB0] == b"ABCDEFGHIJKLMNOP"
    edit(c, contacts=[{"name": "Alpha", "type": "group", "id": "E001"}])
    assert page(c)[0xAA0:0xAB0] == b"Alpha" + bytes(11)       # the vendor software leaves stale bytes after the end; we clear them


def test_removing_a_contact_shifts_the_rest_up_and_blanks_the_vacated_slot():
    c = blank()
    x = c.decode_mdc1200()
    x["contacts"] = [{"name": "A", "type": "group", "id": "E001"}, {"name": "B", "type": "private", "id": "0002"},
                     {"name": "C", "type": "all", "id": "EFFF"}]
    c.apply_mdc1200(x)
    assert page(c)[0xA90] == 3
    x["contacts"] = [x["contacts"][0], x["contacts"][2]]
    c.apply_mdc1200(x)
    y = c.decode_mdc1200()
    assert [e["name"] for e in y["contacts"]] == ["A", "C"] and page(c)[0xA90] == 2
    assert page(c)[0xAA0 + 40:0xAA0 + 60] == page(c)[0xAA0 + 63 * 20:0xAA0 + 64 * 20]       # same as a never-used slot


def test_contact_refusals():
    ok = {"name": "X", "type": "group", "id": "E001"}
    for e in ({**ok, "name": ""}, {**ok, "name": "A" * 17}, {**ok, "name": "caf\u00e9"}, {**ok, "type": "everyone"}, {**ok, "type": "private", "id": "E001"},
              {**ok, "type": "private", "id": "0000"}, {**ok, "type": "private", "id": "DEEF"}, {**ok, "id": "0001"}, {**ok, "id": "F000"},
              {**ok, "type": "all", "id": "E001"}, {**ok, "id": "E00"}, {**ok, "id": 1}, {**ok, "extra": 1}, {"name": "X", "type": "group"}):
        with pytest.raises(PlanError):
            edit(blank(), contacts=[e])
    for bad in ([], [ok] * 65, "no", None):
        with pytest.raises(PlanError):
            edit(blank(), contacts=bad)
    edit(blank(), contacts=[{**ok, "id": "E000"}, {**ok, "type": "private", "id": "0001"}, {**ok, "type": "all", "id": "EFFF"}] + [ok] * 61)   # 64 is allowed


def test_a_refused_edit_changes_nothing():
    c = blank(); before = page(c)
    x = c.decode_mdc1200()
    x["personal_id"] = "1234"; x["contacts"] = [{"name": "X", "type": "group", "id": "F000"}]
    with pytest.raises(PlanError):
        c.apply_mdc1200(x)
    assert page(c) == before


def test_unchanged_and_odd_values_survive():
    c = blank()
    p = c.img.page(MD_BLOCK)
    p[0xA20:0xA22] = hexb("ff ff"); p[0xA24] = 0x03; p[0xA26] = 0xC8; p[0xA28] = 0x03; p[0xAB3] = 0x07
    before = page(c)
    x = c.decode_mdc1200()
    assert x["personal_id"] == "raw:65535" and x["pre_carrier"] == "raw:3" and x["bit_sync_length"] == "raw:200"
    assert x["ptt_id_pause"] == "raw:3" and x["contacts"][0]["type"] == "raw:7"
    c.apply_mdc1200(x)
    assert page(c) == before
    c.apply_mdc1200({"auto_reset": 33})                    # an unrelated edit leaves the odd values alone
    assert diff(before, page(c)) == {0xA27: (1, 33)}


def test_unprogrammed_region_decodes_without_error():
    c = blank()
    c.img.page(MD_BLOCK)[0xA20:0xFFF] = b"\xff" * (0xFFF - 0xA20)
    x = c.decode_mdc1200()
    assert x["contacts"] == [] and x["personal_id"].startswith("raw:")


def test_unknown_bytes_are_never_written():
    c = blank(); before = page(c)
    edit(c, personal_id="2222", group_id="333", ptt_beep_tone=True, ptt_id_decode=True, pre_carrier=1000, bit_sync_length=9, auto_reset=9, ptt_id_pause=9)
    for i in diff(before, page(c)):
        assert 0xA20 <= i <= 0xA28
    assert page(c)[0xA91:0xA94] == before[0xA91:0xA94] and page(c)[0xA29:0xA90] == before[0xA29:0xA90]
    assert page(c)[0xA25] & 0xFC == 0xFC               # the six unknown flag bits stay as they were


def test_export_apply_round_trip_and_keys():
    c = Codeplug(Image.load(SYN))
    d = c.export()
    assert set(d["mdc1200"]) == set(MD_KEYS)
    c2 = Codeplug(Image.load(SYN))
    c2.apply(d)
    assert bytes(c2.img.page(MD_BLOCK)) == bytes(c.img.page(MD_BLOCK))
    with pytest.raises(PlanError):
        c.apply_mdc1200({"nonsense": 1})


def test_cli_show_and_dry_run_set(tmp_path):
    run = lambda *a: subprocess.run([sys.executable, "-m", "dm32", *a], capture_output=True, text=True, cwd=os.path.join(HERE, ".."))
    r = run("mdc1200", "show", SYN)
    assert r.returncode == 0 and "personal id 1A2B" in r.stdout and "Dispatch" in r.stdout
    r = run("mdc1200", "set", SYN, "--personal-id", "DEEF")
    assert r.returncode != 0
    out = tmp_path / "o.img"
    r = run("mdc1200", "set", SYN, "--contact", "5=Spare,private,0042", "--contact-rm", "2", "-o", str(out))
    assert r.returncode == 0
    y = Codeplug(Image.load(str(out))).decode_mdc1200()
    assert [e["name"] for e in y["contacts"]] == ["Dispatch", "Everyone", "Night shift", "Spare"]
