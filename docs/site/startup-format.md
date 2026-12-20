---
title: Start-up picture format
section: Radio reference
order: 6
---
# Start-up picture format

| | |
|---|---|
| Region | `0x150000`–`0x175FFF` (reported by V-frame `0E` during the handshake) |
| Picture size | 240 × 320 pixels (width × height), portrait |
| Pixel format | 16 bits per pixel, **RGB565**, **little-endian**, **red in the top five bits** |
| Data size | 153,600 bytes (240 × 320 × 2), rows from the top, no header |
| Write blocks | 37 blocks of 4096 bytes and one of 2048 bytes. The last 2 KB of the 152 KB of picture space is not touched |

A pixel's two bytes are `low high`; `high` holds red in bits 7..3 and the top three green bits in bits 2..0; `low` holds the lower three green bits in bits 7..5 and blue in bits 4..0.

## How it was determined

The first guess had blue in the top bits, and a picture that showed gold text on the radio rendered with blue text on the computer. Swapping the channels made the rendering match the radio's own screen. The picture is therefore documented as confirmed on one unit, and the tools keep a switch for the other order.

## When the radio won't report the region

The region is announced only during the handshake (see the [protocol](#/docs/protocol)). A tool that asks after entering programming mode gets an empty answer and must not conclude that the region is missing. The tools also refuse to touch a radio whose reported range isn't the expected one.

## Making a picture

Scale or crop any image to 240 × 320, convert each pixel to RGB565 and write two bytes per pixel as above. The tools offer *fit* (the whole picture with black bars) and *fill* (crop to cover).
