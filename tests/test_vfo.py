import pytest
from dm32 import cli
from dm32.codeplug import Codeplug, PlanError, VFO_PAGE, VFO_OFFSETS
from tests.test_dm32 import fresh

def record(rx, mode_flags):
    """A 48-byte VFO record: blank name (0xFF), rx = tx = the BCD frequency, mode/power byte, 25 kHz, rest zero."""
    bcd = bytes(reversed(bytes.fromhex(f"{round(rx * 100000):08d}")))
    r = bytearray(48)
    r[0:16] = b"\xff" * 16
    r[0x10:0x14] = bcd; r[0x14:0x18] = bcd
    r[0x18] = mode_flags; r[0x19] = 0x80
    return bytes(r)


VFO_A = record(434.33833, 0x04)       # analog, high power
VFO_B = record(432.025, 0x14)         # digital, high power


def with_vfos():
    img = fresh()
    p = img.page(VFO_PAGE)
    p[VFO_OFFSETS["a"]:VFO_OFFSETS["a"] + 48] = VFO_A
    p[VFO_OFFSETS["b"]:VFO_OFFSETS["b"] + 48] = VFO_B
    return img


def test_decodes_the_spec_example():
    v = Codeplug(with_vfos()).decode_vfo()
    assert v["a"]["rx"] == 434.33833 and v["a"]["mode"] == "analog"
    assert v["b"]["rx"] == 432.025 and v["b"]["tx"] == 432.025 and v["b"]["mode"] == "digital"
    assert all("name" not in d and "number" not in d for d in v.values())


def test_applying_what_was_decoded_changes_nothing():
    img = with_vfos()
    before = bytes(img.raw)
    cp = Codeplug(img)
    cp.apply_vfo(cp.decode_vfo())
    assert bytes(img.raw) == before


def test_a_frequency_edit_touches_only_those_bytes_in_one_block():
    img = with_vfos()
    ref_raw = bytes(with_vfos().raw)
    Codeplug(img).apply_vfo({"a": {"rx": 146.52, "tx": 146.52}})
    changed = [i for i, (x, y) in enumerate(zip(ref_raw, bytes(img.raw))) if x != y]
    assert changed and len(changed) <= 8
    assert Codeplug(img).decode_vfo()["a"]["rx"] == 146.52
    assert Codeplug(img).decode_vfo()["b"] == Codeplug(with_vfos()).decode_vfo()["b"]
    assert [p for p, _, _ in img.diff(with_vfos())] == [VFO_PAGE]


def test_power_bandwidth_and_tone_edits():
    img = with_vfos()
    cp = Codeplug(img)
    cp.apply_vfo({"b": {"power": "low", "bandwidth": "12.5k", "rx_tone": "88.5", "tx_tone": "88.5"}})
    d = cp.decode_vfo()["b"]
    assert (d["power"], d["bandwidth"], d["rx_tone"], d["tx_tone"]) == ("low", "12.5k", "88.5", "88.5")


@pytest.mark.parametrize("bad", [{"a": {"name": "X"}}, {"a": {"tx_contact": 3}}, {"c": {}}, {"a": {"mode": "warp"}},
                                  {"a": {"power": "huge"}}, {"a": {"rx": 5000.0}}, {"a": {"nonsense": 1}}])
def test_bad_edits_are_refused_and_leave_the_image_alone(bad):
    img = with_vfos()
    before = bytes(img.raw)
    with pytest.raises(Exception):
        Codeplug(img).apply_vfo(bad)
    assert bytes(img.raw) == before


def test_the_talk_group_slots_in_block_43_are_never_touched():
    img = with_vfos()
    tail = bytes(img.page(0x43)[0xFF8:0x1000])
    Codeplug(img).apply_vfo({"a": {"mode": "digital", "rx": 440.0}, "b": {"mode": "analog"}})
    assert bytes(img.page(0x43)[0xFF8:0x1000]) == tail


def test_cli_dry_run_then_save(tmp_path, capsys):
    src = tmp_path / "in.img"; with_vfos().save(str(src))
    cli.main(["vfo", "show", str(src)])
    assert "434.33833" in capsys.readouterr().out
    cli.main(["vfo", "set", str(src), "a", "--rx", "145.5", "--tx", "145.5"])
    out = capsys.readouterr()
    assert "145.5" in out.out and "dry run" in out.err
    assert Codeplug(cli.load(str(src))).decode_vfo()["a"]["rx"] == 434.33833
    dst = tmp_path / "out.img"
    cli.main(["vfo", "set", str(src), "a", "--rx", "145.5", "--tx", "145.5", "-o", str(dst)])
    assert Codeplug(cli.load(str(dst))).decode_vfo()["a"]["rx"] == 145.5
    with pytest.raises(SystemExit):
        cli.main(["vfo", "set", str(src), "a"])


def test_a_partly_bad_edit_changes_nothing():
    img = with_vfos()
    before = bytes(img.raw)
    with pytest.raises(Exception):
        Codeplug(img).apply_vfo({"a": {"rx": 146.52, "power": "huge"}, "b": {"rx": 147.0}})
    assert bytes(img.raw) == before


def test_switching_mode_in_a_full_export_ignores_the_unchanged_old_fields():
    img = with_vfos()
    cp = Codeplug(img)
    doc = cp.decode_vfo()
    doc["b"]["mode"] = "analog"                      # B is digital: its export still carries color_code, timeslot, ...
    cp.apply_vfo(doc)
    assert cp.decode_vfo()["b"]["mode"] == "analog"
    assert "timeslot" not in cp.decode_vfo()["b"]
    doc = cp.decode_vfo(); doc["b"]["mode"] = "digital"
    cp.apply_vfo(doc)
    assert cp.decode_vfo()["b"]["mode"] == "digital" and cp.decode_vfo()["b"]["color_code"] == 1


def test_a_real_change_to_a_field_the_new_mode_lacks_is_still_refused():
    img = with_vfos()
    cp = Codeplug(img)
    before = bytes(img.raw)
    with pytest.raises(PlanError):
        cp.apply_vfo({"b": {"mode": "analog", "timeslot": "TS2"}})
    assert bytes(img.raw) == before


def test_the_export_has_a_vfo_section_that_applies_back_unchanged():
    img = with_vfos()
    cp = Codeplug(img)
    doc = cp.export()
    assert set(doc["vfo"]) == {"a", "b"}
    before = bytes(img.raw)
    cp.apply(doc)
    assert bytes(img.raw) == before
