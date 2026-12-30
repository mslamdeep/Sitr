"""Local Android 11+ TLS pairing. Do not probe IPs or use legacy TCP debugging."""

from dataclasses import dataclass, field
from concurrent.futures import ThreadPoolExecutor
from ipaddress import IPv4Address, IPv4Network
import re
import secrets
import string
import subprocess
import time

from . import phone
from .i18n import tr


_GUID = r"adb-[A-Za-z0-9_.-]{1,112}"
_STUDIO = r"studio-[A-Za-z0-9]{10}"
_SERVICE = "._adb-tls-connect._tcp"
_PRIVATE = tuple(map(IPv4Network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
_SYMBOLS = (string.ascii_letters + string.digits).encode("ascii")


def _changed():
    return RuntimeError(tr("تغيّرت معلومات الإقران. اختر هاتفك من جديد أو امسح رمزًا جديدًا."))


def _private(endpoint):
    host, _, port = endpoint.partition(":")
    if not re.fullmatch(r"[1-9][0-9]{3,4}", port) or not 1024 <= int(port) <= 65535 or port == "5555":
        return False
    try:
        addr = IPv4Address(host)
    except ValueError:
        return False
    return any(addr in net for net in _PRIVATE)


def _wipe(buffer):
    buffer[:] = b"\0" * len(buffer)


class Invitation:
    """A single, short-lived QR offer. Never serialize an invitation or its bitmap."""

    def __init__(self):
        self.name = "studio-" + "".join(chr(secrets.choice(_SYMBOLS)) for _ in range(10))
        self.expires = time.monotonic() + 180
        self._password = bytearray(secrets.choice(_SYMBOLS) for _ in range(16))

    @property
    def live(self):
        return bool(self._password) and time.monotonic() < self.expires

    def close(self):
        _wipe(self._password)
        self._password.clear()

    def take(self):
        if not self.live:
            self.close()
            raise RuntimeError(tr("انتهت صلاحية رمز الإقران. اعرض رمزًا جديدًا عندما يكون هاتفك جاهزًا."))
        value = self._password
        self._password = bytearray()
        return value

    def matrix(self):
        if not self.live:
            raise _changed()
        try:
            import qrcode
            qr = qrcode.QRCode(version=4, error_correction=qrcode.constants.ERROR_CORRECT_M, border=5)
            qr.add_data(b"WIFI:T:ADB;S:" + self.name.encode("ascii") + b";P:" +
                        self._password + b";;", optimize=0)
            qr.make(fit=False)
            return qr.get_matrix()
        except (ImportError, ValueError, AttributeError):
            self.close()
            raise RuntimeError(tr("لم نتمكّن من عرض الرمز. جرّب الإقران بالأرقام.")) from None


@dataclass(frozen=True)
class Peer:
    endpoint: str
    service: str = field(repr=False)
    offer: str = field(default="", repr=False)
    pairing: str = ""
    connected: phone.Target | None = None


def _avahi(kind):
    """Resolve one Android service type, without scanning hosts or guessing ports."""
    service = "_adb-tls-" + kind + "._tcp"
    try:
        output = subprocess.run(["/usr/bin/avahi-browse", "-rptk", "-d", "local", service],
                                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, cwd="/", env={"LC_ALL": "C"},
                                timeout=4, text=True, encoding="utf-8", errors="replace")
    except (OSError, subprocess.TimeoutExpired):
        return set()
    if output.returncode or len(output.stdout) > 65536:
        return set()
    found = {}
    for line in output.stdout.splitlines():
        cols = line.split(";", 9)
        if len(cols) < 6 or cols[2] != "IPv4" or cols[4:6] != [service, "local"]:
            continue
        name = cols[3]
        key = (cols[1], name)
        if cols[0] == "-":
            found.pop(key, None)
        elif cols[0] == "=" and len(cols) >= 9:
            address = cols[7] + ":" + cols[8]
            if _private(address) and (re.fullmatch(_GUID, name) or re.fullmatch(_STUDIO, name)):
                found.setdefault(key, set()).add((name, kind, address))
    return set().union(*found.values())


def _records():
    text = phone._adb("mdns", "services", timeout=6)
    if re.search(r"(?:unknown command|not supported|not available|error:)", text, re.I):
        raise RuntimeError(tr("يلزم إصدار حديث من adb يدعم الإقران واكتشاف الأجهزة."))
    records = set()
    for line in text.splitlines():
        row = re.fullmatch(r"(\S+)\s+_adb-tls-(connect|pairing)\._tcp\.?\s+(\S+)", line.strip())
        if row:
            records.add(row.groups())
    # Some distro builds advertise the mdns command but return an empty inventory.
    # A nonempty adb response remains authoritative, including conflicting records.
    if not records:
        with ThreadPoolExecutor(max_workers=2) as pool:
            records = set().union(*pool.map(_avahi, ("connect", "pairing")))
    return records


def _listed():
    lines = phone._adb("devices", "-l", timeout=6).splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise _changed()
    return [line.split() for line in lines[1:] if line.strip()]


def _connection(rows, endpoint, service):
    aliases = {endpoint, service + _SERVICE, service + _SERVICE + "."}
    matches = [row for row in rows if row[0] in aliases]
    if not matches:
        return None
    if len(matches) != 1 or matches[0][1:2] != ["device"]:
        raise _changed()
    row = matches[0]
    ids = [tag[13:] for tag in row if tag.startswith("transport_id:")]
    if (len(ids) != 1 or not re.fullmatch(r"[1-9][0-9]{0,18}", ids[0])
            or sum(line.count("transport_id:" + ids[0]) for line in rows) != 1):
        raise _changed()
    model = next((tag[6:] for tag in row if re.fullmatch(r"model:[A-Za-z0-9_.-]{1,64}", tag)), "Android")
    return phone.Target(row[0], ids[0], model.replace("_", " "), "device", endpoint=endpoint, service=service)


def _matching_offer(service, offer):
    # Some Android versions advertise a different six-character suffix on each service.
    stem = re.fullmatch(r"(adb-[A-Za-z0-9_.-]+-)[A-Za-z0-9]{6}", service)
    return service == offer or bool(stem and re.fullmatch(re.escape(stem[1]) + r"[A-Za-z0-9]{6}", offer))


def nearby(qr_name=None):
    if qr_name is not None and not re.fullmatch(_STUDIO, qr_name):
        raise _changed()
    rows = _listed()
    records = _records()
    if qr_name and sum(name == qr_name and kind == "pairing" for name, kind, _ in records) > 1:
        raise RuntimeError(tr("ظهر أكثر من عنوان لرمز الإقران. اعرض رمزًا جديدًا وامسحه بهاتف واحد."))
    peers = []
    for name, kind, endpoint in sorted(records):
        if kind != "connect" or not _private(endpoint) or not re.fullmatch(_GUID, name):
            continue
        host = endpoint.split(":")[0]
        same_host = [r for r in records if r[2].split(":")[0] == host]
        if (sum(r[1] == "connect" for r in same_host) != 1
                or sum(r[:2] == (name, kind) for r in records) != 1):
            continue
        try:
            connected = _connection(rows, endpoint, name)
        except RuntimeError:
            continue
        if connected:
            peers.append(Peer(endpoint, name, connected=connected))
            continue
        offers = [r for r in same_host if r[1] == "pairing"]
        if len(offers) != 1:
            continue
        offer, _, pairing = offers[0]
        if (not _private(pairing) or endpoint == pairing
                or sum(r[:2] == (offer, "pairing") for r in records) != 1
                or not (offer == qr_name if qr_name else _matching_offer(name, offer))):
            continue
        peers.append(Peer(endpoint, name, offer, pairing))
    return peers


def current(target):
    return target.wireless and any(p.connected == target for p in nearby())


def _still_advertised(peer):
    # Do not submit a secret or connect to a new address after a service change.
    host = peer.endpoint.split(":")[0]
    matches = {(name, addr) for name, kind, addr in _records()
               if kind == "connect" and (name == peer.service or addr.split(":")[0] == host)}
    if matches != {(peer.service, peer.endpoint)}:
        raise _changed()


def pair(peer: Peer, code: str | Invitation) -> phone.Target:
    invitation = isinstance(code, Invitation)
    name = code.name if invitation else None
    password = bytearray()
    try:
        if peer.connected or peer not in nearby(name):
            raise _changed()
        if invitation:
            password = code.take()
        else:
            if not isinstance(code, str) or not re.fullmatch(r"[0-9٠-٩۰-۹]{6}", code):
                raise RuntimeError(tr("أدخل أرقام الإقران الستة كما تظهر على الهاتف."))
            password = bytearray(48 + int(digit) for digit in code)
        password.append(10)
        answer = phone._adb("pair", peer.pairing, secret=password, timeout=28)
    finally:
        _wipe(password)
        if invitation:
            code.close()
    if not re.fullmatch(r"(?:Enter pairing code:\s*)?Successfully paired to " + re.escape(peer.pairing)
                        + r" \[guid=" + re.escape(peer.service) + r"\]", answer):
        raise RuntimeError(tr("لم يتأكّد الإقران. امسح رمز QR جديدًا على الهاتف.") if invitation else
                           tr("لم يتأكّد الإقران. افتح نافذة الإقران على الهاتف واستخدم الرمز الجديد."))
    # Allow adb's own TLS auto-connect to finish before falling back to one exact endpoint.
    for attempt in range(9):
        if attempt:
            time.sleep(0.35)
        if attempt == 4:
            _still_advertised(peer)
        target = _connection(_listed(), peer.endpoint, peer.service)
        if target:
            if not current(target) or phone._adb("-t", target.transport_id, "get-serialno") != target.serial:
                raise _changed()
            return target
        if attempt == 4:
            if phone._adb("connect", peer.endpoint, timeout=13) != "connected to " + peer.endpoint:
                raise _changed()
    raise _changed()
