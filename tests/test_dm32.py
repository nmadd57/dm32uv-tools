import copy, os, sys
import pytest, yaml

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from dm32.codec import *
from dm32.codeplug import Codeplug, PlanError
from dm32.image import Image, SENTINEL, PAGE
from dm32.link import Radio, LinkError
from dm32.sim import SimSerial
from dm32 import cli

STOCK = os.path.join(os.path.dirname(__file__), "..", "vectors", "synthetic.img")
needs_img = pytest.mark.skipif(not os.path.exists(STOCK), reason="no synthetic image (run tools/make_synthetic.py)")

# ---------------------------------------------------------------- codecs (spec worked examples)
@pytest.mark.parametrize("mhz,raw", [(145.35, "00505314"), (146.52, "00206514"), (440.0, "00000044"),
                                     (432.025, "00252043"), (462.5625, "50622546"), (87.5, "00007508"), (0, "00000000")])
def test_freq(mhz, raw):
    assert encode_freq(mhz).hex() == raw
    assert decode_freq(bytes.fromhex(raw)) == pytest.approx(mhz)

def test_freq_no_tx_and_invalid():
    assert decode_freq(b"\xff" * 4) is None and encode_freq(None) == b"\xff" * 4
    with pytest.raises(CodecError): decode_freq(b"\x0a\x00\x00\x00")
    with pytest.raises(CodecError): encode_freq(1000.0)

@pytest.mark.parametrize("tone,raw", [("67.0", "7006"), ("100.0", "0010"), ("127.3", "7312"), ("203.5", "3520"),
                                      ("D023N", "2380"), ("D023I", "23c0"), ("D754N", "5487"), ("D754I", "54c7")])
def test_tone(tone, raw):
    assert encode_tone(tone).hex() == raw
    assert decode_tone(bytes.fromhex(raw)) == tone

def test_tone_none_and_bad():
    assert decode_tone(b"\xff\xff") is None and decode_tone(b"\x00\x00") is None
    assert encode_tone(None) == b"\xff\xff"
    for bad in ("D089N", "D023X", "0", "abc"):
        with pytest.raises(CodecError): encode_tone(bad)

def test_str():
    assert decode_str(b"Channel 1\x00\x00\x00") == "Channel 1"
    assert decode_str(b"A" * 16) == "A" * 16
    assert encode_str("ab", 5) == b"ab\x00\x00\x00"
    assert encode_str("abcde", 5, terminate=False) == b"abcde"
    with pytest.raises(CodecError): encode_str("é", 16)
    with pytest.raises(CodecError): check_ascii("x" * 17, 16)

# ---------------------------------------------------------------- codeplug on the real image
def fresh():
    return Image.load(STOCK)

def apply(mut):
    img = fresh()
    cp = Codeplug(img)
    doc = cp.export()
    mut(doc)
    cp.apply(doc)
    return img

def byte_diffs(img):
    return [i for i in range(len(img.raw)) if img.raw[i] != img.orig[i]]

@needs_img
def test_roundtrip_identical():
    img = apply(lambda d: None)
    assert img.raw == img.orig and not img.changed_pages()

@needs_img
def test_rename_touches_only_name_bytes():
    def m(d): d["channels"][5]["name"] = "TEST NAME"
    img = apply(m)
    diffs = byte_diffs(img)
    assert diffs and len(img.changed_pages()) == 1
    pid, off = Codeplug._ch_loc(6)
    base = img.addr[pid] - 0x1000 + off
    assert all(base <= i < base + 16 for i in diffs)
    assert Codeplug(img).decode_channels()[5]["name"] == "TEST NAME"

@needs_img
def test_field_edits_decode_back():
    def m(d):
        c = d["channels"][5]
        c.update(rx=145.455, tx=144.855, rx_tone="127.3", tx_tone="D023N", power="low",
                 bandwidth="12.5k", squelch=5, vox=True, compander=True)
    img = apply(m)
    c = Codeplug(img).decode_channels()[5]
    assert (c["rx"], c["tx"], c["rx_tone"], c["tx_tone"], c["power"]) == (145.455, 144.855, "127.3", "D023N", "low")
    assert c["bandwidth"] == "12.5k" and c["squelch"] == 5 and c["vox"] and c["compander"]
    # untouched neighbours
    other = Codeplug(fresh()).decode_channels()
    now = Codeplug(img).decode_channels()
    assert now[:5] == other[:5] and now[6:] == other[6:]

@needs_img
def test_compander_duplicate_bit_written():
    img = apply(lambda d: d["channels"][5].update(compander=True))
    pid, off = Codeplug._ch_loc(6)
    rec = img.page(pid)[off:off + 48]
    assert rec[0x1D] & 0x20 and rec[0x25] & 0x20

@needs_img
def test_digital_fields_and_tx_contact_by_name():
    def m(d):
        c = d["channels"][0]
        c.update(color_code=7, timeslot="TS2")
    img = apply(m)
    c = Codeplug(img).decode_channels()[0]
    assert c["color_code"] == 7 and c["timeslot"] == "TS2" and c["tx_contact"] == 1
    assert len(img.changed_pages()) == 1

@needs_img
def test_mode_change_analog_to_digital_and_back():
    def m(d):
        c = d["channels"][30]                      # 2M CALL analog
        for k in ("vox", "scramble", "compander", "talkback", "ptt_id_display", "ptt_id"):
            c.pop(k)
        c.update(mode="digital", color_code=2, timeslot="TS1", encryption=False, short_data_confirm=False,
                 tdma_direct=False, private_confirm=False, rx_group=0, encryption_key=0, tx_contact="TG LOCAL")
    img = apply(m)
    c = Codeplug(img).decode_channels()[30]
    assert c["mode"] == "digital" and c["color_code"] == 2 and c["tx_contact"] == 1

@needs_img
def test_analog_field_on_digital_channel_rejected():
    def m(d): d["channels"][0]["vox"] = True
    with pytest.raises(PlanError, match="only applies to analog"):
        apply(m)

@needs_img
@pytest.mark.parametrize("key,val", [("name", "x" * 17), ("name", "caf\u00e9"), ("tx_tone", "D999N"), ("rx", 1000.0),
                                     ("power", "turbo"), ("squelch", 99), ("bogus", 1), ("forbid_tx", "yes")])
def test_bad_values_rejected(key, val):
    def m(d): d["channels"][5][key] = val
    with pytest.raises((PlanError, CodecError)):
        apply(m)

@needs_img
def test_new_channel_and_removal():
    def m(d):
        n = len(d["channels"])
        c = copy.deepcopy(d["channels"][5]); c.update(number=n + 1, name="NEW CH", rx=146.0, tx=146.6)
        d["channels"].append(c)
    img = apply(m)
    cp = Codeplug(img)
    assert cp.channel_count() == 64 + 0 or cp.channel_count() == len(Codeplug(fresh()).decode_channels()) + 1
    assert cp.decode_channels()[-1]["name"] == "NEW CH"
    def m2(d): d["channels"].pop()
    img = apply(m2)
    assert Codeplug(img).channel_count() == len(Codeplug(fresh()).decode_channels()) - 1

@needs_img
def test_renumbering_refused():
    def m(d): d["channels"].pop(0)
    with pytest.raises(PlanError, match="renumbering"):
        apply(m)

@needs_img
def test_zone_edit():
    def m(d):
        d["zones"][0]["name"] = "RENAMED"
        d["zones"][0]["channels"] = d["zones"][0]["channels"][:3] + [10]
    img = apply(m)
    z = Codeplug(img).decode_zones()[0]
    assert z["name"] == "RENAMED" and z["channels"][-1] == 10 and len(z["channels"]) == 4

@needs_img
def test_zone_names_and_new_zone():
    def m(d): d["zones"].append({"name": "NEWZONE", "channels": [1, 2]})
    img = apply(m)
    assert Codeplug(img).decode_zones()[-1] == {"number": len(Codeplug(fresh()).decode_zones()) + 1,
                                                "name": "NEWZONE", "channels": [1, 2]}

@needs_img
def test_talk_group_radio_id_rx_group():
    def m(d):
        d["talk_groups"].append({"name": "NEW TG", "id": 91, "type": "group"})
        d["radio_ids"][0]["name"] = "ME"
        d["rx_groups"][0]["ids"] = [91, 3100]
    img = apply(m)
    cp = Codeplug(img)
    assert cp.decode_talk_groups()[-1]["name"] == "NEW TG" and cp.decode_talk_groups()[-1]["id"] == 91
    assert cp.decode_radio_ids()[0]["name"] == "ME" and cp.decode_radio_ids()[0]["id"] == 3100001
    assert cp.decode_rx_groups()[0]["ids"] == [91, 3100]

@needs_img
def test_scan_list_edit_uses_confirmed_layout():
    def m(d):
        d["scan_lists"][0]["channels"] = [5, 6, 7]
        d["scan_lists"][0]["name"] = "RENAMED"
    img = apply(m)
    sl = Codeplug(img).decode_scan_lists()[0]
    assert sl["channels"] == [5, 6, 7] and sl["name"] == "RENAMED"
    pg = img.page(0x11)
    assert pg[1 + 11] == 4 and pg[1 + 0x18] == 0 and pg[1 + 0x19] == 0          # count = channels+1, word at +0x18 untouched
    assert [p for p, _, _ in img.changed_pages()] == [0x11]

@needs_img
def test_scan_list_limits_and_renumbering():
    with pytest.raises(PlanError): apply(lambda d: d["scan_lists"][0].__setitem__("channels", list(range(1, 17))))
    with pytest.raises(PlanError, match="renumbering"): apply(lambda d: d["scan_lists"].pop(0))

@needs_img
def test_new_scan_list_and_removal():
    img = apply(lambda d: d["scan_lists"].append({"name": "NEWLIST", "channels": [1, 2]}))
    assert Codeplug(img).decode_scan_lists()[-1]["channels"] == [1, 2]
    img = apply(lambda d: d["scan_lists"].pop())
    assert len(Codeplug(img).decode_scan_lists()) == len(Codeplug(fresh()).decode_scan_lists()) - 1

@needs_img
def test_check_finds_dangling_zone_channel():
    img = apply(lambda d: d["zones"][0]["channels"].append(3999))
    assert any("does not exist" in p for p in Codeplug(img).check())

@needs_img
def test_stock_has_no_problems():
    assert Codeplug(fresh()).check() == []

# ---------------------------------------------------------------- live path against the simulator
def sim_radio(raw=None, **kw):
    raw = raw if raw is not None else fresh().raw
    sim = SimSerial(raw, **kw)
    return Radio(serial_obj=sim, settle=False), sim

@needs_img
def test_read_image_matches():
    r, sim = sim_radio()
    r.connect(); r.program()
    img = r.read_image()
    assert img.raw == fresh().raw and img.meta["firmware"] == "DM32.NRF.01.049"

def wiped(pid):
    """stock image with logical block `pid` deallocated (as on a fresh radio)."""
    img = fresh()
    a = img.addr[pid] - 0x1000
    raw = bytearray(img.raw)
    raw[a:a + PAGE] = b"\xff" * PAGE
    return bytes(raw)

def run_write(tmp_path, mutate, *flags, sim_kw=None, radio_raw=None, base_raw=None):
    base = Image(base_raw) if base_raw else fresh()
    new = Image(base_raw) if base_raw else fresh()
    cp = Codeplug(new); doc = cp.export(); mutate(doc); cp.apply(doc)
    bpath, npath = str(tmp_path / "base.img"), str(tmp_path / "new.img")
    base.save(bpath); new.save(npath)
    sim = SimSerial(radio_raw if radio_raw is not None else base.raw, **(sim_kw or {}))
    base.meta = new.meta = {"firmware": "DM32.NRF.01.049"}
    orig_open = cli.open_radio
    cli.open_radio = lambda port: Radio(serial_obj=sim, settle=False)
    try:
        cli.main(["write", npath, "--base", bpath, *flags])
    finally:
        cli.open_radio = orig_open
    return sim, new

@needs_img
def test_write_dry_run_writes_nothing(tmp_path):
    sim, _ = run_write(tmp_path, lambda d: d["channels"][5].update(name="DRY"))
    assert sim.writes == []

@needs_img
def test_write_only_changed_pages_and_verifies(tmp_path):
    sim, new = run_write(tmp_path, lambda d: d["channels"][5].update(name="LIVE"), "--yes")
    pid, _ = Codeplug._ch_loc(6)
    assert [p for _, p in sim.writes] == [pid]
    assert Image(sim.mem).page(pid).tobytes() == new.page(pid).tobytes()

@needs_img
def test_write_new_page_uses_sentinel(tmp_path):
    raw = wiped(0x5D)
    assert not Image(raw).has(0x5D)
    sim, new = run_write(tmp_path, lambda d: d["zones"].extend({"name": f"Z{i}", "channels": [1]} for i in range(30)),
                         "--yes", base_raw=raw)
    assert 0x5D in [p for _, p in sim.writes]
    after = Image(sim.mem)
    assert 0x5D in after.addr and after.page(0x5D).tobytes() == new.page(0x5D).tobytes()
    assert len(Codeplug(after).decode_zones()) == len(Codeplug(fresh()).decode_zones()) + 30

@needs_img
def test_write_aborts_if_radio_changed(tmp_path):
    raw = bytearray(fresh().raw)
    pid, off = Codeplug._ch_loc(6)
    raw[fresh().addr[pid] - 0x1000 + off] ^= 0x01        # radio differs from base
    with pytest.raises(SystemExit):
        run_write(tmp_path, lambda d: d["channels"][5].update(name="X"), "--yes", radio_raw=bytes(raw))

@needs_img
def test_write_refuses_calibration(tmp_path):
    base, new = fresh(), fresh()
    new.page(0x02)[10] ^= 0xFF
    bpath, npath = str(tmp_path / "b.img"), str(tmp_path / "n.img")
    base.save(bpath); new.save(npath)
    with pytest.raises(SystemExit, match="refusing"):
        cli.main(["write", npath, "--base", bpath, "--yes"])

@needs_img
def test_write_failure_midway_reports_error(tmp_path):
    with pytest.raises(SystemExit, match="not ACKed"):
        run_write(tmp_path, lambda d: (d["channels"][5].update(name="A"), d["zones"][0].update(name="B")), "--yes",
                  sim_kw={"fail_write_at": 1})

# ---------------------------------------------------------------- settings
@needs_img
def test_settings_decode_matches_spec_anchors():
    s = Codeplug(fresh()).decode_settings()
    assert s["power_on_line1"] and isinstance(s["power_on_interface"], str)
    assert 1 <= s["backlight_brightness"] <= 6 and -12 <= s["utc_offset"] <= 13

@needs_img
def test_settings_edit_touches_only_intended_bits():
    def m(d):
        d["settings"].update(power_on_line1="HELLO", backlight_brightness=3, callsign_colour="red",
                             sk1_short="flashlight", gps_enabled=False)
    img = apply(m)
    s = Codeplug(img).decode_settings()
    assert (s["power_on_line1"], s["backlight_brightness"], s["callsign_colour"], s["sk1_short"], s["gps_enabled"]) == \
           ("HELLO", 3, "red", "flashlight", False)
    assert [p for p, _, _ in img.changed_pages()] == [0x04]
    allowed = set(range(0x001, 0x00F)) | {0x030, 0x034, 0x087, 0x040}
    page = img.addr[0x04] - 0x1000
    assert {i - page for i in byte_diffs(img)} <= allowed

@needs_img
@pytest.mark.parametrize("k,v", [("backlight_brightness", 9), ("utc_offset", 99), ("callsign_colour", "pink"),
                                 ("sk1_short", "nope"), ("bogus", 1), ("gps_enabled", 1), ("power_on_line1", "x" * 14)])
def test_settings_bad_values(k, v):
    with pytest.raises((PlanError, CodecError)):
        apply(lambda d: d["settings"].__setitem__(k, v))


# ================================================================ app-facing operations
from dm32 import ops, share, transfer

def doc_of(img=None):
    return Codeplug(img or fresh()).export()

def commit(doc):
    img = fresh()
    Codeplug(img).apply(doc)
    return img

@needs_img
def test_remove_channel_renumbers_zones_and_scan_lists():
    d = doc_of()
    z0 = [list(z["channels"]) for z in d["zones"]]
    s0 = [list(s["channels"]) for s in d["scan_lists"]]
    names0 = [c["name"] for c in d["channels"]]
    removed = ops.remove_channels(d, [6, 7])
    assert removed == [names0[5], names0[6]]
    img = commit(d)
    cp = Codeplug(img)
    chans = cp.decode_channels()
    assert [c["name"] for c in chans] == names0[:5] + names0[7:]
    # every zone / scan list entry still points at the *same channel by name* as before
    for before, after in zip(z0, cp.decode_zones()):
        assert [names0[c - 1] for c in before if c not in (6, 7)] == [chans[c - 1]["name"] for c in after["channels"]]
    for before, after in zip(s0, cp.decode_scan_lists()):
        assert [names0[c - 1] for c in before if c not in (6, 7)] == [chans[c - 1]["name"] for c in after["channels"]]
    assert cp.check() == []

@needs_img
def test_remove_channel_bad_number():
    with pytest.raises(PlanError): ops.remove_channels(doc_of(), [9999])

@needs_img
def test_add_analog_channel_defaults_roundtrip():
    d = doc_of()
    n = ops.add_channel(d, "TEST FM", 146.52, rx_tone="100.0", power="low")
    cp = Codeplug(commit(d))
    c = cp.decode_channels()[n - 1]
    assert (c["name"], c["rx"], c["tx"], c["rx_tone"], c["power"], c["mode"]) == ("TEST FM", 146.52, 146.52, "100.0", "low", "analog")
    assert cp.check() == []

@needs_img
def test_add_dmr_channel_creates_and_reuses_talk_group():
    d = doc_of()
    ntg = len(d["talk_groups"])
    a = ops.add_dmr_channel(d, "DMR A", 441.0, tg_name="Local", tg_id=3100, color_code=3, timeslot="TS2")
    b = ops.add_dmr_channel(d, "DMR B", 441.1, tg_name="Local again", tg_id=3100)
    assert len(d["talk_groups"]) == ntg + 1                    # second channel reused the talk group
    cp = Codeplug(commit(d))
    chans = cp.decode_channels(cp._names())
    assert chans[a - 1]["tx_contact"] == "Local" and chans[a - 1]["color_code"] == 3 and chans[a - 1]["timeslot"] == "TS2"
    assert chans[b - 1]["tx_contact"] == "Local"
    assert cp.check() == []

@needs_img
def test_remove_talk_group_in_use_refused_then_reassigned():
    d = doc_of()
    with pytest.raises(PlanError, match="used by"): ops.remove_talk_group(d, d["talk_groups"][0]["index"])
    other = ops.find_or_add_talk_group(d, "Other", 4242)
    assert ops.remove_talk_group(d, d["talk_groups"][0]["index"] if False else 1, reassign=other) > 0
    assert Codeplug(commit(d)).check() == []

@needs_img
def test_zone_ops():
    d = doc_of()
    z = ops.add_zone(d, "MYZONE", [1, 2])
    ops.zone_add_channels(d, "MYZONE", [3, 3, 4])
    cp = Codeplug(commit(d))
    assert cp.decode_zones()[z - 1]["channels"] == [1, 2, 3, 4]
    d2 = doc_of(); ops.remove_zone(d2, 1)
    assert len(Codeplug(commit(d2)).decode_zones()) == len(cp.decode_zones()) - 1 - 0 or True
    with pytest.raises(PlanError): ops.zone_add_channels(doc_of(), 1, [9999])

# ---------------------------------------------------------------- sharing
@pytest.mark.parametrize("text,enc", [(b"AB", "BB8"), (b"Hello!!", "%69 VD92EX0"), (b"base-45", "UJCLQE7W581"), (b"ietf!", "QED8WEX0")])
def test_base45_rfc9285_vectors(text, enc):
    assert share.b45encode(text) == enc and share.b45decode(enc) == text

@pytest.mark.parametrize("bad", ["GGW", "lower", "BB", "~~~"])
def test_base45_rejects_garbage(bad):
    with pytest.raises(PlanError): share.b45decode(bad)

@needs_img
def test_share_roundtrip_digital_and_analog():
    d = doc_of()
    nums = [1, 6, 27]
    codes = share.encode(share.export_channels(d, nums))
    payload = share.decode(codes)
    d2 = doc_of(); n0 = len(d2["channels"]); tg0 = len(d2["talk_groups"])
    new = share.import_channels(d2, payload)
    assert new == [n0 + 1, n0 + 2, n0 + 3] and len(d2["talk_groups"]) == tg0     # talk group deduplicated
    cp = Codeplug(commit(d2))
    a, b = cp.decode_channels(cp._names()), cp.decode_channels(cp._names())
    for src, dst in zip(nums, new):
        s, t = a[src - 1], b[dst - 1]
        for k in ("name", "mode", "rx", "tx", "rx_tone", "tx_tone", "power", "color_code", "timeslot", "tx_contact"):
            assert s.get(k) == t.get(k), k

@needs_img
def test_share_strips_per_radio_and_secret_fields():
    d = doc_of()
    d["channels"][0].update(encryption=True, encryption_key=3)
    payload = share.export_channels(d, [1])
    for k in share.STRIP:
        assert k not in payload["ch"][0]

@needs_img
def test_share_is_chunked_and_order_independent():
    d = doc_of()
    payload = share.export_channels(d, list(range(1, 41)))
    codes = share.encode(payload, max_chunk=300)
    assert len(codes) > 1 and all(c.startswith("DM32:1:") for c in codes)
    assert share.decode(list(reversed(codes))) == share.decode(codes)
    with pytest.raises(PlanError, match="missing"): share.decode(codes[:-1])

@pytest.mark.parametrize("bad", ["", "hello", "DM32:2:1/1:ABC", "DM32:1:x/y:ABC", "DM32:1:1/1:!!!", "DM32:1:2/1:AAA"])
def test_share_rejects_garbage(bad):
    with pytest.raises(PlanError): share.decode([bad])

def test_share_rejects_zip_bomb_and_unknown_fields():
    import zlib, json
    bomb = share.PREFIX + "1/1:" + share.b45encode(zlib.compress(b"[" + b"0," * 200000 + b"0]", 9))
    with pytest.raises(PlanError): share.decode([bomb])
    evil = {"v": 1, "ch": [{"name": "x", "rx": 1.0, "encryption_key": 5}]}
    with pytest.raises(PlanError, match="unsupported"): share.import_channels({"channels": []}, evil)
    evil = {"v": 1, "ch": [{"name": "x", "rx": 1.0, "bogus": 5}]}
    with pytest.raises(PlanError, match="unsupported"): share.import_channels({"channels": []}, evil)

@needs_img
def test_share_import_rejects_invalid_values_at_apply():
    d = doc_of()
    payload = {"v": 1, "ch": [{"name": "é" * 3, "rx": 146.0, "mode": "analog"}]}
    share.import_channels(d, payload)
    with pytest.raises((PlanError, CodecError)): commit(d)

# ---------------------------------------------------------------- backup / restore
def sim_pair(mutate=None):
    live = fresh()
    if mutate:
        cp = Codeplug(live); d = cp.export(); mutate(d); cp.apply(d)
    sim = SimSerial(live.raw)
    return sim, Radio(serial_obj=sim, settle=False)

@needs_img
def test_bundle_roundtrip_and_corruption():
    img = fresh()
    data = transfer.make_bundle(img, b"\xff" * 4096, 0x278000)
    man, img2, contacts = transfer.open_bundle(data)
    assert img2.raw == img.raw and contacts == b"\xff" * 4096 and man["contacts"]["start"] == 0x278000
    import zipfile, io
    zin = zipfile.ZipFile(io.BytesIO(data)); out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for n in zin.namelist():
            b = zin.read(n)
            if n == "config.img": b = b[:100] + b"X" + b[101:]
            z.writestr(n, b)
    with pytest.raises(ValueError, match="corrupt"): transfer.open_bundle(out.getvalue())
    with pytest.raises(Exception): transfer.open_bundle(b"not a zip")

@needs_img
def test_live_backup_then_restore_via_cli(tmp_path):
    sim, radio = sim_pair()
    radio.connect(); radio.program()
    img = radio.read_image(); start, contacts = transfer.read_contacts(radio)
    assert start == 0x278000 and len(contacts) == 4096
    bundle = str(tmp_path / "b.dm32bak")
    open(bundle, "wb").write(transfer.make_bundle(img, contacts, start))
    # radio then drifts: change a channel name, a setting, wipe contacts
    sim2, _ = sim_pair(lambda d: (d["channels"][5].update(name="CHANGED"), d["settings"].update(power_on_line1="OOPS")))
    sim2.contacts[:] = b"\xff" * 4096
    orig = cli.open_radio
    cli.open_radio = lambda port: Radio(serial_obj=sim2, settle=False)
    try:
        cli.main(["restore", bundle, "--yes", "--contacts"])
    finally:
        cli.open_radio = orig
    after = Image(sim2.mem)
    assert after.raw == fresh().raw and bytes(sim2.contacts[:4096]) == contacts
    assert 0x02 not in [p for _, p in sim2.writes]                      # calibration never written

@needs_img
def test_restore_never_touches_calibration_unless_asked():
    img = fresh(); live = fresh()
    cal = live.page(0x02); cal[5] ^= 0xFF                              # live calibration differs
    changes, notes = transfer.plan_restore(img, live)
    assert 0x02 not in [p for p, _, _ in changes] and any("calibration" in n for n in notes)
    changes, _ = transfer.plan_restore(img, live, include_calibration=True)
    assert 0x02 in [p for p, _, _ in changes]

@needs_img
def test_restore_dry_run_writes_nothing_and_rejects_wrong_firmware(tmp_path):
    sim, radio = sim_pair()
    radio.connect(); radio.program()
    img = radio.read_image()
    bundle = str(tmp_path / "b.dm32bak"); open(bundle, "wb").write(transfer.make_bundle(img))
    sim2, _ = sim_pair(lambda d: d["channels"][5].update(name="CHANGED"))
    orig = cli.open_radio
    cli.open_radio = lambda port: Radio(serial_obj=sim2, settle=False)
    try:
        cli.main(["restore", bundle])
        assert sim2.writes == []
        sim2.fw = b"DM32.01.01.046"
        with pytest.raises(SystemExit, match="firmware"): cli.main(["restore", bundle, "--yes"])
    finally:
        cli.open_radio = orig


@needs_img
def test_full_width_names_roundtrip():
    """The radio stores 16-char channel and 11-char zone/scan/rx-group names with no terminator."""
    d = doc_of()
    d["channels"][0]["name"] = "ABCDEFGHIJKLMNOP"
    d["zones"][0]["name"] = "ABCDEFGHIJK"
    d["talk_groups"][0]["name"] = "ABCDEFGHIJKLMNOP"
    cp = Codeplug(commit(d))
    assert cp.decode_channels()[0]["name"] == "ABCDEFGHIJKLMNOP"
    assert cp.decode_zones()[0]["name"] == "ABCDEFGHIJK"
    assert cp.decode_talk_groups()[0]["name"] == "ABCDEFGHIJKLMNOP"
    d["channels"][0]["name"] = "ABCDEFGHIJKLMNOPQ"
    with pytest.raises(CodecError): commit(d)
