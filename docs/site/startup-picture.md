---
title: Start-up picture
section: Using the tools
order: 7
---
# Start-up picture

The picture shown when the radio switches on can be read, saved and replaced.

## Format (confirmed on one radio)

240 × 320 pixels, raw **RGB565, little-endian, red in the top five bits**, no header: 153,600 bytes at memory address `0x150000`. See [Start-up picture format](#/docs/startup-format).

## Backing up

Read it and save the raw `.bin`. A preview is drawn so you can check the colours. If red and blue look swapped on your radio, turn on *Swap red and blue*.

## Replacing

Choose a picture (PNG, JPEG or WebP). It is scaled to 240 × 320, either fitted with black bars or filling the screen, and previewed in the radio's own colour format. When you write:

1. The picture currently on the radio is read and saved to a file first.
2. The new picture is written in 4 KB blocks (the last 2 KB of the region is never touched).
3. It is read back and compared byte for byte.

Switch the radio off and on to see it.

## Notes

- The region is reported by the radio during its handshake. If a radio doesn't report it where expected, the tools refuse to touch it.
- Restore the previous picture by writing the saved `.bin` back (command line: `dm32 splash write old.bin`).
