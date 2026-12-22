---
title: Android app guide
section: Using the tools
order: 2
---
# Android app guide

The Android app reads and programs the radio through a **USB-OTG adapter** and the radio's programming cable. It needs no account and no network. Builds are published as release files; install them by allowing installs from your browser or file manager (sideloading). Each build is signed with the same project key, so a newer build installs over an older one.

## Connecting

Plug the cable into the radio and, through the adapter, into the phone. Android asks for permission to use the USB device the first time. The Radio tab shows whether a cable is detected and updates when you plug or unplug it.

Keep the app open and the screen on while a read or write is running (about 80 seconds for a full read).

## What the app adds over the web app

- **Live update mode**: holds one connection open and writes each edit as you make it, verified. Useful when tuning a channel while listening on the radio.
- **Presets**: named copies of a configuration built from a backup, from a live radio, from the data currently loaded, or from scratch. Presets are always editable offline and can be applied to a radio.
- **Password-protected presets:** switch on **Protect it with a password** when creating a preset, or use the **Password** section of a preset to set, change or remove one later. A locked preset is encrypted on the phone; only its name, where it came from and its dates stay readable (the notes and the "channels, zones…" summary move inside the encrypted file). Tapping it asks for the password (and again after a wrong one), then it stays open until you tap **Lock now** or close the app, because every action on it needs the password. Editing, applying, comparing, updating and saving a locked preset all work as for any other, and **Export** gives a password-protected backup. Renaming, duplicating, updating or saving takes a few seconds longer because the file is encrypted again. Deleting a preset does not need its password. The password is held in memory only while the preset is open. See the backups page.
- **Compare**: any source against any other, item by item (the loaded data, a backup file, a preset, or the radio), with an **Undo** per item.
- **Quick text messages**: on the **Talk groups** tab (and under **More** on the Radio tab). Up to 20 canned messages; each can be added, edited, deleted and undone like any other item.
- **Crossed-out deletions**: deleting a channel, talk group, zone or contact leaves it visible, crossed out, with an **Undo** instead of a delete button, until you write.
- **Camera scanning** of QR codes.
- **Info buttons** beside titles and settings.
- **Password-protected backups:** the **Protect the file with a password** switch on Backup & restore (and above **Save as backup file…**) asks for a new password twice before the file is created. Opening a protected backup, using it for a preset or comparing with it asks for the password. See the backups page for the format and its limits. The password is held in memory for that one save and then forgotten.
- **Transmit block:** blocked channels show a red **No TX** line in the list, and a **Forbid transmit: N of M channels** row sits above the search box. **Change all…** there opens a dialog to block or allow every channel; **TX flag** on the multi-select bar and on each zone does the same for a selection or a zone. A channel's editor has **Block TX** / **Allow TX**. Only the forbid-transmit flag changes, so frequencies are kept; each change shows as edited with an **Undo**.
- **One-key operation:** a **One-key operation** group at the bottom of Radio settings has a group for the five One Touch Call entries and one for the ten Fun+ entries; each entry opens its own fields. Lists and switches apply when you pick, and a number applies with its **Set** button once it is valid, the same as the other settings. Changes appear in Compare, and its per-item undo reverts them.
- **APRS:** an **APRS** group on Radio settings, below One-key operation, has the send interval, fixed beacon, fixed latitude and longitude with their hemispheres, repeater delay, call type and upload ID, with the eight report channels in a **Report channels** group inside it. It works like the other settings: lists and switches apply when you pick, and a number or text applies with its **Set** button once the radio can hold it. Compare lists each changed setting, with report channels shown by channel name.
- **Analog Contacts:** an **Analog Contacts** group on Radio settings, below MDC1200, with a nested **Contacts** group of 1 to 64 contacts, each with a name (up to 16 plain characters) and a number (1 to 99999). Names must differ and so must numbers; a duplicate shows a message and is not applied. **Add contact** picks the next free number, **Remove contact** asks first and keeps at least one, and numbers the radio holds that the app does not recognise are kept unless you change them. Edits show in Compare and Review & write, and per-item undo works.
- **MDC1200:** an **MDC1200** group on Radio settings, below Five Tone, has the personal ID (0001 to DEEE) and group ID (000 to EEE) as inline fields in capitals, the PTT beep tone and PTT ID decode switches, and the pre-carrier, bit sync length, auto reset and PTT ID pause lists, with a nested **Contacts** group of 1 to 64 contacts (name, type private, group or all, and ID). Changing a contact's type fills in the usual ID, an all-call is always EFFF, **Add contact** picks the next free group ID and **Remove contact** asks first. Edits show in Compare and Review & write, and per-item undo works.
- **Five Tone:** a **Five Tone** group on Radio settings, below Two Tone, has the self ID, decode standard and response, pre-carrier, auto reset, delay after send and PTT ID pause, with nested groups for the eight **Message codes** (function, response, a code of 1 to 12 symbols), the **PTT ID start (BOT)** and **PTT ID end (EOT)** (an ID of up to 16 symbols, a standard and a tone length) and the 32 **Special calls** (call type off, ANI or data transmission, name, other side code, middle delimiter, standard, tone length and data code). Codes take 0 to 9 and A to F. Lists and switches apply when you pick and text applies with its **Set** button. Side tone and first delay time are not editable because the vendor software stores both in one byte. Compare lists each changed setting, message code, PTT ID and special call.
- **Two Tone:** a **Two Tone** group on Radio settings, below DTMF, has the timing lists, the A to D frequencies (288.5 to 3106.8 Hz), auto reset, idle ack and side tone, with a **Decode table** group for the four rows and an **Encode entries** group for up to 32 entries (name, dual or single tone, two frequencies). **Add entry** adds one and **Remove** asks first. It works like the other settings: lists and switches apply when you pick, and a frequency or name applies with its **Set** button once it is valid. Compare lists each changed setting, decode row and encode entry.
- **DTMF:** a **DTMF** group on Radio settings, below APRS, has the side tone, the timing lists, the three-digit self ID, the four 16-character codes, the group code, interval sign, auto answer, PTT ID pause and dial minimum, with the sixteen stored codes in a **Stored codes** group inside it. Codes accept only `0-9`, `A-D`, `*` and `#`. It works like the other settings: lists and switches apply when you pick, and a code applies with its **Set** button once it is valid. Compare lists each changed setting and each changed stored code.
- **VFO A / VFO B:** a collapsed **VFO A / VFO B** group at the top of the Channels screen. Tap a VFO to change its mode, frequencies, tones, power and bandwidth; edited VFOs show an edited mark with an **Undo**, and they appear in Compare and Review & write like everything else. A VFO has no name and its talk group is set on the radio. Live update mode can write them too.
- **Roaming:** a collapsed **Roaming** group on the Channels screen with the roaming setup (auto roaming, timer, zone in use), the roaming channels and the roaming zones. Tap an item to edit it, or use **+ Channel** and **+ Zone**. Edited items show an edited mark with an **Undo**, deleted ones stay in place crossed out with an **Undo**, and deleting asks for confirmation. A zone holds up to 16 channels, tried in the order you tick them.
- **Band check:** a line at the top of the Channels screen, with a **Change** button, warns about channels that transmit outside a model variant's TX ranges. It is advisory only, and the choice lasts until the app closes.
- **Channels and zones as CSV:** the **CSV** action on the Channels screen exports either list or imports a file, with a preview of how many rows will be added or updated before anything changes. Undo reverts an import.

## Safety rules the app follows

- It keeps a safety backup of every read.
- It never writes calibration and never offers to restore it.
- Anything imported (QR codes, backups, CSV files) is treated as untrusted: sizes are capped, checksums are verified and everything passes the same validation as a manual edit before it can reach the radio.
- A write is refused if the radio no longer matches what the app read.

## Limitations

- The app is a regular app, not a foreground service: keep it in front while transferring.
- Writing from data that came from a file isn't possible; apply it to a freshly read radio.
