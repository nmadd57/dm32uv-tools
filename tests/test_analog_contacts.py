"""Analog Contacts (the analog quick-call list in block 0x06): layout confirmed against the vendor software's saved files,
refusals, atomicity."""
import os
import subprocess
import sys

import pytest

from dm32.codeplug import AC_BASE, AC_BLOCK, AC_COUNT, AC_ID_MAX, AC_MAX, AC_SIZE, Codeplug, PlanError
from dm32.image import Image

HERE = os.path.dirname(__file__)
SYN = os.path.join(HERE, "..", "vectors", "synthetic.img")


def blank():
    """The list as the vendor software creates it: one contact, "AContacts 1" with ID 1, and the rest 0xFF (the fictional image reset)."""
    c = Codeplug(Image.load(SYN))
    p = c.img.page(AC_BLOCK)
    p[AC_COUNT:0xA00] = b"\xff" * (0xA00 - AC_COUNT)
    p[AC_COUNT] = 1
    p[AC_BASE:AC_BASE + 32] = b"AContacts 1\x00\xff\xff\xff\xff" + bytes([1]) + b"\xff" * 15
    return c


def page(c):
    return bytes(c.img.page(AC_BLOCK))


def edit(c, contacts):
    c.apply_analog_contacts({"contacts": contacts})
    return c


def diff(a, b):
    return {i: (a[i], b[i]) for i in range(len(a)) if a[i] != b[i]}


def entry(p, i):
    return p[AC_BASE + i * AC_SIZE:AC_BASE + (i + 1) * AC_SIZE]


def test_default_decodes_to_the_vendor_default():
    assert blank().decode_analog_contacts() == {"contacts": [{"name": "AContacts 1", "id": 1}]}


def test_vendor_session_bytes_decode():
    # the vendor software's six-contact session: names cut to 16 characters, IDs of one to five digits, one decimal digit per byte
    c = blank()
    p = c.img.page(AC_BLOCK)
    p[AC_COUNT] = 6
    rows = [(b"Zed\x00tacts 1\x00\xff\xff\xff\xff", "07 ff ff ff ff"), (b"ABCDEFGHIJKLMNOP", "01 02 03 04 05"), (b"ZYXWVUTSRQPONMLK", "09 08 07 06 05"),
            (b"AContacts 4\x00\xff\xff\xff\xff", "01 ff ff ff ff"), (b"AContacts 5\x00\xff\xff\xff\xff", "09 09 09 09 09"), (b"AContacts 6\x00\xff\xff\xff\xff", "06 05 05 03 05")]
    for i, (name, ident) in enumerate(rows):
        o = AC_BASE + i * AC_SIZE
        p[o:o + 21] = name + bytes.fromhex(ident.replace(" ", ""))
    assert c.decode_analog_contacts()["contacts"] == [
        {"name": "Zed", "id": 7}, {"name": "ABCDEFGHIJKLMNOP", "id": 12345}, {"name": "ZYXWVUTSRQPONMLK", "id": 98765},
        {"name": "AContacts 4", "id": 1}, {"name": "AContacts 5", "id": 99999}, {"name": "AContacts 6", "id": 65535}]


def test_a_new_contact_writes_the_layout_the_vendor_software_uses():
    c = blank()
    before = page(c)
    edit(c, [{"name": "AContacts 1", "id": 1}, {"name": "Unit 7", "id": 12345}])
    d = diff(before, page(c))
    o = AC_BASE + AC_SIZE
    assert d[AC_COUNT] == (1, 2)
    assert page(c)[o:o + 21] == b"Unit 7" + bytes(10) + bytes([1, 2, 3, 4, 5])
    assert set(d) <= {AC_COUNT, *range(o, o + 21)}          # nothing past the ID digits is written


def test_id_limits():
    for good in (1, 99999, 65535, 100):
        edit(blank(), [{"name": "A", "id": good}])
    for bad in (0, -1, 100000, 1.5, "5", None, True, False):
        c = blank()
        before = page(c)
        with pytest.raises(PlanError):
            edit(c, [{"name": "A", "id": bad}])
        assert page(c) == before


def test_name_rules():
    for good in ("A", "x" * 16, "A B,-z", " lead"):
        edit(blank(), [{"name": good, "id": 1}])
    for bad in ("", "x" * 17, "é", "tab\t", None, 5):
        c = blank()
        before = page(c)
        with pytest.raises(PlanError):
            edit(c, [{"name": bad, "id": 1}])
        assert page(c) == before


def test_names_and_ids_must_be_unique():
    for rows in ([{"name": "A", "id": 1}, {"name": "A", "id": 2}], [{"name": "A", "id": 1}, {"name": "B", "id": 1}]):
        c = blank()
        before = page(c)
        with pytest.raises(PlanError):
            edit(c, rows)
        assert page(c) == before


def test_count_limits():
    edit(blank(), [{"name": f"C{i}", "id": i + 1} for i in range(AC_MAX)])
    for rows in ([], [{"name": f"C{i}", "id": i + 1} for i in range(AC_MAX + 1)]):
        c = blank()
        before = page(c)
        with pytest.raises(PlanError):
            edit(c, rows)
        assert page(c) == before


def test_removing_a_contact_shifts_the_rest_up_and_blanks_the_vacated_entry():
    c = Codeplug(Image.load(SYN))
    rows = c.decode_analog_contacts()["contacts"]
    p = c.img.page(AC_BLOCK)
    p[AC_BASE + 4 * AC_SIZE + 21:AC_BASE + 5 * AC_SIZE] = b"\x00" * 11          # the radio keeps zeros in the unused tail
    tail = bytes(entry(page(c), 3)[21:])
    edit(c, [rows[0], rows[2], rows[3]])
    q = page(c)
    assert c.decode_analog_contacts()["contacts"] == [rows[0], rows[2], rows[3]]
    assert q[AC_COUNT] == 3 and entry(q, 3)[:21] == b"\xff" * 21 and entry(q, 3)[21:] == tail


def test_an_edit_leaves_every_other_byte_alone():
    c = Codeplug(Image.load(SYN))
    before = page(c)
    rows = c.decode_analog_contacts()["contacts"]
    rows[1] = {"name": "Seven", "id": 700}
    edit(c, rows)
    d = diff(before, page(c))
    o = AC_BASE + AC_SIZE
    assert set(d) <= set(range(o, o + 21))
    assert c.decode_analog_contacts()["contacts"][1] == {"name": "Seven", "id": 700}


def test_an_unchanged_list_writes_nothing_and_odd_stored_ids_survive():
    c = Codeplug(Image.load(SYN))
    p = c.img.page(AC_BLOCK)
    o = AC_BASE + AC_SIZE
    p[o + 16:o + 21] = bytes([0, 0, 0, 0, 0])                       # zero digits: not a value the vendor software writes
    x = c.decode_analog_contacts()
    assert x["contacts"][1]["id"] == "raw:0000000000"
    before = page(c)
    c.apply_analog_contacts(x)
    assert page(c) == before
    x["contacts"][0]["name"] = "Renamed"                            # an unrelated edit keeps the odd value
    c.apply_analog_contacts(x)
    assert entry(page(c), 1)[16:21] == bytes(5)
    x["contacts"][1]["id"] = 8                                      # changing it validates and writes
    c.apply_analog_contacts(x)
    assert entry(page(c), 1)[16:21] == bytes([8]) + b"\xff" * 4


def test_unprogrammed_count_reads_as_empty():
    c = blank()
    c.img.page(AC_BLOCK)[AC_COUNT] = 0xFF
    assert c.decode_analog_contacts() == {"contacts": []}


def test_unknown_fields_are_refused_and_an_empty_doc_does_nothing():
    c = blank()
    before = page(c)
    with pytest.raises(PlanError):
        c.apply_analog_contacts({"contacts": [], "extra": 1})
    with pytest.raises(PlanError):
        c.apply_analog_contacts({"contacts": [{"name": "A", "id": 1, "x": 2}]})
    c.apply_analog_contacts({})
    assert page(c) == before


def test_a_refused_edit_part_way_changes_nothing():
    c = blank()
    before = page(c)
    with pytest.raises(PlanError):
        edit(c, [{"name": "AContacts 1", "id": 1}, {"name": "Good", "id": 2}, {"name": "Bad", "id": 0}])
    assert page(c) == before


def test_export_and_apply_round_trip():
    c = Codeplug(Image.load(SYN))
    doc = c.export()
    assert doc["analog_contacts"]["contacts"][2] == {"name": "Everyone", "id": AC_ID_MAX}
    before = page(c)
    c.apply(doc)
    assert page(c) == before


def test_cli_show_and_dry_run_set(tmp_path):
    run = lambda *a: subprocess.run([sys.executable, "-m", "dm32", *a], capture_output=True, text=True, cwd=os.path.join(HERE, ".."))
    r = run("analog-contacts", "show", SYN)
    assert r.returncode == 0 and "Dispatch" in r.stdout and "99999" in r.stdout
    assert run("analog-contacts", "set", SYN, "--contact", "1=Zed,7").returncode != 0      # id 7 belongs to Unit 7
    out = tmp_path / "o.img"
    r = run("analog-contacts", "set", SYN, "--contact", "5=Spare,42", "--contact-rm", "2", "-o", str(out))
    assert r.returncode == 0
    y = Codeplug(Image.load(str(out))).decode_analog_contacts()
    assert [e["name"] for e in y["contacts"]] == ["Dispatch", "Everyone", "Night shift", "Spare"]
