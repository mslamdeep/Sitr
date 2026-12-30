"""Fetch only the configured search result page and bounded JPEG thumbnails."""
from http.client import HTTPSConnection
import time
from urllib.parse import quote_plus, urlsplit

from .gallery_filter import THUMB, blocked, results, rules


def _get(host, path, mime, limit):
    # No proxy from the environment, cookies, redirects, downloads or saved responses.
    conn = HTTPSConnection(host, timeout=6)
    deadline = time.monotonic() + 12
    try:
        conn.request("GET", path, headers={"Accept": mime, "Accept-Encoding": "identity",
                                          "User-Agent": "Sitr (Linux; image search)"})
        with conn.getresponse() as response:
            if (response.status != 200 or response.headers.get_content_type() != mime
                    or response.getheader("Content-Encoding", "identity").lower() != "identity"):
                raise ValueError("Unexpected response")
            length = int(response.getheader("Content-Length", "-1"))
            if length < -1 or length > limit:
                raise ValueError("Unexpected size")
            data = bytearray()
            while True:
                chunk = response.read1(16384)
                if len(data) + len(chunk) > limit or time.monotonic() > deadline:
                    raise ValueError("Exceeded bounds")
                if not chunk:
                    break
                data.extend(chunk)
            if not data or (length >= 0 and length != len(data)):
                raise ValueError("Incomplete content")
            return bytes(data)
    finally:
        conn.close()


def search(query):
    if blocked(query):
        raise ValueError("Rejected query")
    path = "/images/search?adlt=strict&q=" + quote_plus(query.strip())
    page = _get("www.bing.com", path, "text/html", 1024 * 1024)
    return results(page.decode("utf-8", errors="replace"), rules())


def thumbnail(url):
    if not THUMB.fullmatch(url):
        raise ValueError("Rejected thumbnail")
    uri = urlsplit(url)
    data = _get(uri.hostname, uri.path + "?" + uri.query, "image/jpeg", 256 * 1024)
    # Bound decoded dimensions before handing a JPEG to the sandbox. Reject
    # non-JPEG containers, missing frames and unsupported compression modes.
    if not data.startswith(b"\xff\xd8") or not data.endswith(b"\xff\xd9"):
        raise ValueError("Unexpected file")
    pos = 2
    while pos + 9 < len(data) and data[pos] == 0xff:
        marker = data[pos + 1]
        size = int.from_bytes(data[pos + 2:pos + 4], "big")
        if size < 2 or pos + 2 + size > len(data) or marker == 0xda:
            break
        if marker in (0xc0, 0xc1, 0xc2):
            width = int.from_bytes(data[pos + 7:pos + 9], "big")
            height = int.from_bytes(data[pos + 5:pos + 7], "big")
            if size >= 8 and 0 < width <= 512 and 0 < height <= 512:
                return data
            break
        pos += 2 + size
    raise ValueError("Invalid thumbnail")
