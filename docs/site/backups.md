---
title: Backups and restore
section: Using the tools
order: 5
---
# Backups and restore

## What a backup is

A `.dm32bak` file is an ordinary ZIP archive containing:

| File | Contents |
|---|---|
| `config.img` | The 800 KB configuration region, exactly as read. |
| `contacts.bin` | The used blocks of the contact database (optional). |
| `manifest.json` | Format and version, creation time, model, firmware, codeplug version, SHA-256 of each data file and the contacts start address. |
| `codeplug.json` | A readable copy of the decoded configuration (a convenience only). |

Opening a backup verifies the checksums and refuses a file that is truncated, corrupt, has the wrong version, or has oversized or unexpected entries. Only the three data files above are ever read from the archive.

## Restoring

Restore matches blocks by their logical ID, not their physical position, because the radio may have moved pages since the backup. It shows exactly which blocks differ and by how many bytes, then asks before writing. The model and firmware in the backup must match the radio (the command line can override the firmware check with `--force`).

Calibration is skipped by default, and the apps never restore it. The command line has an explicit, clearly marked option for the rare case where you need to.

Restoring contacts is separate and optional, because the contact list can be large.

## "One block differs" after a backup

The radio rewrites a few bytes of its own state while it runs (for example which zone is selected). If a comparison shows one block differing by one or two bytes and you changed nothing, that is normal. The detail line names the block and byte offsets so you can tell.
