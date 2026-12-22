import pytest
from dm32 import cli, ops
from dm32.codeplug import Codeplug, PlanError, SET_BLOCK
from tests.test_dm32 import fresh


def test_decodes_both_tables_from_the_fictional_image():
    d = Codeplug(fresh()).decode_one_key()
    assert len(d["one_touch_call"]) == 5 and len(d["fun_plus"]) == 10
    assert d["one_touch_call"][0] == {"index": 1, "call_type": "digital", "call_object": 91, "digital_call_type": "group", "sms": 0}
    assert d["fun_plus"][0]["operate_mode"] == "call" and d["fun_plus"][2]["menu_select"] == "inbox"


def test_the_factory_bytes_in_the_spec_decode_to_the_documented_values():
    # the spec's factory dump for One Touch Call and Fun+ (public example values)
    img = fresh()
    p = img.page(SET_BLOCK)
    p[0x200:0x219] = bytes.fromhex("0201000200" "0202000304" "0203000200" "0101000000" "0103000000")
    fun = bytes.fromhex("00000000000000" + "01010000000000" + "01020000000000" + "01030000000000" + "01040000000000" +
                        "01050000000000" + "01060000000000" + "01070000000000" + "010c0000000000" + "010d0000000000")
    p[0x230:0x230 + len(fun)] = fun
    d = Codeplug(img).decode_one_key()
    assert [(r["call_type"], r["call_object"], r["digital_call_type"], r["sms"]) for r in d["one_touch_call"]] == [
        ("digital", 1, "group", 0), ("digital", 2, "message", 4), ("digital", 3, "group", 0), ("analog", 1, "off", 0), ("analog", 3, "off", 0)]
    assert [r["menu_select"] for r in d["fun_plus"]] == ["off", "sms", "new_sms", "shortcut_text", "inbox", "outbox", "contact_list", "manual_dial", "zone", "radio_setting"]


def test_applying_what_was_decoded_changes_nothing_and_an_edit_touches_only_its_bytes():
    img = fresh(); before = bytes(img.raw)
    cp = Codeplug(img)
    cp.apply_one_key(cp.decode_one_key())
    assert bytes(img.raw) == before
    d = cp.decode_one_key()
    d["one_touch_call"][1]["call_object"] = 0x1234
    cp.apply_one_key(d)
    changed = [i for i, (a, b) in enumerate(zip(before, bytes(img.raw))) if a != b]
    assert 1 <= len(changed) <= 2
    p = img.page(SET_BLOCK)
    assert bytes(p[0x206:0x208]) == b"\x34\x12"                     # little-endian uint16
    assert [r for r, _, _ in img.diff(fresh())] == [SET_BLOCK]


def test_padding_and_neighbouring_bytes_are_never_written():
    img = fresh()
    p = img.page(SET_BLOCK)
    p[0x232] = 0xAB                                                   # Fun+ entry 1 padding byte
    p[0x219] = 0xCD                                                   # just after One Touch Call
    cp = Codeplug(img)
    d = cp.decode_one_key()
    for r in d["fun_plus"]: r["menu_select"] = "sms"
    for r in d["one_touch_call"]: r["sms"] = 9
    cp.apply_one_key(d)
    assert p[0x232] == 0xAB and p[0x219] == 0xCD


@pytest.mark.parametrize("bad", [
    {"one_touch_call": [{"call_type": "fax"}] * 5}, {"fun_plus": [{"call_object": 256}] * 10}, {"one_touch_call": [{"call_object": 65536}] * 5},
    {"one_touch_call": [{"sms": -1}] * 5}, {"fun_plus": [{"padding": 1}] * 10}, {"fun_plus": [{}]}, {"analog_call": []},
    {"one_touch_call": [{"sms": True}] * 5}])
def test_bad_edits_are_refused_and_change_nothing(bad):
    img = fresh(); before = bytes(img.raw)
    with pytest.raises(PlanError):
        Codeplug(img).apply_one_key(bad)
    assert bytes(img.raw) == before


def test_a_partly_bad_edit_changes_nothing():
    img = fresh(); before = bytes(img.raw)
    cp = Codeplug(img)
    d = cp.decode_one_key()
    d["one_touch_call"][0]["call_object"] = 77
    d["fun_plus"][9]["menu_select"] = "nonsense"
    with pytest.raises(PlanError):
        cp.apply_one_key(d)
    assert bytes(img.raw) == before


def test_the_export_carries_one_key_and_applies_back_unchanged():
    img = fresh(); cp = Codeplug(img)
    doc = cp.export()
    assert set(doc["one_key"]) == {"one_touch_call", "fun_plus", "analog_call"}
    before = bytes(img.raw)
    cp.apply(doc)
    assert bytes(img.raw) == before


def test_cli_onekey(tmp_path, capsys):
    src = tmp_path / "in.img"; fresh().save(str(src))
    cli.main(["onekey", "show", str(src)])
    assert "one_touch_call:" in capsys.readouterr().out
    dst = tmp_path / "out.img"
    cli.main(["onekey", "set", str(src), "otc", "2", "call_object=4242", "-o", str(dst)])
    assert Codeplug(cli.load(str(dst))).decode_one_key()["one_touch_call"][1]["call_object"] == 4242


# ------------------------------------------------------------ Analog Call (0x120): four entries of [call type][call ID]
def ac(cp):
    return cp.decode_one_key()["analog_call"]


def test_analog_call_decodes_the_fictional_entries_and_the_spec_factory_dump():
    d = ac(Codeplug(fresh()))
    assert [(r["call_type"], r["call_id"]) for r in d] == [("dtmf", 3), ("two_tone", 1), ("five_tone", 32), ("off", 0)]
    img = fresh(); p = img.page(SET_BLOCK)
    p[0x120:0x128] = bytes.fromhex("0101" "0201" "0301" "0000")             # the spec's factory dump: it decodes cleanly in [type][id] order
    assert [(r["call_type"], r["call_id"]) for r in ac(Codeplug(img))] == [("dtmf", 1), ("two_tone", 1), ("five_tone", 1), ("off", 0)]


@pytest.mark.parametrize("typ,raw,mx", [("dtmf", 1, 16), ("two_tone", 2, 32), ("five_tone", 3, 32)])
def test_analog_call_vendor_bytes_and_id_limits(typ, raw, mx):
    img = fresh(); cp = Codeplug(img); d = cp.export()
    d["one_key"]["analog_call"][3].update(call_type=typ, call_id=mx)
    before = bytes(img.raw); cp.apply(d)
    p = img.page(SET_BLOCK)
    assert (p[0x126], p[0x127]) == (raw, mx)                              # row 4 is at 0x126, two bytes per row
    assert sum(a != b for a, b in zip(before, bytes(img.raw))) <= 2
    d["one_key"]["analog_call"][3]["call_id"] = mx + 1
    with pytest.raises(PlanError):
        cp.apply(d)
    assert (p[0x126], p[0x127]) == (raw, mx)                              # a refused edit changed nothing


def test_analog_call_off_row_must_have_id_zero_and_only_changed_rows_are_checked():
    cp = Codeplug(fresh()); d = cp.export()
    d["one_key"]["analog_call"][3]["call_id"] = 1                          # row 4 is off
    with pytest.raises(PlanError):
        cp.apply(d)
    img = fresh(); p = img.page(SET_BLOCK); p[0x126:0x128] = bytes([0, 9])  # a radio holding an off row with an ID
    cp = Codeplug(img); d = cp.export(); d["one_key"]["analog_call"][0]["call_id"] = 4
    cp.apply(d)
    assert (p[0x126], p[0x127]) == (0, 9)


@pytest.mark.parametrize("v", [-1, 256, True, "1", 1.5, None])
def test_analog_call_bad_ids_are_refused(v):
    cp = Codeplug(fresh()); d = cp.export(); d["one_key"]["analog_call"][0]["call_id"] = v
    with pytest.raises(PlanError):
        cp.apply(d)
