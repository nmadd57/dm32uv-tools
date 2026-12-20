import copy
import pytest
from dm32 import cli, csvlists as L
from dm32.codeplug import Codeplug, PlanError
from tests.test_dm32 import fresh


def doc():
    return Codeplug(fresh()).export()


def rows(text):
    import csv, io
    return list(csv.reader(io.StringIO(text)))


def col(text, header):
    r = rows(text)
    i = r[0].index(header)
    return [x[i] for x in r[1:]]


def test_export_uses_the_vendor_headers_and_wording():
    t = L.channels_to_csv(doc())
    assert rows(t)[0][:8] == ["No.", "Channel Name", "Channel Type", "RX Frequency[MHz]", "TX Frequency[MHz]", "Power", "Band Width", "Scan List"]
    assert set(col(t, "Channel Type")) == {"Analog", "Digital"} and set(col(t, "Power")) == {"High"}
    assert "145.45000" in col(t, "RX Frequency[MHz]") and "144.85000" in col(t, "TX Frequency[MHz]")
    assert "74.4" in col(t, "CTC/DCS Encode") and "Slot 1" in col(t, "Time Slot")
    assert "TG LOCAL" in col(t, "TX Contact") and "RXG ONE" in col(t, "RX Group List")


def test_digital_only_cells_are_blank_for_analog_channels():
    t = L.channels_to_csv(doc())
    an = next(r for r in rows(t)[1:] if r[2] == "Analog")
    h = rows(t)[0]
    assert an[h.index("Color Code")] == "" and an[h.index("TX Contact")] == "" and an[h.index("VOX Function")] == "Off"


def test_a_round_trip_changes_nothing_and_writes_no_page():
    d = doc(); before = copy.deepcopy(d)
    rep = L.channels_from_csv(d, L.channels_to_csv(d))
    assert d == before and rep["added"] == 0 and rep["updated"] == 0 and rep["unchanged"] == len(d["channels"])
    img = fresh(); Codeplug(img).apply(d)
    assert img.changed_pages() == []


def test_filled_cells_update_a_channel_and_blank_ones_leave_it_alone():
    d = doc()
    csv_text = "Channel Name,RX Frequency[MHz],Power,Squelch Level,Forbid TX\nREPEATER 01,145.455,low,5,yes\n"
    rep = L.channels_from_csv(d, csv_text)
    c = next(x for x in d["channels"] if x["name"] == "REPEATER 01")
    assert (c["rx"], c["power"], c["squelch"], c["forbid_tx"]) == (145.455, "low", 5, True)
    assert c["tx"] == 144.85 and c["tx_tone"] == "74.4" and rep == {"added": 0, "updated": 1, "unchanged": 0, "ignored_columns": []}


def test_a_new_analog_row_needs_only_a_name_and_an_rx_frequency():
    d = doc(); n = len(d["channels"])
    L.channels_from_csv(d, "Channel Name,RX Frequency[MHz]\nSIMPLEX 9,146.55\n")
    c = d["channels"][-1]
    assert len(d["channels"]) == n + 1 and c["number"] == n + 1 and c["name"] == "SIMPLEX 9"
    assert c["rx"] == c["tx"] == 146.55 and c["mode"] == "analog"
    img = fresh(); Codeplug(img).apply(d); assert Codeplug(img).check() == []


def test_a_new_digital_row_resolves_talk_and_receive_groups_by_name():
    d = doc()
    L.channels_from_csv(d, "Channel Name,Channel Type,RX Frequency[MHz],TX Contact,RX Group List,Color Code,Time Slot\nDMR NEW,Digital,441.0,TG WORLD,RXG TWO,3,Slot 2\n")
    c = d["channels"][-1]
    assert (c["mode"], c["tx_contact"], c["rx_group"], c["color_code"], c["timeslot"]) == ("digital", "TG WORLD", "RXG TWO", 3, "TS2")
    img = fresh(); Codeplug(img).apply(d); assert Codeplug(img).check() == []


@pytest.mark.parametrize("text, why", [
    ("", "empty"),
    ("Foo,Bar\n1,2\n", "Channel Name"),
    ("Channel Name,RX Frequency[MHz]\nX,abc\n", "row 2"),
    ("Channel Name,RX Frequency[MHz]\n,146.5\n", "name is empty"),
    ("Channel Name\nNEWONE\n", "RX Frequency"),
    ("Channel Name,RX Frequency[MHz],Power\nZ,146.5,huge\n", "Power"),
    ("Channel Name,RX Frequency[MHz],Forbid TX\nZ,146.5,maybe\n", "On or Off"),
    ("Channel Name,Channel Type,RX Frequency[MHz],TX Contact\nZ,Digital,441,NO SUCH TG\n", "talk group"),
    ("Channel Name,RX Frequency[MHz],Scan List\nZ,146.5,NO SUCH LIST\n", "scan list"),
    ("Channel Name,Channel Type\nOPS DMR 1,Analog\n", "not supported"),
    ("Channel Name,RX Frequency[MHz]\nGOOD,146.5\nBAD,x\n", "row 3"),
])
def test_bad_input_is_rejected_whole(text, why):
    d = doc(); before = copy.deepcopy(d)
    with pytest.raises(PlanError) as e:
        L.channels_from_csv(d, text)
    assert why.lower() in str(e.value).lower()
    assert d == before, "a rejected import must not leave a half-applied document"


def test_an_ambiguous_channel_name_is_refused():
    d = doc(); d["channels"][1]["name"] = d["channels"][0]["name"]
    with pytest.raises(PlanError, match="more than one channel"):
        L.channels_from_csv(d, "Channel Name,RX Frequency[MHz]\n%s,146.5\n" % d["channels"][0]["name"])


def test_headers_match_loosely_and_unknown_columns_are_reported():
    d = doc()
    rep = L.channels_from_csv(d, "\ufeff  channel  NAME ,rx frequency[mhz], Favourite colour\nREPEATER 01,145.455,red\n")
    assert rep["updated"] == 1 and rep["ignored_columns"] == ["Favourite colour"]


def test_replace_rebuilds_the_channel_list_from_the_csv():
    d = doc()
    L.channels_from_csv(d, "Channel Name,RX Frequency[MHz]\nONLY ONE,146.5\n", replace=True)
    assert [c["name"] for c in d["channels"]] == ["ONLY ONE"] and d["channels"][0]["number"] == 1
    assert all(z["channels"] == [] for z in d["zones"])


def test_spreadsheet_formulas_are_defused_on_export_and_restored_on_import():
    d = doc(); d["channels"][0]["name"] = "=HYPERLINK"
    t = L.channels_to_csv(d)
    assert "'=HYPERLINK" in t
    L.channels_from_csv(d, t)
    assert d["channels"][0]["name"] == "=HYPERLINK"


def test_the_channel_cap_is_enforced():
    d = doc()
    text = "Channel Name,RX Frequency[MHz]\n" + "".join(f"N{i},146.5\n" for i in range(4000))
    with pytest.raises(PlanError):
        L.channels_from_csv(d, text)


# ------------------------------------------------------------------ zones
def test_zones_round_trip():
    d = doc(); before = copy.deepcopy(d)
    t = L.zones_to_csv(d)
    assert rows(t)[0] == ["No.", "Zone Name", "Channel Members"] and "OPS DMR 1|OPS DMR 2" in t
    assert L.zones_from_csv(d, t) == {"added": 0, "updated": 0, "unchanged": len(d["zones"])} and d == before


def test_duplicate_channel_names_are_written_as_numbers():
    d = doc(); d["channels"][1]["name"] = d["channels"][0]["name"]
    t = L.zones_to_csv(d)
    assert "#1|#2" in t
    L.zones_from_csv(d, t)
    assert d["zones"][0]["channels"][:2] == [1, 2]


def test_zone_import_adds_updates_and_resolves_names_and_numbers():
    d = doc()
    rep = L.zones_from_csv(d, 'Zone Name,Channel Members\nNEW ZONE,"REPEATER 01|#3|OPS DMR 1"\nOPS,REPEATER 01\n')
    assert rep == {"added": 1, "updated": 1, "unchanged": 0}
    assert d["zones"][-1]["name"] == "NEW ZONE" and d["zones"][-1]["channels"] == [5, 3, 1]
    assert d["zones"][0]["channels"] == [5]
    img = fresh(); Codeplug(img).apply(d); assert Codeplug(img).check() == []


@pytest.mark.parametrize("text, why", [
    ("Foo\n1\n", "Zone Name"),
    ("Zone Name,Channel Members\nZ,NO SUCH CHANNEL\n", "no channel"),
    ("Zone Name,Channel Members\n,REPEATER 01\n", "empty"),
    ("Zone Name,Channel Members\nZ,#9999\n", "no channel"),
])
def test_bad_zone_input_is_rejected_whole(text, why):
    d = doc(); before = copy.deepcopy(d)
    with pytest.raises(PlanError, match=why):
        L.zones_from_csv(d, text)
    assert d == before


def test_zone_replace_removes_the_other_zones():
    d = doc()
    L.zones_from_csv(d, "Zone Name,Channel Members\nSOLO,REPEATER 01\n", replace=True)
    assert [z["name"] for z in d["zones"]] == ["SOLO"] and d["zones"][0]["number"] == 1


# ------------------------------------------------------------------ command line
def test_cli_export_edit_import(tmp_path, capsys):
    a, c, b = (str(tmp_path / n) for n in ("a.img", "c.csv", "b.img"))
    fresh().save(a)
    cli.main(["ch", "export", a, "-o", c])
    text = open(c).read().replace("145.45000", "145.46000")
    open(c, "w").write(text)
    cli.main(["ch", "import", a, c, "-o", b])
    assert "REPEATER 01" in capsys.readouterr().out + L.channels_to_csv(Codeplug(cli.load(b)).export())
    assert next(x for x in Codeplug(cli.load(b)).export()["channels"] if x["name"] == "REPEATER 01")["rx"] == 145.46


def test_cli_dry_run_writes_nothing(tmp_path):
    a, c = str(tmp_path / "a.img"), str(tmp_path / "c.csv")
    fresh().save(a); before = open(a, "rb").read()
    open(c, "w").write("Channel Name,RX Frequency[MHz]\nNEW,146.5\n")
    cli.main(["ch", "import", a, c])
    assert open(a, "rb").read() == before


def test_cli_zone_export_and_import(tmp_path):
    a, c, b = (str(tmp_path / n) for n in ("a.img", "z.csv", "b.img"))
    fresh().save(a)
    cli.main(["zone", "export", a, "-o", c])
    open(c, "a").write("9,EXTRA,REPEATER 01|REPEATER 02\n")
    cli.main(["zone", "import", a, c, "-o", b])
    assert Codeplug(cli.load(b)).export()["zones"][-1]["name"] == "EXTRA"
