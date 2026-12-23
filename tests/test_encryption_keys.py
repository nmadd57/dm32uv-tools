import json
import pytest
from dm32 import cli, ops
from dm32.codeplug import Codeplug, PlanError, EK_BLOCK, EK_BASE, EK_SIZE
from tests.test_dm32 import fresh

K256 = "5A4B3C2D1E0F5A4B3C2D1E0F9A8B7C6D5E4F9A8B7C6D5E4F0123456789ABCDEF"
K128 = "FEDCBA98765432100123456789ABCDEF"


def entry(img, n):
    o = EK_BASE + (n - 1) * EK_SIZE
    return bytes(img.page(EK_BLOCK)[o:o + EK_SIZE])


def test_the_fictional_image_has_three_keys_and_the_decoded_form_carries_no_key_bytes():
    cp = Codeplug(fresh())
    keys = cp.decode_encryption_keys()["keys"]
    assert [(k["name"], k["type"], k["has_key"]) for k in keys] == [("Net Alpha", "aes256", True), ("Net Beta", "aes128", True), ("Legacy", "arc4", True)]
    assert keys[0]["fingerprint"] and keys[1]["fingerprint"] and keys[2]["fingerprint"] is None      # a weak key never gets a fingerprint
    text = json.dumps(cp.export())
    for secret in ("A1B2C3D4E5F6", "00112233445566778899", "1F2E3D4C5B"):
        assert secret.lower() not in text.lower()


def test_the_vendor_software_byte_layouts_decode_and_reveal_as_observed():
    img = fresh(); p = img.page(EK_BLOCK)
    def put(n, name, typ, payload_at, payload):
        o = EK_BASE + (n - 1) * EK_SIZE
        p[o:o + EK_SIZE] = bytes(EK_SIZE); p[o] = n; p[o + 1:o + 1 + len(name)] = name.encode(); p[o + 0x0B] = typ
        p[o + payload_at:o + payload_at + len(payload)] = payload
    put(1, "A256", 4, 0x0C, bytes.fromhex("10 00 10 20 30 40 50 60 70 80 90 a0 b0 c0 d0 e0 f1 01 11 21 31 41 51 61 71 81 91 a1 b1 c1 d1 e1"))   # a full AES256 key
    put(2, "A256s", 4, 0x2C - 9, bytes.fromhex("01 ab cd ef 12 34 56 78 90"))          # a short AES256 key, right-aligned
    put(3, "A128s", 3, 0x1C - 3, bytes.fromhex("01 ab cd"))                              # a short AES128 key, right-aligned within 16 bytes
    put(4, "RC4", 2, 0x0C, bytes.fromhex("1c 0c 1c 2c 3c"))                              # ARC4, left-aligned
    put(5, "Cust", 1, 0x0C, bytes.fromhex("1d 0d 1d 2d 3d 4d 5d"))                       # custom, left-aligned
    cp = Codeplug(img)
    keys = cp.decode_encryption_keys()["keys"]
    assert [k["type"] for k in keys] == ["aes256", "aes256", "aes128", "arc4", "custom"] and all(k["has_key"] for k in keys)
    assert cp.reveal_encryption_key(1) == "10001020304050607080 90A0B0C0D0E0F1011121314151617181 91A1B1C1D1E1".replace(" ", "")
    assert cp.reveal_encryption_key(2) == "00" * 23 + "01ABCDEF1234567890"
    assert cp.reveal_encryption_key(3) == "00" * 13 + "01ABCD"
    assert cp.reveal_encryption_key(4) == "1C0C1C2C3C" and cp.reveal_encryption_key(5) == "1D0D1D2D3D4D5D"


def test_a_new_key_lands_where_the_vendor_software_puts_it_and_nothing_else_moves():
    img = fresh(); before = bytes(img.page(EK_BLOCK)); cp = Codeplug(img)
    doc = cp.export()
    doc["encryption_keys"]["keys"].append({"name": "Net Gamma", "type": "aes128", "key": K128})
    cp.apply(doc)
    after = bytes(img.page(EK_BLOCK))
    o = EK_BASE + 3 * EK_SIZE
    assert after[o] == 4 and after[o + 1:o + 10] == b"Net Gamma" and after[o + 0x0B] == 3 and after[o + 0x0C:o + 0x1C] == bytes.fromhex(K128) and after[o + 0x1C:o + EK_SIZE] == bytes(16)
    changed = [i for i in range(len(after)) if after[i] != before[i]]
    assert min(changed) >= o and max(changed) < o + EK_SIZE


@pytest.mark.parametrize("typ,key,span", [("aes256", K256, 32), ("aes128", K128, 16), ("arc4", "A1B2C3D4E5", 5), ("custom", "0A1B2C3D4E5F60", 7)])
def test_every_type_writes_its_key_from_the_first_key_byte(typ, key, span):
    img = fresh(); cp = Codeplug(img); doc = cp.export()
    doc["encryption_keys"]["keys"][2].update({"type": typ, "key": key})
    cp.apply(doc)
    e = entry(img, 3)
    assert e[0x0C:0x0C + span] == bytes.fromhex(key) and e[0x0C + span:] == bytes(0x2C - 0x0C - span)
    assert Codeplug(img).reveal_encryption_key(3) == key.upper()


def test_changing_only_a_name_or_a_type_to_none_never_keeps_or_invents_key_bytes():
    img = fresh(); cp = Codeplug(img); doc = cp.export()
    old = entry(img, 1)
    doc["encryption_keys"]["keys"][0]["name"] = "Renamed"
    cp.apply(doc)
    e = entry(img, 1)
    assert e[0x0B:] == old[0x0B:] and e[1:11] == b"Renamed\0\0\0"
    doc = cp.export(); doc["encryption_keys"]["keys"][0]["type"] = "none"
    cp.apply(doc)
    e = entry(img, 1)
    assert e[0x0B] == 0 and e[0x0C:] == bytes(0x2C - 0x0C)


def test_removing_a_key_moves_the_later_keys_with_their_bytes_and_fixes_the_channels():
    img = fresh(); cp = Codeplug(img)
    key2, key3 = cp.reveal_encryption_key(2), cp.reveal_encryption_key(3)
    doc = cp.export()
    ops.remove_encryption_keys(doc, [1])
    assert all("key" not in e for e in doc["encryption_keys"]["keys"])             # moving never copies a key into the document
    cp.apply(doc)
    assert [k["name"] for k in cp.decode_encryption_keys()["keys"]] == ["Net Beta", "Legacy"]
    assert cp.reveal_encryption_key(1) == key2 and cp.reveal_encryption_key(2) == key3
    assert entry(img, 3) == bytes(EK_SIZE) and entry(img, 1)[0] == 1 and entry(img, 2)[0] == 2
    ch = {c["number"]: c for c in cp.decode_channels()}
    assert (ch[3]["encryption"], ch[3]["encryption_key"]) == (False, 0)            # it used the removed key
    assert (ch[4]["encryption"], ch[4]["encryption_key"]) == (True, 1)             # its key moved up
    assert cp.check() == []


def test_a_refused_edit_changes_nothing_and_unrelated_edits_leave_odd_slots_alone():
    img = fresh(); cp = Codeplug(img); before = bytes(img.raw)
    for bad in ({"keys": [{"name": "X", "type": "aes256", "key": "AB"}]}, {"keys": [{"name": "X", "type": "aes128"}]},
                {"keys": [{"name": "Net Alpha", "type": "none", "key": K128}]}):
        with pytest.raises(PlanError):
            cp.apply({"encryption_keys": bad})
        assert bytes(img.raw) == before
    p = img.page(EK_BLOCK)
    o = EK_BASE + 4 * EK_SIZE
    p[o:o + EK_SIZE] = bytes([0]) + b"\xff" * (EK_SIZE - 1)                       # an erased slot as real radios hold them
    p[EK_BASE + 3 * EK_SIZE + 0:EK_BASE + 3 * EK_SIZE + EK_SIZE] = bytes([4]) + b"Fifth".ljust(10, b"\0") + bytes([1]) + bytes.fromhex("D0D1D2D3D4D5D6") + bytes(25)
    snap = bytes(img.page(EK_BLOCK)); cp = Codeplug(img)
    doc = cp.export(); doc["encryption_keys"]["keys"][0]["name"] = "Alpha"
    cp.apply(doc)
    now = bytes(img.page(EK_BLOCK))
    assert now[o:o + EK_SIZE] == snap[o:o + EK_SIZE] and now[EK_BASE + 3 * EK_SIZE:o] == snap[EK_BASE + 3 * EK_SIZE:o]


def test_check_reports_a_channel_that_uses_a_key_slot_that_does_not_exist():
    img = fresh(); cp = Codeplug(img); doc = cp.export()
    doc["channels"][2]["encryption_key"] = 7
    cp.apply(doc)
    assert any("encryption key 7 does not exist" in p for p in cp.check())


def test_the_command_line_never_prints_key_bytes_except_for_reveal(tmp_path, capsys, monkeypatch):
    img = fresh(); src = tmp_path / "a.img"; img.save(str(src))
    cli.main(["keys", "show", str(src)])
    shown = capsys.readouterr().out
    assert "Net Alpha" in shown and "fingerprint" in shown and "A1B2C3D4" not in shown.upper()
    cli.main(["keys", "reveal", str(src), "3"])
    assert capsys.readouterr().out.strip() == "1F2E3D4C5B"
    kf = tmp_path / "k.txt"; kf.write_text("0A1B2C3D4E5F60\n")
    out = tmp_path / "b.img"
    cli.main(["keys", "set", str(src), "--add", "Old net", "--type", "custom", "--key-file", str(kf), "-o", str(out)])
    err = capsys.readouterr()
    assert "0A1B2C3D4E5F60" not in err.out + err.err
    cli.main(["keys", "reveal", str(out), "4"])
    assert capsys.readouterr().out.strip() == "0A1B2C3D4E5F60"
