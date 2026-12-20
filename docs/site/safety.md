---
title: Safety and recovery
section: Start here
order: 3
---
# Safety and recovery

These tools write to a real radio. They are built to be careful, but no software can promise a radio will never misbehave. Read this once.

## Back up first

Before the first write, save a backup (**Radio → Save backup**, or `dm32 backup`). A `.dm32bak` file holds the full configuration region, optionally the contact list, and checksums. Restoring it puts back everything except calibration.

## What the tools will never do

- **Calibration is never written by an edit**, and restoring a backup skips it unless you explicitly ask on the command line. Calibration holds per-radio factory alignment (frequency and power trim). It is the one thing you cannot recreate. Keep a backup of it.
- **Firmware is never touched.** There is no flashing code path in any of the tools.
- **Writes are limited to a known list of configuration blocks** (channels, talk groups, zones, scan lists, receive groups, radio IDs, settings). Anything else is refused.
- **Nothing is written without a preview.** The command line is a dry run unless you pass `--yes`; the apps always show the review screen first.

## How a write is made safe

1. The new data is built offline from the image that was read, changing only the bytes of the fields you edited. Bytes the project does not understand are carried through untouched, so reading and writing back with no edits changes nothing.
2. Before writing, the tool checks that the radio still holds what you originally read for every block it is about to change. If something else changed it, it stops and asks you to read again.
3. Only the blocks that really changed are written, one 4 KB page at a time, and each is read back and compared.
4. Cross-references are checked (zones, scan lists, talk groups, receive groups).

## The radio changes some data by itself

The radio rewrites a few bytes of its own state while you use it (for example the selected zone). Two reads taken minutes apart can therefore differ in a byte or two even if you changed nothing. That is normal; the tools compare by block and show exactly which bytes differ.

## If a radio stops responding

- Switch it off and on. A radio left in programming mode ignores the handshake until it is power-cycled.
- Don't reconnect repeatedly in a tight loop; some radios stop answering after many quick retries.
- Use the stock configuration software or a restore from your backup to put the configuration back.

## Physical safety

Never connect audio equipment to the programming port, and don't key the transmitter into an unsuitable load. The tools never transmit.
