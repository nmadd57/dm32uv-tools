package dm32.core

import dm32.core.Codec.checkAscii
import dm32.core.Codec.decodeStr
import dm32.core.Codec.encodeStr
import dm32.core.Codec.getBits
import dm32.core.Codec.setBits
import dm32.core.Image.Companion.PAGE

typealias Doc = MutableMap<String, Any?>

private sealed class Kind
private object BoolK : Kind()
private object IntK : Kind()
private class EnumK(val map: Map<Int, String>) : Kind() {
    val rev = map.entries.associate { it.value to it.key }
}

private class ChField(val key: String, val off: Int, val mask: Int, val kind: Kind, val family: String?,
                      val dups: List<Pair<Int, Int>> = emptyList())

private class SetField(val key: String, val off: Int, val mask: Int, val kind: Kind, val add: Int)

/**
 * Decode / patch the DM-32UV codeplug. Design rule: patch, never regenerate. Every encoder starts from
 * the bytes the radio already holds and changes only the fields whose decoded value differs from what
 * the caller supplied, so unknown bytes survive and an unedited export -> apply is byte-identical.
 * Layouts follow infamy/DM32-Protocol-Spec; this is a faithful port of the Python reference.
 */
class Codeplug(val img: Image) {
    companion object {
        const val CH_FIRST = 0x12
        const val CH_LAST = 0x41
        const val CH_SIZE = 48
        const val VFO_PAGE = 0x41
        val VFO_OFFSETS = linkedMapOf("a" to 0x0F9F, "b" to 0x0FCF)
        const val VFO_MAX_CHANNELS = 4000      // the channel list can never reach the VFO records at this size (see the spec)
        const val MAX_CHANNELS = 4000
        const val TXC_A = 0x42
        const val TXC_B = 0x43
        const val TG_BLOCK = 0x44
        const val RXG_BLOCK = 0x0F
        const val SCAN_BLOCK = 0x11
        const val ZONE_FIRST = 0x5C
        const val ZONE_LAST = 0x64
        const val ZONE_SIZE = 145
        const val ZONES_PER_BLOCK = 28
        const val MAX_ZONES = 250
        const val RID_BLOCK = 0x67
        const val QT_BLOCK = 0x0A      // quick text messages: 20 slots of 1 status byte + 128 text bytes, from offset 0x10
        const val QT_MAX = 20
        const val QT_MAXLEN = 127
        const val SET_BLOCK = 0x04
        // Roaming: block 0x65 = 16-byte header [zone count, auto roaming, timer minutes, selected zone (1-based)] then 33-byte zone
        // entries (name16, member count, 16 member bytes = 1-based roaming channel numbers). Block 0x66 = 26-byte channel
        // entries (name16, rx BCD4, tx BCD4, colour code, slot 0/1) from offset 0 and the channel count at 0xFF0.
        const val RZ_BLOCK = 0x65
        const val RC_BLOCK = 0x66
        const val RZ_HDR = 0x10
        const val RZ_STRIDE = 33
        const val RZ_MAX = 64
        const val RZ_MEMBERS = 16
        const val RC_STRIDE = 26
        const val RC_MAX = 150
        const val RC_COUNT_AT = 0xFF0
        const val ROAM_TIMER_MIN = 1
        const val ROAM_TIMER_MAX = 255
        // APRS (settings block 0x04, confirmed against the vendor software's saved files): send interval seconds/30 at 0x301
        // (0 = off), fixed beacon bit 0 of 0x302, latitude 9 ASCII chars at 0x306 + direction at 0x30F, longitude 9 chars at
        // 0x310 + direction at 0x319, eight uint16 LE report channels (1-based channel numbers, 0 = current channel) at 0x320,
        // repeater delay ms/100 at 0x330, call type bit 0 of 0x331, upload ID 24-bit little-endian at 0x332.
        // 0x303-0x305 and 0x31A-0x31F are unknown and never written.
        const val AP_SEND = 0x301; const val AP_BEACON = 0x302; const val AP_LAT = 0x306; const val AP_LAT_DIR = 0x30F
        const val AP_LON = 0x310; const val AP_LON_DIR = 0x319; const val AP_REPORT = 0x320; const val AP_REPORTS = 8
        const val AP_DELAY = 0x330; const val AP_CALL = 0x331; const val AP_UPLOAD = 0x332; const val AP_TEXT = 9
        // DTMF (block 0x06, offsets confirmed from the vendor software's saved files, which hold this block as file page 0xE):
        // sixteen 16-byte encode entries from 0x000; numeric settings at 0x100-0x104, 0x10C and 0x10E; side tone is bit 0 of 0x105;
        // the self ID is three digits at 0x106; group code, interval sign and auto answer at 0x109-0x10B; the PTT ID up, PTT ID
        // down, stun and kill codes are 16-byte strings at 0x110, 0x120, 0x130 and 0x140. A code is one byte per character
        // (0-9 = 0x00-0x09, A-D = 0x0A-0x0D, * = 0x0E, # = 0x0F) and ends at the first byte above 0x0F (0xFF padding).
        // 0x10D, 0x10F and the bytes after 0x150 are unknown and never written. The Special Call "other side code" is not in
        // this block: the vendor software keeps it outside the radio blocks we know, so it is not supported.
        const val DT_BLOCK = 0x06; const val DT_ENTRY = 16; const val DT_ENTRIES = 16; const val DT_CHARS = "0123456789ABCD*#"
        const val DT_SELF_ID = 0x106; const val DT_SIDE_TONE = 0x105; const val DT_PAUSE = 0x10C
        const val DT_GROUP = 0x109; const val DT_SIGN = 0x10A; const val DT_ANSWER = 0x10B
        val DT_TEXT = listOf("ptt_id_up" to 0x110, "ptt_id_down" to 0x120, "stun_code" to 0x130, "kill_code" to 0x140)
        class DtNum(val key: String, val off: Int, val base: Int, val step: Int, val lo: Int, val hi: Int)
        val DT_NUM = listOf(DtNum("pre_carrier", 0x100, -450, 50, 15, 109), DtNum("first_digit", 0x101, 100, 50, 0, 18), DtNum("send_duration", 0x102, 80, 10, 0, 192),
            DtNum("send_interval", 0x103, 80, 10, 0, 192), DtNum("auto_reset", 0x104, 0, 1, 1, 255), DtNum("dial_min_duration", 0x10E, 25, 25, 0, 99))
        val DT_GROUP_NAMES: Map<Int, String> = mapOf(0xFF to "off") + "ABCD*#".withIndex().associate { (i, c) -> 0x0A + i to c.toString() }
        val DT_SIGN_NAMES: Map<Int, String> = "ABCD*#".withIndex().associate { (i, c) -> 0x0A + i to c.toString() }
        val DT_ANSWER_NAMES: Map<Int, String> = mapOf(0 to "off", 1 to "alert_tone", 2 to "alert_tone_and_ack")
        val DT_KEYS = listOf("side_tone", "pre_carrier", "first_digit", "send_duration", "send_interval", "auto_reset", "self_id") + DT_TEXT.map { it.first } +
            listOf("group_code", "interval_sign", "auto_answer", "ptt_id_pause", "dial_min_duration", "encode")
        // Two Tone (block 0x03; layout mapped offline against the vendor software, see docs/site/data-structures.md)
        const val TT_BLOCK = 0x03; const val TT_COUNT = 0x001; const val TT_FLAGS = 0x03F; const val TT_RESET = 0x040; const val TT_DEC = 0x041
        const val TT_ENC = 0x220; const val TT_ENC_SIZE = 40; const val TT_ENC_MAX = 32; const val TT_FREQ_LO = 2885; const val TT_FREQ_HI = 31068
        class TtTime(val key: String, val off: Int, val lo: Int, val hi: Int)
        val TT_TIME = listOf(TtTime("pre_carrier", 0x030, 0, 50), TtTime("first_tone", 0x031, 5, 40), TtTime("second_tone", 0x032, 5, 40),
            TtTime("long_tone", 0x033, 5, 100), TtTime("interval", 0x034, 0, 20), TtTime("polite_wait", 0x036, 0, 50))
        val TT_FREQ = listOf("freq_a" to 0x037, "freq_b" to 0x039, "freq_c" to 0x03B, "freq_d" to 0x03D)
        val TT_FORMATS: Map<Int, String> = mapOf(0xFF to "none", 0x3F to "long_d") +
            (0 until 4).flatMap { a -> (0 until 4).filter { it != a }.map { b -> ((a shl 4) or b) to ("ABCD"[a].toString() + "-" + "ABCD"[b]) } }.toMap()
        val TT_CALLS: Map<Int, String> = mapOf(0 to "none", 1 to "call_alert", 2 to "voice_call_alert", 3 to "select_call")
        val TT_REPLIES: Map<Int, String> = mapOf(0 to "no", 1 to "yes", 0xFF to "no")      // a radio pads an unused row with 0xFF
        val TT_TYPES: Map<Int, String> = mapOf(0 to "dual", 1 to "single", 0xFE to "dual")  // a radio marks dual tone with 0xFE
        val TT_KEYS = TT_TIME.map { it.key } + TT_FREQ.map { it.first } + listOf("idle_ack", "side_tone", "auto_reset", "decode", "encode")
        // Five Tone (the same block 0x03, from 0x730). Digit fields hold one symbol per byte (0-9 and A-F as 0 to 15) with 0xFF after the last.
        const val FT_SELF = 0x730; const val FT_STD = 0x735; const val FT_RESP = 0x736; const val FT_SELF_MAX = 5
        const val FT_MSG = 0x750; const val FT_MSG_N = 8; const val FT_MSG_SIZE = 16; const val FT_MSG_CODE = 2; const val FT_MSG_CODE_MAX = 12
        val FT_PTT = listOf("bot" to 0x7D0, "eot" to 0x7F0)                 // 16 digit bytes, then standard (+0x10) and tone length (+0x11)
        const val FT_PTT_MAX = 16
        const val FT_SC = 0x820; const val FT_SC_N = 32; const val FT_SC_SIZE = 0x30; const val FT_SC_OTHER_MAX = 5
        const val FT_SC_DATA = 0x10; const val FT_SC_DATA_MAX = 16; const val FT_SC_NAME = 0x20
        const val FT_SYMBOLS = "0123456789ABCDEF"
        val FT_STANDARDS: Map<Int, String> = mapOf(0 to "zvei1", 1 to "zvei2", 2 to "zvei3", 3 to "ccir1", 4 to "ccir2", 5 to "ccir3", 6 to "eea", 7 to "eia")
        val FT_RESPONSES: Map<Int, String> = mapOf(0 to "none", 1 to "alert_tone", 2 to "alert_tone_and_ack")
        val FT_FUNCS: Map<Int, String> = mapOf(0 to "squelch", 1 to "all_call", 2 to "emergency_alarm", 3 to "stun", 4 to "kill", 5 to "wake_up", 6 to "group_call")
        val FT_CALLS: Map<Int, String> = mapOf(0xFF to "off", 0 to "ani", 1 to "data")
        val FT_DELIMS: Map<Int, String> = mapOf(0 to "none") + "ABCDEF".mapIndexed { i, c -> (i + 1) to c.toString() }.toMap()
        class FtNum(val key: String, val off: Int, val dec: (Int) -> Int?, val enc: (Int) -> Int?, val what: String)
        val FT_NUMS = listOf(
            FtNum("pre_carrier", 0x73A, { b -> if (b in 15..109) (b - 9) * 50 else null }, { v -> if (v % 50 == 0 && v in 300..5000) v / 50 + 9 else null }, "300 to 5000 ms in steps of 50"),
            FtNum("auto_reset", 0x73B, { b -> if (b >= 1) b else null }, { v -> if (v in 1..255) v else null }, "1 to 255 seconds"),
            FtNum("delay_after_send", 0x73C, { b -> if (b >= 1) b * 10 else null }, { v -> if (v % 10 == 0 && v in 10..2550) v / 10 else null }, "10 to 2550 ms in steps of 10"),
            FtNum("ptt_id_pause", 0x73D, { b -> if (b == 0 || b in 5..75) b else null }, { v -> if (v == 0 || v in 5..75) v else null }, "0 (off) or 5 to 75 seconds"))
        val FT_TONE = FtNum("tone_long", 0, { b -> if (b in 3..10) b * 10 else null }, { v -> if (v % 10 == 0 && v in 30..100) v / 10 else null }, "30 to 100 ms in steps of 10")
        val FT_KEYS = listOf("self_id", "decode_standard", "decode_response") + FT_NUMS.map { it.key } + listOf("messages", "bot", "eot", "special_calls")
        val FT_MSG_KEYS = setOf("function", "response", "code")
        val FT_PTT_KEYS = setOf("id", "standard", "tone_long")
        val FT_SC_KEYS = setOf("call_type", "other_side_code", "delimiter", "standard", "tone_long", "data_code", "name")
        val AP_KEYS = listOf("send_interval", "fixed_beacon", "latitude", "latitude_dir", "longitude", "longitude_dir", "repeater_delay", "call_type", "upload_id", "report_channels")

        // One-key operation tables live in the settings block (spec: "One-Key Operation"). Analog Call (0x120) is left out:
        // the spec says its field order is unresolved. Padding bytes and anything not listed are never written.
        private val CALL_WAY = mapOf(0 to "off", 1 to "analog", 2 to "digital")
        private val DIGITAL_CALL = mapOf(0 to "off", 1 to "private", 2 to "group", 3 to "message", 4 to "call_alert", 5 to "radio_check", 6 to "remote_monitor", 7 to "active", 8 to "kill")
        private val OPERATE_MODE = mapOf(0 to "call", 1 to "menu")
        private val MENU_SELECT = mapOf(0 to "off", 1 to "sms", 2 to "new_sms", 3 to "shortcut_text", 4 to "inbox", 5 to "outbox", 6 to "contact_list", 7 to "manual_dial",
            8 to "call_log", 9 to "sent_call", 10 to "answered_call", 11 to "missed_call", 12 to "zone", 13 to "radio_setting")

        /** One field of a one-key table entry: its offset in the entry, size in bytes, and the enum (null = plain number). */
        class OkField(val key: String, val off: Int, val size: Int, val enum: Map<Int, String>?)
        class OkTable(val base: Int, val stride: Int, val count: Int, val fields: List<OkField>)
        val ANALOG_CALL_TYPE = mapOf(0 to "off", 1 to "dtmf", 2 to "two_tone", 3 to "five_tone")
        /** The analog call ID is 1-based into the DTMF codes (16), the Two Tone encode list (32) or the Five Tone special calls (32); 0 = none. */
        val ANALOG_CALL_ID_MAX = mapOf(0 to 0, 1 to 16, 2 to 32, 3 to 32)
        val ONE_KEY_TABLES: Map<String, OkTable> = linkedMapOf(
            "one_touch_call" to OkTable(0x200, 5, 5, listOf(OkField("call_type", 0, 1, CALL_WAY), OkField("call_object", 1, 2, null),
                OkField("digital_call_type", 3, 1, DIGITAL_CALL), OkField("sms", 4, 1, null))),
            "fun_plus" to OkTable(0x230, 7, 10, listOf(OkField("operate_mode", 0, 1, OPERATE_MODE), OkField("menu_select", 1, 1, MENU_SELECT),
                OkField("call_way", 3, 1, CALL_WAY), OkField("call_object", 4, 1, null), OkField("digital_call_type", 5, 1, DIGITAL_CALL), OkField("sms", 6, 1, null))),
            "analog_call" to OkTable(0x120, 2, 4, listOf(OkField("call_type", 0, 1, ANALOG_CALL_TYPE), OkField("call_id", 1, 1, null))))
        const val SCAN_MAX = 32
        const val SCAN_SLOTS = 15

        private val MODES = mapOf(0 to "analog", 1 to "digital", 2 to "fixed_analog", 3 to "fixed_digital")
        private val POWER = mapOf(0 to "low", 1 to "mid", 2 to "high")
        private val BANDWIDTH = mapOf(0 to "12.5k", 1 to "25k")
        private val APRS = mapOf(0 to "off", 1 to "digital", 2 to "analog")
        private val RXSQL = mapOf(0 to "carrier/ctc", 1 to "optional", 2 to "ctc&optional", 3 to "ctc|optional")
        private val STEP = mapOf(0 to "2.5k", 1 to "5k", 2 to "6.25k", 3 to "10k", 4 to "12.5k", 5 to "25k", 6 to "50k", 7 to "100k")
        // MDC1200 (called BDC1200 in the vendor menu): settings and contact table in block 0x06, next to DTMF
        const val MD_BLOCK = 0x06; const val MD_PERSONAL = 0xA20; const val MD_GROUP = 0xA22; const val MD_PRE = 0xA24; const val MD_FLAGS = 0xA25
        const val MD_SYNC = 0xA26; const val MD_RESET = 0xA27; const val MD_PAUSE = 0xA28
        const val MD_COUNT = 0xA90; const val MD_CONTACTS = 0xAA0; const val MD_CSIZE = 20; const val MD_CMAX = 64
        const val MD_PERSONAL_MAX = 0xDEEE; const val MD_GROUP_MAX = 0xEEE
        val MD_TYPES: Map<Int, String> = mapOf(0 to "private", 1 to "group", 2 to "all")
        const val AC_BLOCK = 0x06; const val AC_COUNT = 0x1FF; const val AC_BASE = 0x200; const val AC_SIZE = 32; const val AC_MAX = 64; const val AC_ID_MAX = 99999
        val AC_KEYS = listOf("contacts")
        // Digital emergency systems: block 0x10, 8 entries of 20 bytes from 0x000. The same block holds the analog emergency list (no editor
        // in the vendor software, layout unconfirmed) and the encryption keys (from 0x300): none of those bytes is ever read or written here.
        const val DE_BLOCK = 0x10; const val DE_BASE = 0x000; const val DE_SIZE = 20; const val DE_MAX = 8; const val DE_NAME = 10
        val DE_KEYS = listOf("systems")
        val DE_ALARM_TYPES = linkedMapOf(0 to "none", 1 to "only_whistle", 2 to "normal", 3 to "secret", 4 to "secret_with_voice", 5 to "alarm_whistle")
        val DE_ALARM_MODES = linkedMapOf(1 to "emergency_alarm", 2 to "alarm_call", 3 to "emergency_call")
        // Encryption keys (block 0x10 from 0x300): eight 44-byte entries, ID / name / type / 32 key bytes. A key is a secret: it is never part of a
        // decoded or exported document, only a fingerprint for AES keys, and a new key is written from a write-only "key" field.
        const val EK_BLOCK = 0x10; const val EK_BASE = 0x300; const val EK_SIZE = 0x2C; const val EK_MAX = 8; const val EK_NAME = 10; const val EK_KEY = 0x0C
        val EK_KEYS = listOf("keys")
        val EK_TYPES = linkedMapOf(0 to "none", 1 to "custom", 2 to "arc4", 3 to "aes128", 4 to "aes256")
        val EK_KEYLEN = linkedMapOf("custom" to 7, "arc4" to 5, "aes128" to 16, "aes256" to 32)         // bytes; a key is typed as twice as many hex digits
        private val EK_ALLOWED = setOf("name", "type", "has_key", "fingerprint", "slot", "key", "from")
        private val DE_FIELDS = listOf("name", "alarm_type", "alarm_mode", "revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration", "auto_emergency_call")
        val MD_KEYS = listOf("personal_id", "group_id", "ptt_beep_tone", "ptt_id_decode", "pre_carrier", "bit_sync_length", "auto_reset", "ptt_id_pause", "contacts")

        private val SIGNALING = mapOf(0 to "none", 1 to "dtmf", 2 to "two_tone", 3 to "five_tone", 4 to "mdc1200")
        private val PTTID = mapOf(0 to "off", 1 to "bot", 2 to "eot", 3 to "both")
        private val SLOT = mapOf(0 to "TS1", 1 to "TS2")
        private val CALLTYPE = mapOf(3 to "private", 4 to "group", 5 to "all")
        private val CALLTYPE_REV = CALLTYPE.entries.associate { it.value to it.key }

        private val COLOURS = mapOf(0 to "white", 1 to "black", 2 to "orange", 3 to "red", 4 to "yellow", 5 to "green", 6 to "cyan", 7 to "blue")
        private val POWER_ON = mapOf(0 to "picture", 1 to "message", 2 to "battery")
        private val APO = mapOf(0 to "off", 1 to "30min", 2 to "60min", 3 to "120min", 4 to "240min", 5 to "480min")
        private val GPSMODE = mapOf(0 to "gps", 1 to "bds", 2 to "gps+bds")
        private val SPEEDU = mapOf(0 to "kph", 1 to "mph", 2 to "kts")
        private val BUTTONS = listOf(
            "none", "power_select", "volt", "talkaround", "digital_encrypt", "call", "vox", "vfo_mem", "alarm",
            "one_touch_call_1", "one_touch_call_2", "one_touch_call_3", "one_touch_call_4", "one_touch_call_5",
            "sms", "csv_contacts", "zone_up", "zone_down", "scan", "record_switch", "previous_record",
            "next_record", "fm_radio", "fm_search", "gps_information", "monitor", "switch_main_channel",
            "lone_work", "keypad_lock", "nuisance_channel_delete", "tbst_send", "aprs_send", "channel_type",
            "display_mode", "ctc_scan", "ctc_setting", "silent_tone", "roaming", "sub_ptt",
            "analog_scramble_switch", "one_key_scan_freq", "flashlight", "man_down_alarm"
        ).withIndex().associate { it.index to it.value }

        private val SET_FIELDS = listOf(
            SetField("power_on_interface", 0x000, 0xFF, EnumK(POWER_ON), 0),
            SetField("allow_reset", 0x01D, 0x01, BoolK, 0),
            SetField("auto_power_off", 0x01E, 0xFF, EnumK(APO), 0),
            SetField("backlight_brightness", 0x030, 0xFF, IntK, 1),
            SetField("backlight_duration_raw", 0x031, 0xFF, IntK, 0),
            SetField("callsign_colour", 0x034, 0x0F, EnumK(COLOURS), 0),
            SetField("standby_text_colour", 0x035, 0x0F, EnumK(COLOURS), 0),
            SetField("menu_exit_time", 0x036, 0xFF, IntK, 0),
            SetField("channel_a_colour", 0x038, 0x0F, EnumK(COLOURS), 0),
            SetField("channel_b_colour", 0x039, 0x0F, EnumK(COLOURS), 0),
            SetField("zone_a_colour", 0x03A, 0x0F, EnumK(COLOURS), 0),
            SetField("zone_b_colour", 0x03B, 0x0F, EnumK(COLOURS), 0),
            SetField("gps_enabled", 0x040, 0x01, BoolK, 0),
            SetField("gps_distance_imperial", 0x040, 0x02, BoolK, 0),
            SetField("gps_mode", 0x040, 0x0C, EnumK(GPSMODE), 0),
            SetField("gps_speed_unit", 0x040, 0x30, EnumK(SPEEDU), 0),
            SetField("gps_display_dms", 0x040, 0x40, BoolK, 0),
            SetField("utc_offset", 0x041, 0xFF, IntK, -12),
            SetField("gps_report_interval_s", 0x042, 0xFF, IntK, 0),
            SetField("private_call_match", 0x060, 0x01, BoolK, 0),
            SetField("group_call_match", 0x060, 0x02, BoolK, 0),
            SetField("call_hold_time_s", 0x061, 0xFF, IntK, 0),
            SetField("active_retries", 0x063, 0xFF, IntK, 0),
            SetField("auto_key_lock", 0x085, 0x01, BoolK, 0),
            SetField("knob_lock", 0x085, 0x02, BoolK, 0),
            SetField("side_key_lock", 0x085, 0x04, BoolK, 0),
            SetField("auto_lock_delay_s", 0x086, 0xFF, IntK, 0),
            SetField("sk1_short", 0x087, 0xFF, EnumK(BUTTONS), 0),
            SetField("sk1_long", 0x088, 0xFF, EnumK(BUTTONS), 0),
            SetField("sk2_short", 0x089, 0xFF, EnumK(BUTTONS), 0),
            SetField("sk2_long", 0x08A, 0xFF, EnumK(BUTTONS), 0),
            SetField("p1_short", 0x08D, 0xFF, EnumK(BUTTONS), 0),
            SetField("p1_long", 0x08E, 0xFF, EnumK(BUTTONS), 0),
            SetField("p2_short", 0x08F, 0xFF, EnumK(BUTTONS), 0),
            SetField("p2_long", 0x090, 0xFF, EnumK(BUTTONS), 0),
            SetField("long_press_time", 0x093, 0xFF, IntK, 1),
        )
        private val SET_KEYS = SET_FIELDS.map { it.key }.toSet() + setOf("power_on_line1", "power_on_line2")
        private val SET_RANGE = mapOf(
            "backlight_brightness" to (1 to 6), "utc_offset" to (-12 to 13), "long_press_time" to (1 to 5),
            "menu_exit_time" to (1 to 30), "gps_report_interval_s" to (5 to 255), "auto_lock_delay_s" to (5 to 60),
            "call_hold_time_s" to (0 to 61), "active_retries" to (1 to 8))

        private val CH_FIELDS = listOf(
            ChField("forbid_tx", 0x18, 0x08, BoolK, null),
            ChField("power", 0x18, 0x06, EnumK(POWER), null),
            ChField("lone_worker", 0x18, 0x01, BoolK, null),
            ChField("bandwidth", 0x19, 0x80, EnumK(BANDWIDTH), null),
            ChField("scan_add", 0x19, 0x40, BoolK, null),
            ChField("scan_list", 0x19, 0x3C, IntK, null),
            ChField("forbid_talkaround", 0x1A, 0x80, BoolK, null),
            ChField("aprs_rx", 0x1A, 0x04, BoolK, null),
            ChField("emergency_indicator", 0x1B, 0x80, BoolK, null),
            ChField("emergency_ack", 0x1B, 0x40, BoolK, null),
            ChField("emergency_system", 0x1B, 0x1F, IntK, null),
            ChField("squelch", 0x1C, 0xF0, IntK, null),
            ChField("aprs_report", 0x1C, 0x0C, EnumK(APRS), null),
            ChField("rx_squelch_mode", 0x26, 0x70, EnumK(RXSQL), null),
            ChField("step", 0x27, 0xF0, EnumK(STEP), null),
            ChField("signaling", 0x27, 0x0F, EnumK(SIGNALING), null),
            ChField("ptt_id_type", 0x29, 0xF0, EnumK(PTTID), null),
            ChField("radio_id_index", 0x2B, 0xFF, IntK, null),
            ChField("vox", 0x1D, 0x80, BoolK, "analog"),
            ChField("scramble", 0x1D, 0x40, BoolK, "analog"),
            ChField("compander", 0x1D, 0x20, BoolK, "analog", listOf(0x25 to 0x20)),
            ChField("talkback", 0x1D, 0x10, BoolK, "analog"),
            ChField("ptt_id_display", 0x1F, 0x40, BoolK, "analog", listOf(0x26 to 0x80)),
            ChField("ptt_id", 0x1F, 0x3F, IntK, "analog"),
            ChField("encryption", 0x1D, 0x80, BoolK, "digital"),
            ChField("short_data_confirm", 0x1D, 0x40, BoolK, "digital"),
            ChField("tdma_direct", 0x1D, 0x20, BoolK, "digital"),
            ChField("timeslot", 0x1D, 0x10, EnumK(SLOT), "digital"),
            ChField("color_code", 0x1D, 0x0F, IntK, "digital"),
            ChField("private_confirm", 0x1F, 0x40, BoolK, "digital"),
            ChField("rx_group", 0x1F, 0x3F, IntK, "digital"),
            ChField("encryption_key", 0x2A, 0xFF, IntK, "digital"),
            ChField("aprs_report_channel", 0x20, 0xFF, IntK, "digital"),      // which of the 8 APRS report channels a digital channel reports on, 0-based
        )
        private val CH_KEYS = CH_FIELDS.map { it.key }.toSet()
        private val REF_KEYS = setOf("rx_group", "scan_list")
        private val CH_MAX = mapOf("aprs_report_channel" to 7)       // fields whose byte is wider than the values the vendor software offers
        val CH_ALLOWED: Set<String> = CH_KEYS + setOf("number", "name", "mode", "rx", "tx", "rx_tone", "tx_tone", "tx_contact")
        val SECTIONS = listOf("settings", "vfo", "one_key", "roaming", "aprs", "dtmf", "two_tone", "five_tone", "mdc1200", "analog_contacts", "digital_emergency", "encryption_keys", "radio_ids", "quick_messages", "talk_groups", "rx_groups", "scan_lists", "zones", "channels")

        /** What a one-key editor needs per field: its key and either its choices or its largest value. */
        class OneKeyFieldInfo(val key: String, val choices: List<String>?, val max: Int?)
        fun oneKeyFieldInfo(table: String): List<OneKeyFieldInfo> = ONE_KEY_TABLES.getValue(table).fields.map { f ->
            if (f.enum != null) OneKeyFieldInfo(f.key, f.enum.values.toList(), null) else OneKeyFieldInfo(f.key, null, if (f.size == 1) 255 else 65535)
        }

        /** Allowed values of an enumerated channel field (power, bandwidth, timeslot, ...), or null. */
        fun channelChoices(key: String): List<String>? =
            if (key == "mode") MODES.values.toList() else (CH_FIELDS.firstOrNull { it.key == key }?.kind as? EnumK)?.map?.values?.toList()

        /** Kind of a settings field: "bool", "enum" or "int" (null if unknown). */
        fun settingKind(key: String): String? = SET_FIELDS.firstOrNull { it.key == key }?.kind?.let {
            when (it) { is BoolK -> "bool"; is EnumK -> "enum"; is IntK -> "int" }
        } ?: if (key == "power_on_line1" || key == "power_on_line2") "text" else null

        fun settingChoices(key: String): List<String>? = (SET_FIELDS.firstOrNull { it.key == key }?.kind as? EnumK)?.map?.values?.toList()

        /** Inclusive displayed range of an integer setting. */
        fun settingRange(key: String): IntRange? {
            val f = SET_FIELDS.firstOrNull { it.key == key } ?: return null
            if (f.kind !is IntK) return null
            SET_RANGE[key]?.let { return it.first..it.second }
            return (0 + f.add)..((f.mask shr Codec.shiftOf(f.mask)) + f.add)
        }

        private fun family(modeRaw: Int) = if (modeRaw == 0 || modeRaw == 2) "analog" else "digital"
        private fun isDigitalMode(m: Any?) = m == "digital" || m == "fixed_digital"

        /** name for idx if it is unique among `names`, else idx. */
        private fun uniqueRef(names: Map<Int, String>, idx: Int): Any {
            val n = names[idx]
            if (!n.isNullOrEmpty() && names.values.count { it == n } == 1) return n
            return idx
        }

        /** Resolve a reference given as number or name; names are looked up in the pre-edit state first. */
        private fun resolveRef(v: Any?, names: Map<Int, String>, what: String, old: Map<Int, String>?): Int {
            asInt(v)?.let { return it }
            for (table in listOf(old ?: emptyMap(), names)) {
                val hits = table.filterValues { it == v }.keys
                if (hits.size == 1) return hits.first()
                if (hits.size > 1) throw PlanError("$what '$v': ambiguous name, use the number")
            }
            throw PlanError("$what '$v': no such name")
        }

        private fun le24(p: Page, o: Int) = p[o] or (p[o + 1] shl 8) or (p[o + 2] shl 16)
        private fun u16(p: Page, o: Int) = p[o] or (p[o + 1] shl 8)
        private fun le(v: Int, n: Int) = ByteArray(n) { (v shr (8 * it)).toByte() }
        private fun isBlank(p: Page, from: Int, len: Int) = (0 until len).all { p[from + it] == 0 || p[from + it] == 0xFF }
    }

    // names tables: "talk_groups" etc. plus "<name>_old" for the pre-edit state
    class Names(val tables: MutableMap<String, Map<Int, String>> = HashMap()) {
        operator fun get(k: String): Map<Int, String> = tables[k] ?: emptyMap()
        fun has(k: String) = tables.containsKey(k)
        fun old(k: String): Map<Int, String>? = tables[k + "_old"]
    }

    // ================================================================ channels
    fun channelCount(): Int {
        if (!img.has(CH_FIRST)) return 0
        val p = img.page(CH_FIRST)
        val n = p[0] or (p[1] shl 8)
        return if (n == 0xFFFF) 0 else n
    }

    private fun chLoc(n: Int): Pair<Int, Int> =
        if (n <= 84) CH_FIRST to (0x10 + (n - 1) * CH_SIZE)
        else (CH_FIRST + 1 + (n - 85) / 85) to (((n - 85) % 85) * CH_SIZE)

    internal fun chRec(n: Int, create: Boolean = false): Page {
        val (pid, off) = chLoc(n)
        if (pid > CH_LAST) throw PlanError("channel $n is out of range")
        return img.page(pid, create).sub(off, CH_SIZE)
    }

    private fun txcLoc(n: Int): Pair<Int, Int> = if (n <= 2047) TXC_A to ((n - 1) * 2) else TXC_B to ((n and 0x7FF) * 2)

    private fun txIndex(n: Int): Int {
        val (pid, off) = txcLoc(n)
        if (!img.has(pid)) return 0
        val p = img.page(pid)
        return ((p[off] shr 4) shl 8) or p[off + 1]
    }

    private fun decodeValue(raw: Int, kind: Kind): Any = when (kind) {
        is BoolK -> raw != 0
        is EnumK -> kind.map[raw] ?: raw
        is IntK -> raw
    }

    fun decodeChannel(rec: Page, n: Int = 0, names: Names = Names()): Doc {
        val modeRaw = rec[0x18] shr 4
        val fam = family(modeRaw)
        val d = LinkedHashMap<String, Any?>()
        d["number"] = n
        d["name"] = decodeStr(rec.bytes(0, 16))
        d["mode"] = MODES[modeRaw] ?: modeRaw
        d["rx"] = freqOrRaw(rec, 0x10)
        d["tx"] = freqOrRaw(rec, 0x14)
        d["rx_tone"] = Codec.decodeTone(rec.bytes(0x21, 2))
        d["tx_tone"] = Codec.decodeTone(rec.bytes(0x23, 2))
        for (f in CH_FIELDS) {
            if (f.family != null && f.family != fam) continue
            val raw = getBits(rec, f.off, f.mask)
            var v: Any? = decodeValue(raw, f.kind)
            if (f.key == "radio_id_index" && raw == 0xFF) v = null
            else if (f.key == "rx_group" && names.has("rx_groups")) v = if (raw != 0) uniqueRef(names["rx_groups"], raw) else 0
            else if (f.key == "scan_list" && names.has("scan_lists")) v = if (raw != 0) uniqueRef(names["scan_lists"], raw) else 0
            d[f.key] = v
        }
        return d
    }

    // ================================================================ VFO A / VFO B
    // Two ordinary 48-byte channel records at the end of block 0x41, the "vfo" section of export()/apply(). The VFO
    // talk group lives in block 0x43 and is left alone (the protocol notes call it read-only); a VFO has no name.
    private fun vfoRec(which: String): Page {
        val o = VFO_OFFSETS[which] ?: throw PlanError("unknown VFO '$which': use 'a' or 'b'")
        if (!img.has(VFO_PAGE)) throw PlanError("this image has no VFO block (0x${"%02X".format(VFO_PAGE)})")
        if (channelCount() > VFO_MAX_CHANNELS) throw PlanError("the channel list reaches the VFO records: refusing to touch them")
        return img.page(VFO_PAGE).sub(o, CH_SIZE)
    }

    /** {"a": {...}, "b": {...}} in the channel field vocabulary, without number, name or tx_contact. Empty without block 0x41. */
    fun decodeVfo(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(VFO_PAGE)) return out
        val names = names()
        for (w in VFO_OFFSETS.keys) {
            val d = decodeChannel(Page(vfoRec(w).bytes(), 0, CH_SIZE), 0, names)
            d.remove("number"); d.remove("name")
            out[w] = d
        }
        return out
    }

    fun applyVfo(vfo: Map<String, Any?>) {
        val extra = vfo.keys - VFO_OFFSETS.keys
        if (extra.isNotEmpty()) throw PlanError("unknown VFO key(s): ${extra.sorted()}")
        val names = names()
        val saved = VFO_OFFSETS.keys.associateWith { vfoRec(it).bytes() }
        try {
            for ((w, v) in vfo) {
                var d = LinkedHashMap(v.obj())
                d.remove("number")
                if ("tx_contact" in d) throw PlanError("the VFO talk group is not editable (the protocol notes call it read-only)")
                if ("name" in d) throw PlanError("a VFO has no name")
                val rec = vfoRec(w)
                val cur = decodeChannel(Page(rec.bytes(), 0, CH_SIZE), 0, names)
                if (d.containsKey("mode") && d["mode"] != cur["mode"]) {
                    // Switching analog <-> digital redefines some fields. Values that just repeat what the VFO had
                    // (an edited export carries all of them) are ignored; a real change to a field the new mode
                    // does not have is still refused by applyChannel.
                    d = LinkedHashMap(d.filter { (k, x) -> k == "mode" || k !in cur || !numEq(x, cur[k]) })
                }
                applyChannel(rec, d, "VFO ${w.uppercase()}", names)
            }
        } catch (e: Exception) {
            for ((w, b) in saved) vfoRec(w).put(0, b)           // a refused edit changes nothing, not even part of it
            throw e
        }
    }

    // ================================================================ one-key operation (One Touch Call, Fun+)
    /** {"one_touch_call": [5 entries], "fun_plus": [10 entries]}; empty when the image has no settings block. */
    fun decodeOneKey(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(SET_BLOCK)) return out
        val p = img.page(SET_BLOCK)
        for ((name, t) in ONE_KEY_TABLES) {
            val rows = ArrayList<Any?>()
            for (i in 0 until t.count) {
                val o = t.base + i * t.stride
                val d = LinkedHashMap<String, Any?>()
                d["index"] = i + 1
                for (f in t.fields) {
                    var raw = 0
                    for (b in f.size - 1 downTo 0) raw = (raw shl 8) or p[o + f.off + b]
                    d[f.key] = f.enum?.get(raw) ?: raw
                }
                rows.add(d)
            }
            out[name] = rows
        }
        return out
    }

    fun applyOneKey(doc: Map<String, Any?>) {
        val extra = doc.keys - ONE_KEY_TABLES.keys
        if (extra.isNotEmpty()) throw PlanError("unknown one-key table(s): ${extra.sorted()}")
        if (doc.isEmpty()) return
        if (!img.has(SET_BLOCK)) throw PlanError("this image has no settings block (0x${"%02X".format(SET_BLOCK)})")
        val p = img.page(SET_BLOCK)
        val saved = p.bytes()
        try {
            for ((name, rowsAny) in doc) {
                val t = ONE_KEY_TABLES.getValue(name)
                val rows = rowsAny as? List<*>
                if (rows == null || rows.size != t.count) throw PlanError("$name needs exactly ${t.count} entries")
                for ((i, rowAny) in rows.withIndex()) {
                    val row = rowAny.obj()
                    if (row.containsKey("index") && asInt(row["index"]) != i + 1) throw PlanError("$name: entry ${i + 1} has index ${Json.write(row["index"])}: keep entries in order")
                    val bad = row.keys - t.fields.map { it.key }.toSet() - "index"
                    if (bad.isNotEmpty()) throw PlanError("$name ${i + 1}: unknown field(s) ${bad.sorted()}")
                    val o = t.base + i * t.stride
                    val before = p.bytes(o, t.stride)
                    for (f in t.fields) {
                        if (!row.containsKey(f.key)) continue
                        val v = row[f.key]
                        val raw: Int = if (f.enum != null) {
                            (if (isInt(v) && asInt(v) in f.enum) asInt(v) else f.enum.entries.firstOrNull { it.value == v }?.key)
                                ?: throw PlanError("$name ${i + 1}: '${f.key}' must be one of ${f.enum.values.toList()}, got ${Json.write(v)}")
                        } else {
                            val n = asInt(v)
                            val max = if (f.size == 1) 255 else 65535
                            if (n == null || n < 0 || n > max) throw PlanError("$name ${i + 1}: '${f.key}' must be a whole number from 0 to $max")
                            n
                        }
                        for (b in 0 until f.size) {                               // touch only what changed, little-endian
                            val byte = (raw shr (8 * b)) and 0xFF
                            if (p[o + f.off + b] != byte) p[o + f.off + b] = byte
                        }
                    }
                    if (name == "analog_call" && !p.bytes(o, t.stride).contentEquals(before)) {
                        val ctype = p[o]; val cid = p[o + 1]
                        val mx = ANALOG_CALL_ID_MAX[ctype]
                        if (mx == null) { /* a type the vendor software cannot make: nothing to check against */ }
                        else if (ctype == 0 && cid != 0) throw PlanError("analog_call ${i + 1}: 'call_id' must be 0 when the call type is off")
                        else if (cid > mx) throw PlanError("analog_call ${i + 1}: 'call_id' must be 0 to $mx for call type ${ANALOG_CALL_TYPE[ctype]}")
                    }
                }
            }
        } catch (e: Exception) {
            p.put(0, saved)                                     // a refused edit changes nothing, not even part of it
            throw e
        }
    }

    private fun freqOrRaw(rec: Page, off: Int): Any? = try {
        Codec.decodeFreq(rec.bytes(off, 4))
    } catch (e: CodecError) {
        "raw:" + Codec.hex(rec.bytes(off, 4))
    }

    fun decodeChannels(names: Names = Names()): MutableList<Any?> {
        val out = ArrayList<Any?>()
        for (n in 1..channelCount()) {
            val d = decodeChannel(chRec(n), n, names)
            if (img.has(TXC_A) || img.has(TXC_B)) {
                if (isDigitalMode(d["mode"])) {
                    val idx = txIndex(n)
                    d["tx_contact"] = if (idx != 0) uniqueRef(names["talk_groups"], idx) else 0
                }
            }
            out.add(d)
        }
        return out
    }

    private fun freqChanged(new: Any?, cur: Any?): Boolean = !numEq(new, cur)

    private fun applyChannel(rec: Page, d: Map<String, Any?>, n: Any, names: Names) {
        var cur = decodeChannel(rec, 0, names)
        val unknown = d.keys - CH_ALLOWED
        if (unknown.isNotEmpty()) throw PlanError("channel $n: unknown field(s) ${unknown.sorted()}")
        // mode first: it redefines bytes 0x1D / 0x1F
        if (d.containsKey("mode") && d["mode"] != cur["mode"]) {
            val m = d["mode"]
            val raw = MODES.entries.firstOrNull { it.value == m }?.key ?: asInt(m)?.takeIf { it in MODES }
            if (raw == null || raw !in MODES) throw PlanError("channel $n: bad mode '$m'")
            if (family(raw) != family(rec[0x18] shr 4)) {
                rec[0x1D] = 0
                rec[0x1F] = rec[0x1F] and 0x80
                if (family(raw) == "digital") rec[0x1D] = 0x01          // color code 1, TS1
            }
            rec[0x18] = (rec[0x18] and 0x0F) or (raw shl 4)
            cur = decodeChannel(rec, 0, names)
        }
        val fam = family(rec[0x18] shr 4)
        if (d.containsKey("name") && d["name"] != cur["name"]) {
            val nm = d["name"] as? String ?: throw PlanError("channel $n: name must be text")
            checkAscii(nm, 16, "channel $n name")
            rec.put(0, encodeStr(nm, 16, 0x00, terminate = false))
        }
        for ((k, off) in listOf("rx" to 0x10, "tx" to 0x14)) {
            if (d.containsKey(k) && freqChanged(d[k], cur[k])) {
                val v = d[k]
                if (v is String && v.startsWith("raw:")) rec.put(off, Codec.unhex(v.substring(4)))
                else rec.put(off, Codec.encodeFreq(v))
            }
        }
        for ((k, off) in listOf("rx_tone" to 0x21, "tx_tone" to 0x23)) {
            if (d.containsKey(k) && d[k] != cur[k]) rec.put(off, Codec.encodeTone(d[k]))
        }
        for (f in CH_FIELDS) {
            if (!d.containsKey(f.key)) continue
            if (f.family != null && f.family != fam) {
                val x = d[f.key]
                if (!(x == null || x == false || (isInt(x) && (x as Number).toLong() == 0L)))
                    throw PlanError("channel $n: '${f.key}' only applies to ${f.family} channels")
                continue
            }
            var v = d[f.key]
            if (f.key in REF_KEYS && !isInt(v)) {
                val tkey = if (f.key == "rx_group") "rx_groups" else "scan_lists"
                v = resolveRef(v, names[tkey], "channel $n ${f.key}", names.old(tkey))
            }
            if (f.kind is BoolK && v !is Boolean) throw PlanError("channel $n: '${f.key}' must be true/false")
            if (same(v, cur[f.key])) continue
            val raw: Int = when {
                f.key == "radio_id_index" && v == null -> 0xFF
                f.kind is BoolK -> if (v as Boolean) 1 else 0
                f.kind is EnumK -> {
                    val iv = asInt(v)
                    if (iv != null && iv in f.kind.map) iv else (v as? String)?.let { f.kind.rev[it] } ?: throw PlanError(
                        "channel $n: '${f.key}' must be one of ${f.kind.map.values.toList()}, got ${repr(v)}")
                }
                else -> (asInt(v) ?: throw PlanError("channel $n: '${f.key}' must be an integer")).also {
                    val mx = CH_MAX[f.key]; if (mx != null && it !in 0..mx) throw PlanError("channel $n: '${f.key}' must be 0 to $mx")
                }
            }
            try {
                setBits(rec, f.off, f.mask, raw)
                for ((doff, dmask) in f.dups) setBits(rec, doff, dmask, raw)
            } catch (e: CodecError) {
                throw PlanError("channel $n: '${f.key}': ${e.message}")
            }
        }
    }

    private fun repr(v: Any?) = if (v is String) "'$v'" else v.toString()

    fun applyChannels(chans: List<Any?>, names: Names) {
        if (chans.size > MAX_CHANNELS) throw PlanError("too many channels (${chans.size} > $MAX_CHANNELS)")
        val old = channelCount()
        for ((i0, c) in chans.withIndex()) {
            val i = i0 + 1
            val num = c.obj()["number"]
            if (c.obj().containsKey("number") && !(isInt(num) && asInt(num) == i))
                throw PlanError("channel list position $i has number $num: renumbering is not supported " +
                    "(zones/scan lists refer to channels by number). Keep numbers equal to list position.")
        }
        for ((i0, c) in chans.withIndex()) {
            val i = i0 + 1
            val d = LinkedHashMap(c.obj())
            val txC = d.remove("tx_contact")
            val rec: Page
            if (i > old) {                                  // new channel: clone previous record as template
                rec = chRec(i, create = true)
                if (i > 1) rec.put(0, chRec(i - 1).bytes()) else { rec.fill(0, CH_SIZE, 0); rec[0x18] = 0 }
                if (!d.containsKey("name") || !d.containsKey("rx")) throw PlanError("new channel $i needs at least 'name' and 'rx'")
                if (!d.containsKey("tx")) d["tx"] = d["rx"]
            } else rec = chRec(i)
            val famBefore = family(rec[0x18] shr 4)
            applyChannel(rec, d, i, names)
            applyTxContact(i, rec, txC, names, isNew = i > old, modeChanged = family(rec[0x18] shr 4) != famBefore)
        }
        for (i in chans.size + 1..old) chRec(i).fill(0, CH_SIZE, 0xFF)      // removed channels
        if (chans.size != old) {
            val p = img.page(CH_FIRST, create = true)
            p[0] = chans.size and 0xFF
            p[1] = chans.size shr 8
        }
    }

    /** Update the per-channel TX contact entry (blocks 0x42/0x43), only when the index or the analog/digital flag changes. */
    private fun applyTxContact(n: Int, rec: Page, value: Any?, names: Names, isNew: Boolean, modeChanged: Boolean) {
        val digital = family(rec[0x18] shr 4) == "digital"
        val (pid, off) = txcLoc(n)
        val have = img.has(pid)
        val curIdx = if (have) txIndex(n) else 0
        val idx: Int
        if (value == null) {
            if (!isNew && !modeChanged) return
            idx = if (!isNew) curIdx else 0
        } else if (isInt(value) && asInt(value) == 0) {
            idx = 0
        } else {
            idx = resolveRef(value, names["talk_groups"], "channel $n tx_contact", names.old("talk_groups"))
        }
        if (idx !in 0..4095) throw PlanError("channel $n: tx_contact $idx out of range")
        if (have && idx == curIdx && !(isNew || modeChanged)) return
        val p = img.page(pid, create = true)
        val b0 = (p[off] and 0x0E) or ((idx shr 8) shl 4) or (if (digital) 1 else 0)
        val b1 = idx and 0xFF
        if (p[off] != b0 || p[off + 1] != b1) { p[off] = b0; p[off + 1] = b1 }
    }

    // ============================================================== talk groups
    /** (entry_start, field_base) for 1-based talk group n in block 0x44. */
    private fun tgFb(n: Int): Int = if (n == 1) 1 else 25 + (n - 2) * 24

    private fun tgMax(): Int {
        var n = 1
        while (true) {
            if (tgFb(n + 1) + 24 > 0xFFE) return n
            n++
        }
    }

    fun decodeTalkGroups(): MutableList<Any?> {
        if (!img.has(TG_BLOCK)) return ArrayList()
        val p = img.page(TG_BLOCK)
        val out = ArrayList<Any?>()
        for (n in 1..tgMax()) {
            val fb = tgFb(n)
            if (p[fb + 1] == 0x00 || p[fb + 1] == 0xFF) continue
            val ct = p[fb + 0x15]
            out.add(linkedMapOf<String, Any?>("index" to n, "name" to decodeStr(p.bytes(fb + 1, 16)),
                "id" to le24(p, fb + 0x12), "type" to (CALLTYPE[ct] ?: ct)))
        }
        return out
    }

    fun applyTalkGroups(tgs: List<Any?>) {
        if (tgs.isEmpty() && !img.has(TG_BLOCK)) return
        val p = img.page(TG_BLOCK, create = true)
        val cur = decodeTalkGroups().associate { asInt(it.obj()["index"])!! to it.obj() }
        val want = sortedMapOf<Int, Map<String, Any?>>()
        var nxt = (cur.keys.maxOrNull() ?: 0) + 1
        for (x in tgs) {
            val t = x.obj()
            var idx = asInt(t["index"])
            if (idx == null) { idx = nxt; nxt++ }
            if (idx !in 1..tgMax()) throw PlanError("talk group index $idx out of range (1..${tgMax()}; only block 0x44 is supported)")
            if (idx in want) throw PlanError("duplicate talk group index $idx")
            val bad = t.keys - setOf("index", "name", "id", "type")
            if (bad.isNotEmpty()) throw PlanError("talk group $idx: unknown field(s) ${bad.sorted()}")
            want[idx] = t
        }
        for (idx in (cur.keys + want.keys).toSortedSet()) {
            val fb = tgFb(idx)
            if (idx !in want) { p.fill(fb, 24, 0); continue }                      // delete
            val t = want.getValue(idx)
            val c: Map<String, Any?>
            if (idx !in cur) { p.fill(fb, 24, 0); c = mapOf("name" to null, "id" to null, "type" to null) } else c = cur.getValue(idx)
            if (t["name"] != c["name"]) {
                val nm = t["name"] as? String
                if (nm.isNullOrEmpty()) throw PlanError("talk group $idx needs a name")
                checkAscii(nm, 16, "talk group $idx name")
                p.put(fb + 1, encodeStr(nm, 16, 0x00, terminate = false))
            }
            if (!same(t["id"], c["id"])) {
                val v = asInt(t["id"])
                if (v == null || v !in 0..0xFFFFFF) throw PlanError("talk group $idx: id must be 0..16777215")
                p.put(fb + 0x12, le(v, 3))
            }
            if (t["type"] != c["type"]) {
                val v = if (t.containsKey("type")) t["type"] else "group"
                val raw = (v as? String)?.let { CALLTYPE_REV[it] } ?: asInt(v)?.takeIf { it in CALLTYPE }
                    ?: throw PlanError("talk group $idx: type must be one of ${CALLTYPE.values.toList()}")
                p[fb + 0x15] = raw
            }
        }
    }

    // =============================================================== radio ids
    // ================================================================ quick text messages
    private fun qtSlot(n: Int) = n * 0x81 - 0x71      // offset of the status byte of 1-based slot n; 128 text bytes follow

    /** The canned messages in slot order: [{"index": 1, "text": "..."}]. */
    fun decodeQuickMessages(): MutableList<Any?> {
        if (!img.has(QT_BLOCK)) return ArrayList()
        val p = img.page(QT_BLOCK)
        val n = if (p[0] != 0xFF) p[0] else 0
        val out = ArrayList<Any?>()
        for (i in 1..minOf(n, QT_MAX)) {
            val o = qtSlot(i)
            val text = decodeStr(p.bytes(o + 1, 0x80))
            if (text.isNotEmpty()) out.add(linkedMapOf<String, Any?>("index" to i, "text" to text))
        }
        return out
    }

    /** Replace the message list. Slots must be 1..N with no gaps; only changed slots are rewritten. */
    fun applyQuickMessages(msgs: List<Any?>) {
        val want = sortedMapOf<Int, String>()
        for (x in msgs) {
            val m = x.obj()
            if ((m.keys - setOf("index", "text")).isNotEmpty()) throw PlanError("quick message: unknown field(s)")
            val idx = asInt(m["index"])
            if (idx == null || idx !in 1..QT_MAX) throw PlanError("quick message slot must be 1..$QT_MAX")
            if (idx in want) throw PlanError("duplicate quick message slot $idx")
            val text = m["text"] as? String
            if (text == null || text.trim().isEmpty()) throw PlanError("quick message $idx: text must not be empty")
            checkAscii(text, QT_MAXLEN, "quick message $idx")
            if (text != text.trim()) throw PlanError("quick message $idx: leading or trailing spaces are not kept by the radio")
            want[idx] = text
        }
        val n = want.size
        if (want.keys.toList() != (1..n).toList()) throw PlanError("quick messages must fill slots 1..N with no gaps")
        if (n == 0 && !img.has(QT_BLOCK)) return
        val p = img.page(QT_BLOCK, create = true)
        val cur = decodeQuickMessages().associate { asInt(it.obj()["index"])!! to (it.obj()["text"] as String) }
        for (i in 1..QT_MAX) {
            val o = qtSlot(i)
            val text = want[i]
            if (text != null) {
                if (cur[i] != text) {
                    val raw = text.toByteArray(Charsets.US_ASCII)
                    p[o] = raw.size                          // the status byte is the character count
                    p.fill(o + 1, 0x80, 0)
                    p.put(o + 1, raw)
                }
            } else if (!isBlank(p, o, 0x81)) {
                p.fill(o, 0x81, 0)                           // a removed message, or one hidden past the count
            }
        }
        if (p[0] != n) p[0] = n
    }

    fun decodeRadioIds(): MutableList<Any?> {
        if (!img.has(RID_BLOCK)) return ArrayList()
        val p = img.page(RID_BLOCK)
        val n = if (p[0] != 0xFF) p[0] else 0
        val out = ArrayList<Any?>()
        for (i in 0 until minOf(n, 250)) {
            val o = 0x10 + i * 16
            if (isBlank(p, o, 16)) continue
            out.add(linkedMapOf<String, Any?>("index" to i + 1, "id" to le24(p, o), "name" to decodeStr(p.bytes(o + 3, 12))))
        }
        return out
    }

    fun applyRadioIds(rids: List<Any?>) {
        if (rids.isEmpty() && !img.has(RID_BLOCK)) return
        val p = img.page(RID_BLOCK, create = true)
        val cur = decodeRadioIds().associate { asInt(it.obj()["index"])!! to it.obj() }
        val want = sortedMapOf<Int, Map<String, Any?>>()
        for (x in rids) {
            val r = x.obj()
            val given = asInt(r["index"])
            val idx = if (given != null && given != 0) given else (want.keys.maxOrNull() ?: (cur.keys.maxOrNull() ?: 0)) + 1
            if (idx !in 1..250) throw PlanError("radio id index $idx out of range")
            if (idx in want) throw PlanError("duplicate radio id index $idx")
            if ((r.keys - setOf("index", "id", "name")).isNotEmpty()) throw PlanError("radio id $idx: unknown field(s)")
            want[idx] = r
        }
        for (idx in (cur.keys + want.keys).toSortedSet()) {
            val o = 0x10 + (idx - 1) * 16
            if (idx !in want) { p.fill(o, 16, 0); continue }
            val r = want.getValue(idx)
            val c: Map<String, Any?> = cur[idx] ?: mapOf("id" to null, "name" to null)
            if (idx !in cur) p.fill(o, 16, 0)
            if (!same(r["id"], c["id"])) {
                val v = asInt(r["id"])
                if (v == null || v !in 0..0xFFFFFF) throw PlanError("radio id $idx: id must be 0..16777215")
                p.put(o, le(v, 3))
            }
            if (r["name"] != c["name"]) {
                val nm = (r["name"] as? String) ?: ""
                checkAscii(nm, 11, "radio id $idx name")
                p.put(o + 3, encodeStr(nm, 12, 0x00))
            }
        }
        val top = want.keys.maxOrNull() ?: 0
        if (p[0] != top && (top != 0 || (p[0] != 0 && p[0] != 0xFF))) p[0] = top
    }

    // ================================================================ roaming zones and channels
    private fun roamFreq(b: ByteArray): Any? = try { Codec.decodeFreq(b) } catch (e: CodecError) { "raw:" + Codec.hex(b) }

    /** {"auto_roaming", "timer", "zone", "channels": [...], "zones": [...]}; missing blocks decode as an empty setup. */
    fun decodeRoaming(): Doc {
        val out = LinkedHashMap<String, Any?>()
        val z = if (img.has(RZ_BLOCK)) img.page(RZ_BLOCK) else null
        val c = if (img.has(RC_BLOCK)) img.page(RC_BLOCK) else null
        out["auto_roaming"] = if (z != null && z[1] != 0xFF) (z[1] and 1) != 0 else false
        out["timer"] = z?.get(2) ?: ROAM_TIMER_MIN
        out["zone"] = z?.get(3) ?: 1
        val chans = ArrayList<Any?>()
        val zones = ArrayList<Any?>()
        if (c != null) {
            val n = if (c[RC_COUNT_AT] != 0xFF) c[RC_COUNT_AT] else 0
            for (i in 0 until minOf(n, RC_MAX)) {
                val o = i * RC_STRIDE
                chans.add(linkedMapOf<String, Any?>("index" to i + 1, "name" to decodeStr(c.bytes(o, 16)),
                    "rx" to roamFreq(c.bytes(o + 16, 4)), "tx" to roamFreq(c.bytes(o + 20, 4)),
                    "color_code" to c[o + 24], "slot" to c[o + 25] + 1))
            }
        }
        if (z != null) {
            val n = if (z[0] != 0xFF) z[0] else 0
            for (i in 0 until minOf(n, RZ_MAX)) {
                val o = RZ_HDR + i * RZ_STRIDE
                val cnt = minOf(z[o + 16], RZ_MEMBERS)
                zones.add(linkedMapOf<String, Any?>("index" to i + 1, "name" to decodeStr(z.bytes(o, 16)),
                    "channels" to ArrayList<Any?>((0 until cnt).map { z[o + 17 + it] })))
            }
        }
        out["channels"] = chans
        out["zones"] = zones
        return out
    }

    private fun roamSame(a: Any?, b: Any?): Boolean = (a is Boolean) == (b is Boolean) && same(a, b)

    /** Make the roaming configuration equal `roam`; only changed fields are written. All checks run on private copies. */
    fun applyRoaming(roam: Map<String, Any?>) {
        if ((roam.keys - setOf("auto_roaming", "timer", "zone", "channels", "zones")).isNotEmpty()) throw PlanError("roaming: unknown field(s)")
        val cur = decodeRoaming()
        val curCh = cur["channels"].arr()
        val curZn = cur["zones"].arr()
        val chans = if ("channels" in roam) roam["channels"].arr() else curCh
        val zones = if ("zones" in roam) roam["zones"].arr() else curZn
        val auto = if ("auto_roaming" in roam) roam["auto_roaming"] else cur["auto_roaming"]
        val timer = if ("timer" in roam) roam["timer"] else cur["timer"]
        val sel = if ("zone" in roam) roam["zone"] else cur["zone"]
        if (chans.size > RC_MAX) throw PlanError("too many roaming channels (${chans.size} > $RC_MAX)")
        if (zones.size > RZ_MAX) throw PlanError("too many roaming zones (${zones.size} > $RZ_MAX)")
        if (auto !is Boolean) throw PlanError("roaming: auto_roaming must be true or false")
        if ((!isInt(timer) || asInt(timer) !in ROAM_TIMER_MIN..ROAM_TIMER_MAX) && !roamSame(timer, cur["timer"]))
            throw PlanError("roaming: timer must be $ROAM_TIMER_MIN..$ROAM_TIMER_MAX minutes")
        if (!isInt(sel)) throw PlanError("roaming: zone must be a number")
        val selN = asInt(sel) ?: throw PlanError("roaming: zone must be a number")
        if (zones.isNotEmpty() && (selN != cur["zone"] || zones.size != curZn.size) && selN !in 1..zones.size)
            throw PlanError("roaming: the selected zone must be 1..${zones.size}")
        if (chans.isEmpty() && zones.isEmpty() && !img.has(RZ_BLOCK) && !img.has(RC_BLOCK)) return
        val zp = Page(ByteArray(Image.PAGE), 0, Image.PAGE)
        val cp = Page(ByteArray(Image.PAGE), 0, Image.PAGE)
        for ((pid, buf) in listOf(RZ_BLOCK to zp, RC_BLOCK to cp)) {
            if (img.has(pid)) buf.put(0, img.page(pid).bytes()) else buf[0xFFF] = pid
        }
        // channels
        for ((k, x) in chans.withIndex()) {
            val i = k + 1
            val ch = x as? Map<*, *> ?: throw PlanError("roaming channel $i: unknown field(s)")
            if ((ch.keys - setOf("index", "name", "rx", "tx", "color_code", "slot")).isNotEmpty()) throw PlanError("roaming channel $i: unknown field(s)")
            if (ch.containsKey("index") && asInt(ch["index"]) != i)
                throw PlanError("roaming channel list position $i has index ${ch["index"]}; keep indexes equal to list position")
            val old = if (i <= curCh.size) curCh[i - 1].obj() else null
            if (old == null && (!ch.containsKey("name") || !ch.containsKey("rx"))) throw PlanError("new roaming channel $i needs at least 'name' and 'rx'")
            val wName = if (ch.containsKey("name")) ch["name"] else old?.get("name")
            val wRx = if (ch.containsKey("rx")) ch["rx"] else old?.get("rx")
            val wTx = if (ch.containsKey("tx")) ch["tx"] else if (old != null) old["tx"] else ch["rx"]
            val wCc = if (ch.containsKey("color_code")) ch["color_code"] else old?.get("color_code") ?: 0
            val wSlot = if (ch.containsKey("slot")) ch["slot"] else old?.get("slot") ?: 1
            val o = k * RC_STRIDE
            if (old == null) cp.fill(o, RC_STRIDE, 0)
            if (old == null || wName != old["name"]) {
                if (wName !is String || wName.isEmpty()) throw PlanError("roaming channel $i needs a name")
                try { cp.put(o, Codec.encodeStr(wName, 16, 0x00, false)) } catch (e: CodecError) { throw PlanError("roaming channel $i: ${e.message}") }
            }
            for ((key, v, off) in listOf(Triple("rx", wRx, 16), Triple("tx", wTx, 20))) {
                if (old == null || !numEq(v, old[key])) {
                    if (!(v is Int || v is Long || v is Double)) throw PlanError("roaming channel $i: $key must be a frequency in MHz")
                    try { cp.put(o + off, Codec.encodeFreq(v)) } catch (e: CodecError) { throw PlanError("roaming channel $i: ${e.message}") }
                }
            }
            if (old == null || !roamSame(wCc, old["color_code"])) {
                if (!isInt(wCc) || asInt(wCc) !in 0..15) throw PlanError("roaming channel $i: colour code must be 0..15")
                cp[o + 24] = asInt(wCc)!!
            }
            if (old == null || !roamSame(wSlot, old["slot"])) {
                if (!isInt(wSlot) || asInt(wSlot) !in 1..2) throw PlanError("roaming channel $i: slot must be 1 or 2")
                cp[o + 25] = asInt(wSlot)!! - 1
            }
        }
        for (i in chans.size until curCh.size) cp.fill(i * RC_STRIDE, RC_STRIDE, 0)
        if (chans.size != curCh.size) cp[RC_COUNT_AT] = chans.size
        // zones
        for ((k, x) in zones.withIndex()) {
            val i = k + 1
            val zn = x as? Map<*, *> ?: throw PlanError("roaming zone $i: unknown field(s)")
            if ((zn.keys - setOf("index", "name", "channels")).isNotEmpty()) throw PlanError("roaming zone $i: unknown field(s)")
            if (zn.containsKey("index") && asInt(zn["index"]) != i)
                throw PlanError("roaming zone list position $i has index ${zn["index"]}; keep indexes equal to list position")
            val old = if (i <= curZn.size) curZn[i - 1].obj() else null
            val name = if (zn.containsKey("name")) zn["name"] else old?.get("name")
            val mem: Any? = if (zn.containsKey("channels")) zn["channels"] else if (old != null) old["channels"] else ArrayList<Any?>()
            val o = RZ_HDR + k * RZ_STRIDE
            if (old == null) zp.fill(o, RZ_STRIDE, 0)
            if (old == null || name != old["name"]) {
                if (name !is String || name.isEmpty()) throw PlanError("roaming zone $i needs a name")
                try { zp.put(o, Codec.encodeStr(name, 16, 0x00, false)) } catch (e: CodecError) { throw PlanError("roaming zone $i: ${e.message}") }
            }
            val changed = old == null || !same(mem, old["channels"])
            if (changed || chans.size != curCh.size) {
                val list = mem as? List<*> ?: throw PlanError("roaming zone $i: at most $RZ_MEMBERS channels")
                if (list.size > RZ_MEMBERS) throw PlanError("roaming zone $i: at most $RZ_MEMBERS channels")
                if (list.any { !isInt(it) || asInt(it) !in 1..chans.size }) throw PlanError("roaming zone $i: members must be roaming channel numbers 1..${chans.size}")
                if (list.map { asInt(it) }.toSet().size != list.size) throw PlanError("roaming zone $i: a channel can only be listed once")
                if (changed) {
                    zp[o + 16] = list.size
                    zp.fill(o + 17, RZ_MEMBERS, 0xFF)
                    zp.put(o + 17, ByteArray(list.size) { asInt(list[it])!!.toByte() })
                }
            }
        }
        for (i in zones.size until curZn.size) zp.fill(RZ_HDR + i * RZ_STRIDE, RZ_STRIDE, 0)
        if (zones.size != curZn.size) zp[0] = zones.size
        if (auto != cur["auto_roaming"]) zp[1] = (if (zp[1] != 0xFF) zp[1] and 0xFE else 0) or (if (auto) 1 else 0)
        if (!roamSame(timer, cur["timer"])) zp[2] = asInt(timer)!!
        if (selN != cur["zone"]) zp[3] = selN
        for ((pid, buf) in listOf(RZ_BLOCK to zp, RC_BLOCK to cp)) {
            if (img.has(pid) && img.page(pid).bytes().contentEquals(buf.bytes())) continue
            img.page(pid, create = true).put(0, buf.bytes())
        }
    }

    // ================================================================ DTMF
    private fun dtText(raw: ByteArray): String {
        val sb = StringBuilder()
        for (b in raw) { val v = b.toInt() and 0xFF; if (v > 0x0F) break; sb.append(DT_CHARS[v]) }
        return sb.toString()
    }

    /**
     * DTMF settings and the sixteen encode entries; empty when the image has no block 0x06. Values the radio holds that the
     * vendor software cannot produce decode as "raw:N" so that nothing is lost or silently normalised.
     */
    fun decodeDtmf(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(DT_BLOCK)) return out
        val p = img.page(DT_BLOCK)
        out["side_tone"] = (p[DT_SIDE_TONE] and 1) != 0
        for (n in DT_NUM) out[n.key] = if (p[n.off] in n.lo..n.hi) n.base + n.step * p[n.off] else "raw:${p[n.off]}"
        out["self_id"] = dtText(p.bytes(DT_SELF_ID, 3))
        for ((k, off) in DT_TEXT) out[k] = dtText(p.bytes(off, DT_ENTRY))
        out["group_code"] = DT_GROUP_NAMES[p[DT_GROUP]] ?: "raw:${p[DT_GROUP]}"
        out["interval_sign"] = DT_SIGN_NAMES[p[DT_SIGN]] ?: "raw:${p[DT_SIGN]}"
        out["auto_answer"] = DT_ANSWER_NAMES[p[DT_ANSWER]] ?: "raw:${p[DT_ANSWER]}"
        out["ptt_id_pause"] = if (p[DT_PAUSE] == 0 || p[DT_PAUSE] in 5..75) p[DT_PAUSE] else "raw:${p[DT_PAUSE]}"
        out["encode"] = ArrayList<Any?>((0 until DT_ENTRIES).map { dtText(p.bytes(it * DT_ENTRY, DT_ENTRY)) })
        return out
    }

    private fun dtCode(v: Any?, maxLen: Int, what: String): ByteArray {
        if (v !is String || v.length > maxLen || v.any { it !in DT_CHARS }) throw PlanError("dtmf: $what must be up to $maxLen characters from 0-9, A-D, * and #")
        return ByteArray(maxLen) { if (it < v.length) DT_CHARS.indexOf(v[it]).toByte() else 0xFF.toByte() }
    }

    /** Make the DTMF settings equal `dtmf`; only changed fields are written, a refused edit changes nothing. */
    fun applyDtmf(dtmf: Map<String, Any?>) {
        val extra = dtmf.keys - DT_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("dtmf: unknown field(s) ${extra.sorted()}")
        if (dtmf.isEmpty()) return
        if (!img.has(DT_BLOCK)) throw PlanError("this image has no DTMF block (0x06)")
        val cur = decodeDtmf()
        val src = img.page(DT_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        val nums = DT_NUM.associateBy { it.key }
        val text = DT_TEXT.toMap()
        for ((key, v) in dtmf) {
            if (key != "encode" && roamSame(v, cur[key])) continue          // unchanged values are never re-validated or rewritten
            when {
                key == "side_tone" -> {
                    if (v !is Boolean) throw PlanError("dtmf: side_tone must be true or false")
                    p[DT_SIDE_TONE] = (p[DT_SIDE_TONE] and 0xFE) or (if (v) 1 else 0)
                }
                key in nums -> {
                    val n = nums.getValue(key)
                    val x = if (isInt(v)) asInt(v) else null
                    if (x == null || (x - n.base) % n.step != 0 || (x - n.base) / n.step !in n.lo..n.hi)
                        throw PlanError("dtmf: $key must be ${n.base + n.step * n.lo} to ${n.base + n.step * n.hi} in steps of ${n.step}")
                    p[n.off] = (x - n.base) / n.step
                }
                key == "self_id" -> {
                    if (v !is String || v.length != 3 || v.any { it !in '0'..'9' }) throw PlanError("dtmf: self_id must be exactly three digits")
                    p.put(DT_SELF_ID, ByteArray(3) { (v[it] - '0').toByte() })
                }
                key in text -> p.put(text.getValue(key), dtCode(v, DT_ENTRY, key))
                key == "group_code" -> {
                    val b = DT_GROUP_NAMES.entries.firstOrNull { it.value == v }?.key ?: throw PlanError("dtmf: group_code must be off, A, B, C, D, * or #")
                    p[DT_GROUP] = b
                }
                key == "interval_sign" -> {
                    val b = DT_SIGN_NAMES.entries.firstOrNull { it.value == v }?.key ?: throw PlanError("dtmf: interval_sign must be A, B, C, D, * or #")
                    p[DT_SIGN] = b
                }
                key == "auto_answer" -> {
                    val b = DT_ANSWER_NAMES.entries.firstOrNull { it.value == v }?.key ?: throw PlanError("dtmf: auto_answer must be off, alert_tone or alert_tone_and_ack")
                    p[DT_ANSWER] = b
                }
                key == "ptt_id_pause" -> {
                    val x = if (isInt(v)) asInt(v) else null
                    if (x == null || !(x == 0 || x in 5..75)) throw PlanError("dtmf: ptt_id_pause must be 0 (off) or 5 to 75 seconds")
                    p[DT_PAUSE] = x
                }
                key == "encode" -> {
                    val list = v as? List<*>
                    if (list == null || list.size != DT_ENTRIES) throw PlanError("dtmf: encode needs exactly $DT_ENTRIES entries")
                    val curList = cur["encode"].arr()
                    for ((i, e) in list.withIndex()) {
                        if (roamSame(e, curList[i])) continue
                        p.put(i * DT_ENTRY, dtCode(e, DT_ENTRY, "encode entry ${i + 1}"))
                    }
                }
            }
        }
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ Two Tone
    private fun ttName(p: Page, o: Int): String {
        val sb = StringBuilder()
        for (i in 0 until 16) {
            val u = p[o + 2 * i] or (p[o + 2 * i + 1] shl 8)
            if (u == 0) break
            sb.append(if (u in 0x20..0x7E) u.toChar() else '?')
        }
        return sb.toString()
    }

    private fun ttFreq(p: Page, o: Int): Any {
        val w = p[o] or (p[o + 1] shl 8)
        return if (w in TT_FREQ_LO..TT_FREQ_HI) w / 10.0 else "raw:$w"
    }

    /**
     * Two Tone timing, tone frequencies, decode table and encode entries; empty when the image has no block 0x03. Values the
     * vendor software cannot produce decode as "raw:N" so that nothing is lost or silently normalised.
     */
    fun decodeTwoTone(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(TT_BLOCK)) return out
        val p = img.page(TT_BLOCK)
        for (t in TT_TIME) out[t.key] = if (p[t.off] in t.lo..t.hi) p[t.off] * 100 else "raw:${p[t.off]}"
        for ((k, off) in TT_FREQ) out[k] = ttFreq(p, off)
        out["idle_ack"] = (p[TT_FLAGS] and 1) != 0
        out["side_tone"] = (p[TT_FLAGS] and 2) != 0
        out["auto_reset"] = if (p[TT_RESET] >= 1) p[TT_RESET] else "raw:${p[TT_RESET]}"
        val dec = ArrayList<Any?>()
        for (i in 0 until 4) {
            val o = TT_DEC + i * 4
            dec.add(linkedMapOf<String, Any?>("format" to (TT_FORMATS[p[o]] ?: "raw:${p[o]}"), "call_type" to (TT_CALLS[p[o + 1]] ?: "raw:${p[o + 1]}"),
                "reply" to (TT_REPLIES[p[o + 2]] ?: "raw:${p[o + 2]}")))
        }
        out["decode"] = dec
        val n = if (p[TT_COUNT] != 0xFF) p[TT_COUNT] else 0
        val enc = ArrayList<Any?>()
        for (i in 0 until minOf(n, TT_ENC_MAX)) {
            val o = TT_ENC + i * TT_ENC_SIZE
            enc.add(linkedMapOf<String, Any?>("name" to ttName(p, o), "type" to (TT_TYPES[p[o + 32]] ?: "raw:${p[o + 32]}"),
                "first" to ttFreq(p, o + 34), "second" to ttFreq(p, o + 36)))
        }
        out["encode"] = enc
        return out
    }

    private fun ttFreqWord(v: Any?, what: String): Int {
        if (v !is Number || v is Boolean) throw PlanError("two_tone: $what must be a number of hertz")
        val d = v.toDouble() * 10
        val t = Math.rint(d)
        if (Math.abs(d - t) > 1e-6 || t < TT_FREQ_LO || t > TT_FREQ_HI) throw PlanError("two_tone: $what must be 288.5 to 3106.8 Hz in steps of 0.1")
        return t.toInt()
    }

    private fun ttPick(names: Map<Int, String>, v: Any?, what: String, extra: String = ""): Int {
        val skip = if (names === TT_REPLIES) 0xFF else if (names === TT_TYPES) 0xFE else -1
        val hit = names.entries.firstOrNull { it.key != skip && it.value == v }
        if (hit == null) throw PlanError("two_tone: $what must be one of ${names.entries.filter { it.key != skip }.joinToString(", ") { it.value }}$extra")
        return hit.key
    }

    private fun ttEntrySame(a: Any?, b: Any?): Boolean {
        if (a !is Map<*, *> || b !is Map<*, *>) return false
        return a["name"] == b["name"] && a["type"] == b["type"] && numEq(a["first"], b["first"]) && numEq(a["second"], b["second"])
    }

    /** Make the Two Tone settings equal `tt`; only changed fields are written, a refused edit changes nothing. */
    fun applyTwoTone(tt: Map<String, Any?>) {
        val extra = tt.keys - TT_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("two_tone: unknown field(s) ${extra.sorted()}")
        if (tt.isEmpty()) return
        if (!img.has(TT_BLOCK)) throw PlanError("this image has no Two Tone block (0x03)")
        val cur = decodeTwoTone()
        val src = img.page(TT_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        val times = TT_TIME.associateBy { it.key }
        val freqs = TT_FREQ.toMap()
        for ((key, v) in tt) {
            if (key != "decode" && key != "encode" && (if (key in freqs) numEq(v, cur[key]) && (v is Number) == (cur[key] is Number) else roamSame(v, cur[key]))) continue
            when {
                key in times -> {
                    val t = times.getValue(key)
                    val x = if (isInt(v)) asInt(v) else null
                    if (x == null || x % 100 != 0 || x / 100 !in t.lo..t.hi) throw PlanError("two_tone: $key must be ${t.lo * 100} to ${t.hi * 100} ms in steps of 100")
                    p[t.off] = x / 100
                }
                key in freqs -> {
                    val w = ttFreqWord(v, key)
                    p[freqs.getValue(key)] = w and 0xFF; p[freqs.getValue(key) + 1] = w shr 8
                }
                key == "idle_ack" || key == "side_tone" -> {
                    if (v !is Boolean) throw PlanError("two_tone: $key must be true or false")
                    val bit = if (key == "idle_ack") 1 else 2
                    p[TT_FLAGS] = (p[TT_FLAGS] and bit.inv() and 0xFF) or (if (v) bit else 0)
                }
                key == "auto_reset" -> {
                    val x = if (isInt(v)) asInt(v) else null
                    if (x == null || x !in 1..255) throw PlanError("two_tone: auto_reset must be 1 to 255 seconds")
                    p[TT_RESET] = x
                }
                key == "decode" -> {
                    val rows = v as? List<*>
                    if (rows == null || rows.size != 4) throw PlanError("two_tone: decode needs exactly 4 rows")
                    val curRows = cur["decode"].arr()
                    for ((i, r) in rows.withIndex()) {
                        if (r !is Map<*, *> || r.keys != setOf("format", "call_type", "reply")) throw PlanError("two_tone: decode row ${i + 1} needs format, call_type and reply")
                        val o = TT_DEC + i * 4
                        val c = curRows[i].obj()
                        if (r["format"] != c["format"]) p[o] = ttPick(TT_FORMATS, r["format"], "decode row ${i + 1} format", " (Long A to C are not supported)")
                        if (r["call_type"] != c["call_type"]) p[o + 1] = ttPick(TT_CALLS, r["call_type"], "decode row ${i + 1} call_type")
                        if (r["reply"] != c["reply"]) p[o + 2] = ttPick(TT_REPLIES, r["reply"], "decode row ${i + 1} reply")
                    }
                }
                key == "encode" -> {
                    val list = v as? List<*>
                    if (list == null || list.size !in 1..TT_ENC_MAX) throw PlanError("two_tone: encode needs 1 to $TT_ENC_MAX entries")
                    val old = cur["encode"].arr()
                    for ((i, e) in list.withIndex()) {
                        if (e !is Map<*, *> || e.keys != setOf("name", "type", "first", "second")) throw PlanError("two_tone: encode entry ${i + 1} needs name, type, first and second")
                        val o = TT_ENC + i * TT_ENC_SIZE
                        val was = if (i < old.size) old[i].obj() else null
                        if (was != null && ttEntrySame(e, was)) continue
                        if (was == null || e["name"] != was["name"]) {
                            val n = e["name"]
                            if (n !is String || n.length !in 1..16 || n.any { it.code !in 0x20..0x7E }) throw PlanError("two_tone: encode entry ${i + 1} name must be 1 to 16 printable ASCII characters")
                            val nb = ByteArray(32)
                            for ((j, ch) in n.withIndex()) nb[2 * j] = ch.code.toByte()
                            p.put(o, nb)
                        }
                        if (was == null || e["type"] != was["type"]) p[o + 32] = ttPick(TT_TYPES, e["type"], "encode entry ${i + 1} type")
                        if (was == null || !(numEq(e["first"], was["first"]) && (e["first"] is Number) == (was["first"] is Number))) {
                            val w = ttFreqWord(e["first"], "encode entry ${i + 1} first"); p[o + 34] = w and 0xFF; p[o + 35] = w shr 8
                        }
                        if (was == null || !(numEq(e["second"], was["second"]) && (e["second"] is Number) == (was["second"] is Number))) {
                            val w = ttFreqWord(e["second"], "encode entry ${i + 1} second"); p[o + 36] = w and 0xFF; p[o + 37] = w shr 8
                        }
                    }
                    if (list.size < old.size) {                      // blank the vacated slots like a never-used one
                        val pad = if (old.size < TT_ENC_MAX) p.bytes(TT_ENC + (TT_ENC_MAX - 1) * TT_ENC_SIZE, TT_ENC_SIZE) else ByteArray(TT_ENC_SIZE)
                        for (i in list.size until old.size) p.put(TT_ENC + i * TT_ENC_SIZE, pad)
                    }
                    if (list.size != old.size) p[TT_COUNT] = list.size
                }
            }
        }
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ Five Tone
    private fun ftHex(p: Page, o: Int, n: Int): String = (0 until n).joinToString("") { "%02x".format(p[o + it]) }

    /** The symbols of a digit field (0xFF after the last one). Anything else decodes as raw:<hex> so nothing is lost. */
    private fun ftDigits(p: Page, o: Int, n: Int): String {
        val sb = StringBuilder()
        var ended = false
        for (i in 0 until n) {
            val c = p[o + i]
            if (c == 0xFF) ended = true
            else if (c <= 0x0F && !ended) sb.append(FT_SYMBOLS[c])
            else return "raw:" + ftHex(p, o, n)
        }
        return sb.toString()
    }

    private fun ftText(p: Page, o: Int): String {
        var n = 16
        for (i in 0 until 16) if (p[o + i] == 0 || p[o + i] == 0xFF) { n = i; break }
        for (i in 0 until n) if (p[o + i] !in 0x20..0x7E) return "raw:" + ftHex(p, o, 16)
        for (i in n until 16) if (p[o + i] != 0 && p[o + i] != 0xFF) return "raw:" + ftHex(p, o, 16)
        return (0 until n).joinToString("") { p[o + it].toChar().toString() }
    }

    private fun ftNum(f: FtNum, b: Int): Any = f.dec(b) ?: "raw:$b"

    /**
     * Five Tone settings, message codes, PTT ID start and end and special calls; empty when the image has no block 0x03.
     * Values the vendor software cannot produce decode as "raw:..." and are kept unless changed.
     */
    fun decodeFiveTone(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(TT_BLOCK)) return out
        val p = img.page(TT_BLOCK)
        fun pick(names: Map<Int, String>, b: Int): String = names[b] ?: "raw:$b"
        out["self_id"] = ftDigits(p, FT_SELF, FT_SELF_MAX)
        out["decode_standard"] = pick(FT_STANDARDS, p[FT_STD])
        out["decode_response"] = pick(FT_RESPONSES, p[FT_RESP])
        for (f in FT_NUMS) out[f.key] = ftNum(f, p[f.off])
        val msgs = ArrayList<Any?>()
        for (i in 0 until FT_MSG_N) {
            val o = FT_MSG + i * FT_MSG_SIZE
            msgs.add(linkedMapOf<String, Any?>("function" to pick(FT_FUNCS, p[o]), "response" to pick(FT_RESPONSES, p[o + 1]),
                "code" to ftDigits(p, o + FT_MSG_CODE, FT_MSG_CODE_MAX)))
        }
        out["messages"] = msgs
        for ((key, o) in FT_PTT) out[key] = linkedMapOf<String, Any?>("id" to ftDigits(p, o, FT_PTT_MAX), "standard" to pick(FT_STANDARDS, p[o + 0x10]),
            "tone_long" to ftNum(FT_TONE, p[o + 0x11]))
        val calls = ArrayList<Any?>()
        for (i in 0 until FT_SC_N) {
            val o = FT_SC + i * FT_SC_SIZE
            calls.add(linkedMapOf<String, Any?>("call_type" to pick(FT_CALLS, p[o]), "other_side_code" to ftDigits(p, o + 1, FT_SC_OTHER_MAX),
                "delimiter" to pick(FT_DELIMS, p[o + 6]), "standard" to pick(FT_STANDARDS, p[o + 7]), "tone_long" to ftNum(FT_TONE, p[o + 8]),
                "data_code" to ftDigits(p, o + FT_SC_DATA, FT_SC_DATA_MAX), "name" to ftText(p, o + FT_SC_NAME)))
        }
        out["special_calls"] = calls
        return out
    }

    private fun ftPick(names: Map<Int, String>, v: Any?, what: String): Int {
        val hit = names.entries.firstOrNull { it.value == v } ?: throw PlanError("five_tone: $what must be one of ${names.values.joinToString(", ")}")
        return hit.key
    }

    private fun ftNumber(f: FtNum, v: Any?, what: String): Int {
        val x = if (isInt(v)) asInt(v) else null
        return (if (x == null) null else f.enc(x)) ?: throw PlanError("five_tone: $what must be ${f.what}")
    }

    private fun ftPutDigits(p: Page, o: Int, width: Int, v: Any?, what: String, lo: Int = 0) {
        if (v !is String || v.length !in lo..width || v.any { it !in FT_SYMBOLS })
            throw PlanError("five_tone: $what must be $lo to $width symbols from 0-9 and A-F")
        for (i in 0 until width) p[o + i] = if (i < v.length) FT_SYMBOLS.indexOf(v[i]) else 0xFF
    }

    private class FtField(val key: String, val off: Int, val put: (Int, Any?, String) -> Unit)

    /** Make the Five Tone settings equal `ft`; only changed fields are written, a refused edit changes nothing. */
    fun applyFiveTone(ft: Map<String, Any?>) {
        val extra = ft.keys - FT_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("five_tone: unknown field(s) ${extra.sorted()}")
        if (ft.isEmpty()) return
        if (!img.has(TT_BLOCK)) throw PlanError("this image has no Five Tone block (0x03)")
        val cur = decodeFiveTone()
        val src = img.page(TT_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        val pick = { names: Map<Int, String> -> { off: Int, v: Any?, w: String -> p[off] = ftPick(names, v, w) } }
        val tone = { off: Int, v: Any?, w: String -> p[off] = ftNumber(FT_TONE, v, w) }
        val digits = { width: Int, lo: Int -> { off: Int, v: Any?, w: String -> ftPutDigits(p, off, width, v, w, lo) } }
        val name = { off: Int, v: Any?, w: String ->
            if (v !is String || v.length > 16 || v.any { it.code !in 0x20..0x7E }) throw PlanError("five_tone: $w must be up to 16 printable ASCII characters")
            for (i in 0 until 16) p[off + i] = if (i < v.length) v[i].code else 0
        }
        fun fields(o: Int, new: Map<*, *>, old: Map<*, *>?, spec: List<FtField>, what: String) {
            for (f in spec) if (old == null || !roamSame(new[f.key], old[f.key])) f.put(o + f.off, new[f.key], "$what ${f.key}")
        }
        for ((key, v) in ft) {
            if (key != "messages" && key != "bot" && key != "eot" && key != "special_calls" && roamSame(v, cur[key])) continue
            when {
                key == "self_id" -> ftPutDigits(p, FT_SELF, FT_SELF_MAX, v, "self_id", 1)
                key == "decode_standard" -> p[FT_STD] = ftPick(FT_STANDARDS, v, key)
                key == "decode_response" -> p[FT_RESP] = ftPick(FT_RESPONSES, v, key)
                FT_NUMS.any { it.key == key } -> { val f = FT_NUMS.first { it.key == key }; p[f.off] = ftNumber(f, v, key) }
                key == "messages" -> {
                    val list = v as? List<*>
                    if (list == null || list.size != FT_MSG_N) throw PlanError("five_tone: messages needs exactly $FT_MSG_N entries")
                    val old = cur["messages"].arr()
                    val spec = listOf(FtField("function", 0, pick(FT_FUNCS)), FtField("response", 1, pick(FT_RESPONSES)), FtField("code", FT_MSG_CODE, digits(FT_MSG_CODE_MAX, 1)))
                    for ((i, e) in list.withIndex()) {
                        if (e !is Map<*, *> || e.keys != FT_MSG_KEYS) throw PlanError("five_tone: message ${i + 1} needs function, response and code")
                        fields(FT_MSG + i * FT_MSG_SIZE, e, old[i].obj(), spec, "message ${i + 1}")
                    }
                }
                key == "bot" || key == "eot" -> {
                    if (v !is Map<*, *> || v.keys != FT_PTT_KEYS) throw PlanError("five_tone: $key needs id, standard and tone_long")
                    fields(FT_PTT.first { it.first == key }.second, v, cur[key].obj(),
                        listOf(FtField("id", 0, digits(FT_PTT_MAX, 0)), FtField("standard", 0x10, pick(FT_STANDARDS)), FtField("tone_long", 0x11, tone)), key)
                }
                key == "special_calls" -> {
                    val list = v as? List<*>
                    if (list == null || list.size != FT_SC_N) throw PlanError("five_tone: special_calls needs exactly $FT_SC_N entries")
                    val old = cur["special_calls"].arr()
                    val spec = listOf(FtField("call_type", 0, pick(FT_CALLS)), FtField("other_side_code", 1, digits(FT_SC_OTHER_MAX, 0)), FtField("delimiter", 6, pick(FT_DELIMS)),
                        FtField("standard", 7, pick(FT_STANDARDS)), FtField("tone_long", 8, tone), FtField("data_code", FT_SC_DATA, digits(FT_SC_DATA_MAX, 0)),
                        FtField("name", FT_SC_NAME, name))
                    for ((i, e) in list.withIndex()) {
                        if (e !is Map<*, *> || e.keys != FT_SC_KEYS)
                            throw PlanError("five_tone: special call ${i + 1} needs call_type, other_side_code, delimiter, standard, tone_long, data_code and name")
                        fields(FT_SC + i * FT_SC_SIZE, e, old[i].obj(), spec, "special call ${i + 1}")
                    }
                }
            }
        }
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ MDC1200
    private fun mdName(p: Page, o: Int, len: Int = 16): String {
        val sb = StringBuilder()
        for (i in 0 until len) {
            val c = p[o + i]
            if (c == 0x00 || c == 0xFF) break
            sb.append(if (c in 0x20..0x7E) c.toChar() else '?')
        }
        return sb.toString()
    }

    /**
     * MDC1200 settings and contact table; empty when the image has no block 0x06. Values the vendor software cannot
     * produce decode as "raw:N" so that nothing is lost or silently normalised.
     */
    fun decodeMdc1200(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(MD_BLOCK)) return out
        val p = img.page(MD_BLOCK)
        val v = p[MD_PERSONAL] or (p[MD_PERSONAL + 1] shl 8)
        out["personal_id"] = if (v in 1..MD_PERSONAL_MAX) "%04X".format(v) else "raw:$v"
        val g = p[MD_GROUP] or ((p[MD_GROUP + 1] and 0x0F) shl 8)
        out["group_id"] = if (g <= MD_GROUP_MAX) "%03X".format(g) else "raw:$g"
        out["ptt_beep_tone"] = (p[MD_FLAGS] and 1) != 0
        out["ptt_id_decode"] = (p[MD_FLAGS] and 2) != 0
        var b = p[MD_PRE]
        out["pre_carrier"] = if (b in 15..109) (b - 9) * 50 else "raw:$b"
        b = p[MD_SYNC]
        out["bit_sync_length"] = if (b <= 96) b else "raw:$b"
        b = p[MD_RESET]
        out["auto_reset"] = if (b >= 1) b else "raw:$b"
        b = p[MD_PAUSE]
        out["ptt_id_pause"] = if (b == 0 || b in 5..75) b else "raw:$b"
        val n = if (p[MD_COUNT] != 0xFF) p[MD_COUNT] else 0
        val contacts = ArrayList<Any?>()
        for (i in 0 until minOf(n, MD_CMAX)) {
            val o = MD_CONTACTS + i * MD_CSIZE
            contacts.add(linkedMapOf<String, Any?>("name" to mdName(p, o), "type" to (MD_TYPES[p[o + 19]] ?: "raw:${p[o + 19]}"),
                "id" to "%04X".format(p[o + 16] or (p[o + 17] shl 8))))
        }
        out["contacts"] = contacts
        return out
    }

    private fun mdHex(v: Any?, digits: Int, hi: Int, what: String, lo: Int = 0): Int {
        if (v !is String || v.length != digits || v.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) throw PlanError("mdc1200: $what must be $digits hexadecimal digits")
        val n = v.toInt(16)
        if (n < lo || n > hi) throw PlanError("mdc1200: $what must be ${"%0${digits}X".format(lo)} to ${"%0${digits}X".format(hi)}")
        return n
    }

    /** Make the MDC1200 settings equal [md]; only changed fields are written, a refused edit changes nothing. */
    fun applyMdc1200(md: Map<String, Any?>) {
        val extra = md.keys - MD_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("mdc1200: unknown field(s) ${extra.sorted()}")
        if (md.isEmpty()) return
        if (!img.has(MD_BLOCK)) throw PlanError("this image has no MDC1200 block (0x06)")
        val cur = decodeMdc1200()
        val src = img.page(MD_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        fun num(v: Any?, what: String, text: String, ok: (Int) -> Boolean): Int {
            val x = if (isInt(v)) asInt(v) else null
            if (x == null || !ok(x)) throw PlanError("mdc1200: $what must be $text")
            return x
        }
        for ((key, v) in md) {
            if (key != "contacts" && roamSame(v, cur[key])) continue
            when (key) {
                "personal_id" -> {
                    val n = mdHex(v, 4, MD_PERSONAL_MAX, "personal_id", 1)
                    p[MD_PERSONAL] = n and 0xFF; p[MD_PERSONAL + 1] = n shr 8
                }
                "group_id" -> {
                    val g = mdHex(v, 3, MD_GROUP_MAX, "group_id")
                    p[MD_GROUP] = g and 0xFF; p[MD_GROUP + 1] = (p[MD_GROUP + 1] and 0xF0) or (g shr 8)
                }
                "ptt_beep_tone", "ptt_id_decode" -> {
                    if (v !is Boolean) throw PlanError("mdc1200: $key must be true or false")
                    val bit = if (key == "ptt_beep_tone") 1 else 2
                    p[MD_FLAGS] = (p[MD_FLAGS] and bit.inv() and 0xFF) or (if (v) bit else 0)
                }
                "pre_carrier" -> p[MD_PRE] = num(v, key, "300 to 5000 ms in steps of 50") { it % 50 == 0 && it in 300..5000 } / 50 + 9
                "bit_sync_length" -> p[MD_SYNC] = num(v, key, "0 to 96") { it in 0..96 }
                "auto_reset" -> p[MD_RESET] = num(v, key, "1 to 255 seconds") { it in 1..255 }
                "ptt_id_pause" -> p[MD_PAUSE] = num(v, key, "0 (off) or 5 to 75 seconds") { it == 0 || it in 5..75 }
                "contacts" -> {
                    val list = v as? List<*>
                    if (list == null || list.size !in 1..MD_CMAX) throw PlanError("mdc1200: contacts needs 1 to $MD_CMAX entries")
                    val old = cur["contacts"].arr()
                    for ((i, e) in list.withIndex()) {
                        if (e !is Map<*, *> || e.keys != setOf("name", "type", "id")) throw PlanError("mdc1200: contact ${i + 1} needs name, type and id")
                        val was = if (i < old.size) old[i].obj() else null
                        if (was != null && e["name"] == was["name"] && e["type"] == was["type"] && e["id"] == was["id"]) continue
                        val o = MD_CONTACTS + i * MD_CSIZE
                        if (was == null || e["name"] != was["name"]) {
                            val n = e["name"]
                            if (n !is String || n.length !in 1..16 || n.any { it.code !in 0x20..0x7E }) throw PlanError("mdc1200: contact ${i + 1} name must be 1 to 16 printable ASCII characters")
                            val nb = ByteArray(16)
                            for ((j, ch) in n.withIndex()) nb[j] = ch.code.toByte()
                            p.put(o, nb)
                        }
                        if (was == null || e["type"] != was["type"] || e["id"] != was["id"]) {
                            val ty = e["type"] as? String
                            val t = MD_TYPES.entries.firstOrNull { it.value == ty }?.key ?: throw PlanError("mdc1200: contact ${i + 1} type must be one of private, group, all")
                            val cid = mdHex(e["id"], 4, 0xFFFF, "contact ${i + 1} id")
                            if (t == 0 && cid !in 1..MD_PERSONAL_MAX) throw PlanError("mdc1200: contact ${i + 1} is private, so its id must be 0001 to DEEE")
                            if (t == 1 && cid !in 0xE000..0xEFFF) throw PlanError("mdc1200: contact ${i + 1} is a group, so its id must be E000 to EFFF")
                            if (t == 2 && cid != 0xEFFF) throw PlanError("mdc1200: contact ${i + 1} calls everyone, so its id must be EFFF")
                            p[o + 16] = cid and 0xFF; p[o + 17] = cid shr 8; p[o + 19] = t
                        }
                    }
                    if (list.size < old.size) {                      // blank the vacated slots like a never-used one
                        val pad = if (old.size < MD_CMAX) p.bytes(MD_CONTACTS + (MD_CMAX - 1) * MD_CSIZE, MD_CSIZE) else ByteArray(MD_CSIZE)
                        for (i in list.size until old.size) p.put(MD_CONTACTS + i * MD_CSIZE, pad)
                    }
                    if (list.size != old.size) p[MD_COUNT] = list.size
                }
            }
        }
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ Analog Contacts
    /**
     * The analog quick-call list (block 0x06, count at 0x1FF, 32-byte entries from 0x200): name[16], then the ID as up to five
     * decimal digit bytes, most significant first, 0xFF padded. A stored ID that is not that shape reads as raw:HEX.
     */
    fun decodeAnalogContacts(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(AC_BLOCK)) return out
        val p = img.page(AC_BLOCK)
        val n = if (p[AC_COUNT] != 0xFF) p[AC_COUNT] else 0
        val contacts = ArrayList<Any?>()
        for (i in 0 until minOf(n, AC_MAX)) {
            val o = AC_BASE + i * AC_SIZE
            var k = 0
            while (k < 5 && p[o + 16 + k] <= 9) k++
            var value = 0
            for (j in 0 until k) value = value * 10 + p[o + 16 + j]
            var restFf = true
            for (j in k until 5) if (p[o + 16 + j] != 0xFF) restFf = false
            val ok = k > 0 && restFf && p[o + 16] != 0 && value >= 1
            contacts.add(linkedMapOf<String, Any?>("name" to mdName(p, o),
                "id" to (if (ok) value else "raw:" + (0 until 5).joinToString("") { "%02x".format(p[o + 16 + it]) })))
        }
        out["contacts"] = contacts
        return out
    }

    /** Make the analog contact list equal `ac`; only changed entries are written and a refused edit changes nothing. */
    fun applyAnalogContacts(ac: Map<String, Any?>) {
        val extra = ac.keys - AC_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("analog_contacts: unknown field(s) ${extra.sorted()}")
        if (ac.isEmpty()) return
        if (!img.has(AC_BLOCK)) throw PlanError("this image has no analog contact block (0x06)")
        val cur = decodeAnalogContacts()["contacts"].arr()
        val v = ac["contacts"]
        if (v is List<*> && v.any { it is Map<*, *> && it["id"] is Boolean }) throw PlanError("analog_contacts: an id must be a whole number from 1 to $AC_ID_MAX")
        if (same(v, cur)) return
        val list = v as? List<*>
        if (list == null || list.size !in 1..AC_MAX) throw PlanError("analog_contacts: contacts needs 1 to $AC_MAX entries")
        val src = img.page(AC_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        for ((i, e) in list.withIndex()) {
            if (e !is Map<*, *> || e.keys != setOf("name", "id")) throw PlanError("analog_contacts: contact ${i + 1} needs name and id")
            val was = if (i < cur.size) cur[i].obj() else null
            if (was != null && same(e, was)) continue
            val o = AC_BASE + i * AC_SIZE
            if (was == null || e["name"] != was["name"]) {
                val n = e["name"]
                if (n !is String || n.length !in 1..16 || n.any { it.code !in 0x20..0x7E }) throw PlanError("analog_contacts: contact ${i + 1} name must be 1 to 16 printable ASCII characters")
                if (list.withIndex().any { (j, f) -> j != i && f is Map<*, *> && f["name"] == n }) throw PlanError("analog_contacts: contact ${i + 1} name '$n' is already used")
                val nb = ByteArray(16)
                for ((j, ch) in n.withIndex()) nb[j] = ch.code.toByte()
                p.put(o, nb)
            }
            if (was == null || !same(e["id"], was["id"])) {
                val cid = if (isInt(e["id"])) asInt(e["id"]) else null
                if (cid == null || cid !in 1..AC_ID_MAX) throw PlanError("analog_contacts: contact ${i + 1} id must be a whole number from 1 to $AC_ID_MAX")
                if (list.withIndex().any { (j, f) -> j != i && f is Map<*, *> && isInt(f["id"]) && asInt(f["id"]) == cid }) throw PlanError("analog_contacts: contact ${i + 1} id $cid is already used")
                val digits = cid.toString()
                p.put(o + 16, ByteArray(5) { k -> if (k < digits.length) (digits[k] - '0').toByte() else 0xFF.toByte() })
            }
        }
        if (list.size < cur.size) for (i in list.size until cur.size) p.put(AC_BASE + i * AC_SIZE, ByteArray(21) { 0xFF.toByte() })
        if (list.size != cur.size) p[AC_COUNT] = list.size
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ----- Digital emergency systems (block 0x10, 20-byte entries from 0x000, at most 8, no count byte: an entry is in use when its
    // 20 bytes are not all 0x00 or all 0xFF, and the list runs from the first slot to the last used one)
    private fun deBlank(p: Page, i: Int): Boolean {
        val o = DE_BASE + i * DE_SIZE
        return (0 until DE_SIZE).all { p[o + it] == 0 } || (0 until DE_SIZE).all { p[o + it] == 0xFF }
    }

    fun decodeDigitalEmergency(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(DE_BLOCK)) return out
        val p = img.page(DE_BLOCK)
        var last = -1
        for (i in 0 until DE_MAX) if (!deBlank(p, i)) last = i
        val systems = ArrayList<Any?>()
        for (i in 0..last) {
            if (deBlank(p, i)) {
                systems.add(linkedMapOf<String, Any?>("name" to "", "alarm_type" to "none", "alarm_mode" to "emergency_call", "revert_channel" to 0, "retries" to 5,
                    "hot_mic" to 10, "alarm_call_number" to 1, "rx_duration" to 10, "auto_emergency_call" to false, "slot" to "unused"))
                continue
            }
            val o = DE_BASE + i * DE_SIZE
            val t = p[o + 0x0A]; val m = p[o + 0x0B]
            systems.add(linkedMapOf<String, Any?>(
                "name" to mdName(p, o, DE_NAME),
                "alarm_type" to (DE_ALARM_TYPES[t] ?: "raw:$t"),
                "alarm_mode" to (DE_ALARM_MODES[m] ?: "raw:$m"),
                "revert_channel" to (p[o + 0x0C] or (p[o + 0x0D] shl 8)),
                "retries" to (if (p[o + 0x0E] in 1..15) p[o + 0x0E] else "raw:${p[o + 0x0E]}"),
                "hot_mic" to (if (p[o + 0x10] <= 11) (p[o + 0x10] + 1) * 10 else "raw:${p[o + 0x10]}"),
                "alarm_call_number" to (if (p[o + 0x12] >= 1) p[o + 0x12] else "raw:${p[o + 0x12]}"),
                "rx_duration" to (if (p[o + 0x13] <= 11) (p[o + 0x13] + 1) * 10 else "raw:${p[o + 0x13]}"),
                "auto_emergency_call" to ((p[o + 0x11] and 1) == 1)))
        }
        out["systems"] = systems
        return out
    }

    fun applyDigitalEmergency(de: Map<String, Any?>) {
        val extra = de.keys - DE_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("digital_emergency: unknown field(s) ${extra.sorted()}")
        if (de.isEmpty()) return
        if (!img.has(DE_BLOCK)) throw PlanError("this image has no emergency block (0x10)")
        val cur = decodeDigitalEmergency()["systems"].arr()
        val v = de["systems"]
        (v as? List<*>)?.forEachIndexed { i, e ->
            if (e is Map<*, *>) {
                for (f in listOf("revert_channel", "retries", "hot_mic", "alarm_call_number", "rx_duration"))
                    if (e[f] is Boolean) throw PlanError("digital_emergency: system ${i + 1} ${f.replace('_', ' ')} must be a whole number")
                if (e.containsKey("auto_emergency_call") && e["auto_emergency_call"] !is Boolean) throw PlanError("digital_emergency: system ${i + 1} auto emergency call must be true or false")
            }
        }
        if (same(v, cur)) return
        val list = v as? List<*>
        if (list == null || list.size > DE_MAX) throw PlanError("digital_emergency: systems needs 0 to $DE_MAX entries")
        val nch = channelCount()
        val src = img.page(DE_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        for ((i, e) in list.withIndex()) {
            if (e !is Map<*, *> || !e.keys.containsAll(DE_FIELDS) || !(DE_FIELDS + "slot").containsAll(e.keys.map { it as String }))
                throw PlanError("digital_emergency: system ${i + 1} needs ${DE_FIELDS.joinToString(", ")}")
            val was = if (i < cur.size) cur[i].obj() else null
            val o = DE_BASE + i * DE_SIZE
            val fresh = was == null || was["slot"] == "unused"
            if (fresh) {                                 // a new entry starts as the vendor software creates one
                p.put(o, ByteArray(DE_SIZE))
                p[o + 0x0B] = 3; p[o + 0x0E] = 5; p[o + 0x0F] = 5; p[o + 0x12] = 1
            }
            for (f in DE_FIELDS) {
                if (!fresh && same(e[f], was!![f])) continue
                val x = e[f]
                val lab = "digital_emergency: system ${i + 1} ${f.replace('_', ' ')}"
                when (f) {
                    "name" -> {
                        if (x !is String || x.length !in 1..DE_NAME || x.any { it.code !in 0x20..0x7E }) throw PlanError("$lab must be 1 to $DE_NAME printable ASCII characters")
                        if (list.withIndex().any { (j, g) -> j != i && g is Map<*, *> && g["name"] == x }) throw PlanError("$lab '$x' is already used")
                        val nb = ByteArray(DE_NAME)
                        for ((j, ch) in x.withIndex()) nb[j] = ch.code.toByte()
                        p.put(o, nb)
                    }
                    "alarm_type" -> p[o + 0x0A] = DE_ALARM_TYPES.entries.firstOrNull { it.value == x }?.key ?: throw PlanError("$lab must be one of ${DE_ALARM_TYPES.values.joinToString(", ")}")
                    "alarm_mode" -> p[o + 0x0B] = DE_ALARM_MODES.entries.firstOrNull { it.value == x }?.key ?: throw PlanError("$lab must be one of ${DE_ALARM_MODES.values.joinToString(", ")}")
                    "revert_channel" -> {
                        val n = if (isInt(x)) asInt(x) else null
                        if (n == null || n !in 0..maxOf(nch, 0)) throw PlanError("$lab must be 0 (none) or a channel number from 1 to $nch")
                        if (n != 0 && !isDigitalMode(decodeChannels()[n - 1].obj()["mode"])) throw PlanError("$lab must be a digital channel")
                        p[o + 0x0C] = n and 0xFF; p[o + 0x0D] = n shr 8
                    }
                    "retries" -> {
                        val n = if (isInt(x)) asInt(x) else null
                        if (n == null || n !in 1..15) throw PlanError("$lab must be a whole number from 1 to 15")
                        p[o + 0x0E] = n
                    }
                    "hot_mic", "rx_duration" -> {
                        val n = if (isInt(x)) asInt(x) else null
                        if (n == null || n % 10 != 0 || n !in 10..120) throw PlanError("$lab must be 10 to 120 in steps of 10")
                        p[o + (if (f == "hot_mic") 0x10 else 0x13)] = n / 10 - 1
                    }
                    "alarm_call_number" -> {
                        val n = if (isInt(x)) asInt(x) else null
                        if (n == null || n !in 1..255) throw PlanError("$lab must be a whole number from 1 to 255")
                        p[o + 0x12] = n
                    }
                    "auto_emergency_call" -> {
                        if (x !is Boolean) throw PlanError("$lab must be true or false")
                        p[o + 0x11] = (p[o + 0x11] and 0xFE) or (if (x) 1 else 0)         // bits 7-1 carry data on real radios: left alone
                    }
                }
            }
        }
        if (list.size < cur.size) for (i in list.size until cur.size) p.put(DE_BASE + i * DE_SIZE, ByteArray(DE_SIZE) { 0xFF.toByte() })
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ Encryption keys
    private fun ekUnused(p: Page, i: Int): Boolean { val b = p[EK_BASE + i * EK_SIZE]; return b == 0x00 || b == 0xFF }

    private fun ekRegion(p: Page, o: Int, tname: String): ByteArray = p.bytes(o + EK_KEY, EK_KEYLEN[tname] ?: (EK_SIZE - EK_KEY))

    private fun ekHasKey(r: ByteArray): Boolean = r.any { it.toInt() != 0 } && r.any { (it.toInt() and 0xFF) != 0xFF }

    private fun hexUpper(b: ByteArray): String = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    /** The key slots, without any key bytes: name, type, whether a key is set, and for AES keys a short fingerprint (a weak key gets none, because
     *  a fingerprint of a short key would let anyone guess it). Entries run from the first slot to the last used one. */
    fun decodeEncryptionKeys(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(EK_BLOCK)) return out
        val p = img.page(EK_BLOCK)
        var last = -1
        for (i in 0 until EK_MAX) if (!ekUnused(p, i)) last = i
        val keys = ArrayList<Any?>()
        for (i in 0..last) {
            if (ekUnused(p, i)) {
                keys.add(linkedMapOf<String, Any?>("name" to "", "type" to "none", "has_key" to false, "fingerprint" to null, "slot" to "unused"))
                continue
            }
            val o = EK_BASE + i * EK_SIZE
            val t = p[o + 0x0B]
            val tname = EK_TYPES[t] ?: "raw:$t"
            val region = ekRegion(p, o, tname)
            val has = ekHasKey(region)
            val fp = if (has && (tname == "aes128" || tname == "aes256"))
                java.security.MessageDigest.getInstance("SHA-256").digest("dm32:key:$tname".toByteArray(Charsets.US_ASCII) + region).joinToString("") { "%02x".format(it.toInt() and 0xFF) }.substring(0, 8)
            else null
            keys.add(linkedMapOf<String, Any?>("name" to mdName(p, o + 1, EK_NAME), "type" to tname, "has_key" to has, "fingerprint" to fp))
        }
        out["keys"] = keys
        return out
    }

    /** The stored key of slot `number` as hex digits (the only function that returns key bytes). */
    fun revealEncryptionKey(number: Int): String {
        val p = img.page(EK_BLOCK)
        if (number !in 1..EK_MAX || ekUnused(p, number - 1)) throw PlanError("no encryption key in slot $number")
        val o = EK_BASE + (number - 1) * EK_SIZE
        return hexUpper(ekRegion(p, o, EK_TYPES[p[o + 0x0B]] ?: ""))
    }

    /** Make the key list equal `ek`. An entry may carry `key` (hex digits, write-only: exactly 14, 10, 32 or 64 digits for custom, arc4, aes128,
     *  aes256) and `from` (the number of the slot whose key bytes it keeps, used when entries move). Only changed fields are written, a refused
     *  edit changes nothing. */
    fun applyEncryptionKeys(ek: Map<String, Any?>) {
        val extra = ek.keys - EK_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("encryption_keys: unknown field(s) ${extra.sorted()}")
        if (ek.isEmpty()) return
        if (!img.has(EK_BLOCK)) throw PlanError("this image has no key block (0x10)")
        val cur = decodeEncryptionKeys()["keys"].arr()
        val v = ek["keys"]
        if ((v as? List<*>)?.all { it is Map<*, *> && !it.containsKey("key") && !it.containsKey("from") } == true && same(v, cur)) return
        val list = v as? List<*>
        if (list == null || list.size > EK_MAX) throw PlanError("encryption_keys: keys needs 0 to $EK_MAX entries")
        val src0 = img.page(EK_BLOCK)
        val orig = src0.bytes()
        val p = Page(src0.bytes(), 0, Image.PAGE)
        val names = ArrayList<String>()
        val inv = EK_TYPES.entries.associate { it.value to it.key }
        for ((i, e) in list.withIndex()) {
            val lab = "encryption_keys: key ${i + 1}"
            if (e !is Map<*, *> || !e.keys.containsAll(listOf("name", "type")) || !EK_ALLOWED.containsAll(e.keys.map { it as String }))
                throw PlanError("$lab needs a name and a type")
            val src: Int
            val was: Map<String, Any?>?
            if (e.containsKey("from")) {
                val f = e["from"]
                val n = if (isInt(f)) asInt(f) else null
                if (n == null || n !in 1..cur.size || cur[n - 1].obj()["slot"] == "unused") throw PlanError("$lab: 'from' must be the number of a slot that holds a key")
                src = n; was = cur[n - 1].obj()
            } else {
                src = i + 1; was = if (i < cur.size) cur[i].obj() else null
            }
            if (was != null && !e.containsKey("key") && !e.containsKey("from") && same(e, was)) {     // unchanged: not touched (this includes an unused gap)
                val nm = e["name"]
                if (nm is String && nm.isNotEmpty()) names.add(nm)
                continue
            }
            val fresh = was == null || was["slot"] == "unused"
            val o = EK_BASE + i * EK_SIZE
            if (fresh) {
                p.put(o, ByteArray(EK_SIZE)); p[o] = i + 1
            } else if (src != i + 1) {
                val so = EK_BASE + (src - 1) * EK_SIZE
                p.put(o, orig.copyOfRange(so, so + EK_SIZE)); p[o] = i + 1
            }
            val name = e["name"]; val tname = e["type"]
            if (fresh || !same(name, was!!["name"])) {
                if (name !is String || name.length !in 1..EK_NAME || name.any { it.code !in 0x20..0x7E }) throw PlanError("$lab name must be 1 to $EK_NAME printable ASCII characters")
                val nb = ByteArray(EK_NAME)
                for ((j, ch) in name.withIndex()) nb[j] = ch.code.toByte()
                p.put(o + 1, nb)
            }
            if (name is String) {
                if (name in names) throw PlanError("$lab name '$name' is already used")
                names.add(name)
            }
            val key = e["key"]
            if (e.containsKey("key") && key !is String) throw PlanError("$lab key must be hex digits")
            var touched = key != null
            if (fresh || !same(tname, was!!["type"])) {
                touched = true
                val code = if (tname is String) inv[tname] else null
                if (code == null) throw PlanError("$lab type must be one of ${inv.keys.joinToString(", ")}")
                p[o + 0x0B] = code
                p.put(o + EK_KEY, ByteArray(EK_SIZE - EK_KEY))                    // a new type never keeps the old key
                if (tname != "none" && key == null) throw PlanError("$lab needs a key for type $tname")
            }
            if (key != null) {
                val n = EK_KEYLEN[tname as String]
                if (tname == "none" || n == null) throw PlanError("$lab: a key needs a type of custom, arc4, aes128 or aes256")
                val k = key as String
                if (k.length != 2 * n || !k.all { it in "0123456789abcdefABCDEF" }) throw PlanError("$lab key must be exactly ${2 * n} hex digits for $tname")
                val kb = ByteArray(EK_SIZE - EK_KEY)
                for (j in 0 until n) kb[j] = k.substring(2 * j, 2 * j + 2).toInt(16).toByte()
                p.put(o + EK_KEY, kb)
            }
            if (touched && tname is String && EK_KEYLEN.containsKey(tname) && !ekHasKey(ekRegion(p, o, tname))) throw PlanError("$lab has no key")
        }
        if (list.size < cur.size) for (i in list.size until cur.size) p.put(EK_BASE + i * EK_SIZE, ByteArray(EK_SIZE))
        if (!p.bytes().contentEquals(orig)) src0.put(0, p.bytes())
    }

    // ================================================================ APRS
    /** APRS settings; empty when the image has no settings block. Position fields are the text the radio stores. */
    fun decodeAprs(): Doc {
        val out = LinkedHashMap<String, Any?>()
        if (!img.has(SET_BLOCK)) return out
        val p = img.page(SET_BLOCK)
        fun text(o: Int): String {
            val b = p.bytes(o, AP_TEXT)
            val n = b.indexOf(0.toByte()).let { if (it < 0) b.size else it }
            return String(CharArray(n) { i -> val c = b[i].toInt() and 0xFF; if (c in 32..126) c.toChar() else '?' }).trim()
        }
        out["send_interval"] = p[AP_SEND] * 30
        out["fixed_beacon"] = (p[AP_BEACON] and 1) != 0
        out["latitude"] = text(AP_LAT)
        out["latitude_dir"] = when (p[AP_LAT_DIR]) { 0x4E -> "N"; 0x53 -> "S"; else -> null }
        out["longitude"] = text(AP_LON)
        out["longitude_dir"] = when (p[AP_LON_DIR]) { 0x45 -> "E"; 0x57 -> "W"; else -> null }
        out["repeater_delay"] = p[AP_DELAY] * 100
        out["call_type"] = if ((p[AP_CALL] and 1) != 0) "group" else "private"
        out["upload_id"] = p[AP_UPLOAD] or (p[AP_UPLOAD + 1] shl 8) or (p[AP_UPLOAD + 2] shl 16)
        out["report_channels"] = ArrayList<Any?>((0 until AP_REPORTS).map { p[AP_REPORT + 2 * it] or (p[AP_REPORT + 2 * it + 1] shl 8) })
        return out
    }

    private fun coordOk(t: String, maxDeg: Int, intDigits: Int): Boolean {
        if (!Regex("[0-9]{1,$intDigits}(\\.[0-9]{1,6})?").matches(t) || t.length > AP_TEXT) return false
        val whole = t.substringBefore('.').toInt()
        val frac = if ('.' in t) t.substringAfter('.') else ""
        return whole < maxDeg || (whole == maxDeg && frac.trim('0').isEmpty())
    }

    /** Make the APRS settings equal `aprs`; only changed fields are written, a refused edit changes nothing. */
    fun applyAprs(aprs: Map<String, Any?>) {
        val extra = aprs.keys - AP_KEYS.toSet()
        if (extra.isNotEmpty()) throw PlanError("aprs: unknown field(s) ${extra.sorted()}")
        if (aprs.isEmpty()) return
        if (!img.has(SET_BLOCK)) throw PlanError("this image has no settings block (0x04)")
        val cur = decodeAprs()
        val nch = channelCount()
        val src = img.page(SET_BLOCK)
        val p = Page(src.bytes(), 0, Image.PAGE)
        fun whole(v: Any?, lo: Int, hi: Int): Int? = if (isInt(v)) asInt(v)?.takeIf { it in lo..hi } else null
        for ((key, v) in aprs) {
            if (key != "report_channels" && roamSame(v, cur[key])) continue     // unchanged values are never re-validated or rewritten
            when (key) {
                "send_interval" -> {
                    val n = whole(v, 0, 7200)
                    if (n == null || n % 30 != 0) throw PlanError("aprs: send_interval must be 0 (off) or 30 to 7200 seconds in steps of 30")
                    p[AP_SEND] = n / 30
                }
                "fixed_beacon" -> {
                    if (v !is Boolean) throw PlanError("aprs: fixed_beacon must be true or false")
                    p[AP_BEACON] = (p[AP_BEACON] and 0xFE) or (if (v) 1 else 0)
                }
                "latitude", "longitude" -> {
                    val lat = key == "latitude"
                    val t = v as? String
                    if (t == null || !coordOk(t, if (lat) 90 else 180, if (lat) 2 else 3))
                        throw PlanError("aprs: $key must be degrees as text, at most 9 characters (for example ${if (lat) "12.345678" else "123.45678"}), 0 to ${if (lat) 90 else 180}")
                    p.put(if (lat) AP_LAT else AP_LON, t.toByteArray(Charsets.US_ASCII).copyOf(AP_TEXT))
                }
                "latitude_dir", "longitude_dir" -> {
                    val lat = key == "latitude_dir"
                    val ok = if (lat) listOf("N", "S") else listOf("E", "W")
                    val d = v as? String
                    if (d == null || d !in ok) throw PlanError("aprs: $key must be ${ok[0]} or ${ok[1]}")
                    p[if (lat) AP_LAT_DIR else AP_LON_DIR] = d[0].code
                }
                "repeater_delay" -> {
                    val n = whole(v, 0, 1000)
                    if (n == null || n % 100 != 0) throw PlanError("aprs: repeater_delay must be 0 (off) or 100 to 1000 milliseconds in steps of 100")
                    p[AP_DELAY] = n / 100
                }
                "call_type" -> {
                    if (v != "private" && v != "group") throw PlanError("aprs: call_type must be private or group")
                    p[AP_CALL] = (p[AP_CALL] and 0xFE) or (if (v == "group") 1 else 0)
                }
                "upload_id" -> {
                    val n = whole(v, 0, 0xFFFFFF) ?: throw PlanError("aprs: upload_id must be a DMR ID from 0 to 16777215")
                    p[AP_UPLOAD] = n and 0xFF; p[AP_UPLOAD + 1] = (n shr 8) and 0xFF; p[AP_UPLOAD + 2] = (n shr 16) and 0xFF
                }
                "report_channels" -> {
                    val list = v as? List<*>
                    if (list == null || list.size != AP_REPORTS) throw PlanError("aprs: report_channels needs exactly $AP_REPORTS entries")
                    val curList = cur["report_channels"].arr()
                    for ((i, n) in list.withIndex()) {
                        if (roamSame(n, curList[i])) continue
                        val c = whole(n, 0, 0xFFFF)
                        if (c == null || c > nch) throw PlanError("aprs: report channel ${i + 1} must be 0 (current channel) or a channel number 1..$nch, got $n")
                        p[AP_REPORT + 2 * i] = c and 0xFF; p[AP_REPORT + 2 * i + 1] = (c shr 8) and 0xFF
                    }
                }
            }
        }
        if (!p.bytes().contentEquals(src.bytes())) src.put(0, p.bytes())
    }

    // ================================================================ rx groups
    fun decodeRxGroups(): MutableList<Any?> {
        if (!img.has(RXG_BLOCK)) return ArrayList()
        val p = img.page(RXG_BLOCK)
        val mask = p[0].toLong() or (p[1].toLong() shl 8) or (p[2].toLong() shl 16) or (p[3].toLong() shl 24)
        val out = ArrayList<Any?>()
        for (i in 0 until 32) {
            if ((mask shr i) and 1L == 0L) continue
            val o = 0x11 + i * 109
            val ids = ArrayList<Any?>()
            for (s in 0 until 32) {
                val v = le24(p, o + 11 + s * 3)
                if (v == 0 || v == 0xFFFFFF) break
                ids.add(v)
            }
            out.add(linkedMapOf<String, Any?>("index" to i + 1, "name" to decodeStr(p.bytes(o, 11)), "ids" to ids))
        }
        return out
    }

    fun applyRxGroups(groups: List<Any?>) {
        if (groups.isEmpty() && !img.has(RXG_BLOCK)) return
        val p = img.page(RXG_BLOCK, create = true)
        val cur = decodeRxGroups().associate { asInt(it.obj()["index"])!! to it.obj() }
        val want = sortedMapOf<Int, Map<String, Any?>>()
        for (x in groups) {
            val g = x.obj()
            val given = asInt(g["index"])
            val idx = if (given != null && given != 0) given else (want.keys.maxOrNull() ?: (cur.keys.maxOrNull() ?: 0)) + 1
            if (idx !in 1..32) throw PlanError("rx group index $idx out of range (1..32)")
            if (idx in want) throw PlanError("duplicate rx group index $idx")
            if ((g.keys - setOf("index", "name", "ids")).isNotEmpty()) throw PlanError("rx group $idx: unknown field(s)")
            want[idx] = g
        }
        for (idx in (cur.keys + want.keys).toSortedSet()) {
            val o = 0x11 + (idx - 1) * 109
            if (idx !in want) { p.fill(o, 109, 0xFF); continue }
            val g = want.getValue(idx)
            val c: Map<String, Any?> = cur[idx] ?: mapOf("name" to null, "ids" to null)
            if (idx !in cur) p.fill(o, 109, 0)
            if (g["name"] != c["name"]) {
                val nm = (g["name"] as? String) ?: ""
                checkAscii(nm, 11, "rx group $idx name")
                p.put(o, encodeStr(nm, 11, 0x00, terminate = false))
            }
            val ids = (g["ids"] as? List<*>) ?: emptyList<Any?>()
            if (!same(ids, c["ids"])) {
                if (ids.size > 32 || ids.any { !isInt(it) || (it as Number).toLong() !in 1L..0xFFFFFEL })
                    throw PlanError("rx group $idx: up to 32 DMR ids in 1..16777214")
                val blob = ByteArray(96)
                ids.forEachIndexed { k, v -> System.arraycopy(le(asInt(v)!!, 3), 0, blob, k * 3, 3) }
                p.put(o + 11, blob)
            }
        }
        var mask = 0L
        for (i in want.keys) mask = mask or (1L shl (i - 1))
        val old = p[0].toLong() or (p[1].toLong() shl 8) or (p[2].toLong() shl 16) or (p[3].toLong() shl 24)
        if (old != mask) p.put(0, le(mask.toInt(), 4))
    }

    // ================================================================== zones
    fun zoneCount(): Int {
        if (!img.has(ZONE_FIRST)) return 0
        val n = img.page(ZONE_FIRST)[0]
        return if (n == 0xFF) 0 else n
    }

    private fun zoneLoc(n: Int): Pair<Int, Int> {
        val i = n - 1
        return (ZONE_FIRST + i / ZONES_PER_BLOCK) to ((if (i < ZONES_PER_BLOCK) 16 else 0) + (i % ZONES_PER_BLOCK) * ZONE_SIZE)
    }

    fun decodeZones(): MutableList<Any?> {
        val out = ArrayList<Any?>()
        for (n in 1..zoneCount()) {
            val (pid, off) = zoneLoc(n)
            if (!img.has(pid)) break
            val r = img.page(pid).sub(off, ZONE_SIZE)
            val chans = ArrayList<Any?>()
            for (i in 0 until minOf(r[0x10], 64)) {
                val v = u16(r, 0x11 + i * 2)
                if (v == 0 || v == 0xFFFF) break
                chans.add(v)
            }
            out.add(linkedMapOf<String, Any?>("number" to n, "name" to decodeStr(r.bytes(0, 11)), "channels" to chans))
        }
        return out
    }

    fun applyZones(zones: List<Any?>) {
        if (zones.size > MAX_ZONES) throw PlanError("too many zones (${zones.size} > $MAX_ZONES)")
        val old = zoneCount()
        val curAll = decodeZones()
        for ((i0, x) in zones.withIndex()) {
            val i = i0 + 1
            val z = x.obj()
            val extra = z.keys - setOf("number", "name", "channels")
            if (extra.isNotEmpty()) throw PlanError("zone $i: unknown field(s) ${extra.sorted()}")
            if (z.containsKey("number") && asInt(z["number"]) != i)
                throw PlanError("zone list position $i has number ${z["number"]}; keep numbers equal to list position")
            val (pid, off) = zoneLoc(i)
            if (pid > ZONE_LAST) throw PlanError("zone $i: out of range")
            val page = img.page(pid, create = true)
            val r = page.sub(off, ZONE_SIZE)
            if (i > old) r.fill(0, ZONE_SIZE, 0xFF)
            val cur: Map<String, Any?> = if (i <= old) curAll[i - 1].obj() else mapOf("name" to null, "channels" to null)
            if (z["name"] != cur["name"]) {
                val nm = z["name"] as? String
                if (nm.isNullOrEmpty()) throw PlanError("zone $i needs a name")
                checkAscii(nm, 11, "zone $i name")
                r.put(0, encodeStr(nm, 11, 0xFF, terminate = false))
            }
            val ch = (z["channels"] as? List<*>) ?: emptyList<Any?>()
            if (!same(ch, cur["channels"])) {
                if (ch.size > 64) throw PlanError("zone $i: at most 64 channels")
                if (ch.any { !isInt(it) || (it as Number).toLong() !in 1L..MAX_CHANNELS.toLong() })
                    throw PlanError("zone $i: channel numbers must be integers 1..$MAX_CHANNELS")
                r[0x10] = ch.size
                val blob = ByteArray(128) { 0xFF.toByte() }
                ch.forEachIndexed { k, v -> System.arraycopy(le(asInt(v)!!, 2), 0, blob, k * 2, 2) }
                r.put(0x11, blob)
            }
        }
        for (i in zones.size + 1..old) {
            val (pid, off) = zoneLoc(i)
            img.page(pid).sub(off, ZONE_SIZE).fill(0, ZONE_SIZE, 0xFF)
        }
        if (zones.size != old) img.page(ZONE_FIRST, create = true)[0] = zones.size
    }

    // ============================================================== scan lists
    fun decodeScanLists(): MutableList<Any?> {
        if (!img.has(SCAN_BLOCK)) return ArrayList()
        val p = img.page(SCAN_BLOCK)
        val n = if (p[0] != 0xFF) p[0] else 0
        val out = ArrayList<Any?>()
        for (i in 1..minOf(n, 71)) {
            val o = 57 * i - 56
            if (o + 57 > 0xFFF) break
            val chans = ArrayList<Any?>()
            for (s in 0 until 15) {
                val v = u16(p, o + 0x1A + s * 2)
                if (v == 0 || v == 0xFFFF) break
                chans.add(v)
            }
            out.add(linkedMapOf<String, Any?>("index" to i, "name" to decodeStr(p.bytes(o, 11)), "channels" to chans))
        }
        return out
    }

    /**
     * Edit scan lists. Layout confirmed against 25 CPS-written lists on real hardware: name(11) at +0,
     * count at +0x0B = channels+1, channel numbers (u16 LE, 0-filled) at +0x1A, 15 slots. Every other
     * byte of a record is preserved.
     */
    fun applyScanLists(lists: List<Any?>) {
        if (lists.isEmpty() && !img.has(SCAN_BLOCK)) return
        if (lists.size > SCAN_MAX) throw PlanError("too many scan lists (${lists.size} > $SCAN_MAX)")
        val p = img.page(SCAN_BLOCK, create = true)
        val old = if (p[0] != 0xFF) p[0] else 0
        val cur = decodeScanLists().associate { asInt(it.obj()["index"])!! to it.obj() }
        for ((i0, x) in lists.withIndex()) {
            val i = i0 + 1
            val sl = x.obj()
            val extra = sl.keys - setOf("index", "name", "channels")
            if (extra.isNotEmpty()) throw PlanError("scan list $i: unknown field(s) ${extra.sorted()}")
            if (sl.containsKey("index") && asInt(sl["index"]) != i)
                throw PlanError("scan list position $i has index ${sl["index"]}: channels refer to scan lists by number, " +
                    "so renumbering is refused; keep index == position")
            val o = 57 * i - 56
            val rec = p.sub(o, 57)
            if (i > old) {
                if (old != 0) rec.put(0, p.bytes(57 * old - 56, 57)) else rec.fill(0, 57, 0)
                rec.fill(0, 11, 0)
                rec[0x0B] = 1
                rec.fill(0x1A, 30, 0)
            }
            val c: Map<String, Any?> = cur[i] ?: mapOf("name" to null, "channels" to null)
            if (sl["name"] != c["name"]) {
                val nm = sl["name"] as? String
                if (nm.isNullOrEmpty()) throw PlanError("scan list $i needs a name")
                checkAscii(nm, 11, "scan list $i name")
                rec.put(0, encodeStr(nm, 11, 0x00, terminate = false))
            }
            val ch = (sl["channels"] as? List<*>) ?: emptyList<Any?>()
            if (!same(ch, c["channels"])) {
                if (ch.size > SCAN_SLOTS) throw PlanError("scan list $i: at most $SCAN_SLOTS channels")
                if (ch.any { !isInt(it) || (it as Number).toLong() !in 1L..MAX_CHANNELS.toLong() })
                    throw PlanError("scan list $i: channel numbers must be integers 1..$MAX_CHANNELS")
                rec[0x0B] = ch.size + 1
                val blob = ByteArray(30)
                ch.forEachIndexed { k, v -> System.arraycopy(le(asInt(v)!!, 2), 0, blob, k * 2, 2) }
                rec.put(0x1A, blob)
            }
        }
        for (i in lists.size + 1..old) p.fill(57 * i - 56, 57, 0)
        if (lists.size != old) p[0] = lists.size
    }

    // ============================================================ radio settings
    fun decodeSettings(): MutableMap<String, Any?> {
        if (!img.has(SET_BLOCK)) return LinkedHashMap()
        val p = img.page(SET_BLOCK)
        val d = LinkedHashMap<String, Any?>()
        d["power_on_line1"] = decodeStr(p.bytes(0x001, 14))
        d["power_on_line2"] = decodeStr(p.bytes(0x00F, 14))
        for (f in SET_FIELDS) {
            val raw = getBits(p, f.off, f.mask)
            d[f.key] = when (f.kind) {
                is BoolK -> raw != 0
                is EnumK -> f.kind.map[raw] ?: raw
                is IntK -> raw + f.add
            }
        }
        return d
    }

    fun applySettings(new: Map<String, Any?>) {
        if (new.isEmpty()) return
        val bad = new.keys - SET_KEYS
        if (bad.isNotEmpty()) throw PlanError("settings: unknown field(s) ${bad.sorted()}")
        val p = img.page(SET_BLOCK)
        val cur = decodeSettings()
        for ((k, off, size) in listOf(Triple("power_on_line1", 0x001, 14), Triple("power_on_line2", 0x00F, 14))) {
            if (new.containsKey(k) && new[k] != cur[k]) {
                val s = (new[k] as? String) ?: ""
                checkAscii(s, 13, "settings $k")
                p.put(off, encodeStr(s, size, 0x00))
            }
        }
        for (f in SET_FIELDS) {
            if (!new.containsKey(f.key)) continue
            val v = new[f.key]
            if (f.kind is BoolK && v !is Boolean) throw PlanError("settings: '${f.key}' must be true/false")
            if (v is Boolean && f.kind !is BoolK) throw PlanError("settings: '${f.key}' must not be true/false")
            if (same(v, cur[f.key])) continue
            val raw: Int = when (f.kind) {
                is BoolK -> if (v as Boolean) 1 else 0
                is EnumK -> {
                    val iv = asInt(v)
                    if (iv != null && iv in f.kind.map) iv else (v as? String)?.let { f.kind.rev[it] } ?: throw PlanError(
                        "settings: '${f.key}' must be one of ${f.kind.map.values.toList()}, got ${repr(v)}")
                }
                is IntK -> {
                    val iv = asInt(v) ?: throw PlanError("settings: '${f.key}' must be an integer")
                    val (lo, hi) = SET_RANGE[f.key] ?: ((0 + f.add) to ((f.mask shr Codec.shiftOf(f.mask)) + f.add))
                    if (iv !in lo..hi) throw PlanError("settings: '${f.key}' must be $lo..$hi, got $iv")
                    iv - f.add
                }
            }
            setBits(p, f.off, f.mask, raw)
        }
    }

    // ============================================================ export/apply
    fun names(): Names {
        fun tab(l: List<Any?>, nameKey: String = "name") = l.associate { asInt(it.obj()["index"])!! to (it.obj()[nameKey] as String) }
        return Names(hashMapOf(
            "talk_groups" to tab(decodeTalkGroups()),
            "rx_groups" to tab(decodeRxGroups()),
            "scan_lists" to tab(decodeScanLists())))
    }

    fun export(): Doc {
        val names = names()
        val doc = LinkedHashMap<String, Any?>()
        doc["radio"] = linkedMapOf<String, Any?>("model" to img.meta["model"], "firmware" to img.meta["firmware"],
            "image_sha256" to img.sha256())
        doc["settings"] = decodeSettings()
        doc["vfo"] = decodeVfo()
        doc["one_key"] = decodeOneKey()
        doc["roaming"] = decodeRoaming()
        doc["aprs"] = decodeAprs()
        doc["dtmf"] = decodeDtmf()
        doc["two_tone"] = decodeTwoTone()
        doc["five_tone"] = decodeFiveTone()
        doc["mdc1200"] = decodeMdc1200()
        doc["analog_contacts"] = decodeAnalogContacts()
        doc["digital_emergency"] = decodeDigitalEmergency()
        doc["encryption_keys"] = decodeEncryptionKeys()
        doc["radio_ids"] = decodeRadioIds()
        doc["quick_messages"] = decodeQuickMessages()
        doc["talk_groups"] = decodeTalkGroups()
        doc["rx_groups"] = decodeRxGroups()
        doc["scan_lists"] = decodeScanLists()
        doc["zones"] = decodeZones()
        doc["channels"] = decodeChannels(names)
        return doc
    }

    /** Apply an exported/edited document to the image. Throws PlanError / CodecError. */
    fun apply(doc: Map<String, Any?>) {
        val extra = doc.keys - setOf("radio", "scan_lists") - SECTIONS.toSet()
        if (extra.isNotEmpty()) throw PlanError("unknown top-level key(s): ${extra.sorted()}")
        val oldNames = names()                     // before any edit: exported names refer to this state
        if ("scan_lists" in doc) applyScanLists(doc["scan_lists"].arr())
        if ("settings" in doc) applySettings(doc["settings"].obj())
        if ("vfo" in doc) applyVfo(doc["vfo"].obj())
        if ("one_key" in doc) applyOneKey(doc["one_key"].obj())
        if ("roaming" in doc) applyRoaming(doc["roaming"].obj())
        if ("talk_groups" in doc) applyTalkGroups(doc["talk_groups"].arr())
        if ("rx_groups" in doc) applyRxGroups(doc["rx_groups"].arr())
        if ("radio_ids" in doc) applyRadioIds(doc["radio_ids"].arr())
        if ("quick_messages" in doc) applyQuickMessages(doc["quick_messages"].arr())
        val names = names()                        // after talk/rx groups are applied
        for ((k, v) in oldNames.tables) names.tables[k + "_old"] = v
        if ("channels" in doc) { checkChannelEmergency(doc); applyChannels(doc["channels"].arr(), names) }
        if ("zones" in doc) applyZones(doc["zones"].arr())
        if ("dtmf" in doc) applyDtmf(doc["dtmf"].obj())
        if ("two_tone" in doc) applyTwoTone(doc["two_tone"].obj())
        if ("five_tone" in doc) applyFiveTone(doc["five_tone"].obj())
        if ("mdc1200" in doc) applyMdc1200(doc["mdc1200"].obj())
        if ("analog_contacts" in doc) applyAnalogContacts(doc["analog_contacts"].obj())
        if ("digital_emergency" in doc) applyDigitalEmergency(doc["digital_emergency"].obj())
        if ("encryption_keys" in doc) applyEncryptionKeys(doc["encryption_keys"].obj())
        if ("aprs" in doc) applyAprs(doc["aprs"].obj())      // last: report channels refer to channel numbers, so the channel list must be final
    }

    // ================================================================== checks
    /** Cross-reference problems in the current image. */
    /** A channel's emergency system is 0 (none) or the number of one of the digital emergency systems, and only a digital channel can use one.
     *  The list checked against is the document's own when it has one, so a system and the channels that use it can be added together.
     *  Values a channel already holds are not re-checked. */
    private fun checkChannelEmergency(doc: Map<String, Any?>) {
        val chans = doc["channels"] as? List<*> ?: return
        val dd = doc["digital_emergency"] as? Map<*, *>
        val systems = if (dd != null && dd.isNotEmpty()) dd["systems"] as? List<*> else null
        val limit = systems?.size ?: (decodeDigitalEmergency()["systems"] as? List<*>)?.size ?: 0
        val cur = decodeChannels().associateBy { asInt(it.obj()["number"]) }
        for (c in chans) {
            if (c !is Map<*, *> || !c.containsKey("emergency_system")) continue
            val v = c["emergency_system"]
            val was = cur[asInt(c["number"])]?.obj()?.get("emergency_system") ?: 0
            if (same(v, was)) continue
            val n = c["number"]
            val iv = if (isInt(v)) asInt(v) else null
            if (iv == null || iv !in 0..limit) throw PlanError("channel $n: 'emergency_system' must be 0 (none) or the number of an emergency system (1 to $limit)")
            if (iv != 0 && !isDigitalMode(c["mode"])) throw PlanError("channel $n: only a digital channel can use an emergency system")
        }
    }

    fun check(): List<String> {
        val probs = ArrayList<String>()
        val nch = channelCount()
        val tg = decodeTalkGroups().map { asInt(it.obj()["index"])!! }.toSet()
        val rxg = decodeRxGroups().map { asInt(it.obj()["index"])!! }.toSet()
        val rids = decodeRadioIds().map { asInt(it.obj()["index"])!! }.toSet()
        for (z in decodeZones().map { it.obj() })
            for (c in z["channels"].arr())
                if (asInt(c)!! > nch) probs.add("zone ${z["number"]} '${z["name"]}': channel $c does not exist (only $nch channels)")
        val roam = decodeRoaming()
        val rch = roam["channels"].arr().size
        val rzn = roam["zones"].arr()
        for (z in rzn.map { it.obj() })
            for (m in z["channels"].arr())
                if (asInt(m)!! !in 1..rch) probs.add("roaming zone ${z["index"]} '${z["name"]}': channel $m does not exist (only $rch roaming channels)")
        if (rzn.isNotEmpty() && asInt(roam["zone"])!! !in 1..rzn.size)
            probs.add("roaming: the selected zone ${roam["zone"]} does not exist (only ${rzn.size} roaming zones)")
        val nde = (decodeDigitalEmergency()["systems"] as? List<*>)?.size ?: 0
        for (c in decodeChannels().map { it.obj() }) {
            val es = asInt(c["emergency_system"]) ?: 0
            if (es > nde) probs.add("channel ${c["number"]} '${c["name"]}': emergency system $es does not exist (only $nde emergency systems)")
        }
        val nek = (decodeEncryptionKeys()["keys"] as? List<*>)?.size ?: 0
        for (c in decodeChannels().map { it.obj() }) {
            val ek = asInt(c["encryption_key"]) ?: 0
            if (ek > nek && isDigitalMode(c["mode"])) probs.add("channel ${c["number"]} '${c["name"]}': encryption key $ek does not exist (only $nek key slots)")
        }
        (decodeAprs()["report_channels"] as? List<*>)?.forEachIndexed { i, n ->
            if ((asInt(n) ?: 0) > nch) probs.add("APRS report channel ${i + 1}: channel $n does not exist (only $nch channels)")
        }
        for (sl in decodeScanLists().map { it.obj() })
            for (c in sl["channels"].arr())
                if (asInt(c)!! > nch) probs.add("scan list ${sl["index"]} '${sl["name"]}': channel $c does not exist (only $nch channels)")
        for (x in decodeChannels()) {
            val d = x.obj()
            val num = asInt(d["number"])!!
            if (isDigitalMode(d["mode"])) {
                val idx = txIndex(num)
                if (idx != 0 && idx !in tg) probs.add("channel $num '${d["name"]}': tx contact index $idx is not a defined talk group")
                val rg = asInt(d["rx_group"])
                if (rg != null && rg != 0 && rg !in rxg) probs.add("channel $num '${d["name"]}': rx group $rg is not defined")
            }
            val r = asInt(d["radio_id_index"])
            if (r != null && rids.isNotEmpty() && r !in rids && (r + 1) !in rids)
                probs.add("channel $num '${d["name"]}': radio id index $r matches no radio id")
        }
        return probs
    }
}
