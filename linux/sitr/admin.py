#!/usr/bin/python3 -IB
"""Fixed operations for pkexec and dpkg. No paths or settings come from the GUI."""
import json
import os
import stat
import subprocess
import sys
import time
import tempfile
from pathlib import Path

LIB = Path("/usr/lib/sitr")
DAEMON = str(LIB / "sitr-dns")
SERVICE = "sitr-dns.service"
SYSTEM = "systemd-resolved.service"
SYSTEMCTL = "/usr/bin/systemctl"
RESOLVECTL = "/usr/bin/resolvectl"
STUB = Path("/etc/resolv.conf")
DNS = Path("/etc/systemd/resolved.conf.d/85-sitr.conf")
DROPIN = LIB / "resolved.conf"
POLICY = LIB / "browser.json"
SYSTEM_DNS_POLICY = LIB / "use-system-dns.json"
FILTER = LIB / "filter.json"
RECEIPT = Path("/var/lib/sitr/applied.json")
BROWSERS = {
    "Chrome": "/etc/opt/chrome/policies/managed",
    "Chromium": "/etc/chromium/policies/managed",
    "Brave": "/etc/brave/policies/managed",
    "Edge": "/etc/opt/edge/policies/managed",
}
ENDPOINT = "127.0.0.1:5354"
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C",
       "SYSTEMD_PAGER": "cat", "SYSTEMD_COLORS": "0"}


class Problem(Exception):
    """Stable status codes, no private output from DNS or polkit."""


def execute(*argv, timeout=20):
    try:
        proc = subprocess.run(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=timeout, env=ENV,
                              cwd="/", text=True, encoding="utf-8", errors="replace")
        return proc.stdout.strip() if proc.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


def system(action, unit=SERVICE):
    return execute(SYSTEMCTL, action, unit) is not None


def owned(link, source):
    return link.is_symlink() and os.readlink(link) == str(source)


def policies(folder):
    base = Path(folder)
    return ((base / "sitr.json", POLICY), (base / "sitr-dns.json", SYSTEM_DNS_POLICY))


def safe_parent(path, create=False):
    # Never follow directory symlinks or use directories controlled by another user.
    for part in reversed(path.parents):
        try:
            st = part.lstat()
        except FileNotFoundError:
            if not create:
                return
            part.mkdir(mode=0o755)
            st = part.lstat()
        if not stat.S_ISDIR(st.st_mode) or st.st_uid != 0 or st.st_mode & 0o022:
            raise Problem(12)


def validate_link(path, source):
    safe_parent(path)
    if os.path.lexists(path) and not owned(path, source):
        raise Problem(12)


def browser_state(full=False):
    found = 0
    for folder in BROWSERS.values():
        files = policies(folder)
        for path, source in files:
            validate_link(path, source)
        # Chromium on Linux merges multiple JSON policies with undefined precedence.
        # Respect any existing administrator's managed directory.
        directory = Path(folder)
        if directory.exists() and any(f not in dict(files) and f.suffix.lower() == ".json"
                                      for f in directory.iterdir()):
            raise Problem(12)
        found += all(owned(*entry) for entry in (files if full else files[:1]))
    return found


def attach(path, source):
    validate_link(path, source)
    if owned(path, source):
        return False
    if not source.is_file():
        raise Problem(16)
    safe_parent(path, create=True)
    path.symlink_to(source)
    return True


def detach(path, source):
    safe_parent(path)
    if owned(path, source):
        path.unlink()
        return True
    return False


def check_network(active):
    validate_link(DNS, DROPIN)
    if not system("is-active", SYSTEM):
        return False
    try:
        nameservers = [l.split()[1] for l in STUB.read_text(encoding="utf-8").splitlines()
                       if len(l.split()) > 1 and l.split()[0] == "nameserver"]
    except OSError:
        return False
    if nameservers != ["127.0.0.53"]:
        return False
    dns = execute(RESOLVECTL, "dns")
    domains = execute(RESOLVECTL, "domain")
    if dns is None or domains is None:
        return False
    def eligible(output, expected):
        headings = [l.partition(":")[2].split() for l in output.splitlines()
                    if l.startswith("Global:")]
        return headings == [expected]
    if not eligible(dns, [ENDPOINT] if active else []):
        return False
    # Split DNS/VPN links with an explicit default route must not compete with Sitr.
    if not eligible(domains, ["~."] if active else []):
        return False
    return domains.split().count("~.") == int(active)


def service_state():
    raw = execute(SYSTEMCTL, "show", "-p", "ActiveState", "-p", "UnitFileState", SERVICE)
    fields = dict(line.split("=", 1) for line in (raw or "").splitlines() if "=" in line)
    state, unit = fields.get("ActiveState"), fields.get("UnitFileState")
    if state not in ("active", "inactive", "failed") or unit not in ("enabled", "disabled"):
        raise Problem(14)
    return state == "active", unit == "enabled"


def verify_resolver(mode):
    # A cold TLS connection during login or a network transition can time out.
    # Retry the complete check, never treat an incomplete answer as success.
    for delay in (0, 0.5, 1.25):
        if delay:
            time.sleep(delay)
        if execute(DAEMON, mode, timeout=10) is not None:
            return True
    return False


def current():
    data = json.loads(FILTER.read_text(encoding="ascii"))
    return {key: data[key] for key in ("revision", "words_sha256", "sites_sha256")}


def received():
    safe_parent(RECEIPT)
    try:
        st = RECEIPT.lstat()
    except FileNotFoundError:
        return {}
    if not stat.S_ISREG(st.st_mode) or st.st_uid or st.st_mode & 0o022 or st.st_size > 1024:
        raise Problem(12)
    try:
        data = json.loads(RECEIPT.read_text("ascii"))
    except ValueError:
        raise Problem(12) from None
    if not isinstance(data, dict) or data.get("owner") != "sitr-activation-v1":
        raise Problem(12)
    return data


def updates():
    """The package replaces the policy targets on upgrade. Recheck active sets once."""
    sites = owned(DNS, DROPIN)
    words = any(owned(*policies(folder)[0]) for folder in BROWSERS.values())
    if not (sites or words):
        return False, False, ""
    before, now = received(), current()
    return (words and before.get("words_sha256") != now["words_sha256"],
            sites and before.get("sites_sha256") != now["sites_sha256"], now["revision"])


def record(full):
    # Never store hostnames, queries or device identifiers in the verification receipt.
    before, now = received(), current()
    if not full:
        now["sites_sha256"] = before.get("sites_sha256")
    now["owner"] = "sitr-activation-v1"
    safe_parent(RECEIPT, create=True)
    with tempfile.NamedTemporaryFile(dir=RECEIPT.parent, delete=False) as stream:
        temp = Path(stream.name)
        try:
            stream.write(json.dumps(now, sort_keys=True).encode("ascii"))
            stream.flush()
            os.fchmod(stream.fileno(), 0o644)
            os.replace(temp, RECEIPT)
        finally:
            temp.unlink(missing_ok=True)


def live_check():
    if not owned(DNS, DROPIN) or not check_network(True):
        return False
    return system("is-active") and verify_resolver("--check") and verify_resolver("--verify")


def protection_state():
    """Only probe an already configured service. A running process proves no filtering."""
    dns = owned(DNS, DROPIN)
    words = browser_state(dns) == len(BROWSERS)
    compatible = check_network(dns)
    healthy = False
    if dns and compatible and system("is-active"):
        # A provider can fail while the primary still answers locally. Check both
        # listeners and the complete provider set before showing a success badge.
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(max_workers=3) as pool:
            checks = list(pool.map(lambda mode: execute(DAEMON, mode, timeout=10) is not None,
                                   ("--probe", "--check", "--verify")))
        compatible = owned(DNS, DROPIN) and check_network(True)
        healthy = all(checks) and compatible and system("is-active")
    return words, dns, compatible, healthy


def activate(full):
    browser_state()
    received()
    created = []
    fresh_dns = False
    existing = False
    started = enabled_here = False
    try:
        if full:
            existing = owned(DNS, DROPIN)
            if not check_network(existing):
                raise Problem(11)
            if not verify_resolver("--probe"):
                raise Problem(13)
            running, enabled = service_state()
            if not running:
                started = True
                if not system("start"):
                    raise Problem(14)
            if not verify_resolver("--check"):
                raise Problem(14)
            if not enabled:
                enabled_here = True
                if not system("enable"):
                    raise Problem(14)
            fresh_dns = attach(DNS, DROPIN)
            if fresh_dns and not system("restart", SYSTEM):
                raise Problem(15)
            if fresh_dns:
                # Allow link-specific routes to be registered again after restart.
                for delay in (0.4, 0.8, 1.2):
                    time.sleep(delay)
                    if check_network(True):
                        break
            if not live_check() or not check_network(True):
                raise Problem(15)
        for folder in BROWSERS.values():
            files = policies(folder)
            for entry in (files if full else files[:1]):
                if attach(*entry):
                    created.append(entry)
        if browser_state(full) != len(BROWSERS):
            raise Problem(12)
        record(full)
    except (OSError, Problem):
        rollback_ok = True
        for entry in reversed(created):
            try:
                detach(*entry)
            except (OSError, Problem):
                rollback_ok = False
        if full:
            if fresh_dns:
                detach(DNS, DROPIN)
                if not system("restart", SYSTEM):
                    # The old resolver may still be using our listener.
                    raise Problem(17)
            if not existing:
                if enabled_here and not system("disable"):
                    rollback_ok = False
                if started and not system("stop"):
                    rollback_ok = False
        if not rollback_ok:
            raise Problem(17)
        raise


def remove():
    # Called by dpkg before removing package targets. Preserve foreign replacements.
    if detach(DNS, DROPIN) and system("is-active", SYSTEM):
        if not system("restart", SYSTEM):
            attach(DNS, DROPIN)
            raise Problem(17)
    for folder in BROWSERS.values():
        for entry in policies(folder):
            detach(*entry)
    if system("is-enabled") and not system("disable"):
        raise Problem(17)
    if system("is-active") and not system("stop"):
        raise Problem(17)
    if received():
        RECEIPT.unlink()
        try:
            RECEIPT.parent.rmdir()
        except OSError:
            pass


def main(args):
    import fcntl
    if os.geteuid() != 0 or args not in (["enable"], ["browsers"], ["remove"]):
        return 2
    # Serialize pkexec invocations, including races with a package removal.
    with Path(__file__).open("rb") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return 18
        try:
            if args == ["remove"]:
                remove()
            else:
                activate(args == ["enable"])
        except Problem as error:
            return error.args[0]
        except OSError:
            return 16
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
