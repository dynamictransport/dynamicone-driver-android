"""Checks one translation (res/values-<lang>) against the English source (res/values).

Usage: python -I tools/i18n/check_translation.py app/src/main/res <lang>

Reports: missing / extra names, placeholder differences (%1$s, %d, ...), plural quantities the language needs
(CLDR), unescaped apostrophes or quotes and XML errors (exit code 1), plus texts identical to English (warning).
"""
import os
import re
import sys
import xml.etree.ElementTree as ET

# CLDR cardinal plural categories Android uses for each app language (besides "other").
PLURALS = {
    "en": {"one"}, "pl": {"one", "few", "many"}, "tr": {"one"}, "ru": {"one", "few", "many"},
    "uk": {"one", "few", "many"}, "be": {"one", "few", "many"}, "uz": {"one"}, "ky": {"one"},
    "tg": {"one"}, "az": {"one"},
}
PLACEHOLDER = re.compile(r"%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfxXc%]")
# Words that legitimately stay the same in every language.
SAME_OK = re.compile(r"^[\s\d\W]*(DynamicONE|CMR|ADR|TAR|NFC|GPS|PIN|OK|TomTom|PDF|ID|E-?mail|SMS|QR|IBAN|BIC|%[^ ]*|[A-Z0-9 /·:.\-—–]+)?[\s\d\W]*$")


def load(path):
    items = {}
    root = ET.parse(path).getroot()
    for child in root:
        if child.get("translatable") == "false":
            continue
        name = child.get("name")
        if child.tag == "string":
            items[name] = ("string", raw_text(child))
        elif child.tag == "plurals":
            items[name] = ("plurals", {i.get("quantity"): raw_text(i) for i in child.findall("item")})
        elif child.tag == "string-array":
            items[name] = ("array", [raw_text(i) for i in child.findall("item")])
    return items


def raw_text(element):
    return "".join(element.itertext())


def placeholders(text):
    return sorted(m.group(0) for m in PLACEHOLDER.finditer(text) if m.group(0) != "%%")


def bad_escapes(text):
    problems = []
    stripped = text.strip()
    quoted = len(stripped) >= 2 and stripped.startswith('"') and stripped.endswith('"')
    for i, ch in enumerate(text):
        if ch in "'\"" and (i == 0 or text[i - 1] != "\\") and not quoted:
            problems.append(f"unescaped {ch}")
    return problems


def main():
    res, lang = sys.argv[1], sys.argv[2]
    source_dir, target_dir = os.path.join(res, "values"), os.path.join(res, f"values-{lang}")
    source, target, errors = {}, {}, []
    for name in sorted(os.listdir(source_dir)):
        if not name.startswith("strings") or not name.endswith(".xml"):
            continue
        source.update(load(os.path.join(source_dir, name)))
        target_file = os.path.join(target_dir, name)
        if not os.path.exists(target_file):
            errors.append(f"missing file {name}")
            continue
        try:
            target.update(load(target_file))
        except ET.ParseError as e:
            errors.append(f"{name}: XML error {e}")
    for name in sorted(set(source) - set(target)):
        errors.append(f"missing: {name}")
    for name in sorted(set(target) - set(source)):
        errors.append(f"extra (not in English): {name}")
    untranslated = []
    for name in sorted(set(source) & set(target)):
        kind, en = source[name]
        tkind, tr = target[name]
        if kind != tkind:
            errors.append(f"{name}: is {tkind}, English is {kind}")
            continue
        if kind == "string":
            pairs = [(en, tr)]
        elif kind == "array":
            if len(en) != len(tr):
                errors.append(f"{name}: {len(tr)} items, English has {len(en)}")
            pairs = list(zip(en, tr))
        else:
            needed = PLURALS.get(lang, {"one"}) | {"other"}
            missing = needed - set(tr)
            if missing:
                errors.append(f"{name}: plural quantities missing {sorted(missing)}")
            pairs = [(en.get("other", ""), t) for t in tr.values()]
        for e, t in pairs:
            if placeholders(e) != placeholders(t) and kind != "plurals":
                errors.append(f"{name}: placeholders {placeholders(t)} != English {placeholders(e)}")
            for p in bad_escapes(t):
                errors.append(f"{name}: {p}")
            if kind == "string" and t.strip() == e.strip() and not SAME_OK.match(e):
                untranslated.append(name)
    print(f"{lang}: {len(target)}/{len(source)} names")
    for e in errors:
        print("  " + e)
    if untranslated:
        # A warning: names, codes and a few short words may rightly stay as they are.
        print(f"  warning, identical to English ({len(untranslated)}): {', '.join(untranslated)}")
    sys.exit(1 if errors else 0)


if __name__ == "__main__":
    main()
