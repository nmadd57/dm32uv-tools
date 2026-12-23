---
title: Web app guide
section: Using the tools
order: 1
---
# Web app guide

The web app has the same screens as the Android app, laid out for a larger display. It stores nothing: reload the page and the loaded data is gone, which is why **Save backup** matters.

## Radio

**Read radio** reads the whole configuration and the contact list. **Open backup…** loads a `.dm32bak` (or a raw 800 KB configuration image). **Save backup** downloads everything that was read, exactly as read.

Under **More**: the demo radio, scanning a QR code, restoring a backup to the radio, and clearing the loaded data (asks first).

Data opened from a file can be browsed, edited and saved as a new backup, but can't be written to a radio directly. To apply it to a radio, read that radio first.

## Channels

Channels are grouped by zone. Every zone starts collapsed; opening one lists its channels. A channel that is in no zone appears under *Not in any zone*. Tap a channel to edit it; **+ Analog** and **+ DMR** add new ones; **+ New zone** and **Edit zone** manage zones and which channels they hold.

Deleting a channel removes it from every zone and scan list and renumbers the rest. All edits can be undone with **Undo** in the header until you write.

## Talk groups

A talk group is who a DMR call is addressed to. Each has a name, a DMR ID and a call type (group, private or all). A talk group that a channel still transmits to can't be deleted until the channel is changed.

### Quick text messages

Below the talk group list, a collapsible **Quick text messages** group holds the canned messages the radio can send (up to 20, 127 characters each, plain ASCII). Add, edit and delete them there. Deleting one moves the later ones up, and the **Undo** button in the top bar reverses it. They are written to the radio together with your other edits.

### Password-protected backups

**Save encrypted backup…** on the Radio tab asks for a new password twice (at least 8 characters) and downloads a file only that password opens. Opening a protected file, or choosing one to restore, asks for the password and asks again after a wrong one. Encryption happens in your browser with its built-in cryptography, which needs a secure page (https or localhost); the password and the data never leave the page. See [backups](#/docs/backups) for the format and what it does and doesn't protect.

### Transmit block

Blocked channels show a red **No TX** flag in the channel list. Every channel dialog has a **Block transmit** button (it becomes **Allow transmit** once blocked), and every zone group has both. **Block all TX** at the top of the Channels tab sets the flag on every channel, and **Allow all TX** clears it. A typical use is to block everything and then open the few channels that may transmit and tap **Allow transmit**.

Only the “forbid transmit” flag changes. The frequencies are kept, so allowing a channel puts it back exactly as it was. Blocking asks first, and the top-bar Undo reverts either until you write to the radio.

### One-key operation

The **One-key operation** group at the bottom of the Settings tab has a group for the One Touch Call entries and one for the Fun+ entries, and each entry opens its own group of fields: the call type and who to call for a One Touch Call; the operate mode, menu and call options for a Fun+ key. Like the other settings, a list or switch applies when you change it and a number applies as soon as it is valid; a number that is out of range shows its message and is not applied. The radio's other bytes are left alone. Analog Call has four entries, each with a call type (off, DTMF, Two Tone or Five Tone special call) and the number of the stored item to send. Changing the type clears the number, as in the vendor software.

### VFO A / VFO B

The collapsible **VFO A / VFO B** group at the top of the Channels tab lists the radio's two free-tuning channels. Tap one to change its mode (analog or digital), RX and TX frequency, tones, power and bandwidth. A VFO has no name, and the talk group of a digital VFO is set on the radio, not here. A blank TX frequency means no transmit. Switching a VFO to digital resets its color code to 1 and its time slot to TS1. VFO edits go through Review & write like any other edit, and the top-bar Undo reverts them.

### Analog Contacts

The collapsible **Analog Contacts** group on the Settings tab sits below MDC1200. A nested **Contacts** group holds 1 to 64 contacts, each with a name of up to 16 plain characters and a number from 1 to 99999. Names must differ from each other and so must numbers; a duplicate shows a message and is not applied. **Add contact** picks the next free number and a new name, and **Remove** asks first and keeps at least one contact. A number the radio holds that this app does not recognise is shown as it is and kept unless you change it. Edits show in Review & write and the top-bar Undo reverts them.

### Encryption keys

The collapsible **Encryption keys** group on the Settings tab sits below Analog Contacts. Each of up to 8 slots has its own group with a name (1 to 10 plain characters, unique), a type and whether a key is set. An AES key also shows a short fingerprint, so you can tell two keys apart without seeing either. **New key…** replaces the key and optionally the type. **Show key** asks first, shows the key for 30 seconds and then hides it; **Copy** is in that dialog. **Remove** warns how many channels use the key; those channels stop encrypting and channels on later keys move up. **Add key…** takes a name, a type and a key.

In the key dialogs the field is hidden by default, takes only hex digits and needs exactly 64 (AES-256), 32 (AES-128), 10 (ARC4) or 14 (Custom). **Generate** fills it with a random key from the browser's secure random source. A key is never part of an export, a share, a comparison or the page after you save. Compare shows "new key". Undo works as for the other settings.

### Digital Emergency

The collapsible **Digital Emergency** group on the Settings tab sits below Analog Contacts. A nested **Systems** group holds up to 8 systems. Each has a name (1 to 10 plain characters, unique), an alarm type and mode, a revert channel (None or one of the digital channels), retries (1 to 15), a hot mic duration and an RX duration (10 to 120 seconds in steps of 10), an alarm call number (1 to 255) and an auto emergency call switch. Lists and switches apply when you pick and numbers apply as you type once they are valid; an invalid value shows its message and is not applied. **Add system** adds one with the vendor software's defaults, and **Remove** asks first, then later systems move up. Removing a channel that a system reverts to sets that revert channel to None. The encryption keys stored in the same block are never touched. Edits show in Review & write and the top-bar Undo reverts them.

In a channel's dialog, **Emergency indicator** and **Emergency acknowledge** are switches, and a digital channel also has an **APRS report channel** list (1 to 8) and an **Emergency system** list (None, or one of the Digital Emergency systems). Removing a system sets the channels that used it to none and moves later ones up.

### MDC1200

The collapsible **MDC1200** group on the Settings tab sits below Five Tone (the vendor software calls it BDC1200). It holds the personal ID (four hex digits, 0001 to DEEE) and the group ID (three hex digits, 000 to EEE), both shown in capitals, the PTT beep tone and PTT ID decode switches, and the pre-carrier, bit sync length, auto reset and PTT ID pause lists. A nested **Contacts** group holds 1 to 64 contacts, each with a name of up to 16 plain characters, a type (private, group or all) and an ID. Changing a contact's type puts in the usual ID for it (0001, E001 or EFFF), an all-call's ID is fixed at EFFF, and **Add contact** picks the next free group ID. Values the radio holds that the vendor software cannot produce show as "(radio value N)" and are kept unless you change that field. Edits show in Review & write and the top-bar Undo reverts them.

### Five Tone

The collapsible **Five Tone** group on the Settings tab sits below Two Tone. It holds the self ID (1 to 5 symbols, 0 to 9 and A to F, shown in capitals), the decode standard and response, and the pre-carrier, auto reset, delay-after-send and PTT ID pause lists, then three groups inside it: **Message codes** with the eight function codes, **PTT ID start (BOT)** and **PTT ID end (EOT)**, and **Special calls** with 32 entries (call type, name, other side code, middle delimiter, standard, tone length and data code). Everything applies as you type or pick; an invalid value shows its message and is not applied, and the top-bar **Undo** puts it back. Side tone and first delay time are not shown: the vendor software stores both in one byte, so it is not known which is which. Values the vendor software cannot produce are shown as "(radio value N)" and kept unless you change that field.

### Two Tone

The collapsible **Two Tone** group on the Settings tab sits below DTMF. It holds the timing dropdowns, the A to D frequencies (288.5 to 3106.8 Hz, one decimal), auto reset, idle ack and side tone, then two groups inside it: **Decode table** with the four rows (the tone pair, the call type and whether the radio replies) and **Encode entries** with up to 32 entries, each with a name, dual or single tone and two frequencies. **Add entry** adds one and **Remove** asks first. Everything applies as you change it, like the other settings; a value that is not valid shows its message and is not applied. A value the radio holds that the lists do not offer is shown as "(radio value N)" and kept unless you change it. Changes appear in **Review & write**, can be undone with the top-bar **Undo**, and show in compare. The vendor software's "Long A to C" decode formats are not supported.

### DTMF

The collapsible **DTMF** group on the Settings tab shows the side tone, the timing dropdowns, the three-digit self ID, the PTT ID up and down, stun and kill codes, the group code, interval sign, auto answer, PTT ID pause and dial minimum, with the sixteen stored codes in a **Stored codes** group inside it. Codes accept only `0-9`, `A-D`, `*` and `#`, at most 16 characters. Everything applies as you change it, like the other settings; a value that is not valid, such as a self ID that is not three digits, shows its message and is not applied. A value the radio holds that the lists do not offer is shown as "(radio value N)" and kept unless you change it. Changes appear in **Review & write**, can be undone with the top-bar **Undo**, and show in compare. The vendor software's "Special Call" code is not supported.

### APRS

The collapsible **APRS** group at the bottom of the Settings tab has the send interval (0 turns scheduled reports off), the fixed beacon switch, the fixed latitude and longitude with their hemispheres, the repeater active delay, the call type and the upload ID, with the eight report channels in a **Report channels** group inside it. A report channel is **Current channel** or one of the digital channels. Everything applies as you change it, like the other settings; a value the radio cannot hold, such as a send interval that is not a multiple of 30, shows its message and is not applied. Changes appear in **Review & write**, can be undone with the top-bar **Undo**, and show in compare. Removing a channel clears or renumbers the report channels that pointed at it.

### Roaming

The collapsible **Roaming** group on the Channels tab holds the setup for roaming between repeaters. A switch turns **Auto roaming** on or off, **Timer** sets how often (1 to 255 minutes) the radio looks for a better repeater, and **Zone in use** picks the roaming zone. Below those are the **roaming channels** (a name, RX and TX frequency, colour code 0 to 15 and time slot) and the **roaming zones** (a name and up to 16 of those channels, tried in the order you tick them). Tap an item to edit it, or use **+ Roaming channel** and **+ Roaming zone**. Deleting asks for confirmation, removes a channel from every zone that listed it and renumbers the rest, and can be undone from the top bar until you write to the radio. Roaming edits show in Review & write and in compare.

### Band check


The collapsible **Band check** group on the Channels tab flags channels whose TX frequency is outside the ranges of a model variant you choose (the five variants the vendor software lists). It is a warning only and never blocks an edit, because the radio does not report which variant it is, so you pick one from your radio's documentation. Receiving is not limited, receive-only channels are skipped, and the choice is remembered in the browser.

### Channels and zones as CSV

The **CSV** button on the Channels tab opens a dialog to export the channels or the zones, or import a file. Columns follow the vendor software's names and are matched by header, so a file with only a few columns works. Rows are matched by name: an existing name is updated with the cells that are filled in, a new name is added. The dialog shows how many rows will be added, updated or left unchanged before you apply, a bad row rejects the whole file, and Undo reverts an import. Cells that start with `=`, `+`, `-` or `@` are prefixed with an apostrophe on export so a spreadsheet never runs them. The layout is modelled on the vendor's column names and has not been checked against a file the vendor software wrote.

## Contacts

Search, add, edit and delete contacts; select several to delete them or share them as a QR code; import and export CSV. Contact edits are written separately from the rest and only the blocks that changed are sent. See [Contacts](#/docs/contacts).

## Settings

Radio settings in collapsible sections. Each setting has an **i** button that explains what it does and lists its choices.

## Review

The **Review** button in the header (it shows how many edits you have) lists every change item by item and is where you write. A renamed channel is shown as one changed row rather than a removal and an addition.

## Start-up picture

On the **Radio** tab, open **More** and choose **Start-up picture**. See [Start-up picture](#/docs/startup-picture).

## Privacy

Everything happens locally. The page's content-security policy forbids loading anything from other sites, and it has no network code beyond fetching its own files.
