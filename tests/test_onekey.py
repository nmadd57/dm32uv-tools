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
    assert set(doc["one_key"]) == {"one_touch_call", "fun_plus"}
    before = bytes(img.raw)
    cp.apply(doc)
    assert bytes(img.raw) == before


def test_block_transmit_clears_tx_and_sets_the_flag_and_undo_semantics_are_plain_edits():
    img = fresh(); cp = Codeplug(img)
    doc = cp.export()
    n = ops.block_transmit(doc, [3, 3, 5])
    assert n == 2
    for num in (3, 5):
        c = doc["channels"][num - 1]
        assert c["tx"] is None and c["forbid_tx"] is True
    cp.apply(doc)
    back = Codeplug(img).decode_channels()
    assert back[2]["tx"] is None and back[2]["forbid_tx"] is True and back[0]["tx"] is not None
    assert ops.block_transmit(Codeplug(img).export(), [3]) == 0         # already blocked: nothing to change


def test_block_transmit_refuses_unknown_channels_before_changing_anything():
    doc = Codeplug(fresh()).export()
    snap = [dict(c) for c in doc["channels"]]
    for bad in ([1, 9999], ["x"], [True]):
        with pytest.raises(PlanError):
            ops.block_transmit(doc, bad)
    assert doc["channels"] == snap


def test_cli_block_tx_and_onekey(tmp_path, capsys):
    src = tmp_path / "in.img"; fresh().save(str(src))
    cli.main(["onekey", "show", str(src)])
    assert "one_touch_call:" in capsys.readouterr().out
    dst = tmp_path / "out.img"
    cli.main(["onekey", "set", str(src), "otc", "2", "call_object=4242", "-o", str(dst)])
    assert Codeplug(cli.load(str(dst))).decode_one_key()["one_touch_call"][1]["call_object"] == 4242
    cli.main(["ch", "block-tx", str(src), "1-2", "-o", str(dst)])
    ch = Codeplug(cli.load(str(dst))).decode_channels()
    assert ch[0]["tx"] is None and ch[1]["forbid_tx"] is True and ch[2]["tx"] is not None
    with pytest.raises(SystemExit):
        cli.main(["ch", "block-tx", str(src)])
    with pytest.raises(SystemExit):
        cli.main(["ch", "block-tx", str(src), "1", "--zone", "OPS"])
    cli.main(["ch", "block-tx", str(src), "--zone", "OPS", "-o", str(dst)])
    assert all(c["tx"] is None for c in Codeplug(cli.load(str(dst))).decode_channels()[:5])
