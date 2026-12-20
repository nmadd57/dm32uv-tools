---
title: Architecture
section: Project
order: 1
---
# Architecture

One protocol, one data model, three implementations that must agree byte for byte.

| Part | Language | Role |
|---|---|---|
| `dm32/` | Python | The reference: serial protocol, codec, codeplug decoder and patcher, share format, backup bundles, contacts, start-up picture, simulator, CLI. Generates the golden test vectors |
| `android/core` | Kotlin (JVM only) | Port of the same core, with no Android dependencies, tested on a plain JVM against the vectors |
| `android/app` | Kotlin, Jetpack Compose | The phone app: USB serial, camera scanning, screens |
| `web/` | TypeScript, Preact | The browser app: Web Serial, a port of the same core, the screens, and these docs |
| `vectors/` | JSON + one image | A **fictional** codeplug and the expected outputs of every scenario, used by all three test suites |

## Layers (the same in every implementation)

1. **Codec**: frequencies, tones, text and bit fields. Pure functions.
2. **Image**: the 200 pages, found by logical block id; tracks which pages were changed.
3. **Codeplug**: decodes blocks to a model and **patches** edits into the existing bytes.
4. **Operations**: add, remove and rename channels, zones, talk groups and so on, keeping references consistent.
5. **Share, contacts, bundles, start-up picture**: formats built on the layers above.
6. **Link**: the serial protocol over an abstract port (read, write, close) so a simulator can stand in for hardware.
7. **Writer**: preparing edits, verifying the radio still matches the base, writing only changed pages, backing up and restoring.

## Why three copies

The browser and the phone can't run Python without heavy runtimes. Instead of sharing code, the project shares **tests**: the reference writes vectors, and each port has to reproduce them exactly. That makes divergence a failing test rather than a field bug.

## Web app notes

- Built with Vite; the output is static files with no server component.
- State lives in a small in-memory store; nothing is persisted.
- The Web Serial port wrapper raises DTR and RTS, uses a 64 KB buffer and queues reads with timeouts.
- Documentation pages (these) are written in Markdown under `docs/site` and rendered at build time. Raw HTML in the sources is escaped and only `https`, in-page and `mailto` links survive.
- The demo radio is the fictional codeplug from `vectors/`, served with the site.
