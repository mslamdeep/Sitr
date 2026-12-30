"""Inspect the built .deb in memory. Never extract files or execute packaged code."""

from configparser import ConfigParser
from email.parser import BytesParser
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path, PurePosixPath
import tarfile
import unittest
from zipfile import ZipFile

from build import VERSION
from sitr.inference import classifier_source


HERE = Path(__file__).resolve().parents[1]
ROOT = HERE.parent
LIB = "usr/lib/sitr/"
DAEMON = LIB + "sitr-dns"
SERVICE = "usr/lib/systemd/system/sitr-dns.service"
DESKTOP = "usr/share/applications/sitr.desktop"
LAUNCHER = "usr/bin/sitr"
ADMIN = LIB + "sitr/admin.py"
CPU = {"amd64": 62, "arm64": 183}


def read_deb(path):
    """Read the three fixed ar members emitted by build.py, including odd-size padding."""
    parts = {}
    with path.open("rb") as stream:
        if stream.read(8) != b"!<arch>\n":
            raise ValueError("Not a Debian archive")
        for expected in ("debian-binary", "control.tar.gz", "data.tar.gz"):
            header = stream.read(60)
            if (header[:16].rstrip() != (expected + "/").encode("ascii")
                    or header[58:] != b"\x60\n"):
                raise ValueError(f"Missing or invalid {expected}")
            size = int(header[48:58])
            parts[expected] = stream.read(size)
            if len(parts[expected]) != size or (size % 2 and stream.read(1) != b"\n"):
                raise ValueError(f"Truncated {expected}")
        if stream.read(1) or parts["debian-binary"] != b"2.0\n":
            raise ValueError("Unexpected Debian archive format")
    return read_tree(parts["control.tar.gz"]), read_tree(parts["data.tar.gz"])


def read_tree(data):
    files = {}
    names = set()
    with tarfile.open(fileobj=BytesIO(data), mode="r:gz") as archive:
        for item in archive:
            path = PurePosixPath(item.name)
            name = path.as_posix()
            if (path.is_absolute() or ".." in path.parts or "\\" in name or name in names
                    or item.uid or item.gid or not (item.isdir() or item.isfile())):
                raise ValueError(f"Unsafe archive entry: {name}")
            names.add(name)
            if item.isdir():
                if item.mode != 0o755:
                    raise ValueError(f"Wrong directory permissions: {name}")
                continue
            files[name] = (item.mode, archive.extractfile(item).read())
    return files


def section(data, name):
    config = ConfigParser(interpolation=None)
    config.optionxform = str
    config.read_string(data.decode("utf-8"))
    return config[name]


class PackageTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.packages = {}
        for arch in CPU:
            path = ROOT / "local" / f"sitr_{VERSION}_{arch}.deb"
            if path.is_file():
                cls.packages[arch] = read_deb(path)
        if not cls.packages:
            raise unittest.SkipTest(f"No built sitr_{VERSION} package in local/")

    def test_metadata_manifest_and_permissions(self):
        required = {
            LAUNCHER, SERVICE, DESKTOP, "usr/share/pixmaps/sitr.png", "usr/share/doc/sitr/copyright",
            *[LIB + name for name in (
                "android.apk", "releases.csv", "sitr-dns", "browser.json", "use-system-dns.json",
                "filter.json", "gallery.json", "linux.tsv", "sitr/i18n.py", "sitr/gallery.py",
                "sitr/gallery_filter.py", "sitr/wireless.py", "sitr/connection_ui.py",
                "sitr/gallery_native.py", "sitr/inference.py", "classify.cjs",
                "resolved.conf", "devices.svg", "mark.png", "wordmark.png", "style.css",
                "sitr/__init__.py", "sitr/admin.py", "sitr/ui.py", "sitr/phone.py",
            )],
        }
        for arch, (control, files) in self.packages.items():
            with self.subTest(arch=arch):
                self.assertEqual(set(files), required)
                self.assertEqual(set(control), {"control", "postinst", "prerm", "postrm"})
                for path, (mode, data) in {**control, **files}.items():
                    executable = path in {LAUNCHER, ADMIN, DAEMON, "postinst", "prerm", "postrm"}
                    self.assertEqual(mode, 0o755 if executable else 0o644, path)
                    self.assertGreater(len(data), 0, path)
                fields = BytesParser().parsebytes(control["control"][1])
                self.assertEqual(fields["Package"], "sitr")
                self.assertEqual(fields["Version"], VERSION)
                self.assertEqual(fields["Architecture"], arch)
                dependencies = {s.strip() for s in fields["Depends"].split(",")}
                self.assertTrue({"python3 (>= 3.10)", "python3-gi", "gir1.2-gtk-3.0",
                                 "librsvg2-common", "pkexec", "ca-certificates", "adb",
                                 "nodejs (>= 18)", "python3-qrcode"} <= dependencies)
                self.assertEqual(int(fields["Installed-Size"]),
                                 sum((len(b) + 1023) // 1024 for _, b in files.values()))

    def test_launcher_and_packaged_sources(self):
        for arch, (_, files) in self.packages.items():
            with self.subTest(arch=arch):
                desktop = section(files[DESKTOP][1], "Desktop Entry")
                self.assertEqual(desktop["Exec"], "/" + LAUNCHER)
                self.assertEqual(desktop["Icon"], "sitr")
                self.assertFalse(desktop.getboolean("Terminal"))
                expected = sha256((ROOT / "site/mark.png").read_bytes()).digest()
                for name in (LIB + "mark.png", "usr/share/pixmaps/sitr.png"):
                    self.assertEqual(sha256(files[name][1]).digest(), expected)
                for name in (LAUNCHER, ADMIN):
                    raw = files[name][1]
                    self.assertTrue(raw.startswith(b"#!/usr/bin/python3 -IB\n"))
                    self.assertNotIn(b"\r", raw)
                launcher = files[LAUNCHER][1].decode()
                self.assertIn('sys.path.insert(0, "/usr/lib/sitr")', launcher)
                self.assertIn("from sitr.ui import main", launcher)
                self.assertLess(launcher.index("os.geteuid() == 0"), launcher.index("from sitr.ui"))
                for name, (_, raw) in files.items():
                    if name == LAUNCHER or name.endswith(".py"):
                        source = HERE / ("launcher" if name == LAUNCHER else name.removeprefix(LIB))
                        self.assertEqual(raw, source.read_text("utf-8").encode("utf-8"), name)
                        compile(raw, name, "exec")

    def test_android_release_and_browser_policy(self):
        registry = (ROOT / "activator/releases.csv").read_text("ascii").splitlines()
        expected = registry[-1].split(",")[2]
        self.assertRegex(expected, r"^[0-9A-F]{64}$")
        for arch, (_, files) in self.packages.items():
            with self.subTest(arch=arch):
                self.assertEqual(files[LIB + "releases.csv"][1].decode("ascii").splitlines(), registry)
                apk = files[LIB + "android.apk"][1]
                self.assertEqual(sha256(apk).hexdigest().upper(), expected)
                self.assertEqual(classifier_source(apk), files[LIB + "classify.cjs"][1])
                with ZipFile(BytesIO(apk)) as archive:
                    rules = archive.read("assets/vision/browser.rules").decode("ascii").splitlines()
                self.assertEqual(len(rules), 1000)
                self.assertEqual(len(set(rules)), 1000)
                self.assertEqual(rules[-1], "google.com?q=sitr-word-check-731")
                for sample in ("*?q=porno", "*?query=nude", "*?q=hot+girls", "*?q=hot%20girls",
                               "*?term=hot+girls", "*?term=hot%20girls", "*?term=porno", "*?term=nude",
                               "*?term=sexy+hot+girls", "*?term=sexy%20hot%20girls", "*?term=%D8%B9%D8%B1%D9%8A",
                               "*/photos/sexy", "*/photos/%D8%B9%D8%B1%D9%8A"):
                    self.assertIn(sample, rules)
                for benign in ("*?q=hot+coffee", "*/photos/flowers", "*", "*?term=hot*",
                               "*?term=hot+coffee", "*?term=hot%20weather", "*?term=hotel"):
                    self.assertNotIn(benign, rules)
                browser = json.loads(files[LIB + "browser.json"][1])
                revision = json.loads(files[LIB + "filter.json"][1])
                self.assertEqual(revision["words_sha256"], sha256(files[LIB + "browser.json"][1]).hexdigest())
                self.assertEqual(revision["resolver_sha256"], sha256(files[DAEMON][1]).hexdigest())
                self.assertIn(f"{revision['phone_code']},{revision['phone_version']}",
                              [row.rsplit(",", 1)[0] for row in registry])
                self.assertEqual(browser, {"ForceGoogleSafeSearch": True, "ForceYouTubeRestrict": 1,
                                           "URLBlocklist": rules})
                self.assertEqual(json.loads(files[LIB + "use-system-dns.json"][1]),
                                 {"DnsOverHttpsMode": "off"})

    def test_resolver_architecture_and_service(self):
        for arch, (_, files) in self.packages.items():
            with self.subTest(arch=arch):
                elf = files[DAEMON][1]
                self.assertEqual(elf[:7], b"\x7fELF\x02\x01\x01")
                self.assertEqual(int.from_bytes(elf[18:20], "little"), CPU[arch])
                service = section(files[SERVICE][1], "Service")
                self.assertEqual(service["ExecStart"], f"/{DAEMON} --service")
                self.assertTrue(service.getboolean("DynamicUser"))
                self.assertTrue(service.getboolean("NoNewPrivileges"))
                self.assertEqual(service["CapabilityBoundingSet"], "")
                self.assertEqual(service["ProtectSystem"], "strict")
                self.assertEqual(dict(section(files[LIB + "resolved.conf"][1], "Resolve")),
                                 {"DNS": "127.0.0.1:5354", "Domains": "~."})

    def test_no_autoactivation_or_phone_operations_during_package_lifecycle(self):
        # Constrain maintainer scripts to the expected branches without running them.
        for arch, (control, _) in self.packages.items():
            with self.subTest(arch=arch):
                def script(name):
                    raw = control[name][1]
                    self.assertTrue(raw.startswith(b"#!/bin/sh\n") and b"\r" not in raw)
                    return [line.strip() for line in raw.decode().splitlines()[1:] if line.strip()]

                self.assertEqual(script("postinst"), [
                    "set -e", 'if [ "$1" = configure ] && [ -d /run/systemd/system ]; then',
                    "systemctl daemon-reload",
                    'if [ -n "$2" ] && systemctl is-active --quiet sitr-dns.service; then',
                    "systemctl try-restart sitr-dns.service", "fi", "fi",
                ])
                self.assertEqual(script("prerm"), [
                    "set -e", 'if [ "$1" = remove ] || [ "$1" = deconfigure ]; then',
                    f"/{ADMIN} remove", "fi",
                ])
                self.assertEqual(script("postrm"), [
                    'if [ "$1" = remove ] && [ -d /run/systemd/system ]; then',
                    "systemctl daemon-reload", "fi", "exit 0",
                ])

    def test_no_build_machine_paths_including_go_metadata(self):
        # GOPATH builds may leak _/C_/Users/... into the binary even with -trimpath.
        markers = (b"/users/", b"/home/", b"/appdata/", b"/desktop/", b"sitr-linux-",
                   ROOT.as_posix().encode().lower())
        for arch, (control, files) in self.packages.items():
            for name, (_, data) in {**control, **files}.items():
                normalized = data.replace(b"\\", b"/").lower()
                for marker in markers:
                    self.assertFalse(marker in normalized, f"Build path in {arch} {name}")


if __name__ == "__main__":
    unittest.main()
