---
title: Firmware
section: Reverse engineering
order: 2
---
# Firmware

This project does **not** change firmware. This page records what is publicly known and what offline analysis of the stock firmware file showed, in case it helps someone who wants to.

## The processor is not ARM

The radio's main chip is a **C-SKY CK803S** core (a 32-bit RISC design) in a Chinese DMR system-on-chip (*public docs*: HR_C7000, about 168 MHz). `arm-none-eabi-gcc` and ARM disassemblers are useless. You need a **csky-elf** toolchain; binutils builds readily and a full GCC can be built from source. To disassemble, wrap the raw image in an ELF with the right machine flags so the disassembler decodes the CK803 32-bit opcodes.

## The update file

- Update files carry a **256-byte header** starting with the ASCII text `BFUV32-V2`, filled with `FF`, with the marker `END` near the end. The header has no checksum or length field that was needed.
- The rest is the **raw application image**, **not encrypted**, linked to run at `0x0300C000`. A file offset maps to an address with `address = offset − 0x100 + 0x0300C000`.
- Version strings are plain text inside the image.

## Layout (public docs and analysis)

| Region | Address | Notes |
|---|---|---|
| Bootloader | `0x03000000`–`0x0300BFFF` (48 KB) | Separate from the application. A bad application flash should not brick it |
| Application | from `0x0300C000` | The firmware itself |

The reset code at the start of the application sets up the processor status register, stack, vector base and cache controller, then copies tables to RAM. It matches public hardware documentation.

## The programming protocol lives in the application

The code that answers `PSEARCH`, `PASSSTA`, `SYSINFO`, the V-frames and `PROGRAM` is in the application image. Strings in literal pools point to it, which is how the handler was located. Reading it showed, for example:

- which V-frame ids exist and which memory ranges they report;
- that the V-frames are answered only before programming mode starts (the cause of an early bug in the tools).

## Update mode

Holding a key combination while switching on (*public docs*: PTT and a side key) starts the bootloader's update mode, which uses a YMODEM-style transfer at 115,200 baud. A ROM-level serial recovery path is also reported to exist.

## Where this stands

Firmware work is **paused**. No custom firmware has been built and nothing was flashed. Before anyone flashes: take full backups of the program flash and the data flash with tools that have been checked, understand the recovery path, and expect that mistakes can render a radio unusable.

## Redistribution

Vendor firmware files are the vendor's property. They are not included in this project and must be obtained from the official source or the community archives that already host them.
