# Share format ("DM32:1"): channels, talk groups, zones, contacts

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

## Payload version 2: talk groups, zones, contacts

A share that holds anything besides channels uses `"v":2`; a channel-only share stays exactly `"v":1`.

    {"v":2, "ch":[<channel>...], "tg":[<talk group>...], "ct":[<contact>...], "zn":[<zone>...]}

All four lists are optional, at least one must be non-empty, no other key is allowed, and the limits are
64 channels, 64 talk groups, 200 contacts and 16 zones (decompressed size still <= 64 KiB).

* `<talk group>` is `{"name","id","type"}` (type group|private|all); matched on (id, type) when imported.
* `<contact>` is `{"name","dmr_id"}` plus optionally `callsign, city, state, country, remark` (all strings;
  no `flag`); merged on `dmr_id` (an existing contact with that ID is updated).
* `<zone>` is `{"name","members":[i,...]}`; each `i` indexes the share's own `ch` list (0-based), at most 64
  members. A zone therefore always travels with its channels. On import the zone is created from the
  *newly added* copies of those channels; if its name is taken a numbered variant ("OPS 2") is used.

Importing appends the channels; talk groups are matched by (id, type) and created only if missing; RX groups
by their ID list. Everything is then validated exactly like a normal edit (ASCII names, ranges, table limits).

Encoders may split anywhere except that **a part must not end with a space** (Base45 has a space in its
alphabet; text tools that trim would corrupt it): the reference extends a part until it ends on another
character. Decoders must therefore strip only line endings from a scanned part, never spaces. The reference
splits Base45 text about every 800 characters. Decoders must accept
parts in any order and duplicates, and refuse incomplete sets. Treat all input as untrusted: cap the
decompressed size while inflating (zip-bomb), reject non-Base45 characters, and validate before writing.

Normative test vectors: `tools/make_vectors.py` writes `share.json`. Only *decoding* is normative: zlib
output differs between implementations.
