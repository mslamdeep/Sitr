"""The shared Android search dictionary and per-card image source checks."""
from functools import lru_cache
from html import unescape
import json
from pathlib import Path
import re
import unicodedata
from urllib.parse import unquote_plus, urlsplit
from zipfile import BadZipFile, ZipFile

LIB = Path("/usr/lib/sitr")
THUMB = re.compile(r"https://ts[1-4]\.mm\.bing\.net/th\?id=OIP\.[A-Za-z0-9_-]{12,100}&pid=15\.1")
FIELD = re.compile(r"q|query|search|search_query|keywords?|term|tags?|text", re.I)
MEDIA = re.compile(r"(?:^|/)(?:photos?|images?|gallery|search|tags?)/([^/]+)/?$", re.I)
DOMAIN = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9-]{2,63}")


def export_terms(root):
    """Called by build.py. Reject new Java constructs instead of dropping terms."""
    java = (root / "app/src/main/java/app/sitr/local/SearchTerms.java").read_text("utf-8")
    raw = (root / "activator/resolver/lists/vision/suggestive.hosts").read_text("utf-8")
    data = {"sites": raw}
    if 'HOT_QUERY = "hot";' not in java:
        raise ValueError("Unexpected search constants")
    for key in ("PHRASES", "EXACT", "PHOTO_EXACT", "PHOTO_PHRASES",
                "PHOTO_CONTEXT", "PHOTO_NEUTRAL", "SUPPORT"):
        if key == "SUPPORT":
            pattern = r"for \(String help : new String\[\] \{(.*?)\}\) SUPPORT\.add"
        elif key.startswith("PHOTO_"):
            pattern = rf"\b{key}\s*=\s*\{{(.*?)\}};"
        else:
            pattern = rf"\b{key}\s*=\s*Collections\.unmodifiableList\(Arrays\.asList\((.*?)\)\);"
        match = re.search(pattern, java, re.S)
        if not match:
            raise ValueError("Missing dictionary section " + key)
        body = re.sub(r"//[^\n]*", "", match[1]).replace("HOT_QUERY", '"hot"')
        terms = json.loads("[" + body.rstrip().rstrip(",") + "]")
        if not terms or not all(isinstance(v, str) and v.strip() for v in terms):
            raise ValueError("Invalid dictionary")
        data[key] = terms
    if len(data["PHRASES"]) + len(data["EXACT"]) != 320:
        raise ValueError("Review browser and gallery search dictionary")
    return json.dumps(data, ensure_ascii=False, sort_keys=True).encode()


def _normal(text):
    out = []
    for c in unicodedata.normalize("NFKD", text).lower():
        category = unicodedata.category(c)
        if c == "ـ" or category == "Cf":
            continue
        if category.startswith("M"):
            if "\u0900" <= c <= "\u097f":
                out.append(c)
        elif c.isdecimal():
            out.append(str(unicodedata.decimal(c)))
        else:
            out.append(c if c.isalpha() else " ")
    return " ".join("".join(out).translate(str.maketrans("ىیکة", "ييكه")).split())


def _words(normal):
    return [w[3:] if len(w) >= 6 and w.startswith("وال") else
            w[2:] if len(w) >= 5 and w.startswith("ال") else w for w in normal.split()]


def _decode(text):
    return unquote_plus(unquote_plus(text))


def _source(text):
    if "." not in text or "\\" in text or any(c.isspace() for c in text):
        return None
    address = urlsplit(text if "://" in text or text.startswith("//") else "//" + text)
    if address.scheme not in ("", "http", "https") or address.username is not None:
        return None
    host = (address.hostname or "").rstrip(".").encode("idna").decode("ascii").lower()
    if not DOMAIN.fullmatch(host) or len(host) > 253:
        return None
    fields = [_decode(value) for field in (address.query or address.fragment).split("&")
              for key, sep, value in [field.partition("=")] if sep and FIELD.fullmatch(unquote_plus(key))]
    return host, _decode(address.path), fields


class Rules:
    def __init__(self, data, blocked_hosts):
        def keys(a, b):
            return {"".join(_words(_normal(t))) for t in data[a] + data[b]}
        self.phrases = keys("PHRASES", "PHOTO_PHRASES")
        self.exact = keys("EXACT", "PHOTO_EXACT")
        self.longest = max(map(len, self.phrases))
        self.help = {_normal(t) for t in data["SUPPORT"]}
        self.context = {" " + _normal(t) + " " for t in data["PHOTO_CONTEXT"]}
        self.neutral = {" " + _normal(t) + " " for t in data["PHOTO_NEUTRAL"]}
        self.forbid = {s for s in blocked_hosts.splitlines() if s and not s.startswith("#")}
        self.mixed = set()
        if not self.forbid or "hot" not in self.exact or "hotimages" not in self.phrases:
            raise ValueError("Missing source rules")
        for row in data["sites"].splitlines():
            if row and not row.startswith("#"):
                mode, host = row.split()
                if mode not in ("block", "context") or not DOMAIN.fullmatch(host):
                    raise ValueError("Invalid source rule")
                (self.forbid if mode == "block" else self.mixed).add(host)
        if not self.mixed or not self.context or not self.neutral:
            raise ValueError("Incomplete source rules")

    def matches(self, text):
        normal = _normal(re.sub(r"&(?:amp|#0*38|#x0*26);", " ", text, flags=re.I))
        if not normal or normal in self.help:
            return False
        parts = _words(normal)
        if "".join(parts) in self.exact:
            return True
        for i in range(len(parts)):
            key = ""
            for j in range(i, len(parts)):
                key += parts[j]
                if len(key) > self.longest:
                    break
                if key in self.phrases:
                    return True
        return False

    def cue(self, text):
        words = " " + _normal(text) + " "
        return (not any(t in words for t in self.neutral)
                and any(t in words for t in self.context))

    def inspect(self, text, required_url=False):
        """Return (blocked, mixed-use source, contextual cue) for one field."""
        if len(text) > 4096:
            return True, False, False
        text = text.strip()
        address = _source(text)
        if not address and "%" in text:
            text = _decode(text)
            address = _source(text)
        if not address:
            return required_url or self.matches(text), False, self.cue(_decode(text))
        host, path, fields = address
        labels = host.split(".")
        suffixes = {".".join(labels[i:]) for i in range(len(labels) - 1)}
        media = MEDIA.search(path)
        denied = (not self.forbid.isdisjoint(suffixes) or self.matches(host) or self.matches(path)
                  or bool(media and self.matches(media[1])) or any(map(self.matches, fields)))
        return denied, not self.mixed.isdisjoint(suffixes), self.cue(path) or any(map(self.cue, fields))

    def blocked(self, text):
        denied, mixed, cue = self.inspect(text)
        return denied or (mixed and cue)

    def thumbnail(self, metadata, labels):
        # Keep duplicate keys visible. A harmless second title must not mask the first.
        def unique(pairs):
            result = dict(pairs)
            if len(result) != len(pairs):
                raise ValueError("Duplicate metadata")
            return result

        fields = json.loads(metadata, object_pairs_hook=unique)
        if not isinstance(fields, dict) or not all(isinstance(v, str) for v in fields.values()):
            return None
        url = fields.get("turl", "")
        if not THUMB.fullmatch(url) or not (fields.get("t", "").strip() or fields.get("desc", "").strip()):
            return None
        mixed = cue = False
        for name in ("source", "s", "purl", "murl", "t", "title", "desc"):
            if name not in fields:
                continue
            denied, contextual, signal = self.inspect(fields[name], name in ("purl", "murl"))
            if denied:
                return None
            mixed |= contextual
            cue |= signal
        for label in labels:
            denied, contextual, signal = self.inspect(label)
            if denied:
                return None
            mixed |= contextual
            cue |= signal
        return None if mixed and cue else url


@lru_cache(maxsize=1)
def rules():
    with ZipFile(LIB / "android.apk") as apk:
        entry = apk.getinfo("assets/vision/blocked.hosts")
        if not 0 < entry.file_size <= 4 * 1024 * 1024:
            raise ValueError("Missing source list")
        hosts = apk.read(entry).decode("utf-8")
    return Rules(json.loads((LIB / "gallery.json").read_bytes()), hosts)


def blocked(query):
    try:
        return not isinstance(query, str) or not query.strip() or len(query) > 400 or rules().blocked(query)
    except (OSError, ValueError, KeyError, TypeError, RuntimeError, BadZipFile):
        return True


def results(page, policy):
    """Bound individual Bing cards and never follow an HTML link."""
    urls = []
    seen = 0
    for match in re.finditer(r"<a\s[^>]{1,16384}>", page):
        tag = match[0]
        if ' class="iusc"' not in tag:
            continue
        seen += 1
        if seen > 96:
            break
        metadata = re.findall(r'\sm="([^"]*)"', tag)
        if len(metadata) != 1:
            continue
        card = page[match.end():match.end() + 16384].split("</a>", 1)[0].split("<a ", 1)[0]
        labels = []
        try:
            for element in [tag] + re.findall(r"<img\s[^>]*>", card):
                for attr in re.finditer(r"\s(?:alt|aria-label|title)\s*=\s*", element, re.I):
                    value = re.match(r'''(["'])(.*?)\1''', element[attr.end():], re.S)
                    if not value:
                        raise ValueError("Malformed label")
                    labels.append(unescape(value[2]))
            url = policy.thumbnail(unescape(metadata[0]), labels)
        except (ValueError, RecursionError):
            continue
        if url and url not in urls:
            urls.append(url)
            if len(urls) == 24:
                break
    return urls
