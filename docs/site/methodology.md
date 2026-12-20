---
title: Reverse-engineering method
section: Reverse engineering
order: 3
---
# Reverse-engineering method

How the knowledge on these pages was gathered, in the order that worked, and the mistakes worth avoiding.

## 1. Start from what others already published

Public protocol write-ups and community memory-layout notes saved weeks. Treat them as **hypotheses**: they were captured on particular firmware versions and some details are marked as derived or unresolved. Everything here was re-checked against a real radio where possible, and the pages say which parts were.

## 2. Read before you write

The first contact with a radio should be read-only: identify it, read its memory, and compare two reads. Two reads of an untouched radio should be nearly identical. The few differences are the radio's own state and tell you what *not* to treat as user data.

## 3. Build a faithful simulator early

A simulator that speaks the protocol lets you test every write path without risking hardware. Make it as strict as the real radio: refuse unknown commands, answer information queries only where the real one does, and fail writes on request to test partial-failure handling. The one time a simulator was too forgiving (it answered region queries after programming mode started, which the real radio doesn't), the tests passed and the real radio failed. Fix the simulator whenever hardware disagrees.

## 4. Patch, don't regenerate

Decode into a model, but write back by changing only the bytes of fields you understand. Unknown bytes are carried through untouched. The strongest test: **read, export, apply with no edits, and require a byte-identical image**. This caught real bugs.

## 5. One implementation as the oracle, others as ports

The Python implementation is the reference. It generates golden test vectors (edit scenarios with the expected resulting image hashes, must-reject cases, codec cases, share payloads). The Kotlin and TypeScript ports must reproduce every vector byte for byte. The vectors use a **fictional** codeplug so they can be published.

## 6. Change one thing, then verify on hardware

The first hardware write was renaming a single channel, then reading everything back and comparing with the original. Writes were verified by an independent re-read, not by the radio's acknowledgement alone. Each new write path (channels, contacts, picture) got the same treatment: a harmless change first, a revert, and a full comparison.

## 7. Use the firmware as ground truth

When the protocol document and the radio disagree, read the firmware. Finding the handler for the information queries explained why a region looked absent: it is answered only before programming mode. Tables of regions, version strings and command strings are plain text in an unencrypted image.

## 8. Visual features need a human check

The start-up picture decoded cleanly in the wrong colour order. Only looking at the radio's screen revealed it. Anything shown on the radio should be confirmed by eye.

## Pitfalls

- **Assuming a missing answer means a missing feature.** Check *when* you asked.
- **Trusting a numeric-looking field's base.** An index may start at 0 or 1; confirm with data from a real radio.
- **Comparing by position.** The radio moves pages; compare by logical block id.
- **Floating-point frequencies.** Use decimal arithmetic.
- **Whitespace "cleanup" of encoded text.** A QR payload that legitimately ends in a space was corrupted by a trim on scan. Strip only line endings.
- **Reconnecting in a loop.** It can wedge the radio until power-cycled.
- **Testing only against the simulator.** Hardware has timing the simulator doesn't.
