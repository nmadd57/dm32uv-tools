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
    src = _read("app/src/main/kotlin/dm32/app/Help.kt")
    block = src[src.index("private val settings"):src.index("fun setting(key")]
    helped = set(re.findall(r'^\s+"([a-z0-9_]+)" to ', block, re.M))
    titled = set(re.findall(r'"([a-z0-9_]+)" to "', src[src.index("private val titles"):src.index("fun settingTitle")]))
    sectioned = set(re.findall(r'"([a-z0-9_]+)"', src[src.index("val SETTING_SECTIONS"):]))
    assert not sorted(keys - titled), f"settings without a title: {sorted(keys - titled)}"
    assert not sorted(keys - sectioned), f"settings missing from a section: {sorted(keys - sectioned)}"
    assert keys, "no settings found"
    missing = sorted(keys - helped)
    assert not missing, f"settings without help text: {missing}"
