"""Every setting the app can edit has an explanation in the app's Help table (checked from the Kotlin sources)."""
import os
import re

ROOT = os.path.join(os.path.dirname(__file__), "..", "android")


def _read(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8") as f:
        return f.read()


def test_every_setting_has_help():
    keys = set(re.findall(r'SetField\("([a-z0-9_]+)"', _read("core/src/main/kotlin/dm32/core/Codeplug.kt")))
    keys |= {"power_on_line1", "power_on_line2"}
    helped = set(re.findall(r'^\s+"([a-z0-9_]+)" to ', _read("app/src/main/kotlin/dm32/app/Help.kt"), re.M))
    assert keys, "no settings found"
    missing = sorted(keys - helped)
    assert not missing, f"settings without help text: {missing}"
