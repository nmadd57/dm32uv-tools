import pytest
from dm32 import bands, cli
from dm32.codeplug import Codeplug
from tests.test_dm32 import fresh


def doc():
    return Codeplug(fresh()).export()


@pytest.mark.parametrize("profile, tx, ok", [
    ("v3", 144.0, True), ("v3", 146.0, True), ("v3", 146.00001, False), ("v3", 143.99999, False),
    ("v3", 430.0, True), ("v3", 440.0, True), ("v3", 440.00001, False),
    ("v1", 222.0, True), ("v1", 225.0, True), ("v1", 225.01, False), ("v1", 420.0, True),
    ("v5", 136.0, True), ("v5", 174.0, True), ("v5", 174.00001, False), ("v5", 470.0, True), ("v5", 470.00001, False),
])
def test_range_edges_are_inclusive_to_the_hertz(profile, tx, ok):
    assert bands.inside(tx, profile) is ok


def test_the_widest_profile_accepts_the_fictional_codeplug_and_narrow_ones_do_not():
    d = doc()
    assert bands.check(d, "v5") == []
    assert len(bands.check(d, "v3")) > len(bands.check(d, "v2")) > 0


def test_receive_only_channels_are_not_reported():
    d = doc()
    n = len(bands.check(d, "v3"))
    for c in d["channels"]:
        c["forbid_tx"] = True
    assert bands.check(d, "v3") == [] and n > 0


def test_an_unknown_profile_is_refused():
    with pytest.raises(ValueError, match="unknown profile"):
        bands.check(doc(), "nope")


def test_the_result_does_not_change_the_document():
    d = doc(); before = repr(d)
    bands.check(d, "v3")
    assert repr(d) == before


def test_cli_lists_profiles_and_reports(tmp_path, capsys):
    a = str(tmp_path / "a.img"); fresh().save(a)
    cli.main(["ch", "bands", a, "list"])
    assert "v5  Variant 5" in capsys.readouterr().out
    cli.main(["ch", "bands", a, "v3"])
    out = capsys.readouterr().out
    assert "outside the profile" in out and "advisory only" in out


def test_cli_strict_exits_nonzero_only_when_something_is_outside(tmp_path):
    a = str(tmp_path / "a.img"); fresh().save(a)
    cli.main(["ch", "bands", a, "v5", "--strict"])
    with pytest.raises(SystemExit) as e:
        cli.main(["ch", "bands", a, "v3", "--strict"])
    assert e.value.code == 1
