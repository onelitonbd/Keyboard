#!/usr/bin/env python3
"""Generate the bundled, dependency-free TSV form of the MPL-2.0 Avro grammar.

The original, unmodified JSON and its licence are shipped next to the output.
Use --check to verify that the committed TSV matches the original JSON.
"""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "android/app/src/main/assets/avro"
SOURCE = ASSETS / "AvroPhonetic.json"
OUTPUT = ASSETS / "AvroPhonetic.tsv"


def field(value: str) -> str:
    if not isinstance(value, str) or any(ch in value for ch in "\t\r\n"):
        raise ValueError(f"Unsupported grammar field: {value!r}")
    return value


def build() -> str:
    grammar = json.loads(SOURCE.read_text(encoding="utf-8"))
    rows = ["# Generated from AvroPhonetic.json; MPL-2.0. See NOTICE.txt."]
    for key in ("vowel", "consonant", "casesensitive", "number"):
        rows.append("\t".join(("H", key, field(grammar[key]))))
    for pattern in grammar["patterns"]:
        rows.append("\t".join(("P", field(pattern["find"]), field(pattern["replace"]))))
        for rule in pattern.get("rules", []):
            rows.append("\t".join(("R", field(rule["replace"]))))
            for match in rule["matches"]:
                rows.append("\t".join((
                    "M", field(match["type"]), field(match["scope"]),
                    field(match.get("value", "")),
                )))
    return "\n".join(rows) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    generated = build()
    if args.check:
        if not OUTPUT.exists() or OUTPUT.read_text(encoding="utf-8") != generated:
            raise SystemExit(f"{OUTPUT} is stale; run {Path(__file__).name}")
        print("PASS  bundled Avro grammar matches its source JSON")
    else:
        OUTPUT.write_text(generated, encoding="utf-8")
        print(f"Wrote {OUTPUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
