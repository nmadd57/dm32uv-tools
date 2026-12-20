---
title: Troubleshooting
section: Start here
order: 4
---
# Troubleshooting

| Symptom | Likely cause and fix |
|---|---|
| "No reply from the radio" | Radio off, not in normal mode, cable not fully seated, or the radio is stuck in programming mode: switch it off and on and try once. |
| The port picker is empty | The cable isn't recognised. Try another USB port or cable. On Linux, make sure your user can open the serial device (often the `dialout` group). On Windows, install the cable's driver if the device shows a warning. |
| "Could not open the port" | Another program has it open (vendor software, another tab). Close it. |
| "Short read" or timeouts mid-read | Loose cable, a charging-only USB cable, or a very long hub chain. Re-seat the cable and try again with a direct connection. |
| "This radio doesn't report the start-up picture region" | The radio's version reports its regions only during the handshake; make sure you are on a current version of the tools. |
| "Block 0xNN on the radio differs from the base read" | The radio changed since you read it. Read again and redo the edit. |
| The review screen shows "cross-reference problems" | An item points at something that no longer exists, for example a zone listing a deleted channel. Fix it or tick *Write anyway* if you know why. |
| Colours of the start-up picture look swapped | Turn on *Swap red and blue* on the picture screen. The default was confirmed on one radio. |
| Browser says it has no serial support | Use a Chromium-based browser. |

If a read fails in the middle, nothing on the radio has changed: reads are read-only.
