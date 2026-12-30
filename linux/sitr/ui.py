"""Sitr GTK client. The UI and the USB helper never run as root."""
import os
from pathlib import Path
import subprocess
import sys
import threading

import gi
gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, GLib, Gdk, GdkPixbuf, Pango

from . import admin, phone, i18n
from .connection_ui import ConnectionMixin
from .i18n import tr

LIB = Path(__file__).resolve().parent.parent
VERSION = "0.2.0 β"
TEST = "https://www.google.com/search?q=sitr-word-check-731"
ERRORS = {
    11: "تعذّر فحص DNS. يمكنك ضبط المتصفّحات وحدها.",
    12: "سياسة حجب أخرى",
    13: "تعذّر تأكيد اتصال المزوّدين الثلاثة أو تشغيل الخدمة. لم نحوّل DNS إليها.",
    14: "لم تبدأ خدمة سِتر المحلية.",
    15: "لم نتأكد من الحجب والبحث الآمن معًا. راجع الاتصال وأعد الاختبار.",
    16: "تعذّر إكمال التغيير. راجع حالة الخدمة والسياسات في صفحة حماية الحاسوب.",
    17: "تعذّرت استعادة إعدادات الشبكة. راجع مسؤول النظام فورًا.",
    18: "هناك طلب حماية آخر قيد التنفيذ. انتظر اكتماله.",
    126: "لم يبدأ التثبيت. بقيت إعدادات الحماية كما هي.",
    127: "تعذّر الحصول على إذن المسؤول. تحقّق من تشغيل Polkit.",
}


def box(vertical=True, gap=12):
    return Gtk.Box(orientation=Gtk.Orientation.VERTICAL if vertical else Gtk.Orientation.HORIZONTAL,
                   spacing=gap)


def style(widget, role):
    widget.get_style_context().add_class(role)
    return widget


def label(text, role="", center=False):
    result = Gtk.Label(label=text, xalign=0.5 if center else 0)
    result.set_line_wrap(True)
    result.set_line_wrap_mode(Pango.WrapMode.WORD_CHAR)
    result.set_max_width_chars(38)
    if center:
        result.set_justify(Gtk.Justification.CENTER)
    return style(result, role) if role else result


def button(caption, event, primary=False):
    btn = Gtk.Button(label=caption)
    btn.connect("clicked", lambda *_: event())
    if primary:
        style(btn, "primary")
    return btn


def picture(name, width, height):
    pix = GdkPixbuf.Pixbuf.new_from_file_at_scale(str(LIB / name), width, height, True)
    return Gtk.Image.new_from_pixbuf(pix)


def devices_picture(width):
    # Match the shield position on the 640 × 496 illustration used by the site.
    art = Gtk.Overlay()
    art.set_halign(Gtk.Align.CENTER)
    art.add(picture("devices.svg", width, round(width * 496 / 640)))
    size = round(width * 220 / 640)
    shield = picture("mark.png", size, size)
    shield.set_halign(Gtk.Align.CENTER)
    shield.set_valign(Gtk.Align.CENTER)
    shield.set_margin_end(round(width * 78 / 640))
    shield.set_margin_bottom(round(width * 66 / 640))
    art.add_overlay(shield)
    return art


def row(name, value):
    grid = box(False, 15)
    grid.pack_start(label(name, "muted"), False, False, 0)
    v = label(value, "step")
    v.set_xalign(1)
    grid.pack_end(v, True, True, 0)
    return grid


def panel(*lines):
    card = style(box(True, 10), "sheet")
    for n, child in enumerate(lines):
        if n:
            card.add(Gtk.Separator())
        card.add(child)
    return card


def local_status():
    try:
        return admin.protection_state()
    except (admin.Problem, OSError):
        raise RuntimeError(tr(ERRORS[12])) from None


def apply(mode):
    if mode not in ("enable", "browsers"):
        raise ValueError("Unsupported action")
    try:
        result = subprocess.run(["/usr/bin/pkexec", "/usr/lib/sitr/sitr/admin.py", mode],
                                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL)
    except OSError:
        raise RuntimeError(tr(ERRORS[127])) from None
    if result.returncode:
        raise RuntimeError(tr(ERRORS.get(result.returncode, ERRORS[16])))
    return local_status()


def direction():
    Gtk.Widget.set_default_direction(Gtk.TextDirection.RTL if i18n.rtl() else Gtk.TextDirection.LTR)


class Window(Gtk.Window, ConnectionMixin):
    def __init__(self):
        super().__init__(title=tr("سِتر   |   حماية الهاتف والحاسوب"))
        self.set_icon_from_file(str(LIB / "mark.png"))
        self.set_default_size(940, 640)
        self.set_size_request(650, 420)
        self.set_position(Gtk.WindowPosition.CENTER)
        self.busy = False
        self.connect("destroy", lambda *_: self.cancel_connection())
        self.connect("delete-event", lambda *_: self.busy)
        self.connect("destroy", lambda *_: Gtk.main_quit() if Gtk.main_level() else None)
        style(self, "sitr")
        frame = box(gap=0)
        self.add(frame)
        header = style(box(False, 9), "toolbar")
        header.add(picture("mark.png", 42, 42))
        header.add(picture("wordmark.png", 57, 38))
        header.add(label("   /   Linux", "muted"))
        self.language = Gtk.MenuButton()
        face = box(False, 6)
        face.add(Gtk.Image.new_from_icon_name("preferences-desktop-locale-symbolic", Gtk.IconSize.BUTTON))
        self.language_name = label(i18n.LANGUAGES[i18n.tag()], "step")
        face.add(self.language_name)
        self.language.add(face)
        menu = Gtk.Menu()
        for code, name in i18n.LANGUAGES.items():
            item = Gtk.MenuItem(label=name)
            item.connect("activate", lambda _, choice=code: self.set_language(choice))
            menu.append(item)
        menu.show_all()
        self.language.set_popup(menu)
        header.pack_end(self.language, False, False, 0)
        self.gallery = button(tr("بحث الصور عبر سِتر"), self.open_gallery)
        header.pack_end(self.gallery, False, False, 0)
        self.back = button(tr("اختيار الجهاز"), self.home)
        header.pack_end(self.back, False, False, 0)
        frame.pack_start(header, False, False, 0)
        self.scroll = Gtk.ScrolledWindow()
        self.scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        self.page = style(box(gap=13), "canvas")
        self.page.set_border_width(28)
        self.scroll.add(self.page)
        frame.pack_start(self.scroll, True, True, 0)
        self.foot = style(box(False), "footer")
        frame.pack_end(self.foot, False, False, 0)
        self.home()

    def open_gallery(self):
        try:
            from .gallery_native import open_gallery
            open_gallery(self)
        except (ImportError, OSError, RuntimeError, GLib.Error, ValueError):
            self.notice(tr("تعذّر تشغيل فحص الصور. أبقينا الصور مخفية."))

    def notice(self, text):
        message = Gtk.MessageDialog(transient_for=self, modal=True, destroy_with_parent=True,
                                    message_type=Gtk.MessageType.WARNING,
                                    buttons=Gtk.ButtonsType.NONE, text=text)
        message.add_button(tr("إغلاق"), Gtk.ResponseType.CLOSE)
        message.run()
        message.destroy()

    def set_language(self, code):
        if self.busy or not self.language.get_visible() or code == i18n.tag():
            return
        if not i18n.select(code, save=True):
            self.notice(tr("تعذّر حفظ اللغة. راجع تثبيت سِتر وصلاحياتك."))
            return
        direction()
        self.language_name.set_text(i18n.LANGUAGES[code])
        self.set_title(tr("سِتر   |   حماية الهاتف والحاسوب"))
        self.gallery.set_label(tr("بحث الصور عبر سِتر"))
        self.back.set_label(tr("اختيار الجهاز"))
        self.home()

    def reset(self, title, stage="", home=False):
        self.cancel_connection()
        for area in (self.page, self.foot):
            for widget in area.get_children():
                area.remove(widget)
        self.scroll.get_vadjustment().set_value(0)
        self.back.set_no_show_all(home)
        self.back.set_visible(not home)
        self.language.set_no_show_all(not home)
        self.language.set_visible(home)
        self.language.set_tooltip_text(tr("لغة المساعد"))
        self.language.get_accessible().set_name(tr("لغة المساعد"))
        self.gallery.set_no_show_all(not home)
        self.gallery.set_visible(home)
        if home:
            self.gallery.set_tooltip_text(tr("يفحص سِتر الصور داخل المعرض فقط. قد يخطئ الفحص."))
        if stage:
            self.page.add(label(stage, "overline"))
        if title:
            self.page.add(label(title, "title"))

    def show_page(self, text):
        tip = label(text, "fine")
        tip.set_xalign(1)
        self.foot.pack_end(tip, True, True, 0)
        self.show_all()

    def home(self):
        self.reset("", home=True)
        content = box(False, 24)
        actions = box(gap=14)
        actions.set_valign(Gtk.Align.CENTER)
        actions.add(label(tr("اختيار الجهاز"), "overline"))
        actions.add(label(tr("أيّ جهاز تريد حمايته؟"), "title"))
        for title, info, glyph, call, primary in (
                (tr("حماية الحاسوب"), tr("فلتر المواقع") + "  ·  " + tr("فلتر الكلمات"), "computer-symbolic", self.pc, True),
                (tr("حماية الهاتف"), tr("تثبيت سِتر أو تحديثه على أندرويد"), "phone-symbolic", self.connections, False)):
            btn = style(Gtk.Button(), "choice")
            if primary:
                style(btn, "primary")
            body = box(False, 17)
            body.add(Gtk.Image.new_from_icon_name(glyph, Gtk.IconSize.DIALOG))
            captions = box(gap=2)
            captions.add(label(title, "sub"))
            captions.add(label(info, "muted"))
            body.pack_start(captions, True, True, 0)
            body.add(Gtk.Image.new_from_icon_name("go-next-symbolic", Gtk.IconSize.BUTTON))
            btn.add(body)
            btn.get_accessible().set_name(title)
            btn.connect("clicked", lambda _, fn=call: fn())
            actions.add(btn)
        content.pack_start(actions, True, True, 0)
        illustration = style(box(gap=4), "rail")
        illustration.set_valign(Gtk.Align.CENTER)
        illustration.add(devices_picture(315 if self.get_size()[0] >= 790 else 205))
        illustration.add(label(tr("مساعد الحماية"), "step", True))
        content.pack_end(illustration, False, False, 0)
        self.page.pack_start(content, True, True, 0)
        self.update_alert()
        self.foot.add(label(tr("نسخة المساعد") + "  •  " + VERSION, "step"))
        self.show_page(tr("ستراجع الإعدادات وتوافق عليها قبل التثبيت."))

    def update_alert(self):
        try:
            words, sites, revision = admin.updates()
        except (admin.Problem, OSError, ValueError, KeyError):
            self.page.add(label(tr("تعذّر فحص القواعد"), "warning"))
            return False, False
        if words or sites:
            filters = [name for name, pending in [(tr("فلتر الكلمات"), words),
                       (tr("فلتر المواقع"), sites)] if pending]
            self.page.add(label(tr("راجع تحديث الفلتر") + "  ·  " +
                                " + ".join(filters) + "  ·  " + revision, "warning"))
        return words, sites

    def confirm(self, title, text, action, callback):
        dialog = Gtk.MessageDialog(transient_for=self, modal=True, destroy_with_parent=True,
                                   message_type=Gtk.MessageType.QUESTION,
                                   buttons=Gtk.ButtonsType.NONE, text=title)
        dialog.format_secondary_text(text)
        dialog.add_button(tr("إلغاء"), Gtk.ResponseType.CANCEL)
        dialog.add_button(action, Gtk.ResponseType.OK)
        dialog.set_default_response(Gtk.ResponseType.CANCEL)
        accept = dialog.run() == Gtk.ResponseType.OK
        dialog.destroy()
        if accept:
            callback()

    def work(self, title, task, done, retry):
        if self.busy:
            return
        self.busy = True
        self.reset(title)
        self.back.set_sensitive(False)
        wait = Gtk.Spinner()
        wait.set_size_request(44, 44)
        self.page.pack_start(wait, True, True, 0)
        wait.start()
        self.show_page(tr("انتظر انتهاء العملية قبل إغلاق النافذة."))

        def finish(value, problem):
            self.busy = False
            self.back.set_sensitive(True)
            if problem:
                self.reset(tr("لم يكتمل التحقّق"))
                self.page.add(label(problem, "warning"))
                self.foot.add(button(tr("إعادة الفحص"), retry, True))
                self.show_page(tr("لم يكتمل التثبيت. راجع الحالة أدناه قبل المحاولة مجددًا."))
            else:
                done(value)
            return False

        def worker():
            try:
                result = task()
            except RuntimeError as exc:
                GLib.idle_add(finish, None, str(exc))
            except Exception:
                GLib.idle_add(finish, None, tr("تعذّر إكمال التغيير. راجع حالة الخدمة والسياسات في صفحة حماية الحاسوب."))
            else:
                GLib.idle_add(finish, result, None)
        threading.Thread(target=worker, daemon=True).start()

    def pc(self):
        self.work(tr("نفحص حاسوبك"), local_status, self.pc_page, self.pc)

    def pc_page(self, state, checked=None):
        words, dns, compatible, active = state
        self.reset(tr("حماية الحاسوب"), "Linux")
        new_words, new_sites = self.update_alert()
        if checked is not None:
            self.page.add(label(tr("نجح اختبار حجب المواقع والبحث الآمن.")
                                if checked else tr("لم نتأكد من الحجب والبحث الآمن معًا. راجع الاتصال وأعد الاختبار."),
                                "note" if checked else "warning"))
        self.page.add(panel(
            row(tr("فلتر المواقع"), tr("الفحص الثلاثي يعمل") if active else tr("الفحص الثلاثي يحتاج مراجعة") if dns else tr("غير مفعّل")),
            row(tr("فلتر كلمات البحث"), tr("١٠٠٠ قاعدة") if words else tr("متاح للتثبيت")),
            row((tr("البحث الآمن") + "  ·  " + tr("تقييد يوتيوب")), tr("محفوظ") if words else tr("متاح للتثبيت"))))
        if not compatible:
            self.page.add(label(tr("يتطلّب فلتر المواقع إعدادًا متوافقًا لخدمة systemd-resolved. ستبقى شبكتك كما هي."), "warning"))
        else:
            self.page.add(label(tr("تبدأ الخدمة مع النظام وترسل أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family. يفحص Cloudflare الحجب فقط. عند انقطاع الاتصال بـCleanBrowsing، قد يجيب AdGuard بعد التحقق من الحجب والبحث الآمن، دون تلقّي معرّف الطلب الأصلي أو خيارات EDNS. العودة تلقائية وقد تختلف قوائم الحجب."), "muted"))
        self.page.add(label(tr("تعمل القواعد مع Chrome وChromium وBrave وEdge. قد لا تقرأها النسخ المعزولة. أعد فتح المتصفّح بعد التفعيل."), "muted"))
        if compatible and (not active or not words or new_words or new_sites):
            action = tr("تحديث القواعد") if dns and (new_words or new_sites) else tr("تفعيل الحماية معًا")
            self.foot.add(button(action, lambda: self.activate("enable"), True))
        if not words or new_words and not dns:
            action = tr("تحديث فلتر الكلمات") if new_words else tr("قواعد المتصفّحات فقط")
            self.foot.add(button(action, lambda: self.activate("browsers"), not compatible))
        if dns:
            self.foot.add(button(tr("اختبار المواقع"), lambda: self.work(tr("اختبار حجب المواقع"),
                local_status, lambda fresh: self.pc_page(fresh, fresh[3]), self.pc), words and active))
        if words:
            self.foot.add(button(tr("فحص الكلمات"), self.browser_test))
        self.show_page(tr("اختبار المواقع لا يشمل كلمات البحث."))

    def browser_test(self):
        text = (tr("نفتح عبارة اختبار آمنة. ظهور رسالة حظر من المشرف يعني النجاح. إذا ظهرت نتائج، أعد فتح المتصفّح وجرّب مجددًا."))
        def open_test():
            try:
                Gtk.show_uri_on_window(self, TEST, Gdk.CURRENT_TIME)
            except GLib.Error:
                self.reset(tr("تعذّر فتح المتصفّح. تحقّق من توفره ثم أعد المحاولة."))
                self.page.add(label(TEST, "note"))
                self.foot.add(button(tr("العودة"), self.pc))
                self.show_page(tr("أعد فتح المتصفّحات لتطبيق القواعد الجديدة، ثم اختبر متصفّحك."))
        self.confirm(tr("فحص الكلمات"), text, tr("فتح الاختبار"), open_test)

    def activate(self, mode):
        full = mode == "enable"
        text = (tr("البحث الآمن") + "  ·  " + tr("تقييد يوتيوب") + "  ·  " + tr("فلتر كلمات البحث"))
        if full:
            text += ("\n\n" + tr("تبدأ الخدمة مع النظام وترسل أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family. يفحص Cloudflare الحجب فقط. عند انقطاع الاتصال بـCleanBrowsing، قد يجيب AdGuard بعد التحقق من الحجب والبحث الآمن، دون تلقّي معرّف الطلب الأصلي أو خيارات EDNS. العودة تلقائية وقد تختلف قوائم الحجب.") + " " + tr("ستستخدم المتصفّحات DNS النظام. قد ينقطع التصفّح إذا توقفت الخدمة."))
        text += "\n\n" + tr("سيثبّت سِتر الحماية المحدّدة لجميع مستخدمي هذا الحاسوب مع الحفاظ على سياسات المسؤول الأخرى.") + " " + tr("يلزم إذن المسؤول. لا يمكن إلغاء الحماية من المساعد.")
        self.confirm(tr("تأكيد التثبيت"), text, tr("أوافق وأتابع"), lambda: self.work(
            tr("نراجع حالة الحماية"), lambda: apply(mode), lambda s: self.pc_page(s, s[3] if full else None), self.pc))

    def usb(self):
        self.reset(tr("جهّز هاتف أندرويد"), tr("تصحيح USB"))
        self.page.add(panel(
            label(tr("١") + "  ·  " + tr("اضغط «رقم الإصدار» ٧ مرات") + "  ·  " + tr("مكانه في «حول الهاتف»") + "  " + tr("في سامسونج افتح «معلومات البرنامج».")),
            label(tr("٢") + "  ·  " + tr("فعّل تصحيح USB") + "  ·  " + tr("مكانه في «خيارات المطوّر»")),
            label(tr("٣") + "  ·  " + tr("وصّل كابل البيانات") + "  ·  " + tr("افتح قفل الهاتف واضغط «سماح»."))))
        self.page.add(label(tr("نفحص النظام والإدارة وعدد الحسابات والمستخدمين دون عرض أسماء الحسابات."), "note"))
        self.foot.add(button(tr("فحص الهاتف"), self.scan, True))
        self.show_page(tr("أوقف تصحيح USB من خيارات المطوّر، ثم افصل الكابل."))

    def scan(self):
        self.work(tr("نبحث عن الأجهزة المتصلة"), phone.devices, self.device_list, self.scan)

    def device_list(self, items):
        self.reset(tr("اختر الهاتف") if items else tr("بانتظار توصيل الهاتف"), tr("فحص الاتصال"))
        if not items:
            self.page.add(label(tr("إن لم يظهر الهاتف، راجع الكابل والإذن أو اختر الاتصال اللاسلكي."), "warning"))
        for device in items:
            if device.ready:
                self.page.add(button(device.label, lambda t=device: self.inspect(t)))
            else:
                reason = {"unauthorized": tr("على الهاتف  ←  السماح بتصحيح USB  ←  سماح. ننتظر موافقتك."),
                          "no permissions": tr("راجع أذونات USB وقواعد أندرويد في لينكس."),
                          "ambiguous": tr("التبس تحديد الجهاز. افصل الأجهزة الأخرى وأعد الفحص.")}.get(device.state, tr("افتح قفل الهاتف وأعد توصيل الكابل."))
                self.page.add(label(device.label + "   •   " + reason, "warning"))
        self.foot.add(button(tr("إعادة الفحص"), self.scan, True))
        self.foot.add(button(tr("مساعدة الاتصال"), self.usb))
        self.show_page(tr("اكتب الرمز على الهاتف فقط."))

    def inspect(self, target):
        self.work(tr("فحص الهاتف"), lambda: phone.inspect(target), self.report, self.connections)

    def report(self, info):
        self.reset(info.model, tr("فحص الهاتف"))
        self.page.add(panel(row("Android", info.android), row(tr("تطبيق سِتر"), info.version),
                            row(tr("مالك الجهاز"), info.owner)))
        self.page.add(label(info.message, "note"))
        if info.can_install:
            action = tr("تحديث سِتر") if info.version != tr("غير مثبّت") else tr("تثبيت سِتر")
            self.foot.add(button(action, lambda: self.confirm(
                action, tr("سنعيد فحص الهاتف ونثبّت التطبيق الموقّع. منح الإدارة يتطلب موافقة مستقلة."),
                action, lambda: self.work(action, lambda: phone.install(info.target),
                                          self.report, self.connections)), True))
        if info.can_assign:
            self.foot.add(button(tr("راجع طلب الإدارة"), lambda: self.confirm(
                tr("تعيين سِتر مالكًا للجهاز"),
                tr("ستمنح سِتر إدارة الجهاز بالكامل. بعد تأكيدك على الهاتف يضبط الفلتر العائلي ويقفل إعداداته ويمنع حذف سِتر حتى ترفع القيود برمزك.") + "\n\n" + tr("احفظ رمز الحماية") + "\n" + tr("اكتب الرمز على الهاتف فقط."),
                tr("أوافق على إدارة سِتر للجهاز بالكامل"), lambda: self.work(tr("نراجع سجلّ الإدارة في أندرويد…"),
                    lambda: phone.assign(info.target, confirmed=True), self.report, self.connections)), True))
        if info.can_open:
            self.foot.add(button(tr("فتح سِتر"), lambda: self.work(tr("فتح سِتر"),
                lambda: phone.open_app(info.target), self.report, self.connections), not info.can_assign))
        self.foot.add(button(tr("إعادة الفحص"), lambda: self.inspect(info.target)))
        self.phone_finish(info)
        self.show_page(tr("من «التصحيح اللاسلكي» اختر هذا الحاسوب ثم «نسيان»، وأوقف التصحيح.")
                       if info.target.wireless else tr("أوقف تصحيح USB من خيارات المطوّر، ثم افصل الكابل."))


def main(args):
    if args not in ([], ["--self-test"]) or os.geteuid() == 0:
        print("Run Sitr as a regular user.", file=sys.stderr)
        return 2
    if not args:
        i18n.restore()
    direction()
    css = Gtk.CssProvider()
    css.load_from_path(str(LIB / "style.css"))
    Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), css,
                                             Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    window = Window()
    if args:
        check_views(window)
        window.destroy()
    else:
        Gtk.main()
    return 0


def check_views(window):
    """Offline smoke test for the installed GTK client on a disposable display."""
    from . import wireless
    invitation = wireless.Invitation()
    try:
        assert window._qr_image(invitation).get_pixbuf().get_width() > 100
    finally:
        invitation.close()
    peer = wireless.Peer("192.168.1.3:30001", "adb-sample", pairing="192.168.1.3:30002")
    for code in i18n.LANGUAGES:
        assert i18n.select(code)
        direction()
        window.home()
        assert window.get_direction() == (Gtk.TextDirection.RTL if i18n.rtl() else Gtk.TextDirection.LTR)
        window.connections()
        window._ask_code(peer)
        window.usb()
        window.pc_page((False, False, True, False))
        assert window.page.get_children() and window.foot.get_children()
    assert i18n.select("ar")
    direction()
    target = phone.Target("test1234", "9", "Android", "device")
    sample = phone.Report(target, "Android", "14", "0.9.3", tr("سِتر"),
                          False, False, True, tr("أكمل الإعداد على الهاتف"))
    for show in (window.home, window.connections, lambda: window._ask_code(peer),
                 window.usb, lambda: window.device_list([]),
                 lambda: window.device_list([target]), lambda: window.report(sample),
                 lambda: window.pc_page((False, False, True, False)),
                 lambda: window.pc_page((True, True, True, True), True)):
        show()
        while Gtk.events_pending():
            Gtk.main_iteration_do(False)
        assert window.page.get_children() and window.foot.get_children()
        if show == window.home and os.getenv("SITR_TEST_CAPTURE"):
            Gdk.Display.get_default().sync()
            width, height = window.get_size()
            pix = Gdk.pixbuf_get_from_window(window.get_window(), 0, 0, width, height)
            success, data = pix.save_to_bufferv("png", [], [])
            if not success:
                raise RuntimeError("GTK capture failed")
            with open(os.environ["SITR_TEST_CAPTURE"], "xb") as dest:
                dest.write(data)
    print("Sitr GTK: 9 screens, QR generation, 11 languages passed")
