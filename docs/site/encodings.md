---
title: Encodings
section: Radio reference
order: 5
---
# Encodings

## Frequencies

Four bytes of **packed BCD, little-endian**, in units of **10 Hz**. Take the frequency in MHz, multiply by 100,000 and write it as eight decimal digits; the digits are stored two per byte with the **least significant byte first**.

| Frequency | Eight digits | Stored bytes |
|---|---|---|
| 145.500 MHz | `14550000` | `00 00 55 14` |
| 446.00625 MHz | `44600625` | `25 06 60 44` |

`FF FF FF FF` means "no transmit frequency" (receive only). Any other value containing a non-decimal nibble is invalid.

Precision matters: 446.00625 MHz must survive a round trip. The tools convert through exact decimal arithmetic (round half up at 10 Hz), never through binary floating point.

## CTCSS and DCS tones

Two bytes, `low high`:

- `FF FF` or `00 00`: no tone.
- **CTCSS**: the tone in tenths of hertz as four BCD digits, with the two bytes in little-endian order. 67.0 Hz is 670, digits `0670`, stored `70 06`. 100.0 Hz is 1000, digits `1000`, stored `00 10`. Range 0.1 to 299.9 Hz.
- **DCS**: the high byte has **bit 7 set**; **bit 6 marks an inverted code**; the low nibble of the high byte is the first octal digit. The low byte holds the second digit in its upper nibble and the third in its lower nibble. `D023N` is `23 80`, and `D023I` is `23 C0`. Each digit must be 0 to 7.
- Anything else is reported as `raw:XXXX` (the two bytes in hex) and preserved byte for byte.

## Text

Names are **plain printable ASCII**. Each field has a fixed width and padding byte (`00` or `FF` depending on the field). A name that fills the entire field has **no terminator**: a 16-character channel name uses all 16 bytes. Decoders stop at the first `00`, drop `FF` padding bytes and trim spaces. Encoders refuse non-ASCII characters and over-long names instead of truncating.

## Bit fields

Many options share a byte, selected by a bit mask. Writers must read-modify-write, change only the masked bits and refuse values that don't fit the mask. A few options are stored twice (for example the compander and PTT-ID display flags are repeated in a second byte) and both copies must be written.

## Integers

Lengths and counts are little-endian; DMR IDs are 24-bit little-endian (1 to 16,777,215).
