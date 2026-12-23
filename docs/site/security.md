---
title: Security and privacy model
section: Project
order: 3
---
# Security and privacy model

## What the apps handle

The configuration of a radio can contain personal information: names, call signs, DMR IDs, frequencies you use, contact lists. Treat backups and shares as personal data. Backups can be [protected with a password](#/docs/backups); shares (QR codes) cannot, so share only what you are happy for the recipient to keep.

## Web app

- **Everything is local.** The site is static files. The content-security-policy allows scripts and styles only from the site itself and **forbids network connections to any other origin**.
- **No storage.** Nothing is kept in the browser between visits. Loaded data disappears when you close or reload the page.
- **Permissions are explicit.** The browser asks before it opens a serial port or the camera. Both are optional.
- **Untrusted inputs.** Backup files, QR codes, CSV files and pictures are treated as hostile: sizes are capped before anything is decompressed, unknown fields and path-like zip entries are rejected, prototype-pollution keys are refused in JSON, and everything goes through the same validation as manual edits before it can reach a page to write.
- **No dynamic HTML from data.** Names from a radio, a QR code or a file are shown as text. The only HTML inserted is the documentation, rendered at build time with raw HTML escaped.
- **CSV exports defuse formulas.** Cells starting with `=`, `+`, `-` or `@` get a leading apostrophe.
- **Dependencies are few** (a UI library, a QR generator, a compression library), installed with scripts disabled and audited in CI.

## Android app

- Needs the USB host feature and the camera (optional). No internet permission is needed for its functions.
- Imported data is validated the same way as in the web app.
- Debug builds are signed with the project's key; install them only from a source you trust.

## Encryption keys

The radio holds up to 8 encryption keys. They are secrets, and the tools treat them that way.

- **A key is write-only data.** The decoded and exported form of a radio carries each slot's name, type, whether a key is set and, for AES keys, a short fingerprint. It never carries key bytes. A weak key (ARC4 or Custom, 5 to 7 bytes) gets no fingerprint, because a fingerprint of a short key would let anyone guess it.
- **New keys enter through one field.** A key is typed or generated (the system's secure random source) and written from a `key` field that exists only in the edited document in memory. Compare shows it as "new key", never its value. Removing or moving a key carries a pointer to the old slot, not the bytes.
- **Showing a key is deliberate.** Both apps ask first, show it for 30 seconds and then hide it. The Android dialogs cannot be screenshotted, and the copy is marked sensitive. The command line prints a key only with `dm32 keys reveal`, and reads a new key from a prompt, a file or the environment, never from an argument.
- **What does not protect a key.** A backup file, a preset, the automatic copy the apps make when they read a radio, and the radio's own memory image all contain the key bytes, because they are copies of the radio's pages. Protect backups and presets with a password, and treat the rest as secret material. QR shares, CSV files and channel or zone exports never contain a key.
- **Strength.** ARC4 and Custom are weak by today's standards. The tools label them and recommend AES-256. Nobody has reviewed the key handling independently.

## Writes to a radio

The apps never write a block outside an allow-list, never write calibration, verify every page by reading it back, and refuse to write when the radio no longer matches what they read.

## Reporting a problem

See [Contributing](#/docs/contributing) for how to report security issues privately.
