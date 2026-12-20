import pytest
from dm32 import cli
from dm32.codeplug import Codeplug, PlanError, QT_BLOCK
from dm32.codec import CodecError
from dm32.image import Image
from tests.test_dm32 import fresh


def factory_style(texts, header=b"\x00" * 15):
    """A message block laid out the way a factory radio stores it: count, 15 header bytes, then
    129-byte slots (status byte = character count, text NUL padded)."""
    img = fresh()
    p = img.page(QT_BLOCK, create=True)
    p[:] = bytes(0x1000)
    p[0] = len(texts)
    p[1:16] = header
    for i, t in enumerate(texts, 1):
        o = i * 0x81 - 0x71
        p[o] = len(t)
        p[o + 1:o + 1 + len(t)] = t.encode()
    p[0xFFF] = QT_BLOCK
    return img


def msgs(img):
    return [m["text"] for m in Codeplug(img).decode_quick_messages()]


def test_decodes_the_factory_layout():
    assert msgs(factory_style(["How are you?", "Nice to meet you"])) == ["How are you?", "Nice to meet you"]


def test_decodes_the_other_two_fill_conventions():
    img = factory_style(["Hello"])
    p = img.page(QT_BLOCK)
    p[0x11 + 5:0x91] = b"\x00" + b"\xff" * 122          # vendor software: NUL then 0xFF fill
    assert msgs(img) == ["Hello"]
    p[0x11 + 5:0x91] = b"\xff" * 123                    # other writers: 0xFF fill only
    assert msgs(img) == ["Hello"]


def test_slot_geometry_matches_the_spec():
    cp = Codeplug(fresh())
    assert cp._qt_slot(1) == 0x10 and cp._qt_slot(2) == 0x91 and cp._qt_slot(20) == 0x9A3


def test_unchanged_list_changes_nothing():
    img = factory_style(["One", "Two", "Three"], header=b"\xaa" * 15)
    before = bytes(img.page(QT_BLOCK))
    cp = Codeplug(img)
    cp.apply_quick_messages(cp.decode_quick_messages())
    assert bytes(img.page(QT_BLOCK)) == before


def test_add_writes_status_text_and_count_and_keeps_the_header():
    img = factory_style(["One"], header=b"\xaa" * 15)
    cp = Codeplug(img)
    cp.apply_quick_messages([{"index": 1, "text": "One"}, {"index": 2, "text": "Running late"}])
    p = img.page(QT_BLOCK)
    assert p[0] == 2 and bytes(p[1:16]) == b"\xaa" * 15
    assert p[0x91] == 12 and bytes(p[0x92:0x92 + 12]) == b"Running late" and set(p[0x92 + 12:0x111]) == {0}


def test_shorter_text_leaves_no_stale_bytes():
    img = factory_style(["A fairly long message here"])
    cp = Codeplug(img)
    cp.apply_quick_messages([{"index": 1, "text": "Short"}])
    p = img.page(QT_BLOCK)
    assert p[0x10] == 5 and bytes(p[0x11:0x16]) == b"Short" and set(p[0x16:0x91]) == {0}


def test_remove_moves_later_slots_up_and_clears_the_last():
    img = factory_style(["One", "Two", "Three"])
    cp = Codeplug(img)
    cp.apply_quick_messages([{"index": 1, "text": "One"}, {"index": 2, "text": "Three"}])
    assert msgs(img) == ["One", "Three"]
    p = img.page(QT_BLOCK)
    assert p[0] == 2 and set(p[0x112:0x112 + 0x81]) == {0}


def test_a_message_hidden_past_the_count_is_cleared_on_write():
    img = factory_style(["One"])
    p = img.page(QT_BLOCK)
    o = 3 * 0x81 - 0x71
    p[o] = 4; p[o + 1:o + 5] = b"Ghost"[:4]
    cp = Codeplug(img)
    cp.apply_quick_messages([{"index": 1, "text": "One"}, {"index": 2, "text": "Two"}])
    assert set(p[o:o + 0x81]) == {0}


def test_all_twenty_slots_fit_and_127_characters_are_allowed():
    img = factory_style([])
    cp = Codeplug(img)
    items = [{"index": i, "text": "x" * 127 if i == 20 else f"Message {i}"} for i in range(1, 21)]
    cp.apply_quick_messages(items)
    assert Codeplug(img).decode_quick_messages() == items
    assert img.page(QT_BLOCK)[0x9A3] == 127


@pytest.mark.parametrize("items, why", [
    ([{"index": i, "text": "m"} for i in range(1, 22)], "slot"),
    ([{"index": 1, "text": "x" * 128}], "max 127"),
    ([{"index": 1, "text": "caf\u00e9"}], "ASCII"),
    ([{"index": 1, "text": "ok"}, {"index": 3, "text": "gap"}], "no gaps"),
    ([{"index": 1, "text": "a"}, {"index": 1, "text": "b"}], "duplicate"),
    ([{"index": 1, "text": ""}], "empty"),
    ([{"index": 1, "text": " padded"}], "spaces"),
    ([{"index": 0, "text": "zero"}], "slot"),
    ([{"index": 1, "text": "x", "extra": 1}], "unknown"),
])
def test_bad_input_is_rejected_without_touching_the_image(items, why):
    img = factory_style(["Keep"])
    before = bytes(img.page(QT_BLOCK))
    with pytest.raises((PlanError, CodecError)):
        Codeplug(img).apply_quick_messages(items)
    assert bytes(img.page(QT_BLOCK)) == before


def test_cli_add_set_rm_round_trip(tmp_path, capsys):
    a, b, c = (str(tmp_path / n) for n in ("a.img", "b.img", "c.img"))
    factory_style(["One", "Two"]).save(a)
    cli.main(["qt", "add", a, "Three", "-o", b])
    cli.main(["qt", "set", b, "2", "Second", "-o", c])
    cli.main(["qt", "rm", c, "1", "-o", a])
    capsys.readouterr()
    cli.main(["qt", "ls", a])
    assert capsys.readouterr().out.split("\n")[:2] == [" 1  Second", " 2  Three"]


def test_cli_dry_run_writes_nothing(tmp_path):
    a = str(tmp_path / "a.img")
    factory_style(["One"]).save(a)
    before = open(a, "rb").read()
    cli.main(["qt", "add", a, "Two"])
    assert open(a, "rb").read() == before


def test_the_block_is_on_the_writable_list_and_calibration_still_is_not():
    assert QT_BLOCK in cli.WRITABLE and 0x02 not in cli.WRITABLE
