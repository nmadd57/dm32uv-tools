"""A deterministic, fictional codeplug used for tests and test vectors (no real user data).

`build()` returns (raw_config_region, meta). The layout mirrors a real radio: logical blocks live at
shuffled physical pages, the same set of blocks exists, names use the radio's full-width fields.
"""
import random
from .image import Image, PAGE, NPAGES, SIZE
from .codeplug import Codeplug

RADIO_ID = 3100001
TG_LOCAL, TG_WORLD = "TG LOCAL", "TG WORLD"
FIRMWARE = "DM32.NRF.01.049"

BLOCKS = ([0x02, 0x04, 0x0A, 0x0F, 0x11] + list(range(0x12, 0x49)) + list(range(0x5C, 0x65)) + [0x67, 0x65, 0x66, 0x06, 0x03, 0x10])


def _blank(raw):
    rnd = random.Random(20260101)
    slots = list(range(NPAGES))
    rnd.shuffle(slots)
    for pid, slot in zip(BLOCKS, slots):
        o = slot * PAGE
        fill = 0xFF if (0x42 <= pid <= 0x43 or 0x5C <= pid <= 0x64) else 0x00
        raw[o:o + PAGE] = bytes([fill]) * PAGE
        raw[o + 0xFFF] = pid
        if pid == 0x06:                                   # DTMF block as the vendor software creates it: all unset, default header
            raw[o:o + PAGE - 1] = b"\xff" * (PAGE - 1)
            raw[o] = 1
            raw[o + 0x100:o + 0x110] = bytes.fromhex("0f000000 0afe0000 00ff0a00 00ff00ff")
            raw[o + 0x1FF] = 1
            # MDC1200 as the vendor software creates it: IDs, timing, one default contact
            raw[o + 0xA20:o + 0xA29] = bytes.fromhex("010001e00ffc000100")
            raw[o + 0xA90:o + 0xA94] = bytes.fromhex("01000100")
            raw[o + 0xAA0:o + 0xAB4] = b"BDC Cotnacts 1\x00\xff" + bytes.fromhex("01e0ff01")
        if pid == 0x03:                                   # Two Tone block as the vendor software creates it
            raw[o + 1] = 1
            raw[o + 0x30:o + 0x37] = bytes.fromhex("05050505 000000")
            raw[o + 0x37:o + 0x3F] = bytes.fromhex("910c 4124 ca17 d64f")
            raw[o + 0x3F:o + 0x41] = bytes.fromhex("0101")
            for r in range(4):
                raw[o + 0x41 + r * 4:o + 0x45 + r * 4] = bytes.fromhex("ff000000")
            raw[o + 0x220:o + 0x240] = "Encode 1".encode("utf-16-le").ljust(32, b"\x00")
            raw[o + 0x242:o + 0x246] = bytes.fromhex("8813 1027")
            # Five Tone as the vendor software creates it: header, eight message codes, empty PTT IDs, 32 special calls
            raw[o + 0x730:o + 0x740] = bytes.fromhex("01020304 05 00 00 000000 0f 0a 01 00 01 00")
            for i in range(8):
                m = o + 0x750 + i * 16
                raw[m:m + 16] = bytes([i % 7, 0]) + bytes([i + 1]) + b"\xff" * 11 + b"\x00\x00"
            for a in (0x7D0, 0x7F0):
                raw[o + a:o + a + 16] = b"\xff" * 16
                raw[o + a + 0x10:o + a + 0x12] = bytes([0, 7])
            for i in range(32):
                c = o + 0x820 + i * 0x30
                raw[c:c + 0x30] = bytes.fromhex("ff 01ffffffff 00 00 03") + bytes(7) + b"\x01" + b"\xff" * 15 + b"1" + bytes(15)
        if pid == 0x02:                                   # fake calibration
            raw[o:o + 0xFFF] = bytes(rnd.randrange(256) for _ in range(0xFFF))


def _mdc1200():
    """A fictional MDC1200 setup: both IDs, every timing field and four contacts (one of each kind)."""
    return {"personal_id": "1A2B", "group_id": "3C4", "ptt_beep_tone": False, "ptt_id_decode": True, "pre_carrier": 450, "bit_sync_length": 12,
            "auto_reset": 20, "ptt_id_pause": 15,
            "contacts": [{"name": "Dispatch", "type": "group", "id": "E010"}, {"name": "Unit 7", "type": "private", "id": "0007"},
                         {"name": "Everyone", "type": "all", "id": "EFFF"}, {"name": "Night shift", "type": "group", "id": "E123"}]}


def _digital_emergency(chans):
    """Three fictional emergency systems; the revert channels are real digital channels of the fictional list."""
    dig = [c["number"] for c in chans if c.get("mode") == "digital"]
    base = {"revert_channel": 0, "retries": 5, "hot_mic": 10, "alarm_call_number": 1, "rx_duration": 10, "auto_emergency_call": False}
    return {"systems": [
        dict(base, name="Sys 1", alarm_type="normal", alarm_mode="alarm_call", revert_channel=dig[0], retries=7, hot_mic=40, alarm_call_number=5,
             rx_duration=60, auto_emergency_call=True),
        dict(base, name="Field team", alarm_type="secret_with_voice", alarm_mode="emergency_call", hot_mic=120, rx_duration=120),
        dict(base, name="Quiet", alarm_type="only_whistle", alarm_mode="emergency_alarm", retries=15, alarm_call_number=255, revert_channel=dig[1]),
    ]}


def _encryption_keys():
    """Three fictional keys (made-up bytes), one of each kind a radio shows: AES256, AES128 and ARC4. The `key` fields are write-only inputs."""
    return {"keys": [{"name": "Net Alpha", "type": "aes256", "key": "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"},
                     {"name": "Net Beta", "type": "aes128", "key": "00112233445566778899AABBCCDDEEFF"},
                     {"name": "Legacy", "type": "arc4", "key": "1F2E3D4C5B"}]}


def _analog_contacts():
    """A fictional analog contact list: four contacts with distinct names and IDs, the largest ID included."""
    return {"contacts": [{"name": "Dispatch", "id": 101}, {"name": "Unit 7", "id": 7}, {"name": "Everyone", "id": 99999}, {"name": "Night shift", "id": 4444}]}


def _five_tone():
    """A fictional Five Tone setup: all eight message codes, both PTT IDs and three special calls; the rest stays as created."""
    funcs = ["squelch", "all_call", "emergency_alarm", "stun", "kill", "wake_up", "group_call", "squelch"]
    resp = ["alert_tone", "none", "none", "alert_tone_and_ack", "alert_tone_and_ack", "alert_tone_and_ack", "none", "alert_tone"]
    codes = ["12345", "9A", "0F0F", "ABCDEF123456", "7", "ED", "314159", "2718"]
    off = {"call_type": "off", "other_side_code": "1", "delimiter": "none", "standard": "zvei1", "tone_long": 30, "data_code": "1", "name": "1"}
    calls = [dict(off) for _ in range(32)]
    calls[0] = {"call_type": "ani", "other_side_code": "4F2", "delimiter": "C", "standard": "ccir2", "tone_long": 70, "data_code": "1", "name": "Alpha"}
    calls[1] = {"call_type": "data", "other_side_code": "12345", "delimiter": "none", "standard": "eia", "tone_long": 100, "data_code": "0123456789ABCDEF", "name": "TEST DATA CALL 16"[:16]}
    calls[2] = {"call_type": "ani", "other_side_code": "A", "delimiter": "F", "standard": "zvei3", "tone_long": 40, "data_code": "9", "name": ""}
    return {"self_id": "24680", "decode_standard": "ccir1", "decode_response": "alert_tone", "pre_carrier": 500, "auto_reset": 20,
            "delay_after_send": 250, "ptt_id_pause": 15,
            "messages": [{"function": f, "response": r, "code": c} for f, r, c in zip(funcs, resp, codes)],
            "bot": {"id": "13579", "standard": "zvei2", "tone_long": 60}, "eot": {"id": "02468ACE02468ACE", "standard": "eea", "tone_long": 90},
            "special_calls": calls}


def _document():
    chans = []
    def analog(name, rx, tx, tone=None, **kw):
        c = dict(name=name, mode="analog", rx=rx, tx=tx, rx_tone=None, tx_tone=tone, power="high",
                 bandwidth="25k", squelch=3, radio_id_index=0,
                 emergency_indicator=False, emergency_ack=False, emergency_system=0)
        c.update(kw); chans.append(c)
    def digital(name, rx, tx, tg, cc=1, slot="TS1", rxg=0, **kw):
        c = dict(name=name, mode="digital", rx=rx, tx=tx, power="high", bandwidth="12.5k", squelch=3,
                 color_code=cc, timeslot=slot, tx_contact=tg, rx_group=rxg, radio_id_index=0,
                 emergency_indicator=False, emergency_ack=False, emergency_system=0, aprs_report_channel=0)
        c.update(kw); chans.append(c)
    for i in range(4):
        em = {"emergency_indicator": True, "emergency_ack": True, "emergency_system": 1, "aprs_report_channel": 2} if i == 0 else {"emergency_indicator": True, "emergency_system": 3, "aprs_report_channel": 7} if i == 1 else {"encryption": True, "encryption_key": 1} if i == 2 else {"encryption": True, "encryption_key": 2} if i == 3 else {}
        digital(f"OPS DMR {i + 1}", 451.8125 + i * 0.025, 451.8125 + i * 0.025, 1, cc=1 + i % 2, slot="TS1" if i < 3 else "TS2", rxg=1 + i % 2, **em)
    reps = [(145.45, 144.85, "74.4"), (145.37, 144.77, "136.5"), (147.315, 147.915, "100.0"), (145.41, 144.81, "74.4"),
            (146.655, 146.055, "74.4"), (442.3, 447.3, "74.4"), (442.1, 447.1, "88.5"), (441.95, 446.95, "82.5"),
            (146.97, 146.37, "114.8"), (146.925, 146.325, "100.0"), (145.31, 144.71, "100.0"), (449.025, 444.025, "88.5"),
            (449.875, 444.875, "103.5"), (147.21, 147.81, "88.5"), (146.61, 146.01, "146.2"), (446.825, 441.825, "100.0")]
    for i, (rx, tx, t) in enumerate(reps):
        analog(f"REPEATER {i + 1:02d}", rx, tx, t)
    analog("TEST REPEATER 20", 442.2, 447.2, "100.0")              # exactly 16 characters
    while len(chans) < 26:
        analog(f"SIMPLEX {len(chans)}", 146.4 + 0.01 * len(chans), 146.4 + 0.01 * len(chans))
    digital("DMR LOCAL 1", 145.34, 144.74, 1, cc=3)
    digital("DMR LOCAL 2", 145.27, 144.67, 1, cc=7, rxg=3)
    digital("DMR SIMPLEX", 441.0, 441.0, 2, cc=1, slot="TS2")
    for name, f in (("2M CALL", 146.52), ("2M S1", 146.55), ("2M S2", 146.58), ("70CM CALL", 446.0), ("70CM S1", 446.025)):
        analog(name, f, f)
    n = 0
    while len(chans) < 60:
        n += 1
        analog(f"GMRS {n}", 462.5625 + 0.025 * n, 462.5625 + 0.025 * n)
    for i, c in enumerate(chans, 1):
        c["number"] = i
    return {
        "settings": {"power_on_line1": "WELCOME", "power_on_line2": "DM-32UV", "power_on_interface": "picture",
                     "backlight_brightness": 5, "utc_offset": -5, "gps_report_interval_s": 10,
                     "sk1_short": "fm_radio", "sk2_short": "monitor", "long_press_time": 2,
                     "callsign_colour": "yellow", "menu_exit_time": 10, "auto_lock_delay_s": 10,
                     "call_hold_time_s": 3, "active_retries": 3},
        "vfo": {"a": {"mode": "analog", "rx": 146.52, "tx": 146.52, "power": "mid", "bandwidth": "25k"},
                "b": {"mode": "digital", "rx": 446.0, "tx": 446.0, "power": "high", "bandwidth": "12.5k"}},
        "one_key": {
            "one_touch_call": [{"index": 1, "call_type": "digital", "call_object": 91, "digital_call_type": "group", "sms": 0},
                               {"index": 2, "call_type": "digital", "call_object": 4001, "digital_call_type": "private", "sms": 2},
                               {"index": 3, "call_type": "analog", "call_object": 7, "digital_call_type": "off", "sms": 0},
                               {"index": 4, "call_type": "off", "call_object": 0, "digital_call_type": "off", "sms": 0},
                               {"index": 5, "call_type": "off", "call_object": 0, "digital_call_type": "off", "sms": 0}],
            "fun_plus": [{"index": i, "operate_mode": "menu" if i > 1 else "call", "menu_select": ms, "call_way": "off",
                          "call_object": 0, "digital_call_type": "off", "sms": 0}
                         for i, ms in enumerate(["off", "sms", "inbox", "contact_list", "manual_dial", "call_log", "zone", "radio_setting", "shortcut_text", "missed_call"], 1)],
            "analog_call": [{"index": 1, "call_type": "dtmf", "call_id": 3}, {"index": 2, "call_type": "two_tone", "call_id": 1},
                            {"index": 3, "call_type": "five_tone", "call_id": 32}, {"index": 4, "call_type": "off", "call_id": 0}]},
        "radio_ids": [{"index": 1, "id": RADIO_ID, "name": "TESTER"}],
        "roaming": {"auto_roaming": True, "timer": 5, "zone": 2,
                    "channels": [{"index": 1, "name": "Site North", "rx": 439.5, "tx": 434.5, "color_code": 1, "slot": 1},
                                 {"index": 2, "name": "Site South", "rx": 439.7625, "tx": 434.7625, "color_code": 2, "slot": 2},
                                 {"index": 3, "name": "Site East", "rx": 438.2, "tx": 433.2, "color_code": 7, "slot": 1}],
                    "zones": [{"index": 1, "name": "Region A", "channels": [1, 2]},
                              {"index": 2, "name": "Region B", "channels": [3, 2, 1]}]},
        "dtmf": {"side_tone": True, "pre_carrier": 350, "first_digit": 150, "send_duration": 100, "send_interval": 90, "auto_reset": 12,
                 "self_id": "246", "ptt_id_up": "135*", "ptt_id_down": "79#", "stun_code": "A1B2", "kill_code": "0D",
                 "group_code": "B", "interval_sign": "#", "auto_answer": "alert_tone", "ptt_id_pause": 10, "dial_min_duration": 50,
                 "encode": ["1", "ABCD", "5551234", "", "*0#", "", "", "", "", "", "", "", "", "", "", "0123456789ABCD*#"]},
        "two_tone": {"pre_carrier": 700, "first_tone": 800, "second_tone": 900, "long_tone": 1000, "interval": 600, "polite_wait": 700,
                     "freq_a": 400.5, "freq_b": 1000.0, "freq_c": 700.5, "freq_d": 1500.0, "idle_ack": False, "side_tone": True, "auto_reset": 3,
                     "decode": [{"format": "A-B", "call_type": "select_call", "reply": "yes"}, {"format": "B-C", "call_type": "call_alert", "reply": "yes"},
                                {"format": "C-A", "call_type": "voice_call_alert", "reply": "no"}, {"format": "none", "call_type": "none", "reply": "no"}],
                     "encode": [{"name": "Alpha", "type": "dual", "first": 600.1, "second": 1200.0},
                                {"name": "Beta", "type": "single", "first": 888.8, "second": 1000.0},
                                {"name": "Gamma", "type": "dual", "first": 321.7, "second": 928.1}]},
        "five_tone": _five_tone(),
        "mdc1200": _mdc1200(),
        "analog_contacts": _analog_contacts(),
        "digital_emergency": _digital_emergency(chans),
        "encryption_keys": _encryption_keys(),
        "aprs": {"send_interval": 120, "fixed_beacon": True, "latitude": "10.500000", "latitude_dir": "N", "longitude": "20.250000", "longitude_dir": "E",
                 "repeater_delay": 300, "call_type": "group", "upload_id": 2400001, "report_channels": [2, 5, 0, 0, 0, 0, 0, 0]},
        "quick_messages": [{"index": 1, "text": "Running late"}, {"index": 2, "text": "Copy that"}, {"index": 3, "text": "Call me when you are free"}],
        "talk_groups": [{"index": 1, "name": TG_LOCAL, "id": 4001, "type": "group"},
                        {"index": 2, "name": TG_WORLD, "id": 91, "type": "group"},
                        {"index": 3, "name": "PARROT", "id": 9990, "type": "private"}],
        "rx_groups": [{"index": 1, "name": "RXG ONE", "ids": [4001, 4002]},
                      {"index": 2, "name": "RXG TWO", "ids": [91, 4001, 4003]},
                      {"index": 3, "name": "RXG THREE", "ids": [9990]}],
        "scan_lists": [{"index": 1, "name": "SCAN-OPS", "channels": [3, 4, 1, 2, 5]},
                       {"index": 2, "name": "SCAN-REPEAT", "channels": [6, 7, 8, 9, 10, 11, 12]},
                       {"index": 3, "name": "SCAN-ELEVEN", "channels": [13, 14, 15, 16, 17]},
                       {"index": 4, "name": "SCAN-MIXED", "channels": [1, 6, 27, 31, 32]}],
        "zones": [{"number": 1, "name": "OPS", "channels": [1, 2, 3, 4, 5]},
                  {"number": 2, "name": "ZONE-ELEVEN", "channels": [6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17]},
                  {"number": 3, "name": "SIMPLEX", "channels": [27, 28, 29, 30, 31, 32, 33, 34]},
                  {"number": 4, "name": "MIXED", "channels": [1, 6, 7, 20, 27]}],
        "channels": chans,
    }


def build():
    raw = bytearray(b"\xff" * SIZE)
    _blank(raw)
    img = Image(bytes(raw), {"model": "DP570UV", "firmware": FIRMWARE, "codeplug_version": "C1.00.01.001",
                              "build_date": "2022-06-27"})
    Codeplug(img).apply(_document())
    assert not img.new_pages
    return bytes(img.raw), dict(img.meta)


# ---------------------------------------------------------------- fictional contact databases (tests + vectors)
def contacts_blank():
    return b"\xff" * 4096


def contacts_realistic():
    """Shaped like a block written by the vendor CPS over the factory entry: leftover bytes after the NUL,
    unused fields 0xFF, a zero flag byte, a zero header tail and free slots with a zero ID."""
    from . import contacts as C
    d = bytearray(b"\x00" * C.PAGE)
    d[:4] = (3).to_bytes(4, "little")
    for i, (name, did) in enumerate([("AD", 900001), ("TT", 900002), ("MM", 900003)]):
        e = bytearray(b"\xff" * C.REC)
        e[0:16] = b"\x00" * 16
        e[0:len(name)] = name.encode()
        e[16:19] = did.to_bytes(3, "little"); e[19] = 0
        d[C.entry_offset(i):C.entry_offset(i) + C.REC] = e
    d[C.entry_offset(0) + 4:C.entry_offset(0) + 10] = b"acts 1"
    return bytes(d)


def contacts_many(n):
    return [{"name": f"C{i}", "dmr_id": 100000 + i, "callsign": f"K{i % 1000}ABC"[:7]} for i in range(n)]


def contacts_hundred():
    from . import contacts as C
    return C.apply(contacts_blank(), contacts_many(100))
