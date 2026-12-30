"""Use the same signed translation tables as Android and Windows."""
from pathlib import Path
import os
import re
import tempfile
import zipfile

LIB = Path(__file__).resolve().parent.parent
LANGUAGES = {
    "ar": "العربية", "en": "English", "es": "Español", "fr": "Français",
    "pt-BR": "Português (Brasil)", "de": "Deutsch", "tr": "Türkçe",
    "id": "Bahasa Indonesia", "hi": "हिन्दी", "ur": "اردو", "zh-Hans": "简体中文",
}
_current = "ar"
_terms = {}


def tag():
    return _current


def rtl():
    return tag() in ("ar", "ur")


def tr(value):
    return _terms.get(value, value)


def _read(archive, lang):
    entry = archive.getinfo("assets/i18n/" + lang.split("-")[0] + ".tsv")
    if entry.file_size > 1048576:
        raise ValueError("Invalid translation table size")
    result = []
    for i, row in enumerate(archive.read(entry).decode("utf-8").splitlines(), 1):
        key, value = row.split("\t")
        if str(i) != key or not value.strip():
            raise ValueError("Invalid catalog row")
        result.append(re.sub(r"\\(n|u206[689])", lambda m: "\n" if m[1] == "n"
                             else chr(int(m[1][1:], 16)), value))
    return result


def catalog(lang, apk=None, supplement=None):
    if lang not in LANGUAGES:
        raise ValueError("Unknown language")
    with zipfile.ZipFile(apk or LIB / "android.apk") as archive:
        keys = _read(archive, "ar")
        values = _read(archive, lang)
    if not keys or len(set(keys)) != len(keys) or len(values) != len(keys):
        raise ValueError("Translation mismatch")
    result = dict(zip(keys, values))
    rows = (supplement or LIB / "linux.tsv").read_text("utf-8").splitlines()
    if not rows or rows[0].split("\t") != list(LANGUAGES):
        raise ValueError("Unexpected Linux translation columns")
    column = list(LANGUAGES).index(lang)
    for row in rows[1:]:
        fields = row.split("\t")
        if len(fields) != len(LANGUAGES) or not all(f.strip() for f in fields) or fields[0] in result:
            raise ValueError("Incomplete or duplicate Linux translation")
        if sorted(re.findall(r"\{\d+\}", fields[0])) != sorted(re.findall(r"\{\d+\}", fields[column])):
            raise ValueError("Mismatched substitution fields")
        result[fields[0]] = fields[column]
    return result


def _preference():
    base = Path(os.environ.get("XDG_CONFIG_HOME", ""))
    return (base if base.is_absolute() else Path.home() / ".config") / "sitr" / "language"


def select(lang, save=False):
    global _current, _terms
    if lang not in LANGUAGES:
        return False
    path = None
    try:
        translated = catalog(lang) if lang != "ar" else {}
        if save:
            target = _preference()
            target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as stream:
                path = Path(stream.name)
                stream.write((lang + "\n").encode("ascii"))
            os.replace(path, target)
    except (OSError, KeyError, ValueError, zipfile.BadZipFile):
        if path:
            path.unlink(missing_ok=True)
        return False
    _current, _terms = lang, translated
    return True


def restore():
    try:
        with _preference().open(encoding="ascii") as stream:
            if select(stream.read(16).strip()):
                return
    except (OSError, UnicodeError):
        pass
    select("ar")
