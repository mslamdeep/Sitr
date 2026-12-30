"""Offline image search and source filtering tests."""
from html import escape
from io import BytesIO
import json
from pathlib import Path
import unittest
from unittest.mock import MagicMock, patch

from sitr import gallery, gallery_filter as filters

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "app/src/main/assets/vision"
THUMB = "https://ts2.mm.bing.net/th?id=OIP.KLiRQ8L3f13UXKnrlI1lhAHaE8&pid=15.1"


def card(t="Sunflowers", body="", **fields):
    data = {"t": t, "turl": THUMB, "purl": "https://example.org/flower", **fields}
    return '<a class="iusc" m="' + escape(json.dumps(data)) + '">' + body + "</a>"


class GalleryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.policy = filters.Rules(json.loads(filters.export_terms(ROOT)),
                                   (ASSETS / "blocked.hosts").read_text(encoding="utf8"))

    def test_local_query(self):
        for query in ("hot", "h o t", "صور بكيني", "p.o.r.n.o", "free PORNO pics",
                      "https://google.com/search?q=%2568ot", "https://example.org/photos/nude",
                      "//magnific.com/search?query=flowers&%71=%2562ikini", "عِـري", "פורנו"):
            self.assertTrue(self.policy.blocked(query), query)
        for query in ("hot coffee", "Sunflowers", "أزهار", "the naked eye", "sex education",
                      "porn addiction help", "https://magnific.com/search?query=flowers&ref=bikini"):
            self.assertFalse(self.policy.blocked(query), query)

    def test_search_inside_a_mixed_gallery(self):
        url = "https://www.magnific.com/search?format=search&term="
        for separator in ("+", "%20", "%2520"):
            self.assertTrue(self.policy.blocked(url + "hot" + separator + "girls"))
            self.assertFalse(self.policy.blocked(url + "hot" + separator + "coffee"))
        for query in ("حماية الأطفال", "التعافي من الإدمان", "sunflowers"):
            self.assertFalse(self.policy.blocked(query))

    def test_only_strict_search(self):
        with patch.object(filters, "rules", return_value=self.policy), \
                patch.object(gallery, "rules", return_value=self.policy), \
                patch.object(gallery, "_get", return_value=card().encode()) as request:
            for bad in ("", " ", None, "a" * 401, "hot", "p.o.r.n"):
                with self.assertRaises(ValueError):
                    gallery.search(bad)
            request.assert_not_called()
            self.assertEqual(gallery.search(" sky &adlt=off# "), [THUMB])
            request.assert_called_once_with("www.bing.com", "/images/search?adlt=strict&q=sky+%26adlt%3Doff%23",
                                            "text/html", 1024 * 1024)
        with patch.object(filters, "rules", side_effect=OSError):
            self.assertTrue(filters.blocked("flowers"))

    def test_only_valid_thumbnails(self):
        bad = [THUMB.replace("https", "http"), THUMB + "#extra", THUMB + "\n",
               THUMB.replace(".net/", ".net@foreign.example/"), THUMB.replace("ts2", "ts5"),
               THUMB + "&url=https://example.org", THUMB.replace("OIP.", "OIP.%2f")]
        with patch.object(gallery, "_get") as request:
            for url in bad:
                self.assertFalse(filters.results(card(turl=url), self.policy))
                with self.assertRaises(ValueError):
                    gallery.thumbnail(url)
            request.assert_not_called()
            for data in (b"", b"<svg/>", b"\xff\xd8\xff\xc0\x00\x08\x08\x00\x10\x40\x00\x03\xff\xd9"):
                request.return_value = data
                with self.assertRaises(ValueError):
                    gallery.thumbnail(THUMB)

    def test_reject_bad_transport(self):
        with patch.object(gallery, "HTTPSConnection") as client:
            response = MagicMock(status=200)
            client.return_value.getresponse.return_value.__enter__.return_value = response
            response.headers.get_content_type.return_value = "image/jpeg"
            response.getheader.side_effect = lambda name, default: default
            for status, sample in ((302, b"test"), (200, b"123456789"), (200, b"")):
                response.status = status
                response.read1 = BytesIO(sample).read1
                with self.assertRaises(ValueError):
                    gallery._get("example.invalid", "/", "image/jpeg", 8)
            self.assertEqual(client.return_value.close.call_count, 3)

    def test_sources_and_caption_are_per_photo(self):
        mixed = "https://images.unsplash.com/photos/ok"
        host = next(iter(self.policy.forbid))
        for rejected in (card(t=""), card(desc=None), card(t="hidden porno"),
                         card(purl="https://cdn." + host + "/path"),
                         card(purl="https://cdn.microbikini.co/photo"),
                         card(murl="https://example.org/gallery/nude-portrait"),
                         card(purl=mixed, body="<img alt='lace underwear collection'>"),
                         card(purl=mixed, t="Collection of lace underwear"),
                         card(purl=mixed, title="مجموعة ملابس داخلية"),
                         card().replace("&quot;t&quot;", "&quot;t&quot;:&quot;safe&quot;,&quot;t&quot;")):
            self.assertEqual(filters.results(rejected, self.policy), [], rejected)
            self.assertEqual(filters.results(rejected + card(purl=mixed), self.policy), [THUMB])
        self.assertEqual(filters.results(card() * 3, self.policy), [THUMB])
        page = "".join(card(turl=THUMB.replace("OIP.", "OIP." + str(i))) for i in range(40))
        self.assertEqual(len(filters.results(page, self.policy)), 24)


if __name__ == "__main__":
    unittest.main()
