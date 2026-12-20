# Channel share format ("DM32:1")

One or more QR codes (alphanumeric mode, error level L) each carrying a text frame:

    DM32:1:<part>/<total>:<chunk>        part, total: decimal, 1 <= part <= total <= 64

The `chunk`s of all parts, concatenated in part order, are one **Base45** (RFC 9285) string. Decoding it
gives a **zlib** stream whose content is UTF-8/ASCII JSON:

    {"v":1,"ch":[ <channel>, ... ]}          1..64 channels, decompressed size <= 64 KiB

`<channel>` uses the same field names as the codeplug YAML (`name, mode, rx, tx, rx_tone, tx_tone, power,
bandwidth, squelch, color_code, timeslot, ...`) with these differences:

* `tx_contact` is `{"name","id","type"}` (type: group|private|all), never a slot number.
* `rx_group` is `{"name","ids":[...]}`, never a slot number.
* These fields are never present: `number, radio_id_index, scan_list, scan_add, encryption, encryption_key`.
  A decoder must **reject** a share that contains them or any unknown field.

Importing appends the channels; talk groups are matched by (id, type) and created only if missing; RX groups
by their ID list. Everything is then validated exactly like a normal edit (ASCII names, ranges, table limits).

Encoders may split anywhere (the reference splits Base45 text every 800 characters). Decoders must accept
parts in any order and duplicates, and refuse incomplete sets. Treat all input as untrusted: cap the
decompressed size while inflating (zip-bomb), reject non-Base45 characters, and validate before writing.

Normative test vectors: `tools/make_vectors.py` writes `share.json`. Only *decoding* is normative: zlib
output differs between implementations.
