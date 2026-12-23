---
title: Vendor software feature map
section: Reverse engineering
order: 5
---
# What the vendor software can edit, and how much of it we cover

This page lists everything the manufacturer's programming software offers, taken from the program's own menu and dialog text. That tells us **what** it edits, not **how** each part is stored. Storage details live in the [data structures](#/docs/data-structures) and [memory map](#/docs/memory-map) pages, and several are still only partly confirmed against hardware.

How to read the status column:

- **Done** means read, edit and write are implemented and tested in the command line, the web app and the Android app.
- **Command line** means it works there but the apps don't have it yet (nothing is in that state right now).
- **Not yet** means the layout is documented in the protocol notes (some only "derived" from the vendor software) but nothing is implemented.

## Editors

| Area | What it holds | Status |
|---|---|---|
| Channel | Analog and digital channels | Done |
| VFO A / VFO B | The two free-tuning channels | Yes, on all three: frequencies, mode, power, bandwidth and tones (`dm32 vfo`, a VFO group on the web and Android Channels screens, and the compare and undo views). The VFO talk group and name are not editable. |
| Zone | Named groups of channels | Done |
| Scan | Scan lists | Done |
| Roaming zone, roaming channel | Repeater roaming lists | Yes, on all three: auto roaming, timer, the zone in use, roaming channels (name, RX, TX, colour code, time slot) and zones (up to 16 channels in order). `dm32 roam`, a Roaming group on the web and Android Channels screens, and the compare and per-item undo views. The layout was mapped offline from the vendor software's saved files and matches a real radio's data; writing it to hardware is still untested |
| Radio information | Radio name and similar text | Partly, through settings |
| Option features | Display, power-on, GPS, audio and many other settings | Done for 38 settings; more exist |
| Key function, one-key operation | What each programmable key does | Mostly. The side keys and P1/P2 (short and long press) are settings. One Touch Call (5 entries) and Fun+ (10 entries) are editable on all three platforms. Analog Call (4 entries: type DTMF, Two Tone or Five Tone special call, and the 1-based number of the stored item) is editable too. |
| Transmit block | Making channels receive-only | Yes, on all three: sets the forbid-transmit flag only, so frequencies are kept. Per channel, per selection, per zone or for every channel at once, with manual allows afterwards. Each change is undoable, and blocked channels show a **No TX** flag in the list. |
| APRS | Beacon timing, the fixed position and the digital report settings | Yes, on all three: send interval, fixed beacon, latitude and longitude with hemispheres, repeater delay, call type, upload ID and the eight report channels. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio |
| DMR ID | The radio's own DMR IDs | Done |
| Talk groups | Transmit contacts | Done |
| CSV contacts | The large contact database | Done |
| RX group list | Receive groups | Done |
| Digital emergency systems | Up to 8 alarm setups: name, alarm type and mode, revert channel, retries, hot mic, alarm call number, RX duration, auto call | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio |
| Analog emergency | Analog alarm setups | No. The vendor software has no page for them, so the layout cannot be confirmed (see [data structures](#/docs/data-structures)) |
| Digital encrypt | Privacy keys | Yes: eight slots with name, type and key (AES-256, AES-128, ARC4, Custom). Keys are write-only: never in an export, share or comparison, shown only on request. Not tried on a radio |
| Quick text messages | Canned messages, up to 20 | Done |
| DTMF | Timing, self ID, PTT ID, stun and kill codes, group code, auto answer and sixteen stored codes | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio. The "Special Call" other-side code is not supported: the vendor software keeps it outside the radio blocks we know |
| Two Tone | Timing, tone frequencies A to D, decode table and up to 32 encode entries | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio. The vendor list's "Long A to C" decode formats are not supported |
| Five Tone | Self ID, decode standard and response, timing, eight message codes, PTT ID start and end, 32 special calls | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio. Side tone and first delay time are not editable: the vendor software stores both in one byte and it is not known which is which |
| MDC1200 | Personal and group ID, PTT beep tone and ID decode, pre-carrier, bit sync, auto reset and PTT ID pause, a table of 1 to 64 contacts (private, group or all-call) | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio. Called "BDC1200" in the vendor menus |
| Analog Contacts | The analog quick-call list: 1 to 64 contacts, each a name (1 to 16 plain characters) and a number (1 to 99999), unique among the contacts | Yes, on all three. Layout confirmed offline against the vendor software's saved files. Not yet written to a real radio |

## Tools menu

| Tool | Status |
|---|---|
| Power-on picture | Done |
| Embedded information | Partly |
| Firmware upgrade | Shelved, see [firmware](#/docs/firmware) |
| Record (download call recordings) | Not yet, the protocol for it is not documented |
| Download voice and font | Not yet, the protocol for it is not documented |
| Adjust mode (factory calibration) | Never. The tools protect calibration on purpose |
| Export model | Not looked at |

## File and list handling

| Feature | Status |
|---|---|
| Save and open a configuration file | Done, as images and backup bundles |
| CSV import and export of the contact list | Done |
| CSV import and export of channels and zones | Done, using the vendor's column names. The layout is modelled on the vendor software's own text and has not been checked against a file it wrote, so treat compatibility as likely, not proven. Scan lists, talk groups and the other lists have no CSV yet |
| Insert, move up, move down, delete all | Partly (add, remove and undo are done; reordering is not) |
| Model variants with different frequency ranges | Partly. The five variants' TX ranges are built in and channels outside the chosen one are flagged (advisory only). The radio does not report its variant over the protocol we know, so you choose it |

## Where to go next

Everything the vendor software edits that its saved files let us map is now built. What is left needs the vendor software's serial traffic or a radio to experiment on:

1. **Hardware checks.** Writing keys, roaming, APRS, DTMF, Two Tone, Five Tone, MDC1200, analog contacts, emergency systems and per-channel fields to a real radio, one at a time, after a backup.

Call recordings and the voice and font download are only worth attempting after capturing the vendor software's serial traffic for them. See [methodology](#/docs/methodology).
