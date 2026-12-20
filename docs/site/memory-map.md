---
title: Memory map
section: Radio reference
order: 3
---
# Memory map

The radio exposes flash regions that the protocol reads and writes by address. The tools use three of them. Each range below was reported by the radio itself during the handshake (see the [protocol](#/docs/protocol): V-frames `0A`, `0E` and `0F`), and the first two also match the region table inside the application firmware.

| Region | Start | End | Contents |
|---|---|---|---|
| Configuration | `0x001000` | `0x0C8FFF` | The codeplug: 200 pages of 4 KB (800 KB) |
| Start-up picture | `0x150000` | `0x175FFF` | 240 × 320 RGB565 picture, 153,600 bytes, then spare space |
| Contact database | `0x278000` | `0x6DBFFF` | DMR contacts, about 4.4 MB |

The radio has other flash regions (the firmware's own table lists several). These tools neither read nor write them, and this project doesn't document them.

## Pages and logical blocks

The configuration region is divided into 200 physical pages of 4096 bytes. **The last byte of each page (`+0xFFF`) is that page's logical block id.** `00` and `FF` mean the page is free. The physical position of a block can change (the radio moves pages when it rewrites them), so tools must find a block by its id, not by where it was last time. Ids are unique; a duplicate is treated as corruption.

To locate every block, read the last byte (`+0xFFF`) of each of the 200 pages.

## Logical blocks used by these tools

| Id | Holds |
|---|---|
| `0x02` | Calibration. **Never written.** |
| `0x04` | Radio settings, power-on text |
| `0x0F` | Receive groups |
| `0x11` | Scan lists |
| `0x12`–`0x41` | Channels (48 pages) |
| `0x42`, `0x43` | Per-channel transmit-contact table (channels 1-2047, 2048 and up) |
| `0x44` | Talk groups |
| `0x5C`–`0x64` | Zones |
| `0x67` | The radio's own DMR IDs |

Other ids exist (menus, APRS, key maps, and so on). They are carried through untouched.

## State the radio rewrites by itself

Two reads taken without any editing can still differ: the radio updates bytes in its settings block (for example one byte at offset `0xA4` of block `0x04`) and the first zone block (the currently selected zone). A tool that compares images should compare by logical id and report byte offsets so these are recognisable.

## Writable set

Edits are only allowed to touch blocks `0x12`–`0x44`, `0x04`, `0x0A` (command line only so far), `0x0F`, `0x11`, `0x5C`–`0x64` and `0x67`.
