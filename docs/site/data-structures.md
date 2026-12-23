---
title: Data structures
section: Radio reference
order: 4
---
# Data structures

How each kind of configuration data is laid out inside the logical blocks (see the [memory map](#/docs/memory-map)). Offsets are in bytes from the start of a record unless stated. Where a detail is only taken from public documentation and not confirmed on a real radio it is marked **derived**.

## Channels (blocks `0x12`–`0x41`)

- The channel count is a 16-bit little-endian value at the start of block `0x12`; `FFFF` means none. Up to 4000 channels are supported.
- A record is **48 bytes**. In the first block the records start at offset `0x10` (84 fit); in each following block they start at `0` (85 per block).
- Channels are numbered from 1.

| Offset | Size | Field |
|---|---|---|
| `0x00` | 16 | Name (ASCII; a full 16-character name has no terminator) |
| `0x10` | 4 | Receive frequency (BCD, see [encodings](#/docs/encodings)) |
| `0x14` | 4 | Transmit frequency (`FF FF FF FF` = receive only) |
| `0x18` | 1 | High nibble: mode (0 analog, 1 digital, 2 fixed analog, 3 fixed digital). Low bits: power (0 low, 1 mid, 2 high), transmit inhibit, lone worker |
| `0x19` | 1 | Bandwidth (bit 7: 0 = 12.5 kHz, 1 = 25 kHz, **derived**), include-in-scan flag, scan list number |
| `0x1A`–`0x1C` | | Talkaround inhibit, APRS receive, emergency options, squelch level, APRS report mode |
| `0x1D` | 1 | Analog: VOX, scramble, compander, talkback. Digital: encryption, short-data confirm, direct TDMA, time slot, colour code |
| `0x1F` | 1 | Analog: PTT-ID display and ID number. Digital: private-call confirm and receive group number |
| `0x20` | 1 | Digital only: **APRS report channel**, 0 to 7 (the vendor software shows 1 to 8) |
| `0x21` | 2 | Receive tone |
| `0x23` | 2 | Transmit tone |
| `0x26`–`0x27` | | Receive squelch mode, tuning step, signalling type |
| `0x29` | 1 | PTT-ID type |
| `0x2A` | 1 | Encryption key number (digital) |
| `0x2B` | 1 | Which of the radio's own DMR IDs this channel uses. On the firmware tested the numbering starts at **0**, although public documentation left that open. `FF` = none |

Some options exist twice in the record (compander and PTT-ID display); the radio expects both copies to agree, so writers must update both.

### Transmit contact table (blocks `0x42`, `0x43`)

A digital channel's transmit talk group is **not** in the channel record. Blocks `0x42` and `0x43` hold a two-byte entry per channel (channels 1 to 2047 in `0x42`, the rest in `0x43`): a 12-bit index into the talk-group list, with the top nibble of the first byte as the high bits.

## Talk groups (block `0x44`)

Fixed 24-byte entries; the first begins at offset 1 and the others at `25 + (n−2) × 24`. Each holds a name (16 bytes at +1), a 24-bit little-endian DMR ID (+`0x12`) and a call type (+`0x15`): 3 private, 4 group, 5 all call. Free slots start with `00` or `FF`.

## Receive groups (block `0x0F`)

A receive group is a named list of DMR IDs the radio will accept in addition to the channel's transmit talk group. A channel refers to one by number (0 = none).

## Scan lists (block `0x11`)

Up to 71 lists in the block (the tools write 32), each **57 bytes** starting at `57 × n − 56`: an 11-byte name and up to 15 channel numbers (16-bit, little-endian) starting 26 bytes in. A list ends at the first `0000` or `FFFF`.

## Zones (blocks `0x5C`–`0x64`)

- The zone count is the first byte of block `0x5C`.
- A zone record is **145 bytes**: an 11-byte name, then at +`0x10` the member count (at most 64) and 16-bit channel numbers from +`0x11`.
- 28 zones fit in a block (the first block starts at offset `0x10`). Up to 250 zones are supported.

## Quick text messages (block `0x0A`)

The canned messages the radio can send. Confirmed by two captures (a factory radio and a write made by the vendor software).

- **Byte 0** is the number of messages. The radio reads only that many slots, so a message stored past the count is invisible.
- **Bytes 1–15** are an unknown header. Leave them alone.
- **Slots** are numbered from 1 and are **129 bytes** each, starting at offset `0x10`: one status byte, then 128 text bytes. Slot `n` starts at `129 × n − 113`. There are at most 20.
- The **status byte equals the number of characters** in the message. The two captures settle this: 12 for a 12-character message, 1 for a one-character one.
- **Text** is printable ASCII. Writers differ in what follows it: the factory image pads with `00`, the vendor software writes `00` then `FF`, and other tools use `FF`. Read the text up to the first `00` or `FF`. At most **127 characters** fit.
- Removing a message from the middle means moving the later ones up, so slots stay contiguous.

## The radio's own DMR IDs (block `0x67`)

A count byte, then 16-byte records from offset `0x10`: a 24-bit ID, a 12-byte name and padding.

## Settings (block `0x04`)

About 40 options are decoded: power-on message and picture, display brightness and colours, key assignments, GPS options, auto power-off, and so on. They are bit fields at fixed offsets. The **i** buttons in the apps explain each one, and the key assignment values are listed there. Bytes not yet understood are carried through unchanged, which is what makes read-edit-write safe.

The radio also stores state in this block (one byte at `0xA4`) that changes while it runs.

### One-key operation (settings block)

Three tables sit in block `0x04`: Analog Call at `0x120`, One Touch Call at `0x200` and Fun+ at `0x230`.

**Analog Call:** four entries of two bytes, `[call type][call ID]`. The call type is 0 off, 1 DTMF encode, 2 Two Tone encode, 3 Five Tone special call. The ID is 1-based into the stored items of that type: 1 to 16 for DTMF codes, 1 to 32 for Two Tone encode entries and for Five Tone special calls, and 0 means none. Offline vendor saves confirmed it: choosing DTMF gave `01`, Two Tone `02` and Five Tone `03` in the first byte, and the ID list's first entry gave `01` in the second byte. The list's last entry gave `10` (DTMF) or `20` (the other two). Setting a type back to off, or changing the type, clears the ID to 0, and the ID is only available once the type isn't off. Rows are two bytes apart (row 2 gave `0x122` and `0x123`). The older notes called the layout contradictory because a factory dump read `01 01 02 01 03 01 00 00`; that decodes cleanly as DTMF #1, Two Tone #1, Five Tone special call #1 and an unused row, once the enum includes type 3. This tool refuses an ID beyond the list for its type and a non-zero ID on an off row, and only checks a row it changes.

## Contacts

See [Contacts](#/docs/contacts) for the user-facing rules and the [memory map](#/docs/memory-map) for where they live. Entries are 92 bytes; 44 fit in each 4 KB block after a 16-byte header; the first block's header holds the entry count.

## Unknown and derived

- Bandwidth polarity, the DMR ID index base and several settings were written down from public documentation and later checked against what a real radio displays; anything unverified is carried through untouched.
- Rarely used areas (menu configuration, the other key maps) are not decoded. The APRS fields inside the settings block are decoded; see below.

## APRS (inside the settings block)

The APRS settings sit in block `0x04` after the ordinary settings. Offsets below are within the block and were confirmed by changing one field at a time in the vendor software and comparing its saved files; the bytes at `0x303`-`0x305` and `0x31A`-`0x31F` are unknown and are never written.

| Offset | Size | Meaning |
|---|---|---|
| `0x301` | 1 | Scheduled send interval, in units of 30 seconds (0 = off) |
| `0x302` | 1 | Bit 0: fixed beacon on. Other bits are kept as they are |
| `0x306` | 9 | Latitude as ASCII text, for example `12.345678`, padded with zeros |
| `0x30F` | 1 | Latitude hemisphere, ASCII `N` or `S` (zero when unset) |
| `0x310` | 9 | Longitude as ASCII text, for example `123.45678` |
| `0x319` | 1 | Longitude hemisphere, ASCII `E` or `W` (zero when unset) |
| `0x320` | 16 | Eight report channels, each a 16-bit little-endian **channel number** (1-based; 0 = the current channel) |
| `0x330` | 1 | Repeater active delay in units of 100 ms (0 = off) |
| `0x331` | 1 | Bit 0: call type, 1 = group, 0 = private |
| `0x332` | 3 | Upload DMR ID, 24-bit **little-endian** |

**Per-channel report channel.** A digital channel picks which of the eight report channels it uses in byte `0x20` of its record. The vendor software offers 1 to 8 and stores 0 to 7: one Down press gave `01`, two gave `02`, four gave `04`, and the last entry gave `07`. Choosing the report mode alone changed only the mode bits, and an analog channel has no such list. Your radio's real bytes agreed (all zero). This tool keeps a value it can't produce through unrelated edits and refuses to set one outside 0 to 7. The channel CSV has no column for it that we could confirm, so it isn't in the CSV.

Report channels are channel numbers, so removing a channel clears or renumbers them like zone and scan-list members. A radio fresh from the factory has a send interval of 0, the fixed beacon bit set, unset hemispheres and an upload ID of 456.

## DTMF (block 0x06)

The DTMF block holds the sixteen stored codes, the timing and behaviour settings, and four 16-character codes. Offsets were confirmed by changing every field of the vendor software's DTMF dialog and comparing its saved files, then checked against the lowest and highest option of every dropdown. The bytes at `0x10D`, `0x10F` and after `0x150`, and the analog contact names from `0x200`, are not touched.

| Offset | Size | Meaning |
|---|---|---|
| `0x000` | 16 x 16 | The sixteen stored codes (encode entries), 16 bytes each |
| `0x100` | 1 | Pre-carrier time: milliseconds = 50 x byte - 450 (byte 15 to 109, so 300 to 5000 ms) |
| `0x101` | 1 | First digit time: 100 + 50 x byte ms (byte 0 to 18, so 100 to 1000 ms) |
| `0x102` | 1 | Send duration: 80 + 10 x byte ms (byte 0 to 192, so 80 to 2000 ms) |
| `0x103` | 1 | Send interval: 80 + 10 x byte ms (byte 0 to 192, so 80 to 2000 ms) |
| `0x104` | 1 | Auto reset time in seconds (1 to 255) |
| `0x105` | 1 | Bit 0: side tone. The other bits are kept as they are |
| `0x106` | 3 | Self ID, three digits, one byte each |
| `0x109` | 1 | Group code: `0xFF` = off, `0x0A` to `0x0F` = A, B, C, D, `*`, `#` |
| `0x10A` | 1 | Interval sign: `0x0A` to `0x0F` = A, B, C, D, `*`, `#` |
| `0x10B` | 1 | Auto answer: 0 = off, 1 = alert tone, 2 = alert tone and acknowledgement |
| `0x10C` | 1 | PTT ID pause in seconds: 0 = off, otherwise 5 to 75 |
| `0x10E` | 1 | Dial code minimum duration: 25 + 25 x byte ms (byte 0 to 99, so 25 to 2500 ms) |
| `0x110` | 16 | PTT ID up code |
| `0x120` | 16 | PTT ID down code |
| `0x130` | 16 | Stun code |
| `0x140` | 16 | Kill code |

A code is one byte per character: `0` to `9` are `0x00` to `0x09`, `A` to `D` are `0x0A` to `0x0D`, `*` is `0x0E` and `#` is `0x0F`. It ends at the first byte above `0x0F`. The vendor software pads with `0xFF`; a radio may mark an unused entry as `0xFF` followed by zeros, which reads the same. A value outside the ranges above is shown as `raw:N` and left alone unless you change that field.

The "Special Call" dialog's "other side code" is not in this block. Changing it changed bytes on a page of the vendor file that matches none of the radio blocks we read, so no radio location is known and the app does not edit it.

## Two Tone (block 0x03)

Mapped offline: every control of the vendor software's Two Tone window was set to a distinct value, then to its first and last option, and the saved files were compared. The command line and both apps edit it. A real radio's block matches this layout, including the header, the decode table and the encode entries.

| Offset | Size | Meaning |
|---|---|---|
| `0x001` | 1 | Number of encode entries, 1 to 32 |
| `0x030` | 1 | Pre-carrier time, 100 ms units, 0 to 50 (0.0 to 5.0 s) |
| `0x031` | 1 | First tone duration, 100 ms units, 5 to 40 |
| `0x032` | 1 | Second tone duration, 100 ms units, 5 to 40 |
| `0x033` | 1 | Long tone duration, 100 ms units, 5 to 100 |
| `0x034` | 1 | Interval time, 100 ms units, 0 to 20 |
| `0x036` | 1 | Polite wait time, 100 ms units, 0 to 50 |
| `0x037` | 4 x 2 | Tone frequencies A, B, C and D, little-endian, in tenths of a hertz, 2885 to 31068 (288.5 to 3106.8 Hz) |
| `0x03F` | 1 | Bit 0: idle ack. Bit 1: side tone |
| `0x040` | 1 | Auto reset time in seconds, 1 to 255 |
| `0x041` | 4 x 4 | Decode table, four rows of four bytes: decode format, call type, reply, one unused byte |
| `0x220` | 32 x 40 | Encode entries, 40 bytes each, up to 32 |

A decode format is two letters packed into one byte: the first tone's letter in the high nibble and the second tone's in the low one, with A = 0 to D = 3. A-B is `0x01`, A-C `0x02`, B-C `0x12`, B-D `0x13` and C-A `0x20`. `0xFF` is "None" and `0x3F` is "Long D". The list in the vendor software has further "Long" options whose bytes were not seen. A call type is 0 = none, 1 = call alert, 2 = voice call alert, 3 = select call. A reply is 0 = no, 1 = yes; a radio may hold `0xFF` there for an unused row.

An encode entry is a 16-character name in UTF-16LE (32 bytes), a type byte (0 = dual tone, 1 = single tone; a radio may hold `0xFE` for dual), a second byte that is not used, the first tone frequency and the second tone frequency as little-endian tenths of a hertz, and two unused bytes. A radio's entries hold the frequency itself rather than a letter, so an entry set to "A and B" holds the current A and B values. In single tone mode the vendor software greys out the second frequency but keeps its value. The entry frequencies accept the same range as A to D.

## Five Tone (block 0x03, from 0x730)

Five Tone shares block `0x03` with Two Tone and starts right after the 32 Two Tone encode entries. Mapped offline: every control of the vendor software's Five Tone window was set to distinct values, then to the first and last option of each list, one control at a time where two shared a byte, and the saved files were compared. The command line, the web app and the Android app edit it, except the shared byte described at the end.

| Offset | Size | Meaning |
|---|---|---|
| `0x730` | 5 | Self ID code, five digits, one digit per byte |
| `0x735` | 1 | Decode standard, 0 to 7: ZVEI1, ZVEI2, ZVEI3, CCIR1, CCIR2, CCIR3, EEA, EIA |
| `0x736` | 1 | Decode response, 0 to 2: none, alert tone, alert tone and ack |
| `0x73A` | 1 | Pre-carrier time, stored as ms / 50 + 9: 15 (300 ms) to 109 (5000 ms), in 50 ms steps |
| `0x73B` | 1 | Auto reset time in seconds, 1 to 255 |
| `0x73C` | 1 | Delay time after send code, ms / 10, 1 to 255 (10 to 2550 ms) |
| `0x73D` | 1 | PTT ID pause in seconds: 0 is off, otherwise 5 to 75 |
| `0x73E` | 1 | First delay time, ms / 10, 1 to 255 (10 to 2550 ms), **and** the side tone setting. See below |
| `0x750` | 8 x 16 | Message codes, 16 bytes each |
| `0x7D0` | 16 | PTT ID start (BOT) encode ID, up to 16 digits, `0xFF` after the last one |
| `0x7E0` | 2 | BOT encode standard (0 to 7), tone length (ms / 10, 3 to 10) |
| `0x7F0` | 16 | PTT ID end (EOT) encode ID, same format |
| `0x800` | 2 | EOT encode standard, tone length |
| `0x820` | 32 x 48 | Special calls, 48 bytes each, up to `0xE20` |

A **message code** entry is a function byte (0 squelch, 1 all call, 2 emergency alarm, 3 stun, 4 kill, 5 wake up, 6 group call), a decode response byte (0 to 2; the software forces 2 for stun, kill and wake up and shows it greyed for the others), then the code in 12 bytes: up to 12 symbols, `0` to `9` as 0 to 9 and `A` to `F` as 10 to 15, with `0xFF` after the last one. The last two bytes of the entry are not used.

A **special call** entry is a call type byte (`0xFF` off, 0 ANI, 1 data transmission), the other side code in the next five bytes (up to five symbols, `0xFF` padded), the middle delimiter (0 none, 1 to 6 for A to F), the encode standard (0 to 7), the tone length (ms / 10, 3 to 10), seven unused bytes, the data transmission code in 16 bytes at offset `0x10` (up to 16 symbols, `0xFF` padded) and a 16-character ASCII name in the last 16 bytes. The vendor software pads a short name with `0x00`; a radio can hold `0xFF`.

**Not settled.** The side tone checkbox and the First Delay Time list both write byte `0x73E` in the vendor software: the last one changed wins. Setting First Delay Time alone gives `ms / 10`, and ticking Side Tone alone gives 2 where the default is 1, so one of them is probably misplaced by the vendor software, and which one is not known without testing a radio. A real radio holds `0xFF` at `0x73F`, and the response bytes (`0x736` and each message code's second byte) read `0xF1` where the software writes 1, so a value can carry bits the vendor software never produces. Any value outside the lists above should be shown as it is and kept unless changed. The self ID takes only five digits. A real radio's special calls can be unprogrammed, with every byte `0xFF` including the name.

## MDC1200 (block 0x06, from 0xA20)

MDC1200 shares block `0x06` with DTMF. The vendor software calls it "BDC1200" in its menus. Mapped offline: every control of its BDC1200 window was set to distinct values, then to the first and last option of each list, then each ID was bisected to its limit, and the contact table was added to, edited and deleted from, comparing the saved files page by page. The radio baseline holds the same layout, with ten default contacts.

| Offset | Size | Meaning |
|---|---|---|
| `0xA20` | 2 | Personal ID, little-endian. The vendor software accepts 0001 to DEEE and refuses 0000 and anything above DEEE |
| `0xA22` | 2 | Group ID: the low byte at `0xA22` and the low nibble of `0xA23`, so 12 bits, 000 to EEE. The high nibble of `0xA23` is `E` in files the vendor software writes (the group travels as `Exxx`) and `0` on the radio baseline; we change only the low 12 bits |
| `0xA24` | 1 | Pre-carrier time: `ms / 50 + 9`, so 300 to 5000 ms is 15 to 109 |
| `0xA25` | 1 | Bit 0 PTT beep tone, bit 1 PTT ID decode. The other six bits are not used by the vendor software (`1` in its files, `0` on the baseline) and are never written |
| `0xA26` | 1 | Bit sync length, 0 to 96 |
| `0xA27` | 1 | Auto reset time in seconds, 1 to 255 |
| `0xA28` | 1 | PTT ID pause time in seconds: 0 is off, otherwise 5 to 75 |
| `0xA90` | 1 | Contact count, 1 to 64 (the vendor software will not delete the last contact). `0xA91` to `0xA93` always hold `00 01 00` and are never written |
| `0xAA0` | 20 each | Contact entries |

A **contact** entry is a 16-byte ASCII name (zero-terminated when shorter than 16, with no terminator when exactly 16), the ID as a little-endian 16-bit value, one padding byte and a type byte (0 private, 1 group, 2 all). A private ID is 0001 to DEEE (typed as four hex digits; the vendor software resets it to 0001 when a contact changes to private). A group ID is `Exxx`, so E000 to EFFF: the first digit is fixed, and typing `F123` gives `E123`. An all-call is always `EFFF` and its ID cannot be edited. The vendor software leaves stale bytes after a short name's terminator and writes `00 E0 FF 00` into the entry it vacates when a contact is deleted; we zero-fill a name and blank vacated entries the way we do for the other lists.

**Not settled.** The settings group ID accepts up to EEE while a group contact's ID accepts up to EFFF; the cause is not known. The upper bits of `0xA25` and the padding byte of a contact entry are not understood and are left alone.

## Analog Contacts (block 0x06, from 0x200)

The analog quick-call list shares block `0x06` with DTMF and MDC1200. Mapped offline: contacts were added, edited and deleted in the vendor software's Analog Contacts page and the saved files compared page by page. Only page `0xE` (block `0x06`) changed, and only between `0x1FF` and `0x9FF`.

| Offset | Size | Meaning |
|---|---|---|
| `0x1FF` | 1 | Contact count, 1 to 64 (the vendor software will not delete the last contact). This settles the spec's open question about this byte: it counts these contacts, not talk groups |
| `0x200` | 32 each | Contact entries, up to 64, so the list ends at `0x9FF` |

A **contact** entry is a 16-byte ASCII name (zero-terminated when shorter than 16, with no terminator when exactly 16), then the ID as five bytes holding one decimal digit each, most significant digit first, padded with `0xFF` (so 7 is `07 ff ff ff ff`, and 12345 is `01 02 03 04 05`), then eleven bytes the vendor software leaves at `0xFF` and the radio holds at `0x00`. The vendor software limits the ID to 1 to 99999 (typing 0 gives 1), the name to 16 characters, and it refuses a name or an ID that another contact already has ("ID already exists", "The name already exists"). Deleting a contact shifts the later ones up, lowers the count and leaves the vacated entry as `0xFF` in the name and ID. The software leaves stale bytes after a short name's terminator; we zero-fill a name. A real radio's stale name bytes after the terminator are never read. We write only the name and the five ID bytes of an entry we change, and a count change, so the eleven trailing bytes are never touched.

**Not settled.** A non-ASCII character in a name (typing an accented letter in the vendor software added nothing), and whether an empty name is refused or silently reverted: we refuse an empty name.

## Digital emergency systems (block 0x10, from 0x000)

Block `0x10` holds three unrelated things: the digital emergency systems from `0x000`, an analog emergency list (around `0x0AC`), and the encryption keys from `0x300`. This tool reads and writes only `0x000` to `0x09F`. The rest of the block is carried through a write unchanged, keys included, so a write of block `0x10` sends the whole page back exactly as the radio gave it.

There is **no count byte**. Eight 20-byte entries start at `0x000`; an entry is in use when its 20 bytes are not all `0x00` and not all `0xFF`. The vendor software treats the used entries as a list: a new entry is created in the next slot, and deleting one moves the later entries up and fills the vacated slot with `0xFF`.

| Offset | Size | Field |
|---|---|---|
| `+0x00` | 10 | Name, ASCII, zero-padded, at most 10 characters (a longer name is cut) |
| `+0x0A` | 1 | Alarm type: 0 None, 1 Only Whistle, 2 Normal, 3 Secret, 4 Secret With Voice, 5 Alarm Whistle |
| `+0x0B` | 1 | Alarm mode: 1 Emergency Alarm, 2 Alarm Call, 3 Emergency Call |
| `+0x0C` | 2 | Revert channel, little-endian: 0 for none, otherwise the **absolute channel number** (1-based). Only digital channels are listed |
| `+0x0E` | 1 | Retries, 1 to 15, stored as the number |
| `+0x0F` | 1 | Not changed by any vendor control (5 by default). Never written |
| `+0x10` | 1 | **HOT MIC duration**, 0 to 11 for 10 to 120 seconds: `(raw + 1) * 10` |
| `+0x11` | 1 | Bit 0 is the **Auto Emergency Call** switch. Bits 7 to 1 carry data on a real radio (it holds `0xFF` where the vendor software writes `0x01`), so only bit 0 is changed |
| `+0x12` | 1 | **Alarm Call Number**, 1 to 255, stored as the number |
| `+0x13` | 1 | **RX Duration Time**, 0 to 11 for 10 to 120 seconds: `(raw + 1) * 10` |

A new entry created in the vendor software is the name `Sys N`, type 0, mode 3, no revert channel, retries 5, `+0x0F` = 5, hot mic raw 0, flags 0, alarm call number 1, RX duration raw 0.

**Mapped by changing one control at a time in the vendor software and comparing saved files.** The field names in the older protocol notes were shifted against the vendor software's labels: what those notes call "Emergency Calls Number" at `+0x10` is the vendor's HOT MIC Duration, and the old "RX Duration" at `+0x12` is the Alarm Call Number. Both mappings agree on the bytes; this page uses the vendor's labels. Which control the vendor software enables depends on the alarm type and mode (Retries only for the Emergency Alarm and Alarm Call modes, the others when an alarm type is chosen), but every value is stored whichever controls are enabled, and this tool does not enforce those rules.

**Not settled.** The byte at `+0x0F`. The analog emergency list: the vendor software has no page for it, so its layout cannot be confirmed from saved files and this tool leaves it alone.

**Per-channel emergency fields.** They share byte `0x1B` of the channel record: bit 7 is Emergency Indicator, bit 6 is Emergency Ack, and bits 4-0 are the emergency system, stored as the 1-based position in this list (0 means none). Saved vendor files confirm it: indicator alone gave `0x80`, indicator with the first or second system gave `0x81` and `0x82`, and indicator, ack and the first system gave `0xC1`. Only a digital channel has a system. Bit 5 is unknown and is never changed. Removing a system sets the channels that used it to none and moves channels on later systems up. The tool refuses a system number beyond the list, and `check` reports a channel whose stored number is beyond it.

## Encryption keys (block 0x10, from 0x300)

The keys share block `0x10` with the emergency systems. Eight entries of 44 bytes (`0x2C`) start at `0x300`, so entry *n* (1-based) begins at `0x300 + (n - 1) * 0x2C` and the last one ends at `0x45F`. **Mapped offline** by choosing each type in the vendor software's Digital Encrypt Systems dialog, typing keys and comparing saved files.

| Offset | Size | Field |
|---|---|---|
| `+0x00` | 1 | Entry ID, 1 to 8. The vendor dialog's "Encryption ID" list sets this byte. An empty slot has `0x00` here |
| `+0x01` | 10 | Name, ASCII, zero-padded, at most 10 characters (an 11th typed character is dropped) |
| `+0x0B` | 1 | Type: 0 None, 1 Custom, 2 ARC4, 3 AES128, 4 AES256 |
| `+0x0C` | 32 | Key bytes, placed as described below |

**Key placement depends on the type.** The key is typed as hex digits and stored as bytes, two digits per byte.

| Type | Longest key | Placement |
|---|---|---|
| AES256 | 64 digits (32 bytes) | **Right-aligned** in the 32-byte field, so it ends at `+0x2B`; the bytes before it are `0x00` |
| AES128 | 32 digits (16 bytes) | **Right-aligned** within the first 16 bytes, so it ends at `+0x1B` |
| ARC4 | 10 digits (5 bytes) | **Left-aligned** from `+0x0C` |
| Custom | 14 digits (7 bytes) | **Left-aligned** from `+0x0C` |

A key with an odd number of digits gets a leading `0` digit. Anything typed beyond the longest key is dropped. Choosing the type None clears the key bytes. A full-length key fills its field exactly, so the alignment only shows on a shorter key.

**Quirk of the vendor dialog.** Its Key Value field starts out holding a `1` once a type is chosen, and typing appends after it. A key left alone is therefore stored as the single byte `0x01` at the end of the field. This tool never uses that default.

**Empty slots.** A fresh vendor file has all-`0x00` entries after the used ones. Real radios also hold erased slots whose bytes are `0xFF` after the ID byte, so an empty slot is one whose ID byte is `0x00`, whatever follows it. Both fills must be kept as they are unless the slot is edited.

**Not settled.** What the vendor software does to a channel that uses an entry when that entry is deleted, and whether the channel's key number (record byte `0x2A`) counts the entry ID or the slot position. They agree in every file seen, because each entry's ID equals its position, and this tool keeps it that way.

**Handling.** Keys are secrets. The design rule for this tool is that no export, share, preset or log carries key bytes.
