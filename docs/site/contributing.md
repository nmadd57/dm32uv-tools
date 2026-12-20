---
title: Contributing
section: Project
order: 4
---
# Contributing

Contributions are welcome: fixes, documentation, support for more settings, and especially **confirmations from other units and firmware versions**.

## Ground rules

- **Never include personal data.** Test data must be fictional. That means no real call signs, DMR IDs, names, locations or frequencies you use in real life, no photos of a radio's screen that show them, and no backups of your own radio. Use the generated fictional codeplug.
- **Never include vendor binaries**: firmware files and the vendor software are not redistributable.
- **Keep the three implementations in step.** A behaviour change starts in the Python reference, regenerates the vectors, and the Kotlin and TypeScript ports must pass the new vectors.
- **Test before you write to a radio.** New write paths need simulator tests first and, before merging, a note of the hardware check (what was written, how it was verified, which firmware).

## Reporting a vulnerability

Use the repository's private vulnerability reporting (the **Security** tab, then **Report a vulnerability**). Please don't open a public issue for a security problem.

## Adding confirmed knowledge

If you checked a "derived" detail on your radio, say which detail, which firmware string the radio reports, and how you checked. Small, well-evidenced corrections to the reference pages are the most useful contribution.

## Building

See [Testing](#/docs/testing) for the commands. The web app needs Node 22, the Android app Java 17 and the Android SDK, the reference tool Python 3.10 or newer.

## Style

Plain ASCII in code and docs where practical, short functions, comments that say *why*, no dependencies without a reason.
