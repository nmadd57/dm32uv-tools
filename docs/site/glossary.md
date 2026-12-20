---
title: Glossary
section: Project
order: 6
---
# Glossary

**A2DP**: Bluetooth Advanced Audio Distribution Profile. A *source* sends audio; a *sink* plays it. Computers can be sinks; most phones can't.

**Base45**: a text encoding designed for QR codes (RFC 9285); the share format uses it.

**BCD (binary-coded decimal)**: each four-bit nibble holds one decimal digit. Frequencies are stored this way.

**Block, logical block**: a 4 KB page of the configuration region identified by the byte at its end. Its physical position can change.

**Calibration**: per-radio factory alignment data (block `0x02`). Never written by these tools.

**Codeplug**: the radio's configuration: channels, zones, contacts, settings.

**Colour code**: a DMR setting (0 to 15) that separates conversations on the same frequency.

**CPS**: the vendor's customer programming software.

**CTCSS / DCS**: sub-audible tones (continuous tone, or digital coded squelch) used to open a receiver's squelch.

**DMR**: Digital Mobile Radio, a two-slot TDMA digital voice standard.

**DMR ID**: a 24-bit number that identifies a radio or a user on a DMR network.

**Golden vectors**: test inputs with expected outputs produced by the reference implementation.

**K plug / accessory connector**: the two-pin connector used for speaker-microphone accessories and programming.

**Programming mode**: the radio state in which it accepts reads and writes of its memory; left by closing the port or power-cycling.

**RGB565**: a 16-bit pixel format with 5 bits red, 6 green, 5 blue.

**Talk group**: a DMR destination that many users listen to; has a name, an ID and a call type.

**Time slot**: DMR carries two independent conversations on one frequency by alternating time slots (TS1, TS2).

**V-frame**: a three-field information query (`56 00 00 00 id`) answered only before programming mode starts.

**Zone**: a named group of channels for easier selection on the radio.
