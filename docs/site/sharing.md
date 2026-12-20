---
title: QR sharing
section: Using the tools
order: 4
---
# QR sharing

Channels, talk groups, zones and contacts can be shared as QR codes: show them on one device, scan them on another. No network is involved.

## Sharing

Pick what to share and choose **Share via QR**: one or more channels (from the channel's edit dialog), a talk group, a zone (its channels travel with it) or selected contacts. A large share is split into several codes; the screen cycles through them and the other side scans each in turn, in any order.

## What a share contains

Frequencies, tones, modes, power, talk groups and the contacts you picked. It **never** includes the radio's own DMR IDs, scan lists, encryption keys or encryption settings. Contact shares do include the DMR IDs and names you chose to share.

## Scanning

**Radio → More → Scan a QR code**, or paste the code text (one code per line) or choose a picture of the code. The app shows what the share holds and adds it to your loaded data when you confirm. Nothing reaches the radio until you review and write.

## On import

Talk groups are matched by DMR ID and call type and created only if missing. Contacts merge on DMR ID. A zone whose name is already taken is imported under a numbered name such as `OPS 2`. Everything then goes through the normal validation: names must be plain ASCII and fit the radio's field sizes.

## Limits

At most 64 channels, 64 talk groups, 200 contacts and 16 zones per share, and 64 KiB of data after decompression. The exact wire format is in [QR share format](#/docs/share-format).
