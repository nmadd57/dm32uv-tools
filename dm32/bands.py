"""Advisory check of channel TX frequencies against a band profile.

The vendor programming software lists five model variants, each with the TX ranges it allows (every variant
receives anywhere: "All RX"). The radio's own variant is not something the programming protocol is known to
report, so the profile is chosen by the user and the result is only a warning: nothing here blocks an edit.
Frequencies are compared in whole hertz so the Python, Kotlin and TypeScript versions agree exactly.
"""
import math

# id -> (label, [(low MHz, high MHz), ...]); the ranges are the vendor's, inclusive at both ends
PROFILES = {
    "v1": ("Variant 1: 144-148, 222-225, 420-450 MHz", [(144, 148), (222, 225), (420, 450)]),
    "v2": ("Variant 2: 144-148, 430-450 MHz", [(144, 148), (430, 450)]),
    "v3": ("Variant 3: 144-146, 430-440 MHz", [(144, 146), (430, 440)]),
    "v4": ("Variant 4: 144-148, 430-440 MHz", [(144, 148), (430, 440)]),
    "v5": ("Variant 5: 136-174, 400-470 MHz", [(136, 174), (400, 470)]),
}


def hz(mhz):
    return math.floor(mhz * 1e6 + 0.5)


def inside(tx_mhz, profile):
    return any(hz(lo) <= hz(tx_mhz) <= hz(hi) for lo, hi in PROFILES[profile][1])


def check(doc, profile):
    """Channels whose TX frequency is outside `profile` (receive-only channels are skipped), in channel order."""
    if profile not in PROFILES:
        raise ValueError(f"unknown profile {profile!r}; choose one of {', '.join(PROFILES)}")
    return [{"number": c["number"], "name": c["name"], "tx": c["tx"]}
            for c in doc.get("channels", [])
            if c.get("tx") is not None and not c.get("forbid_tx") and not inside(c["tx"], profile)]
