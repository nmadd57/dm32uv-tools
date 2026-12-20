---
title: Hardware overview
section: Radio reference
order: 1
---
# Hardware overview

What follows combines public community documentation with what these tools observed on a real unit. Where something is only documented elsewhere it is marked *public docs*.

## The radio

- Dual-mode (analog FM and DMR) handheld. It identifies itself over the programming port as **`DP570UV`**.
- The main processor is a **C-SKY CK803S** core (a 32-bit RISC design) in a Chinese DMR system-on-chip (public docs name it HR_C7000). The application firmware is linked to run from `0x0300C000`, with a separate bootloader below it (see [Firmware](#/docs/firmware)).
- Configuration lives in external serial flash: the codeplug (settings, channels, zones and so on), the contact database, the start-up picture and other regions described in the [memory map](#/docs/memory-map).

## Ports

- **The side accessory connector (two-pin, Kenwood style):** it takes the speaker and microphone accessories and is also the programming connector. For programming it is used as a **UART** (a serial connection).
- **USB-C on the battery pack** (*public docs*): used to charge. The radio itself has no USB data connection to its processor. A phone or computer talks to the radio only through the serial programming cable.

## The programming cable

A USB-to-serial adapter ending in the K plug. Most are based on a **CH340** chip (USB ID `1a86:7523`) and show up as a plain serial port at **115,200 baud, 8 data bits, no parity, 1 stop bit, no flow control**. Cables based on other chips work the same way as long as they act as a serial port. Raising the DTR and RTS lines when opening the port matches the behaviour of common serial libraries and costs nothing.

The cable carries **data only**. There is no audio on it; see [Audio and Bluetooth](#/docs/audio).

## Modes

- **Normal mode:** the radio runs and answers programming commands.
- **Programming mode:** entered by software (the `PROGRAM` command, see the [protocol](#/docs/protocol)). The radio stays in it until the connection closes or it is power-cycled.
- **Update mode:** a separate bootloader mode for firmware, entered by holding a key combination while switching on (*public docs*: PTT and a side key). Not used by these tools.

## Quirks worth knowing

- The radio is slow to settle after the port opens: wait about 0.4 s, flush, then wait again before the first command.
- After many fast reconnects some radios stop answering until power-cycled.
- The radio updates a few bytes of its own state in the configuration region while it runs (selected zone, for example).
