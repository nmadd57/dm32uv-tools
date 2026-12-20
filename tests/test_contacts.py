import pytest
from dm32 import contacts as C, transfer
from dm32.link import LinkError, Radio
from dm32.sim import SimSerial
from tests.test_dm32 import fresh


from dm32.synthetic import contacts_blank as blank, contacts_realistic as realistic, contacts_many as many


def test_decode_realistic_block_ignores_stale_bytes():
    cs = C.decode(realistic())
    assert [(c["name"], c["dmr_id"], c["callsign"], c["flag"]) for c in cs] == [("AD", 900001, "", 0), ("TT", 900002, "", 0), ("MM", 900003, "", 0)]


def test_unchanged_list_is_byte_identical():
    d = realistic()
    assert C.apply(d, C.decode(d)) == d
    assert C.changed_blocks(d, C.apply(d, C.decode(d))) == []


def test_nothing_changed_returns_the_data_untouched_even_when_blank():
    assert C.apply(blank(), []) == blank()


def test_entry_geometry_never_straddles_blocks():
    assert C.entry_offset(0) == 0x10 and C.entry_offset(43) == 0x10 + 43 * 92
    assert C.entry_offset(43) + C.REC <= C.PAGE
    assert C.entry_offset(44) == C.PAGE and C.entry_offset(88) == 2 * C.PAGE
    assert C.entry_offset(87) + C.REC <= 2 * C.PAGE


def test_add_changes_one_entry_and_the_count_only():
    d = realistic()
    new = C.apply(d, C.add(C.decode(d), "NEW", 5551234, callsign="W1AW", city="Newington"))
    assert [i for i in range(len(d)) if d[i] != new[i]][0] == 0           # the count byte
    cs = C.decode(new)
    assert cs[3]["name"] == "NEW" and cs[3]["dmr_id"] == 5551234 and cs[3]["callsign"] == "W1AW" and cs[3]["city"] == "Newington"
    assert new[C.entry_offset(0):C.entry_offset(3)] == d[C.entry_offset(0):C.entry_offset(3)]      # old entries untouched byte for byte


def test_remove_shifts_entries_and_frees_the_tail_across_blocks():
    cs = many(100)
    d = C.apply(blank(), cs)
    assert len(d) == 3 * C.PAGE and C.count_of(d) == 100
    cut = C.remove(cs, [100010, "C50"])
    n = C.apply(d, cut)
    assert C.count_of(n) == 98 and [c["dmr_id"] for c in C.decode(n)] == [c["dmr_id"] for c in cut]
    assert n[C.entry_offset(98):C.entry_offset(98) + C.REC] == b"\xff" * C.REC        # freed slot
    assert C.changed_blocks(d, n) == [0, 1, 2]


def test_growing_past_a_block_adds_a_block():
    d = C.apply(blank(), many(44))
    assert len(d) == C.PAGE
    g = C.apply(d, many(45))
    assert len(g) == 2 * C.PAGE and C.decode(g)[44]["dmr_id"] == 100044
    assert C.changed_blocks(d, g) == [0, 1]


@pytest.mark.parametrize("bad", [
    {"name": "", "dmr_id": 1}, {"name": "x" * 16, "dmr_id": 1}, {"name": "ok", "dmr_id": 0},
    {"name": "ok", "dmr_id": 1 << 24}, {"name": "ok", "dmr_id": "abc"}, {"name": "caf\u00e9", "dmr_id": 1},
    {"name": "ok", "dmr_id": 1, "callsign": "TOOLONGCALL"}, {"name": "ok", "dmr_id": 1, "remark": "x" * 16},
])
def test_invalid_contacts_are_rejected(bad):
    with pytest.raises(C.ContactError):
        C.validate([bad])


def test_duplicate_ids_and_unknown_removals_are_rejected():
    with pytest.raises(C.ContactError, match="twice"):
        C.add([{"name": "a", "dmr_id": 7}], "b", 7)
    with pytest.raises(C.ContactError, match="no contact"):
        C.remove([{"name": "a", "dmr_id": 7}], [8])


def test_blank_region_means_no_contacts_and_can_be_filled():
    assert C.decode(blank()) == []
    d = C.apply(blank(), C.add([], "ONLY", 42))
    assert C.count_of(d) == 1 and C.decode(d)[0]["name"] == "ONLY"


def test_csv_merge_update_and_rejects():
    base = [{"name": "OLD", "dmr_id": 111, "callsign": "", "city": "", "state": "", "country": "", "remark": "", "flag": 0}]
    csv_text = ("Radio ID,Callsign,Name,City,State,Country,Remarks\n"
                "111,W1AW,Hiram,Newington,CT,USA,\n"          # update
                "222,K1ABC,Ann,,,,hi\n"                          # add
                "abc,K1XYZ,Bad,,,,\n"                            # reject
                "333,,,,,,\n"                                    # reject: no name
                "\n")
    out, rep = C.import_csv(base, csv_text)
    assert (rep["added"], rep["updated"], rep["unchanged"]) == (1, 1, 0) and [r[0] for r in rep["rejected"]] == [4, 5]
    assert out[0]["name"] == "W1AW Hiram" and out[0]["city"] == "Newington" and out[1]["dmr_id"] == 222
    again, rep2 = C.import_csv(out, csv_text)
    assert (rep2["added"], rep2["updated"], rep2["unchanged"]) == (0, 0, 2)
    assert C.import_csv(out, C.export_csv(out))[1]["unchanged"] == 2        # export re-imports unchanged
    with pytest.raises(C.ContactError, match="header"):
        C.import_csv([], "foo,bar\n1,2\n")


def test_csv_replace_mode():
    out, rep = C.import_csv(many(5), "id,name\n9,Nine\n", replace=True)
    assert [c["dmr_id"] for c in out] == [9]


def _radio(contacts_bytes):
    sim = SimSerial(fresh().raw, contacts=contacts_bytes)
    return sim, Radio(serial_obj=sim, settle=False)


def test_write_changes_orders_block_zero_last_and_verifies():
    old = C.apply(blank(), many(100))
    sim, r = _radio(old)
    r.connect(); r.program()
    new = C.apply(old, C.remove(C.decode(old), [100000]))
    assert C.write_changes(r, 0x278000, old, new) == [1, 2, 0]
    assert bytes(sim.contacts[:len(new)]) == new
    assert [w[1] for w in sim.writes] == ["contacts"] * 3


def test_write_changes_refuses_when_radio_block_drifted():
    old = C.apply(blank(), many(10))
    drift = bytearray(old); drift[C.entry_offset(2)] ^= 0x55
    sim, r = _radio(bytes(drift))
    r.connect(); r.program()
    with pytest.raises(LinkError, match="differs"):
        C.write_changes(r, 0x278000, old, C.apply(old, C.add(C.decode(old), "X", 99)))
    assert sim.writes == []


def test_write_changes_grows_the_region():
    old = C.apply(blank(), many(44))
    sim, r = _radio(old)
    r.connect(); r.program()
    new = C.apply(old, many(50))
    assert C.write_changes(r, 0x278000, old, new) == [1, 0]
    assert bytes(sim.contacts[:2 * C.PAGE]) == new


def test_cli_roundtrip_add_import_rm_write(tmp_path, capsys):
    from dm32 import cli
    f = str(tmp_path / "c.bin")
    open(f, "wb").write(realistic())
    out = str(tmp_path / "c2.bin")
    cli.main(["contacts", "add", f, "--name", "NEW", "--id", "4242", "--callsign", "W1AW", "-o", out])
    csvp = tmp_path / "in.csv"
    csvp.write_text("Radio ID,Callsign,Name\n7,K1ABC,Ann\n8,K2XYZ,Bob\n")
    out2 = str(tmp_path / "c3.bin")
    cli.main(["contacts", "import", out, "--csv", str(csvp), "-o", out2])
    out3 = str(tmp_path / "c4.bin")
    cli.main(["contacts", "rm", out2, "AD", "7", "-o", out3])
    ids = [c["dmr_id"] for c in C.decode(open(out3, "rb").read())]
    assert ids == [900002, 900003, 4242, 8]
    sim = SimSerial(fresh().raw, contacts=realistic())
    orig = cli.open_radio
    cli.open_radio = lambda port: Radio(serial_obj=sim, settle=False)
    try:
        cli.main(["contacts", "write", out3, "--base", f])                      # dry run
        assert sim.writes == []
        cli.main(["contacts", "write", out3, "--base", f, "--yes"])
    finally:
        cli.open_radio = orig
    assert [c["dmr_id"] for c in C.decode(bytes(sim.contacts[:4096]))] == ids
    with pytest.raises(SystemExit):
        cli.main(["contacts", "add", out3, "--name", "DUP", "--id", "8"])


def test_a_radio_with_a_blank_contact_region_reads_as_no_contacts():
    sim, r = _radio(b"\xff" * C.PAGE)
    r.connect(); r.program()
    start, data = transfer.read_contacts(r)
    assert start == 0x278000 and C.decode(data) == []


def test_csv_export_defuses_spreadsheet_formulas_and_round_trips():
    cs = [C._clean({"name": "-Dash", "dmr_id": "7", "callsign": "", "city": "@here", "state": "", "country": "", "remark": "=1+1"})]
    text = C.export_csv(cs)
    assert ",'-Dash," in text and ",'@here," in text and ",'=1+1" in text     # no cell starts with a formula character
    back, rep = C.import_csv([], text)
    assert (back[0]["name"], back[0]["city"], back[0]["remark"]) == ("-Dash", "@here", "=1+1")
    assert C.import_csv(back, text)[1]["unchanged"] == 1
