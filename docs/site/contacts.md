---
title: Contacts
section: Using the tools
order: 6
---
# Contacts

The DMR contact list (call sign directory) is separate from the configuration and lives in its own region of the radio's memory. A radio can hold tens of thousands of contacts.

## Fields

| Field | Limit |
|---|---|
| Name | 15 characters |
| DMR ID | 1 to 16,777,215, unique in the list |
| Callsign | 7 characters |
| City, State, Country, Remark | 15 characters each |

Text must be plain ASCII. A one-byte flag per entry whose meaning isn't known is carried along unchanged.

## CSV

Import and export use a header row; columns are matched by name, in any order: *Radio ID* (also *DMR ID*, *ID*), *Callsign*, *Name*, *City*, *State* (or *Province*), *Country*, *Remarks*. A row needs an ID and a name or callsign. Import **merges on the DMR ID** (an existing contact with that ID is updated) unless you choose to replace the whole list. Rows that can't be accepted are reported with their line number and the rest are still imported.

Exported files are safe to open in a spreadsheet: cells that start with `=`, `+`, `-` or `@` get a leading apostrophe so they are never evaluated as formulas.

Public lists of DMR users are available from several community sources; check each source's terms before use.

## Writing

Edits patch the existing data, so only the blocks that changed are written. The data blocks go first and the block holding the count goes last, each verified by reading it back, so an interruption leaves the old list in place. Very large lists (tens of thousands) take a long time at 115,200 baud.
