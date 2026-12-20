import pytest
from dm32 import bands, cli, ops
from dm32.codeplug import Codeplug, PlanError
from tests.test_dm32 import fresh


def test_block_sets_only_the_flag_and_keeps_every_frequency():
    img = fresh(); cp = Codeplug(img)
    before = {c["number"]: (c["rx"], c["tx"]) for c in cp.decode_channels()}
    doc = cp.export()
    assert ops.block_transmit(doc, [3, 3, 5]) == 2
    cp.apply(doc)
    back = Codeplug(img).decode_channels()
    assert back[2]["forbid_tx"] is True and back[4]["forbid_tx"] is True and back[0]["forbid_tx"] is False
    assert {c["number"]: (c["rx"], c["tx"]) for c in back} == before          # nothing but the flag changed
    assert ops.block_transmit(Codeplug(img).export(), [3]) == 0               # already blocked


def test_global_block_then_manual_allows():
    img = fresh(); cp = Codeplug(img)
    doc = cp.export()
    n = ops.block_transmit(doc)                                                # every channel
    assert n <= len(doc["channels"]) and all(c["forbid_tx"] is True for c in doc["channels"])
    assert ops.allow_transmit(doc, [2, 7]) == 2
    cp.apply(doc)
    flags = [c["forbid_tx"] for c in Codeplug(img).decode_channels()]
    assert flags[1] is False and flags[6] is False and flags.count(False) == 2
    ops.allow_transmit(doc)                                                    # allow everything again
    assert all(c["forbid_tx"] is False for c in doc["channels"])


def test_unknown_channels_are_refused_before_anything_changes():
    doc = Codeplug(fresh()).export()
    snap = [dict(c) for c in doc["channels"]]
    for fn in (ops.block_transmit, ops.allow_transmit):
        for bad in ([1, 9999], ["x"], [True], [0]):
            with pytest.raises(PlanError):
                fn(doc, bad)
    assert doc["channels"] == snap


def test_cli_block_and_allow(tmp_path):
    src = tmp_path / "in.img"; fresh().save(str(src)); dst = tmp_path / "out.img"; mid = tmp_path / "mid.img"
    load = lambda p: Codeplug(cli.load(str(p))).decode_channels()
    cli.main(["ch", "block-tx", str(src), "1-2", "-o", str(dst)])
    ch = load(dst)
    assert ch[0]["forbid_tx"] is True and ch[1]["forbid_tx"] is True and ch[2]["forbid_tx"] is False and ch[0]["tx"] is not None
    cli.main(["ch", "block-tx", str(src), "--all", "-o", str(mid)])
    assert all(c["forbid_tx"] for c in load(mid))
    cli.main(["ch", "allow-tx", str(mid), "3", "-o", str(dst)])
    flags = [c["forbid_tx"] for c in load(dst)]
    assert flags[2] is False and flags.count(False) == 1
    cli.main(["ch", "block-tx", str(src), "--zone", "OPS", "-o", str(dst)])
    assert all(c["forbid_tx"] for c in load(dst)[:5])
    for bad in (["ch", "block-tx", str(src)], ["ch", "block-tx", str(src), "1", "--all"], ["ch", "allow-tx", str(src), "1", "--zone", "OPS"]):
        with pytest.raises(SystemExit):
            cli.main(bad)
