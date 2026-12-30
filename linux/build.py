"""Build Sitr's installable Debian binary from the same inputs on Linux and Windows."""
import argparse
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
from sitr.gallery_filter import export_terms
from sitr.inference import classifier_source
from sitr import i18n

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
VERSION = "0.2.0~beta1"
APP = "usr/lib/sitr/"
REGISTRY = ROOT / "activator/releases.csv"
CONTROL = """Package: sitr
Version: {version}
Architecture: {arch}
Maintainer: Sitr <213272453+mslamdeep@users.noreply.github.com>
Section: net
Priority: optional
Installed-Size: {size}
Depends: python3 (>= 3.10), python3-gi, gir1.2-gtk-3.0, nodejs (>= 18), librsvg2-common, python3-qrcode, pkexec, ca-certificates, adb
Recommends: fonts-dejavu-core, fonts-noto-core, fonts-noto-cjk, android-sdk-platform-tools-common, avahi-utils
Homepage: https://mslamdeep.github.io/Sitr/
Description: Family filtering and Android setup assistant
 Arabic desktop app with opt-in managed browser policies, local family DNS
 on systemd-resolved hosts, local image screening, multilingual setup
 and USB or wireless pairing with the signed Android app.
"""

# No automatic activation. Refresh a previously enabled service only on upgrades.
POSTINST = """#!/bin/sh
set -e
if [ "$1" = configure ] && [ -d /run/systemd/system ]; then
    systemctl daemon-reload
    if [ -n "$2" ] && systemctl is-active --quiet sitr-dns.service; then
        systemctl try-restart sitr-dns.service
    fi
fi
"""
PRERM = """#!/bin/sh
set -e
if [ "$1" = remove ] || [ "$1" = deconfigure ]; then
    /usr/lib/sitr/sitr/admin.py remove
fi
"""
POSTRM = """#!/bin/sh
if [ "$1" = remove ] && [ -d /run/systemd/system ]; then
    systemctl daemon-reload
fi
exit 0
"""


def signed_app():
    catalog = REGISTRY.read_text(encoding="ascii").splitlines()
    if not catalog or not all(re.fullmatch(r"[1-9][0-9]*,[0-9]+\.[0-9]+\.[0-9]+,[0-9A-F]{64}", x)
                              for x in catalog):
        raise ValueError("Invalid release catalog")
    codes = [int(line.split(",")[0]) for line in catalog]
    if sorted(set(codes)) != codes:
        raise ValueError("Release order")
    _, version, expected = catalog[-1].split(",")
    apk = (ROOT / "local" / f"Sitr-{version}-release.apk").read_bytes()
    if hashlib.sha256(apk).hexdigest().upper() != expected:
        raise ValueError("Signed Android package does not match the pinned release")
    return apk, version


def policy(folder):
    target = folder / "rules.txt"
    subprocess.run(["javac", "-encoding", "UTF-8", "--release", "17", "-d", str(folder),
                    "app/tools/BrowserRules.java",
                    "app/src/main/java/app/sitr/local/SearchTerms.java"], cwd=ROOT, check=True)
    subprocess.run(["java", "-cp", str(folder), "app.sitr.local.BrowserRules", str(target)],
                   cwd=ROOT, check=True)
    rules = target.read_text("ascii").splitlines()
    if (len(rules) != 1000 or len(set(rules)) != 1000
            or rules[-1] != "google.com?q=sitr-word-check-731" or not all(rules)):
        raise ValueError("Invalid browser rules")
    return json.dumps({"ForceGoogleSafeSearch": True, "ForceYouTubeRestrict": 1,
                       "URLBlocklist": rules},
                      sort_keys=True, indent=2).encode() + b"\n"


def resolver(folder, arch):
    cpu = {"amd64": 62, "arm64": 183}[arch]
    target = folder / "sitr-dns"
    env = dict(os.environ, CGO_ENABLED="0", GOOS="linux", GOARCH=arch, GO111MODULE="off",
               GOPROXY="off", GOFLAGS="", GOWORK="off", GOAMD64="v1", GOARM64="v8.0")
    # Giving Go the files explicitly avoids embedding a GOPATH derived from the
    # builder's home directory in the application metadata, even with -trimpath.
    subprocess.run(["go", "build", "-trimpath", "-buildvcs=false", "-ldflags=-s -w -buildid=",
                    "-o", str(target), "filter.go", "failover.go", "listener.go", "check.go", "service_linux.go"],
                   env=env, cwd=ROOT / "activator/resolver", check=True)
    data = target.read_bytes()
    if b"path\t_/" in data or ROOT.as_posix().encode() in data:
        raise ValueError("Resolver contains a machine-local path")
    if data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != cpu:
        raise ValueError("Wrong resolver architecture")
    return data


def archive(files):
    out = io.BytesIO()
    dirs = set()
    with tarfile.open(fileobj=out, mode="w", format=tarfile.GNU_FORMAT) as tar:
        for name, (contents, mode) in sorted(files.items()):
            for parent in reversed(Path(name).parents):
                if parent not in dirs:
                    dirs.add(parent)
                    info = tarfile.TarInfo(parent.as_posix())
                    info.type, info.mode = tarfile.DIRTYPE, 0o755
                    tar.addfile(info)
            file = tarfile.TarInfo("./" + name)
            file.mode, file.size = mode, len(contents)
            tar.addfile(file, io.BytesIO(contents))
    return gzip.compress(out.getvalue(), compresslevel=6, mtime=0)


def member(out, name, contents):
    header = f"{name+'/':<16}{0:<12}{0:<6}{0:<6}{'100644':<8}{len(contents):<10}" + chr(96) + "\n"
    assert len(header) == 60
    out.write(header.encode("ascii"))
    out.write(contents)
    if len(contents) % 2:
        out.write(b"\n")


def release_info(browser, service):
    # FilterRelease also supplies the Windows application's notification thresholds.
    controller = (ROOT / "activator/src/pc/PcController.cs").read_text("utf-8")
    data = re.search(r"class FilterRelease\s*\{([^}]+)\}", controller)[1]
    code = int(re.search(r"PhoneCode\s*=\s*(\d+);", data)[1])
    phone = re.search(r'PhoneVersion\s*=\s*"([0-9.]+)";', data)[1]
    revision = re.search(r'Revision\s*=\s*"([0-9.]+)";', data)[1]
    if not any(line.startswith(f"{code},{phone},") for line in REGISTRY.read_text("ascii").splitlines()):
        raise ValueError("Filter release does not match Android catalog")
    resolver_root = ROOT / "activator/resolver"
    site_data = ((resolver_root / "filter.go").read_text("utf-8") + "\n" +
                 (resolver_root / "failover.go").read_text("utf-8") + "\n" +
                 (resolver_root / "lists/vision/suggestive.hosts").read_text("utf-8")).encode()
    return json.dumps(dict(revision=revision, phone_code=code, phone_version=phone,
                      words_sha256=hashlib.sha256(browser).hexdigest(),
                      sites_sha256=hashlib.sha256(site_data).hexdigest(),
                      resolver_sha256=hashlib.sha256(service).hexdigest()), sort_keys=True).encode()


def build(arch):
    apk, android = signed_app()
    for lang in i18n.LANGUAGES:
        i18n.catalog(lang, io.BytesIO(apk))
    with tempfile.TemporaryDirectory(prefix="sitr-linux-") as tmp:
        browser = policy(Path(tmp))
        service = resolver(Path(tmp), arch)
        files = {
            APP + "android.apk": (apk, 0o644),
            APP + "sitr-dns": (service, 0o755),
            APP + "browser.json": (browser, 0o644),
            APP + "filter.json": (release_info(browser, service), 0o644),
            APP + "linux.tsv": ((HERE / "linux.tsv").read_bytes(), 0o644),
            APP + "gallery.json": (export_terms(ROOT), 0o644),
            APP + "classify.cjs": (classifier_source(apk), 0o644),
            APP + "use-system-dns.json": (b'{"DnsOverHttpsMode":"off"}\n', 0o644),
            APP + "releases.csv": (REGISTRY.read_text("ascii").encode("ascii"), 0o644),
            APP + "resolved.conf": ((HERE / "resolved.conf").read_bytes(), 0o644),
            APP + "devices.svg": ((ROOT / "site/devices.svg").read_bytes(), 0o644),
            APP + "mark.png": ((ROOT / "site/mark.png").read_bytes(), 0o644),
            APP + "wordmark.png": ((ROOT / "site/wordmark.png").read_bytes(), 0o644),
            APP + "style.css": ((HERE / "style.css").read_bytes(), 0o644),
            "usr/bin/sitr": ((HERE / "launcher").read_bytes(), 0o755),
            "usr/lib/systemd/system/sitr-dns.service": ((HERE / "sitr-dns.service").read_bytes(), 0o644),
            "usr/share/applications/sitr.desktop": ((HERE / "sitr.desktop").read_bytes(), 0o644),
            "usr/share/pixmaps/sitr.png": ((ROOT / "site/mark.png").read_bytes(), 0o644),
            "usr/share/doc/sitr/copyright": ((ROOT / "LICENSE").read_bytes(), 0o644),
        }
        for name in ("admin.py", "phone.py", "ui.py", "__init__.py", "i18n.py",
                     "gallery.py", "gallery_filter.py", "gallery_native.py", "inference.py",
                     "wireless.py", "connection_ui.py"):
            raw = (HERE / "sitr" / name).read_text(encoding="utf8").encode()
            compile(raw, name, "exec")
            files[APP + "sitr/" + name] = raw, 0o755 if name == "admin.py" else 0o644
        if any(b"\r" in files[p][0] for p in ["usr/bin/sitr", APP + "sitr/admin.py"]):
            raise ValueError("Linux executables must use LF")
        size = sum((len(b) + 1023) // 1024 for b, _ in files.values())
        ctrl = CONTROL.format(version=VERSION, arch=arch, size=size)
        control = {"control": (ctrl.encode(), 0o644), "postinst": (POSTINST.encode(), 0o755),
                   "prerm": (PRERM.encode(), 0o755), "postrm": (POSTRM.encode(), 0o755)}
        result = io.BytesIO()
        result.write(b"!<arch>\n")
        member(result, "debian-binary", b"2.0\n")
        member(result, "control.tar.gz", archive(control))
        member(result, "data.tar.gz", archive(files))
        out = ROOT / "local" / f"sitr_{VERSION}_{arch}.deb"
        with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as f:
            f.write(result.getbuffer())
        os.chmod(f.name, 0o644)
        os.replace(f.name, out)
        print(f"{out.name} ({size} KiB installed), Android {android}, 1000 URL rules")
        print(hashlib.sha256(result.getbuffer()).hexdigest())
    return out


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--arch", choices=["amd64", "arm64"], default="amd64")
    build(parser.parse_args().arch)
