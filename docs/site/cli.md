---
title: Command-line reference
section: Using the tools
order: 3
---
# Command-line reference

The command-line tool (`dm32`) is the reference implementation. It needs Python 3.10 or newer and `pyserial`. The default port is `/dev/ttyUSB0`; pass `--port` for another, or `--port sim:<image>` to run any live command against a simulated radio.

Commands that touch the radio are **read-only unless they say otherwise**, and every write command is a dry run unless you pass `--yes`.

## Reading

| Command | What it does |
|---|---|
| `dm32 info` | Identity of the connected radio (model, firmware, build date). Read-only. |
| `dm32 read -o radio.img` | Read the 800 KB configuration region to a file. Read-only. |
| `dm32 backup -o radio.dm32bak [--contacts]` | One bundle with the configuration, optionally the contact list, a manifest and checksums. Read-only. |
| `dm32 bundle-info radio.dm32bak` | Show a bundle's manifest. |

## Editing offline

| Command | What it does |
|---|---|
| `dm32 export radio.img -o cp.yaml` | Decode an image to an editable YAML document. |
| `dm32 channels radio.img` | A table of channels. |
| `dm32 apply radio.img cp.yaml -o new.img` | Patch an image from the edited YAML. Offline. Refuses anything invalid. |
| `dm32 diff a.img b.img` | What differs, field by field. |
| `dm32 check new.img` | Cross-reference problems (zones, scan lists, talk groups, receive groups). |
| `dm32 ch list\|add\|rm`, `dm32 dmr add\|rm`, `dm32 tg add\|rm`, `dm32 zone add\|rm\|addch` | Higher-level edits on an image (`-o` names the output), with zone, scan-list and talk-group references kept consistent. |
| `dm32 backup --encrypt` | The same read-only backup, written as a password-protected file. The password comes from a prompt (asked twice), `--password-file FILE` (first line) or the `DM32_BACKUP_PASSWORD` variable; never from an argument. |
| `dm32 bundle-encrypt` / `bundle-decrypt` | Add or remove the password on an existing backup: `bundle-encrypt IN -o OUT`, `bundle-decrypt IN -o OUT`. `restore`, `bundle-info` and the contacts commands open protected files by asking for the password. See [backups](#/docs/backups). |
| `dm32 ch export` / `dm32 ch import` | Channels as CSV with the vendor software's column names. `export IMAGE -o file.csv` writes them; `import IMAGE file.csv -o new.img` merges a file, matching rows on channel name (an existing name is updated with the cells that are filled in, a new name is added; a new analog row needs only a name and an RX frequency). `--replace` removes the existing channels first. Any bad row rejects the whole import and names its row. Dry run without `-o`. |
| `dm32 ch bands IMAGE PROFILE` | Advisory check of channel TX frequencies against one of the vendor software's five model variants (`v1` to `v5`, or `list` to show them). It prints the channels that transmit outside the profile and never changes anything; `--strict` makes the exit code 1 when any are outside. Every variant receives anywhere, so only TX is checked, and receive-only channels are skipped. |
| `dm32 zone export` / `dm32 zone import` | The same for zones: columns `No.`, `Zone Name`, `Channel Members`, with members separated by `\|` (or `#number` when names repeat). |
| `dm32 ch emergency IMAGE NUMBERS\|--zone Z\|--all [--indicator on\|off] [--ack on\|off] [--system N]` | Set the emergency indicator, acknowledge and system of channels. `--system` is 0 (none) or the number of a digital emergency system, and only digital channels can take one. Dry run without `-o`. |
| `dm32 ch block-tx\|allow-tx IMAGE NUMBERS\|--zone Z\|--all` | Set or clear the forbid-transmit flag. Frequencies are never changed, so allow-tx puts a channel back exactly as it was. Give numbers like `3,5-7`, a whole zone, or `--all`; a typical use is `block-tx --all` followed by `allow-tx` on the few channels that may transmit. Dry run without `-o`. |
| `dm32 onekey show\|set` | One Touch Call and Fun+. `show IMAGE` prints both tables; `set IMAGE otc\|fun N KEY=VALUE…` changes fields of one entry (`call_type=digital call_object=91`). Padding and unlisted bytes are never written. Dry run without `-o`. |
| `dm32 aprs show\|set` | APRS settings. `show IMAGE` prints them; `set IMAGE` takes `--send SECONDS` (0 or 30 to 7200 in steps of 30), `--beacon on\|off`, `--lat DEG --lat-dir N\|S`, `--lon DEG --lon-dir E\|W` (degrees as text such as `12.345678`, at most 9 characters), `--delay MS` (0 or 100 to 1000 in steps of 100), `--call private\|group`, `--upload-id DMR_ID` and `--report SLOT=CHANNEL` (slot 1 to 8, channel 0 = the current channel; repeatable). Dry run unless `-o` |
| `dm32 dtmf show\|set` | DTMF settings and stored codes. `show IMAGE` prints them; `set IMAGE` takes `--side-tone on\|off`, `--pre-carrier MS` (300 to 5000 in steps of 50), `--first-digit MS` (100 to 1000 in steps of 50), `--send-duration MS` and `--send-interval MS` (80 to 2000 in steps of 10), `--auto-reset SECONDS` (1 to 255), `--self-id DIGITS` (exactly three), `--ptt-up`, `--ptt-down`, `--stun` and `--kill` (up to 16 characters from `0-9 A-D * #`), `--group off\|A\|B\|C\|D\|*\|#`, `--sign A\|B\|C\|D\|*\|#`, `--answer off\|alert_tone\|alert_tone_and_ack`, `--pause SECONDS` (0 or 5 to 75), `--dial-min MS` (25 to 2500 in steps of 25) and `--code N=CODE` (stored code 1 to 16, empty to clear, repeatable). Dry run unless `-o` |
| `dm32 analog-contacts show\|set` | The analog quick-call list. `show IMAGE` prints it; `set IMAGE` takes `--contact N=NAME,ID` (NAME 1 to 16 printable ASCII characters, ID a whole number from 1 to 99999; the next free number adds one; repeatable) and `--contact-rm N` (at least one contact stays). Names must be unique and so must IDs. A dry run unless `-o`. |
| `dm32 keys show\|set\|reveal` | Encryption key slots. `show IMAGE` prints name, type, whether a key is set and an AES fingerprint, never key bytes. `set IMAGE` takes `--add NAME --type TYPE` (up to 8; `none`, `custom`, `arc4`, `aes128`, `aes256`), `--remove N` (repeatable; later keys move up with their bytes and channels that used a removed key stop encrypting), and for `--slot N`: `--name`, `--type` and `--new-key`. A key is read from `--generate` (secure random, printed once on stderr), `--key-file FILE` (first line), the `DM32_KEY` variable or a hidden prompt, never from an argument. A key needs exactly 14, 10, 32 or 64 hex digits for custom, arc4, aes128 or aes256. A dry run unless `-o`. `reveal IMAGE N` prints one stored key as hex. |
| `dm32 emergency show\|set` | Digital emergency systems. `show IMAGE` prints them; `set IMAGE` takes `--add NAME` (up to 8, with the vendor software's defaults), `--remove N` (repeatable), and for `--system N`: `--name` (1 to 10 printable ASCII characters, unique), `--alarm-type` (`none`, `only_whistle`, `normal`, `secret`, `secret_with_voice`, `alarm_whistle`), `--alarm-mode` (`emergency_alarm`, `alarm_call`, `emergency_call`), `--revert-channel` (0 or a digital channel number), `--retries` (1 to 15), `--hot-mic` and `--rx-duration` (10 to 120 in steps of 10), `--alarm-calls` (1 to 255) and `--auto-call on\|off`. A dry run unless `-o`. |
| `dm32 mdc1200 show\|set` | MDC1200 IDs, timing and contacts (called BDC1200 in the vendor software). `show IMAGE` prints them; `set IMAGE` takes `--personal-id` (four hex digits, 0001 to DEEE), `--group-id` (three hex digits, 000 to EEE), `--beep on\|off`, `--id-decode on\|off`, `--pre-carrier` (300 to 5000 in steps of 50), `--bit-sync` (0 to 96), `--auto-reset` (1 to 255), `--ptt-id-pause` (0 or 5 to 75), `--contact N=NAME,TYPE,ID` (TYPE `private` with an ID of 0001 to DEEE, `group` with E000 to EFFF, or `all` with EFFF; the next free number adds one; repeatable) and `--contact-rm N` (at least one contact stays). A dry run unless `-o`. |
| `dm32 five-tone show\|set` | Five Tone settings. `show IMAGE` prints them; `set IMAGE` takes `--self-id` (1 to 5 symbols, 0-9 and A-F), `--decode-standard` (`zvei1` to `zvei3`, `ccir1` to `ccir3`, `eea`, `eia`), `--decode-response` (`none`, `alert_tone`, `alert_tone_and_ack`), `--pre-carrier MS` (300 to 5000, steps of 50), `--auto-reset SECONDS`, `--delay-after-send MS` (10 to 2550, steps of 10), `--ptt-id-pause SECONDS` (0 or 5 to 75), `--message N=FUNCTION,RESPONSE,CODE` (N 1 to 8), `--bot` and `--eot ID,STANDARD,TONE_MS` (ID up to 16 symbols, TONE_MS 30 to 100 in steps of 10) and `--special N=TYPE,OTHER,DELIMITER,STANDARD,TONE_MS,DATA,NAME` (N 1 to 32, TYPE `off`, `ani` or `data`). Dry run unless `-o`. |
| `dm32 two-tone show\|set` | Two Tone settings. `show IMAGE` prints them; `set IMAGE` takes `--pre-carrier`, `--first-tone`, `--second-tone`, `--long-tone`, `--interval` and `--polite-wait` (milliseconds, steps of 100), `--freq-a` to `--freq-d` (288.5 to 3106.8 Hz), `--auto-reset SECONDS`, `--idle-ack on\|off`, `--side-tone on\|off`, `--decode N=FORMAT,CALLTYPE,REPLY` (row 1 to 4; FORMAT `none`, `A-B` to `D-C` or `long_d`; CALLTYPE `none`, `call_alert`, `voice_call_alert`, `select_call`; REPLY `no` or `yes`), `--encode N=NAME,TYPE,FIRST,SECOND` (TYPE `dual` or `single`; the next free number adds an entry, up to 32) and `--encode-rm N`. Dry run unless `-o` |
| `dm32 vfo show\|set` | VFO A and B. `show IMAGE` prints both; `set IMAGE a\|b` takes `--rx`, `--tx` (MHz), `--mode analog\|digital`, `--power low\|mid\|high`, `--bandwidth 12.5k\|25k`, `--rx-tone` and `--tx-tone` (a tone or `none`). A VFO has no name and its talk group is left alone. Only block `0x41` changes. Dry run without `-o`. |
| `dm32 roam show\|set` | Roaming setup. `show IMAGE` prints it; `set IMAGE` takes `--auto on\|off`, `--timer MINUTES` (1 to 255) and `--zone N`. A dry run unless `-o` is given. |
| `dm32 roam ch add\|set\|rm` | Roaming channels. `add IMAGE NAME RX [TX] --cc N --slot 1\|2`, `set IMAGE N` with the same options, `rm IMAGE N,M…`. Removing renumbers the rest and updates the zones. |
| `dm32 roam zone add\|set\|rm` | Roaming zones of up to 16 channels. `add IMAGE NAME [--channels 1,2,3]`, `set IMAGE N`, `rm IMAGE N,M…`. |
| `dm32 qt ls\|add\|set\|rm` | The quick text messages (canned messages, up to 20). `add TEXT` takes the next free slot, `set N TEXT` changes one, `rm N` removes one and moves later ones up. Dry run without `-o`. |

## Writing

| Command | What it does |
|---|---|
| `dm32 write new.img --base radio.img [--yes]` | Write only the pages that differ from the base. Dry run without `--yes`. Each page is verified by reading it back. |
| `dm32 restore radio.dm32bak [--yes] [--contacts]` | Restore a bundle. Dry run without `--yes`. `--include-calibration` exists and is marked dangerous. |

## Contacts

`dm32 contacts read -o contacts.bin` reads the list from the radio; `ls`, `add` and `rm` work on that file; `import contacts.bin --csv list.csv -o new.bin [--replace] [--skip-invalid]` merges a CSV; `write new.bin [--yes]` sends only the changed blocks to the radio. See [Contacts](#/docs/contacts).

## Start-up picture

`dm32 splash read -o picture.bin --png picture.png` saves the picture (and a preview); `dm32 splash show picture.bin out.png` renders a saved file; `dm32 splash write FILE [--fit cover|contain|stretch] [--backup old.bin] [--yes]` replaces it, where FILE is a raw 153,600-byte picture or any image (image files need Pillow). The colour order defaults to the layout confirmed on a real radio (`--order rgb`); `--endian` is detected from the picture already on the radio. See [Start-up picture](#/docs/startup-picture).

## Sharing

`dm32 share export radio.img -c 1,3-5 --tg NAME --zones NAME --png codes` writes QR images (or `--terminal` prints them); contacts come from `--contacts-file` with `--contact`. `dm32 share import radio.img --code CODE… -o new.img` (or `--file`) adds a share to an image, optionally into a `--zone`, merging shared contacts into `--contacts`. See [QR sharing](#/docs/sharing).

## A typical session

```
dm32 backup -o before.dm32bak --contacts
dm32 read -o radio.img
dm32 export radio.img -o cp.yaml        # edit cp.yaml
dm32 apply radio.img cp.yaml -o new.img
dm32 diff radio.img new.img
dm32 check new.img
dm32 write new.img --base radio.img            # dry run
dm32 write new.img --base radio.img --yes
```
