#!/usr/bin/env python3
"""Check IME subtype metadata that is easy to misname but still parses as XML."""
import sys
import xml.etree.ElementTree as ET

android = "{http://schemas.android.com/apk/res/android}"
root = ET.parse(sys.argv[1]).getroot()
assert root.tag == "input-method"
subtypes = root.findall("subtype")
by_locale = {element.get(android + "imeSubtypeLocale"): element for element in subtypes}
assert len(subtypes) == len(by_locale) == 2
assert set(by_locale) == {"en", "bn_BD"}
for subtype in subtypes:
    assert subtype.get(android + "imeSubtypeMode") == "keyboard"
    assert subtype.get(android + "label", "").startswith("@string/")
    assert subtype.get(android + "subtypeLocale") is None  # spell-checker attribute
assert by_locale["en"].get(android + "isAsciiCapable") == "true"
assert "EnabledWhenDefaultIsNotAsciiCapable" in by_locale["en"].get(
    android + "imeSubtypeExtraValue", ""
).split(",")
print("PASS  English and Bangla use distinct keyboard subtype attributes")
