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

## Writes to a radio

The apps never write a block outside an allow-list, never write calibration, verify every page by reading it back, and refuse to write when the radio no longer matches what they read.

## Reporting a problem

See [Contributing](#/docs/contributing) for how to report security issues privately.
