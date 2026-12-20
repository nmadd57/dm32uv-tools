---
title: Vendor programming software
section: Reverse engineering
order: 1
---
# The vendor programming software (CPS)

The manufacturer's *customer programming software* is a Windows program that reads and writes the radio over the same serial cable. It is the reference behaviour that community tools are measured against.

## What it does

- Reads and writes the whole codeplug, the contact database, and (in some versions) the start-up picture.
- Stores configurations in its own file format.
- Talks to the radio with the protocol described in [Serial protocol](#/docs/protocol).

## Running it without Windows

The program runs under **Wine** in a Linux container, with the serial adapter passed through to the container. The approach that worked:

1. Build a container image with Wine, a virtual display and a remote desktop server (RDP) so the program's window can be reached.
2. Pass the serial device into the container and map it to a Windows COM port inside Wine.
3. Create the Wine prefix once, keep it in a volume, and launch the program from the desktop session, not at container start.
4. Mount a host folder as a Windows drive so saved files appear on the host.

Pitfalls met along the way:

- **A container that launches Wine headless before any display exists** crashes immediately. Start Wine from the session (an `.xsession` file) instead.
- **Containers on SELinux hosts** need labelling relaxed for device and volume access.
- **A device node visible on the host may not be visible inside another sandbox.** Check which namespace you are in before debugging the cable.
- **Windows serial settings in Wine:** the port must be mapped (`COM3` for example), and the program must be told that port.

## Why replace it

It's Windows-only, slow to start under emulation, has no scripting, no diff, no way to review a write, and cannot be used from a phone. The tools in this project reproduce its read and write behaviour so they can replace it for everyday work.

## Studying it

Packet captures of the program's serial traffic are the most reliable way to learn the protocol. A pair of serial adapters in a loop, or a software serial port that logs both directions, is enough. The community protocol documents were written this way.
