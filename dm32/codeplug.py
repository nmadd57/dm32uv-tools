"""Decode / patch the DM-32UV codeplug.

Design rule: *patch, never regenerate*. Every encoder starts from the bytes the
radio already holds and changes only the fields whose decoded value differs
from what the user supplied. Unknown/undocumented bytes therefore survive
untouched, and an unedited export -> apply cycle reproduces the image exactly.

Layouts follow infamy/DM32-Protocol-Spec. Fields the spec marks DERIVED are
labelled in SPEC_NOTES and surfaced by `dm32 check`.
"""
import hashlib
import re

from .codec import (shift_of, CodecError, decode_freq, encode_freq, decode_tone, encode_tone,
                    decode_str, encode_str, get_bits, set_bits, check_ascii)
from .image import PAGE, ImageError

# ----------------------------------------------------------------- constants
CH_FIRST, CH_LAST = 0x12, 0x41
CH_SIZE = 48
VFO_PAGE = 0x41
VFO_OFFSETS = {"a": 0x0F9F, "b": 0x0FCF}
VFO_MAX_CHANNELS = 4000      # the channel list can never reach the VFO records at this size (see the spec)
MAX_CHANNELS = 4000
TXC_A, TXC_B = 0x42, 0x43
TG_BLOCK = 0x44
RXG_BLOCK = 0x0F
SCAN_BLOCK = 0x11
ZONE_FIRST, ZONE_LAST = 0x5C, 0x64
ZONE_SIZE, ZONES_PER_BLOCK, MAX_ZONES = 145, 28, 250
RID_BLOCK = 0x67
QT_BLOCK = 0x0A          # quick text messages: 20 slots of 1 status byte + 128 text bytes, from offset 0x10
QT_MAX, QT_MAXLEN = 20, 127
SET_BLOCK = 0x04
# Roaming (layout mapped offline with the vendor software, then confirmed on a radio read): block 0x65 holds a 16-byte header
# [zone count, auto roaming, timer minutes, selected zone (1-based)] then 33-byte zone entries (name16, member count, 16 member
# bytes = 1-based roaming channel numbers). Block 0x66 holds 26-byte channel entries (name16, rx BCD4, tx BCD4, colour code,
# slot 0/1) from offset 0 and the channel count at 0xFF0.
RZ_BLOCK, RC_BLOCK = 0x65, 0x66
RZ_HDR, RZ_STRIDE, RZ_MAX, RZ_MEMBERS = 0x10, 33, 64, 16
RC_STRIDE, RC_MAX, RC_COUNT_AT, ROAM_NAME = 26, 150, 0xFF0, 16
ROAM_TIMER = (1, 255)
# APRS (settings block 0x04, offsets confirmed from the vendor software's saved files): send interval seconds/30 at 0x301
# (0 = off), fixed beacon bit 0 of 0x302, latitude 9 ASCII chars at 0x306 + direction ASCII at 0x30F, longitude 9 chars at
# 0x310 + direction at 0x319, eight uint16 LE report channels (1-based channel numbers, 0 = current channel) at 0x320,
# repeater delay ms/100 at 0x330, call type bit 0 of 0x331, upload ID 24-bit little-endian at 0x332. 0x303-0x305 and
# 0x31A-0x31F are unknown and never written.
AP_SEND, AP_BEACON, AP_LAT, AP_LAT_DIR, AP_LON, AP_LON_DIR = 0x301, 0x302, 0x306, 0x30F, 0x310, 0x319
AP_REPORT, AP_REPORTS, AP_DELAY, AP_CALL, AP_UPLOAD, AP_TEXT = 0x320, 8, 0x330, 0x331, 0x332, 9
AP_KEYS = ("send_interval", "fixed_beacon", "latitude", "latitude_dir", "longitude", "longitude_dir", "repeater_delay", "call_type", "upload_id", "report_channels")
# DTMF (block 0x06, offsets confirmed from the vendor software's saved files, which hold this block as file page 0xE):
# sixteen 16-byte encode entries from 0x000; numeric settings at 0x100-0x104, 0x10C and 0x10E; side tone is bit 0 of 0x105;
# the self ID is three digits at 0x106; group code, interval sign and auto answer at 0x109-0x10B; the PTT ID up, PTT ID
# down, stun and kill codes are 16-byte strings at 0x110, 0x120, 0x130 and 0x140. A code is one byte per character
# (0-9 = 0x00-0x09, A-D = 0x0A-0x0D, * = 0x0E, # = 0x0F) and ends at the first byte above 0x0F (0xFF padding).
# 0x10D, 0x10F and the bytes after 0x150 are unknown and never written. The Special Call "other side code" is not in this
# block: the vendor software keeps it outside the radio blocks we know, so it is not supported.
DT_BLOCK, DT_ENTRY, DT_ENTRIES, DT_CHARS = 0x06, 16, 16, "0123456789ABCD*#"
DT_TEXT = (("ptt_id_up", 0x110), ("ptt_id_down", 0x120), ("stun_code", 0x130), ("kill_code", 0x140))
DT_SELF_ID, DT_SIDE_TONE = 0x106, 0x105
# key, offset, value of byte 0, value per byte step, lowest byte, highest byte
DT_NUM = (("pre_carrier", 0x100, -450, 50, 15, 109), ("first_digit", 0x101, 100, 50, 0, 18), ("send_duration", 0x102, 80, 10, 0, 192),
          ("send_interval", 0x103, 80, 10, 0, 192), ("auto_reset", 0x104, 0, 1, 1, 255), ("dial_min_duration", 0x10E, 25, 25, 0, 99))
DT_PAUSE = 0x10C                                         # PTT ID pause, seconds: 0 = off, else 5 to 75
DT_GROUP, DT_SIGN, DT_ANSWER = 0x109, 0x10A, 0x10B
DT_GROUP_NAMES = {0xFF: "off", **{0x0A + i: c for i, c in enumerate("ABCD*#")}}
DT_SIGN_NAMES = {0x0A + i: c for i, c in enumerate("ABCD*#")}
DT_ANSWER_NAMES = {0: "off", 1: "alert_tone", 2: "alert_tone_and_ack"}
DT_KEYS = (("side_tone", "pre_carrier", "first_digit", "send_duration", "send_interval", "auto_reset", "self_id") + tuple(k for k, _ in DT_TEXT)
           + ("group_code", "interval_sign", "auto_answer", "ptt_id_pause", "dial_min_duration", "encode"))
# ---- Two Tone (block 0x03; layout mapped offline against the vendor software, see docs/site/data-structures.md) ----------
TT_BLOCK, TT_COUNT, TT_FLAGS, TT_RESET, TT_DEC, TT_ENC, TT_ENC_SIZE, TT_ENC_MAX = 0x03, 0x001, 0x03F, 0x040, 0x041, 0x220, 40, 32
# key, offset, lowest byte, highest byte; the byte is the time in units of 100 ms
TT_TIME = (("pre_carrier", 0x030, 0, 50), ("first_tone", 0x031, 5, 40), ("second_tone", 0x032, 5, 40), ("long_tone", 0x033, 5, 100),
           ("interval", 0x034, 0, 20), ("polite_wait", 0x036, 0, 50))
TT_FREQ = (("freq_a", 0x037), ("freq_b", 0x039), ("freq_c", 0x03B), ("freq_d", 0x03D))   # little-endian, tenths of a hertz
TT_FREQ_LO, TT_FREQ_HI = 2885, 31068
TT_FORMATS = {0xFF: "none", 0x3F: "long_d", **{(a << 4) | b: "ABCD"[a] + "-" + "ABCD"[b] for a in range(4) for b in range(4) if a != b}}
TT_CALLS = {0: "none", 1: "call_alert", 2: "voice_call_alert", 3: "select_call"}
TT_REPLIES = {0: "no", 1: "yes", 0xFF: "no"}                # a radio pads an unused row with 0xFF
TT_TYPES = {0: "dual", 1: "single", 0xFE: "dual"}           # a radio marks dual tone with 0xFE
TT_KEYS = (tuple(k for k, *_ in TT_TIME) + tuple(k for k, _ in TT_FREQ) + ("idle_ack", "side_tone", "auto_reset", "decode", "encode"))
# One-key operation tables live in the settings block (spec: "One-Key Operation"). Padding bytes and anything not listed are never written.
# Analog Call (0x120, four entries of [call type, call ID]) was settled offline: the entry is the type byte then the ID byte, the
# spec's "contradiction" only came from its enum lacking value 3 (five-tone special call).
CALL_WAY = {0: "off", 1: "analog", 2: "digital"}
DIGITAL_CALL = {0: "off", 1: "private", 2: "group", 3: "message", 4: "call_alert", 5: "radio_check", 6: "remote_monitor", 7: "active", 8: "kill"}
OPERATE_MODE = {0: "call", 1: "menu"}
MENU_SELECT = {0: "off", 1: "sms", 2: "new_sms", 3: "shortcut_text", 4: "inbox", 5: "outbox", 6: "contact_list", 7: "manual_dial",
               8: "call_log", 9: "sent_call", 10: "answered_call", 11: "missed_call", 12: "zone", 13: "radio_setting"}
# (key, offset in the entry, size in bytes, enum | None for a plain integer)
ONE_TOUCH = {"base": 0x200, "stride": 5, "count": 5, "fields": [("call_type", 0, 1, CALL_WAY), ("call_object", 1, 2, None),
                                                                 ("digital_call_type", 3, 1, DIGITAL_CALL), ("sms", 4, 1, None)]}
FUN_PLUS = {"base": 0x230, "stride": 7, "count": 10, "fields": [("operate_mode", 0, 1, OPERATE_MODE), ("menu_select", 1, 1, MENU_SELECT),
                                                                 ("call_way", 3, 1, CALL_WAY), ("call_object", 4, 1, None),
                                                                 ("digital_call_type", 5, 1, DIGITAL_CALL), ("sms", 6, 1, None)]}
ANALOG_CALL_TYPE = {0: "off", 1: "dtmf", 2: "two_tone", 3: "five_tone"}
ANALOG_CALL_ID_MAX = {0: 0, 1: 16, 2: 32, 3: 32}          # the ID is 1-based into the DTMF codes (16), the Two Tone encode list (32) or the Five Tone special calls (32); 0 = none
ANALOG_CALL = {"base": 0x120, "stride": 2, "count": 4, "fields": [("call_type", 0, 1, ANALOG_CALL_TYPE), ("call_id", 1, 1, None)]}
ONE_KEY_TABLES = {"one_touch_call": ONE_TOUCH, "fun_plus": FUN_PLUS, "analog_call": ANALOG_CALL}

MODES = {0: "analog", 1: "digital", 2: "fixed_analog", 3: "fixed_digital"}
POWER = {0: "low", 1: "mid", 2: "high"}
BANDWIDTH = {0: "12.5k", 1: "25k"}
APRS = {0: "off", 1: "digital", 2: "analog"}
RXSQL = {0: "carrier/ctc", 1: "optional", 2: "ctc&optional", 3: "ctc|optional"}
STEP = {0: "2.5k", 1: "5k", 2: "6.25k", 3: "10k", 4: "12.5k", 5: "25k", 6: "50k", 7: "100k"}
# Five Tone (the same block 0x03, from 0x730). Digit fields hold one symbol per byte (0-9 and A-F as 0 to 15) with 0xFF after the last.
FT_SELF, FT_STD, FT_RESP, FT_SELF_MAX = 0x730, 0x735, 0x736, 5
FT_MSG, FT_MSG_N, FT_MSG_SIZE, FT_MSG_CODE, FT_MSG_CODE_MAX = 0x750, 8, 16, 2, 12
FT_PTT = {"bot": 0x7D0, "eot": 0x7F0}                  # 16 digit bytes, then standard (+0x10) and tone length (+0x11)
FT_PTT_MAX = 16
FT_SC, FT_SC_N, FT_SC_SIZE, FT_SC_OTHER_MAX, FT_SC_DATA, FT_SC_DATA_MAX, FT_SC_NAME = 0x820, 32, 0x30, 5, 0x10, 16, 0x20
FT_SYMBOLS = "0123456789ABCDEF"
FT_STANDARDS = {0: "zvei1", 1: "zvei2", 2: "zvei3", 3: "ccir1", 4: "ccir2", 5: "ccir3", 6: "eea", 7: "eia"}
FT_RESPONSES = {0: "none", 1: "alert_tone", 2: "alert_tone_and_ack"}
FT_FUNCS = {0: "squelch", 1: "all_call", 2: "emergency_alarm", 3: "stun", 4: "kill", 5: "wake_up", 6: "group_call"}
FT_CALLS = {0xFF: "off", 0: "ani", 1: "data"}
FT_DELIMS = {0: "none", **{i + 1: c for i, c in enumerate("ABCDEF")}}
# (offset, byte -> value or None, value -> byte or None, what the user may enter)
FT_NUMS = {
    "pre_carrier": (0x73A, lambda b: (b - 9) * 50 if 15 <= b <= 109 else None, lambda v: v // 50 + 9 if v % 50 == 0 and 300 <= v <= 5000 else None, "300 to 5000 ms in steps of 50"),
    "auto_reset": (0x73B, lambda b: b if b >= 1 else None, lambda v: v if 1 <= v <= 255 else None, "1 to 255 seconds"),
    "delay_after_send": (0x73C, lambda b: b * 10 if b >= 1 else None, lambda v: v // 10 if v % 10 == 0 and 10 <= v <= 2550 else None, "10 to 2550 ms in steps of 10"),
    "ptt_id_pause": (0x73D, lambda b: b if b == 0 or 5 <= b <= 75 else None, lambda v: v if v == 0 or 5 <= v <= 75 else None, "0 (off) or 5 to 75 seconds"),
}
FT_TONE = (lambda b: b * 10 if 3 <= b <= 10 else None, lambda v: v // 10 if v % 10 == 0 and 30 <= v <= 100 else None, "30 to 100 ms in steps of 10")
FT_KEYS = ("self_id", "decode_standard", "decode_response", *FT_NUMS, "messages", "bot", "eot", "special_calls")
FT_MSG_KEYS, FT_PTT_KEYS = {"function", "response", "code"}, {"id", "standard", "tone_long"}
FT_SC_KEYS = {"call_type", "other_side_code", "delimiter", "standard", "tone_long", "data_code", "name"}

# MDC1200 (called BDC1200 in the vendor menu): settings and contact table in block 0x06, next to DTMF
MD_BLOCK, MD_PERSONAL, MD_GROUP, MD_PRE, MD_FLAGS, MD_SYNC, MD_RESET, MD_PAUSE = 0x06, 0xA20, 0xA22, 0xA24, 0xA25, 0xA26, 0xA27, 0xA28
MD_COUNT, MD_CONTACTS, MD_CSIZE, MD_CMAX = 0xA90, 0xAA0, 20, 64
MD_PERSONAL_MAX, MD_GROUP_MAX = 0xDEEE, 0xEEE
MD_TYPES = {0: "private", 1: "group", 2: "all"}
AC_BLOCK, AC_COUNT, AC_BASE, AC_SIZE, AC_MAX, AC_ID_MAX = 0x06, 0x1FF, 0x200, 32, 64, 99999
# Digital emergency systems: block 0x10, 8 entries of 20 bytes from 0x000. The same block holds the analog emergency list (no editor in
# the vendor software, layout unconfirmed) and the encryption keys (from 0x300): none of those bytes is ever read or written here.
DE_BLOCK, DE_BASE, DE_SIZE, DE_MAX, DE_NAME = 0x10, 0x000, 20, 8, 10
DE_KEYS = ("systems",)
# Encryption keys (block 0x10 from 0x300): eight 44-byte entries, ID / name / type / 32 key bytes. The key itself is a secret: it is never part of
# a decoded or exported document, only a fingerprint for AES keys, and a new key is written from a write-only "key" field.
EK_BLOCK, EK_BASE, EK_SIZE, EK_MAX, EK_NAME, EK_KEY = 0x10, 0x300, 0x2C, 8, 10, 0x0C
EK_KEYS = ("keys",)
EK_TYPES = {0: "none", 1: "custom", 2: "arc4", 3: "aes128", 4: "aes256"}
EK_KEYLEN = {"custom": 7, "arc4": 5, "aes128": 16, "aes256": 32}        # bytes; a key is typed as exactly twice as many hex digits
DE_ALARM_TYPES = {0: "none", 1: "only_whistle", 2: "normal", 3: "secret", 4: "secret_with_voice", 5: "alarm_whistle"}
DE_ALARM_MODES = {1: "emergency_alarm", 2: "alarm_call", 3: "emergency_call"}
AC_KEYS = ("contacts",)
MD_KEYS = ("personal_id", "group_id", "ptt_beep_tone", "ptt_id_decode", "pre_carrier", "bit_sync_length", "auto_reset", "ptt_id_pause", "contacts")

SIGNALING = {0: "none", 1: "dtmf", 2: "two_tone", 3: "five_tone", 4: "mdc1200"}
PTTID = {0: "off", 1: "bot", 2: "eot", 3: "both"}
SLOT = {0: "TS1", 1: "TS2"}
CALLTYPE = {3: "private", 4: "group", 5: "all"}

SPEC_NOTES = {
    "bandwidth": "bit polarity is DERIVED in the spec (0=12.5k, 1=25k); verify on your radio before relying on it",
    "radio_id_index": "0- vs 1-based indexing is unresolved in the spec; the value is passed through unchanged",
    "vox/compander/ptt_id_display": "each exists twice in the record; both copies are written together",
}


# ---------------------------------------------------------------- radio settings (block 0x04)
COLOURS = {0: "white", 1: "black", 2: "orange", 3: "red", 4: "yellow", 5: "green", 6: "cyan", 7: "blue"}
POWER_ON = {0: "picture", 1: "message", 2: "battery"}
APO = {0: "off", 1: "30min", 2: "60min", 3: "120min", 4: "240min", 5: "480min"}
GPSMODE = {0: "gps", 1: "bds", 2: "gps+bds"}
SPEEDU = {0: "kph", 1: "mph", 2: "kts"}
BUTTONS = {i: n for i, n in enumerate([
    "none", "power_select", "volt", "talkaround", "digital_encrypt", "call", "vox", "vfo_mem", "alarm",
    "one_touch_call_1", "one_touch_call_2", "one_touch_call_3", "one_touch_call_4", "one_touch_call_5",
    "sms", "csv_contacts", "zone_up", "zone_down", "scan", "record_switch", "previous_record",
    "next_record", "fm_radio", "fm_search", "gps_information", "monitor", "switch_main_channel",
    "lone_work", "keypad_lock", "nuisance_channel_delete", "tbst_send", "aprs_send", "channel_type",
    "display_mode", "ctc_scan", "ctc_setting", "silent_tone", "roaming", "sub_ptt",
    "analog_scramble_switch", "one_key_scan_freq", "flashlight", "man_down_alarm"])}

# (key, offset, mask, kind, add)   kind: "bool" | enum dict | None (integer, displayed = raw + add)
# Only fields the spec documents with byte offsets; DERIVED ones are noted in SPEC_NOTES["settings"].
SET_FIELDS = [
    ("power_on_interface", 0x000, 0xFF, POWER_ON, 0),
    ("allow_reset", 0x01D, 0x01, "bool", 0),
    ("auto_power_off", 0x01E, 0xFF, APO, 0),
    ("backlight_brightness", 0x030, 0xFF, None, 1),          # shown 1-6, stored 0-5
    ("backlight_duration_raw", 0x031, 0xFF, None, 0),        # 0-5 -> 5..30 s (derived)
    ("callsign_colour", 0x034, 0x0F, COLOURS, 0),
    ("standby_text_colour", 0x035, 0x0F, COLOURS, 0),
    ("menu_exit_time", 0x036, 0xFF, None, 0),
    ("channel_a_colour", 0x038, 0x0F, COLOURS, 0),
    ("channel_b_colour", 0x039, 0x0F, COLOURS, 0),
    ("zone_a_colour", 0x03A, 0x0F, COLOURS, 0),
    ("zone_b_colour", 0x03B, 0x0F, COLOURS, 0),
    ("gps_enabled", 0x040, 0x01, "bool", 0),
    ("gps_distance_imperial", 0x040, 0x02, "bool", 0),
    ("gps_mode", 0x040, 0x0C, GPSMODE, 0),
    ("gps_speed_unit", 0x040, 0x30, SPEEDU, 0),
    ("gps_display_dms", 0x040, 0x40, "bool", 0),
    ("utc_offset", 0x041, 0xFF, None, -12),                  # stored 0-25 = UTC-12..UTC+13
    ("gps_report_interval_s", 0x042, 0xFF, None, 0),
    ("private_call_match", 0x060, 0x01, "bool", 0),
    ("group_call_match", 0x060, 0x02, "bool", 0),
    ("call_hold_time_s", 0x061, 0xFF, None, 0),
    ("active_retries", 0x063, 0xFF, None, 0),
    ("auto_key_lock", 0x085, 0x01, "bool", 0),
    ("knob_lock", 0x085, 0x02, "bool", 0),
    ("side_key_lock", 0x085, 0x04, "bool", 0),
    ("auto_lock_delay_s", 0x086, 0xFF, None, 0),
    ("sk1_short", 0x087, 0xFF, BUTTONS, 0),
    ("sk1_long", 0x088, 0xFF, BUTTONS, 0),
    ("sk2_short", 0x089, 0xFF, BUTTONS, 0),
    ("sk2_long", 0x08A, 0xFF, BUTTONS, 0),
    ("p1_short", 0x08D, 0xFF, BUTTONS, 0),
    ("p1_long", 0x08E, 0xFF, BUTTONS, 0),
    ("p2_short", 0x08F, 0xFF, BUTTONS, 0),
    ("p2_long", 0x090, 0xFF, BUTTONS, 0),
    ("long_press_time", 0x093, 0xFF, None, 1),               # shown 1-5, stored 0-4
]
SET_KEYS = {f[0] for f in SET_FIELDS} | {"power_on_line1", "power_on_line2"}
SET_RANGE = {"backlight_brightness": (1, 6), "utc_offset": (-12, 13), "long_press_time": (1, 5),
             "menu_exit_time": (1, 30), "gps_report_interval_s": (5, 255), "auto_lock_delay_s": (5, 60),
             "call_hold_time_s": (0, 61), "active_retries": (1, 8)}
SPEC_NOTES["settings"] = ("auto_power_off, allow_reset, backlight_duration_raw, utc_offset scaling and "
                          "several others are marked DERIVED in the spec; verify on the radio")


class PlanError(ValueError):
    pass


def _same(a, b):
    """Equal AND the same kind of value: Python has True == 1, the other platforms do not."""
    return isinstance(a, bool) == isinstance(b, bool) and a == b


def _family(mode_raw):
    return "analog" if mode_raw in (0, 2) else "digital"


# (key, offset, mask, enum|"bool"|None, family|None, [duplicate (offset, mask)])
CH_FIELDS = [
    ("forbid_tx", 0x18, 0x08, "bool", None, ()),
    ("power", 0x18, 0x06, POWER, None, ()),
    ("lone_worker", 0x18, 0x01, "bool", None, ()),
    ("bandwidth", 0x19, 0x80, BANDWIDTH, None, ()),
    ("scan_add", 0x19, 0x40, "bool", None, ()),
    ("scan_list", 0x19, 0x3C, None, None, ()),
    ("forbid_talkaround", 0x1A, 0x80, "bool", None, ()),
    ("aprs_rx", 0x1A, 0x04, "bool", None, ()),
    ("emergency_indicator", 0x1B, 0x80, "bool", None, ()),
    ("emergency_ack", 0x1B, 0x40, "bool", None, ()),
    ("emergency_system", 0x1B, 0x1F, None, None, ()),
    ("squelch", 0x1C, 0xF0, None, None, ()),
    ("aprs_report", 0x1C, 0x0C, APRS, None, ()),
    ("rx_squelch_mode", 0x26, 0x70, RXSQL, None, ()),
    ("step", 0x27, 0xF0, STEP, None, ()),
    ("signaling", 0x27, 0x0F, SIGNALING, None, ()),
    ("ptt_id_type", 0x29, 0xF0, PTTID, None, ()),
    ("radio_id_index", 0x2B, 0xFF, None, None, ()),
    # analog only
    ("vox", 0x1D, 0x80, "bool", "analog", ()),
    ("scramble", 0x1D, 0x40, "bool", "analog", ()),
    ("compander", 0x1D, 0x20, "bool", "analog", ((0x25, 0x20),)),
    ("talkback", 0x1D, 0x10, "bool", "analog", ()),
    ("ptt_id_display", 0x1F, 0x40, "bool", "analog", ((0x26, 0x80),)),
    ("ptt_id", 0x1F, 0x3F, None, "analog", ()),
    # digital only
    ("encryption", 0x1D, 0x80, "bool", "digital", ()),
    ("short_data_confirm", 0x1D, 0x40, "bool", "digital", ()),
    ("tdma_direct", 0x1D, 0x20, "bool", "digital", ()),
    ("timeslot", 0x1D, 0x10, SLOT, "digital", ()),
    ("color_code", 0x1D, 0x0F, None, "digital", ()),
    ("private_confirm", 0x1F, 0x40, "bool", "digital", ()),
    ("rx_group", 0x1F, 0x3F, None, "digital", ()),
    ("encryption_key", 0x2A, 0xFF, None, "digital", ()),
    ("aprs_report_channel", 0x20, 0xFF, None, "digital", ()),     # which of the 8 APRS report channels a digital channel reports on, 0-based
]
CH_KEYS = {f[0] for f in CH_FIELDS}
REF_KEYS = {"rx_group", "scan_list"}          # may be given by name
CH_MAX = {"aprs_report_channel": 7}            # fields whose byte is wider than the values the vendor software offers
CH_ALLOWED = CH_KEYS | {"number", "name", "mode", "rx", "tx", "rx_tone", "tx_tone", "tx_contact"}


def _rev(enum):
    return {v: k for k, v in enum.items()}


def _unique_ref(names, idx):
    """name for idx if it is unique among `names` (dict idx->name), else idx."""
    n = names.get(idx)
    if n and sum(1 for v in names.values() if v == n) == 1:
        return n
    return idx


def _resolve_ref(v, names, what, old=None):
    """Resolve a reference given as number or name. Names are looked up in the *pre-edit* state
    first (the document was exported before the edit, so a rename in the same edit must not break
    references), then in the post-edit state."""
    if isinstance(v, int) and not isinstance(v, bool):
        return v
    for table in (old or {}, names):
        hits = [i for i, n in table.items() if n == v]
        if len(hits) == 1:
            return hits[0]
        if len(hits) > 1:
            raise PlanError(f"{what} {v!r}: ambiguous name, use the number")
    raise PlanError(f"{what} {v!r}: no such name")


class Codeplug:
    def __init__(self, image):
        self.img = image

    # ================================================================ channels
    def channel_count(self):
        if not self.img.has(CH_FIRST):
            return 0
        p = self.img.page(CH_FIRST)
        n = p[0] | (p[1] << 8)
        return 0 if n == 0xFFFF else n

    @staticmethod
    def _ch_loc(n):
        if n <= 84:
            return CH_FIRST, 0x10 + (n - 1) * CH_SIZE
        return CH_FIRST + 1 + (n - 85) // 85, ((n - 85) % 85) * CH_SIZE

    def _ch_rec(self, n, create=False):
        pid, off = self._ch_loc(n)
        if pid > CH_LAST:
            raise PlanError(f"channel {n} is out of range")
        return self.img.page(pid, create=create)[off:off + CH_SIZE]

    @staticmethod
    def _txc_loc(n):
        if n <= 2047:
            return TXC_A, (n - 1) * 2
        return TXC_B, (n & 0x7FF) * 2

    def _tx_index(self, n):
        pid, off = self._txc_loc(n)
        if not self.img.has(pid):
            return 0
        p = self.img.page(pid)
        return ((p[off] >> 4) << 8) | p[off + 1]

    def decode_channel(self, rec, n=0, names=None):
        names = names or {}
        mode_raw = rec[0x18] >> 4
        fam = _family(mode_raw)
        d = {"number": n, "name": decode_str(rec[0:16]),
             "mode": MODES.get(mode_raw, mode_raw)}
        try:
            d["rx"] = decode_freq(rec[0x10:0x14])
        except CodecError:
            d["rx"] = "raw:" + bytes(rec[0x10:0x14]).hex()
        try:
            d["tx"] = decode_freq(rec[0x14:0x18])
        except CodecError:
            d["tx"] = "raw:" + bytes(rec[0x14:0x18]).hex()
        d["rx_tone"] = decode_tone(rec[0x21:0x23])
        d["tx_tone"] = decode_tone(rec[0x23:0x25])
        for key, off, mask, kind, family, _dup in CH_FIELDS:
            if family and family != fam:
                continue
            raw = get_bits(rec, off, mask)
            if kind == "bool":
                v = bool(raw)
            elif isinstance(kind, dict):
                v = kind.get(raw, raw)
            else:
                v = raw
            if key == "radio_id_index" and raw == 0xFF:
                v = None
            elif key == "rx_group" and "rx_groups" in names:
                v = _unique_ref(names["rx_groups"], raw) if raw else 0
            elif key == "scan_list" and "scan_lists" in names:
                v = _unique_ref(names["scan_lists"], raw) if raw else 0
            d[key] = v
        return d

    def _apply_channel(self, rec, d, n, names):
        cur = self.decode_channel(rec, n, names)
        unknown = set(d) - CH_ALLOWED
        if unknown:
            raise PlanError(f"channel {n}: unknown field(s) {sorted(unknown)}")
        # mode first: it redefines bytes 0x1D / 0x1F
        if "mode" in d and d["mode"] != cur["mode"]:
            m = d["mode"]
            raw = _rev(MODES).get(m, m)
            if raw not in MODES:
                raise PlanError(f"channel {n}: bad mode {m!r}")
            if _family(raw) != _family(rec[0x18] >> 4):
                rec[0x1D] = 0
                rec[0x1F] &= 0x80
                if _family(raw) == "digital":
                    rec[0x1D] = 0x01          # color code 1, TS1
            rec[0x18] = (rec[0x18] & 0x0F) | (raw << 4)
            cur = self.decode_channel(rec, n, names)
        fam = _family(rec[0x18] >> 4)
        if "name" in d and d["name"] != cur["name"]:
            check_ascii(d["name"], 16, f"channel {n} name")
            rec[0:16] = encode_str(d["name"], 16, pad=0x00, terminate=False)
        for k, off in (("rx", 0x10), ("tx", 0x14)):
            if k in d and d[k] != cur[k]:
                v = d[k]
                if isinstance(v, str) and v.startswith("raw:"):
                    rec[off:off + 4] = bytes.fromhex(v[4:])
                else:
                    rec[off:off + 4] = encode_freq(v)
        for k, off in (("rx_tone", 0x21), ("tx_tone", 0x23)):
            if k in d and d[k] != cur[k]:
                rec[off:off + 2] = encode_tone(d[k])
        for key, off, mask, kind, family, dups in CH_FIELDS:
            if key not in d:
                continue
            if family and family != fam:
                if d[key] not in (None, False, 0):
                    raise PlanError(f"channel {n}: '{key}' only applies to {family} channels")
                continue
            v = d[key]
            if key in REF_KEYS and not (isinstance(v, int) and not isinstance(v, bool)):
                tkey = "rx_groups" if key == "rx_group" else "scan_lists"
                v = _resolve_ref(v, names.get(tkey, {}), f"channel {n} {key}", names.get(tkey + "_old"))
            if kind == "bool" and not isinstance(v, bool):
                raise PlanError(f"channel {n}: '{key}' must be true/false")
            if v == cur.get(key) and type(v) is type(cur.get(key)):
                continue
            if key == "radio_id_index" and v is None:
                raw = 0xFF
            elif kind == "bool":
                if not isinstance(v, bool):
                    raise PlanError(f"channel {n}: '{key}' must be true/false")
                raw = int(v)
            elif isinstance(kind, dict):
                raw = v if isinstance(v, int) and v in kind else _rev(kind).get(v)
                if raw is None:
                    raise PlanError(f"channel {n}: '{key}' must be one of {list(kind.values())}, got {v!r}")
            else:
                if not isinstance(v, int) or isinstance(v, bool):
                    raise PlanError(f"channel {n}: '{key}' must be an integer")
                if key in CH_MAX and not 0 <= v <= CH_MAX[key]:
                    raise PlanError(f"channel {n}: '{key}' must be 0 to {CH_MAX[key]}")
                raw = v
            try:
                set_bits(rec, off, mask, raw)
                for doff, dmask in dups:
                    set_bits(rec, doff, dmask, raw)
            except CodecError as e:
                raise PlanError(f"channel {n}: '{key}': {e}")

    def decode_channels(self, names=None):
        out = []
        for n in range(1, self.channel_count() + 1):
            d = self.decode_channel(self._ch_rec(n), n, names)
            if self.img.has(TXC_A) or self.img.has(TXC_B):
                if d["mode"] in ("digital", "fixed_digital"):
                    idx = self._tx_index(n)
                    tg = (names or {}).get("talk_groups", {})
                    d["tx_contact"] = _unique_ref(tg, idx) if idx else 0
            out.append(d)
        return out

    # ================================================================ VFO A / VFO B
    # Two ordinary 48-byte channel records at the end of block 0x41 (spec: "0x41 - VFO A / VFO B Channel Records").
    # They are the "vfo" section of export()/apply(). The VFO talk group lives in block
    # 0x43 and the reference implementation leaves it read-only, so it is not editable here either. A VFO has no
    # name of its own (the bytes are blank on a factory radio), so the name cannot be changed.
    def _vfo_rec(self, which):
        if which not in VFO_OFFSETS:
            raise PlanError(f"unknown VFO {which!r}: use 'a' or 'b'")
        if not self.img.has(VFO_PAGE):
            raise PlanError(f"this image has no VFO block (0x{VFO_PAGE:02X})")
        if self.channel_count() > VFO_MAX_CHANNELS:
            raise PlanError("the channel list reaches the VFO records: refusing to touch them")
        o = VFO_OFFSETS[which]
        return self.img.page(VFO_PAGE)[o:o + CH_SIZE]

    def decode_vfo(self):
        """{'a': {...}, 'b': {...}} in the channel field vocabulary, without 'number', 'name' or 'tx_contact'.
        Empty when the image has no block 0x41."""
        if not self.img.has(VFO_PAGE):
            return {}
        names = self._names()
        out = {}
        for w in VFO_OFFSETS:
            d = self.decode_channel(bytes(self._vfo_rec(w)), 0, names)
            for k in ("number", "name"):
                d.pop(k, None)
            out[w] = d
        return out

    def apply_vfo(self, vfo):
        extra = set(vfo) - set(VFO_OFFSETS)
        if extra:
            raise PlanError(f"unknown VFO key(s): {sorted(extra)}")
        names = self._names()
        saved = {w: bytes(self._vfo_rec(w)) for w in VFO_OFFSETS}
        try:
            for w, d in vfo.items():
                d = dict(d)
                d.pop("number", None)
                if "tx_contact" in d:
                    raise PlanError("the VFO talk group is not editable (the protocol notes call it read-only)")
                if "name" in d:
                    raise PlanError("a VFO has no name")
                rec = self._vfo_rec(w)
                cur = self.decode_channel(bytes(rec), 0, names)
                if "mode" in d and d["mode"] != cur["mode"]:
                    # Switching analog <-> digital redefines some fields. Values that just repeat what the VFO had
                    # (an edited export carries all of them) are ignored; a real change to a field the new mode
                    # does not have is still refused by _apply_channel.
                    d = {k: v for k, v in d.items() if k == "mode" or k not in cur or v != cur[k]}
                self._apply_channel(rec, d, f"VFO {w.upper()}", names)
        except Exception:
            for w, b in saved.items():          # a refused edit changes nothing, not even part of it
                self._vfo_rec(w)[:] = b
            raise

    # ================================================================ one-key operation (One Touch Call, Fun+)
    def decode_one_key(self):
        """{'one_touch_call': [5 entries], 'fun_plus': [10 entries]}; empty when the image has no settings block."""
        if not self.img.has(SET_BLOCK):
            return {}
        p = self.img.page(SET_BLOCK)
        out = {}
        for name, t in ONE_KEY_TABLES.items():
            rows = []
            for i in range(t["count"]):
                o = t["base"] + i * t["stride"]
                d = {"index": i + 1}
                for key, off, size, enum in t["fields"]:
                    raw = int.from_bytes(bytes(p[o + off:o + off + size]), "little")
                    d[key] = enum.get(raw, raw) if enum else raw
                rows.append(d)
            out[name] = rows
        return out

    def apply_one_key(self, doc):
        extra = set(doc) - set(ONE_KEY_TABLES)
        if extra:
            raise PlanError(f"unknown one-key table(s): {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(SET_BLOCK):
            raise PlanError("this image has no settings block (0x04)")
        p = self.img.page(SET_BLOCK)
        saved = bytes(p)
        try:
            for name, rows in doc.items():
                t = ONE_KEY_TABLES[name]
                if not isinstance(rows, list) or len(rows) != t["count"]:
                    raise PlanError(f"{name} needs exactly {t['count']} entries")
                for i, row in enumerate(rows):
                    if row.get("index", i + 1) != i + 1:
                        raise PlanError(f"{name}: entry {i + 1} has index {row.get('index')!r}: keep entries in order")
                    keys = {k for k, _, _, _ in t["fields"]}
                    bad = set(row) - keys - {"index"}
                    if bad:
                        raise PlanError(f"{name} {i + 1}: unknown field(s) {sorted(bad)}")
                    o = t["base"] + i * t["stride"]
                    before = bytes(p[o:o + t["stride"]])
                    for key, off, size, enum in t["fields"]:
                        if key not in row:
                            continue
                        v = row[key]
                        if enum:
                            raw = v if isinstance(v, int) and not isinstance(v, bool) and v in enum else _rev(enum).get(v)
                            if raw is None:
                                raise PlanError(f"{name} {i + 1}: '{key}' must be one of {list(enum.values())}, got {v!r}")
                        else:
                            if not isinstance(v, int) or isinstance(v, bool) or not 0 <= v < 256 ** size:
                                raise PlanError(f"{name} {i + 1}: '{key}' must be a whole number from 0 to {256 ** size - 1}")
                            raw = v
                        new = raw.to_bytes(size, "little")
                        if bytes(p[o + off:o + off + size]) != new:           # touch only what changed
                            p[o + off:o + off + size] = new
                    if name == "analog_call" and bytes(p[o:o + t["stride"]]) != before:
                        ctype, cid = p[o], p[o + 1]
                        if ctype not in ANALOG_CALL_ID_MAX:
                            pass                                       # a type the vendor software cannot make: nothing to check against
                        elif ctype == 0 and cid != 0:
                            raise PlanError(f"analog_call {i + 1}: 'call_id' must be 0 when the call type is off")
                        elif cid > ANALOG_CALL_ID_MAX[ctype]:
                            raise PlanError(f"analog_call {i + 1}: 'call_id' must be 0 to {ANALOG_CALL_ID_MAX[ctype]} for call type {ANALOG_CALL_TYPE[ctype]}")
        except Exception:
            p[:] = saved                                       # a refused edit changes nothing, not even part of it
            raise

    # ================================================================ DTMF
    @staticmethod
    def _dt_text(raw):
        out = ""
        for b in raw:
            if b > 0x0F:
                break
            out += DT_CHARS[b]
        return out

    def decode_dtmf(self):
        """DTMF settings and the sixteen encode entries; empty when the image has no block 0x06. Values the radio holds that
        the vendor software cannot produce decode as 'raw:N' so that nothing is lost or silently normalised."""
        if not self.img.has(DT_BLOCK):
            return {}
        p = bytes(self.img.page(DT_BLOCK))
        out = {"side_tone": bool(p[DT_SIDE_TONE] & 1)}
        for key, off, base, step, lo, hi in DT_NUM:
            out[key] = base + step * p[off] if lo <= p[off] <= hi else f"raw:{p[off]}"
        out["self_id"] = self._dt_text(p[DT_SELF_ID:DT_SELF_ID + 3])
        for key, off in DT_TEXT:
            out[key] = self._dt_text(p[off:off + DT_ENTRY])
        out["group_code"] = DT_GROUP_NAMES.get(p[DT_GROUP], f"raw:{p[DT_GROUP]}")
        out["interval_sign"] = DT_SIGN_NAMES.get(p[DT_SIGN], f"raw:{p[DT_SIGN]}")
        out["auto_answer"] = DT_ANSWER_NAMES.get(p[DT_ANSWER], f"raw:{p[DT_ANSWER]}")
        out["ptt_id_pause"] = p[DT_PAUSE] if p[DT_PAUSE] == 0 or 5 <= p[DT_PAUSE] <= 75 else f"raw:{p[DT_PAUSE]}"
        out["encode"] = [self._dt_text(p[i * DT_ENTRY:(i + 1) * DT_ENTRY]) for i in range(DT_ENTRIES)]
        return out

    @staticmethod
    def _dt_code(v, maxlen, what):
        if not isinstance(v, str) or len(v) > maxlen or any(c not in DT_CHARS for c in v):
            raise PlanError(f"dtmf: {what} must be up to {maxlen} characters from 0-9, A-D, * and #")
        return bytes(DT_CHARS.index(c) for c in v).ljust(maxlen, b"\xff")

    def apply_dtmf(self, doc):
        """Make the DTMF settings equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("dtmf must be an object")
        extra = set(doc) - set(DT_KEYS)
        if extra:
            raise PlanError(f"dtmf: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(DT_BLOCK):
            raise PlanError("this image has no DTMF block (0x06)")
        cur = self.decode_dtmf()
        p = self.img.page(DT_BLOCK)
        saved = bytes(p)
        num = {k: (off, base, step, lo, hi) for k, off, base, step, lo, hi in DT_NUM}
        text = dict(DT_TEXT)
        try:
            for key, v in doc.items():
                if key != "encode" and _same(v, cur[key]):
                    continue                                    # unchanged values are never re-validated or rewritten
                if key == "side_tone":
                    if not isinstance(v, bool):
                        raise PlanError("dtmf: side_tone must be true or false")
                    p[DT_SIDE_TONE] = (p[DT_SIDE_TONE] & 0xFE) | int(v)
                elif key in num:
                    off, base, step, lo, hi = num[key]
                    if isinstance(v, bool) or not isinstance(v, int) or (v - base) % step or not lo <= (v - base) // step <= hi:
                        raise PlanError(f"dtmf: {key} must be {base + step * lo} to {base + step * hi} in steps of {step}")
                    p[off] = (v - base) // step
                elif key == "self_id":
                    if not isinstance(v, str) or len(v) != 3 or not v.isascii() or not v.isdigit():
                        raise PlanError("dtmf: self_id must be exactly three digits")
                    p[DT_SELF_ID:DT_SELF_ID + 3] = bytes(int(c) for c in v)
                elif key in text:
                    p[text[key]:text[key] + DT_ENTRY] = self._dt_code(v, DT_ENTRY, key)
                elif key == "group_code":
                    names = {n: b for b, n in DT_GROUP_NAMES.items()}
                    if not isinstance(v, str) or v not in names:
                        raise PlanError("dtmf: group_code must be off, A, B, C, D, * or #")
                    p[DT_GROUP] = names[v]
                elif key == "interval_sign":
                    names = {n: b for b, n in DT_SIGN_NAMES.items()}
                    if not isinstance(v, str) or v not in names:
                        raise PlanError("dtmf: interval_sign must be A, B, C, D, * or #")
                    p[DT_SIGN] = names[v]
                elif key == "auto_answer":
                    names = {n: b for b, n in DT_ANSWER_NAMES.items()}
                    if not isinstance(v, str) or v not in names:
                        raise PlanError("dtmf: auto_answer must be off, alert_tone or alert_tone_and_ack")
                    p[DT_ANSWER] = names[v]
                elif key == "ptt_id_pause":
                    if isinstance(v, bool) or not isinstance(v, int) or not (v == 0 or 5 <= v <= 75):
                        raise PlanError("dtmf: ptt_id_pause must be 0 (off) or 5 to 75 seconds")
                    p[DT_PAUSE] = v
                elif key == "encode":
                    if not isinstance(v, list) or len(v) != DT_ENTRIES:
                        raise PlanError(f"dtmf: encode needs exactly {DT_ENTRIES} entries")
                    for i, e in enumerate(v):
                        if _same(e, cur["encode"][i]):
                            continue
                        p[i * DT_ENTRY:(i + 1) * DT_ENTRY] = self._dt_code(e, DT_ENTRY, f"encode entry {i + 1}")
        except Exception:
            p[:] = saved
            raise

    # ================================================================ Two Tone
    @staticmethod
    def _tt_name(raw):
        out = ""
        for i in range(0, 32, 2):
            u = raw[i] | (raw[i + 1] << 8)
            if u == 0:
                break
            out += chr(u) if 0x20 <= u <= 0x7E else "?"
        return out

    @staticmethod
    def _tt_freq(raw):
        w = raw[0] | (raw[1] << 8)
        return w / 10 if TT_FREQ_LO <= w <= TT_FREQ_HI else f"raw:{w}"

    def decode_two_tone(self):
        """Two Tone timing, tone frequencies, decode table and encode entries; empty when the image has no block 0x03.
        Values the vendor software cannot produce decode as 'raw:N' so that nothing is lost or silently normalised."""
        if not self.img.has(TT_BLOCK):
            return {}
        p = bytes(self.img.page(TT_BLOCK))
        out = {}
        for key, off, lo, hi in TT_TIME:
            out[key] = p[off] * 100 if lo <= p[off] <= hi else f"raw:{p[off]}"
        for key, off in TT_FREQ:
            out[key] = self._tt_freq(p[off:off + 2])
        out["idle_ack"] = bool(p[TT_FLAGS] & 1)
        out["side_tone"] = bool(p[TT_FLAGS] & 2)
        out["auto_reset"] = p[TT_RESET] if p[TT_RESET] >= 1 else f"raw:{p[TT_RESET]}"
        out["decode"] = []
        for i in range(4):
            o = TT_DEC + i * 4
            out["decode"].append({"format": TT_FORMATS.get(p[o], f"raw:{p[o]}"), "call_type": TT_CALLS.get(p[o + 1], f"raw:{p[o + 1]}"),
                                  "reply": TT_REPLIES.get(p[o + 2], f"raw:{p[o + 2]}")})
        n = p[TT_COUNT] if p[TT_COUNT] != 0xFF else 0
        out["encode"] = []
        for i in range(min(n, TT_ENC_MAX)):
            o = TT_ENC + i * TT_ENC_SIZE
            out["encode"].append({"name": self._tt_name(p[o:o + 32]), "type": TT_TYPES.get(p[o + 32], f"raw:{p[o + 32]}"),
                                  "first": self._tt_freq(p[o + 34:o + 36]), "second": self._tt_freq(p[o + 36:o + 38])})
        return out

    @staticmethod
    def _tt_freq_word(v, what):
        if isinstance(v, bool) or not isinstance(v, (int, float)):
            raise PlanError(f"two_tone: {what} must be a number of hertz")
        t = round(v * 10)
        if abs(v * 10 - t) > 1e-6 or not TT_FREQ_LO <= t <= TT_FREQ_HI:
            raise PlanError(f"two_tone: {what} must be 288.5 to 3106.8 Hz in steps of 0.1")
        return t.to_bytes(2, "little")

    @staticmethod
    def _tt_pick(names, v, what, extra=""):
        table = {n: b for b, n in names.items() if not (names is TT_REPLIES and b == 0xFF) and not (names is TT_TYPES and b == 0xFE)}
        if not isinstance(v, str) or v not in table:
            raise PlanError(f"two_tone: {what} must be one of {', '.join(table)}{extra}")
        return table[v]

    def apply_two_tone(self, doc):
        """Make the Two Tone settings equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("two_tone must be an object")
        extra = set(doc) - set(TT_KEYS)
        if extra:
            raise PlanError(f"two_tone: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(TT_BLOCK):
            raise PlanError("this image has no Two Tone block (0x03)")
        cur = self.decode_two_tone()
        p = self.img.page(TT_BLOCK)
        saved = bytes(p)
        times = {k: (off, lo, hi) for k, off, lo, hi in TT_TIME}
        freqs = dict(TT_FREQ)
        try:
            for key, v in doc.items():
                if key not in ("decode", "encode") and _same(v, cur[key]):
                    continue                                    # unchanged values are never re-validated or rewritten
                if key in times:
                    off, lo, hi = times[key]
                    if isinstance(v, bool) or not isinstance(v, int) or v % 100 or not lo <= v // 100 <= hi:
                        raise PlanError(f"two_tone: {key} must be {lo * 100} to {hi * 100} ms in steps of 100")
                    p[off] = v // 100
                elif key in freqs:
                    p[freqs[key]:freqs[key] + 2] = self._tt_freq_word(v, key)
                elif key in ("idle_ack", "side_tone"):
                    if not isinstance(v, bool):
                        raise PlanError(f"two_tone: {key} must be true or false")
                    bit = 1 if key == "idle_ack" else 2
                    p[TT_FLAGS] = (p[TT_FLAGS] & ~bit & 0xFF) | (bit if v else 0)
                elif key == "auto_reset":
                    if isinstance(v, bool) or not isinstance(v, int) or not 1 <= v <= 255:
                        raise PlanError("two_tone: auto_reset must be 1 to 255 seconds")
                    p[TT_RESET] = v
                elif key == "decode":
                    if not isinstance(v, list) or len(v) != 4:
                        raise PlanError("two_tone: decode needs exactly 4 rows")
                    for i, r in enumerate(v):
                        if not isinstance(r, dict) or set(r) != {"format", "call_type", "reply"}:
                            raise PlanError(f"two_tone: decode row {i + 1} needs format, call_type and reply")
                        o = TT_DEC + i * 4
                        if r["format"] != cur["decode"][i]["format"]:
                            p[o] = self._tt_pick(TT_FORMATS, r["format"], f"decode row {i + 1} format", " (Long A to C are not supported)")
                        if r["call_type"] != cur["decode"][i]["call_type"]:
                            p[o + 1] = self._tt_pick(TT_CALLS, r["call_type"], f"decode row {i + 1} call_type")
                        if r["reply"] != cur["decode"][i]["reply"]:
                            p[o + 2] = self._tt_pick(TT_REPLIES, r["reply"], f"decode row {i + 1} reply")
                elif key == "encode":
                    if not isinstance(v, list) or not 1 <= len(v) <= TT_ENC_MAX:
                        raise PlanError(f"two_tone: encode needs 1 to {TT_ENC_MAX} entries")
                    old = cur["encode"]
                    for i, e in enumerate(v):
                        if not isinstance(e, dict) or set(e) != {"name", "type", "first", "second"}:
                            raise PlanError(f"two_tone: encode entry {i + 1} needs name, type, first and second")
                        o = TT_ENC + i * TT_ENC_SIZE
                        was = old[i] if i < len(old) else None
                        if was is not None and _same(e, was):
                            continue
                        if was is None or e["name"] != was["name"]:
                            n = e["name"]
                            if not isinstance(n, str) or not 1 <= len(n) <= 16 or not all(0x20 <= ord(c) <= 0x7E for c in n):
                                raise PlanError(f"two_tone: encode entry {i + 1} name must be 1 to 16 printable ASCII characters")
                            p[o:o + 32] = b"".join(ord(c).to_bytes(2, "little") for c in n).ljust(32, b"\x00")
                        if was is None or e["type"] != was["type"]:
                            p[o + 32] = self._tt_pick(TT_TYPES, e["type"], f"encode entry {i + 1} type")
                        if was is None or not _same(e["first"], was["first"]):
                            p[o + 34:o + 36] = self._tt_freq_word(e["first"], f"encode entry {i + 1} first")
                        if was is None or not _same(e["second"], was["second"]):
                            p[o + 36:o + 38] = self._tt_freq_word(e["second"], f"encode entry {i + 1} second")
                    if len(v) < len(old):                          # blank the vacated slots like a never-used one
                        pad = bytes(p[TT_ENC + (TT_ENC_MAX - 1) * TT_ENC_SIZE:TT_ENC + TT_ENC_MAX * TT_ENC_SIZE]) if len(old) < TT_ENC_MAX else bytes(TT_ENC_SIZE)
                        for i in range(len(v), len(old)):
                            p[TT_ENC + i * TT_ENC_SIZE:TT_ENC + (i + 1) * TT_ENC_SIZE] = pad
                    if len(v) != len(old):
                        p[TT_COUNT] = len(v)
        except Exception:
            p[:] = saved
            raise

    # ================================================================ Five Tone
    @staticmethod
    def _ft_digits(b):
        """The symbols of a digit field (0xFF after the last one). Anything else decodes as raw:<hex> so nothing is lost."""
        out, ended = "", False
        for c in b:
            if c == 0xFF:
                ended = True
            elif c <= 0x0F and not ended:
                out += FT_SYMBOLS[c]
            else:
                return "raw:" + bytes(b).hex()
        return out

    @staticmethod
    def _ft_text(b):
        n = next((i for i, c in enumerate(b) if c in (0, 0xFF)), len(b))
        if not all(0x20 <= c <= 0x7E for c in b[:n]) or any(c not in (0, 0xFF) for c in b[n:]):
            return "raw:" + bytes(b).hex()
        return bytes(b[:n]).decode("ascii")

    @staticmethod
    def _ft_num(spec, b):
        v = spec(b)
        return f"raw:{b}" if v is None else v

    def decode_five_tone(self):
        """Five Tone settings, message codes, PTT ID start and end and special calls; empty when the image has no block 0x03.
        Values the vendor software cannot produce decode as 'raw:...' and are kept unless changed."""
        if not self.img.has(TT_BLOCK):
            return {}
        p = bytes(self.img.page(TT_BLOCK))
        pick = lambda names, b: names.get(b, f"raw:{b}")
        out = {"self_id": self._ft_digits(p[FT_SELF:FT_SELF + FT_SELF_MAX]), "decode_standard": pick(FT_STANDARDS, p[FT_STD]),
               "decode_response": pick(FT_RESPONSES, p[FT_RESP])}
        for key, (off, dec, _enc, _what) in FT_NUMS.items():
            out[key] = self._ft_num(dec, p[off])
        out["messages"] = []
        for i in range(FT_MSG_N):
            o = FT_MSG + i * FT_MSG_SIZE
            out["messages"].append({"function": pick(FT_FUNCS, p[o]), "response": pick(FT_RESPONSES, p[o + 1]),
                                    "code": self._ft_digits(p[o + FT_MSG_CODE:o + FT_MSG_CODE + FT_MSG_CODE_MAX])})
        for key, o in FT_PTT.items():
            out[key] = {"id": self._ft_digits(p[o:o + FT_PTT_MAX]), "standard": pick(FT_STANDARDS, p[o + 0x10]), "tone_long": self._ft_num(FT_TONE[0], p[o + 0x11])}
        out["special_calls"] = []
        for i in range(FT_SC_N):
            o = FT_SC + i * FT_SC_SIZE
            out["special_calls"].append({
                "call_type": pick(FT_CALLS, p[o]), "other_side_code": self._ft_digits(p[o + 1:o + 1 + FT_SC_OTHER_MAX]),
                "delimiter": pick(FT_DELIMS, p[o + 6]), "standard": pick(FT_STANDARDS, p[o + 7]), "tone_long": self._ft_num(FT_TONE[0], p[o + 8]),
                "data_code": self._ft_digits(p[o + FT_SC_DATA:o + FT_SC_DATA + FT_SC_DATA_MAX]), "name": self._ft_text(p[o + FT_SC_NAME:o + FT_SC_NAME + 16])})
        return out

    @staticmethod
    def _ft_pick(names, v, what):
        table = {n: b for b, n in names.items()}
        if not isinstance(v, str) or v not in table:
            raise PlanError(f"five_tone: {what} must be one of {', '.join(table)}")
        return table[v]

    @staticmethod
    def _ft_number(spec, v, what):
        enc, text = (spec[2], spec[3]) if len(spec) == 4 else (spec[1], spec[2])
        b = None if isinstance(v, bool) or not isinstance(v, int) else enc(v)
        if b is None:
            raise PlanError(f"five_tone: {what} must be {text}")
        return b

    @staticmethod
    def _ft_put_digits(p, o, width, v, what, lo=0):
        if not isinstance(v, str) or not lo <= len(v) <= width or any(c not in FT_SYMBOLS for c in v):
            raise PlanError(f"five_tone: {what} must be {lo} to {width} symbols from 0-9 and A-F")
        p[o:o + width] = bytes(FT_SYMBOLS.index(c) for c in v).ljust(width, b"\xff")

    def apply_five_tone(self, doc):
        """Make the Five Tone settings equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("five_tone must be an object")
        extra = set(doc) - set(FT_KEYS)
        if extra:
            raise PlanError(f"five_tone: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(TT_BLOCK):
            raise PlanError("this image has no Five Tone block (0x03)")
        cur = self.decode_five_tone()
        p = self.img.page(TT_BLOCK)
        saved = bytes(p)

        def fields(o, new, old, spec, what):
            """Write the fields of one entry that differ from the old one. spec: key -> (offset, writer)."""
            for k, (off, put) in spec.items():
                if old is None or not _same(new[k], old[k]):
                    put(o + off, new[k], f"{what} {k}")

        pick = lambda names: lambda off, v, w: p.__setitem__(off, self._ft_pick(names, v, w))
        tone = lambda off, v, w: p.__setitem__(off, self._ft_number(FT_TONE, v, w))
        digits = lambda width, lo=0: lambda off, v, w: self._ft_put_digits(p, off, width, v, w, lo)

        def name(off, v, w):
            if not isinstance(v, str) or len(v) > 16 or not all(0x20 <= ord(c) <= 0x7E for c in v):
                raise PlanError(f"five_tone: {w} must be up to 16 printable ASCII characters")
            p[off:off + 16] = v.encode("ascii").ljust(16, b"\x00")
        try:
            for key, v in doc.items():
                if key not in ("messages", "bot", "eot", "special_calls") and _same(v, cur[key]):
                    continue                                    # unchanged values are never re-validated or rewritten
                if key == "self_id":
                    self._ft_put_digits(p, FT_SELF, FT_SELF_MAX, v, "self_id", 1)
                elif key == "decode_standard":
                    p[FT_STD] = self._ft_pick(FT_STANDARDS, v, key)
                elif key == "decode_response":
                    p[FT_RESP] = self._ft_pick(FT_RESPONSES, v, key)
                elif key in FT_NUMS:
                    p[FT_NUMS[key][0]] = self._ft_number(FT_NUMS[key], v, key)
                elif key == "messages":
                    if not isinstance(v, list) or len(v) != FT_MSG_N:
                        raise PlanError(f"five_tone: messages needs exactly {FT_MSG_N} entries")
                    for i, e in enumerate(v):
                        if not isinstance(e, dict) or set(e) != FT_MSG_KEYS:
                            raise PlanError(f"five_tone: message {i + 1} needs function, response and code")
                        fields(FT_MSG + i * FT_MSG_SIZE, e, cur["messages"][i], {"function": (0, pick(FT_FUNCS)), "response": (1, pick(FT_RESPONSES)),
                               "code": (FT_MSG_CODE, digits(FT_MSG_CODE_MAX, 1))}, f"message {i + 1}")
                elif key in FT_PTT:
                    if not isinstance(v, dict) or set(v) != FT_PTT_KEYS:
                        raise PlanError(f"five_tone: {key} needs id, standard and tone_long")
                    fields(FT_PTT[key], v, cur[key], {"id": (0, digits(FT_PTT_MAX)), "standard": (0x10, pick(FT_STANDARDS)), "tone_long": (0x11, tone)}, key)
                elif key == "special_calls":
                    if not isinstance(v, list) or len(v) != FT_SC_N:
                        raise PlanError(f"five_tone: special_calls needs exactly {FT_SC_N} entries")
                    for i, e in enumerate(v):
                        if not isinstance(e, dict) or set(e) != FT_SC_KEYS:
                            raise PlanError(f"five_tone: special call {i + 1} needs call_type, other_side_code, delimiter, standard, tone_long, data_code and name")
                        fields(FT_SC + i * FT_SC_SIZE, e, cur["special_calls"][i], {
                            "call_type": (0, pick(FT_CALLS)), "other_side_code": (1, digits(FT_SC_OTHER_MAX)), "delimiter": (6, pick(FT_DELIMS)),
                            "standard": (7, pick(FT_STANDARDS)), "tone_long": (8, tone), "data_code": (FT_SC_DATA, digits(FT_SC_DATA_MAX)),
                            "name": (FT_SC_NAME, name)}, f"special call {i + 1}")
        except Exception:
            p[:] = saved
            raise

    # ================================================================ MDC1200
    @staticmethod
    def _md_name(b):
        out = []
        for c in b:
            if c in (0x00, 0xFF):
                break
            out.append(chr(c) if 0x20 <= c <= 0x7E else "?")
        return "".join(out)

    def decode_mdc1200(self):
        """MDC1200 settings and contact table; empty when the image has no block 0x06.
        Values the vendor software cannot produce decode as 'raw:N' so that nothing is lost or silently normalised."""
        if not self.img.has(MD_BLOCK):
            return {}
        p = bytes(self.img.page(MD_BLOCK))
        out = {}
        v = p[MD_PERSONAL] | p[MD_PERSONAL + 1] << 8
        out["personal_id"] = f"{v:04X}" if 1 <= v <= MD_PERSONAL_MAX else f"raw:{v}"
        g = p[MD_GROUP] | (p[MD_GROUP + 1] & 0x0F) << 8
        out["group_id"] = f"{g:03X}" if g <= MD_GROUP_MAX else f"raw:{g}"
        out["ptt_beep_tone"] = bool(p[MD_FLAGS] & 1)
        out["ptt_id_decode"] = bool(p[MD_FLAGS] & 2)
        b = p[MD_PRE]
        out["pre_carrier"] = (b - 9) * 50 if 15 <= b <= 109 else f"raw:{b}"
        b = p[MD_SYNC]
        out["bit_sync_length"] = b if b <= 96 else f"raw:{b}"
        b = p[MD_RESET]
        out["auto_reset"] = b if b >= 1 else f"raw:{b}"
        b = p[MD_PAUSE]
        out["ptt_id_pause"] = b if b == 0 or 5 <= b <= 75 else f"raw:{b}"
        n = p[MD_COUNT] if p[MD_COUNT] != 0xFF else 0
        out["contacts"] = []
        for i in range(min(n, MD_CMAX)):
            o = MD_CONTACTS + i * MD_CSIZE
            out["contacts"].append({"name": self._md_name(p[o:o + 16]), "type": MD_TYPES.get(p[o + 19], f"raw:{p[o + 19]}"),
                                    "id": f"{p[o + 16] | p[o + 17] << 8:04X}"})
        return out

    @staticmethod
    def _md_hex(v, digits, hi, what, lo=0):
        if not isinstance(v, str) or len(v) != digits or any(c not in "0123456789abcdefABCDEF" for c in v):
            raise PlanError(f"mdc1200: {what} must be {digits} hexadecimal digits")
        n = int(v, 16)
        if not lo <= n <= hi:
            raise PlanError(f"mdc1200: {what} must be {lo:0{digits}X} to {hi:0{digits}X}")
        return n

    def apply_mdc1200(self, doc):
        """Make the MDC1200 settings equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("mdc1200 must be an object")
        extra = set(doc) - set(MD_KEYS)
        if extra:
            raise PlanError(f"mdc1200: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(MD_BLOCK):
            raise PlanError("this image has no MDC1200 block (0x06)")
        cur = self.decode_mdc1200()
        p = self.img.page(MD_BLOCK)
        saved = bytes(p)

        def num(v, what, ok, text):
            if isinstance(v, bool) or not isinstance(v, int) or not ok(v):
                raise PlanError(f"mdc1200: {what} must be {text}")
            return v
        try:
            for key, v in doc.items():
                if key != "contacts" and _same(v, cur[key]):
                    continue                                    # unchanged values are never re-validated or rewritten
                if key == "personal_id":
                    p[MD_PERSONAL:MD_PERSONAL + 2] = self._md_hex(v, 4, MD_PERSONAL_MAX, "personal_id", 1).to_bytes(2, "little")
                elif key == "group_id":
                    g = self._md_hex(v, 3, MD_GROUP_MAX, "group_id")
                    p[MD_GROUP] = g & 0xFF
                    p[MD_GROUP + 1] = (p[MD_GROUP + 1] & 0xF0) | (g >> 8)
                elif key in ("ptt_beep_tone", "ptt_id_decode"):
                    if not isinstance(v, bool):
                        raise PlanError(f"mdc1200: {key} must be true or false")
                    bit = 1 if key == "ptt_beep_tone" else 2
                    p[MD_FLAGS] = (p[MD_FLAGS] & ~bit & 0xFF) | (bit if v else 0)
                elif key == "pre_carrier":
                    p[MD_PRE] = num(v, key, lambda n: n % 50 == 0 and 300 <= n <= 5000, "300 to 5000 ms in steps of 50") // 50 + 9
                elif key == "bit_sync_length":
                    p[MD_SYNC] = num(v, key, lambda n: 0 <= n <= 96, "0 to 96")
                elif key == "auto_reset":
                    p[MD_RESET] = num(v, key, lambda n: 1 <= n <= 255, "1 to 255 seconds")
                elif key == "ptt_id_pause":
                    p[MD_PAUSE] = num(v, key, lambda n: n == 0 or 5 <= n <= 75, "0 (off) or 5 to 75 seconds")
                elif key == "contacts":
                    if not isinstance(v, list) or not 1 <= len(v) <= MD_CMAX:
                        raise PlanError(f"mdc1200: contacts needs 1 to {MD_CMAX} entries")
                    old = cur["contacts"]
                    for i, e in enumerate(v):
                        if not isinstance(e, dict) or set(e) != {"name", "type", "id"}:
                            raise PlanError(f"mdc1200: contact {i + 1} needs name, type and id")
                        was = old[i] if i < len(old) else None
                        if was is not None and _same(e, was):
                            continue
                        o = MD_CONTACTS + i * MD_CSIZE
                        if was is None or e["name"] != was["name"]:
                            n = e["name"]
                            if not isinstance(n, str) or not 1 <= len(n) <= 16 or not all(0x20 <= ord(c) <= 0x7E for c in n):
                                raise PlanError(f"mdc1200: contact {i + 1} name must be 1 to 16 printable ASCII characters")
                            p[o:o + 16] = n.encode("ascii").ljust(16, b"\x00")
                        if was is None or e["type"] != was["type"] or e["id"] != was["id"]:
                            t = {name: b for b, name in MD_TYPES.items()}.get(e["type"]) if isinstance(e["type"], str) else None
                            if t is None:
                                raise PlanError(f"mdc1200: contact {i + 1} type must be one of private, group, all")
                            cid = self._md_hex(e["id"], 4, 0xFFFF, f"contact {i + 1} id")
                            if t == 0 and not 1 <= cid <= MD_PERSONAL_MAX:
                                raise PlanError(f"mdc1200: contact {i + 1} is private, so its id must be 0001 to DEEE")
                            if t == 1 and not 0xE000 <= cid <= 0xEFFF:
                                raise PlanError(f"mdc1200: contact {i + 1} is a group, so its id must be E000 to EFFF")
                            if t == 2 and cid != 0xEFFF:
                                raise PlanError(f"mdc1200: contact {i + 1} calls everyone, so its id must be EFFF")
                            p[o + 16:o + 18] = cid.to_bytes(2, "little")
                            p[o + 19] = t
                    if len(v) < len(old):                          # blank the vacated slots like a never-used one
                        pad = bytes(p[MD_CONTACTS + (MD_CMAX - 1) * MD_CSIZE:MD_CONTACTS + MD_CMAX * MD_CSIZE]) if len(old) < MD_CMAX else bytes(MD_CSIZE)
                        for i in range(len(v), len(old)):
                            p[MD_CONTACTS + i * MD_CSIZE:MD_CONTACTS + (i + 1) * MD_CSIZE] = pad
                    if len(v) != len(old):
                        p[MD_COUNT] = len(v)
        except Exception:
            p[:] = saved
            raise

    # ================================================================ Analog Contacts
    def decode_analog_contacts(self):
        """The analog quick-call list (block 0x06, count at 0x1FF, 32-byte entries from 0x200): name[16], then the ID as up to
        five decimal digit bytes, most significant first, 0xFF padded. A stored ID that is not that shape reads as raw:HEX."""
        if not self.img.has(AC_BLOCK):
            return {}
        p = bytes(self.img.page(AC_BLOCK))
        n = p[AC_COUNT] if p[AC_COUNT] != 0xFF else 0
        out = []
        for i in range(min(n, AC_MAX)):
            o = AC_BASE + i * AC_SIZE
            digits = []
            for b in p[o + 16:o + 21]:
                if b > 9:
                    break
                digits.append(b)
            rest = p[o + 16 + len(digits):o + 21]
            value = int("".join(map(str, digits))) if digits else 0
            ok = digits and all(b == 0xFF for b in rest) and digits[0] != 0 and value >= 1
            out.append({"name": self._md_name(p[o:o + 16]), "id": value if ok else f"raw:{p[o + 16:o + 21].hex()}"})
        return {"contacts": out}

    def apply_analog_contacts(self, doc):
        """Make the analog contact list equal `doc`; only changed entries are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("analog_contacts must be an object")
        extra = set(doc) - set(AC_KEYS)
        if extra:
            raise PlanError(f"analog_contacts: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(AC_BLOCK):
            raise PlanError("this image has no analog contact block (0x06)")
        cur = self.decode_analog_contacts()["contacts"]
        v = doc["contacts"]
        if isinstance(v, list) and any(isinstance(e, dict) and isinstance(e.get("id"), bool) for e in v):
            raise PlanError(f"analog_contacts: an id must be a whole number from 1 to {AC_ID_MAX}")
        if v == cur:
            return
        if not isinstance(v, list) or not 1 <= len(v) <= AC_MAX:
            raise PlanError(f"analog_contacts: contacts needs 1 to {AC_MAX} entries")
        p = self.img.page(AC_BLOCK)
        saved = bytes(p)
        try:
            for i, e in enumerate(v):
                if not isinstance(e, dict) or set(e) != {"name", "id"}:
                    raise PlanError(f"analog_contacts: contact {i + 1} needs name and id")
                was = cur[i] if i < len(cur) else None
                if was is not None and _same(e, was):
                    continue
                o = AC_BASE + i * AC_SIZE
                if was is None or e["name"] != was["name"]:
                    n = e["name"]
                    if not isinstance(n, str) or not 1 <= len(n) <= 16 or not all(0x20 <= ord(c) <= 0x7E for c in n):
                        raise PlanError(f"analog_contacts: contact {i + 1} name must be 1 to 16 printable ASCII characters")
                    if any(j != i and isinstance(f, dict) and f.get("name") == n for j, f in enumerate(v)):
                        raise PlanError(f"analog_contacts: contact {i + 1} name {n!r} is already used")
                    p[o:o + 16] = n.encode("ascii").ljust(16, b"\x00")
                if was is None or e["id"] != was["id"] or isinstance(e["id"], bool):
                    cid = e["id"]
                    if isinstance(cid, bool) or not isinstance(cid, int) or not 1 <= cid <= AC_ID_MAX:
                        raise PlanError(f"analog_contacts: contact {i + 1} id must be a whole number from 1 to {AC_ID_MAX}")
                    if any(j != i and isinstance(f, dict) and f.get("id") == cid for j, f in enumerate(v)):
                        raise PlanError(f"analog_contacts: contact {i + 1} id {cid} is already used")
                    p[o + 16:o + 21] = bytes(int(c) for c in str(cid)).ljust(5, b"\xff")
            if len(v) < len(cur):                       # a removed entry reads as never used: all 0xFF in name and id
                for i in range(len(v), len(cur)):
                    o = AC_BASE + i * AC_SIZE
                    p[o:o + 21] = b"\xff" * 21
            if len(v) != len(cur):
                p[AC_COUNT] = len(v)
        except Exception:
            p[:] = saved
            raise

    # ================================================================ Digital emergency systems
    def _de_entry(self, p, i):
        return bytes(p[DE_BASE + i * DE_SIZE:DE_BASE + (i + 1) * DE_SIZE])

    def decode_digital_emergency(self):
        """Digital emergency systems (block 0x10, 20-byte entries from 0x000, at most 8, no count byte: an entry is in use when its 20 bytes
        are not all 0x00 or all 0xFF, and the list is the used entries from the first slot to the last used one)."""
        if not self.img.has(DE_BLOCK):
            return {}
        p = bytes(self.img.page(DE_BLOCK))
        used = [i for i in range(DE_MAX) if self._de_entry(p, i) not in (b"\x00" * DE_SIZE, b"\xff" * DE_SIZE)]
        out = []
        for i in range((used[-1] + 1) if used else 0):
            e = self._de_entry(p, i)
            if e in (b"\x00" * DE_SIZE, b"\xff" * DE_SIZE):       # a gap inside the list keeps its place, as an unused slot
                out.append({"name": "", "alarm_type": "none", "alarm_mode": "emergency_call", "revert_channel": 0, "retries": 5,
                            "hot_mic": 10, "alarm_call_number": 1, "rx_duration": 10, "auto_emergency_call": False, "slot": "unused"})
                continue
            t, m = e[0x0A], e[0x0B]
            out.append({
                "name": self._md_name(e[:DE_NAME]),
                "alarm_type": DE_ALARM_TYPES.get(t, f"raw:{t}"),
                "alarm_mode": DE_ALARM_MODES.get(m, f"raw:{m}"),
                "revert_channel": e[0x0C] | (e[0x0D] << 8),
                "retries": e[0x0E] if 1 <= e[0x0E] <= 15 else f"raw:{e[0x0E]}",
                "hot_mic": (e[0x10] + 1) * 10 if e[0x10] <= 11 else f"raw:{e[0x10]}",
                "alarm_call_number": e[0x12] if e[0x12] >= 1 else f"raw:{e[0x12]}",
                "rx_duration": (e[0x13] + 1) * 10 if e[0x13] <= 11 else f"raw:{e[0x13]}",
                "auto_emergency_call": bool(e[0x11] & 1),
            })
        return {"systems": out}

    def apply_digital_emergency(self, doc):
        """Make the emergency system list equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("digital_emergency must be an object")
        extra = set(doc) - set(DE_KEYS)
        if extra:
            raise PlanError(f"digital_emergency: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(DE_BLOCK):
            raise PlanError("this image has no emergency block (0x10)")
        cur = self.decode_digital_emergency()["systems"]
        v = doc["systems"]
        for i, e in enumerate(v if isinstance(v, list) else []):        # 1 == True in Python: check the types before the unchanged shortcut
            if isinstance(e, dict):
                for f in ("revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration"):
                    if isinstance(e.get(f), bool):
                        raise PlanError(f"digital_emergency: system {i + 1} {f.replace('_', ' ')} must be a whole number")
                if "auto_emergency_call" in e and not isinstance(e["auto_emergency_call"], bool):
                    raise PlanError(f"digital_emergency: system {i + 1} auto emergency call must be true or false")
        if v == cur:
            return
        if not isinstance(v, list) or len(v) > DE_MAX:
            raise PlanError(f"digital_emergency: systems needs 0 to {DE_MAX} entries")
        nch = self.channel_count() if self.img.has(0x12) else 0
        fields = ("name", "alarm_type", "alarm_mode", "revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration", "auto_emergency_call")
        p = self.img.page(DE_BLOCK)
        saved = bytes(p)
        try:
            for i, e in enumerate(v):
                if not isinstance(e, dict) or not set(fields) <= set(e) <= set(fields) | {"slot"}:
                    raise PlanError(f"digital_emergency: system {i + 1} needs {', '.join(fields)}")
                was = cur[i] if i < len(cur) else None
                o = DE_BASE + i * DE_SIZE
                fresh = was is None or was.get("slot") == "unused"
                if fresh:                                # a new entry starts as the vendor software creates one
                    p[o:o + DE_SIZE] = bytes(DE_NAME) + bytes([0, 3, 0, 0, 5, 5, 0, 0, 1, 0])
                    p[o + 0x0A] = 0
                for f in fields:
                    if not fresh and e[f] == was[f] and type(e[f]) is type(was[f]):
                        continue
                    x = e[f]
                    lab = f"digital_emergency: system {i + 1} {f.replace('_', ' ')}"
                    if f == "name":
                        if not isinstance(x, str) or not 1 <= len(x) <= DE_NAME or not all(0x20 <= ord(c) <= 0x7E for c in x):
                            raise PlanError(f"{lab} must be 1 to {DE_NAME} printable ASCII characters")
                        if any(j != i and isinstance(g, dict) and g.get("name") == x for j, g in enumerate(v)):
                            raise PlanError(f"{lab} {x!r} is already used")
                        p[o:o + DE_NAME] = x.encode("ascii").ljust(DE_NAME, b"\x00")
                    elif f == "alarm_type":
                        inv = {n: k for k, n in DE_ALARM_TYPES.items()}
                        if x not in inv:
                            raise PlanError(f"{lab} must be one of {', '.join(inv)}")
                        p[o + 0x0A] = inv[x]
                    elif f == "alarm_mode":
                        inv = {n: k for k, n in DE_ALARM_MODES.items()}
                        if x not in inv:
                            raise PlanError(f"{lab} must be one of {', '.join(inv)}")
                        p[o + 0x0B] = inv[x]
                    elif f == "revert_channel":
                        if isinstance(x, bool) or not isinstance(x, int) or not 0 <= x <= max(nch, 0):
                            raise PlanError(f"{lab} must be 0 (none) or a channel number from 1 to {nch}")
                        if x and self.decode_channels()[x - 1].get("mode") not in ("digital", "fixed_digital"):
                            raise PlanError(f"{lab} must be a digital channel")
                        p[o + 0x0C], p[o + 0x0D] = x & 0xFF, x >> 8
                    elif f == "retries":
                        if isinstance(x, bool) or not isinstance(x, int) or not 1 <= x <= 15:
                            raise PlanError(f"{lab} must be a whole number from 1 to 15")
                        p[o + 0x0E] = x
                    elif f in ("hot_mic", "rx_duration"):
                        if isinstance(x, bool) or not isinstance(x, int) or x % 10 or not 10 <= x <= 120:
                            raise PlanError(f"{lab} must be 10 to 120 in steps of 10")
                        p[o + (0x10 if f == "hot_mic" else 0x13)] = x // 10 - 1
                    elif f == "alarm_call_number":
                        if isinstance(x, bool) or not isinstance(x, int) or not 1 <= x <= 255:
                            raise PlanError(f"{lab} must be a whole number from 1 to 255")
                        p[o + 0x12] = x
                    elif f == "auto_emergency_call":
                        if not isinstance(x, bool):
                            raise PlanError(f"{lab} must be true or false")
                        p[o + 0x11] = (p[o + 0x11] & 0xFE) | int(x)        # bits 7-1 carry data on real radios: left alone
            for i in range(len(v), len(cur)):            # a removed entry reads as never used: 0xFF over its 20 bytes
                o = DE_BASE + i * DE_SIZE
                p[o:o + DE_SIZE] = b"\xff" * DE_SIZE
        except Exception:
            p[:] = saved
            raise

    # ================================================================ Encryption keys
    def _ek_entry(self, p, i):
        return bytes(p[EK_BASE + i * EK_SIZE:EK_BASE + (i + 1) * EK_SIZE])

    @staticmethod
    def _ek_region(e, tname):
        n = EK_KEYLEN.get(tname)
        return bytes(e[EK_KEY:EK_KEY + n]) if n else bytes(e[EK_KEY:])

    @staticmethod
    def _ek_unused(e):
        return e[0] in (0x00, 0xFF)

    def decode_encryption_keys(self):
        """The key slots, without any key bytes: name, type, whether a key is set, and for AES keys a short fingerprint (a weak key gets none,
        because a fingerprint of a short key would let anyone guess it). Entries run from the first slot to the last used one."""
        if not self.img.has(EK_BLOCK):
            return {}
        p = bytes(self.img.page(EK_BLOCK))
        used = [i for i in range(EK_MAX) if not self._ek_unused(self._ek_entry(p, i))]
        out = []
        for i in range((used[-1] + 1) if used else 0):
            e = self._ek_entry(p, i)
            if self._ek_unused(e):
                out.append({"name": "", "type": "none", "has_key": False, "fingerprint": None, "slot": "unused"})
                continue
            t = e[0x0B]
            tname = EK_TYPES.get(t, f"raw:{t}")
            region = self._ek_region(e, tname)
            has = any(b != 0 for b in region) and any(b != 0xFF for b in region)
            fp = hashlib.sha256(b"dm32:key:" + tname.encode() + region).hexdigest()[:8] if has and tname in ("aes128", "aes256") else None
            out.append({"name": self._md_name(e[1:1 + EK_NAME]), "type": tname, "has_key": has, "fingerprint": fp})
        return {"keys": out}

    def reveal_encryption_key(self, number):
        """The stored key of slot `number` as hex digits (the only function that returns key bytes). Raises PlanError for an empty slot."""
        p = bytes(self.img.page(EK_BLOCK))
        if not 1 <= number <= EK_MAX or self._ek_unused(self._ek_entry(p, number - 1)):
            raise PlanError(f"no encryption key in slot {number}")
        e = self._ek_entry(p, number - 1)
        return self._ek_region(e, EK_TYPES.get(e[0x0B], "")).hex().upper()

    def apply_encryption_keys(self, doc):
        """Make the key list equal `doc`. An entry may carry `key` (hex digits, write-only: exactly 14, 10, 32 or 64 digits for custom, arc4,
        aes128, aes256) and `from` (the number of the slot whose key bytes it keeps, used when entries move). Only changed fields are written,
        a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("encryption_keys must be an object")
        extra = set(doc) - set(EK_KEYS)
        if extra:
            raise PlanError(f"encryption_keys: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(EK_BLOCK):
            raise PlanError("this image has no key block (0x10)")
        cur = self.decode_encryption_keys()["keys"]
        v = doc["keys"]
        if isinstance(v, list) and all(isinstance(e, dict) and not ({"key", "from"} & set(e)) for e in v) and v == cur:
            return
        if not isinstance(v, list) or len(v) > EK_MAX:
            raise PlanError(f"encryption_keys: keys needs 0 to {EK_MAX} entries")
        allowed = {"name", "type", "has_key", "fingerprint", "slot", "key", "from"}
        p = self.img.page(EK_BLOCK)
        saved = bytes(p)
        names = []
        try:
            for i, e in enumerate(v):
                lab = f"encryption_keys: key {i + 1}"
                if not isinstance(e, dict) or not {"name", "type"} <= set(e) <= allowed:
                    raise PlanError(f"{lab} needs a name and a type")
                if "from" in e:
                    src = e["from"]
                    if isinstance(src, bool) or not isinstance(src, int) or not 1 <= src <= len(cur) or cur[src - 1].get("slot") == "unused":
                        raise PlanError(f"{lab}: 'from' must be the number of a slot that holds a key")
                    was = cur[src - 1]
                else:
                    src = i + 1
                    was = cur[i] if i < len(cur) else None
                if was is not None and "key" not in e and "from" not in e and e == was:        # unchanged: not touched (this includes an unused gap)
                    if e.get("name"):
                        names.append(e["name"])
                    continue
                fresh = was is None or was.get("slot") == "unused"
                o = EK_BASE + i * EK_SIZE
                if fresh:
                    p[o:o + EK_SIZE] = bytes(EK_SIZE)
                    p[o] = i + 1
                elif src != i + 1:
                    so = EK_BASE + (src - 1) * EK_SIZE
                    p[o:o + EK_SIZE] = saved[so:so + EK_SIZE]
                    p[o] = i + 1
                name, tname = e["name"], e["type"]
                if fresh or name != was["name"]:
                    if not isinstance(name, str) or not 1 <= len(name) <= EK_NAME or not all(0x20 <= ord(c) <= 0x7E for c in name):
                        raise PlanError(f"{lab} name must be 1 to {EK_NAME} printable ASCII characters")
                    p[o + 1:o + 1 + EK_NAME] = name.encode("ascii").ljust(EK_NAME, b"\x00")
                if isinstance(name, str):
                    if name in names:
                        raise PlanError(f"{lab} name {name!r} is already used")
                    names.append(name)
                inv = {n: k for k, n in EK_TYPES.items()}
                key = e.get("key")
                if "key" in e and not isinstance(key, str):
                    raise PlanError(f"{lab} key must be hex digits")
                touched = key is not None
                if fresh or tname != was["type"]:
                    touched = True
                    if tname not in inv:
                        raise PlanError(f"{lab} type must be one of {', '.join(inv)}")
                    p[o + 0x0B] = inv[tname]
                    p[o + EK_KEY:o + EK_SIZE] = bytes(EK_SIZE - EK_KEY)       # a new type never keeps the old key
                    if tname != "none" and key is None:
                        raise PlanError(f"{lab} needs a key for type {tname}")
                if key is not None:
                    if tname == "none" or tname not in EK_KEYLEN:
                        raise PlanError(f"{lab}: a key needs a type of custom, arc4, aes128 or aes256")
                    n = EK_KEYLEN[tname]
                    if not isinstance(key, str) or len(key) != 2 * n or not all(c in "0123456789abcdefABCDEF" for c in key):
                        raise PlanError(f"{lab} key must be exactly {2 * n} hex digits for {tname}")
                    p[o + EK_KEY:o + EK_SIZE] = bytes.fromhex(key) + bytes(EK_SIZE - EK_KEY - n)
                if touched and tname in EK_KEYLEN and not self.decode_encryption_keys_page(bytes(p), i):
                    raise PlanError(f"{lab} has no key")
            for i in range(len(v), len(cur)):
                p[EK_BASE + i * EK_SIZE:EK_BASE + (i + 1) * EK_SIZE] = bytes(EK_SIZE)
        except Exception:
            p[:] = saved
            raise

    def decode_encryption_keys_page(self, page, i):
        """Whether slot i of this page image holds a (non-blank) key."""
        e = self._ek_entry(page, i)
        region = self._ek_region(e, EK_TYPES.get(e[0x0B], ""))
        return any(b != 0 for b in region) and any(b != 0xFF for b in region)

    # ================================================================ APRS
    def decode_aprs(self):
        """APRS settings; empty when the image has no settings block. Position fields are the text the radio stores."""
        if not self.img.has(SET_BLOCK):
            return {}
        p = self.img.page(SET_BLOCK)

        def text(o):
            raw = bytes(p[o:o + AP_TEXT]).split(b"\0")[0]
            return "".join(chr(c) if 32 <= c < 127 else "?" for c in raw).strip()
        return {
            "send_interval": p[AP_SEND] * 30,
            "fixed_beacon": bool(p[AP_BEACON] & 1),
            "latitude": text(AP_LAT), "latitude_dir": {0x4E: "N", 0x53: "S"}.get(p[AP_LAT_DIR]),
            "longitude": text(AP_LON), "longitude_dir": {0x45: "E", 0x57: "W"}.get(p[AP_LON_DIR]),
            "repeater_delay": p[AP_DELAY] * 100,
            "call_type": "group" if p[AP_CALL] & 1 else "private",
            "upload_id": int.from_bytes(bytes(p[AP_UPLOAD:AP_UPLOAD + 3]), "little"),
            "report_channels": [int.from_bytes(bytes(p[AP_REPORT + 2 * i:AP_REPORT + 2 * i + 2]), "little") for i in range(AP_REPORTS)],
        }

    @staticmethod
    def _coord_ok(t, max_deg, int_digits):
        if not re.fullmatch(r"[0-9]{1,%d}(\.[0-9]{1,6})?" % int_digits, t) or len(t) > AP_TEXT:
            return False
        whole, _, frac = t.partition(".")
        return int(whole) < max_deg or (int(whole) == max_deg and not frac.strip("0"))

    def apply_aprs(self, doc):
        """Make the APRS settings equal `doc`; only changed fields are written, a refused edit changes nothing."""
        if not isinstance(doc, dict):
            raise PlanError("aprs must be an object")
        extra = set(doc) - set(AP_KEYS)
        if extra:
            raise PlanError(f"aprs: unknown field(s) {sorted(extra)}")
        if not doc:
            return
        if not self.img.has(SET_BLOCK):
            raise PlanError("this image has no settings block (0x04)")
        cur = self.decode_aprs()
        nch = self.channel_count()
        p = self.img.page(SET_BLOCK)
        saved = bytes(p)
        try:
            def whole(v, lo, hi):
                return isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi

            for key, v in doc.items():
                if key != "report_channels" and _same(v, cur[key]):
                    continue                                    # unchanged values are never re-validated or rewritten
                if key == "send_interval":
                    if not whole(v, 0, 7200) or v % 30:
                        raise PlanError("aprs: send_interval must be 0 (off) or 30 to 7200 seconds in steps of 30")
                    p[AP_SEND] = v // 30
                elif key == "fixed_beacon":
                    if not isinstance(v, bool):
                        raise PlanError("aprs: fixed_beacon must be true or false")
                    p[AP_BEACON] = (p[AP_BEACON] & 0xFE) | int(v)
                elif key in ("latitude", "longitude"):
                    lat = key == "latitude"
                    if not isinstance(v, str) or not self._coord_ok(v, 90 if lat else 180, 2 if lat else 3):
                        raise PlanError(f"aprs: {key} must be degrees as text, at most 9 characters (for example {'12.345678' if lat else '123.45678'}), 0 to {90 if lat else 180}")
                    o = AP_LAT if lat else AP_LON
                    p[o:o + AP_TEXT] = v.encode("ascii").ljust(AP_TEXT, b"\0")
                elif key in ("latitude_dir", "longitude_dir"):
                    lat = key == "latitude_dir"
                    ok = ("N", "S") if lat else ("E", "W")
                    if v not in ok:
                        raise PlanError(f"aprs: {key} must be {ok[0]} or {ok[1]}")
                    p[AP_LAT_DIR if lat else AP_LON_DIR] = ord(v)
                elif key == "repeater_delay":
                    if not whole(v, 0, 1000) or v % 100:
                        raise PlanError("aprs: repeater_delay must be 0 (off) or 100 to 1000 milliseconds in steps of 100")
                    p[AP_DELAY] = v // 100
                elif key == "call_type":
                    if v not in ("private", "group"):
                        raise PlanError("aprs: call_type must be private or group")
                    p[AP_CALL] = (p[AP_CALL] & 0xFE) | int(v == "group")
                elif key == "upload_id":
                    if not whole(v, 0, 0xFFFFFF):
                        raise PlanError("aprs: upload_id must be a DMR ID from 0 to 16777215")
                    p[AP_UPLOAD:AP_UPLOAD + 3] = v.to_bytes(3, "little")
                elif key == "report_channels":
                    if not isinstance(v, list) or len(v) != AP_REPORTS:
                        raise PlanError(f"aprs: report_channels needs exactly {AP_REPORTS} entries")
                    for i, n in enumerate(v):
                        if _same(n, cur[key][i]):
                            continue
                        if not whole(n, 0, 0xFFFF) or n > nch:
                            raise PlanError(f"aprs: report channel {i + 1} must be 0 (current channel) or a channel number 1..{nch}, got {n!r}")
                        p[AP_REPORT + 2 * i:AP_REPORT + 2 * i + 2] = n.to_bytes(2, "little")
        except Exception:
            p[:] = saved
            raise

    def apply_channels(self, chans, names):
        if len(chans) > MAX_CHANNELS:
            raise PlanError(f"too many channels ({len(chans)} > {MAX_CHANNELS})")
        old = self.channel_count()
        for i, d in enumerate(chans, 1):
            if "number" in d and d["number"] != i:
                raise PlanError(
                    f"channel list position {i} has number {d['number']}: renumbering is not "
                    "supported (zones/scan lists refer to channels by number). Keep numbers "
                    "equal to list position.")
        for i, d in enumerate(chans, 1):
            d = dict(d)
            tx_c = d.pop("tx_contact", None)
            if i > old:                              # new channel: clone previous record as template
                rec = self._ch_rec(i, create=True)
                tmpl = bytes(self._ch_rec(i - 1)) if i > 1 else None
                if tmpl:
                    rec[:] = tmpl
                else:
                    rec[:] = b"\x00" * CH_SIZE
                    rec[0x18] = 0
                if "name" not in d or "rx" not in d:
                    raise PlanError(f"new channel {i} needs at least 'name' and 'rx'")
                d.setdefault("tx", d["rx"])
            else:
                rec = self._ch_rec(i)
            fam_before = _family(rec[0x18] >> 4)
            self._apply_channel(rec, d, i, names)
            self._apply_tx_contact(i, rec, tx_c, names, is_new=i > old,
                                   mode_changed=_family(rec[0x18] >> 4) != fam_before)
        for i in range(len(chans) + 1, old + 1):        # removed channels
            self._ch_rec(i)[:] = b"\xff" * CH_SIZE
        if len(chans) != old:
            p = self.img.page(CH_FIRST, create=True)
            p[0] = len(chans) & 0xFF
            p[1] = len(chans) >> 8

    def _apply_tx_contact(self, n, rec, value, names, is_new, mode_changed):
        """Update the per-channel TX contact entry (blocks 0x42/0x43), touching it
        only when the contact index or the analog/digital flag really changes."""
        digital = _family(rec[0x18] >> 4) == "digital"
        pid, off = self._txc_loc(n)
        have = self.img.has(pid)
        cur_idx = self._tx_index(n) if have else 0
        if value is None:
            if not is_new and not mode_changed:
                return
            idx = cur_idx if not is_new else 0
        elif value == 0:
            idx = 0
        else:
            idx = _resolve_ref(value, names.get("talk_groups", {}), f"channel {n} tx_contact",
                               names.get("talk_groups_old"))
        if not 0 <= idx <= 4095:
            raise PlanError(f"channel {n}: tx_contact {idx} out of range")
        if have and idx == cur_idx and not (is_new or mode_changed):
            return
        p = self.img.page(pid, create=True)
        b0 = (p[off] & 0x0E) | ((idx >> 8) << 4) | int(digital)
        b1 = idx & 0xFF
        if (p[off], p[off + 1]) != (b0, b1):
            p[off], p[off + 1] = b0, b1

    # ============================================================== talk groups
    @staticmethod
    def _tg_fb(n):
        return 1 if n == 1 else 25 + (n - 2) * 24

    def _tg_geom(self, n):
        """(entry_start, field_base) for 1-based talk group n in block 0x44."""
        if n == 1:
            return 0, 1
        s = 25 + (n - 2) * 24
        return s, s

    def _tg_max(self):
        n = 1
        while True:
            s, fb = self._tg_geom(n + 1)
            if fb + 24 > 0xFFE:
                return n
            n += 1

    def decode_talk_groups(self):
        if not self.img.has(TG_BLOCK):
            return []
        p, out = self.img.page(TG_BLOCK), []
        for n in range(1, self._tg_max() + 1):
            _, fb = self._tg_geom(n)
            if p[fb + 1] in (0x00, 0xFF):
                continue
            ct = p[fb + 0x15]
            out.append({"index": n, "name": decode_str(p[fb + 1:fb + 17]),
                        "id": p[fb + 0x12] | (p[fb + 0x13] << 8) | (p[fb + 0x14] << 16),
                        "type": CALLTYPE.get(ct, ct)})
        return out

    def apply_talk_groups(self, tgs):
        if not tgs and not self.img.has(TG_BLOCK):
            return
        p = self.img.page(TG_BLOCK, create=True)
        cur = {t["index"]: t for t in self.decode_talk_groups()}
        want, nxt = {}, max(cur, default=0) + 1
        for t in tgs:
            idx = t.get("index")
            if idx is None:
                idx, nxt = nxt, nxt + 1
            if not 1 <= idx <= self._tg_max():
                raise PlanError(f"talk group index {idx} out of range (1..{self._tg_max()}; only block 0x44 is supported)")
            if idx in want:
                raise PlanError(f"duplicate talk group index {idx}")
            bad = set(t) - {"index", "name", "id", "type"}
            if bad:
                raise PlanError(f"talk group {idx}: unknown field(s) {sorted(bad)}")
            want[idx] = t
        for idx in sorted(set(cur) | set(want)):
            _, fb = self._tg_geom(idx)
            if idx not in want:                                   # delete
                s, _ = self._tg_geom(idx)
                p[fb:fb + 24] = b"\x00" * 24
                continue
            t = want[idx]
            if idx not in cur:                                    # new: zero entry
                p[fb:fb + 24] = b"\x00" * 24
                c = {"name": None, "id": None, "type": None}
            else:
                c = cur[idx]
            if t.get("name") != c["name"]:
                if not t.get("name"):
                    raise PlanError(f"talk group {idx} needs a name")
                check_ascii(t["name"], 16, f"talk group {idx} name")
                p[fb + 1:fb + 17] = encode_str(t["name"], 16, pad=0x00, terminate=False)
            if t.get("id") != c["id"]:
                v = t.get("id")
                if not isinstance(v, int) or not 0 <= v <= 0xFFFFFF:
                    raise PlanError(f"talk group {idx}: id must be 0..16777215")
                p[fb + 0x12:fb + 0x15] = v.to_bytes(3, "little")
            if t.get("type") != c["type"]:
                v = t.get("type", "group")
                raw = _rev(CALLTYPE).get(v, v if v in CALLTYPE else None)
                if raw is None:
                    raise PlanError(f"talk group {idx}: type must be one of {list(CALLTYPE.values())}")
                p[fb + 0x15] = raw

    # =============================================================== radio ids
    def decode_radio_ids(self):
        if not self.img.has(RID_BLOCK):
            return []
        p = self.img.page(RID_BLOCK)
        n = p[0] if p[0] != 0xFF else 0
        out = []
        for i in range(min(n, 250)):
            o = 0x10 + i * 16
            if set(p[o:o + 16]) <= {0, 0xFF}:
                continue
            out.append({"index": i + 1, "id": p[o] | (p[o + 1] << 8) | (p[o + 2] << 16),
                        "name": decode_str(p[o + 3:o + 15])})
        return out

    def apply_radio_ids(self, rids):
        if not rids and not self.img.has(RID_BLOCK):
            return
        p = self.img.page(RID_BLOCK, create=True)
        cur = {r["index"]: r for r in self.decode_radio_ids()}
        want = {}
        for r in rids:
            idx = r.get("index") or (max(want, default=max(cur, default=0)) + 1)
            if not 1 <= idx <= 250:
                raise PlanError(f"radio id index {idx} out of range")
            if idx in want:
                raise PlanError(f"duplicate radio id index {idx}")
            if set(r) - {"index", "id", "name"}:
                raise PlanError(f"radio id {idx}: unknown field(s)")
            want[idx] = r
        for idx in sorted(set(cur) | set(want)):
            o = 0x10 + (idx - 1) * 16
            if idx not in want:
                p[o:o + 16] = b"\x00" * 16
                continue
            r, c = want[idx], cur.get(idx, {"id": None, "name": None})
            if idx not in cur:
                p[o:o + 16] = b"\x00" * 16
            if r.get("id") != c["id"]:
                v = r.get("id")
                if not isinstance(v, int) or not 0 <= v <= 0xFFFFFF:
                    raise PlanError(f"radio id {idx}: id must be 0..16777215")
                p[o:o + 3] = v.to_bytes(3, "little")
            if r.get("name") != c["name"]:
                check_ascii(r.get("name") or "", 11, f"radio id {idx} name")
                p[o + 3:o + 15] = encode_str(r.get("name") or "", 12, pad=0x00)
        top = max(want, default=0)
        if p[0] != top and (top or p[0] not in (0, 0xFF)):
            p[0] = top

    # ================================================================ quick text messages
    @staticmethod
    def _qt_slot(n):
        """Offset of the status byte of 1-based slot n; the 128 text bytes follow it."""
        return n * 0x81 - 0x71

    def decode_quick_messages(self):
        """The canned messages, in slot order: [{"index": 1, "text": "..."}]."""
        if not self.img.has(QT_BLOCK):
            return []
        p = self.img.page(QT_BLOCK)
        n = p[0] if p[0] != 0xFF else 0
        out = []
        for i in range(1, min(n, QT_MAX) + 1):
            o = self._qt_slot(i)
            text = decode_str(p[o + 1:o + 0x81])
            if text:
                out.append({"index": i, "text": text})
        return out

    def apply_quick_messages(self, msgs):
        """Replace the message list. Slots must be 1..N with no gaps (the radio reads only the first
        `count` slots). Only slots whose text changed are rewritten; the unknown header bytes survive."""
        want = {}
        for m in msgs:
            if set(m) - {"index", "text"}:
                raise PlanError("quick message: unknown field(s)")
            idx, text = m.get("index"), m.get("text")
            if not isinstance(idx, int) or not 1 <= idx <= QT_MAX:
                raise PlanError(f"quick message slot must be 1..{QT_MAX}")
            if idx in want:
                raise PlanError(f"duplicate quick message slot {idx}")
            if not isinstance(text, str) or not text.strip():
                raise PlanError(f"quick message {idx}: text must not be empty")
            check_ascii(text, QT_MAXLEN, f"quick message {idx}")
            if text != text.strip():
                raise PlanError(f"quick message {idx}: leading or trailing spaces are not kept by the radio")
            want[idx] = text
        n = len(want)
        if sorted(want) != list(range(1, n + 1)):
            raise PlanError("quick messages must fill slots 1..N with no gaps")
        if not n and not self.img.has(QT_BLOCK):
            return
        p = self.img.page(QT_BLOCK, create=True)
        cur = {m["index"]: m["text"] for m in self.decode_quick_messages()}
        for i in range(1, QT_MAX + 1):
            o = self._qt_slot(i)
            if i in want:
                if cur.get(i) != want[i]:
                    raw = want[i].encode("ascii")
                    p[o] = len(raw)                 # the status byte is the character count
                    p[o + 1:o + 0x81] = raw + b"\x00" * (0x80 - len(raw))
            elif any(b not in (0, 0xFF) for b in p[o:o + 0x81]):
                p[o:o + 0x81] = b"\x00" * 0x81      # a removed message, or one hidden past the count
        if p[0] != n:
            p[0] = n

    # ================================================================ roaming zones and channels
    @staticmethod
    def _roam_freq(raw):
        try:
            return decode_freq(raw)
        except CodecError:
            return "raw:" + bytes(raw).hex()

    def decode_roaming(self):
        """{"auto_roaming", "timer", "zone", "channels": [...], "zones": [...]}. `zone` is the selected zone, 1-based,
        passed through as stored. Missing blocks decode as an empty configuration."""
        z = self.img.page(RZ_BLOCK) if self.img.has(RZ_BLOCK) else None
        c = self.img.page(RC_BLOCK) if self.img.has(RC_BLOCK) else None
        out = {"auto_roaming": False, "timer": ROAM_TIMER[0], "zone": 1, "channels": [], "zones": []}
        if z is not None:
            out["auto_roaming"] = bool(z[1] & 1) if z[1] != 0xFF else False
            out["timer"] = z[2]
            out["zone"] = z[3]
            n = z[0] if z[0] != 0xFF else 0
            for i in range(min(n, RZ_MAX)):
                o = RZ_HDR + i * RZ_STRIDE
                cnt = min(z[o + 16], RZ_MEMBERS)
                out["zones"].append({"index": i + 1, "name": decode_str(z[o:o + 16]),
                                     "channels": [z[o + 17 + k] for k in range(cnt)]})
        if c is not None:
            n = c[RC_COUNT_AT] if c[RC_COUNT_AT] != 0xFF else 0
            for i in range(min(n, RC_MAX)):
                o = i * RC_STRIDE
                out["channels"].append({"index": i + 1, "name": decode_str(c[o:o + 16]),
                                        "rx": self._roam_freq(c[o + 16:o + 20]), "tx": self._roam_freq(c[o + 20:o + 24]),
                                        "color_code": c[o + 24], "slot": c[o + 25] + 1})
        return out

    def apply_roaming(self, roam):
        """Make the roaming configuration equal `roam`. Only fields that changed are written; unknown header bytes and
        anything past the counts survive. All checks run on private copies, so a refused edit changes nothing."""
        if not isinstance(roam, dict) or set(roam) - {"auto_roaming", "timer", "zone", "channels", "zones"}:
            raise PlanError("roaming: unknown field(s)")
        cur = self.decode_roaming()
        chans, zones = roam.get("channels", cur["channels"]), roam.get("zones", cur["zones"])
        auto, timer, sel = roam.get("auto_roaming", cur["auto_roaming"]), roam.get("timer", cur["timer"]), roam.get("zone", cur["zone"])
        if len(chans) > RC_MAX:
            raise PlanError(f"too many roaming channels ({len(chans)} > {RC_MAX})")
        if len(zones) > RZ_MAX:
            raise PlanError(f"too many roaming zones ({len(zones)} > {RZ_MAX})")
        if not isinstance(auto, bool):
            raise PlanError("roaming: auto_roaming must be true or false")
        if not isinstance(timer, int) or isinstance(timer, bool) or not ROAM_TIMER[0] <= timer <= ROAM_TIMER[1]:
            if not _same(timer, cur["timer"]):
                raise PlanError(f"roaming: timer must be {ROAM_TIMER[0]}..{ROAM_TIMER[1]} minutes")
        if not isinstance(sel, int) or isinstance(sel, bool):
            raise PlanError("roaming: zone must be a number")
        if zones and (sel != cur["zone"] or len(zones) != len(cur["zones"])) and not 1 <= sel <= len(zones):
            raise PlanError(f"roaming: the selected zone must be 1..{len(zones)}")
        if not chans and not zones and not self.img.has(RZ_BLOCK) and not self.img.has(RC_BLOCK):
            return
        zp, cp = bytearray(PAGE), bytearray(PAGE)
        for pid, buf in ((RZ_BLOCK, zp), (RC_BLOCK, cp)):
            if self.img.has(pid):
                buf[:] = bytes(self.img.page(pid))
            else:
                buf[0xFFF] = pid                    # a missing block starts blank (the vendor software writes zeros)
        # channels
        for i, ch in enumerate(chans, 1):
            if not isinstance(ch, dict) or set(ch) - {"index", "name", "rx", "tx", "color_code", "slot"}:
                raise PlanError(f"roaming channel {i}: unknown field(s)")
            if "index" in ch and ch["index"] != i:
                raise PlanError(f"roaming channel list position {i} has index {ch['index']}; keep indexes equal to list position")
            old = cur["channels"][i - 1] if i <= len(cur["channels"]) else None
            if old is None and ("name" not in ch or "rx" not in ch):
                raise PlanError(f"new roaming channel {i} needs at least 'name' and 'rx'")
            want = {"name": ch.get("name", old and old["name"]), "rx": ch.get("rx", old and old["rx"]),
                    "tx": ch.get("tx", (old and old["tx"]) if old else ch.get("rx")),
                    "color_code": ch.get("color_code", old["color_code"] if old else 0), "slot": ch.get("slot", old["slot"] if old else 1)}
            o = (i - 1) * RC_STRIDE
            if old is None:
                cp[o:o + RC_STRIDE] = bytes(RC_STRIDE)
            if old is None or want["name"] != old["name"]:
                if not isinstance(want["name"], str) or not want["name"]:
                    raise PlanError(f"roaming channel {i} needs a name")
                try:
                    cp[o:o + 16] = encode_str(want["name"], 16, pad=0x00, terminate=False)
                except CodecError as e:
                    raise PlanError(f"roaming channel {i}: {e}")
            for k, off in (("rx", 16), ("tx", 20)):
                if old is None or want[k] != old[k]:
                    v = want[k]
                    if not isinstance(v, (int, float)) or isinstance(v, bool):
                        raise PlanError(f"roaming channel {i}: {k} must be a frequency in MHz")
                    try:
                        cp[o + off:o + off + 4] = encode_freq(v)
                    except CodecError as e:
                        raise PlanError(f"roaming channel {i}: {e}")
            if old is None or not _same(want["color_code"], old["color_code"]):
                v = want["color_code"]
                if not isinstance(v, int) or isinstance(v, bool) or not 0 <= v <= 15:
                    raise PlanError(f"roaming channel {i}: colour code must be 0..15")
                cp[o + 24] = v
            if old is None or not _same(want["slot"], old["slot"]):
                v = want["slot"]
                if v not in (1, 2) or isinstance(v, bool):
                    raise PlanError(f"roaming channel {i}: slot must be 1 or 2")
                cp[o + 25] = v - 1
        for i in range(len(chans), len(cur["channels"])):
            cp[i * RC_STRIDE:(i + 1) * RC_STRIDE] = bytes(RC_STRIDE)
        if len(chans) != len(cur["channels"]):
            cp[RC_COUNT_AT] = len(chans)
        # zones
        for i, zn in enumerate(zones, 1):
            if not isinstance(zn, dict) or set(zn) - {"index", "name", "channels"}:
                raise PlanError(f"roaming zone {i}: unknown field(s)")
            if "index" in zn and zn["index"] != i:
                raise PlanError(f"roaming zone list position {i} has index {zn['index']}; keep indexes equal to list position")
            old = cur["zones"][i - 1] if i <= len(cur["zones"]) else None
            name, mem = zn.get("name", old and old["name"]), zn.get("channels", old["channels"] if old else [])
            o = RZ_HDR + (i - 1) * RZ_STRIDE
            if old is None:
                zp[o:o + RZ_STRIDE] = bytes(RZ_STRIDE)
            if old is None or name != old["name"]:
                if not isinstance(name, str) or not name:
                    raise PlanError(f"roaming zone {i} needs a name")
                try:
                    zp[o:o + 16] = encode_str(name, 16, pad=0x00, terminate=False)
                except CodecError as e:
                    raise PlanError(f"roaming zone {i}: {e}")
            changed = old is None or mem != old["channels"]
            if changed or len(chans) != len(cur["channels"]):       # a removed channel must not stay referenced
                if not isinstance(mem, list) or len(mem) > RZ_MEMBERS:
                    raise PlanError(f"roaming zone {i}: at most {RZ_MEMBERS} channels")
                if any(not isinstance(m, int) or isinstance(m, bool) or not 1 <= m <= len(chans) for m in mem):
                    raise PlanError(f"roaming zone {i}: members must be roaming channel numbers 1..{len(chans)}")
                if len(set(mem)) != len(mem):
                    raise PlanError(f"roaming zone {i}: a channel can only be listed once")
            if changed:
                zp[o + 16] = len(mem)
                zp[o + 17:o + 33] = bytes(mem) + b"\xff" * (RZ_MEMBERS - len(mem))
        for i in range(len(zones), len(cur["zones"])):
            o = RZ_HDR + i * RZ_STRIDE
            zp[o:o + RZ_STRIDE] = bytes(RZ_STRIDE)
        if len(zones) != len(cur["zones"]):
            zp[0] = len(zones)
        if auto != cur["auto_roaming"]:
            zp[1] = (zp[1] & 0xFE if zp[1] != 0xFF else 0) | int(auto)
        if not _same(timer, cur["timer"]):
            zp[2] = timer
        if sel != cur["zone"]:
            zp[3] = sel
        for pid, buf in ((RZ_BLOCK, zp), (RC_BLOCK, cp)):
            if self.img.has(pid) and bytes(self.img.page(pid)) == bytes(buf):
                continue
            self.img.page(pid, create=True)[:] = bytes(buf)

    # ================================================================ rx groups
    def decode_rx_groups(self):
        if not self.img.has(RXG_BLOCK):
            return []
        p = self.img.page(RXG_BLOCK)
        mask = int.from_bytes(bytes(p[0:4]), "little")
        out = []
        for i in range(32):
            if not mask >> i & 1:
                continue
            o = 0x11 + i * 109
            ids = []
            for s in range(32):
                v = int.from_bytes(bytes(p[o + 11 + s * 3:o + 14 + s * 3]), "little")
                if v in (0, 0xFFFFFF):
                    break
                ids.append(v)
            out.append({"index": i + 1, "name": decode_str(p[o:o + 11]), "ids": ids})
        return out

    def apply_rx_groups(self, groups):
        if not groups and not self.img.has(RXG_BLOCK):
            return
        p = self.img.page(RXG_BLOCK, create=True)
        cur = {g["index"]: g for g in self.decode_rx_groups()}
        want = {}
        for g in groups:
            idx = g.get("index") or (max(want, default=max(cur, default=0)) + 1)
            if not 1 <= idx <= 32:
                raise PlanError(f"rx group index {idx} out of range (1..32)")
            if idx in want:
                raise PlanError(f"duplicate rx group index {idx}")
            if set(g) - {"index", "name", "ids"}:
                raise PlanError(f"rx group {idx}: unknown field(s)")
            want[idx] = g
        for idx in sorted(set(cur) | set(want)):
            o = 0x11 + (idx - 1) * 109
            if idx not in want:
                p[o:o + 109] = b"\xff" * 109
                continue
            g, c = want[idx], cur.get(idx, {"name": None, "ids": None})
            if idx not in cur:
                p[o:o + 109] = b"\x00" * 109
            if g.get("name") != c["name"]:
                check_ascii(g.get("name") or "", 11, f"rx group {idx} name")
                p[o:o + 11] = encode_str(g.get("name") or "", 11, pad=0x00, terminate=False)
            ids = g.get("ids", [])
            if ids != c["ids"]:
                if len(ids) > 32 or any(not isinstance(v, int) or not 1 <= v <= 0xFFFFFE for v in ids):
                    raise PlanError(f"rx group {idx}: up to 32 DMR ids in 1..16777214")
                blob = b"".join(v.to_bytes(3, "little") for v in ids) + b"\x00" * (3 * (32 - len(ids)))
                p[o + 11:o + 107] = blob
        mask = 0
        for i in want:
            mask |= 1 << (i - 1)
        old = int.from_bytes(bytes(p[0:4]), "little")
        if old != mask:
            p[0:4] = mask.to_bytes(4, "little")

    # ================================================================== zones
    def zone_count(self):
        if not self.img.has(ZONE_FIRST):
            return 0
        n = self.img.page(ZONE_FIRST)[0]
        return 0 if n == 0xFF else n

    @staticmethod
    def _zone_loc(n):
        i = n - 1
        return ZONE_FIRST + i // ZONES_PER_BLOCK, (16 if i < ZONES_PER_BLOCK else 0) + (i % ZONES_PER_BLOCK) * ZONE_SIZE

    def decode_zones(self):
        out = []
        for n in range(1, self.zone_count() + 1):
            pid, off = self._zone_loc(n)
            if not self.img.has(pid):
                break
            r = self.img.page(pid)[off:off + ZONE_SIZE]
            chans = []
            for i in range(min(r[0x10], 64)):
                v = r[0x11 + i * 2] | (r[0x12 + i * 2] << 8)
                if v in (0, 0xFFFF):
                    break
                chans.append(v)
            out.append({"number": n, "name": decode_str(r[0:11]), "channels": chans})
        return out

    def apply_zones(self, zones):
        if len(zones) > MAX_ZONES:
            raise PlanError(f"too many zones ({len(zones)} > {MAX_ZONES})")
        old = self.zone_count()
        for i, z in enumerate(zones, 1):
            if set(z) - {"number", "name", "channels"}:
                raise PlanError(f"zone {i}: unknown field(s) {sorted(set(z) - {'number', 'name', 'channels'})}")
            if "number" in z and z["number"] != i:
                raise PlanError(f"zone list position {i} has number {z['number']}; keep numbers equal to list position")
            pid, off = self._zone_loc(i)
            if pid > ZONE_LAST:
                raise PlanError(f"zone {i}: out of range")
            page = self.img.page(pid, create=True)
            r = page[off:off + ZONE_SIZE]
            if i > old:
                r[:] = b"\xff" * ZONE_SIZE
            cur = self.decode_zones()[i - 1] if i <= old else {"name": None, "channels": None}
            if z.get("name") != cur["name"]:
                if not z.get("name"):
                    raise PlanError(f"zone {i} needs a name")
                check_ascii(z["name"], 11, f"zone {i} name")
                r[0:11] = encode_str(z["name"], 11, pad=0xFF, terminate=False)
            ch = z.get("channels", [])
            if ch != cur["channels"]:
                if len(ch) > 64:
                    raise PlanError(f"zone {i}: at most 64 channels")
                if any(not isinstance(c, int) or not 1 <= c <= MAX_CHANNELS for c in ch):
                    raise PlanError(f"zone {i}: channel numbers must be integers 1..{MAX_CHANNELS}")
                r[0x10] = len(ch)
                r[0x11:0x91] = b"".join(c.to_bytes(2, "little") for c in ch) + b"\xff" * (128 - 2 * len(ch))
        for i in range(len(zones) + 1, old + 1):
            pid, off = self._zone_loc(i)
            self.img.page(pid)[off:off + ZONE_SIZE] = b"\xff" * ZONE_SIZE
        if len(zones) != old:
            self.img.page(ZONE_FIRST, create=True)[0] = len(zones)

    # ============================================================== scan lists
    def decode_scan_lists(self):
        if not self.img.has(SCAN_BLOCK):
            return []
        p = self.img.page(SCAN_BLOCK)
        n = p[0] if p[0] != 0xFF else 0
        out = []
        for i in range(1, min(n, 71) + 1):
            o = 57 * i - 56
            if o + 57 > 0xFFF:
                break
            chans = []
            for s in range(15):
                v = p[o + 0x1A + s * 2] | (p[o + 0x1B + s * 2] << 8)
                if v in (0, 0xFFFF):
                    break
                chans.append(v)
            out.append({"index": i, "name": decode_str(p[o:o + 11]), "channels": chans})
        return out



    SCAN_MAX = 32
    SCAN_SLOTS = 15

    def apply_scan_lists(self, lists):
        """Edit scan lists. Layout confirmed against 25 CPS-written lists on real hardware:
        name(11) at +0, count at +0x0B = channels+1, channel numbers (u16 LE, 0-filled) at +0x1A,
        15 slots. Every other byte of a record is preserved."""
        if not lists and not self.img.has(SCAN_BLOCK):
            return
        if len(lists) > self.SCAN_MAX:
            raise PlanError(f"too many scan lists ({len(lists)} > {self.SCAN_MAX})")
        p = self.img.page(SCAN_BLOCK, create=True)
        old = p[0] if p[0] != 0xFF else 0
        cur = {s["index"]: s for s in self.decode_scan_lists()}
        for i, sl in enumerate(lists, 1):
            if set(sl) - {"index", "name", "channels"}:
                raise PlanError(f"scan list {i}: unknown field(s) {sorted(set(sl) - {'index', 'name', 'channels'})}")
            if "index" in sl and sl["index"] != i:
                raise PlanError(f"scan list position {i} has index {sl['index']}: channels refer to scan lists by "
                                "number, so renumbering is refused; keep index == position")
            o = 57 * i - 56
            rec = p[o:o + 57]
            if i > old:
                rec[:] = bytes(p[57 * old - 56:57 * old + 1]) if old else b"\x00" * 57
                rec[0:11] = b"\x00" * 11
                rec[0x0B] = 1
                rec[0x1A:0x38] = b"\x00" * 30
            c = cur.get(i, {"name": None, "channels": None})
            if sl.get("name") != c["name"]:
                if not sl.get("name"):
                    raise PlanError(f"scan list {i} needs a name")
                check_ascii(sl["name"], 11, f"scan list {i} name")
                rec[0:11] = encode_str(sl["name"], 11, pad=0x00, terminate=False)
            ch = sl.get("channels", [])
            if ch != c["channels"]:
                if len(ch) > self.SCAN_SLOTS:
                    raise PlanError(f"scan list {i}: at most {self.SCAN_SLOTS} channels")
                if any(not isinstance(x, int) or isinstance(x, bool) or not 1 <= x <= MAX_CHANNELS for x in ch):
                    raise PlanError(f"scan list {i}: channel numbers must be integers 1..{MAX_CHANNELS}")
                rec[0x0B] = len(ch) + 1
                rec[0x1A:0x38] = b"".join(x.to_bytes(2, "little") for x in ch) + b"\x00" * (30 - 2 * len(ch))
        for i in range(len(lists) + 1, old + 1):
            o = 57 * i - 56
            p[o:o + 57] = b"\x00" * 57
        if len(lists) != old:
            p[0] = len(lists)

    # ============================================================ radio settings
    def decode_settings(self):
        if not self.img.has(SET_BLOCK):
            return {}
        p = self.img.page(SET_BLOCK)
        d = {"power_on_line1": decode_str(p[0x001:0x00F]), "power_on_line2": decode_str(p[0x00F:0x01D])}
        for key, off, mask, kind, add in SET_FIELDS:
            raw = get_bits(p, off, mask)
            if kind == "bool":
                v = bool(raw)
            elif isinstance(kind, dict):
                v = kind.get(raw, raw)
            else:
                v = raw + add
            d[key] = v
        return d

    def apply_settings(self, new):
        if not new:
            return
        bad = set(new) - SET_KEYS
        if bad:
            raise PlanError(f"settings: unknown field(s) {sorted(bad)}")
        p = self.img.page(SET_BLOCK)
        cur = self.decode_settings()
        for k, off, size in (("power_on_line1", 0x001, 14), ("power_on_line2", 0x00F, 14)):
            if k in new and new[k] != cur[k]:
                check_ascii(new[k] or "", 13, f"settings {k}")
                p[off:off + size] = encode_str(new[k] or "", size, pad=0x00)
        for key, off, mask, kind, add in SET_FIELDS:
            if key not in new:
                continue
            v = new[key]
            if kind == "bool" and not isinstance(v, bool):
                raise PlanError(f"settings: '{key}' must be true/false")
            if isinstance(v, bool) and kind != "bool":
                raise PlanError(f"settings: '{key}' must not be true/false")
            if v == cur[key] and type(v) is type(cur[key]):
                continue
            if kind == "bool":
                raw = int(v)
            elif isinstance(kind, dict):
                raw = v if isinstance(v, int) and v in kind else _rev(kind).get(v)
                if raw is None:
                    raise PlanError(f"settings: '{key}' must be one of {list(kind.values())}, got {v!r}")
            else:
                if not isinstance(v, int) or isinstance(v, bool):
                    raise PlanError(f"settings: '{key}' must be an integer")
                lo, hi = SET_RANGE.get(key, (0 + add, (mask >> shift_of(mask)) + add))
                if not lo <= v <= hi:
                    raise PlanError(f"settings: '{key}' must be {lo}..{hi}, got {v}")
                raw = v - add
            set_bits(p, off, mask, raw)

    # ============================================================ export/apply
    def _names(self):
        return {
            "talk_groups": {t["index"]: t["name"] for t in self.decode_talk_groups()},
            "rx_groups": {g["index"]: g["name"] for g in self.decode_rx_groups()},
            "scan_lists": {s["index"]: s["name"] for s in self.decode_scan_lists()},
        }

    def export(self):
        names = self._names()
        meta = self.img.meta
        return {
            "radio": {"model": meta.get("model"), "firmware": meta.get("firmware"),
                      "image_sha256": self.img.sha256()},
            "settings": self.decode_settings(),
            "vfo": self.decode_vfo(),
            "one_key": self.decode_one_key(),
            "roaming": self.decode_roaming(),
            "aprs": self.decode_aprs(),
            "dtmf": self.decode_dtmf(),
            "two_tone": self.decode_two_tone(),
            "five_tone": self.decode_five_tone(),
            "mdc1200": self.decode_mdc1200(),
            "analog_contacts": self.decode_analog_contacts(),
            "digital_emergency": self.decode_digital_emergency(),
            "encryption_keys": self.decode_encryption_keys(),
            "radio_ids": self.decode_radio_ids(),
            "quick_messages": self.decode_quick_messages(),
            "talk_groups": self.decode_talk_groups(),
            "rx_groups": self.decode_rx_groups(),
            "scan_lists": self.decode_scan_lists(),
            "zones": self.decode_zones(),
            "channels": self.decode_channels(names),
        }

    SECTIONS = ("settings", "vfo", "one_key", "roaming", "aprs", "dtmf", "two_tone", "five_tone", "mdc1200", "analog_contacts", "digital_emergency", "encryption_keys", "radio_ids", "quick_messages", "talk_groups", "rx_groups", "scan_lists", "zones", "channels")

    def apply(self, doc):
        """Apply an exported/edited document to the image. Returns nothing; raises PlanError."""
        extra = set(doc) - {"radio", "scan_lists", *self.SECTIONS}
        if extra:
            raise PlanError(f"unknown top-level key(s): {sorted(extra)}")
        old_names = self._names()                   # before any edit: exported names refer to this state
        if "scan_lists" in doc:
            self.apply_scan_lists(doc["scan_lists"])
        if "settings" in doc:
            self.apply_settings(doc["settings"])
        if "vfo" in doc:
            self.apply_vfo(doc["vfo"])
        if "one_key" in doc:
            self.apply_one_key(doc["one_key"])
        if "roaming" in doc:
            self.apply_roaming(doc["roaming"])
        if "talk_groups" in doc:
            self.apply_talk_groups(doc["talk_groups"])
        if "rx_groups" in doc:
            self.apply_rx_groups(doc["rx_groups"])
        if "radio_ids" in doc:
            self.apply_radio_ids(doc["radio_ids"])
        if "quick_messages" in doc:
            self.apply_quick_messages(doc["quick_messages"])
        names = self._names()                       # after talk/rx groups are applied
        names.update({k + "_old": v for k, v in old_names.items()})
        if "channels" in doc:
            self._check_channel_emergency(doc)
            self.apply_channels(doc["channels"], names)
        if "zones" in doc:
            self.apply_zones(doc["zones"])
        if "dtmf" in doc:
            self.apply_dtmf(doc["dtmf"])
        if "two_tone" in doc:
            self.apply_two_tone(doc["two_tone"])
        if "five_tone" in doc:
            self.apply_five_tone(doc["five_tone"])
        if "mdc1200" in doc:
            self.apply_mdc1200(doc["mdc1200"])
        if "analog_contacts" in doc:
            self.apply_analog_contacts(doc["analog_contacts"])
        if "digital_emergency" in doc:
            self.apply_digital_emergency(doc["digital_emergency"])
        if "encryption_keys" in doc:
            self.apply_encryption_keys(doc["encryption_keys"])
        if "aprs" in doc:                           # last: report channels refer to channel numbers, so the channel list must be final
            self.apply_aprs(doc["aprs"])

    def _check_channel_emergency(self, doc):
        """A channel's emergency system is 0 (none) or the number of one of the digital emergency systems, and only a digital channel can use one.
        The list checked against is the document's own when it has one, so a system and the channels that use it can be added together.
        Values a channel already holds are not re-checked."""
        chans = doc["channels"]
        if not isinstance(chans, list):
            return
        systems = (doc.get("digital_emergency") or {}).get("systems") if isinstance(doc.get("digital_emergency"), dict) and doc.get("digital_emergency") else None
        limit = len(systems) if isinstance(systems, list) else len(self.decode_digital_emergency().get("systems", []))
        cur = {c["number"]: c for c in self.decode_channels()}
        for c in chans:
            if not isinstance(c, dict) or "emergency_system" not in c:
                continue
            v, was = c["emergency_system"], cur.get(c.get("number"), {}).get("emergency_system", 0)
            if v == was and type(v) is type(was):
                continue
            n = c.get("number")
            if isinstance(v, bool) or not isinstance(v, int) or not 0 <= v <= limit:
                raise PlanError(f"channel {n}: 'emergency_system' must be 0 (none) or the number of an emergency system (1 to {limit})")
            if v and c.get("mode") not in ("digital", "fixed_digital"):
                raise PlanError(f"channel {n}: only a digital channel can use an emergency system")

    # ================================================================== checks
    def check(self):
        """Cross-reference problems in the current image. Returns list of strings."""
        probs = []
        nch = self.channel_count()
        tg = {t["index"] for t in self.decode_talk_groups()}
        rxg = {g["index"] for g in self.decode_rx_groups()}
        rids = {r["index"] for r in self.decode_radio_ids()}
        for z in self.decode_zones():
            for c in z["channels"]:
                if c > nch:
                    probs.append(f"zone {z['number']} '{z['name']}': channel {c} does not exist (only {nch} channels)")
        r = self.decode_roaming()
        for z in r["zones"]:
            for m in z["channels"]:
                if not 1 <= m <= len(r["channels"]):
                    probs.append(f"roaming zone {z['index']} '{z['name']}': channel {m} does not exist (only {len(r['channels'])} roaming channels)")
        if r["zones"] and not 1 <= r["zone"] <= len(r["zones"]):
            probs.append(f"roaming: the selected zone {r['zone']} does not exist (only {len(r['zones'])} roaming zones)")
        nde = len(self.decode_digital_emergency().get("systems", []))
        for c in self.decode_channels():
            if c.get("emergency_system", 0) > nde:
                probs.append(f"channel {c['number']} '{c['name']}': emergency system {c['emergency_system']} does not exist (only {nde} emergency systems)")
        nek = len(self.decode_encryption_keys().get("keys", []))
        for c in self.decode_channels():
            if c.get("encryption_key", 0) > nek and c["mode"] in ("digital", "fixed_digital"):
                probs.append(f"channel {c['number']} '{c['name']}': encryption key {c['encryption_key']} does not exist (only {nek} key slots)")
        ap = self.decode_aprs()
        for i, n in enumerate(ap.get("report_channels", []), 1):
            if n > nch:
                probs.append(f"APRS report channel {i}: channel {n} does not exist (only {nch} channels)")
        for sl in self.decode_scan_lists():
            for c in sl["channels"]:
                if c > nch:
                    probs.append(f"scan list {sl['index']} '{sl['name']}': channel {c} does not exist (only {nch} channels)")
        for d in self.decode_channels():
            if d["mode"] in ("digital", "fixed_digital"):
                idx = self._tx_index(d["number"])
                if idx and idx not in tg:
                    probs.append(f"channel {d['number']} '{d['name']}': tx contact index {idx} is not a defined talk group")
                if d.get("rx_group") and d["rx_group"] not in rxg:
                    probs.append(f"channel {d['number']} '{d['name']}': rx group {d['rx_group']} is not defined")
            r = d.get("radio_id_index")
            if r not in (None,) and rids and r not in rids and (r + 1) not in rids:
                probs.append(f"channel {d['number']} '{d['name']}': radio id index {r} matches no radio id")
        return probs
