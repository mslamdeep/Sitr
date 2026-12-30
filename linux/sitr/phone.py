"""USB and wireless Android assistant. An inspection is never authority to change a device."""

from dataclasses import dataclass, field, replace
import hashlib
import json
from pathlib import Path
import re
import subprocess
import threading
import time

from .i18n import tr

_ROOT = Path(__file__).resolve().parent.parent
_PACKAGE = "app.sitr.local"
_ADMIN = _PACKAGE + "/.AdminReceiver"
_COUNTS = ("set -o pipefail && dumpsys account | "
           "grep -E '^[[:space:]]*Accounts:[[:space:]]*[0-9]+[[:space:]]*$'")
_UNKNOWN = "تعذّر التحقّق"
_NONE = "لا يوجد"
_SITR = "سِتر"
_OTHER = "إدارة أخرى"
_HASH = re.compile(r"[a-fA-F0-9]{64}")
# Same exception as the Windows assistant. This beta was not a standard release.
_BETA = "FF55B69F9D7CCF471C9E707268FE92D69831039B8A99860AF047F62E2145AB4C"
_ERROR = re.compile(
    r"^\s*(?:error\b|failure\b|unknown command|permission deni|access denied|"
    r"(?:\S*\.)?\w*exception\b|can't find service|service not found|adb[:.]|"
    r"dump timeout|dump of service .*timed out|timeout\b|device offline|"
    r"/system/bin/sh:|\*\*\* SERVICE .*DUMP TIMEOUT)", re.I | re.M
)
_OLD_DPM = re.compile(
    r"(?:usage: dpm .*?\n)?(?:Error:\s*)?(?:Unknown (?:command|option)|Unsupported command|"
    r"""Unrecognized command):?\s+['"]?list-owners['"]?\.?""", re.I | re.S
)


@dataclass(frozen=True)
class _Review:
    session: tuple[str, str]
    system: tuple[str, str, str]
    bundle: tuple[int, str, str]
    owner: str
    supports_admin: bool
    users: int
    accounts: int
    package: str
    installed_digest: str


@dataclass(frozen=True)
class Target:
    serial: str = field(repr=False)
    transport_id: str
    model: str
    state: str
    _review: _Review | None = field(default=None, compare=False, repr=False)
    endpoint: str = field(default="", repr=False)
    service: str = field(default="", repr=False)

    @property
    def wireless(self) -> bool:
        return bool(self.endpoint)

    @property
    def label(self) -> str:
        if self.wireless:
            return f"{self.model}  ·  Wi-Fi"
        return f"{self.model or 'Android'}  ·  …{self.serial[-4:]}"

    @property
    def ready(self) -> bool:
        return self.state == "device" and bool(self.transport_id)


@dataclass(frozen=True)
class Report:
    target: Target
    model: str
    android: str
    version: str
    owner: str
    can_install: bool
    can_assign: bool
    can_open: bool
    message: str
    filter_update: bool = False
    word_update: bool = False
    filter_revision: str = ""

    @property
    def can_follow(self) -> bool:
        return bool(self.can_open and self.target._review and self.target._review.owner == _SITR)


def _adb(*args: str, timeout=15, optional=False, secret=None) -> str:
    # No host shell, inherited server address, remote keys, vendor flags or ANDROID_SERIAL.
    try:
        result = subprocess.run(
            ["/usr/bin/adb", *args], capture_output=True, timeout=timeout, cwd="/",
            **({"stdin": subprocess.DEVNULL, "text": True, "encoding": "utf-8", "errors": "replace"}
               if secret is None else {"input": secret}),
            env={"HOME": str(Path.home()), "PATH": "/usr/bin:/bin", "LC_ALL": "C.UTF-8"},
        )
    except FileNotFoundError:
        raise RuntimeError(tr("أداة adb غير متاحة. ثبّت حزمة adb من مستودع نظامك.")) from None
    except subprocess.TimeoutExpired:
        raise RuntimeError(tr("تأخّر ردّ الهاتف. راجع طلب الإذن ثم أعد الفحص.")) from None
    except OSError:
        raise RuntimeError(tr("تعذّر تشغيل adb. تحقّق من تثبيتها وأذونات USB.")) from None
    if secret is not None:
        if result.returncode:
            raise RuntimeError(tr("لم نتأكّد من اتصال الهاتف. أعد الإقران."))
        return result.stdout.decode("utf-8", errors="replace").strip()
    if result.returncode:
        if args[0] in ("mdns", "pair", "connect"):
            raise RuntimeError(tr("يلزم إصدار حديث من adb يدعم الإقران واكتشاف الأجهزة."))
        error = (result.stdout + "\n" + result.stderr).strip()
        if optional:
            # A failed command's partial stdout must never enable an action.
            return error if args[-1] == "dpm list-owners" and _OLD_DPM.fullmatch(error) else ""
        if "install" in args:
            if "VERSION_DOWNGRADE" in error:
                raise RuntimeError(tr("إصدار الهاتف أحدث. حدّث المساعد على الكمبيوتر واحتفظ بالتطبيق على الهاتف."))
            if "UPDATE_INCOMPATIBLE" in error or "INCONSISTENT_CERTIFICATES" in error:
                raise RuntimeError(tr("التوقيع أو الإصدار مختلف. احتفظ بالتطبيق واستخدم مساعدًا متوافقًا."))
            raise RuntimeError(tr("رفض الهاتف التثبيت. راجع طلب الإذن دون تعطيل وسائل الأمان."))
        if args[-1].startswith("dpm set-device-owner"):
            raise RuntimeError(tr("لم يؤكّد أندرويد ملكية سِتر. أعد الفحص قبل المحاولة مجددًا."))
        raise RuntimeError(tr("لم يكتمل اتصال الهاتف. افصله ثم وصّله وأعد الفحص."))
    return result.stdout.strip()


def devices() -> list[Target]:
    lines = _adb("devices", "-l").splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise RuntimeError(tr("لم يكتمل اتصال الهاتف. افصله ثم وصّله وأعد الفحص."))
    found = []
    for line in lines[1:]:
        match = re.fullmatch(
            r"([a-zA-Z0-9_.-]{1,128}|\?+) +(device|unauthorized|offline|no permissions|"
            r"authorizing|connecting|bootloader|recovery|sideload)\b(.*)", line.strip().replace("\t", " ")
        )
        if not match:
            continue
        serial, state, meta = match.groups()
        if serial.startswith("emulator-") or "_adb-tls-" in serial:
            continue
        if state == "authorizing":
            state = "unauthorized"
        elif state in {"connecting", "bootloader", "recovery", "sideload"}:
            state = "offline"
        model = re.search(r"\bmodel:([A-Za-z0-9_.-]{1,64})", meta)
        ids = re.findall(r"(?:^|\s)transport_id:([1-9][0-9]{0,18})(?=\s|$)", meta)
        if state == "device":
            if serial.startswith("?") or len(ids) != 1:
                state = "ambiguous"
            elif not re.search(r"\susb:\S+", meta):
                # libusb can omit the physical path. Never assume a bare serial is USB.
                if _adb("-d", "get-serialno", optional=True) != serial:
                    continue
        found.append(Target(serial, ids[0] if len(ids) == 1 else "",
                            model[1].replace("_", " ") if model else "Android", state))
    return [
        replace(t, state="ambiguous") if t.ready and any(
            other is not t and (other.transport_id == t.transport_id or other.serial == t.serial
                                or other.label == t.label) for other in found
        ) else t for t in found
    ]


def _shell(target: Target, command: str, **opts) -> str:
    return _adb("-t", target.transport_id, "shell", command, **opts)


def _identity(t: Target) -> tuple[str, str]:
    if t.wireless:
        from .wireless import current
        selected = current(t)
    else:
        selected = t in devices()
    if not t.ready or not selected or _adb("-t", t.transport_id, "get-serialno") != t.serial:
        raise RuntimeError(tr("تغيّرت حالة الجهاز. راجعه وأعد الفحص."))
    if _shell(t, "getprop sys.boot_completed") != "1":
        raise RuntimeError(tr("انتظر اكتمال تشغيل الهاتف ثم افتح القفل."))
    boot = _shell(t, "cat /proc/sys/kernel/random/boot_id", optional=True)
    if not re.fullmatch(r"[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}", boot):
        boot = _shell(t, "settings get global boot_count")
        if not re.fullmatch(r"[0-9]{1,10}", boot):
            raise RuntimeError(tr("تغيّرت جلسة الهاتف. تأكّد من الجهاز وأعد الفحص."))
    return boot, _shell(t, "am get-current-user")


def _catalog() -> dict[int, tuple[str, str]]:
    releases = {}
    last = 0
    seen = set()
    try:
        for row in (_ROOT / "releases.csv").read_text(encoding="ascii").splitlines():
            item = re.fullmatch(r"([1-9][0-9]{0,8}),([0-9]+\.[0-9]+\.[0-9]+),([A-F0-9]{64})", row)
            if not item or int(item[1]) <= last or item[3] in seen:
                raise ValueError
            last = int(item[1])
            releases[last] = item[2], item[3]
            seen.add(item[3])
        if not releases:
            raise ValueError
    except (OSError, ValueError):
        raise RuntimeError(tr("سجل إصدارات سِتر مفقود أو تالف. أعد تثبيت المساعد الرسمي.")) from None
    return releases


def _filter_revision(releases: dict) -> tuple[int, str]:
    try:
        metadata = json.loads((_ROOT / "filter.json").read_text("utf-8"))
        code, revision = metadata["phone_code"], metadata["revision"]
        if (type(code) is int and code in releases and releases[code][0] == metadata["phone_version"]
                and isinstance(revision, str) and re.fullmatch(r"[0-9.]{1,32}", revision)):
            return code, revision
    except (OSError, ValueError, TypeError, KeyError):
        pass
    raise RuntimeError(tr("سجل إصدارات سِتر مفقود أو تالف. أعد تثبيت المساعد الرسمي."))


def _package(t: Target, releases: dict) -> tuple[str, str, str]:
    listing = _shell(t, f"pm list packages --user 0 --show-versioncode {_PACKAGE}")
    unknown = (tr("نسخة غير مطابقة أو يتعذّر فحصها"), "unknown", "")
    codes = []
    for row in listing.splitlines():
        entry = re.fullmatch(r"package:([A-Za-z0-9_.]+)\s+versionCode:([0-9]{1,18})", row.strip())
        if not entry:
            return unknown
        if entry[1] == _PACKAGE:
            codes.append(int(entry[2]))
    if not codes:
        return tr("غير مثبّت"), "missing", ""
    if len(codes) != 1:
        return unknown
    code = codes[0]
    newest = max(releases)
    if code > newest:
        return tr("الهاتف أحدث من المساعد"), "newer", ""
    expected = releases.get(code)
    if code == 24 and newest > 24 and not expected:
        expected = ("0.8.1", _BETA)
    if not expected:
        return unknown
    path = re.fullmatch(
        r"package:(/data/app/(?:[a-zA-Z0-9=~_-]+/)?app\.sitr\.local-[a-zA-Z0-9=_-]+/base\.apk)",
        _shell(t, f"pm path --user 0 {_PACKAGE}")
    )
    if not path:  # Reject split APKs and non-standard or shell-significant paths.
        return unknown
    result = _shell(t, "sha256sum " + path[1]).split()
    if (len(result) != 2 or result[1] != path[1] or not _HASH.fullmatch(result[0])
            or result[0].upper() != expected[1]):
        return unknown
    return expected[0], "current" if code == newest else "older", expected[1]



_COMPONENT = r"([A-Za-z_][A-Za-z0-9_.]*)/(\.?[A-Za-z_$][A-Za-z0-9_.$]*)"


def _full_admin(package: str, receiver: str) -> str:
    return package + "/" + (package if receiver.startswith(".") else "") + receiver


def _owner_dump(dump: str) -> str | None:
    """Return a normalized component, '' for proven absence, None for inconclusive."""
    rows = [row.strip() for row in dump.splitlines() if row.strip()]
    header = "Current Device Policy Manager state:"
    if (not rows or rows[0] != header or rows.count(header) != 1
            or "mHasFeature=false" in rows or _ERROR.search(dump)):
        return None
    admin = ""
    in_device = profile = enabled = password = False
    cached = None
    for line in rows[1:]:
        if re.fullmatch(r"Device Owner Type: (?:-1|[0-9]+)", line):
            if cached is not None:
                return None
            cached = line != "Device Owner Type: -1"
        elif line == "Device Owner:":
            if in_device or admin or enabled:
                return None
            in_device = True
        elif re.fullmatch(r"Profile Owner \(User [0-9]+\):", line):
            if in_device or enabled:
                return None
            profile = True
        elif re.match(r"m?(?:Device|Profile)\s*Owner\b", line, re.I):
            return None
        elif in_device:
            if line.startswith("admin="):
                entry = re.fullmatch(r"admin=ComponentInfo\{" + _COMPONENT + r"\}", line)
                if not entry or admin:
                    return None
                admin = _full_admin(*entry.groups())
            elif line.startswith("package="):
                if not admin or line != "package=" + admin.split("/")[0]:
                    return None
            elif line.startswith("User ID:"):
                if not admin or not re.fullmatch(r"User ID:\s*0", line):
                    return None
                in_device = False
            elif line.endswith(":"):
                return None
        elif re.fullmatch(r"Enabled Device Admins \(User 0(?:, provisioningState: [0-9]+)?\):", line):
            enabled = True
        elif enabled and re.fullmatch(r"mPasswordOwner=-?[0-9]+", line):
            password = True
    if in_device or (cached is not None and cached != bool(admin)):
        return None
    if profile:
        return "profile"
    if not admin and not password:
        if not ("mHasFeature=true" in rows and "Constants:" in rows
                and any(row.startswith("Encryption Status: ") for row in rows[rows.index("Constants:") + 1:])):
            return None
    return admin


def _owner(t: Target) -> str:
    listed = _shell(t, "dpm list-owners", optional=True)
    admin = _owner_dump(_shell(t, "dumpsys device_policy"))
    if admin is None:
        return _UNKNOWN
    # Android 10 may print the usage and 'unknown command' instead of an owner list.
    if not _OLD_DPM.fullmatch(listed):
        # Android can localize the owner/user numbers, but not component names.
        if listed == "no owners":
            if admin:
                return _UNKNOWN
        else:
            match = re.fullmatch(
                r"[1١۱] owner:\s*User\s+[0٠۰]:\s*admin=" + _COMPONENT +
                r",\s*DeviceOwner(?:,\s*Affiliated)?", listed
            )
            if not match or _full_admin(*match.groups()) != admin:
                return _OTHER if admin == "profile" else _UNKNOWN
    if not admin:
        return _NONE
    return _SITR if admin == _PACKAGE + "/" + _PACKAGE + ".AdminReceiver" else _OTHER


def _user_count(text: str) -> int:
    lines = text.splitlines()
    if not lines or lines[0].strip() != "Users:":
        return -1
    ids = set()
    for line in lines[1:]:
        user = re.fullmatch(r"UserInfo\{([0-9]{1,9}):[^{}\r\n]*:[A-Fa-f0-9]{1,8}\}(?:\s+running)?", line.strip())
        if not user or int(user[1]) in ids:
            return -1
        ids.add(int(user[1]))
    return len(ids) if 0 in ids else -1


def _name(text: str) -> str:
    name = "".join(c for c in text if c.isalnum() or c in " -_.+")[:64].strip()
    return name or tr("تعذّر التحقّق")


def inspect(target: Target) -> Report:
    session = _identity(target)
    model = _name(_shell(target, "getprop ro.product.model"))
    android = _name(_shell(target, "getprop ro.build.version.release"))
    sdk = _shell(target, "getprop ro.build.version.sdk")
    if not re.fullmatch(r"[0-9]{1,3}", sdk) or int(sdk) < 29 or session[1] != "0":
        reason = (tr("انتقل إلى المستخدم الرئيسي ثم أعد الفحص.") if session[1] != "0"
                  else tr("يحتاج سِتر إلى أندرويد 10 أو أحدث."))
        return Report(replace(target, _review=None), model, android, tr("لم تُفحص"), tr("تعذّر التحقّق"),
                      False, False, False, reason)

    releases = _catalog()
    newest = max(releases)
    first_filter, revision = _filter_revision(releases)
    bundled, digest = releases[newest]
    feature_list = _shell(target, "pm list features")
    supports = ("feature:android.software.device_admin" in feature_list.splitlines()
                and not _ERROR.search(feature_list))
    owner = _owner(target)
    users = accounts = -1
    if owner == _NONE:
        users = _user_count(_shell(target, "pm list users"))
        # Count headers only. Account entries and addresses never leave Android.
        if users == 1:
            count = re.fullmatch(r"Accounts:\s*([0-9]{1,9})", _shell(target, _COUNTS, optional=True))
            if count:
                accounts = int(count[1])
    version, package, installed = _package(target, releases)
    if _identity(target) != session:
        raise RuntimeError(tr("تغيّرت حالة الجهاز. راجعه وأعد الفحص."))
    review = _Review(session, (model, android, sdk), (newest, bundled, digest),
                     owner, supports, users, accounts, package, installed)
    target = replace(target, _review=review)

    trusted = package == "current"
    # Installing a package can also affect other users of the same phone.
    install = ((package in {"missing", "older"} and owner == _NONE and users == 1)
               or (package == "older" and owner == _SITR))
    assignable = trusted and owner == _NONE and supports and users == 1 and accounts == 0
    if package == "newer":
        message = tr("إصدار الهاتف أعلى من إصدار المساعد. حدّث المساعد على الكمبيوتر. لن نثبّت إصدارًا أقدم.")
    elif package == "unknown":
        message = tr("لم نتمكّن من التحقّق من ملف التطبيق. استخدم أحدث مساعد رسمي واحتفظ بالتطبيق على الهاتف.")
    elif owner == _UNKNOWN:
        message = tr("تعذّر التحقق من المدير الحالي. أعد الفحص.")
    elif owner == _OTHER:
        message = tr("راجع مسؤول الجهاز ولا تلغِ الإدارة الحالية.")
    elif owner == _SITR and package == "missing":
        message = tr("سِتر يدير الجهاز لكنه غير متاح لهذا المستخدم. راجع إعدادات الإدارة.")
    elif owner == _SITR:
        message = tr("يبقى سِتر مدير الجهاز. افحص الحماية بعد التحديث.") if install else tr("افحص التصفّح والحجب على الهاتف.")
    elif not supports:
        message = tr("دعم الإدارة غير مؤكّد. راجع الشركة المصنّعة أو مسؤول العمل.")
    elif users > 1:
        message = tr("يوجد مستخدم أو ملف إضافي. لا تحذف بياناته.")
    elif users != 1 or accounts < 0:
        message = tr("تعذّر التحقق من عدد الحسابات. أوقفنا التفعيل.")
    elif accounts:
        message = tr("قد تمنع الحسابات تعيين سِتر مديرًا. راجع المزامنة والاسترداد دون حذف حساب أو بيانات.")
    elif assignable:
        message = tr("راجع طلب إدارة الهاتف بالكامل. ستكمل إعداد الحماية برمزك على الهاتف.")
    else:
        message = tr("تعيين مالك الجهاز خطوة مستقلة تتطلب موافقتك بعد التثبيت.")
    if install:
        action = tr("تحديث سِتر") if package == "older" else tr("تثبيت سِتر")
        message = f"{action} {bundled}  ·  " + message
    older_rules = package == "older" and (installed == _BETA and first_filter > 24 or any(
        entry[1] == installed and code < first_filter for code, entry in releases.items()))
    owner_name = {_UNKNOWN: tr("تعذّر التحقّق"), _NONE: tr("لا يوجد"), _SITR: tr("سِتر"),
                  _OTHER: tr("إدارة أخرى أو ملف عمل")}[owner]
    return Report(target, model, android, version, owner_name, install, assignable, trusted,
                  message, filter_update=older_rules, filter_revision=revision)


def _before(target: Target) -> Report:
    if not target._review:
        raise RuntimeError(tr("تحقّق من هوية الهاتف والإجراء المطلوب قبل الموافقة."))
    report = inspect(target)
    if report.target._review != target._review:
        raise RuntimeError(tr("تغيّرت حالة الجهاز. راجعه وأعد الفحص."))
    return report


def _check_session(t: Target) -> None:
    if not t._review or _identity(t) != t._review.session:
        raise RuntimeError(tr("تغيّرت حالة الجهاز. راجعه وأعد الفحص."))


def _verified_after(t: Target, expected_owner: str, error: str) -> Report:
    updated = inspect(t)
    before, after = t._review, updated.target._review
    if (not before or not after or not updated.can_open or after.owner != expected_owner
            or before.session != after.session or before.system != after.system or before.bundle != after.bundle):
        raise RuntimeError(error)
    return updated


def install(target: Target) -> Report:
    report = _before(target)
    if not report.can_install:
        raise RuntimeError(report.message)
    apk = _ROOT / "android.apk"
    digest = hashlib.sha256()
    try:
        with apk.open("rb") as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b""):
                digest.update(chunk)
    except OSError:
        raise RuntimeError(tr("ملف سِتر المضمّن مفقود.")) from None
    if not target._review or digest.hexdigest().upper() != target._review.bundle[2]:
        raise RuntimeError(tr("تعذّر التحقق من سلامة ملف سِتر. توقّف التثبيت."))
    _check_session(target)
    result = _adb("-t", target.transport_id, "install", "-r", "--user", "0", str(apk), timeout=120)
    if not re.search(r"^Success\s*$", result, re.M) or _ERROR.search(result):
        raise RuntimeError(tr("لم يتأكّد التثبيت. راجع الهاتف وأعد الفحص. لم نطلب تغيير الإدارة."))
    return _verified_after(target, target._review.owner, tr("تغيّرت حالة الجهاز أو تعذّر التحقق من التطبيق. لم نطلب تغيير الإدارة."))


def assign(target: Target, *, confirmed: bool = False) -> Report:
    if confirmed is not True:
        raise RuntimeError(tr("يلزم تأكيد مستقل لمنح سِتر إدارة الهاتف بالكامل."))
    report = _before(target)
    if not report.can_assign:
        raise RuntimeError(report.message)
    _check_session(target)
    _shell(target, f"dpm set-device-owner --user 0 {_ADMIN}", timeout=45)
    # A successful process exit does not establish device ownership, let alone filtering.
    return _verified_after(target, _SITR, tr("لم يؤكّد أندرويد ملكية سِتر. أعد الفحص قبل المحاولة مجددًا."))


def open_app(target: Target) -> Report:
    report = _before(target)
    if not report.can_open:
        raise RuntimeError(report.message)
    _check_session(target)
    result = _shell(target, "am start --user 0 -W -a android.intent.action.MAIN "
                    "-c android.intent.category.LAUNCHER -n app.sitr.local/.MainActivity")
    if _ERROR.search(result) or not re.search(r"^Status: ok\s*$", result, re.M):
        raise RuntimeError(tr("لم يتأكّد فتح سِتر. افتحه على الهاتف بنفسك."))
    _check_session(target)
    message = tr("افحص التصفّح والحجب على الهاتف.") if report.can_follow else report.message
    final = tr("من «التصحيح اللاسلكي» اختر هذا الحاسوب ثم «نسيان»، وأوقف التصحيح.") if target.wireless else tr("أوقف تصحيح USB عند الانتهاء.")
    return replace(report, message=message + " " + final)


# Android grants shell a short-lived status-only channel. Never transmit the PIN.
_URI = "content://app.sitr.local.setup/v2"
_FOLLOW_LOCK = threading.Lock()
_CLOSE_USB = "settings put global adb_enabled 0 && settings get global adb_enabled"
_PROGRESS = re.compile(
    r"Row:[ \t]*0[ \t]+progress=v2_(ready|legacy|none|unknown)_"
    r"(locked|inherited|off|partial|legacy|oldvpn|repair|busy)_"
    r"(dns|down|vpn)_(pass|testing|fail|unknown|bypass)"
)
_WORDS = re.compile(r"Row:[ \t]*0[ \t]+words=(off|missing|update|current|partial|conflict|unknown)")


@dataclass(frozen=True)
class Status:
    pin: str
    policy: str
    route: str
    probe: str
    words: str
    usb: str = ""

    @property
    def protected(self):
        return (self.pin, self.policy, self.route, self.probe) == ("ready", "locked", "dns", "pass")

    @property
    def ready(self):
        # Intentionally disabled browser policies do not block safe disconnection.
        return self.protected and self.words in ("off", "current")


def _call(target, method):
    reply = _shell(target, f"content call --user 0 --uri {_URI} --method {method}", timeout=6)
    return bool(re.fullmatch(r"Result:\s*Bundle\[(?:\{\}|EMPTY_PARCEL|mParcelledData\.dataSize=0)\]", reply))


def _reading(target):
    row = _PROGRESS.fullmatch(_shell(target, f"content query --user 0 --uri {_URI}", timeout=6))
    if not row:
        raise RuntimeError(tr("ابدأ جلسة جديدة للفحص والموافقة مجددًا."))
    words = _WORDS.fullmatch(_shell(target, f"content query --user 0 --uri {_URI}/words",
                                    timeout=5, optional=True))
    return Status(*row.groups(), words[1] if words else "unknown")


def _only_usb(target):
    if target.wireless or target.serial.startswith("emulator-") or ":" in target.serial or "_adb-tls-" in target.serial:
        return False
    lines = [line for line in _adb("devices", "-l").splitlines() if line.strip()]
    return (len(lines) == 2 and lines[0] == "List of devices attached"
            and lines[1].split()[:2] == [target.serial, "device"]
            and "transport_id:" + target.transport_id in lines[1].split()
            and _adb("-d", "get-serialno") == target.serial)


def monitor(target, *, confirmed=False, auto_usb=False, cancel=None, progress=None) -> Status:
    """One approved reading or cancellable USB follow-up. Approval is never persisted."""
    if confirmed is not True or type(auto_usb) is not bool:
        raise RuntimeError(tr("ابدأ جلسة جديدة للفحص والموافقة مجددًا."))
    if auto_usb and target.wireless:
        raise RuntimeError(tr("التبس تحديد الجهاز. افصل الأجهزة الأخرى وأعد الفحص."))
    # An older, cancelled worker must finish its "end" call before another "follow".
    if not _FOLLOW_LOCK.acquire(blocking=False):
        raise RuntimeError(tr("ننتظر نتيجة مؤكّدة من سِتر."))
    try:
        return _monitor(target, auto_usb, cancel or threading.Event(), progress)
    finally:
        _FOLLOW_LOCK.release()


def _monitor(target, auto_usb, stop, progress):
    expires = time.monotonic() + 900

    def active():
        if stop.is_set() or time.monotonic() >= expires:
            raise RuntimeError(tr("انتهت المتابعة"))

    def guard():
        active()
        if auto_usb and not _only_usb(target):
            raise RuntimeError(tr("التبس تحديد الجهاز. افصل الأجهزة الأخرى وأعد الفحص."))
        _check_session(target)
        active()

    active()
    if not _before(target).can_follow:
        raise RuntimeError(tr("تعذّر تأكيد نسخة سِتر وملكية الجهاز. أعد فحص الهاتف."))
    guard()
    if not _call(target, "follow"):
        raise RuntimeError(tr("ننتظر نتيجة مؤكّدة من سِتر."))
    ended = False
    try:
        while True:
            guard()
            status = _reading(target)
            _check_session(target)
            if not auto_usb:
                return status
            if progress:
                progress(status)
                active()
            if status.ready:
                break
            stop.wait(5)

        # Re-hash the app and verify current owner, boot, word policies and live DNS.
        if not _before(target).can_follow or status != _reading(target):
            raise RuntimeError(tr("تغيّرت حالة الحماية. أعد الفحص والطلب."))
        enabled = _shell(target, "settings get global adb_enabled", timeout=5)
        if enabled not in ("0", "1"):
            raise RuntimeError(tr("تعذّر الفحص"))
        guard()
        ended = True
        if not _call(target, "end"):
            return replace(status, usb="manual")
        if enabled == "0":
            return replace(status, usb="confirmed")
        guard()
        try:
            reply = _shell(target, _CLOSE_USB, timeout=7)
        except RuntimeError:
            # The transport may drop immediately. Do not retry over another link.
            reply = ""
        return replace(status, usb="confirmed" if reply == "0" else "manual")
    finally:
        if not ended:
            try:
                _check_session(target)
                _call(target, "end")
            except RuntimeError:
                pass  # The phone expires an abandoned session after 30 seconds.
