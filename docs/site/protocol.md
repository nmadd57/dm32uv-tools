---
title: Serial protocol
section: Radio reference
order: 2
---
# Serial protocol

The programming protocol was first documented by the community (see [Credits](#/docs/credits)); this page describes what the tools implement and what was confirmed on a real radio. All numbers are hexadecimal unless noted. Multi-byte addresses and lengths are **little-endian**.

## Link

115,200 baud, 8N1, no flow control. Every exchange is request and response; the radio never speaks first. Commands are sent as one write and the tools pause briefly (tens of milliseconds) after commands that need the radio to think.

Acknowledgement byte: `06` (ACK). When a command fails, the radio simply doesn't acknowledge; there is no error code to read.

## Handshake

| Step | Send | Receive |
|---|---|---|
| 1. Identify | ASCII `PSEARCH` | 8 bytes: `06`, then 7 bytes of model text (`DP570UV`) |
| 2. Password state | ASCII `PASSSTA` | 3 bytes, the first being `50` |
| 3. System info | ASCII `SYSINFO` | `06` |
| 4. Region queries | V-frames, see below | |
| 5. Enter programming | `FF FF FF FF 0C` + ASCII `PROGRAM` | `06` |
| 6. | `02` | 8 bytes of `FF` |
| 7. | `06` | `06` |

The radio sometimes ignores the first `PSEARCH`; the tools retry up to four times, flushing the input in between. After opening the port they wait about 0.4 s, flush, and wait another 0.4 s before the first byte.

### V-frames (information queries)

`56 00 00 00 <id>` is answered by `56 <id> <len>` followed by `len` bytes of text or data. Useful ids:

| id | Answer |
|---|---|
| 01 | Firmware version string (for example `DM32.NRF.01.049`) |
| 03 | Build date |
| 04, 05 | Bootloader / hardware revision strings |
| 0A | Address range of the configuration region (8 bytes: start, end) |
| 0B | Codeplug version string |
| 0E | Address range of the start-up picture region |
| 0F | Address range of the contact database region |

> **Important, confirmed on hardware:** V-frames are answered **only before step 5**. After `PROGRAM` the radio replies `56 <id> 00` with no data. Ask for every region you will need during the handshake and keep the answers. A tool that asks later will conclude (wrongly) that a region does not exist.

## Reading

Send `52 <addr:3> <len:2>`; the radio answers with a six-byte header `57 <addr:3> <len:2>` followed by `len` data bytes. A read of 4096 bytes (one page) is the normal unit. Allow up to about 15 seconds for the data of one read to arrive.

A full read of the configuration region is 200 pages and takes about 80 seconds; the contact list is separate.

## Writing

Send `57 <addr:3> <len:2> <data>`; the radio answers `06` after it has programmed the flash. Sizes seen in use are **4096 bytes** (one page) and **2048 bytes** (the end of the start-up picture). Pause about 150 ms after each acknowledged write before the next command.

A block that doesn't exist yet is created by writing to the special address `FFF001`; the page's logical id (its last byte) tells the radio what it is, and the radio chooses where to put it. The tools re-scan the page ids afterwards to find it.

## Leaving programming mode

There is no "exit" command. **Closing the port** ends the session; power-cycling always works.

## What the tools check on top of the protocol

- Replies are length-checked; short reads raise an error that includes the bytes received.
- Every write is followed by a read-back compare.
- Before writing, the pages about to change are re-read and compared with the image the edit was based on.
