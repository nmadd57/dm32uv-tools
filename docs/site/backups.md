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

## Password-protected backups

Any backup can be wrapped in a password. The result is a `.dm32bak` file that is not a ZIP any more: the whole archive is encrypted as one piece, so every program that reads backups simply decrypts it first and then carries on as normal.

| Part | Detail |
|---|---|
| Header (36 bytes, readable) | The text `DM32ENC1`, the PBKDF2 round count (600,000 for new files), a random 16-byte salt and a random 12-byte nonce. |
| Cipher | AES-256-GCM. The header is authenticated, so changing any byte of the file, header included, makes decryption fail. |
| Key | PBKDF2-HMAC-SHA256 of the password (Unicode normalised to NFC, so an accented letter typed two ways still opens the file), using the salt and round count above. |

What it does and doesn't do:

- **It protects the file at rest.** Without the password the contents cannot be read, and a damaged or altered file is refused instead of being half-read.
- **A wrong password and a damaged file look the same.** Authentication fails either way, so the apps say "wrong password, or the file is damaged".
- **There is no recovery.** The password is never stored. If you forget it the backup cannot be opened by anyone, including us.
- **Passwords of at least 8 characters are required,** but length and uniqueness are what protect you: the 600,000 rounds only slow down guessing. Use a long passphrase that you do not use anywhere else.
- **The file still announces what it is.** The first eight bytes are readable and its size is roughly the size of an unprotected backup.
- **The apps' automatic safety copy** made on every read stays in the app's private storage and is not password-protected. Remove it from the app's storage if that matters to you.
- **Presets** inside the Android app can have their own password: a locked preset is stored in this same encrypted format, with its notes and summary sealed inside, so exporting it gives a password-protected backup. Presets without a password are stored unprotected in the app's private storage.

Where to find it: the **Save encrypted backup…** button on the web app's Radio tab; the **Protect the file with a password** switch on the Android Backup & restore screen and next to **Save as backup file…**; and on the command line `dm32 backup --encrypt`, `dm32 bundle-encrypt` and `dm32 bundle-decrypt`. The apps ask for the password when you open a protected file (and ask again after a wrong one). The command line reads it from a prompt, from a file given with `--password-file` (first line), or from the `DM32_BACKUP_PASSWORD` environment variable. It is deliberately not accepted as a command-line argument, because that would put it in the shell history and process list.

## Restoring

Restore matches blocks by their logical ID, not their physical position, because the radio may have moved pages since the backup. It shows exactly which blocks differ and by how many bytes, then asks before writing. The model and firmware in the backup must match the radio (the command line can override the firmware check with `--force`).

Calibration is skipped by default, and the apps never restore it. The command line has an explicit, clearly marked option for the rare case where you need to.

Restoring contacts is separate and optional, because the contact list can be large.

## "One block differs" after a backup

The radio rewrites a few bytes of its own state while it runs (for example which zone is selected). If a comparison shows one block differing by one or two bytes and you changed nothing, that is normal. The detail line names the block and byte offsets so you can tell.
