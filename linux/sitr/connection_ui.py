"""GTK phone assistance. Only the visible page can accept a discovery result."""

from dataclasses import replace
import threading
import time

from . import phone, wireless
from .i18n import tr


class ConnectionMixin:
    def cancel_connection(self):
        # reset() and window destruction invalidate any pending GLib callbacks.
        self._connection_page = object()
        if getattr(self, "_stop_follow", None):
            self._stop_follow.set()
            self._stop_follow = None
        if getattr(self, "_invitation", None):
            self._invitation.close()
            self._invitation = None

    def connections(self):
        from .ui import button, label, panel
        self.reset(tr("جهّز هاتف أندرويد"), tr("فحص الهاتف"))
        self.page.add(panel(button(tr("كابل USB"), self.usb, True),
                            label(tr("وصّل الهاتف بكابل يدعم نقل البيانات وامنح الإذن لحاسوب موثوق."), "muted")))
        self.page.add(panel(label(tr("لاسلكيًا"), "sub"),
                            label(tr("أندرويد ١١ فأحدث  •  وصّل الجهازين بنفس شبكة الواي فاي الخاصة.")),
                            button(tr("إظهار رمز الإقران"), lambda: self._discover("qr")),
                            button(tr("رمز من ٦ أرقام"), lambda: self._discover("code")),
                            button(tr("هاتفي مقترن"), lambda: self._discover("known"))))
        self.foot.add(button(tr("فحص الهاتف"), self.scan))
        self.show_page(tr("التصحيح يمنح صلاحيات واسعة. اسمح لحاسوب تثق به فقط."))

    @staticmethod
    def _qr_image(offer):
        from .ui import GLib, GdkPixbuf, Gtk
        matrix = offer.matrix()
        side = len(matrix)
        rgb = bytes(pixel for row in matrix for dark in row for pixel in ((0, 0, 0) if dark else (255, 255, 255)))
        pix = GdkPixbuf.Pixbuf.new_from_bytes(GLib.Bytes.new(rgb), GdkPixbuf.Colorspace.RGB,
                                              False, 8, side, side, side * 3)
        image = Gtk.Image.new_from_pixbuf(pix.scale_simple(side * 5, side * 5, GdkPixbuf.InterpType.NEAREST))
        image.get_accessible().set_name(tr("رمز إقران هذا الحاسوب بالهاتف، متاح أيضًا برمز من ستة أرقام"))
        return image

    def _discover(self, mode):
        from .ui import GLib, box, button, label
        self.reset(tr("الهواتف المقترنة") if mode == "known" else tr("جهّز الاتصال اللاسلكي"), tr("لاسلكيًا"))
        page = self._connection_page
        self.page.add(label(tr("من الضبط افتح «خيارات المطوّر». فعّل التصحيح اللاسلكي ثم اضغط على اسمه لتظهر طريقتا الإقران. استخدم شبكة خاصة تثق بها.")))
        invitation = None
        expires = time.monotonic() + 300
        if mode == "qr":
            invitation = self._invitation = wireless.Invitation()
            expires = invitation.expires
            self.page.add(label(tr("اختر «إقران جهاز برمز QR»"), "step"))
            try:
                image = self._qr_image(invitation)
            except RuntimeError as exc:
                self._wifi_error(str(exc), mode)
                return
            self.page.add(image)
            self.page.add(label(tr("استخدم ماسح التصحيح اللاسلكي. الكاميرا العادية لا تدعم الإقران."), "note"))
        elif mode == "code":
            self.page.add(label(tr("اختر «إقران جهاز باستخدام رمز إقران»"), "step"))
            self.page.add(label(tr("أبقِ الأرقام ظاهرة واختر هاتفك هنا.")))
        status = label("", "muted")
        peers = box()
        self.page.add(status)
        self.page.add(peers)
        self.foot.add(button(tr("العودة إلى الاتصال"), self.connections))
        self.show_page(tr("يمنح الإقران هذا الحاسوب صلاحية تصحيح الأخطاء."))
        searching = False
        previous = None

        def receive(found, error):
            nonlocal searching, previous
            if self._connection_page is not page or time.monotonic() >= expires:
                return False
            searching = False
            if error:
                self._wifi_error(error, mode)
                return False
            if invitation:
                matches = [p for p in found if p.offer == invitation.name]
                if len(matches) == 1:
                    image.clear()
                    self._invitation = None  # Ownership moves to the one-shot pairing operation.
                    self._pair(matches[0], invitation)
                return False
            entries = [p for p in found if bool(p.connected) == (mode == "known")]
            if entries == previous:
                return False
            previous = entries
            for child in peers.get_children():
                peers.remove(child)
            for peer in entries:
                if peer.connected:
                    title = peer.connected.model + "  ·  " + peer.endpoint
                    peers.add(button(title, lambda p=peer: self.inspect(p.connected)))
                else:
                    peers.add(button(tr("إدخال الرمز") + "  ·  " + peer.pairing, lambda p=peer: self._ask_code(p)))
            peers.show_all()
            status.set_text(tr("اختر هاتفك من القائمة.") if entries else
                            tr("نبحث عن هاتف متصل مسبقًا…") if mode == "known" else
                            tr("ننتظر فتح نافذة الإقران على الهاتف…"))
            return False

        def read():
            try:
                found = wireless.nearby(invitation.name if invitation else None)
            except RuntimeError as exc:
                GLib.idle_add(receive, [], str(exc))
            else:
                GLib.idle_add(receive, found, None)

        def tick():
            nonlocal searching
            if self._connection_page is not page:
                return False
            remaining = expires - time.monotonic()
            if remaining <= 0:
                self._wifi_error(tr("انتهت صلاحية رمز الإقران. اعرض رمزًا جديدًا عندما يكون هاتفك جاهزًا.")
                                 if invitation else tr("توقّف البحث عن الهواتف. افتح نافذة الإقران وأعد البحث."), mode)
                return False
            if invitation:
                status.set_text(tr("بانتظار مسح الرمز…") + "  " + str(int(remaining) // 60) + f":{int(remaining) % 60:02d}")
            if not searching:
                searching = True
                threading.Thread(target=read, daemon=True).start()
            return True

        tick()
        GLib.timeout_add_seconds(2, tick)

    def _wifi_error(self, message, mode):
        from .ui import button, label
        self.reset(tr("أعد الاتصال لاسلكيًا"), tr("لاسلكيًا"))
        self.page.add(label(message, "warning"))
        self.page.add(label(tr("إذا منعت الشبكة اكتشاف الأجهزة، استخدم كابل بيانات.")))
        self.foot.add(button(tr("إعادة البحث"), lambda: self._discover(mode), True))
        self.foot.add(button(tr("العودة إلى الاتصال"), self.connections))
        self.show_page(tr("أبقِ الجهازين على شبكة واي فاي واحدة."))

    def _ask_code(self, peer):
        from .ui import Gtk, button, label
        self.reset(tr("أدخل رمز الإقران"), tr("لاسلكيًا"))
        self.page.add(label(tr("أبقِ نافذة الإقران مفتوحة على هاتفك.") + "  " + peer.pairing))
        entry = Gtk.Entry()
        entry.set_visibility(False)
        entry.set_input_purpose(Gtk.InputPurpose.PIN)
        entry.set_direction(Gtk.TextDirection.LTR)
        entry.set_max_length(6)
        entry.set_placeholder_text(tr("الأرقام الستة الظاهرة على الهاتف"))
        self.page.add(entry)
        self.page.add(label(tr("رمز لمرة واحدة. لا تشاركه مع أحد."), "note"))

        def submit():
            code = entry.get_text()
            entry.set_text("")
            self._pair(peer, code)

        entry.connect("activate", lambda *_: submit())
        self.foot.add(button(tr("إقران وفحص الهاتف"), submit, True))
        self.foot.add(button(tr("العودة إلى الاتصال"), self.connections))
        self.show_page(tr("أدخل الرمز على حاسوب تثق به فقط."))
        entry.grab_focus()

    def _pair(self, peer, credential):
        self.work(tr("نُقرن الهاتف بهذا الحاسوب"), lambda: wireless.pair(peer, credential),
                  self.inspect, self.connections)

    def phone_finish(self, info):
        from .ui import button, label
        if info.filter_update:
            self.page.add(label(tr("يتوفّر تحديث") + "  ·  " + tr("فلتر المواقع") +
                                "  ·  " + info.filter_revision, "warning"))
        if info.word_update:
            self.page.add(label(tr("حدّث فلتر الكلمات برمزك على الهاتف."), "warning"))
        if not info.can_follow:
            return
        self.page.add(button(tr("التحقّق من الحماية"), lambda: self._follow(info, False)))
        if not info.target.wireless:
            self.page.add(button(tr("إيقاف تلقائي بعد النجاح"), lambda: self.confirm(
                tr("تصحيح USB"), tr("متابعة الهاتف حتى ١٥ دقيقة دون قراءة رمزك. سيُوقَف تصحيح USB تلقائيًا بعد نجاح التحقق فقط."),
                tr("تشغيل المتابعة"), lambda: self._follow(info, True))))

    def _follow(self, info, automatic):
        from .ui import GLib, box, button, label, panel, row
        self.reset(tr("التحقّق من الحماية"), info.model)
        page = self._connection_page
        stop = self._stop_follow = threading.Event()
        state = box()
        state.add(label(tr("نراجع حالة سِتر على الهاتف…")))
        self.page.add(state)
        self.foot.add(button(tr("إلغاء"), lambda: self.report(info)))
        self.show_page(tr("أبقِ الكابل موصولًا حتى نتحقّق من الحماية ونوقف تصحيح USB.") if automatic else
                       tr("اكتب الرمز على الهاتف فقط."))

        def display(reading, error=None, final=False):
            if page is not self._connection_page:
                return False
            for child in state.get_children():
                state.remove(child)
            if error:
                state.add(label(error, "warning"))
            else:
                words = {"current": tr("القواعد محفوظة"), "off": tr("غير مفعّل"),
                         "partial": tr("بعض المتصفّحات فقط"), "update": tr("حدّث القواعد برمزك"),
                         "conflict": tr("سياسة حجب أخرى"), "missing": tr("راجع القواعد على الهاتف")}
                site = tr("نجح على الشبكة الحالية") if reading.protected else {
                    "bypass": tr("رُصد تجاوز"), "fail": tr("فشل الاختبار"),
                    "testing": tr("جارٍ الفحص")}.get(reading.probe, tr("لا نتيجة مؤكّدة"))
                state.add(panel(row(tr("فلترة المواقع"), site),
                                row(tr("فلتر الكلمات"), words.get(reading.words, tr("تعذّر الفحص")))))
                if reading.words == "update":
                    state.add(label(tr("حدّث فلتر الكلمات برمزك على الهاتف."), "warning"))
                if reading.usb == "confirmed":
                    state.add(label(tr("أكّد أندرويد إيقاف تصحيح USB. افصل الكابل الآن."), "note"))
                elif reading.usb == "manual":
                    state.add(label(tr("تعذّر تأكيد الإيقاف. تأكّد من إيقاف تصحيح USB في خيارات المطوّر قبل فصل الكابل."), "warning"))
                elif not reading.protected:
                    state.add(label(tr("اختر «تفعيل الحماية معًا» على الهاتف وراجع الأذونات.") if reading.pin == "none"
                                    else tr("افتح سِتر واضغط «فحص الحماية» على الشبكة الحالية."), "note"))
                elif not reading.ready:
                    state.add(label(tr("افتح «فلتر كلمات البحث» في سِتر على الهاتف وراجع حالته."), "warning"))
            if final:
                for child in self.foot.get_children():
                    self.foot.remove(child)
                if reading and reading.usb:
                    self.foot.add(button(tr("إنهاء"), self.home, True))
                else:
                    updated = replace(info, word_update=bool(reading and reading.words == "update"))
                    self.foot.add(button(tr("رجوع"), lambda: self.report(updated)))
                    self.foot.add(button(tr("إعادة الفحص"), lambda: self._follow(updated, False), True))
                self.show_page(tr("من «التصحيح اللاسلكي» اختر هذا الحاسوب ثم «نسيان»، وأوقف التصحيح.")
                               if info.target.wireless else "")
            state.show_all()
            return False

        def worker():
            try:
                result = phone.monitor(info.target, confirmed=True, auto_usb=automatic,
                                       cancel=stop, progress=lambda s: GLib.idle_add(display, s))
            except RuntimeError as exc:
                GLib.idle_add(display, None, str(exc), True)
            else:
                GLib.idle_add(display, result, None, True)

        threading.Thread(target=worker, daemon=True).start()
