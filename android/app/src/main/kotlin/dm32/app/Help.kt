package dm32.app

/** Plain-language explanations shown by the ⓘ buttons. Where this project has not confirmed what a radio does, the text says so. */
object Help {
    private val BUTTON_ACTIONS = "What each action does:\n" +
        "• none: the key does nothing.\n• power select: cycles transmit power (low, mid, high).\n• volt: shows the battery voltage.\n" +
        "• talkaround: transmits on the receive frequency, bypassing a repeater.\n• digital encrypt: turns DMR encryption on or off.\n" +
        "• call: starts a call to the selected contact.\n• vox: turns voice-activated transmit on or off.\n• vfo/mem: switches between frequency mode and channel mode.\n" +
        "• alarm: sends the emergency alarm.\n• one-touch call 1–5: calls a stored quick-call contact.\n• sms: opens text messages.\n• csv contacts: opens the contact list.\n" +
        "• zone up / down: moves to the next or previous zone.\n• scan: starts or stops scanning.\n• record switch, previous / next record: voice recording controls.\n" +
        "• fm radio / fm search: the broadcast FM receiver.\n• gps information: shows the position screen.\n• monitor: opens the squelch so you can hear weak signals.\n" +
        "• switch main channel: swaps the A and B channels.\n• lone work: turns the lone-worker timer on or off.\n• keypad lock: locks the keys.\n" +
        "• nuisance channel delete: temporarily removes the current channel from scanning.\n• tbst send: sends the 1750 Hz repeater tone burst.\n• aprs send: sends an APRS position report.\n" +
        "• channel type: switches the channel between analog and digital.\n• display mode: changes how the screen is laid out.\n• ctc scan / ctc setting: look for or set a CTCSS tone.\n" +
        "• silent tone: mutes the key beeps.\n• roaming: moves between repeaters automatically.\n• sub ptt: uses the second PTT.\n" +
        "• analog scramble switch: turns analog voice scrambling on or off.\n• one key scan freq: scans for a frequency in one press.\n• flashlight: the built-in light.\n• man down alarm: the fall alarm."

    private val COLOURS = "Choices: white, black, orange, red, yellow, green, cyan, blue."

    private val settings: Map<String, String> = mapOf(
        "power_on_line1" to "The first line of text shown when the radio starts, if the power-on screen is set to Message. Short text only.",
        "power_on_line2" to "The second line of the start-up message.",
        "power_on_interface" to "What the radio shows when it switches on.\n• picture: the start-up picture.\n• message: your two lines of text.\n• battery: the battery level.",
        "allow_reset" to "Whether the radio's menu lets someone reset it to factory settings. Turn this off if the radio is handed to other people.",
        "auto_power_off" to "Switches the radio off by itself after this long with no use. Off keeps it on until you turn it off.",
        "backlight_brightness" to "How bright the screen is, from 1 (dimmest) to 6 (brightest). Brighter drains the battery faster.",
        "backlight_duration_raw" to "How long the screen stays lit after a key press. This is the number stored in the radio; this project has not worked out which number means how many seconds, so change it in small steps and check the radio.",
        "callsign_colour" to "Colour of the caller's name or ID on the screen during a DMR call. $COLOURS",
        "standby_text_colour" to "Colour of the text on the idle screen. $COLOURS",
        "menu_exit_time" to "Seconds of inactivity before the menu closes by itself and the radio returns to the main screen.",
        "channel_a_colour" to "Text colour of the channel name on line A (the upper channel). $COLOURS",
        "channel_b_colour" to "Text colour of the channel name on line B (the lower channel). $COLOURS",
        "zone_a_colour" to "Text colour of the zone name on line A. $COLOURS",
        "zone_b_colour" to "Text colour of the zone name on line B. $COLOURS",
        "gps_enabled" to "Turns the radio's GPS receiver on. It uses a little more battery, and is needed for position reports and the GPS screen.",
        "gps_distance_imperial" to "Show distances in miles instead of kilometres.",
        "gps_mode" to "Which satellite systems the receiver uses.\n• gps: the US system.\n• bds: the Chinese BeiDou system.\n• gps+bds: both, which usually locks on faster.",
        "gps_speed_unit" to "Unit for speed on the GPS screen: kph, mph or kts (knots).",
        "gps_display_dms" to "Show coordinates as degrees, minutes and seconds instead of decimal degrees.",
        "utc_offset" to "Your time zone as hours from UTC (for example -5 for US Eastern standard time, +1 for central Europe). The radio uses it to turn GPS time into local time. It doesn't switch for daylight saving by itself.",
        "gps_report_interval_s" to "How often, in seconds, the radio sends its position when position reporting is on.",
        "private_call_match" to "Only answer private (one-to-one) DMR calls addressed to this radio's ID and matching a contact you have stored.",
        "group_call_match" to "Only hear group calls whose talk group matches one of your configured receive groups.",
        "call_hold_time_s" to "How many seconds the radio stays on a call's talk group after the call ends, so a reply goes to the same group.",
        "active_retries" to "How many times the radio retries a call that doesn't get an acknowledgement before it gives up.",
        "auto_key_lock" to "Locks the keypad automatically after the delay below, so keys aren't pressed in a pocket.",
        "knob_lock" to "When the keypad locks, also lock the volume and channel knobs.",
        "side_key_lock" to "When the keypad locks, also lock the side keys.",
        "auto_lock_delay_s" to "Seconds of inactivity before the keypad locks itself (needs auto key lock on).",
        "sk1_short" to "The action for a short press of side key 1.\n\n$BUTTON_ACTIONS",
        "sk1_long" to "The action for a long press of side key 1.\n\n$BUTTON_ACTIONS",
        "sk2_short" to "The action for a short press of side key 2.\n\n$BUTTON_ACTIONS",
        "sk2_long" to "The action for a long press of side key 2.\n\n$BUTTON_ACTIONS",
        "p1_short" to "The action for a short press of programmable key P1 on the keypad.\n\n$BUTTON_ACTIONS",
        "p1_long" to "The action for a long press of programmable key P1.\n\n$BUTTON_ACTIONS",
        "p2_short" to "The action for a short press of programmable key P2 on the keypad.\n\n$BUTTON_ACTIONS",
        "p2_long" to "The action for a long press of programmable key P2.\n\n$BUTTON_ACTIONS",
        "long_press_time" to "How many seconds a key must be held to count as a long press, from 1 to 5.",
    )

    fun setting(key: String): String? = settings[key]

    private val titles: Map<String, String> = mapOf(
        "power_on_line1" to "Message line 1", "power_on_line2" to "Message line 2", "power_on_interface" to "Start-up screen",
        "allow_reset" to "Allow factory reset", "auto_power_off" to "Auto power-off", "backlight_brightness" to "Brightness",
        "backlight_duration_raw" to "Backlight time (raw value)", "callsign_colour" to "Caller name colour", "standby_text_colour" to "Idle text colour",
        "menu_exit_time" to "Menu timeout (s)", "channel_a_colour" to "Channel A colour", "channel_b_colour" to "Channel B colour",
        "zone_a_colour" to "Zone A colour", "zone_b_colour" to "Zone B colour", "gps_enabled" to "GPS on", "gps_distance_imperial" to "Distances in miles",
        "gps_mode" to "Satellite system", "gps_speed_unit" to "Speed unit", "gps_display_dms" to "Coordinates as degrees/minutes/seconds",
        "utc_offset" to "Time zone (hours from UTC)", "gps_report_interval_s" to "Position report interval (s)", "private_call_match" to "Private calls: match contacts only",
        "group_call_match" to "Group calls: match receive groups only", "call_hold_time_s" to "Call hold time (s)", "active_retries" to "Call retries",
        "auto_key_lock" to "Lock keypad automatically", "knob_lock" to "Also lock the knobs", "side_key_lock" to "Also lock the side keys",
        "auto_lock_delay_s" to "Lock delay (s)", "sk1_short" to "Side key 1: short press", "sk1_long" to "Side key 1: long press",
        "sk2_short" to "Side key 2: short press", "sk2_long" to "Side key 2: long press", "p1_short" to "P1: short press", "p1_long" to "P1: long press",
        "p2_short" to "P2: short press", "p2_long" to "P2: long press", "long_press_time" to "Long-press time (s)",
    )

    fun settingTitle(key: String): String = titles[key] ?: key.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** The settings screen's sections, in order; anything not listed here lands in "Other". */
    val SETTING_SECTIONS: List<Triple<String, String, List<String>>> = listOf(
        Triple("Start-up and power", "start-up screen, message, auto power-off, reset", listOf("power_on_interface", "power_on_line1", "power_on_line2", "auto_power_off", "allow_reset")),
        Triple("Display", "brightness, backlight, colours, menu timeout", listOf("backlight_brightness", "backlight_duration_raw", "menu_exit_time", "callsign_colour", "standby_text_colour",
            "channel_a_colour", "channel_b_colour", "zone_a_colour", "zone_b_colour")),
        Triple("GPS", "receiver, units, time zone, reporting", listOf("gps_enabled", "gps_mode", "gps_speed_unit", "gps_distance_imperial", "gps_display_dms", "utc_offset", "gps_report_interval_s")),
        Triple("DMR calls", "call matching, hold time, retries", listOf("private_call_match", "group_call_match", "call_hold_time_s", "active_retries")),
        Triple("Keypad lock", "automatic locking and what it covers", listOf("auto_key_lock", "auto_lock_delay_s", "knob_lock", "side_key_lock")),
        Triple("Programmable keys", "side keys, P1 and P2", listOf("sk1_short", "sk1_long", "sk2_short", "sk2_long", "p1_short", "p1_long", "p2_short", "p2_long", "long_press_time")),
    )

    private val labels: Map<String, String> = mapOf(
        "DMR ID" to "The number that identifies a DMR radio or talk group on the network (up to 8 digits). For a contact it is that person's radio ID; for a talk group it is the group's ID, for example 91 for Worldwide.",
        "Callsign (max 7)" to "The contact's amateur callsign, up to 7 characters. Shown on the screen with their name during a call.",
        "City" to "Where the contact is. Optional; stored on the radio but only used for display.",
        "State / province" to "The contact's state or province. Optional.",
        "Country" to "The contact's country. Optional.",
        "Remark" to "A free note about the contact. Optional.",
        "Notes (optional)" to "Anything you want to remember about this preset, such as which radio or event it is for.",
        "Notes" to "Anything you want to remember about this preset, such as which radio or event it is for.",
        "RX MHz" to "The frequency the radio listens on, in megahertz, for example 146.520.",
        "TX MHz (blank = same)" to "The frequency the radio transmits on. Leave it blank to transmit on the receive frequency. For a repeater it differs from RX by the offset (for example +0.6 MHz on 2 m).",
        "TX MHz" to "The frequency the radio transmits on, in megahertz. For a repeater it differs from RX by the repeater offset.",
        "RX tone (e.g. 100.0 or D023N)" to "A tone the radio must hear before it opens the speaker, so you only hear stations that send it. A CTCSS tone in hertz (for example 100.0) or a digital code such as D023N (N is normal, I is inverted). Blank means no tone needed.",
        "RX tone" to "A tone the radio must hear before it opens the speaker. A CTCSS tone in hertz (for example 100.0) or a digital code such as D023N (N normal, I inverted). Blank means no tone needed.",
        "TX tone" to "A tone the radio sends with your voice, which most repeaters need before they will relay you. A CTCSS tone in hertz (for example 100.0) or a digital code such as D023N. Blank means none.",
        "Color code (0-15)" to "A DMR setting that must match the repeater or hotspot (0 to 15, usually 1). A radio with the wrong colour code is ignored by the repeater.",
        "Talk group name" to "A label for the talk group this channel transmits to. If a talk group with this ID already exists, that one is used.",
        "Talk group DMR ID" to "The network ID of the talk group this channel transmits to.",
        "Power" to "Transmit power. Low saves battery and reduces interference over short distances; high reaches further. mid is in between.",
        "Bandwidth" to "How wide the signal is. 12.5k is narrowband and the usual choice for DMR and most modern repeaters; 25k is wide band, as used on some analog channels. It should match the stations you talk to.",
        "Time slot" to "DMR repeaters carry two conversations at once, in time slot 1 and time slot 2. It must match the slot your talk group uses on that repeater.",
        "Transmit talk group" to "The DMR talk group your voice is sent to when you press PTT on this channel.",
        "Call type" to "How a call is addressed.\n• group: to everyone listening on that talk group.\n• private: one-to-one to a single radio.\n• all: to every radio on the system.",
        "Build it from" to "Where the preset's starting contents come from: nothing (scratch), the data loaded in the app now, a backup file, or a live radio that is read when you create it.",
        "Replace the whole list when importing" to "Off: the imported contacts are merged into your list by DMR ID, updating existing entries. On: the imported list replaces your whole list.",
        "Name of the copy" to "The name for the duplicate. Preset names must be unique.",
    )

    fun label(label: String): String? = labels[label]

    const val CHANNEL_NAME = "The name shown on the radio's screen, up to 16 characters."
    const val TALK_GROUP_NAME = "A label for this talk group, up to 16 characters, shown on the radio when you select or receive it."
    const val CONTACT_NAME = "The contact's name as the radio shows it, up to 15 characters, plain letters and numbers only."
    const val QUICK_MESSAGES = "Canned text messages you can send from the radio with one pick, such as \"Running late\". The radio keeps up to 20, each up to 127 characters of plain letters, numbers and punctuation. Removing one moves the later ones up."
    const val QUICK_MESSAGE_TEXT = "The message as it will be sent, up to 127 characters, plain letters, numbers and punctuation only."
    const val ZONE_NAME = "The name of this zone, up to 11 characters. A zone is a group of channels you can switch between together."
    const val PRESET_NAME = "A name for the preset, up to 40 characters. Names must be unique."
}
