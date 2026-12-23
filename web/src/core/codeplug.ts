import { Page, checkAscii, decodeStr, decodeFreq, decodeTone, encodeFreq, encodeStr, encodeTone, getBits, setBits, shiftOf } from "./codec";
import { Image, PAGE } from "./image";
import { CodecError, Doc, PlanError, arr, asInt, has, isInt, le, numEq, obj, same, unhex, hex, sha256 } from "./util";

type EnumKind = { t: "enum"; map: Map<number, string>; rev: Map<string, number> };
type Kind = { t: "bool" } | { t: "int" } | EnumKind;
const BOOL: Kind = { t: "bool" };
const INT: Kind = { t: "int" };
const en = (entries: Record<number, string> | string[]): EnumKind => {
  const map = new Map<number, string>(Array.isArray(entries) ? entries.map((v, i) => [i, v] as [number, string]) : Object.entries(entries).map(([k, v]) => [Number(k), v] as [number, string]));
  return { t: "enum", map, rev: new Map([...map].map(([k, v]) => [v, k])) };
};

interface ChField { key: string; off: number; mask: number; kind: Kind; family: "analog" | "digital" | null; dups?: [number, number][] }
interface SetField { key: string; off: number; mask: number; kind: Kind; add: number }

export const CH_FIRST = 0x12, CH_LAST = 0x41, CH_SIZE = 48, MAX_CHANNELS = 4000;
export const VFO_PAGE = 0x41, VFO_OFFSETS: Record<string, number> = { a: 0x0f9f, b: 0x0fcf };
const VFO_MAX_CHANNELS = 4000;      // the channel list can never reach the VFO records at this size (see the spec)
export const TXC_A = 0x42, TXC_B = 0x43, TG_BLOCK = 0x44, RXG_BLOCK = 0x0f, SCAN_BLOCK = 0x11;
export const ZONE_FIRST = 0x5c, ZONE_LAST = 0x64, ZONE_SIZE = 145, ZONES_PER_BLOCK = 28, MAX_ZONES = 250;
export const RID_BLOCK = 0x67, QT_BLOCK = 0x0a, QT_MAX = 20, QT_MAXLEN = 127, SET_BLOCK = 0x04, SCAN_MAX = 32, SCAN_SLOTS = 15;
// Roaming: block 0x65 = 16-byte header [zone count, auto roaming, timer minutes, selected zone (1-based)] then 33-byte zone
// entries (name16, member count, 16 member bytes = 1-based roaming channel numbers). Block 0x66 = 26-byte channel entries
// (name16, rx BCD4, tx BCD4, colour code, slot 0/1) from offset 0 and the channel count at 0xFF0.
export const RZ_BLOCK = 0x65, RC_BLOCK = 0x66, RZ_HDR = 0x10, RZ_STRIDE = 33, RZ_MAX = 64, RZ_MEMBERS = 16;
export const RC_STRIDE = 26, RC_MAX = 150, RC_COUNT_AT = 0xff0, ROAM_TIMER_MIN = 1, ROAM_TIMER_MAX = 255;
// APRS (settings block 0x04, confirmed against the vendor software's saved files): send interval seconds/30 at 0x301
// (0 = off), fixed beacon bit 0 of 0x302, latitude 9 ASCII chars at 0x306 + direction at 0x30F, longitude 9 chars at
// 0x310 + direction at 0x319, eight uint16 LE report channels (1-based channel numbers, 0 = current channel) at 0x320,
// repeater delay ms/100 at 0x330, call type bit 0 of 0x331, upload ID 24-bit little-endian at 0x332.
// 0x303-0x305 and 0x31A-0x31F are unknown and never written.
export const AP_SEND = 0x301, AP_BEACON = 0x302, AP_LAT = 0x306, AP_LAT_DIR = 0x30f, AP_LON = 0x310, AP_LON_DIR = 0x319, AP_REPORT = 0x320, AP_REPORTS = 8;
export const AP_DELAY = 0x330, AP_CALL = 0x331, AP_UPLOAD = 0x332, AP_TEXT = 9;
// DTMF (block 0x06, offsets confirmed from the vendor software's saved files, which hold this block as file page 0xE):
// sixteen 16-byte encode entries from 0x000; numeric settings at 0x100-0x104, 0x10C and 0x10E; side tone is bit 0 of 0x105;
// the self ID is three digits at 0x106; group code, interval sign and auto answer at 0x109-0x10B; the PTT ID up, PTT ID
// down, stun and kill codes are 16-byte strings at 0x110, 0x120, 0x130 and 0x140. A code is one byte per character
// (0-9 = 0x00-0x09, A-D = 0x0A-0x0D, * = 0x0E, # = 0x0F) and ends at the first byte above 0x0F (0xFF padding).
// 0x10D, 0x10F and the bytes after 0x150 are unknown and never written. The Special Call "other side code" is not in this
// block: the vendor software keeps it outside the radio blocks we know, so it is not supported.
export const DT_BLOCK = 0x06, DT_ENTRY = 16, DT_ENTRIES = 16, DT_CHARS = "0123456789ABCD*#";
export const DT_SELF_ID = 0x106, DT_SIDE_TONE = 0x105, DT_PAUSE = 0x10c, DT_GROUP = 0x109, DT_SIGN = 0x10a, DT_ANSWER = 0x10b;
export const DT_TEXT: [string, number][] = [["ptt_id_up", 0x110], ["ptt_id_down", 0x120], ["stun_code", 0x130], ["kill_code", 0x140]];
// key, offset, value of byte 0, value per byte step, lowest byte, highest byte
export const DT_NUM: [string, number, number, number, number, number][] = [["pre_carrier", 0x100, -450, 50, 15, 109], ["first_digit", 0x101, 100, 50, 0, 18],
  ["send_duration", 0x102, 80, 10, 0, 192], ["send_interval", 0x103, 80, 10, 0, 192], ["auto_reset", 0x104, 0, 1, 1, 255], ["dial_min_duration", 0x10e, 25, 25, 0, 99]];
const DT_GROUP_NAMES = new Map<number, string>([[0xff, "off"], ...Array.from("ABCD*#", (c, i): [number, string] => [0x0a + i, c])]);
const DT_SIGN_NAMES = new Map<number, string>(Array.from("ABCD*#", (c, i): [number, string] => [0x0a + i, c]));
const DT_ANSWER_NAMES = new Map<number, string>([[0, "off"], [1, "alert_tone"], [2, "alert_tone_and_ack"]]);
const keyOf = (m: Map<number, string>, name: unknown): number | undefined => { for (const [b, n] of m) if (n === name) return b; return undefined; };
export const DT_KEYS = ["side_tone", "pre_carrier", "first_digit", "send_duration", "send_interval", "auto_reset", "self_id", ...DT_TEXT.map((t) => t[0]),
  "group_code", "interval_sign", "auto_answer", "ptt_id_pause", "dial_min_duration", "encode"];
// MDC1200 (called BDC1200 in the vendor menu): settings and contact table in block 0x06, next to DTMF
export const MD_BLOCK = 0x06, MD_PERSONAL = 0xa20, MD_GROUP = 0xa22, MD_PRE = 0xa24, MD_FLAGS = 0xa25, MD_SYNC = 0xa26, MD_RESET = 0xa27, MD_PAUSE = 0xa28;
export const MD_COUNT = 0xa90, MD_CONTACTS = 0xaa0, MD_CSIZE = 20, MD_CMAX = 64, MD_PERSONAL_MAX = 0xdeee, MD_GROUP_MAX = 0xeee;
export const MD_TYPES = new Map<number, string>([[0, "private"], [1, "group"], [2, "all"]]);
export const AC_BLOCK = 0x06, AC_COUNT = 0x1ff, AC_BASE = 0x200, AC_SIZE = 32, AC_MAX = 64, AC_ID_MAX = 99999;
export const AC_KEYS = ["contacts"];
// Digital emergency systems: block 0x10, 8 entries of 20 bytes from 0x000. The same block holds the analog emergency list (no editor in the
// vendor software, layout unconfirmed) and the encryption keys (from 0x300): none of those bytes is ever read or written here.
export const DE_BLOCK = 0x10, DE_BASE = 0x000, DE_SIZE = 20, DE_MAX = 8, DE_NAME = 10;
export const DE_KEYS = ["systems"];
export const DE_ALARM_TYPES = new Map<number, string>([[0, "none"], [1, "only_whistle"], [2, "normal"], [3, "secret"], [4, "secret_with_voice"], [5, "alarm_whistle"]]);
export const DE_ALARM_MODES = new Map<number, string>([[1, "emergency_alarm"], [2, "alarm_call"], [3, "emergency_call"]]);
// Encryption keys (block 0x10 from 0x300): eight 44-byte entries, ID / name / type / 32 key bytes. A key is a secret: it is never part of a decoded
// or exported document, only a fingerprint for AES keys, and a new key is written from a write-only "key" field.
export const EK_BLOCK = 0x10, EK_BASE = 0x300, EK_SIZE = 0x2c, EK_MAX = 8, EK_NAME = 10, EK_KEY = 0x0c;
export const EK_KEYS = ["keys"];
export const EK_TYPES = new Map<number, string>([[0, "none"], [1, "custom"], [2, "arc4"], [3, "aes128"], [4, "aes256"]]);
export const EK_KEYLEN = new Map<string, number>([["custom", 7], ["arc4", 5], ["aes128", 16], ["aes256", 32]]);      // bytes; a key is typed as twice as many hex digits
const EK_ALLOWED = ["name", "type", "has_key", "fingerprint", "slot", "key", "from"];
const DE_FIELDS = ["name", "alarm_type", "alarm_mode", "revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration", "auto_emergency_call"];
export const MD_KEYS = ["personal_id", "group_id", "ptt_beep_tone", "ptt_id_decode", "pre_carrier", "bit_sync_length", "auto_reset", "ptt_id_pause", "contacts"];
// Two Tone (block 0x03; layout mapped offline against the vendor software, see docs/site/data-structures.md)
export const TT_BLOCK = 0x03, TT_COUNT = 0x001, TT_FLAGS = 0x03f, TT_RESET = 0x040, TT_DEC = 0x041, TT_ENC = 0x220, TT_ENC_SIZE = 40, TT_ENC_MAX = 32;
export const TT_FREQ_LO = 2885, TT_FREQ_HI = 31068;
// key, offset, lowest byte, highest byte; the byte is the time in units of 100 ms
export const TT_TIME: [string, number, number, number][] = [["pre_carrier", 0x30, 0, 50], ["first_tone", 0x31, 5, 40], ["second_tone", 0x32, 5, 40],
  ["long_tone", 0x33, 5, 100], ["interval", 0x34, 0, 20], ["polite_wait", 0x36, 0, 50]];
export const TT_FREQ: [string, number][] = [["freq_a", 0x37], ["freq_b", 0x39], ["freq_c", 0x3b], ["freq_d", 0x3d]];
const TT_FORMATS = new Map<number, string>([[0xff, "none"], [0x3f, "long_d"], ...[0, 1, 2, 3].flatMap((a) => [0, 1, 2, 3].filter((b) => b !== a)
  .map((b): [number, string] => [(a << 4) | b, "ABCD"[a] + "-" + "ABCD"[b]]))]);
const TT_CALLS = new Map<number, string>([[0, "none"], [1, "call_alert"], [2, "voice_call_alert"], [3, "select_call"]]);
const TT_REPLIES = new Map<number, string>([[0, "no"], [1, "yes"], [0xff, "no"]]);        // a radio pads an unused row with 0xFF
const TT_TYPES = new Map<number, string>([[0, "dual"], [1, "single"], [0xfe, "dual"]]);   // a radio marks dual tone with 0xFE
export const TT_KEYS = [...TT_TIME.map((t) => t[0]), ...TT_FREQ.map((t) => t[0]), "idle_ack", "side_tone", "auto_reset", "decode", "encode"];
// Five Tone (the same block 0x03, from 0x730). Digit fields hold one symbol per byte (0-9 and A-F as 0 to 15) with 0xFF after the last.
export const FT_SELF = 0x730, FT_STD = 0x735, FT_RESP = 0x736, FT_SELF_MAX = 5;
export const FT_MSG = 0x750, FT_MSG_N = 8, FT_MSG_SIZE = 16, FT_MSG_CODE = 2, FT_MSG_CODE_MAX = 12;
const FT_PTT: [string, number][] = [["bot", 0x7d0], ["eot", 0x7f0]];                        // 16 digit bytes, then standard (+0x10) and tone length (+0x11)
const FT_PTT_MAX = 16;
export const FT_SC = 0x820, FT_SC_N = 32, FT_SC_SIZE = 0x30, FT_SC_OTHER_MAX = 5, FT_SC_DATA = 0x10, FT_SC_DATA_MAX = 16, FT_SC_NAME = 0x20;
const FT_SYMBOLS = "0123456789ABCDEF";
const FT_STANDARDS = new Map<number, string>([[0, "zvei1"], [1, "zvei2"], [2, "zvei3"], [3, "ccir1"], [4, "ccir2"], [5, "ccir3"], [6, "eea"], [7, "eia"]]);
const FT_RESPONSES = new Map<number, string>([[0, "none"], [1, "alert_tone"], [2, "alert_tone_and_ack"]]);
const FT_FUNCS = new Map<number, string>([[0, "squelch"], [1, "all_call"], [2, "emergency_alarm"], [3, "stun"], [4, "kill"], [5, "wake_up"], [6, "group_call"]]);
const FT_CALLS = new Map<number, string>([[0xff, "off"], [0, "ani"], [1, "data"]]);
const FT_DELIMS = new Map<number, string>([[0, "none"], ...[..."ABCDEF"].map((c, i): [number, string] => [i + 1, c])]);
interface FtNum { key: string; off: number; dec: (b: number) => number | null; enc: (v: number) => number | null; what: string }
const FT_NUMS: FtNum[] = [
  { key: "pre_carrier", off: 0x73a, dec: (b) => (b >= 15 && b <= 109 ? (b - 9) * 50 : null), enc: (v) => (v % 50 === 0 && v >= 300 && v <= 5000 ? v / 50 + 9 : null), what: "300 to 5000 ms in steps of 50" },
  { key: "auto_reset", off: 0x73b, dec: (b) => (b >= 1 ? b : null), enc: (v) => (v >= 1 && v <= 255 ? v : null), what: "1 to 255 seconds" },
  { key: "delay_after_send", off: 0x73c, dec: (b) => (b >= 1 ? b * 10 : null), enc: (v) => (v % 10 === 0 && v >= 10 && v <= 2550 ? v / 10 : null), what: "10 to 2550 ms in steps of 10" },
  { key: "ptt_id_pause", off: 0x73d, dec: (b) => (b === 0 || (b >= 5 && b <= 75) ? b : null), enc: (v) => (v === 0 || (v >= 5 && v <= 75) ? v : null), what: "0 (off) or 5 to 75 seconds" },
];
const FT_TONE: FtNum = { key: "tone_long", off: 0, dec: (b) => (b >= 3 && b <= 10 ? b * 10 : null), enc: (v) => (v % 10 === 0 && v >= 30 && v <= 100 ? v / 10 : null), what: "30 to 100 ms in steps of 10" };
export const FT_KEYS = ["self_id", "decode_standard", "decode_response", ...FT_NUMS.map((f) => f.key), "messages", "bot", "eot", "special_calls"];
export const AP_KEYS = ["send_interval", "fixed_beacon", "latitude", "latitude_dir", "longitude", "longitude_dir", "repeater_delay", "call_type", "upload_id", "report_channels"];

const MODES = en(["analog", "digital", "fixed_analog", "fixed_digital"]);
const POWER = en(["low", "mid", "high"]);
const BANDWIDTH = en(["12.5k", "25k"]);
const APRS = en(["off", "digital", "analog"]);
const RXSQL = en(["carrier/ctc", "optional", "ctc&optional", "ctc|optional"]);
const STEP = en(["2.5k", "5k", "6.25k", "10k", "12.5k", "25k", "50k", "100k"]);
const SIGNALING = en(["none", "dtmf", "two_tone", "five_tone", "mdc1200"]);
const PTTID = en(["off", "bot", "eot", "both"]);
const SLOT = en(["TS1", "TS2"]);
const CALLTYPE = new Map<number, string>([[3, "private"], [4, "group"], [5, "all"]]);
const CALLTYPE_REV = new Map([...CALLTYPE].map(([k, v]) => [v, k]));
// One-key operation tables live in the settings block (spec: "One-Key Operation"). Analog Call (0x120) is left out: the
// spec says its field order is unresolved. Padding bytes and anything not listed are never written.
const CALL_WAY = en(["off", "analog", "digital"]);
const DIGITAL_CALL = en(["off", "private", "group", "message", "call_alert", "radio_check", "remote_monitor", "active", "kill"]);
const OPERATE_MODE = en(["call", "menu"]);
const MENU_SELECT = en(["off", "sms", "new_sms", "shortcut_text", "inbox", "outbox", "contact_list", "manual_dial", "call_log", "sent_call", "answered_call", "missed_call", "zone", "radio_setting"]);
/** (key, offset in the entry, size in bytes, enum | null for a plain integer) */
type OkField = [string, number, number, EnumKind | null];
const ANALOG_CALL_TYPE = en(["off", "dtmf", "two_tone", "five_tone"]);
/** The analog call ID is 1-based into the DTMF codes (16), the Two Tone encode list (32) or the Five Tone special calls (32); 0 = none. */
const ANALOG_CALL_ID_MAX: Record<number, number> = { 0: 0, 1: 16, 2: 32, 3: 32 };
const ONE_KEY_TABLES: Record<string, { base: number; stride: number; count: number; fields: OkField[] }> = {
  one_touch_call: { base: 0x200, stride: 5, count: 5, fields: [["call_type", 0, 1, CALL_WAY], ["call_object", 1, 2, null], ["digital_call_type", 3, 1, DIGITAL_CALL], ["sms", 4, 1, null]] },
  fun_plus: { base: 0x230, stride: 7, count: 10, fields: [["operate_mode", 0, 1, OPERATE_MODE], ["menu_select", 1, 1, MENU_SELECT], ["call_way", 3, 1, CALL_WAY], ["call_object", 4, 1, null], ["digital_call_type", 5, 1, DIGITAL_CALL], ["sms", 6, 1, null]] },
  analog_call: { base: 0x120, stride: 2, count: 4, fields: [["call_type", 0, 1, ANALOG_CALL_TYPE], ["call_id", 1, 1, null]] },
};
/** What the one-key editors need per table: each field's key and either its choices or its largest value. */
export function oneKeyFieldInfo(table: string): { key: string; choices?: string[]; max?: number }[] {
  return ONE_KEY_TABLES[table].fields.map(([key, , size, e]) => (e ? { key, choices: [...e.map.values()] } : { key, max: 256 ** size - 1 }));
}
const COLOURS = en(["white", "black", "orange", "red", "yellow", "green", "cyan", "blue"]);
const POWER_ON = en(["picture", "message", "battery"]);
const APO = en(["off", "30min", "60min", "120min", "240min", "480min"]);
const GPSMODE = en(["gps", "bds", "gps+bds"]);
const SPEEDU = en(["kph", "mph", "kts"]);
export const BUTTON_NAMES = [
  "none", "power_select", "volt", "talkaround", "digital_encrypt", "call", "vox", "vfo_mem", "alarm",
  "one_touch_call_1", "one_touch_call_2", "one_touch_call_3", "one_touch_call_4", "one_touch_call_5",
  "sms", "csv_contacts", "zone_up", "zone_down", "scan", "record_switch", "previous_record",
  "next_record", "fm_radio", "fm_search", "gps_information", "monitor", "switch_main_channel",
  "lone_work", "keypad_lock", "nuisance_channel_delete", "tbst_send", "aprs_send", "channel_type",
  "display_mode", "ctc_scan", "ctc_setting", "silent_tone", "roaming", "sub_ptt",
  "analog_scramble_switch", "one_key_scan_freq", "flashlight", "man_down_alarm",
];
const BUTTONS = en(BUTTON_NAMES);

const sf = (key: string, off: number, mask: number, kind: Kind, add = 0): SetField => ({ key, off, mask, kind, add });
const SET_FIELDS: SetField[] = [
  sf("power_on_interface", 0x000, 0xff, POWER_ON), sf("allow_reset", 0x01d, 0x01, BOOL), sf("auto_power_off", 0x01e, 0xff, APO),
  sf("backlight_brightness", 0x030, 0xff, INT, 1), sf("backlight_duration_raw", 0x031, 0xff, INT),
  sf("callsign_colour", 0x034, 0x0f, COLOURS), sf("standby_text_colour", 0x035, 0x0f, COLOURS), sf("menu_exit_time", 0x036, 0xff, INT),
  sf("channel_a_colour", 0x038, 0x0f, COLOURS), sf("channel_b_colour", 0x039, 0x0f, COLOURS),
  sf("zone_a_colour", 0x03a, 0x0f, COLOURS), sf("zone_b_colour", 0x03b, 0x0f, COLOURS),
  sf("gps_enabled", 0x040, 0x01, BOOL), sf("gps_distance_imperial", 0x040, 0x02, BOOL), sf("gps_mode", 0x040, 0x0c, GPSMODE),
  sf("gps_speed_unit", 0x040, 0x30, SPEEDU), sf("gps_display_dms", 0x040, 0x40, BOOL), sf("utc_offset", 0x041, 0xff, INT, -12),
  sf("gps_report_interval_s", 0x042, 0xff, INT), sf("private_call_match", 0x060, 0x01, BOOL), sf("group_call_match", 0x060, 0x02, BOOL),
  sf("call_hold_time_s", 0x061, 0xff, INT), sf("active_retries", 0x063, 0xff, INT),
  sf("auto_key_lock", 0x085, 0x01, BOOL), sf("knob_lock", 0x085, 0x02, BOOL), sf("side_key_lock", 0x085, 0x04, BOOL),
  sf("auto_lock_delay_s", 0x086, 0xff, INT),
  sf("sk1_short", 0x087, 0xff, BUTTONS), sf("sk1_long", 0x088, 0xff, BUTTONS), sf("sk2_short", 0x089, 0xff, BUTTONS), sf("sk2_long", 0x08a, 0xff, BUTTONS),
  sf("p1_short", 0x08d, 0xff, BUTTONS), sf("p1_long", 0x08e, 0xff, BUTTONS), sf("p2_short", 0x08f, 0xff, BUTTONS), sf("p2_long", 0x090, 0xff, BUTTONS),
  sf("long_press_time", 0x093, 0xff, INT, 1),
];
const SET_KEYS = new Set([...SET_FIELDS.map((f) => f.key), "power_on_line1", "power_on_line2"]);
const SET_RANGE: Record<string, [number, number]> = {
  backlight_brightness: [1, 6], utc_offset: [-12, 13], long_press_time: [1, 5], menu_exit_time: [1, 30],
  gps_report_interval_s: [5, 255], auto_lock_delay_s: [5, 60], call_hold_time_s: [0, 61], active_retries: [1, 8],
};

const cf = (key: string, off: number, mask: number, kind: Kind, family: "analog" | "digital" | null = null, dups?: [number, number][]): ChField => ({ key, off, mask, kind, family, dups });
const CH_FIELDS: ChField[] = [
  cf("forbid_tx", 0x18, 0x08, BOOL), cf("power", 0x18, 0x06, POWER), cf("lone_worker", 0x18, 0x01, BOOL),
  cf("bandwidth", 0x19, 0x80, BANDWIDTH), cf("scan_add", 0x19, 0x40, BOOL), cf("scan_list", 0x19, 0x3c, INT),
  cf("forbid_talkaround", 0x1a, 0x80, BOOL), cf("aprs_rx", 0x1a, 0x04, BOOL),
  cf("emergency_indicator", 0x1b, 0x80, BOOL), cf("emergency_ack", 0x1b, 0x40, BOOL), cf("emergency_system", 0x1b, 0x1f, INT),
  cf("squelch", 0x1c, 0xf0, INT), cf("aprs_report", 0x1c, 0x0c, APRS), cf("rx_squelch_mode", 0x26, 0x70, RXSQL),
  cf("step", 0x27, 0xf0, STEP), cf("signaling", 0x27, 0x0f, SIGNALING), cf("ptt_id_type", 0x29, 0xf0, PTTID), cf("radio_id_index", 0x2b, 0xff, INT),
  cf("vox", 0x1d, 0x80, BOOL, "analog"), cf("scramble", 0x1d, 0x40, BOOL, "analog"), cf("compander", 0x1d, 0x20, BOOL, "analog", [[0x25, 0x20]]),
  cf("talkback", 0x1d, 0x10, BOOL, "analog"), cf("ptt_id_display", 0x1f, 0x40, BOOL, "analog", [[0x26, 0x80]]), cf("ptt_id", 0x1f, 0x3f, INT, "analog"),
  cf("encryption", 0x1d, 0x80, BOOL, "digital"), cf("short_data_confirm", 0x1d, 0x40, BOOL, "digital"), cf("tdma_direct", 0x1d, 0x20, BOOL, "digital"),
  cf("timeslot", 0x1d, 0x10, SLOT, "digital"), cf("color_code", 0x1d, 0x0f, INT, "digital"), cf("private_confirm", 0x1f, 0x40, BOOL, "digital"),
  cf("rx_group", 0x1f, 0x3f, INT, "digital"), cf("encryption_key", 0x2a, 0xff, INT, "digital"), cf("aprs_report_channel", 0x20, 0xff, INT, "digital"),
];
const CH_KEYS = new Set(CH_FIELDS.map((f) => f.key));
const REF_KEYS = new Set(["rx_group", "scan_list"]);
const CH_MAX: Record<string, number> = { aprs_report_channel: 7 };   // fields whose byte is wider than the values the vendor software offers
export const CH_ALLOWED = new Set([...CH_KEYS, "number", "name", "mode", "rx", "tx", "rx_tone", "tx_tone", "tx_contact"]);
export const SECTIONS = ["settings", "vfo", "one_key", "roaming", "aprs", "dtmf", "two_tone", "five_tone", "mdc1200", "analog_contacts", "digital_emergency", "encryption_keys", "radio_ids", "quick_messages", "talk_groups", "rx_groups", "scan_lists", "zones", "channels"];

/** Allowed values of an enumerated channel field (power, bandwidth, timeslot, ...), or null. */
export function channelChoices(key: string): string[] | null {
  if (key === "mode") return [...MODES.map.values()];
  const f = CH_FIELDS.find((x) => x.key === key);
  return f && f.kind.t === "enum" ? [...f.kind.map.values()] : null;
}
export interface ChannelFieldInfo { key: string; kind: "bool" | "int" | "enum"; choices: string[] | null; family: "analog" | "digital" | null; max: number }
/** Every editable channel field with its type, for generic editors. */
export function channelFieldInfo(): ChannelFieldInfo[] {
  return CH_FIELDS.map((f) => ({ key: f.key, kind: f.kind.t, choices: f.kind.t === "enum" ? [...f.kind.map.values()] : null, family: f.family, max: CH_MAX[f.key] ?? f.mask >> shiftOf(f.mask) }));
}
export function settingKind(key: string): "bool" | "enum" | "int" | "text" | null {
  const f = SET_FIELDS.find((x) => x.key === key);
  if (f) return f.kind.t;
  return key === "power_on_line1" || key === "power_on_line2" ? "text" : null;
}
export function settingChoices(key: string): string[] | null {
  const f = SET_FIELDS.find((x) => x.key === key);
  return f && f.kind.t === "enum" ? [...f.kind.map.values()] : null;
}
export function settingRange(key: string): [number, number] | null {
  const f = SET_FIELDS.find((x) => x.key === key);
  if (!f || f.kind.t !== "int") return null;
  return SET_RANGE[key] ?? [f.add, (f.mask >> shiftOf(f.mask)) + f.add];
}
export const settingKeys = () => SET_FIELDS.map((f) => f.key);

const family = (modeRaw: number) => (modeRaw === 0 || modeRaw === 2 ? "analog" : "digital");
export const isDigitalMode = (m: unknown) => m === "digital" || m === "fixed_digital";

/** name for idx if it is unique among `names`, else idx. */
function uniqueRef(names: Map<number, string>, idx: number): string | number {
  const n = names.get(idx);
  if (n && [...names.values()].filter((x) => x === n).length === 1) return n;
  return idx;
}

/** Resolve a reference given as number or name; names are looked up in the pre-edit state first. */
function resolveRef(v: unknown, names: Map<number, string>, what: string, old?: Map<number, string>): number {
  const i = asInt(v);
  if (i !== null) return i;
  for (const table of [old ?? new Map<number, string>(), names]) {
    const hits = [...table].filter(([, n]) => n === v).map(([k]) => k);
    if (hits.length === 1) return hits[0];
    if (hits.length > 1) throw new PlanError(`${what} '${v}': ambiguous name, use the number`);
  }
  throw new PlanError(`${what} '${v}': no such name`);
}

const le24 = (p: Page, o: number) => p.get(o) | (p.get(o + 1) << 8) | (p.get(o + 2) << 16);
const u16 = (p: Page, o: number) => p.get(o) | (p.get(o + 1) << 8);
const isBlank = (p: Page, from: number, len: number) => { for (let i = 0; i < len; i++) { const x = p.get(from + i); if (x !== 0 && x !== 0xff) return false; } return true; };
const repr = (v: unknown) => (typeof v === "string" ? `'${v}'` : String(v));

export class Names {
  constructor(readonly tables: Record<string, Map<number, string>> = {}) {}
  get(k: string) { return this.tables[k] ?? new Map<number, string>(); }
  has(k: string) { return has(this.tables, k); }
  old(k: string) { return this.tables[k + "_old"]; }
}

function decodeValue(raw: number, kind: Kind): unknown {
  if (kind.t === "bool") return raw !== 0;
  if (kind.t === "enum") return kind.map.get(raw) ?? raw;
  return raw;
}

/**
 * Decode / patch the DM-32UV codeplug. Design rule: patch, never regenerate. Every encoder starts from
 * the bytes the radio already holds and changes only the fields whose decoded value differs from what
 * the caller supplied, so unknown bytes survive and an unedited export -> apply is byte-identical.
 */
export class Codeplug {
  constructor(readonly img: Image) {}

  // ================================================================ channels
  channelCount(): number {
    if (!this.img.has(CH_FIRST)) return 0;
    const p = this.img.page(CH_FIRST);
    const n = p.get(0) | (p.get(1) << 8);
    return n === 0xffff ? 0 : n;
  }
  private chLoc(n: number): [number, number] {
    return n <= 84 ? [CH_FIRST, 0x10 + (n - 1) * CH_SIZE] : [CH_FIRST + 1 + Math.floor((n - 85) / 85), ((n - 85) % 85) * CH_SIZE];
  }
  private chRec(n: number, create = false): Page {
    const [pid, off] = this.chLoc(n);
    if (pid > CH_LAST) throw new PlanError(`channel ${n} is out of range`);
    return this.img.page(pid, create).sub(off, CH_SIZE);
  }
  private txcLoc(n: number): [number, number] { return n <= 2047 ? [TXC_A, (n - 1) * 2] : [TXC_B, (n & 0x7ff) * 2]; }
  private txIndex(n: number): number {
    const [pid, off] = this.txcLoc(n);
    if (!this.img.has(pid)) return 0;
    const p = this.img.page(pid);
    return ((p.get(off) >> 4) << 8) | p.get(off + 1);
  }

  decodeChannel(rec: Page, n = 0, names = new Names()): Doc {
    const modeRaw = rec.get(0x18) >> 4;
    const fam = family(modeRaw);
    const d: Doc = {};
    d.number = n;
    d.name = decodeStr(rec.bytes(0, 16));
    d.mode = MODES.map.get(modeRaw) ?? modeRaw;
    d.rx = this.freqOrRaw(rec, 0x10);
    d.tx = this.freqOrRaw(rec, 0x14);
    d.rx_tone = decodeTone(rec.bytes(0x21, 2));
    d.tx_tone = decodeTone(rec.bytes(0x23, 2));
    for (const f of CH_FIELDS) {
      if (f.family && f.family !== fam) continue;
      const raw = getBits(rec, f.off, f.mask);
      let v: unknown = decodeValue(raw, f.kind);
      if (f.key === "radio_id_index" && raw === 0xff) v = null;
      else if (f.key === "rx_group" && names.has("rx_groups")) v = raw !== 0 ? uniqueRef(names.get("rx_groups"), raw) : 0;
      else if (f.key === "scan_list" && names.has("scan_lists")) v = raw !== 0 ? uniqueRef(names.get("scan_lists"), raw) : 0;
      d[f.key] = v;
    }
    return d;
  }
  private freqOrRaw(rec: Page, off: number): number | string | null {
    try { return decodeFreq(rec.bytes(off, 4)); } catch (e) {
      if (e instanceof CodecError) return "raw:" + hex(rec.bytes(off, 4));
      throw e;
    }
  }

  // ================================================================ VFO A / VFO B
  // Two ordinary 48-byte channel records at the end of block 0x41, the "vfo" section of export()/apply(). The VFO
  // talk group lives in block 0x43 and is left alone (the protocol notes call it read-only); a VFO has no name.
  private vfoRec(which: string): Page {
    const o = VFO_OFFSETS[which];
    if (o === undefined) throw new PlanError(`unknown VFO '${which}': use 'a' or 'b'`);
    if (!this.img.has(VFO_PAGE)) throw new PlanError(`this image has no VFO block (0x${VFO_PAGE.toString(16).toUpperCase().padStart(2, "0")})`);
    if (this.channelCount() > VFO_MAX_CHANNELS) throw new PlanError("the channel list reaches the VFO records: refusing to touch them");
    return this.img.page(VFO_PAGE).sub(o, CH_SIZE);
  }

  /** {a: {...}, b: {...}} in the channel field vocabulary, without number, name or tx_contact. Empty without block 0x41. */
  decodeVfo(): Doc {
    const out: Doc = {};
    if (!this.img.has(VFO_PAGE)) return out;
    const names = this.names();
    for (const w of Object.keys(VFO_OFFSETS)) {
      const rec = this.vfoRec(w).bytes();
      const d = this.decodeChannel(new Page(rec, 0, CH_SIZE), 0, names);
      delete d.number; delete d.name;
      out[w] = d;
    }
    return out;
  }

  applyVfo(vfo: Doc) {
    const extra = Object.keys(vfo).filter((k) => !(k in VFO_OFFSETS));
    if (extra.length) throw new PlanError(`unknown VFO key(s): ${JSON.stringify(extra.sort())}`);
    const names = this.names();
    const saved = Object.keys(VFO_OFFSETS).map((w) => [w, this.vfoRec(w).bytes()] as const);
    try {
      for (const [w, v] of Object.entries(vfo)) {
        let d: Doc = { ...obj(v) };
        delete d.number;
        if (has(d, "tx_contact")) throw new PlanError("the VFO talk group is not editable (the protocol notes call it read-only)");
        if (has(d, "name")) throw new PlanError("a VFO has no name");
        const rec = this.vfoRec(w);
        const cur = this.decodeChannel(new Page(rec.bytes(), 0, CH_SIZE), 0, names);
        if (has(d, "mode") && d.mode !== cur.mode) {
          // Switching analog <-> digital redefines some fields. Values that just repeat what the VFO had (an edited
          // export carries all of them) are ignored; a real change to a field the new mode does not have is still
          // refused by applyChannel.
          d = Object.fromEntries(Object.entries(d).filter(([k, x]) => k === "mode" || !(k in cur) || !numEq(x, cur[k])));
        }
        this.applyChannel(rec, d, `VFO ${w.toUpperCase()}`, names);
      }
    } catch (e) {
      for (const [w, b] of saved) this.vfoRec(w).put(0, b);           // a refused edit changes nothing, not even part of it
      throw e;
    }
  }

  // ================================================================ one-key operation (One Touch Call, Fun+)
  /** {one_touch_call: [5 entries], fun_plus: [10 entries]}; empty when the image has no settings block. */
  decodeOneKey(): Doc {
    const out: Doc = {};
    if (!this.img.has(SET_BLOCK)) return out;
    const p = this.img.page(SET_BLOCK);
    for (const [name, t] of Object.entries(ONE_KEY_TABLES)) {
      const rows: Doc[] = [];
      for (let i = 0; i < t.count; i++) {
        const o = t.base + i * t.stride;
        const d: Doc = { index: i + 1 };
        for (const [key, off, size, en_] of t.fields) {
          let raw = 0;
          for (let b = size - 1; b >= 0; b--) raw = raw * 256 + p.get(o + off + b);
          d[key] = en_ ? (en_.map.get(raw) ?? raw) : raw;
        }
        rows.push(d);
      }
      out[name] = rows;
    }
    return out;
  }

  applyOneKey(doc: Doc) {
    const extra = Object.keys(doc).filter((k) => !(k in ONE_KEY_TABLES));
    if (extra.length) throw new PlanError(`unknown one-key table(s): ${JSON.stringify(extra.sort())}`);
    if (!Object.keys(doc).length) return;
    if (!this.img.has(SET_BLOCK)) throw new PlanError(`this image has no settings block (0x${SET_BLOCK.toString(16).toUpperCase().padStart(2, "0")})`);
    const p = this.img.page(SET_BLOCK);
    const saved = p.bytes();
    try {
      for (const [name, rowsAny] of Object.entries(doc)) {
        const t = ONE_KEY_TABLES[name];
        if (!Array.isArray(rowsAny) || rowsAny.length !== t.count) throw new PlanError(`${name} needs exactly ${t.count} entries`);
        rowsAny.forEach((rowAny, i) => {
          const row = obj(rowAny);
          if (has(row, "index") && asInt(row.index) !== i + 1) throw new PlanError(`${name}: entry ${i + 1} has index ${JSON.stringify(row.index)}: keep entries in order`);
          const keys = new Set(t.fields.map((f) => f[0]));
          const bad = Object.keys(row).filter((k) => k !== "index" && !keys.has(k));
          if (bad.length) throw new PlanError(`${name} ${i + 1}: unknown field(s) ${JSON.stringify(bad.sort())}`);
          const o = t.base + i * t.stride;
          const before = p.bytes(o, t.stride);
          for (const [key, off, size, en_] of t.fields) {
            if (!has(row, key)) continue;
            const v = row[key];
            let raw: number;
            if (en_) {
              const r = isInt(v) && en_.map.has(v as number) ? (v as number) : typeof v === "string" ? en_.rev.get(v) : undefined;
              if (r === undefined) throw new PlanError(`${name} ${i + 1}: '${key}' must be one of ${JSON.stringify([...en_.map.values()])}, got ${JSON.stringify(v)}`);
              raw = r;
            } else {
              const max = 256 ** size - 1;
              if (!isInt(v) || (v as number) < 0 || (v as number) > max) throw new PlanError(`${name} ${i + 1}: '${key}' must be a whole number from 0 to ${max}`);
              raw = v as number;
            }
            for (let b = 0; b < size; b++) {                                   // touch only what changed, little-endian
              const byte = Math.floor(raw / 256 ** b) % 256;
              if (p.get(o + off + b) !== byte) p.set(o + off + b, byte);
            }
          }
          if (name === "analog_call" && p.bytes(o, t.stride).some((x, k) => x !== before[k])) {
            const ctype = p.get(o), cid = p.get(o + 1), mx = ANALOG_CALL_ID_MAX[ctype];
            if (mx === undefined) { /* a type the vendor software cannot make: nothing to check against */ }
            else if (ctype === 0 && cid !== 0) throw new PlanError(`analog_call ${i + 1}: 'call_id' must be 0 when the call type is off`);
            else if (cid > mx) throw new PlanError(`analog_call ${i + 1}: 'call_id' must be 0 to ${mx} for call type ${[...ANALOG_CALL_TYPE.map.values()][ctype]}`);
          }
        });
      }
    } catch (e) {
      p.put(0, saved);                                    // a refused edit changes nothing, not even part of it
      throw e;
    }
  }

  decodeChannels(names = new Names()): Doc[] {
    const out: Doc[] = [];
    for (let n = 1; n <= this.channelCount(); n++) {
      const d = this.decodeChannel(this.chRec(n), n, names);
      if (this.img.has(TXC_A) || this.img.has(TXC_B)) {
        if (isDigitalMode(d.mode)) {
          const idx = this.txIndex(n);
          d.tx_contact = idx !== 0 ? uniqueRef(names.get("talk_groups"), idx) : 0;
        }
      }
      out.push(d);
    }
    return out;
  }

  private applyChannel(rec: Page, d: Doc, n: number | string, names: Names) {
    let cur = this.decodeChannel(rec, 0, names);
    const unknown = Object.keys(d).filter((k) => !CH_ALLOWED.has(k));
    if (unknown.length) throw new PlanError(`channel ${n}: unknown field(s) ${JSON.stringify(unknown.sort())}`);
    // mode first: it redefines bytes 0x1D / 0x1F
    if (has(d, "mode") && d.mode !== cur.mode) {
      const m = d.mode;
      let raw: number | undefined = typeof m === "string" ? MODES.rev.get(m) : undefined;
      if (raw === undefined) { const i = asInt(m); if (i !== null && MODES.map.has(i)) raw = i; }
      if (raw === undefined) throw new PlanError(`channel ${n}: bad mode '${m}'`);
      if (family(raw) !== family(rec.get(0x18) >> 4)) {
        rec.set(0x1d, 0);
        rec.set(0x1f, rec.get(0x1f) & 0x80);
        if (family(raw) === "digital") rec.set(0x1d, 0x01);        // color code 1, TS1
      }
      rec.set(0x18, (rec.get(0x18) & 0x0f) | (raw << 4));
      cur = this.decodeChannel(rec, 0, names);
    }
    const fam = family(rec.get(0x18) >> 4);
    if (has(d, "name") && d.name !== cur.name) {
      if (typeof d.name !== "string") throw new PlanError(`channel ${n}: name must be text`);
      checkAscii(d.name, 16, `channel ${n} name`);
      rec.put(0, encodeStr(d.name, 16, 0x00, false));
    }
    for (const [k, off] of [["rx", 0x10], ["tx", 0x14]] as const) {
      if (has(d, k) && !numEq(d[k], cur[k])) {
        const v = d[k];
        if (typeof v === "string" && v.startsWith("raw:")) rec.put(off, unhex(v.slice(4)));
        else rec.put(off, encodeFreq(v));
      }
    }
    for (const [k, off] of [["rx_tone", 0x21], ["tx_tone", 0x23]] as const) {
      if (has(d, k) && d[k] !== cur[k]) rec.put(off, encodeTone(d[k]));
    }
    for (const f of CH_FIELDS) {
      if (!has(d, f.key)) continue;
      if (f.family && f.family !== fam) {
        const x = d[f.key];
        if (!(x === null || x === false || (isInt(x) && x === 0))) throw new PlanError(`channel ${n}: '${f.key}' only applies to ${f.family} channels`);
        continue;
      }
      let v = d[f.key];
      if (REF_KEYS.has(f.key) && !isInt(v)) {
        const tkey = f.key === "rx_group" ? "rx_groups" : "scan_lists";
        v = resolveRef(v, names.get(tkey), `channel ${n} ${f.key}`, names.old(tkey));
      }
      if (f.kind.t === "bool" && typeof v !== "boolean") throw new PlanError(`channel ${n}: '${f.key}' must be true/false`);
      if (same(v, cur[f.key])) continue;
      let raw: number;
      if (f.key === "radio_id_index" && v === null) raw = 0xff;
      else if (f.kind.t === "bool") raw = v ? 1 : 0;
      else if (f.kind.t === "enum") {
        const iv = asInt(v);
        const r = iv !== null && f.kind.map.has(iv) ? iv : typeof v === "string" ? f.kind.rev.get(v) : undefined;
        if (r === undefined) throw new PlanError(`channel ${n}: '${f.key}' must be one of ${JSON.stringify([...f.kind.map.values()])}, got ${repr(v)}`);
        raw = r;
      } else {
        const iv = asInt(v);
        if (iv === null) throw new PlanError(`channel ${n}: '${f.key}' must be an integer`);
        const mx = CH_MAX[f.key];
        if (mx !== undefined && (iv < 0 || iv > mx)) throw new PlanError(`channel ${n}: '${f.key}' must be 0 to ${mx}`);
        raw = iv;
      }
      try {
        setBits(rec, f.off, f.mask, raw);
        for (const [doff, dmask] of f.dups ?? []) setBits(rec, doff, dmask, raw);
      } catch (e) {
        if (e instanceof CodecError) throw new PlanError(`channel ${n}: '${f.key}': ${e.message}`);
        throw e;
      }
    }
  }

  /** A channel's emergency system is 0 (none) or the number of one of the digital emergency systems, and only a digital channel can use one.
   *  The list checked against is the document's own when it has one, so a system and the channels that use it can be added together.
   *  Values a channel already holds are not re-checked. */
  private checkChannelEmergency(doc: Doc) {
    if (!Array.isArray(doc.channels)) return;
    const dd = doc.digital_emergency as Doc | undefined;
    const systems = dd && typeof dd === "object" && Object.keys(dd).length ? dd.systems : undefined;
    const limit = Array.isArray(systems) ? systems.length : ((this.decodeDigitalEmergency().systems as Doc[] | undefined) ?? []).length;
    const cur = new Map(this.decodeChannels().map((c) => [c.number as number, c]));
    for (const c of doc.channels as unknown[]) {
      if (c === null || typeof c !== "object" || Array.isArray(c) || !has(c as Doc, "emergency_system")) continue;
      const ch = c as Doc;
      const v = ch.emergency_system, was = cur.get(ch.number as number)?.emergency_system ?? 0;
      if (same(v, was)) continue;
      if (!isInt(v) || v < 0 || v > limit) throw new PlanError(`channel ${ch.number}: 'emergency_system' must be 0 (none) or the number of an emergency system (1 to ${limit})`);
      if (v !== 0 && !isDigitalMode(ch.mode)) throw new PlanError(`channel ${ch.number}: only a digital channel can use an emergency system`);
    }
  }

  applyChannels(chans: unknown[], names: Names) {
    if (chans.length > MAX_CHANNELS) throw new PlanError(`too many channels (${chans.length} > ${MAX_CHANNELS})`);
    const old = this.channelCount();
    chans.forEach((c, i0) => {
      const i = i0 + 1, o = obj(c);
      if (has(o, "number") && !(isInt(o.number) && o.number === i))
        throw new PlanError(`channel list position ${i} has number ${o.number}: renumbering is not supported (zones/scan lists refer to channels by number). Keep numbers equal to list position.`);
    });
    chans.forEach((c, i0) => {
      const i = i0 + 1;
      const d: Doc = { ...obj(c) };
      const txC = d.tx_contact;
      delete d.tx_contact;
      let rec: Page;
      if (i > old) {                                        // new channel: clone previous record as template
        rec = this.chRec(i, true);
        if (i > 1) rec.put(0, this.chRec(i - 1).bytes()); else { rec.fill(0, CH_SIZE, 0); rec.set(0x18, 0); }
        if (!has(d, "name") || !has(d, "rx")) throw new PlanError(`new channel ${i} needs at least 'name' and 'rx'`);
        if (!has(d, "tx")) d.tx = d.rx;
      } else rec = this.chRec(i);
      const famBefore = family(rec.get(0x18) >> 4);
      this.applyChannel(rec, d, i, names);
      this.applyTxContact(i, rec, txC, names, i > old, family(rec.get(0x18) >> 4) !== famBefore);
    });
    for (let i = chans.length + 1; i <= old; i++) this.chRec(i).fill(0, CH_SIZE, 0xff);     // removed channels
    if (chans.length !== old) {
      const p = this.img.page(CH_FIRST, true);
      p.set(0, chans.length & 0xff);
      p.set(1, chans.length >> 8);
    }
  }

  /** Update the per-channel TX contact entry (blocks 0x42/0x43), only when the index or the analog/digital flag changes. */
  private applyTxContact(n: number, rec: Page, value: unknown, names: Names, isNew: boolean, modeChanged: boolean) {
    const digital = family(rec.get(0x18) >> 4) === "digital";
    const [pid, off] = this.txcLoc(n);
    const have = this.img.has(pid);
    const curIdx = have ? this.txIndex(n) : 0;
    let idx: number;
    if (value === null || value === undefined) {
      if (!isNew && !modeChanged) return;
      idx = !isNew ? curIdx : 0;
    } else if (isInt(value) && value === 0) idx = 0;
    else idx = resolveRef(value, names.get("talk_groups"), `channel ${n} tx_contact`, names.old("talk_groups"));
    if (idx < 0 || idx > 4095) throw new PlanError(`channel ${n}: tx_contact ${idx} out of range`);
    if (have && idx === curIdx && !(isNew || modeChanged)) return;
    const p = this.img.page(pid, true);
    const b0 = (p.get(off) & 0x0e) | ((idx >> 8) << 4) | (digital ? 1 : 0);
    const b1 = idx & 0xff;
    if (p.get(off) !== b0 || p.get(off + 1) !== b1) { p.set(off, b0); p.set(off + 1, b1); }
  }

  // ============================================================== talk groups
  private tgFb = (n: number) => (n === 1 ? 1 : 25 + (n - 2) * 24);
  private tgMax(): number { let n = 1; for (;;) { if (this.tgFb(n + 1) + 24 > 0xffe) return n; n++; } }

  decodeTalkGroups(): Doc[] {
    if (!this.img.has(TG_BLOCK)) return [];
    const p = this.img.page(TG_BLOCK);
    const out: Doc[] = [];
    for (let n = 1; n <= this.tgMax(); n++) {
      const fb = this.tgFb(n);
      if (p.get(fb + 1) === 0x00 || p.get(fb + 1) === 0xff) continue;
      const ct = p.get(fb + 0x15);
      out.push({ index: n, name: decodeStr(p.bytes(fb + 1, 16)), id: le24(p, fb + 0x12), type: CALLTYPE.get(ct) ?? ct });
    }
    return out;
  }

  applyTalkGroups(tgs: unknown[]) {
    if (tgs.length === 0 && !this.img.has(TG_BLOCK)) return;
    const p = this.img.page(TG_BLOCK, true);
    const cur = new Map(this.decodeTalkGroups().map((t) => [t.index as number, t]));
    const want = new Map<number, Doc>();
    let nxt = Math.max(0, ...cur.keys()) + 1;
    for (const x of tgs) {
      const t = obj(x);
      let idx = asInt(t.index);
      if (idx === null) { idx = nxt; nxt++; }
      if (idx < 1 || idx > this.tgMax()) throw new PlanError(`talk group index ${idx} out of range (1..${this.tgMax()}; only block 0x44 is supported)`);
      if (want.has(idx)) throw new PlanError(`duplicate talk group index ${idx}`);
      const bad = Object.keys(t).filter((k) => !["index", "name", "id", "type"].includes(k));
      if (bad.length) throw new PlanError(`talk group ${idx}: unknown field(s) ${JSON.stringify(bad.sort())}`);
      want.set(idx, t);
    }
    for (const idx of [...new Set([...cur.keys(), ...want.keys()])].sort((a, b) => a - b)) {
      const fb = this.tgFb(idx);
      if (!want.has(idx)) { p.fill(fb, 24, 0); continue; }                    // delete
      const t = want.get(idx)!;
      let c: Doc;
      if (!cur.has(idx)) { p.fill(fb, 24, 0); c = { name: null, id: null, type: null }; } else c = cur.get(idx)!;
      if (t.name !== c.name) {
        const nm = t.name;
        if (typeof nm !== "string" || nm === "") throw new PlanError(`talk group ${idx} needs a name`);
        checkAscii(nm, 16, `talk group ${idx} name`);
        p.put(fb + 1, encodeStr(nm, 16, 0x00, false));
      }
      if (!same(t.id, c.id)) {
        const v = asInt(t.id);
        if (v === null || v < 0 || v > 0xffffff) throw new PlanError(`talk group ${idx}: id must be 0..16777215`);
        p.put(fb + 0x12, le(v, 3));
      }
      if (t.type !== c.type) {
        const v = has(t, "type") ? t.type : "group";
        let raw: number | undefined = typeof v === "string" ? CALLTYPE_REV.get(v) : undefined;
        if (raw === undefined) { const i = asInt(v); if (i !== null && CALLTYPE.has(i)) raw = i; }
        if (raw === undefined) throw new PlanError(`talk group ${idx}: type must be one of ${JSON.stringify([...CALLTYPE.values()])}`);
        p.set(fb + 0x15, raw);
      }
    }
  }

  // =============================================================== radio ids
  // ================================================================ quick text messages
  private qtSlot(n: number) { return n * 0x81 - 0x71; }   // offset of the status byte of 1-based slot n; 128 text bytes follow

  /** The canned messages in slot order: [{index: 1, text: "..."}]. */
  decodeQuickMessages(): Doc[] {
    if (!this.img.has(QT_BLOCK)) return [];
    const p = this.img.page(QT_BLOCK);
    const n = p.get(0) !== 0xff ? p.get(0) : 0;
    const out: Doc[] = [];
    for (let i = 1; i <= Math.min(n, QT_MAX); i++) {
      const text = decodeStr(p.bytes(this.qtSlot(i) + 1, 0x80));
      if (text) out.push({ index: i, text });
    }
    return out;
  }

  /** Replace the message list. Slots must be 1..N with no gaps; only changed slots are rewritten. */
  applyQuickMessages(msgs: unknown[]) {
    const want = new Map<number, string>();
    for (const x of msgs) {
      const m = obj(x);
      if (Object.keys(m).some((k) => k !== "index" && k !== "text")) throw new PlanError("quick message: unknown field(s)");
      const idx = asInt(m.index);
      if (idx === null || idx < 1 || idx > QT_MAX) throw new PlanError(`quick message slot must be 1..${QT_MAX}`);
      if (want.has(idx)) throw new PlanError(`duplicate quick message slot ${idx}`);
      const text = m.text;
      if (typeof text !== "string" || text.trim() === "") throw new PlanError(`quick message ${idx}: text must not be empty`);
      checkAscii(text, QT_MAXLEN, `quick message ${idx}`);
      if (text !== text.trim()) throw new PlanError(`quick message ${idx}: leading or trailing spaces are not kept by the radio`);
      want.set(idx, text);
    }
    const n = want.size;
    for (let i = 1; i <= n; i++) if (!want.has(i)) throw new PlanError("quick messages must fill slots 1..N with no gaps");
    if (n === 0 && !this.img.has(QT_BLOCK)) return;
    const p = this.img.page(QT_BLOCK, true);
    const cur = new Map(this.decodeQuickMessages().map((m) => [m.index as number, m.text as string]));
    for (let i = 1; i <= QT_MAX; i++) {
      const o = this.qtSlot(i);
      const text = want.get(i);
      if (text !== undefined) {
        if (cur.get(i) !== text) {
          const raw = Uint8Array.from(text, (c) => c.charCodeAt(0));
          p.set(o, raw.length);                             // the status byte is the character count
          p.fill(o + 1, 0x80, 0);
          p.put(o + 1, raw);
        }
      } else if (!isBlank(p, o, 0x81)) {
        p.fill(o, 0x81, 0);                                 // a removed message, or one hidden past the count
      }
    }
    if (p.get(0) !== n) p.set(0, n);
  }

  decodeRadioIds(): Doc[] {
    if (!this.img.has(RID_BLOCK)) return [];
    const p = this.img.page(RID_BLOCK);
    const n = p.get(0) !== 0xff ? p.get(0) : 0;
    const out: Doc[] = [];
    for (let i = 0; i < Math.min(n, 250); i++) {
      const o = 0x10 + i * 16;
      if (isBlank(p, o, 16)) continue;
      out.push({ index: i + 1, id: le24(p, o), name: decodeStr(p.bytes(o + 3, 12)) });
    }
    return out;
  }

  applyRadioIds(rids: unknown[]) {
    if (rids.length === 0 && !this.img.has(RID_BLOCK)) return;
    const p = this.img.page(RID_BLOCK, true);
    const cur = new Map(this.decodeRadioIds().map((r) => [r.index as number, r]));
    const want = new Map<number, Doc>();
    for (const x of rids) {
      const r = obj(x);
      const given = asInt(r.index);
      const idx = given !== null && given !== 0 ? given : Math.max(0, ...want.keys(), ...(want.size ? [] : cur.keys())) + 1;
      if (idx < 1 || idx > 250) throw new PlanError(`radio id index ${idx} out of range`);
      if (want.has(idx)) throw new PlanError(`duplicate radio id index ${idx}`);
      if (Object.keys(r).some((k) => !["index", "id", "name"].includes(k))) throw new PlanError(`radio id ${idx}: unknown field(s)`);
      want.set(idx, r);
    }
    for (const idx of [...new Set([...cur.keys(), ...want.keys()])].sort((a, b) => a - b)) {
      const o = 0x10 + (idx - 1) * 16;
      if (!want.has(idx)) { p.fill(o, 16, 0); continue; }
      const r = want.get(idx)!;
      const c: Doc = cur.get(idx) ?? { id: null, name: null };
      if (!cur.has(idx)) p.fill(o, 16, 0);
      if (!same(r.id, c.id)) {
        const v = asInt(r.id);
        if (v === null || v < 0 || v > 0xffffff) throw new PlanError(`radio id ${idx}: id must be 0..16777215`);
        p.put(o, le(v, 3));
      }
      if (r.name !== c.name) {
        const nm = typeof r.name === "string" ? r.name : "";
        checkAscii(nm, 11, `radio id ${idx} name`);
        p.put(o + 3, encodeStr(nm, 12, 0x00));
      }
    }
    const top = Math.max(0, ...want.keys());
    if (p.get(0) !== top && (top !== 0 || (p.get(0) !== 0 && p.get(0) !== 0xff))) p.set(0, top);
  }

  // ================================================================ DTMF
  private dtText(raw: Uint8Array): string {
    let out = "";
    for (const b of raw) { if (b > 0x0f) break; out += DT_CHARS[b]; }
    return out;
  }

  /** DTMF settings and the sixteen encode entries; empty when the image has no block 0x06. Values the radio holds that
   *  the vendor software cannot produce decode as "raw:N" so that nothing is lost or silently normalised. */
  decodeDtmf(): Doc {
    if (!this.img.has(DT_BLOCK)) return {};
    const p = this.img.page(DT_BLOCK);
    const out: Doc = { side_tone: (p.get(DT_SIDE_TONE) & 1) !== 0 };
    for (const [key, off, base, step, lo, hi] of DT_NUM) { const b = p.get(off); out[key] = b >= lo && b <= hi ? base + step * b : `raw:${b}`; }
    out.self_id = this.dtText(p.bytes(DT_SELF_ID, 3));
    for (const [key, off] of DT_TEXT) out[key] = this.dtText(p.bytes(off, DT_ENTRY));
    out.group_code = DT_GROUP_NAMES.get(p.get(DT_GROUP)) ?? `raw:${p.get(DT_GROUP)}`;
    out.interval_sign = DT_SIGN_NAMES.get(p.get(DT_SIGN)) ?? `raw:${p.get(DT_SIGN)}`;
    out.auto_answer = DT_ANSWER_NAMES.get(p.get(DT_ANSWER)) ?? `raw:${p.get(DT_ANSWER)}`;
    const pause = p.get(DT_PAUSE);
    out.ptt_id_pause = pause === 0 || (pause >= 5 && pause <= 75) ? pause : `raw:${pause}`;
    out.encode = Array.from({ length: DT_ENTRIES }, (_, i) => this.dtText(p.bytes(i * DT_ENTRY, DT_ENTRY)));
    return out;
  }

  private dtCode(v: unknown, maxLen: number, what: string): Uint8Array {
    if (typeof v !== "string" || v.length > maxLen || Array.from(v).some((c) => !DT_CHARS.includes(c)))
      throw new PlanError(`dtmf: ${what} must be up to ${maxLen} characters from 0-9, A-D, * and #`);
    const b = new Uint8Array(maxLen).fill(0xff);
    for (let i = 0; i < v.length; i++) b[i] = DT_CHARS.indexOf(v[i]);
    return b;
  }

  /** Make the DTMF settings equal `dtmf`; only changed fields are written, a refused edit changes nothing. */
  applyDtmf(dtmf: Doc) {
    const extra = Object.keys(dtmf).filter((k) => !DT_KEYS.includes(k));
    if (extra.length) throw new PlanError(`dtmf: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(dtmf).length === 0) return;
    if (!this.img.has(DT_BLOCK)) throw new PlanError("this image has no DTMF block (0x06)");
    const cur = this.decodeDtmf();
    const src = this.img.page(DT_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    const text = new Map(DT_TEXT);
    for (const [key, v] of Object.entries(dtmf)) {
      if (key !== "encode" && same(v, cur[key])) continue;                 // unchanged values are never re-validated or rewritten
      const num = DT_NUM.find((n) => n[0] === key);
      if (key === "side_tone") {
        if (typeof v !== "boolean") throw new PlanError("dtmf: side_tone must be true or false");
        p.set(DT_SIDE_TONE, (p.get(DT_SIDE_TONE) & 0xfe) | (v ? 1 : 0));
      } else if (num) {
        const [, off, base, step, lo, hi] = num;
        if (!isInt(v) || (v - base) % step !== 0 || (v - base) / step < lo || (v - base) / step > hi)
          throw new PlanError(`dtmf: ${key} must be ${base + step * lo} to ${base + step * hi} in steps of ${step}`);
        p.set(off, (v - base) / step);
      } else if (key === "self_id") {
        if (typeof v !== "string" || v.length !== 3 || !/^[0-9]{3}$/.test(v)) throw new PlanError("dtmf: self_id must be exactly three digits");
        p.put(DT_SELF_ID, Uint8Array.from(v, (c) => Number(c)));
      } else if (text.has(key)) {
        p.put(text.get(key)!, this.dtCode(v, DT_ENTRY, key));
      } else if (key === "group_code") {
        const b = keyOf(DT_GROUP_NAMES, v); if (b === undefined) throw new PlanError("dtmf: group_code must be off, A, B, C, D, * or #");
        p.set(DT_GROUP, b);
      } else if (key === "interval_sign") {
        const b = keyOf(DT_SIGN_NAMES, v); if (b === undefined) throw new PlanError("dtmf: interval_sign must be A, B, C, D, * or #");
        p.set(DT_SIGN, b);
      } else if (key === "auto_answer") {
        const b = keyOf(DT_ANSWER_NAMES, v); if (b === undefined) throw new PlanError("dtmf: auto_answer must be off, alert_tone or alert_tone_and_ack");
        p.set(DT_ANSWER, b);
      } else if (key === "ptt_id_pause") {
        if (!isInt(v) || !(v === 0 || (v >= 5 && v <= 75))) throw new PlanError("dtmf: ptt_id_pause must be 0 (off) or 5 to 75 seconds");
        p.set(DT_PAUSE, v);
      } else if (key === "encode") {
        if (!Array.isArray(v) || v.length !== DT_ENTRIES) throw new PlanError(`dtmf: encode needs exactly ${DT_ENTRIES} entries`);
        const curList = cur.encode as string[];
        v.forEach((e, i) => { if (same(e, curList[i])) return; p.put(i * DT_ENTRY, this.dtCode(e, DT_ENTRY, `encode entry ${i + 1}`)); });
      }
    }
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ Two Tone
  private ttName(p: Page, o: number): string {
    let out = "";
    for (let i = 0; i < 16; i++) {
      const u = p.get(o + 2 * i) | (p.get(o + 2 * i + 1) << 8);
      if (u === 0) break;
      out += u >= 0x20 && u <= 0x7e ? String.fromCharCode(u) : "?";
    }
    return out;
  }

  private ttFreq(p: Page, o: number): number | string {
    const w = p.get(o) | (p.get(o + 1) << 8);
    return w >= TT_FREQ_LO && w <= TT_FREQ_HI ? w / 10 : `raw:${w}`;
  }

  /** Two Tone timing, tone frequencies, decode table and encode entries; empty when the image has no block 0x03. Values the
   *  vendor software cannot produce decode as "raw:N" so that nothing is lost or silently normalised. */
  decodeTwoTone(): Doc {
    if (!this.img.has(TT_BLOCK)) return {};
    const p = this.img.page(TT_BLOCK);
    const out: Doc = {};
    for (const [key, off, lo, hi] of TT_TIME) { const b = p.get(off); out[key] = b >= lo && b <= hi ? b * 100 : `raw:${b}`; }
    for (const [key, off] of TT_FREQ) out[key] = this.ttFreq(p, off);
    out.idle_ack = (p.get(TT_FLAGS) & 1) !== 0;
    out.side_tone = (p.get(TT_FLAGS) & 2) !== 0;
    out.auto_reset = p.get(TT_RESET) >= 1 ? p.get(TT_RESET) : `raw:${p.get(TT_RESET)}`;
    out.decode = [0, 1, 2, 3].map((i) => {
      const o = TT_DEC + i * 4;
      return { format: TT_FORMATS.get(p.get(o)) ?? `raw:${p.get(o)}`, call_type: TT_CALLS.get(p.get(o + 1)) ?? `raw:${p.get(o + 1)}`,
               reply: TT_REPLIES.get(p.get(o + 2)) ?? `raw:${p.get(o + 2)}` };
    });
    const n = p.get(TT_COUNT) !== 0xff ? p.get(TT_COUNT) : 0;
    out.encode = Array.from({ length: Math.min(n, TT_ENC_MAX) }, (_, i) => {
      const o = TT_ENC + i * TT_ENC_SIZE;
      return { name: this.ttName(p, o), type: TT_TYPES.get(p.get(o + 32)) ?? `raw:${p.get(o + 32)}`, first: this.ttFreq(p, o + 34), second: this.ttFreq(p, o + 36) };
    });
    return out;
  }

  private ttFreqWord(v: unknown, what: string): number {
    if (typeof v !== "number") throw new PlanError(`two_tone: ${what} must be a number of hertz`);
    const d = v * 10, t = Math.round(d);
    if (Math.abs(d - t) > 1e-6 || t < TT_FREQ_LO || t > TT_FREQ_HI) throw new PlanError(`two_tone: ${what} must be 288.5 to 3106.8 Hz in steps of 0.1`);
    return t;
  }

  private ttPick(names: Map<number, string>, v: unknown, what: string, extra = ""): number {
    const skip = names === TT_REPLIES ? 0xff : names === TT_TYPES ? 0xfe : -1;
    for (const [b, n] of names) if (b !== skip && n === v) return b;
    throw new PlanError(`two_tone: ${what} must be one of ${[...names].filter(([b]) => b !== skip).map(([, n]) => n).join(", ")}${extra}`);
  }

  /** Make the Two Tone settings equal `tt`; only changed fields are written, a refused edit changes nothing. */
  applyTwoTone(tt: Doc) {
    const extra = Object.keys(tt).filter((k) => !TT_KEYS.includes(k));
    if (extra.length) throw new PlanError(`two_tone: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(tt).length === 0) return;
    if (!this.img.has(TT_BLOCK)) throw new PlanError("this image has no Two Tone block (0x03)");
    const cur = this.decodeTwoTone();
    const src = this.img.page(TT_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    const times = new Map(TT_TIME.map((t) => [t[0], t] as const));
    const freqs = new Map(TT_FREQ);
    const keys = (o: Doc, want: string[]) => Object.keys(o).length === want.length && want.every((k) => has(o, k));
    for (const [key, v] of Object.entries(tt)) {
      if (key !== "decode" && key !== "encode" && same(v, cur[key])) continue;      // unchanged values are never re-validated or rewritten
      if (times.has(key)) {
        const [, off, lo, hi] = times.get(key)!;
        if (!isInt(v) || v % 100 !== 0 || v / 100 < lo || v / 100 > hi) throw new PlanError(`two_tone: ${key} must be ${lo * 100} to ${hi * 100} ms in steps of 100`);
        p.set(off, v / 100);
      } else if (freqs.has(key)) {
        const w = this.ttFreqWord(v, key), o = freqs.get(key)!;
        p.set(o, w & 0xff); p.set(o + 1, w >> 8);
      } else if (key === "idle_ack" || key === "side_tone") {
        if (typeof v !== "boolean") throw new PlanError(`two_tone: ${key} must be true or false`);
        const bit = key === "idle_ack" ? 1 : 2;
        p.set(TT_FLAGS, (p.get(TT_FLAGS) & ~bit & 0xff) | (v ? bit : 0));
      } else if (key === "auto_reset") {
        if (!isInt(v) || v < 1 || v > 255) throw new PlanError("two_tone: auto_reset must be 1 to 255 seconds");
        p.set(TT_RESET, v);
      } else if (key === "decode") {
        if (!Array.isArray(v) || v.length !== 4) throw new PlanError("two_tone: decode needs exactly 4 rows");
        v.forEach((r, i) => {
          if (r === null || typeof r !== "object" || Array.isArray(r) || !keys(r, ["format", "call_type", "reply"])) throw new PlanError(`two_tone: decode row ${i + 1} needs format, call_type and reply`);
          const o = TT_DEC + i * 4, c = (cur.decode as Doc[])[i];
          if (r.format !== c.format) p.set(o, this.ttPick(TT_FORMATS, r.format, `decode row ${i + 1} format`, " (Long A to C are not supported)"));
          if (r.call_type !== c.call_type) p.set(o + 1, this.ttPick(TT_CALLS, r.call_type, `decode row ${i + 1} call_type`));
          if (r.reply !== c.reply) p.set(o + 2, this.ttPick(TT_REPLIES, r.reply, `decode row ${i + 1} reply`));
        });
      } else if (key === "encode") {
        if (!Array.isArray(v) || v.length < 1 || v.length > TT_ENC_MAX) throw new PlanError(`two_tone: encode needs 1 to ${TT_ENC_MAX} entries`);
        const old = cur.encode as Doc[];
        v.forEach((e, i) => {
          if (e === null || typeof e !== "object" || Array.isArray(e) || !keys(e, ["name", "type", "first", "second"])) throw new PlanError(`two_tone: encode entry ${i + 1} needs name, type, first and second`);
          const o = TT_ENC + i * TT_ENC_SIZE, was = i < old.length ? old[i] : null;
          if (was && same(e, was)) return;
          if (!was || e.name !== was.name) {
            const n = e.name;
            if (typeof n !== "string" || n.length < 1 || n.length > 16 || Array.from(n).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
              throw new PlanError(`two_tone: encode entry ${i + 1} name must be 1 to 16 printable ASCII characters`);
            const nb = new Uint8Array(32);
            for (let j = 0; j < n.length; j++) nb[2 * j] = n.charCodeAt(j);
            p.put(o, nb);
          }
          if (!was || e.type !== was.type) p.set(o + 32, this.ttPick(TT_TYPES, e.type, `encode entry ${i + 1} type`));
          if (!was || !same(e.first, was.first)) { const w = this.ttFreqWord(e.first, `encode entry ${i + 1} first`); p.set(o + 34, w & 0xff); p.set(o + 35, w >> 8); }
          if (!was || !same(e.second, was.second)) { const w = this.ttFreqWord(e.second, `encode entry ${i + 1} second`); p.set(o + 36, w & 0xff); p.set(o + 37, w >> 8); }
        });
        if (v.length < old.length) {                                    // blank the vacated slots like a never-used one
          const pad = old.length < TT_ENC_MAX ? p.bytes(TT_ENC + (TT_ENC_MAX - 1) * TT_ENC_SIZE, TT_ENC_SIZE) : new Uint8Array(TT_ENC_SIZE);
          for (let i = v.length; i < old.length; i++) p.put(TT_ENC + i * TT_ENC_SIZE, pad);
        }
        if (v.length !== old.length) p.set(TT_COUNT, v.length);
      }
    }
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ Five Tone
  private ftHex(p: Page, o: number, n: number): string { return Array.from(p.bytes(o, n), (b) => b.toString(16).padStart(2, "0")).join(""); }

  /** The symbols of a digit field (0xFF after the last one). Anything else decodes as raw:<hex> so nothing is lost. */
  private ftDigits(p: Page, o: number, n: number): string {
    let out = "", ended = false;
    for (let i = 0; i < n; i++) {
      const c = p.get(o + i);
      if (c === 0xff) ended = true;
      else if (c <= 0x0f && !ended) out += FT_SYMBOLS[c];
      else return "raw:" + this.ftHex(p, o, n);
    }
    return out;
  }

  private ftText(p: Page, o: number): string {
    let n = 16;
    for (let i = 0; i < 16; i++) if (p.get(o + i) === 0 || p.get(o + i) === 0xff) { n = i; break; }
    for (let i = 0; i < n; i++) if (p.get(o + i) < 0x20 || p.get(o + i) > 0x7e) return "raw:" + this.ftHex(p, o, 16);
    for (let i = n; i < 16; i++) if (p.get(o + i) !== 0 && p.get(o + i) !== 0xff) return "raw:" + this.ftHex(p, o, 16);
    let out = "";
    for (let i = 0; i < n; i++) out += String.fromCharCode(p.get(o + i));
    return out;
  }

  private ftNum(f: FtNum, b: number): number | string { const v = f.dec(b); return v === null ? `raw:${b}` : v; }

  /** Five Tone settings, message codes, PTT ID start and end and special calls; empty when the image has no block 0x03.
   *  Values the vendor software cannot produce decode as "raw:..." and are kept unless changed. */
  decodeFiveTone(): Doc {
    if (!this.img.has(TT_BLOCK)) return {};
    const p = this.img.page(TT_BLOCK);
    const pick = (names: Map<number, string>, b: number) => names.get(b) ?? `raw:${b}`;
    const out: Doc = { self_id: this.ftDigits(p, FT_SELF, FT_SELF_MAX), decode_standard: pick(FT_STANDARDS, p.get(FT_STD)), decode_response: pick(FT_RESPONSES, p.get(FT_RESP)) };
    for (const f of FT_NUMS) out[f.key] = this.ftNum(f, p.get(f.off));
    out.messages = Array.from({ length: FT_MSG_N }, (_, i) => {
      const o = FT_MSG + i * FT_MSG_SIZE;
      return { function: pick(FT_FUNCS, p.get(o)), response: pick(FT_RESPONSES, p.get(o + 1)), code: this.ftDigits(p, o + FT_MSG_CODE, FT_MSG_CODE_MAX) };
    });
    for (const [key, o] of FT_PTT) out[key] = { id: this.ftDigits(p, o, FT_PTT_MAX), standard: pick(FT_STANDARDS, p.get(o + 0x10)), tone_long: this.ftNum(FT_TONE, p.get(o + 0x11)) };
    out.special_calls = Array.from({ length: FT_SC_N }, (_, i) => {
      const o = FT_SC + i * FT_SC_SIZE;
      return { call_type: pick(FT_CALLS, p.get(o)), other_side_code: this.ftDigits(p, o + 1, FT_SC_OTHER_MAX), delimiter: pick(FT_DELIMS, p.get(o + 6)),
               standard: pick(FT_STANDARDS, p.get(o + 7)), tone_long: this.ftNum(FT_TONE, p.get(o + 8)), data_code: this.ftDigits(p, o + FT_SC_DATA, FT_SC_DATA_MAX),
               name: this.ftText(p, o + FT_SC_NAME) };
    });
    return out;
  }

  private ftPick(names: Map<number, string>, v: unknown, what: string): number {
    const b = keyOf(names, v);
    if (b === undefined) throw new PlanError(`five_tone: ${what} must be one of ${[...names.values()].join(", ")}`);
    return b;
  }

  private ftNumber(f: FtNum, v: unknown, what: string): number {
    const b = isInt(v) ? f.enc(v) : null;
    if (b === null) throw new PlanError(`five_tone: ${what} must be ${f.what}`);
    return b;
  }

  private ftPutDigits(p: Page, o: number, width: number, v: unknown, what: string, lo = 0) {
    if (typeof v !== "string" || v.length < lo || v.length > width || Array.from(v).some((c) => !FT_SYMBOLS.includes(c) || c.length !== 1))
      throw new PlanError(`five_tone: ${what} must be ${lo} to ${width} symbols from 0-9 and A-F`);
    for (let i = 0; i < width; i++) p.set(o + i, i < v.length ? FT_SYMBOLS.indexOf(v[i]) : 0xff);
  }

  /** Make the Five Tone settings equal `ft`; only changed fields are written, a refused edit changes nothing. */
  applyFiveTone(ft: Doc) {
    const extra = Object.keys(ft).filter((k) => !FT_KEYS.includes(k));
    if (extra.length) throw new PlanError(`five_tone: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(ft).length === 0) return;
    if (!this.img.has(TT_BLOCK)) throw new PlanError("this image has no Five Tone block (0x03)");
    const cur = this.decodeFiveTone();
    const src = this.img.page(TT_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    type Put = (off: number, v: unknown, what: string) => void;
    const pick = (names: Map<number, string>): Put => (off, v, w) => p.set(off, this.ftPick(names, v, w));
    const tone: Put = (off, v, w) => p.set(off, this.ftNumber(FT_TONE, v, w));
    const digits = (width: number, lo: number): Put => (off, v, w) => this.ftPutDigits(p, off, width, v, w, lo);
    const name: Put = (off, v, w) => {
      if (typeof v !== "string" || v.length > 16 || Array.from(v).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
        throw new PlanError(`five_tone: ${w} must be up to 16 printable ASCII characters`);
      for (let i = 0; i < 16; i++) p.set(off + i, i < v.length ? v.charCodeAt(i) : 0);
    };
    const keys = (o: Doc, want: string[]) => Object.keys(o).length === want.length && want.every((k) => has(o, k));
    const isObj = (e: unknown): e is Doc => e !== null && typeof e === "object" && !Array.isArray(e);
    const fields = (o: number, nw: Doc, old: Doc, spec: [string, number, Put][], what: string) => {
      for (const [k, off, put] of spec) if (!same(nw[k], old[k])) put(o + off, nw[k], `${what} ${k}`);
    };
    for (const [key, v] of Object.entries(ft)) {
      if (key !== "messages" && key !== "bot" && key !== "eot" && key !== "special_calls" && same(v, cur[key])) continue;   // unchanged values are never re-validated or rewritten
      const num = FT_NUMS.find((f) => f.key === key);
      if (key === "self_id") this.ftPutDigits(p, FT_SELF, FT_SELF_MAX, v, "self_id", 1);
      else if (key === "decode_standard") p.set(FT_STD, this.ftPick(FT_STANDARDS, v, key));
      else if (key === "decode_response") p.set(FT_RESP, this.ftPick(FT_RESPONSES, v, key));
      else if (num) p.set(num.off, this.ftNumber(num, v, key));
      else if (key === "messages") {
        if (!Array.isArray(v) || v.length !== FT_MSG_N) throw new PlanError(`five_tone: messages needs exactly ${FT_MSG_N} entries`);
        const spec: [string, number, Put][] = [["function", 0, pick(FT_FUNCS)], ["response", 1, pick(FT_RESPONSES)], ["code", FT_MSG_CODE, digits(FT_MSG_CODE_MAX, 1)]];
        v.forEach((e, i) => {
          if (!isObj(e) || !keys(e, ["function", "response", "code"])) throw new PlanError(`five_tone: message ${i + 1} needs function, response and code`);
          fields(FT_MSG + i * FT_MSG_SIZE, e, (cur.messages as Doc[])[i], spec, `message ${i + 1}`);
        });
      } else if (key === "bot" || key === "eot") {
        if (!isObj(v) || !keys(v, ["id", "standard", "tone_long"])) throw new PlanError(`five_tone: ${key} needs id, standard and tone_long`);
        fields(FT_PTT.find((x) => x[0] === key)![1], v, cur[key], [["id", 0, digits(FT_PTT_MAX, 0)], ["standard", 0x10, pick(FT_STANDARDS)], ["tone_long", 0x11, tone]], key);
      } else if (key === "special_calls") {
        if (!Array.isArray(v) || v.length !== FT_SC_N) throw new PlanError(`five_tone: special_calls needs exactly ${FT_SC_N} entries`);
        const spec: [string, number, Put][] = [["call_type", 0, pick(FT_CALLS)], ["other_side_code", 1, digits(FT_SC_OTHER_MAX, 0)], ["delimiter", 6, pick(FT_DELIMS)],
          ["standard", 7, pick(FT_STANDARDS)], ["tone_long", 8, tone], ["data_code", FT_SC_DATA, digits(FT_SC_DATA_MAX, 0)], ["name", FT_SC_NAME, name]];
        v.forEach((e, i) => {
          if (!isObj(e) || !keys(e, ["call_type", "other_side_code", "delimiter", "standard", "tone_long", "data_code", "name"]))
            throw new PlanError(`five_tone: special call ${i + 1} needs call_type, other_side_code, delimiter, standard, tone_long, data_code and name`);
          fields(FT_SC + i * FT_SC_SIZE, e, (cur.special_calls as Doc[])[i], spec, `special call ${i + 1}`);
        });
      }
    }
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ MDC1200
  private mdName(p: Page, o: number, len = 16): string {
    let out = "";
    for (let i = 0; i < len; i++) {
      const c = p.get(o + i);
      if (c === 0x00 || c === 0xff) break;
      out += c >= 0x20 && c <= 0x7e ? String.fromCharCode(c) : "?";
    }
    return out;
  }

  /** MDC1200 settings and contact table; empty when the image has no block 0x06. Values the vendor software cannot produce
   *  decode as "raw:N" so that nothing is lost or silently normalised. */
  decodeMdc1200(): Doc {
    if (!this.img.has(MD_BLOCK)) return {};
    const p = this.img.page(MD_BLOCK);
    const out: Doc = {};
    const v = p.get(MD_PERSONAL) | (p.get(MD_PERSONAL + 1) << 8);
    out.personal_id = v >= 1 && v <= MD_PERSONAL_MAX ? v.toString(16).toUpperCase().padStart(4, "0") : `raw:${v}`;
    const g = p.get(MD_GROUP) | ((p.get(MD_GROUP + 1) & 0x0f) << 8);
    out.group_id = g <= MD_GROUP_MAX ? g.toString(16).toUpperCase().padStart(3, "0") : `raw:${g}`;
    out.ptt_beep_tone = (p.get(MD_FLAGS) & 1) !== 0;
    out.ptt_id_decode = (p.get(MD_FLAGS) & 2) !== 0;
    let b = p.get(MD_PRE);
    out.pre_carrier = b >= 15 && b <= 109 ? (b - 9) * 50 : `raw:${b}`;
    b = p.get(MD_SYNC);
    out.bit_sync_length = b <= 96 ? b : `raw:${b}`;
    b = p.get(MD_RESET);
    out.auto_reset = b >= 1 ? b : `raw:${b}`;
    b = p.get(MD_PAUSE);
    out.ptt_id_pause = b === 0 || (b >= 5 && b <= 75) ? b : `raw:${b}`;
    const n = p.get(MD_COUNT) !== 0xff ? p.get(MD_COUNT) : 0;
    out.contacts = Array.from({ length: Math.min(n, MD_CMAX) }, (_, i) => {
      const o = MD_CONTACTS + i * MD_CSIZE;
      return { name: this.mdName(p, o), type: MD_TYPES.get(p.get(o + 19)) ?? `raw:${p.get(o + 19)}`,
               id: (p.get(o + 16) | (p.get(o + 17) << 8)).toString(16).toUpperCase().padStart(4, "0") };
    });
    return out;
  }

  private mdHex(v: unknown, digits: number, hi: number, what: string, lo = 0): number {
    if (typeof v !== "string" || v.length !== digits || !/^[0-9a-fA-F]+$/.test(v)) throw new PlanError(`mdc1200: ${what} must be ${digits} hexadecimal digits`);
    const n = parseInt(v, 16), f = (x: number) => x.toString(16).toUpperCase().padStart(digits, "0");
    if (n < lo || n > hi) throw new PlanError(`mdc1200: ${what} must be ${f(lo)} to ${f(hi)}`);
    return n;
  }

  /** Make the MDC1200 settings equal `md`; only changed fields are written, a refused edit changes nothing. */
  applyMdc1200(md: Doc) {
    const extra = Object.keys(md).filter((k) => !MD_KEYS.includes(k));
    if (extra.length) throw new PlanError(`mdc1200: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(md).length === 0) return;
    if (!this.img.has(MD_BLOCK)) throw new PlanError("this image has no MDC1200 block (0x06)");
    const cur = this.decodeMdc1200();
    const src = this.img.page(MD_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    const num = (v: unknown, what: string, text: string, ok: (n: number) => boolean): number => {
      if (!isInt(v) || !ok(v as number)) throw new PlanError(`mdc1200: ${what} must be ${text}`);
      return v as number;
    };
    const keys = (o: Doc, want: string[]) => Object.keys(o).length === want.length && want.every((k) => has(o, k));
    for (const [key, v] of Object.entries(md)) {
      if (key !== "contacts" && same(v, cur[key])) continue;                       // unchanged values are never re-validated or rewritten
      if (key === "personal_id") {
        const n = this.mdHex(v, 4, MD_PERSONAL_MAX, "personal_id", 1);
        p.set(MD_PERSONAL, n & 0xff); p.set(MD_PERSONAL + 1, n >> 8);
      } else if (key === "group_id") {
        const g = this.mdHex(v, 3, MD_GROUP_MAX, "group_id");
        p.set(MD_GROUP, g & 0xff); p.set(MD_GROUP + 1, (p.get(MD_GROUP + 1) & 0xf0) | (g >> 8));
      } else if (key === "ptt_beep_tone" || key === "ptt_id_decode") {
        if (typeof v !== "boolean") throw new PlanError(`mdc1200: ${key} must be true or false`);
        const bit = key === "ptt_beep_tone" ? 1 : 2;
        p.set(MD_FLAGS, (p.get(MD_FLAGS) & ~bit & 0xff) | (v ? bit : 0));
      } else if (key === "pre_carrier") {
        p.set(MD_PRE, num(v, key, "300 to 5000 ms in steps of 50", (n) => n % 50 === 0 && n >= 300 && n <= 5000) / 50 + 9);
      } else if (key === "bit_sync_length") {
        p.set(MD_SYNC, num(v, key, "0 to 96", (n) => n >= 0 && n <= 96));
      } else if (key === "auto_reset") {
        p.set(MD_RESET, num(v, key, "1 to 255 seconds", (n) => n >= 1 && n <= 255));
      } else if (key === "ptt_id_pause") {
        p.set(MD_PAUSE, num(v, key, "0 (off) or 5 to 75 seconds", (n) => n === 0 || (n >= 5 && n <= 75)));
      } else if (key === "contacts") {
        if (!Array.isArray(v) || v.length < 1 || v.length > MD_CMAX) throw new PlanError(`mdc1200: contacts needs 1 to ${MD_CMAX} entries`);
        const old = cur.contacts as Doc[];
        v.forEach((e, i) => {
          if (e === null || typeof e !== "object" || Array.isArray(e) || !keys(e, ["name", "type", "id"])) throw new PlanError(`mdc1200: contact ${i + 1} needs name, type and id`);
          const was = i < old.length ? old[i] : null;
          if (was && e.name === was.name && e.type === was.type && e.id === was.id) return;
          const o = MD_CONTACTS + i * MD_CSIZE;
          if (!was || e.name !== was.name) {
            const n = e.name;
            if (typeof n !== "string" || n.length < 1 || n.length > 16 || Array.from(n).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
              throw new PlanError(`mdc1200: contact ${i + 1} name must be 1 to 16 printable ASCII characters`);
            const nb = new Uint8Array(16);
            for (let j = 0; j < n.length; j++) nb[j] = n.charCodeAt(j);
            p.put(o, nb);
          }
          if (!was || e.type !== was.type || e.id !== was.id) {
            const t = typeof e.type === "string" ? Array.from(MD_TYPES).find(([, name]) => name === e.type)?.[0] : undefined;
            if (t === undefined) throw new PlanError(`mdc1200: contact ${i + 1} type must be one of private, group, all`);
            const cid = this.mdHex(e.id, 4, 0xffff, `contact ${i + 1} id`);
            if (t === 0 && (cid < 1 || cid > MD_PERSONAL_MAX)) throw new PlanError(`mdc1200: contact ${i + 1} is private, so its id must be 0001 to DEEE`);
            if (t === 1 && (cid < 0xe000 || cid > 0xefff)) throw new PlanError(`mdc1200: contact ${i + 1} is a group, so its id must be E000 to EFFF`);
            if (t === 2 && cid !== 0xefff) throw new PlanError(`mdc1200: contact ${i + 1} calls everyone, so its id must be EFFF`);
            p.set(o + 16, cid & 0xff); p.set(o + 17, cid >> 8); p.set(o + 19, t);
          }
        });
        if (v.length < old.length) {                                    // blank the vacated slots like a never-used one
          const pad = old.length < MD_CMAX ? p.bytes(MD_CONTACTS + (MD_CMAX - 1) * MD_CSIZE, MD_CSIZE) : new Uint8Array(MD_CSIZE);
          for (let i = v.length; i < old.length; i++) p.put(MD_CONTACTS + i * MD_CSIZE, pad);
        }
        if (v.length !== old.length) p.set(MD_COUNT, v.length);
      }
    }
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ Analog Contacts
  /** The analog quick-call list (block 0x06, count at 0x1FF, 32-byte entries from 0x200): name[16], then the ID as up to five
   *  decimal digit bytes, most significant first, 0xFF padded. A stored ID that is not that shape reads as raw:HEX. */
  decodeAnalogContacts(): Doc {
    if (!this.img.has(AC_BLOCK)) return {};
    const p = this.img.page(AC_BLOCK);
    const n = p.get(AC_COUNT) !== 0xff ? p.get(AC_COUNT) : 0;
    const contacts = Array.from({ length: Math.min(n, AC_MAX) }, (_, i) => {
      const o = AC_BASE + i * AC_SIZE;
      let k = 0;
      while (k < 5 && p.get(o + 16 + k) <= 9) k++;
      let value = 0;
      for (let j = 0; j < k; j++) value = value * 10 + p.get(o + 16 + j);
      let restFf = true;
      for (let j = k; j < 5; j++) if (p.get(o + 16 + j) !== 0xff) restFf = false;
      const ok = k > 0 && restFf && p.get(o + 16) !== 0 && value >= 1;
      return { name: this.mdName(p, o), id: ok ? value : `raw:${Array.from({ length: 5 }, (_, j) => p.get(o + 16 + j).toString(16).padStart(2, "0")).join("")}` };
    });
    return { contacts };
  }

  /** Make the analog contact list equal `ac`; only changed entries are written and a refused edit changes nothing. */
  applyAnalogContacts(ac: Doc) {
    const extra = Object.keys(ac).filter((k) => !AC_KEYS.includes(k));
    if (extra.length) throw new PlanError(`analog_contacts: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(ac).length === 0) return;
    if (!this.img.has(AC_BLOCK)) throw new PlanError("this image has no analog contact block (0x06)");
    const cur = this.decodeAnalogContacts().contacts as Doc[];
    const v = ac.contacts;
    if (Array.isArray(v) && v.some((e) => e !== null && typeof e === "object" && typeof (e as Doc).id === "boolean")) throw new PlanError(`analog_contacts: an id must be a whole number from 1 to ${AC_ID_MAX}`);
    if (same(v, cur)) return;
    if (!Array.isArray(v) || v.length < 1 || v.length > AC_MAX) throw new PlanError(`analog_contacts: contacts needs 1 to ${AC_MAX} entries`);
    const src = this.img.page(AC_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    const isObj = (e: unknown): e is Doc => e !== null && typeof e === "object" && !Array.isArray(e);
    v.forEach((e, i) => {
      if (!isObj(e) || Object.keys(e).length !== 2 || !has(e, "name") || !has(e, "id")) throw new PlanError(`analog_contacts: contact ${i + 1} needs name and id`);
      const was = i < cur.length ? cur[i] : null;
      if (was && same(e, was)) return;
      const o = AC_BASE + i * AC_SIZE;
      if (!was || e.name !== was.name) {
        const n = e.name;
        if (typeof n !== "string" || n.length < 1 || n.length > 16 || Array.from(n).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
          throw new PlanError(`analog_contacts: contact ${i + 1} name must be 1 to 16 printable ASCII characters`);
        if (v.some((f, j) => j !== i && isObj(f) && f.name === n)) throw new PlanError(`analog_contacts: contact ${i + 1} name '${n}' is already used`);
        const nb = new Uint8Array(16);
        for (let j = 0; j < n.length; j++) nb[j] = n.charCodeAt(j);
        p.put(o, nb);
      }
      if (!was || !same(e.id, was.id)) {
        const cid = e.id;
        if (!isInt(cid) || cid < 1 || cid > AC_ID_MAX) throw new PlanError(`analog_contacts: contact ${i + 1} id must be a whole number from 1 to ${AC_ID_MAX}`);
        if (v.some((f, j) => j !== i && isObj(f) && f.id === cid)) throw new PlanError(`analog_contacts: contact ${i + 1} id ${cid} is already used`);
        const digits = String(cid);
        p.put(o + 16, Uint8Array.from({ length: 5 }, (_, k) => (k < digits.length ? digits.charCodeAt(k) - 48 : 0xff)));
      }
    });
    if (v.length < cur.length) for (let i = v.length; i < cur.length; i++) p.put(AC_BASE + i * AC_SIZE, new Uint8Array(21).fill(0xff));
    if (v.length !== cur.length) p.set(AC_COUNT, v.length);
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ----- Digital emergency systems (block 0x10, 20-byte entries from 0x000, at most 8, no count byte: an entry is in use when its
  // 20 bytes are not all 0x00 or all 0xFF, and the list runs from the first slot to the last used one)
  private deBlank(p: Page, i: number): boolean {
    const o = DE_BASE + i * DE_SIZE;
    const b = Array.from({ length: DE_SIZE }, (_, k) => p.get(o + k));
    return b.every((x) => x === 0) || b.every((x) => x === 0xff);
  }

  decodeDigitalEmergency(): Doc {
    if (!this.img.has(DE_BLOCK)) return {};
    const p = this.img.page(DE_BLOCK);
    let last = -1;
    for (let i = 0; i < DE_MAX; i++) if (!this.deBlank(p, i)) last = i;
    const systems: Doc[] = [];
    for (let i = 0; i <= last; i++) {
      if (this.deBlank(p, i)) {
        systems.push({ name: "", alarm_type: "none", alarm_mode: "emergency_call", revert_channel: 0, retries: 5, hot_mic: 10, alarm_call_number: 1, rx_duration: 10, auto_emergency_call: false, slot: "unused" });
        continue;
      }
      const o = DE_BASE + i * DE_SIZE;
      const t = p.get(o + 0x0a), m = p.get(o + 0x0b);
      systems.push({
        name: this.mdName(p, o, DE_NAME),
        alarm_type: DE_ALARM_TYPES.get(t) ?? `raw:${t}`,
        alarm_mode: DE_ALARM_MODES.get(m) ?? `raw:${m}`,
        revert_channel: p.get(o + 0x0c) | (p.get(o + 0x0d) << 8),
        retries: p.get(o + 0x0e) >= 1 && p.get(o + 0x0e) <= 15 ? p.get(o + 0x0e) : `raw:${p.get(o + 0x0e)}`,
        hot_mic: p.get(o + 0x10) <= 11 ? (p.get(o + 0x10) + 1) * 10 : `raw:${p.get(o + 0x10)}`,
        alarm_call_number: p.get(o + 0x12) >= 1 ? p.get(o + 0x12) : `raw:${p.get(o + 0x12)}`,
        rx_duration: p.get(o + 0x13) <= 11 ? (p.get(o + 0x13) + 1) * 10 : `raw:${p.get(o + 0x13)}`,
        auto_emergency_call: (p.get(o + 0x11) & 1) === 1,
      });
    }
    return { systems };
  }

  /** Make the emergency system list equal `de`; only changed fields are written and a refused edit changes nothing. */
  applyDigitalEmergency(de: Doc) {
    const extra = Object.keys(de).filter((k) => !DE_KEYS.includes(k));
    if (extra.length) throw new PlanError(`digital_emergency: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(de).length === 0) return;
    if (!this.img.has(DE_BLOCK)) throw new PlanError("this image has no emergency block (0x10)");
    const cur = this.decodeDigitalEmergency().systems as Doc[];
    const v = de.systems;
    const isObj = (e: unknown): e is Doc => e !== null && typeof e === "object" && !Array.isArray(e);
    if (Array.isArray(v)) v.forEach((e, i) => {
      if (!isObj(e)) return;
      for (const f of ["revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration"])
        if (typeof e[f] === "boolean") throw new PlanError(`digital_emergency: system ${i + 1} ${f.replace(/_/g, " ")} must be a whole number`);
      if (has(e, "auto_emergency_call") && typeof e.auto_emergency_call !== "boolean") throw new PlanError(`digital_emergency: system ${i + 1} auto emergency call must be true or false`);
    });
    if (same(v, cur)) return;
    if (!Array.isArray(v) || v.length > DE_MAX) throw new PlanError(`digital_emergency: systems needs 0 to ${DE_MAX} entries`);
    const nch = this.channelCount();
    const src = this.img.page(DE_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    v.forEach((e, i) => {
      if (!isObj(e) || !DE_FIELDS.every((f) => has(e, f)) || !Object.keys(e).every((k) => DE_FIELDS.includes(k) || k === "slot"))
        throw new PlanError(`digital_emergency: system ${i + 1} needs ${DE_FIELDS.join(", ")}`);
      const was = i < cur.length ? cur[i] : null;
      const o = DE_BASE + i * DE_SIZE;
      const fresh = !was || was.slot === "unused";
      if (fresh) {                                 // a new entry starts as the vendor software creates one
        p.put(o, new Uint8Array(DE_SIZE));
        p.set(o + 0x0b, 3); p.set(o + 0x0e, 5); p.set(o + 0x0f, 5); p.set(o + 0x12, 1);
      }
      for (const f of DE_FIELDS) {
        if (!fresh && same(e[f], was![f])) continue;
        const x = e[f];
        const lab = `digital_emergency: system ${i + 1} ${f.replace(/_/g, " ")}`;
        const num = (lo: number, hi: number, text: string) => { if (!isInt(x) || x < lo || x > hi) throw new PlanError(`${lab} must be ${text}`); return x as number; };
        if (f === "name") {
          if (typeof x !== "string" || x.length < 1 || x.length > DE_NAME || Array.from(x).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
            throw new PlanError(`${lab} must be 1 to ${DE_NAME} printable ASCII characters`);
          if (v.some((g, j) => j !== i && isObj(g) && g.name === x)) throw new PlanError(`${lab} '${x}' is already used`);
          const nb = new Uint8Array(DE_NAME);
          for (let j = 0; j < x.length; j++) nb[j] = x.charCodeAt(j);
          p.put(o, nb);
        } else if (f === "alarm_type") {
          const k = Array.from(DE_ALARM_TYPES.entries()).find(([, n]) => n === x);
          if (!k) throw new PlanError(`${lab} must be one of ${Array.from(DE_ALARM_TYPES.values()).join(", ")}`);
          p.set(o + 0x0a, k[0]);
        } else if (f === "alarm_mode") {
          const k = Array.from(DE_ALARM_MODES.entries()).find(([, n]) => n === x);
          if (!k) throw new PlanError(`${lab} must be one of ${Array.from(DE_ALARM_MODES.values()).join(", ")}`);
          p.set(o + 0x0b, k[0]);
        } else if (f === "revert_channel") {
          const n = num(0, Math.max(nch, 0), `0 (none) or a channel number from 1 to ${nch}`);
          if (n !== 0 && !isDigitalMode(this.decodeChannels()[n - 1].mode)) throw new PlanError(`${lab} must be a digital channel`);
          p.set(o + 0x0c, n & 0xff); p.set(o + 0x0d, n >> 8);
        } else if (f === "retries") {
          p.set(o + 0x0e, num(1, 15, "a whole number from 1 to 15"));
        } else if (f === "hot_mic" || f === "rx_duration") {
          if (!isInt(x) || x % 10 !== 0 || x < 10 || x > 120) throw new PlanError(`${lab} must be 10 to 120 in steps of 10`);
          p.set(o + (f === "hot_mic" ? 0x10 : 0x13), x / 10 - 1);
        } else if (f === "alarm_call_number") {
          p.set(o + 0x12, num(1, 255, "a whole number from 1 to 255"));
        } else if (f === "auto_emergency_call") {
          if (typeof x !== "boolean") throw new PlanError(`${lab} must be true or false`);
          p.set(o + 0x11, (p.get(o + 0x11) & 0xfe) | (x ? 1 : 0));        // bits 7-1 carry data on real radios: left alone
        }
      }
    });
    if (v.length < cur.length) for (let i = v.length; i < cur.length; i++) p.put(DE_BASE + i * DE_SIZE, new Uint8Array(DE_SIZE).fill(0xff));
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ Encryption keys
  private ekUnused(p: Page, i: number): boolean { const b = p.get(EK_BASE + i * EK_SIZE); return b === 0x00 || b === 0xff; }

  private ekRegion(p: Page, o: number, tname: string): Uint8Array { return p.bytes(o + EK_KEY, EK_KEYLEN.get(tname) ?? (EK_SIZE - EK_KEY)); }

  private static ekHasKey(r: Uint8Array): boolean { return r.some((b) => b !== 0) && r.some((b) => b !== 0xff); }

  /** The key slots, without any key bytes: name, type, whether a key is set, and for AES keys a short fingerprint (a weak key gets none, because a
   *  fingerprint of a short key would let anyone guess it). Entries run from the first slot to the last used one. */
  decodeEncryptionKeys(): Doc {
    if (!this.img.has(EK_BLOCK)) return {};
    const p = this.img.page(EK_BLOCK);
    let last = -1;
    for (let i = 0; i < EK_MAX; i++) if (!this.ekUnused(p, i)) last = i;
    const keys: Doc[] = [];
    for (let i = 0; i <= last; i++) {
      if (this.ekUnused(p, i)) { keys.push({ name: "", type: "none", has_key: false, fingerprint: null, slot: "unused" }); continue; }
      const o = EK_BASE + i * EK_SIZE;
      const t = p.get(o + 0x0b);
      const tname = EK_TYPES.get(t) ?? `raw:${t}`;
      const region = this.ekRegion(p, o, tname);
      const has = Codeplug.ekHasKey(region);
      let fp: string | null = null;
      if (has && (tname === "aes128" || tname === "aes256")) {
        const pre = new TextEncoder().encode(`dm32:key:${tname}`);
        const data = new Uint8Array(pre.length + region.length); data.set(pre, 0); data.set(region, pre.length);
        fp = hex(sha256(data)).slice(0, 8);
      }
      keys.push({ name: this.mdName(p, o + 1, EK_NAME), type: tname, has_key: has, fingerprint: fp });
    }
    return { keys };
  }

  /** The stored key of slot `number` as hex digits (the only function that returns key bytes). */
  revealEncryptionKey(number: number): string {
    const p = this.img.page(EK_BLOCK);
    if (!(number >= 1 && number <= EK_MAX) || this.ekUnused(p, number - 1)) throw new PlanError(`no encryption key in slot ${number}`);
    const o = EK_BASE + (number - 1) * EK_SIZE;
    return hex(this.ekRegion(p, o, EK_TYPES.get(p.get(o + 0x0b)) ?? "")).toUpperCase();
  }

  /** Make the key list equal `ek`. An entry may carry `key` (hex digits, write-only: exactly 14, 10, 32 or 64 digits for custom, arc4, aes128,
   *  aes256) and `from` (the number of the slot whose key bytes it keeps, used when entries move). Only changed fields are written, a refused
   *  edit changes nothing. */
  applyEncryptionKeys(ek: Doc) {
    const extra = Object.keys(ek).filter((k) => !EK_KEYS.includes(k));
    if (extra.length) throw new PlanError(`encryption_keys: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(ek).length === 0) return;
    if (!this.img.has(EK_BLOCK)) throw new PlanError("this image has no key block (0x10)");
    const cur = this.decodeEncryptionKeys().keys as Doc[];
    const v = ek.keys;
    const isObj = (e: unknown): e is Doc => e !== null && typeof e === "object" && !Array.isArray(e);
    if (Array.isArray(v) && v.every((e) => isObj(e) && !has(e, "key") && !has(e, "from")) && same(v, cur)) return;
    if (!Array.isArray(v) || v.length > EK_MAX) throw new PlanError(`encryption_keys: keys needs 0 to ${EK_MAX} entries`);
    const src0 = this.img.page(EK_BLOCK);
    const orig = src0.bytes();
    const p = new Page(src0.bytes(), 0, PAGE);
    const names: string[] = [];
    const inv = new Map(Array.from(EK_TYPES.entries()).map(([k, n]) => [n, k] as [string, number]));
    v.forEach((e, i) => {
      const lab = `encryption_keys: key ${i + 1}`;
      if (!isObj(e) || !has(e, "name") || !has(e, "type") || !Object.keys(e).every((k) => EK_ALLOWED.includes(k))) throw new PlanError(`${lab} needs a name and a type`);
      let src: number; let was: Doc | null;
      if (has(e, "from")) {
        const f = e.from;
        if (!isInt(f) || f < 1 || f > cur.length || cur[f - 1].slot === "unused") throw new PlanError(`${lab}: 'from' must be the number of a slot that holds a key`);
        src = f; was = cur[f - 1];
      } else { src = i + 1; was = i < cur.length ? cur[i] : null; }
      if (was && !has(e, "key") && !has(e, "from") && same(e, was)) {          // unchanged: not touched (this includes an unused gap)
        if (typeof e.name === "string" && e.name) names.push(e.name);
        return;
      }
      const fresh = !was || was.slot === "unused";
      const o = EK_BASE + i * EK_SIZE;
      if (fresh) { p.put(o, new Uint8Array(EK_SIZE)); p.set(o, i + 1); }
      else if (src !== i + 1) { const so = EK_BASE + (src - 1) * EK_SIZE; p.put(o, orig.slice(so, so + EK_SIZE)); p.set(o, i + 1); }
      const name = e.name, tname = e.type;
      if (fresh || !same(name, was!.name)) {
        if (typeof name !== "string" || name.length < 1 || name.length > EK_NAME || Array.from(name).some((ch) => ch.charCodeAt(0) < 0x20 || ch.charCodeAt(0) > 0x7e || ch.length !== 1))
          throw new PlanError(`${lab} name must be 1 to ${EK_NAME} printable ASCII characters`);
        const nb = new Uint8Array(EK_NAME);
        for (let j = 0; j < name.length; j++) nb[j] = name.charCodeAt(j);
        p.put(o + 1, nb);
      }
      if (typeof name === "string") {
        if (names.includes(name)) throw new PlanError(`${lab} name '${name}' is already used`);
        names.push(name);
      }
      const key = e.key;
      if (has(e, "key") && typeof key !== "string") throw new PlanError(`${lab} key must be hex digits`);
      let touched = key !== undefined && key !== null;
      if (fresh || !same(tname, was!.type)) {
        touched = true;
        const code = typeof tname === "string" ? inv.get(tname) : undefined;
        if (code === undefined) throw new PlanError(`${lab} type must be one of ${Array.from(inv.keys()).join(", ")}`);
        p.set(o + 0x0b, code);
        p.put(o + EK_KEY, new Uint8Array(EK_SIZE - EK_KEY));                    // a new type never keeps the old key
        if (tname !== "none" && (key === undefined || key === null)) throw new PlanError(`${lab} needs a key for type ${tname}`);
      }
      if (key !== undefined && key !== null) {
        const n = EK_KEYLEN.get(tname as string);
        if (tname === "none" || n === undefined) throw new PlanError(`${lab}: a key needs a type of custom, arc4, aes128 or aes256`);
        const k = key as string;
        if (k.length !== 2 * n || !/^[0-9a-fA-F]*$/.test(k)) throw new PlanError(`${lab} key must be exactly ${2 * n} hex digits for ${tname}`);
        const kb = new Uint8Array(EK_SIZE - EK_KEY);
        kb.set(unhex(k), 0);
        p.put(o + EK_KEY, kb);
      }
      if (touched && typeof tname === "string" && EK_KEYLEN.has(tname) && !Codeplug.ekHasKey(this.ekRegion(p, o, tname))) throw new PlanError(`${lab} has no key`);
    });
    if (v.length < cur.length) for (let i = v.length; i < cur.length; i++) p.put(EK_BASE + i * EK_SIZE, new Uint8Array(EK_SIZE));
    if (!same(Array.from(p.bytes()), Array.from(orig))) src0.put(0, p.bytes());
  }

  // ================================================================ APRS
  /** APRS settings; empty when the image has no settings block. Position fields are the text the radio stores. */
  decodeAprs(): Doc {
    if (!this.img.has(SET_BLOCK)) return {};
    const p = this.img.page(SET_BLOCK);
    const text = (o: number) => {
      const b = p.bytes(o, AP_TEXT);
      const z = b.indexOf(0);
      return Array.from(z < 0 ? b : b.subarray(0, z), (c) => (c >= 32 && c < 127 ? String.fromCharCode(c) : "?")).join("").trim();
    };
    const dir = (v: number, a: string, b: string) => (v === a.charCodeAt(0) ? a : v === b.charCodeAt(0) ? b : null);
    return {
      send_interval: p.get(AP_SEND) * 30,
      fixed_beacon: (p.get(AP_BEACON) & 1) !== 0,
      latitude: text(AP_LAT), latitude_dir: dir(p.get(AP_LAT_DIR), "N", "S"),
      longitude: text(AP_LON), longitude_dir: dir(p.get(AP_LON_DIR), "E", "W"),
      repeater_delay: p.get(AP_DELAY) * 100,
      call_type: (p.get(AP_CALL) & 1) !== 0 ? "group" : "private",
      upload_id: p.get(AP_UPLOAD) | (p.get(AP_UPLOAD + 1) << 8) | (p.get(AP_UPLOAD + 2) << 16),
      report_channels: Array.from({ length: AP_REPORTS }, (_, i) => p.get(AP_REPORT + 2 * i) | (p.get(AP_REPORT + 2 * i + 1) << 8)),
    };
  }

  private coordOk(t: string, maxDeg: number, intDigits: number): boolean {
    if (!new RegExp(`^[0-9]{1,${intDigits}}(\\.[0-9]{1,6})?$`).test(t) || t.length > AP_TEXT) return false;
    const [whole, frac = ""] = t.split(".");
    return Number(whole) < maxDeg || (Number(whole) === maxDeg && frac.replace(/^0+|0+$/g, "") === "");
  }

  /** Make the APRS settings equal `aprs`; only changed fields are written, a refused edit changes nothing. */
  applyAprs(aprs: Doc) {
    const extra = Object.keys(aprs).filter((k) => !AP_KEYS.includes(k));
    if (extra.length) throw new PlanError(`aprs: unknown field(s) ${JSON.stringify(extra.sort())}`);
    if (Object.keys(aprs).length === 0) return;
    if (!this.img.has(SET_BLOCK)) throw new PlanError(`this image has no settings block (0x${SET_BLOCK.toString(16).toUpperCase().padStart(2, "0")})`);
    const cur = this.decodeAprs();
    const nch = this.channelCount();
    const src = this.img.page(SET_BLOCK);
    const p = new Page(src.bytes(), 0, PAGE);
    const whole = (v: unknown, lo: number, hi: number): number | null => (isInt(v) && v >= lo && v <= hi ? v : null);
    for (const [key, v] of Object.entries(aprs)) {
      if (key !== "report_channels" && same(v, cur[key])) continue;            // unchanged values are never re-validated or rewritten
      switch (key) {
        case "send_interval": {
          const n = whole(v, 0, 7200);
          if (n === null || n % 30 !== 0) throw new PlanError("aprs: send_interval must be 0 (off) or 30 to 7200 seconds in steps of 30");
          p.set(AP_SEND, n / 30); break;
        }
        case "fixed_beacon":
          if (typeof v !== "boolean") throw new PlanError("aprs: fixed_beacon must be true or false");
          p.set(AP_BEACON, (p.get(AP_BEACON) & 0xfe) | (v ? 1 : 0)); break;
        case "latitude": case "longitude": {
          const lat = key === "latitude";
          if (typeof v !== "string" || !this.coordOk(v, lat ? 90 : 180, lat ? 2 : 3))
            throw new PlanError(`aprs: ${key} must be degrees as text, at most 9 characters (for example ${lat ? "12.345678" : "123.45678"}), 0 to ${lat ? 90 : 180}`);
          const b = new Uint8Array(AP_TEXT); for (let i = 0; i < v.length; i++) b[i] = v.charCodeAt(i);
          p.put(lat ? AP_LAT : AP_LON, b); break;
        }
        case "latitude_dir": case "longitude_dir": {
          const lat = key === "latitude_dir";
          const ok = lat ? ["N", "S"] : ["E", "W"];
          if (typeof v !== "string" || !ok.includes(v)) throw new PlanError(`aprs: ${key} must be ${ok[0]} or ${ok[1]}`);
          p.set(lat ? AP_LAT_DIR : AP_LON_DIR, v.charCodeAt(0)); break;
        }
        case "repeater_delay": {
          const n = whole(v, 0, 1000);
          if (n === null || n % 100 !== 0) throw new PlanError("aprs: repeater_delay must be 0 (off) or 100 to 1000 milliseconds in steps of 100");
          p.set(AP_DELAY, n / 100); break;
        }
        case "call_type":
          if (v !== "private" && v !== "group") throw new PlanError("aprs: call_type must be private or group");
          p.set(AP_CALL, (p.get(AP_CALL) & 0xfe) | (v === "group" ? 1 : 0)); break;
        case "upload_id": {
          const n = whole(v, 0, 0xffffff);
          if (n === null) throw new PlanError("aprs: upload_id must be a DMR ID from 0 to 16777215");
          p.set(AP_UPLOAD, n & 0xff); p.set(AP_UPLOAD + 1, (n >> 8) & 0xff); p.set(AP_UPLOAD + 2, (n >> 16) & 0xff); break;
        }
        case "report_channels": {
          if (!Array.isArray(v) || v.length !== AP_REPORTS) throw new PlanError(`aprs: report_channels needs exactly ${AP_REPORTS} entries`);
          const curList = cur.report_channels as number[];
          v.forEach((n, i) => {
            if (same(n, curList[i])) return;
            const c = whole(n, 0, 0xffff);
            if (c === null || c > nch) throw new PlanError(`aprs: report channel ${i + 1} must be 0 (current channel) or a channel number 1..${nch}, got ${JSON.stringify(n)}`);
            p.set(AP_REPORT + 2 * i, c & 0xff); p.set(AP_REPORT + 2 * i + 1, (c >> 8) & 0xff);
          });
          break;
        }
      }
    }
    if (!same(Array.from(p.bytes()), Array.from(src.bytes()))) src.put(0, p.bytes());
  }

  // ================================================================ roaming zones and channels
  private roamFreq(b: Uint8Array): number | string | null {
    try { return decodeFreq(b); } catch (e) { if (e instanceof CodecError) return "raw:" + hex(b); throw e; }
  }

  /** {auto_roaming, timer, zone, channels, zones}; missing blocks decode as an empty setup. */
  decodeRoaming(): Doc {
    const z = this.img.has(RZ_BLOCK) ? this.img.page(RZ_BLOCK) : null;
    const c = this.img.has(RC_BLOCK) ? this.img.page(RC_BLOCK) : null;
    const channels: Doc[] = [], zones: Doc[] = [];
    if (c) {
      const n = c.get(RC_COUNT_AT) !== 0xff ? c.get(RC_COUNT_AT) : 0;
      for (let i = 0; i < Math.min(n, RC_MAX); i++) {
        const o = i * RC_STRIDE;
        channels.push({ index: i + 1, name: decodeStr(c.bytes(o, 16)), rx: this.roamFreq(c.bytes(o + 16, 4)), tx: this.roamFreq(c.bytes(o + 20, 4)),
          color_code: c.get(o + 24), slot: c.get(o + 25) + 1 });
      }
    }
    if (z) {
      const n = z.get(0) !== 0xff ? z.get(0) : 0;
      for (let i = 0; i < Math.min(n, RZ_MAX); i++) {
        const o = RZ_HDR + i * RZ_STRIDE;
        const cnt = Math.min(z.get(o + 16), RZ_MEMBERS);
        zones.push({ index: i + 1, name: decodeStr(z.bytes(o, 16)), channels: Array.from({ length: cnt }, (_, k) => z.get(o + 17 + k)) });
      }
    }
    return { auto_roaming: z && z.get(1) !== 0xff ? (z.get(1) & 1) !== 0 : false, timer: z ? z.get(2) : ROAM_TIMER_MIN, zone: z ? z.get(3) : 1, channels, zones };
  }

  /** Make the roaming configuration equal `roam`; only changed fields are written. All checks run on private copies. */
  applyRoaming(roam: Doc) {
    if (Object.keys(roam).some((k) => !["auto_roaming", "timer", "zone", "channels", "zones"].includes(k))) throw new PlanError("roaming: unknown field(s)");
    const cur = this.decodeRoaming();
    const curCh = cur.channels as Doc[], curZn = cur.zones as Doc[];
    const chans = has(roam, "channels") ? arr(roam.channels) : curCh;
    const zones = has(roam, "zones") ? arr(roam.zones) : curZn;
    const auto = has(roam, "auto_roaming") ? roam.auto_roaming : cur.auto_roaming;
    const timer = has(roam, "timer") ? roam.timer : cur.timer;
    const sel = has(roam, "zone") ? roam.zone : cur.zone;
    if (chans.length > RC_MAX) throw new PlanError(`too many roaming channels (${chans.length} > ${RC_MAX})`);
    if (zones.length > RZ_MAX) throw new PlanError(`too many roaming zones (${zones.length} > ${RZ_MAX})`);
    if (typeof auto !== "boolean") throw new PlanError("roaming: auto_roaming must be true or false");
    if ((!isInt(timer) || timer < ROAM_TIMER_MIN || timer > ROAM_TIMER_MAX) && !same(timer, cur.timer))
      throw new PlanError(`roaming: timer must be ${ROAM_TIMER_MIN}..${ROAM_TIMER_MAX} minutes`);
    if (!isInt(sel)) throw new PlanError("roaming: zone must be a number");
    if (zones.length > 0 && (sel !== cur.zone || zones.length !== curZn.length) && (sel < 1 || sel > zones.length))
      throw new PlanError(`roaming: the selected zone must be 1..${zones.length}`);
    if (chans.length === 0 && zones.length === 0 && !this.img.has(RZ_BLOCK) && !this.img.has(RC_BLOCK)) return;
    const zp = new Page(new Uint8Array(PAGE), 0, PAGE), cp = new Page(new Uint8Array(PAGE), 0, PAGE);
    for (const [pid, buf] of [[RZ_BLOCK, zp], [RC_BLOCK, cp]] as [number, Page][]) {
      if (this.img.has(pid)) buf.put(0, this.img.page(pid).bytes()); else buf.set(0xfff, pid);
    }
    // channels
    chans.forEach((x, k) => {
      const i = k + 1;
      if (x === null || typeof x !== "object" || Array.isArray(x)) throw new PlanError(`roaming channel ${i}: unknown field(s)`);
      const ch = x as Doc;
      if (Object.keys(ch).some((q) => !["index", "name", "rx", "tx", "color_code", "slot"].includes(q))) throw new PlanError(`roaming channel ${i}: unknown field(s)`);
      if (has(ch, "index") && asInt(ch.index) !== i) throw new PlanError(`roaming channel list position ${i} has index ${ch.index}; keep indexes equal to list position`);
      const old = i <= curCh.length ? curCh[i - 1] : null;
      if (old === null && (!has(ch, "name") || !has(ch, "rx"))) throw new PlanError(`new roaming channel ${i} needs at least 'name' and 'rx'`);
      const wName = has(ch, "name") ? ch.name : old?.name;
      const wRx = has(ch, "rx") ? ch.rx : old?.rx;
      const wTx = has(ch, "tx") ? ch.tx : old ? old.tx : ch.rx;
      const wCc = has(ch, "color_code") ? ch.color_code : old ? old.color_code : 0;
      const wSlot = has(ch, "slot") ? ch.slot : old ? old.slot : 1;
      const o = k * RC_STRIDE;
      if (old === null) cp.fill(o, RC_STRIDE, 0);
      if (old === null || wName !== old.name) {
        if (typeof wName !== "string" || wName === "") throw new PlanError(`roaming channel ${i} needs a name`);
        try { cp.put(o, encodeStr(wName, 16, 0x00, false)); } catch (e) { if (e instanceof CodecError) throw new PlanError(`roaming channel ${i}: ${e.message}`); throw e; }
      }
      for (const [key, v, off] of [["rx", wRx, 16], ["tx", wTx, 20]] as [string, unknown, number][]) {
        if (old === null || !numEq(v, old[key])) {
          if (typeof v !== "number") throw new PlanError(`roaming channel ${i}: ${key} must be a frequency in MHz`);
          try { cp.put(o + off, encodeFreq(v)); } catch (e) { if (e instanceof CodecError) throw new PlanError(`roaming channel ${i}: ${e.message}`); throw e; }
        }
      }
      if (old === null || !same(wCc, old.color_code)) {
        if (!isInt(wCc) || wCc < 0 || wCc > 15) throw new PlanError(`roaming channel ${i}: colour code must be 0..15`);
        cp.set(o + 24, wCc);
      }
      if (old === null || !same(wSlot, old.slot)) {
        if (!isInt(wSlot) || wSlot < 1 || wSlot > 2) throw new PlanError(`roaming channel ${i}: slot must be 1 or 2`);
        cp.set(o + 25, wSlot - 1);
      }
    });
    for (let i = chans.length; i < curCh.length; i++) cp.fill(i * RC_STRIDE, RC_STRIDE, 0);
    if (chans.length !== curCh.length) cp.set(RC_COUNT_AT, chans.length);
    // zones
    zones.forEach((x, k) => {
      const i = k + 1;
      if (x === null || typeof x !== "object" || Array.isArray(x)) throw new PlanError(`roaming zone ${i}: unknown field(s)`);
      const zn = x as Doc;
      if (Object.keys(zn).some((q) => !["index", "name", "channels"].includes(q))) throw new PlanError(`roaming zone ${i}: unknown field(s)`);
      if (has(zn, "index") && asInt(zn.index) !== i) throw new PlanError(`roaming zone list position ${i} has index ${zn.index}; keep indexes equal to list position`);
      const old = i <= curZn.length ? curZn[i - 1] : null;
      const name = has(zn, "name") ? zn.name : old?.name;
      const mem: unknown = has(zn, "channels") ? zn.channels : old ? old.channels : [];
      const o = RZ_HDR + k * RZ_STRIDE;
      if (old === null) zp.fill(o, RZ_STRIDE, 0);
      if (old === null || name !== old.name) {
        if (typeof name !== "string" || name === "") throw new PlanError(`roaming zone ${i} needs a name`);
        try { zp.put(o, encodeStr(name, 16, 0x00, false)); } catch (e) { if (e instanceof CodecError) throw new PlanError(`roaming zone ${i}: ${e.message}`); throw e; }
      }
      const changed = old === null || !same(mem, old.channels);
      if (changed || chans.length !== curCh.length) {
        if (!Array.isArray(mem) || mem.length > RZ_MEMBERS) throw new PlanError(`roaming zone ${i}: at most ${RZ_MEMBERS} channels`);
        if (mem.some((m) => !isInt(m) || m < 1 || m > chans.length)) throw new PlanError(`roaming zone ${i}: members must be roaming channel numbers 1..${chans.length}`);
        if (new Set(mem).size !== mem.length) throw new PlanError(`roaming zone ${i}: a channel can only be listed once`);
        if (changed) {
          zp.set(o + 16, mem.length);
          zp.fill(o + 17, RZ_MEMBERS, 0xff);
          zp.put(o + 17, Uint8Array.from(mem as number[]));
        }
      }
    });
    for (let i = zones.length; i < curZn.length; i++) zp.fill(RZ_HDR + i * RZ_STRIDE, RZ_STRIDE, 0);
    if (zones.length !== curZn.length) zp.set(0, zones.length);
    if (auto !== cur.auto_roaming) zp.set(1, (zp.get(1) !== 0xff ? zp.get(1) & 0xfe : 0) | (auto ? 1 : 0));
    if (!same(timer, cur.timer)) zp.set(2, timer as number);
    if (sel !== cur.zone) zp.set(3, sel);
    for (const [pid, buf] of [[RZ_BLOCK, zp], [RC_BLOCK, cp]] as [number, Page][]) {
      if (this.img.has(pid) && same(Array.from(this.img.page(pid).bytes()), Array.from(buf.bytes()))) continue;
      this.img.page(pid, true).put(0, buf.bytes());
    }
  }

  // ================================================================ rx groups
  decodeRxGroups(): Doc[] {
    if (!this.img.has(RXG_BLOCK)) return [];
    const p = this.img.page(RXG_BLOCK);
    const mask = (p.get(0) | (p.get(1) << 8) | (p.get(2) << 16) | (p.get(3) << 24)) >>> 0;
    const out: Doc[] = [];
    for (let i = 0; i < 32; i++) {
      if (((mask >>> i) & 1) === 0) continue;
      const o = 0x11 + i * 109;
      const ids: number[] = [];
      for (let s = 0; s < 32; s++) {
        const v = le24(p, o + 11 + s * 3);
        if (v === 0 || v === 0xffffff) break;
        ids.push(v);
      }
      out.push({ index: i + 1, name: decodeStr(p.bytes(o, 11)), ids });
    }
    return out;
  }

  applyRxGroups(groups: unknown[]) {
    if (groups.length === 0 && !this.img.has(RXG_BLOCK)) return;
    const p = this.img.page(RXG_BLOCK, true);
    const cur = new Map(this.decodeRxGroups().map((g) => [g.index as number, g]));
    const want = new Map<number, Doc>();
    for (const x of groups) {
      const g = obj(x);
      const given = asInt(g.index);
      const idx = given !== null && given !== 0 ? given : Math.max(0, ...want.keys(), ...(want.size ? [] : cur.keys())) + 1;
      if (idx < 1 || idx > 32) throw new PlanError(`rx group index ${idx} out of range (1..32)`);
      if (want.has(idx)) throw new PlanError(`duplicate rx group index ${idx}`);
      if (Object.keys(g).some((k) => !["index", "name", "ids"].includes(k))) throw new PlanError(`rx group ${idx}: unknown field(s)`);
      want.set(idx, g);
    }
    for (const idx of [...new Set([...cur.keys(), ...want.keys()])].sort((a, b) => a - b)) {
      const o = 0x11 + (idx - 1) * 109;
      if (!want.has(idx)) { p.fill(o, 109, 0xff); continue; }
      const g = want.get(idx)!;
      const c: Doc = cur.get(idx) ?? { name: null, ids: null };
      if (!cur.has(idx)) p.fill(o, 109, 0);
      if (g.name !== c.name) {
        const nm = typeof g.name === "string" ? g.name : "";
        checkAscii(nm, 11, `rx group ${idx} name`);
        p.put(o, encodeStr(nm, 11, 0x00, false));
      }
      const ids = Array.isArray(g.ids) ? g.ids : [];
      if (!same(ids, c.ids)) {
        if (ids.length > 32 || ids.some((v) => !isInt(v) || v < 1 || v > 0xfffffe)) throw new PlanError(`rx group ${idx}: up to 32 DMR ids in 1..16777214`);
        const blob = new Uint8Array(96);
        ids.forEach((v, k) => blob.set(le(v as number, 3), k * 3));
        p.put(o + 11, blob);
      }
    }
    let mask = 0;
    for (const i of want.keys()) mask = (mask | (1 << (i - 1))) >>> 0;
    const old = (p.get(0) | (p.get(1) << 8) | (p.get(2) << 16) | (p.get(3) << 24)) >>> 0;
    if (old !== mask) p.put(0, le(mask, 4));
  }

  // ================================================================== zones
  zoneCount(): number {
    if (!this.img.has(ZONE_FIRST)) return 0;
    const n = this.img.page(ZONE_FIRST).get(0);
    return n === 0xff ? 0 : n;
  }
  private zoneLoc(n: number): [number, number] {
    const i = n - 1;
    return [ZONE_FIRST + Math.floor(i / ZONES_PER_BLOCK), (i < ZONES_PER_BLOCK ? 16 : 0) + (i % ZONES_PER_BLOCK) * ZONE_SIZE];
  }
  decodeZones(): Doc[] {
    const out: Doc[] = [];
    for (let n = 1; n <= this.zoneCount(); n++) {
      const [pid, off] = this.zoneLoc(n);
      if (!this.img.has(pid)) break;
      const r = this.img.page(pid).sub(off, ZONE_SIZE);
      const chans: number[] = [];
      for (let i = 0; i < Math.min(r.get(0x10), 64); i++) {
        const v = u16(r, 0x11 + i * 2);
        if (v === 0 || v === 0xffff) break;
        chans.push(v);
      }
      out.push({ number: n, name: decodeStr(r.bytes(0, 11)), channels: chans });
    }
    return out;
  }
  applyZones(zones: unknown[]) {
    if (zones.length > MAX_ZONES) throw new PlanError(`too many zones (${zones.length} > ${MAX_ZONES})`);
    const old = this.zoneCount();
    const curAll = this.decodeZones();
    zones.forEach((x, i0) => {
      const i = i0 + 1, z = obj(x);
      const extra = Object.keys(z).filter((k) => !["number", "name", "channels"].includes(k));
      if (extra.length) throw new PlanError(`zone ${i}: unknown field(s) ${JSON.stringify(extra.sort())}`);
      if (has(z, "number") && asInt(z.number) !== i) throw new PlanError(`zone list position ${i} has number ${z.number}; keep numbers equal to list position`);
      const [pid, off] = this.zoneLoc(i);
      if (pid > ZONE_LAST) throw new PlanError(`zone ${i}: out of range`);
      const page = this.img.page(pid, true);
      const r = page.sub(off, ZONE_SIZE);
      if (i > old) r.fill(0, ZONE_SIZE, 0xff);
      const cur: Doc = i <= old ? curAll[i - 1] : { name: null, channels: null };
      if (z.name !== cur.name) {
        if (typeof z.name !== "string" || z.name === "") throw new PlanError(`zone ${i} needs a name`);
        checkAscii(z.name, 11, `zone ${i} name`);
        r.put(0, encodeStr(z.name, 11, 0xff, false));
      }
      const ch = Array.isArray(z.channels) ? z.channels : [];
      if (!same(ch, cur.channels)) {
        if (ch.length > 64) throw new PlanError(`zone ${i}: at most 64 channels`);
        if (ch.some((v) => !isInt(v) || v < 1 || v > MAX_CHANNELS)) throw new PlanError(`zone ${i}: channel numbers must be integers 1..${MAX_CHANNELS}`);
        r.set(0x10, ch.length);
        const blob = new Uint8Array(128).fill(0xff);
        ch.forEach((v, k) => blob.set(le(v as number, 2), k * 2));
        r.put(0x11, blob);
      }
    });
    for (let i = zones.length + 1; i <= old; i++) {
      const [pid, off] = this.zoneLoc(i);
      this.img.page(pid).sub(off, ZONE_SIZE).fill(0, ZONE_SIZE, 0xff);
    }
    if (zones.length !== old) this.img.page(ZONE_FIRST, true).set(0, zones.length);
  }

  // ============================================================== scan lists
  decodeScanLists(): Doc[] {
    if (!this.img.has(SCAN_BLOCK)) return [];
    const p = this.img.page(SCAN_BLOCK);
    const n = p.get(0) !== 0xff ? p.get(0) : 0;
    const out: Doc[] = [];
    for (let i = 1; i <= Math.min(n, 71); i++) {
      const o = 57 * i - 56;
      if (o + 57 > 0xfff) break;
      const chans: number[] = [];
      for (let s = 0; s < 15; s++) {
        const v = u16(p, o + 0x1a + s * 2);
        if (v === 0 || v === 0xffff) break;
        chans.push(v);
      }
      out.push({ index: i, name: decodeStr(p.bytes(o, 11)), channels: chans });
    }
    return out;
  }

  /** Layout confirmed on real hardware: name(11) at +0, count at +0x0B = channels+1, channel numbers (u16 LE) at +0x1A, 15 slots. */
  applyScanLists(lists: unknown[]) {
    if (lists.length === 0 && !this.img.has(SCAN_BLOCK)) return;
    if (lists.length > SCAN_MAX) throw new PlanError(`too many scan lists (${lists.length} > ${SCAN_MAX})`);
    const p = this.img.page(SCAN_BLOCK, true);
    const old = p.get(0) !== 0xff ? p.get(0) : 0;
    const cur = new Map(this.decodeScanLists().map((s) => [s.index as number, s]));
    lists.forEach((x, i0) => {
      const i = i0 + 1, sl = obj(x);
      const extra = Object.keys(sl).filter((k) => !["index", "name", "channels"].includes(k));
      if (extra.length) throw new PlanError(`scan list ${i}: unknown field(s) ${JSON.stringify(extra.sort())}`);
      if (has(sl, "index") && asInt(sl.index) !== i)
        throw new PlanError(`scan list position ${i} has index ${sl.index}: channels refer to scan lists by number, so renumbering is refused; keep index == position`);
      const o = 57 * i - 56;
      const rec = p.sub(o, 57);
      if (i > old) {
        if (old !== 0) rec.put(0, p.bytes(57 * old - 56, 57)); else rec.fill(0, 57, 0);
        rec.fill(0, 11, 0);
        rec.set(0x0b, 1);
        rec.fill(0x1a, 30, 0);
      }
      const c: Doc = cur.get(i) ?? { name: null, channels: null };
      if (sl.name !== c.name) {
        if (typeof sl.name !== "string" || sl.name === "") throw new PlanError(`scan list ${i} needs a name`);
        checkAscii(sl.name, 11, `scan list ${i} name`);
        rec.put(0, encodeStr(sl.name, 11, 0x00, false));
      }
      const ch = Array.isArray(sl.channels) ? sl.channels : [];
      if (!same(ch, c.channels)) {
        if (ch.length > SCAN_SLOTS) throw new PlanError(`scan list ${i}: at most ${SCAN_SLOTS} channels`);
        if (ch.some((v) => !isInt(v) || v < 1 || v > MAX_CHANNELS)) throw new PlanError(`scan list ${i}: channel numbers must be integers 1..${MAX_CHANNELS}`);
        rec.set(0x0b, ch.length + 1);
        const blob = new Uint8Array(30);
        ch.forEach((v, k) => blob.set(le(v as number, 2), k * 2));
        rec.put(0x1a, blob);
      }
    });
    for (let i = lists.length + 1; i <= old; i++) p.fill(57 * i - 56, 57, 0);
    if (lists.length !== old) p.set(0, lists.length);
  }

  // ============================================================ radio settings
  decodeSettings(): Doc {
    if (!this.img.has(SET_BLOCK)) return {};
    const p = this.img.page(SET_BLOCK);
    const d: Doc = {};
    d.power_on_line1 = decodeStr(p.bytes(0x001, 14));
    d.power_on_line2 = decodeStr(p.bytes(0x00f, 14));
    for (const f of SET_FIELDS) {
      const raw = getBits(p, f.off, f.mask);
      d[f.key] = f.kind.t === "bool" ? raw !== 0 : f.kind.t === "enum" ? f.kind.map.get(raw) ?? raw : raw + f.add;
    }
    return d;
  }

  applySettings(nw: Doc) {
    if (Object.keys(nw).length === 0) return;
    const bad = Object.keys(nw).filter((k) => !SET_KEYS.has(k));
    if (bad.length) throw new PlanError(`settings: unknown field(s) ${JSON.stringify(bad.sort())}`);
    const p = this.img.page(SET_BLOCK);
    const cur = this.decodeSettings();
    for (const [k, off, size] of [["power_on_line1", 0x001, 14], ["power_on_line2", 0x00f, 14]] as const) {
      if (has(nw, k) && nw[k] !== cur[k]) {
        const s = typeof nw[k] === "string" ? (nw[k] as string) : "";
        checkAscii(s, 13, `settings ${k}`);
        p.put(off, encodeStr(s, size, 0x00));
      }
    }
    for (const f of SET_FIELDS) {
      if (!has(nw, f.key)) continue;
      const v = nw[f.key];
      if (f.kind.t === "bool" && typeof v !== "boolean") throw new PlanError(`settings: '${f.key}' must be true/false`);
      if (typeof v === "boolean" && f.kind.t !== "bool") throw new PlanError(`settings: '${f.key}' must not be true/false`);
      if (same(v, cur[f.key])) continue;
      let raw: number;
      if (f.kind.t === "bool") raw = v ? 1 : 0;
      else if (f.kind.t === "enum") {
        const iv = asInt(v);
        const r = iv !== null && f.kind.map.has(iv) ? iv : typeof v === "string" ? f.kind.rev.get(v) : undefined;
        if (r === undefined) throw new PlanError(`settings: '${f.key}' must be one of ${JSON.stringify([...f.kind.map.values()])}, got ${repr(v)}`);
        raw = r;
      } else {
        const iv = asInt(v);
        if (iv === null) throw new PlanError(`settings: '${f.key}' must be an integer`);
        const [lo, hi] = SET_RANGE[f.key] ?? [f.add, (f.mask >> shiftOf(f.mask)) + f.add];
        if (iv < lo || iv > hi) throw new PlanError(`settings: '${f.key}' must be ${lo}..${hi}, got ${iv}`);
        raw = iv - f.add;
      }
      setBits(p, f.off, f.mask, raw);
    }
  }

  // ============================================================ export/apply
  names(): Names {
    const tab = (l: Doc[]) => new Map<number, string>(l.map((x) => [x.index as number, x.name as string]));
    return new Names({ talk_groups: tab(this.decodeTalkGroups()), rx_groups: tab(this.decodeRxGroups()), scan_lists: tab(this.decodeScanLists()) });
  }

  export(): Doc {
    const names = this.names();
    return {
      radio: { model: this.img.meta.model ?? null, firmware: this.img.meta.firmware ?? null, image_sha256: this.img.sha256() },
      settings: this.decodeSettings(),
      vfo: this.decodeVfo(),
      one_key: this.decodeOneKey(),
      roaming: this.decodeRoaming(),
      aprs: this.decodeAprs(),
      dtmf: this.decodeDtmf(),
      two_tone: this.decodeTwoTone(),
      five_tone: this.decodeFiveTone(),
      mdc1200: this.decodeMdc1200(),
      analog_contacts: this.decodeAnalogContacts(),
      digital_emergency: this.decodeDigitalEmergency(),
      encryption_keys: this.decodeEncryptionKeys(),
      radio_ids: this.decodeRadioIds(),
      quick_messages: this.decodeQuickMessages(),
      talk_groups: this.decodeTalkGroups(),
      rx_groups: this.decodeRxGroups(),
      scan_lists: this.decodeScanLists(),
      zones: this.decodeZones(),
      channels: this.decodeChannels(names),
    };
  }

  /** Apply an exported/edited document to the image. Throws PlanError / CodecError. */
  apply(doc: Doc) {
    const extra = Object.keys(doc).filter((k) => k !== "radio" && k !== "scan_lists" && !SECTIONS.includes(k));
    if (extra.length) throw new PlanError(`unknown top-level key(s): ${JSON.stringify(extra.sort())}`);
    const oldNames = this.names();                    // before any edit: exported names refer to this state
    if (has(doc, "scan_lists")) this.applyScanLists(arr(doc.scan_lists));
    if (has(doc, "settings")) this.applySettings(obj(doc.settings));
    if (has(doc, "vfo")) this.applyVfo(obj(doc.vfo));
    if (has(doc, "one_key")) this.applyOneKey(obj(doc.one_key));
    if (has(doc, "roaming")) this.applyRoaming(obj(doc.roaming));
    if (has(doc, "talk_groups")) this.applyTalkGroups(arr(doc.talk_groups));
    if (has(doc, "rx_groups")) this.applyRxGroups(arr(doc.rx_groups));
    if (has(doc, "radio_ids")) this.applyRadioIds(arr(doc.radio_ids));
    if (has(doc, "quick_messages")) this.applyQuickMessages(arr(doc.quick_messages));
    const names = this.names();                       // after talk/rx groups are applied
    for (const [k, v] of Object.entries(oldNames.tables)) names.tables[k + "_old"] = v;
    if (has(doc, "channels")) { this.checkChannelEmergency(doc); this.applyChannels(arr(doc.channels), names); }
    if (has(doc, "zones")) this.applyZones(arr(doc.zones));
    if (has(doc, "dtmf")) this.applyDtmf(obj(doc.dtmf));
    if (has(doc, "two_tone")) this.applyTwoTone(obj(doc.two_tone));
    if (has(doc, "five_tone")) this.applyFiveTone(obj(doc.five_tone));
    if (has(doc, "mdc1200")) this.applyMdc1200(obj(doc.mdc1200));
    if (has(doc, "analog_contacts")) this.applyAnalogContacts(obj(doc.analog_contacts));
    if (has(doc, "digital_emergency")) this.applyDigitalEmergency(obj(doc.digital_emergency));
    if (has(doc, "encryption_keys")) this.applyEncryptionKeys(obj(doc.encryption_keys));
    if (has(doc, "aprs")) this.applyAprs(obj(doc.aprs));   // last: report channels refer to channel numbers, so the channel list must be final
  }

  // ================================================================== checks
  /** Cross-reference problems in the current image. */
  check(): string[] {
    const probs: string[] = [];
    const nch = this.channelCount();
    const tg = new Set(this.decodeTalkGroups().map((t) => t.index as number));
    const rxg = new Set(this.decodeRxGroups().map((t) => t.index as number));
    const rids = new Set(this.decodeRadioIds().map((t) => t.index as number));
    for (const z of this.decodeZones()) for (const c of z.channels as number[])
      if (c > nch) probs.push(`zone ${z.number} '${z.name}': channel ${c} does not exist (only ${nch} channels)`);
    const roam = this.decodeRoaming();
    const rch = (roam.channels as Doc[]).length, rzn = roam.zones as Doc[];
    for (const z of rzn) for (const m of z.channels as number[])
      if (m < 1 || m > rch) probs.push(`roaming zone ${z.index} '${z.name}': channel ${m} does not exist (only ${rch} roaming channels)`);
    if (rzn.length > 0 && ((roam.zone as number) < 1 || (roam.zone as number) > rzn.length))
      probs.push(`roaming: the selected zone ${roam.zone} does not exist (only ${rzn.length} roaming zones)`);
    const nde = ((this.decodeDigitalEmergency().systems as Doc[] | undefined) ?? []).length;
    for (const c of this.decodeChannels()) {
      const es = (c.emergency_system as number | undefined) ?? 0;
      if (es > nde) probs.push(`channel ${c.number} '${c.name}': emergency system ${es} does not exist (only ${nde} emergency systems)`);
    }
    const nek = ((this.decodeEncryptionKeys().keys as Doc[] | undefined) ?? []).length;
    for (const c of this.decodeChannels()) {
      const ek = (c.encryption_key as number | undefined) ?? 0;
      if (ek > nek && isDigitalMode(c.mode)) probs.push(`channel ${c.number} '${c.name}': encryption key ${ek} does not exist (only ${nek} key slots)`);
    }
    (this.decodeAprs().report_channels as number[] | undefined)?.forEach((n, i) => {
      if (n > nch) probs.push(`APRS report channel ${i + 1}: channel ${n} does not exist (only ${nch} channels)`);
    });
    for (const sl of this.decodeScanLists()) for (const c of sl.channels as number[])
      if (c > nch) probs.push(`scan list ${sl.index} '${sl.name}': channel ${c} does not exist (only ${nch} channels)`);
    for (const d of this.decodeChannels()) {
      const num = d.number as number;
      if (isDigitalMode(d.mode)) {
        const idx = this.txIndex(num);
        if (idx !== 0 && !tg.has(idx)) probs.push(`channel ${num} '${d.name}': tx contact index ${idx} is not a defined talk group`);
        const rg = asInt(d.rx_group);
        if (rg !== null && rg !== 0 && !rxg.has(rg)) probs.push(`channel ${num} '${d.name}': rx group ${rg} is not defined`);
      }
      const r = asInt(d.radio_id_index);
      if (r !== null && rids.size > 0 && !rids.has(r) && !rids.has(r + 1)) probs.push(`channel ${num} '${d.name}': radio id index ${r} matches no radio id`);
    }
    return probs;
  }
}

export { PAGE };
