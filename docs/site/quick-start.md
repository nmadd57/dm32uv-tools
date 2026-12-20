---
title: Quick start
section: Start here
order: 2
---
# Quick start (web app)

## What you need

- A **Chromium-based browser** (Chrome, Edge, Brave, Opera, or Chrome on Android). Other browsers cannot open USB serial devices, but can still open backup files and use the demo.
- The radio's **programming cable** (a USB-to-serial cable ending in the two-pin K plug) and a USB port. Most of these cables contain a CH340 chip; the browser asks you to choose it.
- The radio, charged and switched on in **normal mode** (not firmware-update mode).

## First read

1. Plug the cable into the radio and the computer, and switch the radio on.
2. Open the app and press **Read radio**. Choose the serial port when the browser asks.
3. Wait about 80 seconds. Don't touch the radio or unplug anything. The progress bar shows each step: configuration, then contacts.
4. The Radio tab now shows what was loaded. **Press Save backup** and keep the `.dm32bak` file somewhere safe before you change anything.

## Edit

Use the **Channels**, **Talk groups**, **Contacts** and **Settings** tabs. Edits only change the copy in your browser. The **Review** button in the header counts them, and **Undo** steps back.

## Write

1. Open **Review**. Every change is listed item by item, compared with what was read from the radio.
2. Fix anything under *cross-reference problems* (for example a zone that points to a deleted channel).
3. Press **Write to the radio** and confirm. Each changed block is written and then read back and compared. If anything differs the write stops with an error.
4. Switch the radio off and on to be sure it picks everything up.

## Try it without a radio

**Radio → More → Load the demo radio** loads a fictional codeplug and sends writes to a simulator, so you can explore every screen safely.

## If something goes wrong

See [Troubleshooting](#/docs/troubleshooting).
