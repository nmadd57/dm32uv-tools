---
title: Vendor software feature map
section: Reverse engineering
order: 5
---
# What the vendor software can edit, and how much of it we cover

This page lists everything the manufacturer's programming software offers, taken from the program's own menu and dialog text. That tells us **what** it edits, not **how** each part is stored. Storage details live in the [data structures](#/docs/data-structures) and [memory map](#/docs/memory-map) pages, and several are still only partly confirmed against hardware.

How to read the status column:

- **Done** means read, edit and write are implemented and tested in the command line, the web app and the Android app.
- **Command line** means it works there but the apps don't have it yet.
- **Not yet** means the layout is documented in the protocol notes (some only "derived" from the vendor software) but nothing is implemented.

## Editors

| Area | What it holds | Status |
|---|---|---|
| Channel | Analog and digital channels | Done |
| VFO A / VFO B | The two free-tuning channels | Not yet |
| Zone | Named groups of channels | Done |
| Scan | Scan lists | Done |
| Roaming zone, roaming channel | Repeater roaming lists | Not yet (record sizes confirmed, fields derived) |
| Radio information | Radio name and similar text | Partly, through settings |
| Option features | Display, power-on, GPS, audio and many other settings | Done for 38 settings; more exist |
| Key function, one-key operation | What each programmable key does | Not yet |
| APRS | Beacon timing and the fixed position | Not yet |
| DMR ID | The radio's own DMR IDs | Done |
| Talk groups | Transmit contacts | Done |
| CSV contacts | The large contact database | Done |
| RX group list | Receive groups | Done |
| Digital emergency, digital encrypt | Emergency systems and privacy keys | Not yet (keys are secrets and need extra care) |
| Quick text messages | Canned messages, up to 20 | Command line |
| DTMF, two-tone, five-tone, MDC-style signalling | Analog signalling tables | Not yet |
| Analog contacts | Names for analog calls | Not yet |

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
| CSV import and export of channels, zones and the other lists | Not yet. The vendor columns are known (name, type, frequencies, power, bandwidth, scan list and so on), so a compatible format is possible |
| Insert, move up, move down, delete all | Partly (add, remove and undo are done; reordering is not) |
| Model variants with different frequency ranges | Not yet. Different variants cover different bands, so a warning when a channel is outside the radio's range would be useful |

## Where to go next

The best value for the effort, roughly in order:

1. **Quick text messages in the apps.** The command-line version is done and checked against real data, so only the apps' screens and parity tests remain.
2. **Channel and zone CSV import and export,** matching the vendor's columns. It needs no hardware knowledge and makes moving from the vendor software painless.
3. **Frequency-range warnings** for a channel outside the radio's bands.
4. **VFO, roaming, APRS position, key functions.** Layouts exist in the notes, but several are only derived, so each needs a read-only check against a real radio before any write.
5. **DTMF and the other analog signalling tables.**
6. **Encryption keys,** last, because a mistake there is silent and the keys are sensitive.

Call recordings and the voice and font download are only worth attempting after capturing the vendor software's serial traffic for them. See [methodology](#/docs/methodology).
