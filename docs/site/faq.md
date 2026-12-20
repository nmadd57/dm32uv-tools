---
title: FAQ
section: Start here
order: 5
---
# FAQ

**Is my data uploaded anywhere?** No. The web app is static files. It talks to the radio over USB from your browser and keeps data in memory. Saving a backup downloads a file to your computer.

**Which radios does it work with?** The DM-32UV (the radio identifies itself as `DP570UV`). Other models, including other Baofeng DMR radios, use different layouts and are not supported.

**Which firmware versions?** Developed against firmware reporting `DM32.NRF.01.049`, and compatible with the layout described for `DM32.01.01.046` in public documentation. If yours differs, read-only actions are still safe; take a backup before any write.

**Can it replace the vendor software completely?** For channels, zones, talk groups, scan lists, receive groups, radio IDs, most radio settings, contacts and the start-up picture, yes. Some less common settings (APRS, menus and a few others) are not decoded yet; they are carried through untouched.

**Does it change firmware?** No. See [Firmware](#/docs/firmware).

**Can I listen to the radio through the cable or the app?** No. The programming cable carries only a serial data line, not audio. See [Audio and Bluetooth](#/docs/audio).

**Can I use it on iPhone or Safari?** Not for the radio connection: browsers on iOS don't expose USB serial devices. You can still open backup files and use the demo.

**Why does it take 80 seconds to read?** The radio's serial link runs at 115,200 baud and the configuration is 800 KB.

**Is the vendor's file format supported?** No. The vendor software saves its own file format; these tools use the radio's own memory image and a `.dm32bak` bundle. CSV import and export is supported for contacts.

**Can I password-protect a backup?** Yes, in the web app, the Android app and the command line: see [backups](#/docs/backups). There is no way to recover a protected backup if you forget its password.

**Can I share a configuration with a friend?** Yes: [QR sharing](#/docs/sharing) for channels, zones, talk groups and contacts, or send a `.dm32bak`.
