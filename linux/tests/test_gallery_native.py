"""Native thumbnail, classification and display boundary tests."""
import os
import threading
import unittest
from unittest.mock import Mock, patch

from sitr import gallery_native as gallery
from sitr.inference import Classifier


class NativeTests(unittest.TestCase):
    def pixbuf(self):
        pix = Mock()
        pix.get_width.return_value = 2
        pix.get_height.return_value = 2
        pix.get_n_channels.return_value = 3
        pix.get_has_alpha.return_value = False
        pix.get_bits_per_sample.return_value = 8
        pix.get_rowstride.return_value = 8
        pix.get_pixels.return_value = b"abcdef--ghijkl"
        return pix

    def test_padding_and_last_row(self):
        pix = self.pixbuf()
        for data in (b"abcdef--ghijkl", b"abcdef--ghijkl--"):
            pix.get_pixels.return_value = data
            self.assertEqual(gallery._tight_rgb(pix), (2, 2, b"abcdefghijkl"))

    def test_invalid_layout(self):
        for name, value in (("width", 0), ("height", 513), ("rowstride", 5),
                            ("rowstride", 12), ("has_alpha", True), ("bits_per_sample", 16),
                            ("n_channels", 4), ("pixels", b"short")):
            pix = self.pixbuf()
            getattr(pix, "get_" + name).return_value = value
            with self.assertRaises(ValueError):
                gallery._tight_rgb(pix)

    def test_only_safe_pixels_leave_worker(self):
        frames = [(1, 1, bytes([i, 0, 0])) for i in range(4)]
        updates = []
        with patch.object(gallery, "blocked", return_value=False), \
                patch.object(gallery, "search", return_value=["test"] * 4), \
                patch.object(gallery, "thumbnail", return_value=b"jpeg"), \
                patch.object(gallery, "decode", side_effect=frames), \
                patch("sitr.inference.Classifier") as engine:
            safe = engine.return_value.__enter__.return_value.safe
            safe.side_effect = [True, False, 1, RuntimeError()]
            gallery._work("flowers", threading.Event(), lambda k, v: updates.append((k, v)))
            self.assertEqual([c.args for c in safe.call_args_list], frames)
        self.assertEqual(updates, [("begin", 4), ("tile", (0, frames[0], False)),
                                   ("tile", (1, None, False)), ("tile", (2, None, True)),
                                   ("tile", (3, None, True)), ("done", "")])

    def test_block_before_network(self):
        with patch.object(gallery, "blocked", return_value=True), patch.object(gallery, "search") as search:
            gallery._work("blocked", threading.Event(), Mock())
            search.assert_not_called()

    def test_real_jpeg(self):
        try:
            import gi
            gi.require_version("GdkPixbuf", "2.0")
            from gi.repository import GdkPixbuf
        except (ImportError, ValueError):
            self.skipTest("GdkPixbuf not installed")
        image = GdkPixbuf.Pixbuf.new(GdkPixbuf.Colorspace.RGB, False, 8, 65, 49)
        image.fill(0x000000ff)
        ok, jpeg = image.save_to_bufferv("jpeg", [], [])
        self.assertTrue(ok)
        self.assertEqual(gallery.decode(bytes(jpeg)), (65, 49, bytes(65 * 49 * 3)))
        with self.assertRaises(ValueError):
            gallery.decode(b"<svg/>")

    @unittest.skipUnless(os.environ.get("SITR_GALLERY_GTK_TEST") == "1", "Requires installed GTK client")
    def test_installed_classifier_and_window(self):
        import gi
        gi.require_version("Gtk", "3.0")
        from gi.repository import Gtk, GdkPixbuf
        image = GdkPixbuf.Pixbuf.new(GdkPixbuf.Colorspace.RGB, False, 8, 65, 49)
        image.fill(0x000000ff)
        ok, data = image.save_to_bufferv("jpeg", [], [])
        self.assertTrue(ok)
        with Classifier() as classifier:
            self.assertEqual(gallery._review(classifier, bytes(data)), (65, 49, bytes(65 * 49 * 3)))
            self.assertFalse(classifier.safe(65, 49, b"bad"))
        window = Gtk.Window()
        try:
            child = gallery.open_gallery(window)
            self.assertTrue(child.get_visible())
            child.destroy()
        finally:
            window.destroy()
