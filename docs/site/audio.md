---
title: Audio and Bluetooth
section: Reverse engineering
order: 4
---
# Audio and Bluetooth

A common wish is to hear the radio from a phone or computer. What was learned:

## The programming cable carries no audio

- The cable is a USB-to-serial adapter. Its single USB interface is a vendor-specific serial class; it has no audio class.
- Even if the accessory connector's speaker contact were wired through, a serial adapter chip has no analog-to-digital converter and cannot capture an analog waveform. At best you would read noise as bytes.
- A passive test confirmed it: three minutes of listening on an active channel produced no bytes on the serial line and no change on the modem-control pins.
- The radio's stock firmware has no command to stream received audio.

## Ways that can work

1. **A speaker line-out into an audio input.** A 3.5 mm cable from the radio's speaker output into a sound card or phone adapter with a line or microphone input. Keep the radio volume low (speaker level overloads a line input) and never connect an audio source to the microphone contact while the radio is on, as that can key the transmitter.
2. **A Bluetooth audio transmitter dongle** (a small gadget that sends the signal at its 3.5 mm plug to Bluetooth headphones). It works with headphones. It also works with a **computer** acting as a Bluetooth speaker (the A2DP *sink* role), but **not with a normal phone**: stock Android doesn't expose the sink role to apps, and an app cannot capture Bluetooth audio as it arrives.
3. **A software-defined radio** receiving the same frequency.
4. **New firmware** that streams audio over the serial link. At 115,200 baud there is room for compressed voice only.

## A codec trap worth knowing

When a computer was the receiver, the dongle connected and the stream was "active", but a recording of it was **digital silence**. Forcing the **SBC** codec on the receiving computer fixed it immediately and real audio appeared. The dongle had negotiated a higher-quality vendor codec (aptX-family) that the receiving audio stack then decoded to silence. If a Bluetooth link looks healthy and sounds silent, restrict the codec before suspecting the source.

Related lessons:

- Capture with the audio server's native tools and **validate the capture chain with a known tone** before trusting a silent recording; a compatibility layer recorded zeros while the stream was fine.
- Restricting codecs usually applies to **all** Bluetooth audio on that computer. Scope the rule to the one device if you can.
- A dongle in transmit mode doesn't advertise itself; it looks for a receiver in pairing mode. To pair, make the computer discoverable and wait for the dongle to find it.
