"""GTK gallery. Only a positive decision can transfer pixels to a widget."""
import os
import threading
from concurrent.futures import ThreadPoolExecutor

from .gallery import search, thumbnail
from .gallery_filter import blocked
from .i18n import tr


def _tight_rgb(image):
    width, height = image.get_width(), image.get_height()
    row, stride = width * 3, image.get_rowstride()
    if not (1 <= width <= 512 and 1 <= height <= 512 and row <= stride <= row + 3
            and image.get_n_channels() == 3 and not image.get_has_alpha()
            and image.get_bits_per_sample() == 8):
        raise ValueError("Invalid JPEG geometry")
    pixels = image.get_pixels()
    # GdkPixbuf does not guarantee padding after the last row.
    if not (stride * (height - 1) + row <= len(pixels) <= stride * height):
        raise ValueError("Invalid RGB buffer")
    return width, height, b"".join(pixels[i:i + row] for i in range(0, stride * height, stride))


def decode(data):
    from gi.repository import GdkPixbuf

    if not (4 <= len(data) <= 256 * 1024 and data.startswith(b"\xff\xd8") and data.endswith(b"\xff\xd9")):
        raise ValueError("Expected a JPEG thumbnail")
    loader = GdkPixbuf.PixbufLoader.new_with_type("jpeg")
    sizes = []

    def check_size(reader, width, height):
        sizes.append((width, height))
        if not (1 <= width <= 512 and 1 <= height <= 512):
            reader.set_size(1, 1)

    loader.connect("size-prepared", check_size)
    try:
        written = loader.write(data)
    finally:
        closed = loader.close()
    image = loader.get_pixbuf()
    if (not written or not closed or image is None or image.get_colorspace() != GdkPixbuf.Colorspace.RGB
            or sizes != [(image.get_width(), image.get_height())]):
        raise ValueError("Invalid JPEG frame")
    return _tight_rgb(image)


def _review(classifier, data):
    width, height, rgb = decode(data)
    safe = classifier.safe(width, height, rgb)
    if safe is True:
        return width, height, rgb
    if safe is False:
        return None
    raise ValueError("Missing classification")


def _work(query, stop, post):
    """Only the worker owns the classifier. Fetch at most two JPEGs concurrently."""
    try:
        if blocked(query):
            post("done", tr("منع سِتر هذه العبارة قبل إرسالها. جرّب بحثًا آخر."))
            return
        links = search(query)
        if not links:
            post("done", tr("لم نجد صورًا قابلة للفحص. جرّب عبارة أخرى."))
            return
        if len(links) > 24:
            raise ValueError("Too many results")
    except Exception:
        post("done", tr("تعذّر تحميل النتائج بأمان. راجع الاتصال ثم أعد المحاولة."))
        return

    if stop.is_set():
        return
    try:
        from .inference import Classifier

        with Classifier() as classifier, ThreadPoolExecutor(max_workers=2) as pool:
            post("begin", len(links))
            # Do not queue all downloads. Closing the window stops new work.
            pending = [pool.submit(thumbnail, url) for url in links[:2]]
            for index in range(len(links)):
                if stop.is_set():
                    return
                current = pending.pop(0)
                try:
                    jpeg = current.result()
                    if stop.is_set():
                        return
                    pixels = _review(classifier, jpeg)
                    post("tile", (index, pixels, False))
                except Exception:
                    post("tile", (index, None, True))
                if not stop.is_set() and index + 2 < len(links):
                    pending.append(pool.submit(thumbnail, links[index + 2]))
        post("done", "")
    except Exception:
        post("done", tr("تعذّر تشغيل فحص الصور. أبقينا الصور مخفية."))


def open_gallery(parent):
    import gi
    gi.require_version("Gtk", "3.0")
    gi.require_version("GdkPixbuf", "2.0")
    from gi.repository import Gtk, GLib, GdkPixbuf

    def style(widget, role):
        widget.get_style_context().add_class(role)
        return widget

    def label(text, role):
        result = style(Gtk.Label(label=text, xalign=0, wrap=True), role)
        result.set_max_width_chars(76)
        return result

    window = style(Gtk.Window(title=tr("صور سِتر"), transient_for=parent, destroy_with_parent=True,
                              modal=True), "sitr")
    window.set_default_size(890, 690)
    window.set_position(Gtk.WindowPosition.CENTER_ON_PARENT)
    panel = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
    window.add(panel)
    top = style(Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8), "toolbar")
    top.add(label(tr("فحص الصور على الحاسوب"), "sub"))
    row = Gtk.Box(spacing=8)
    entry = Gtk.Entry(placeholder_text=tr("اكتب عبارة البحث"), max_length=400)
    entry.get_accessible().set_name(tr("عبارة البحث"))
    submit = style(Gtk.Button(label=tr("صور Bing مع الفحص")), "primary")
    close = Gtk.Button(label=tr("إغلاق"))
    close.connect("clicked", lambda *_: window.destroy())
    row.pack_start(entry, True, True, 0)
    row.add(submit)
    row.add(close)
    top.add(row)
    top.add(label(tr("تصل العبارة إلى المحرّك المختار وقد يحتفظ بها. فحص الصور داخل سِتر فقط، وقد يخطئ التصنيف."),
                  "muted"))
    panel.pack_start(top, False, False, 0)
    status = label(tr("يراجع سِتر مصدر الصورة ووصفها ويفحصها على الحاسوب. إذا تعذّر الفحص تبقى الصورة مخفية."), "note")
    status.set_margin_start(18)
    status.set_margin_end(18)
    panel.pack_start(status, False, False, 0)
    progress = Gtk.ProgressBar()
    progress.get_accessible().set_name(tr("تقدّم الفحص"))
    progress.set_no_show_all(True)
    panel.pack_start(progress, False, False, 0)
    scroll = Gtk.ScrolledWindow()
    scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
    grid = Gtk.FlowBox(selection_mode=Gtk.SelectionMode.NONE, homogeneous=True,
                       column_spacing=8, row_spacing=8, min_children_per_line=1, max_children_per_line=5)
    grid.set_border_width(10)
    grid.set_valign(Gtk.Align.START)
    grid.get_accessible().set_name(tr("نتائج الصور"))
    scroll.add(grid)
    panel.pack_start(scroll, True, True, 0)
    panel.pack_end(label(tr("صور مصغّرة من Bing. نعرض فقط النسخة التي فحصها سِتر. قد يخطئ الفحص الآلي."),
                         "footer"), False, False, 0)
    stop = threading.Event()
    window.connect("destroy", lambda *_: stop.set())
    window.show_all()
    if os.geteuid() == 0:
        submit.set_sensitive(False)
        status.set_text(tr("افتح سِتر دون صلاحيات المسؤول لاستخدام معرض الصور."))
        return window

    def zoom(_, original):
        dialog = style(Gtk.Dialog(title=tr("تكبير الصورة المفحوصة"), transient_for=window,
                                  modal=True, destroy_with_parent=True), "sitr")
        dialog.add_button(tr("إغلاق"), Gtk.ResponseType.CLOSE)
        dialog.get_content_area().set_border_width(14)
        dialog.get_content_area().add(Gtk.Image.new_from_pixbuf(original))
        dialog.connect("response", lambda widget, *_: widget.destroy())
        dialog.show_all()

    def button_for(index, pixels):
        width, height, rgb = pixels
        # Rebuild only from the bytes actually passed to the classifier. Neither
        # the decoder's metadata nor an alternate full-size URL reaches GTK.
        image = GdkPixbuf.Pixbuf.new_from_bytes(GLib.Bytes.new(rgb), GdkPixbuf.Colorspace.RGB,
                                               False, 8, width, height, 3 * width)
        scale = min(164 / width, 132 / height, 1)
        preview = image.scale_simple(max(1, round(width * scale)), max(1, round(height * scale)),
                                     GdkPixbuf.InterpType.BILINEAR)
        button = Gtk.Button()
        button.add(Gtk.Image.new_from_pixbuf(preview))
        button.get_accessible().set_name(tr("تكبير الصورة المفحوصة") + " " + str(index + 1))
        button.connect("clicked", zoom, image)
        return button

    slots = []
    shown = hidden = errors = 0

    def reset():
        nonlocal shown, hidden, errors
        for child in grid.get_children():
            child.destroy()
        slots.clear()
        shown = hidden = errors = 0
        progress.set_fraction(0)
        progress.hide()

    def update(kind, value):
        nonlocal shown, hidden, errors
        if stop.is_set():
            return False
        if kind == "begin":
            progress.show()
            for _ in range(value):
                slot = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
                slot.set_size_request(185, 148)
                slot.pack_start(Gtk.Label(label=tr("بانتظار الفحص")), True, True, 0)
                slots.append(slot)
                grid.add(slot)
            grid.show_all()
        elif kind == "tile":
            index, pixels, error = value
            slot = slots[index]
            placeholder = slot.get_children()[0]
            if pixels is not None:
                try:
                    button = button_for(index, pixels)
                    slot.pack_start(button, True, True, 0)
                    placeholder.destroy()
                    slot.show_all()
                    shown += 1
                except Exception:
                    error = True
            if error:
                placeholder.set_text(tr("تعذّر الفحص"))
                errors += 1
            elif pixels is None:
                placeholder.set_text(tr("حجبها سِتر"))
                hidden += 1
            count = shown + hidden + errors
            progress.set_fraction(count / len(slots))
            status.set_text(f"{tr('فحصنا')} {count} {tr('من')} {len(slots)}")
        elif kind == "done":
            progress.hide()
            submit.set_sensitive(True)
            entry.set_sensitive(True)
            if value:
                reset()
                status.set_text(value)
            elif errors == len(slots):
                status.set_text(tr("تعذّر فحص الصور. أبقيناها مخفية، جرّب مجددًا."))
            else:
                summary = f"{tr('المعروضة')} {shown}  {tr('·  المحجوبة')} {hidden}"
                if errors:
                    summary += f"  {tr('·  تعذّر فحص')} {errors}"
                status.set_text(summary)
        return False

    def post(kind, value):
        if not stop.is_set():
            GLib.idle_add(update, kind, value)

    def start(*_):
        if not submit.get_sensitive():
            return
        query = entry.get_text().strip()
        reset()
        if not query:
            status.set_text(tr("اكتب عبارة للبحث."))
            return
        entry.set_sensitive(False)
        submit.set_sensitive(False)
        status.set_text(tr("نجهّز الفحص. تظلّ الصور مخفية حتى يكتمل فحصها."))
        threading.Thread(target=_work, args=(query, stop, post), daemon=True).start()

    submit.connect("clicked", start)
    entry.connect("activate", start)
    entry.grab_focus()
    return window
