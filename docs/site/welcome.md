---
title: Welcome
section: Start here
order: 1
---
# DM-32UV Tools

Open-source tools and documentation for programming the DM-32UV DMR/analog handheld from a browser, an Android phone or a command line, without the vendor's Windows-only software.

> **Unofficial.** This project is not made, endorsed or supported by the radio's manufacturer. "Baofeng", "Pofung" and "DM-32UV" are names of products made by other companies and are used here only to say which radio the tools work with. Use everything here at your own risk (see [Safety](#/docs/safety)).

## What you can do

| | Web app | Android app | Command line |
|---|---|---|---|
| Read and back up the whole radio | yes | yes | yes |
| Edit channels, zones, talk groups, settings | yes | yes | yes (YAML) |
| Contacts (add, delete, CSV import and export) | yes | yes | yes |
| Share channels, talk groups, zones and contacts as QR codes | yes | yes | yes (text) |
| Review every change before writing, verified writes | yes | yes | yes |
| Restore a backup (never touches calibration) | yes | yes | yes |
| Replace the start-up picture | yes | yes | yes |
| Presets, per-item undo, live update mode | no | yes | no |

The web app runs **entirely in your browser**. Your radio's data is read over USB by the page itself, kept in memory, and is never uploaded anywhere. There is no account, no server component and no analytics.

## Where to start

- New here? Read the [quick start](#/docs/quick-start), then [Safety](#/docs/safety).
- Curious how it works? The **Radio reference** section documents the serial protocol, the memory map, every data structure and how each was found.
- Want to build on it? See [Contributing](#/docs/contributing) and [Testing](#/docs/testing).

## What this project is not

It does not change the radio's firmware. Writing a *codeplug* (the radio's configuration) is a normal, supported operation; replacing *firmware* is a different and riskier job that this project documents ([Firmware](#/docs/firmware)) but does not perform.
