# Android app: design

Goal: configure channels, radio settings, DMR channels and talk groups; share channels by QR; back up and
restore the radio. This repository is the reference implementation and test oracle; the app is a port.

## Constraints that shape the design
* Radio link is the CH340 USB-serial programming cable (115200 8N1, 4 KB pages, ~80 s for a full read).
  The phone needs a USB-OTG adapter. Library: `mik3y/usb-serial-for-android` (supports CH340).
* The radio has no wireless programming path; the app must hold the USB connection for the whole read/write
  and survive being backgrounded (foreground service while connected).
* Writes are page-atomic (4 KB) but a multi-page edit is not transactional: a disconnect mid-write can leave
  e.g. a channel block updated and the zone block not. The app must therefore always keep a pre-write backup
  and offer "restore" when it detects an interrupted write.

## Decision (taken): Kotlin port of the core
The core is ported (`android/core`) and verified against the Python reference; the table records why.

## Options that were weighed
| Option | For | Against |
|---|---|---|
| **A. Port `dm32/` to Kotlin (recommended)** | small APK, no runtime, idiomatic, easy to contribute to | ~1,500 lines to port; risk of divergence |
| B. Embed this Python with Chaquopy | zero duplicate logic | +15-20 MB, Python-on-Android build complexity, callback bridge for serial |

Divergence risk in A is controlled by the golden vectors (`tools/make_vectors.py`): the Kotlin core must
reproduce, for each scenario, the same changed-page set and final image SHA-256, plus the codec and share
vectors. The Python suite stays the source of truth.

## Modules (option A)
    core/   pure Kotlin/JVM, no Android deps: codec, Image, Codeplug (patch encoders), ops, share, bundle
    link/   Radio protocol over an interface SerialPort { read, write, close }; a SimSerial for tests
    app/    Android: USB permission + SerialPort impl, Compose UI, ML Kit QR scan, ZXing QR render

`core` and `link` are unit-tested on the JVM against the vectors and the simulator, so most of the app is
verifiable without a phone or a radio.

## Screens
1. **Connect**: detect cable, request USB permission, identify radio (model/firmware), "Read radio".
2. **Channels**: list/search; edit; add analog; add DMR (talk group picker, color code, slot); delete (with the
   zone/scan-list renumbering preview); multi-select -> Share.
3. **Zones / Scan lists / Talk groups / RX groups / Radio IDs**.
4. **Settings**: power-on text, display, GPS, key assignments.
5. **Share**: show QR (animated if multi-part); scan QR -> preview what will be added -> import.
6. **Backup / Restore**: `.dm32bak` through the system file picker / share sheet; restore shows the page diff.
7. **Review & write**: field-level diff, page list, "Write" with progress; verify and power-cycle prompt.

## Safety rules (implemented in `core/Writer.kt`, tested against the simulator)
* Work on an in-memory copy of a full read; a write is refused if the radio no longer matches that read.
* Edits write only changed pages from an allow-list of blocks, each verified by read-back; calibration
  (block 0x02) is never written. The firmware string must match the base read.
* Restore writes any config block of a verified backup (same model and firmware) except calibration, and the
  app never offers to restore calibration at all (the CLI has an explicit opt-in).
* The app saves a `.dm32bak` safety backup to its private storage on every radio read.
* All imported data (QR, backups) is untrusted: sizes capped, checksums verified, unknown fields rejected,
  and everything still passes the normal codeplug validation before it can reach a page.
* A failed or interrupted write is not transactional across blocks: read the radio again and compare.

## Status
* `core`: done and verified byte-for-byte against the Python reference (21 edit scenarios, 18 must-reject
  cases, codec/share vectors) plus simulator tests for read, write, backup and restore.
* `app`: first version, compiled by CI. The USB layer, camera QR scanning and the UI have **not** been
  exercised on a phone. The demo radio (simulator) exercises everything except USB and camera.
* Keep the app in the foreground during transfers (the screen is held awake); there is no foreground
  service yet.

## Not built yet (in the reference too)
Contact database (92-byte entries, 4.4 MB region) editing and CSV import, remaining settings (APRS,
menus, one-key/Fun+), DTMF, emergency systems, encryption keys, boot image.

## Presets, offline editing and comparing

- **Presets** are stored on the phone (`filesDir/presets/<id>.dm32bak` plus a small `<id>.json` with name, notes, origin
  and summary). A preset file is an ordinary backup bundle, so it can be exported, restored or opened like any backup.
- **Locked presets:** a preset can be given a password. Its `.dm32bak` is then the password-protected container (`Vault`, see
  the backups page) with the notes and summary sealed in the bundle manifest under `preset`, and the `.json` keeps only the name,
  origin, dates and a `locked` hint. The app keeps the password and the opened bundle in memory per preset until the user locks
  it. Password work runs off the main thread (`heavy`), and every password-taking store call proves the password before it
  writes anything.
- **Build** a preset from scratch (an empty plan on top of the bundled fictional template), from the data loaded now, from
  a backup file, or from a live radio. **Update** it from the same kinds of source later.
- **Edit offline**: opening a preset loads it as an offline source (`Source.PRESET`). All editors work; *Save preset* writes
  the edits back. Nothing here needs a radio, and nothing is ever written to a radio from an offline source.
- **Apply** a preset to loaded data: channel plan (channels, zones, scan lists, talk groups, RX groups), settings and/or
  the contact list. The target's own radio IDs and calibration are never touched.
- **Offline backups** can be edited and saved with *Save as backup file*.
- **Compare** shows differences item by item between the app's data and the live radio, the data as loaded, a backup or
  a preset. Items are matched by what they are (channels and zones by name, talk groups by ID and type, contacts by DMR
  ID), so deleting one channel does not make every later channel look changed.

## Edits are visible, and undoable

- Lists (channels, talk groups, zones, contacts) show the edits made since the data was loaded: a deleted item stays in
  place, crossed out and marked "deleted" with **Undo** instead of Delete; new and edited items carry a "new" / "edited"
  mark and an **Undo** button. Undo is `Revert.item` in the core: it makes one item match the loaded version (channels,
  talk groups, zones, scan lists, RX groups and settings by name/ID; contacts by DMR ID), fixing up references by name.
- The compare view has the same per-item **Undo** plus **Undo all**, against whatever it is comparing with.
- Radio IDs are not undone one by one. Calibration is never part of any of this.
- Actions that can't be undone ask first: deleting a preset, clearing loaded data with edits, reading the radio again or
  closing a preset with unsaved edits, and discarding all edits.

## Start-up picture

- The picture is 240 x 320 raw 16-bit colour at `0x150000` (V-frame 0x0E, 153,600 bytes, no header). It is read as 37 full 4 KB
  blocks plus one 2 KB block; writing replaces exactly those bytes and never touches the last 2 KB of the region. The layout
  is documented as derived, and one real DM-32UV (firmware DM32.NRF.01.049) confirmed it: little-endian RGB565 (red in the top
  5 bits). The byte order is still detected from the picture already on the radio, and the colour order and byte order can be flipped in the app (or `--order` / `--endian` on the CLI) until the
  preview of the current picture looks right. A flat or blank picture can't be used to detect anything; the app says so.
- Every read keeps a copy inside the app (`filesDir/splash-backups`), and an upload first reads the radio again and saves that
  as a backup, writes, then reads the picture back and compares it. Restoring is uploading a backup.
- CLI: `splash read -o file.bin [--png file.png]`, `splash show file.bin out.png`, `splash write FILE [--fit] [--yes]`.

## Channels and settings layout

- There is no Zones tab. **Channels** lists the zones as collapsible groups (all collapsed at first; searching opens the groups that
  contain a match), then "No zone" for channels in no zone, and "Deleted channels" (with Undo) when some were removed. A zone
  group's actions are Edit channels, Share and Delete zone; deleted zones stay in the list crossed out with Undo.
- **Settings** is a set of collapsible sections (start-up and power, display, GPS, DMR calls, keypad lock, programmable keys),
  each setting with its title and a small ⓘ right beside it.
