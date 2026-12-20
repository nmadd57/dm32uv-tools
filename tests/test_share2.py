import pytest
from dm32 import share, contacts as C, ops
from dm32.codeplug import Codeplug, PlanError
from dm32.synthetic import contacts_realistic
from tests.test_dm32 import fresh


def doc():
    return Codeplug(fresh()).export()


def roundtrip(payload):
    return share.decode(share.encode(payload, 300))


def test_channel_only_share_is_unchanged_v1():
    d = doc()
    p = share.export(d, channels=[1, 3])
    assert p == share.export_channels(d, [1, 3]) and p["v"] == 1 and "tg" not in p
    assert roundtrip(p) == p


def test_talk_group_share_roundtrip_and_dedupe():
    d = doc()
    tg = d["talk_groups"][0]
    p = share.export(d, talk_groups=[tg["index"], d["talk_groups"][1]["name"]])
    assert p["v"] == 2 and "ch" not in p and len(p["tg"]) == 2
    got = roundtrip(p)
    other = doc()
    other["talk_groups"] = []
    rep = share.import_all(other, got)
    assert rep["talk_groups_added"] == 2 and rep["channels"] == [] and len(other["talk_groups"]) == 2
    rep2 = share.import_all(other, got)                                           # again: already there
    assert rep2["talk_groups_added"] == 0 and rep2["talk_groups_existing"] == 2 and len(other["talk_groups"]) == 2


def test_zone_share_carries_its_channels_and_recreates_the_zone():
    d = doc()
    z = d["zones"][0]
    p = share.export(d, zones=[z["name"]])
    assert [m for m in p["zn"][0]["members"]] == list(range(len(z["channels"]))) and len(p["ch"]) == len(z["channels"])
    target = doc()
    n_ch, n_z = len(target["channels"]), len(target["zones"])
    rep = share.import_all(target, roundtrip(p))
    assert len(target["channels"]) == n_ch + len(z["channels"]) and len(target["zones"]) == n_z + 1
    new_zone = target["zones"][-1]
    assert new_zone["channels"] == rep["channels"] and new_zone["name"] != z["name"]        # name was taken: numbered variant
    assert [target["channels"][n - 1]["name"] for n in new_zone["channels"]] == [d["channels"][n - 1]["name"] for n in z["channels"]]
    assert len(new_zone["name"]) <= 11
    Codeplug(fresh()).apply(target)                                                  # the result still validates


def test_zone_and_selected_channels_are_not_duplicated():
    d = doc()
    z = d["zones"][0]
    p = share.export(d, channels=[z["channels"][0], 40], zones=[z["name"]])
    assert len(p["ch"]) == len(set([z["channels"][0], 40] + z["channels"]))
    assert p["zn"][0]["members"] == [p["ch"].index(next(c for c in p["ch"] if c["name"] == d["channels"][n - 1]["name"])) for n in z["channels"]]


def test_contacts_share_roundtrip_and_merge():
    cs = C.decode(contacts_realistic())
    p = share.export(doc(), contacts=[cs[0], cs[2]])
    assert p["v"] == 2 and [c["dmr_id"] for c in p["ct"]] == [900001, 900003] and "flag" not in p["ct"][0]
    got = roundtrip(p)
    merged, rep = C.merge_shared([cs[1]], got["ct"])
    assert rep == {"added": 2, "updated": 0, "unchanged": 0} and [c["dmr_id"] for c in merged] == [900002, 900001, 900003]
    merged2, rep2 = C.merge_shared(merged, got["ct"])
    assert rep2 == {"added": 0, "updated": 0, "unchanged": 2}
    changed = [dict(got["ct"][0], city="Elsewhere")]
    assert C.merge_shared(merged, changed)[1]["updated"] == 1


def test_mixed_share():
    d = doc()
    cs = C.decode(contacts_realistic())
    p = share.export(d, channels=[1], talk_groups=[d["talk_groups"][0]["index"]], zones=[d["zones"][1]["name"]], contacts=cs[:1])
    got = roundtrip(p)
    assert set(got) == {"v", "ch", "tg", "zn", "ct"}
    t = doc()
    rep = share.import_all(t, got)
    assert rep["zones"] and len(rep["channels"]) >= 1


@pytest.mark.parametrize("bad", [
    {"v": 2}, {"v": 2, "ch": []}, {"v": 2, "ch": [], "extra": 1, "tg": [{"name": "a", "id": 1, "type": "group"}]},
    {"v": 2, "tg": "x"}, {"v": 3, "ch": [{}]},
    {"v": 2, "zn": [{"name": "Z", "members": [0]}]},                              # member beyond the channel list
    {"v": 2, "ch": [{"name": "a"}], "zn": [{"name": "Z", "members": [True]}]},
    {"v": 2, "ch": [{"name": "a"}], "zn": [{"name": "Z", "members": [0], "x": 1}]},
    {"v": 2, "ct": [{"name": "a", "dmr_id": 1}] * 201},
    {"v": 2, "tg": [{"name": "a", "id": i, "type": "group"} for i in range(65)]},
])
def test_malformed_shares_are_rejected_on_decode(bad):
    with pytest.raises(PlanError):
        share.decode(share.encode(bad))


@pytest.mark.parametrize("tg", [
    {"name": "a", "id": "1", "type": "group"}, {"name": "a", "id": 1, "type": "bogus"}, {"name": "a", "id": 1},
    {"name": 5, "id": 1, "type": "group"}, {"name": "a", "id": 1, "type": "group", "x": 1}, {"name": "a", "id": True, "type": "group"},
])
def test_malformed_talk_groups_are_rejected_on_import(tg):
    with pytest.raises(PlanError):
        share.import_all(doc(), roundtrip({"v": 2, "tg": [tg]}))


@pytest.mark.parametrize("ct", [
    {"name": "a"}, {"dmr_id": 5}, {"name": "a", "dmr_id": "5"}, {"name": "a", "dmr_id": 5, "flag": 3},
    {"name": "a", "dmr_id": 5, "city": 3}, {"name": "", "dmr_id": 5}, {"name": "a", "dmr_id": 0},
])
def test_malformed_contacts_are_rejected_on_merge(ct):
    with pytest.raises((PlanError, C.ContactError)):
        C.merge_shared([], [ct])


def test_export_refuses_empty_and_oversize_selections():
    d = doc()
    with pytest.raises(PlanError):
        share.export(d)
    with pytest.raises(PlanError, match="at most"):
        share.export(d, talk_groups=[t["index"] for t in d["talk_groups"]] * 1, contacts=[{"name": f"n{i}", "dmr_id": i + 1} for i in range(201)])


def test_cli_export_import_everything(tmp_path):
    from dm32 import cli
    img = str(tmp_path / "a.img"); fresh().save(img)
    cfile = str(tmp_path / "c.bin"); open(cfile, "wb").write(contacts_realistic())
    codes = str(tmp_path / "codes.txt")
    import contextlib, io
    buf = io.StringIO()
    with contextlib.redirect_stdout(buf):
        cli.main(["share", "export", img, "--tg", "1", "--zones", "1", "--contacts-file", cfile, "--contact", "900001,TT"])
    open(codes, "w").write(buf.getvalue())
    out = str(tmp_path / "b.img"); cout = str(tmp_path / "c2.bin")
    empty = str(tmp_path / "empty.bin"); open(empty, "wb").write(b"\xff" * 4096)
    cli.main(["share", "import", img, "--file", codes, "-o", out, "--contacts", empty, "--contacts-out", cout])
    assert [c["dmr_id"] for c in C.decode(open(cout, "rb").read())] == [900001, 900002]
    d = Codeplug(__import__("dm32.image", fromlist=["Image"]).Image.load(out)).export()
    assert len(d["zones"]) == len(doc()["zones"]) + 1


def test_no_part_ends_with_a_space_and_every_chunk_size_roundtrips():
    d = doc()
    cs = C.decode(contacts_realistic())
    p = share.export(d, channels=[1, 2], talk_groups=[d["talk_groups"][0]["index"]], zones=[d["zones"][0]["name"]], contacts=cs)
    for size in range(40, 400, 7):
        codes = share.encode(p, size)
        for c in codes[:-1]:
            assert not c.endswith(" "), (size, c[-5:])
        assert share.decode(codes) == p
        assert share.decode([c + "\n" for c in codes]) == p          # line endings are ignored, spaces are kept
