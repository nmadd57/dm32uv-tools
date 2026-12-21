"""APRS settings: layout (confirmed against the vendor software's saved files), refusals and cross-references."""
import copy
import os
import subprocess
import sys

import pytest

from dm32 import ops
from dm32.codeplug import AP_KEYS, Codeplug, PlanError, SET_BLOCK
from dm32.image import Image

HERE = os.path.dirname(__file__)
SYN = os.path.join(HERE, "..", "vectors", "synthetic.img")


def cp():
    return Codeplug(Image.load(SYN))


def raw(c):
    return bytes(c.img.page(SET_BLOCK))


# What the vendor software wrote for these fictional values (offsets in the settings block).
VENDOR = {
    0x301: bytes([0x03]),                                   # 90 s
    0x306: b"12.345678", 0x30F: b"S",
    0x310: b"123.45678", 0x319: b"W",
    0x320: bytes.fromhex("0300 0100"),                      # report slot 1 = channel 3, slot 2 = channel 1
    0x330: bytes.fromhex("07 01 87d612"),                   # 700 ms, group call, upload ID 1234567 (little-endian)
}
DOC = {"send_interval": 90, "fixed_beacon": True, "latitude": "12.345678", "latitude_dir": "S", "longitude": "123.45678", "longitude_dir": "W",
       "repeater_delay": 700, "call_type": "group", "upload_id": 1234567, "report_channels": [3, 1, 0, 0, 0, 0, 0, 0]}


def test_decodes_the_fictional_setup():
    a = cp().decode_aprs()
    assert a["send_interval"] == 120 and a["fixed_beacon"] is True and a["call_type"] == "group"
    assert (a["latitude"], a["latitude_dir"], a["longitude"], a["longitude_dir"]) == ("10.500000", "N", "20.250000", "E")
    assert a["upload_id"] == 2400001 and a["repeater_delay"] == 300 and a["report_channels"] == [2, 5, 0, 0, 0, 0, 0, 0]


def test_the_bytes_match_what_the_vendor_software_wrote():
    c = cp()
    c.apply({"aprs": DOC})
    b = raw(c)
    for off, want in VENDOR.items():
        assert b[off:off + len(want)] == want, hex(off)
    assert b[0x302] & 1 == 1


def test_a_radios_factory_bytes_decode():
    c = cp(); p = c.img.page(SET_BLOCK)
    p[0x301:0x303] = b"\x00\x01"
    p[0x306:0x310] = b"23.000000\x00"
    p[0x310:0x31A] = b"118.00000\x00"
    p[0x332:0x335] = bytes.fromhex("c80100")
    a = c.decode_aprs()
    assert (a["send_interval"], a["fixed_beacon"], a["latitude"], a["latitude_dir"], a["longitude"], a["longitude_dir"], a["upload_id"]) == \
        (0, True, "23.000000", None, "118.00000", None, 456)


def test_a_no_op_round_trip_changes_nothing():
    c = cp(); before = bytes(c.img.raw if hasattr(c.img, "raw") else b"")
    c.apply({"aprs": c.decode_aprs()})
    assert bytes(c.img.raw if hasattr(c.img, "raw") else b"") == before
    assert c.img.diff(Image.load(SYN)) == []


def test_an_edit_touches_only_its_bytes_and_keeps_unknown_ones():
    c = cp(); p = c.img.page(SET_BLOCK)
    p[0x303] = 0xAB; p[0x31A] = 0xCD; p[0x302] |= 0x80       # unknown bytes and an unknown bit next to the beacon flag
    before = raw(c)
    d = c.decode_aprs(); d["fixed_beacon"] = False; d["repeater_delay"] = 500
    c.apply({"aprs": d})
    after = raw(c)
    assert [i for i in range(len(after)) if after[i] != before[i]] == [0x302, 0x330]
    assert after[0x302] == 0x80 and after[0x303] == 0xAB and after[0x31A] == 0xCD


@pytest.mark.parametrize("key,value", [
    ("send_interval", 15), ("send_interval", 7230), ("send_interval", -30), ("send_interval", True), ("send_interval", "30"),
    ("fixed_beacon", 1), ("fixed_beacon", "on"),
    ("latitude", ""), ("latitude", "91"), ("latitude", "90.000001"), ("latitude", "12.3456789"), ("latitude", "1e5"), ("latitude", "-12.5"), ("latitude", 12.5),
    ("longitude", "181"), ("longitude", "123.456789"), ("longitude", "180.5"), ("longitude", "12,5"), ("longitude", None),
    ("latitude_dir", "E"), ("latitude_dir", None), ("latitude_dir", "n"), ("longitude_dir", "N"), ("longitude_dir", None),
    ("repeater_delay", 50), ("repeater_delay", 1100), ("repeater_delay", 1000.0), ("repeater_delay", False),
    ("call_type", "all"), ("call_type", 1), ("call_type", None),
    ("upload_id", -1), ("upload_id", 16777216), ("upload_id", True), ("upload_id", "5"), ("upload_id", 1.5),
    ("report_channels", [0] * 7), ("report_channels", [0] * 9), ("report_channels", "x"), ("report_channels", [999] + [0] * 7),
    ("report_channels", [-1] + [0] * 7), ("report_channels", [True] + [0] * 7), ("report_channels", ["1"] + [0] * 7),
])
def test_bad_values_are_refused_and_change_nothing(key, value):
    c = cp(); before = raw(c)
    d = c.decode_aprs(); d[key] = value
    with pytest.raises(PlanError):
        c.apply({"aprs": d})
    assert raw(c) == before


def test_unknown_fields_are_refused_and_a_late_error_undoes_early_edits():
    c = cp(); before = raw(c)
    with pytest.raises(PlanError):
        c.apply({"aprs": {"send_interval": 60, "bogus": 1}})
    d = c.decode_aprs(); d["send_interval"] = 60; d["upload_id"] = -5
    with pytest.raises(PlanError):
        c.apply({"aprs": d})
    assert raw(c) == before


def test_the_longest_positions_fit_the_field():
    c = cp(); d = c.decode_aprs(); d.update(latitude="90", longitude="180.00000")
    c.apply({"aprs": d})
    assert c.decode_aprs()["latitude"] == "90" and c.decode_aprs()["longitude"] == "180.00000"
    assert raw(c)[0x306:0x30F] == b"90" + b"\0" * 7


def test_removing_a_channel_updates_the_report_channels():
    c = cp(); doc = c.export()
    ops.remove_channels(doc, [3])                       # report slots held channels 2 and 5
    assert doc["aprs"]["report_channels"][:3] == [2, 4, 0]
    ops.remove_channels(doc, [2])                       # now the slot pointing at channel 2 is gone
    assert doc["aprs"]["report_channels"][:3] == [0, 3, 0]
    c.apply(doc)
    assert c.check() == []


def test_check_reports_a_dangling_report_channel():
    c = cp(); p = c.img.page(SET_BLOCK); p[0x320:0x322] = (999).to_bytes(2, "little")
    assert any("APRS report channel 1" in x for x in c.check())


def test_a_missing_settings_block_is_handled():
    c = cp(); c.img.addr.pop(SET_BLOCK, None) if hasattr(c.img, "addr") else None
    if not c.img.has(SET_BLOCK):
        assert c.decode_aprs() == {}
        with pytest.raises(PlanError):
            c.apply({"aprs": {"send_interval": 30}})


def test_keys_are_the_documented_set():
    assert set(cp().decode_aprs()) == set(AP_KEYS)


def test_the_cli_shows_and_edits(tmp_path):
    out = tmp_path / "a.img"
    env = dict(os.environ, PYTHONPATH=os.path.join(HERE, ".."))
    run = lambda *args: subprocess.run([sys.executable, "-m", "dm32", *args], capture_output=True, text=True, env=env)
    r = run("aprs", "set", SYN, "--send", "90", "--lat", "12.345678", "--lat-dir", "S", "--report", "1=3", "-o", str(out))
    assert r.returncode == 0, r.stderr
    a = Codeplug(Image.load(str(out))).decode_aprs()
    assert (a["send_interval"], a["latitude"], a["latitude_dir"], a["report_channels"][0]) == (90, "12.345678", "S", 3)
    assert "send interval: 90 s" in run("aprs", "show", str(out)).stdout
    bad = run("aprs", "set", SYN, "--send", "45")
    assert bad.returncode != 0 and "30" in bad.stderr
    assert run("aprs", "set", SYN).returncode != 0
