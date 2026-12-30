"""No adb binary, phone, APK, credentials, or filesystem writes in these tests."""

from hashlib import sha256
from io import BytesIO
import json
import subprocess
import threading
import unittest
from unittest.mock import patch

from sitr import phone


APK = b"test bundle"
CURRENT = sha256(APK).hexdigest().upper()
OLD = sha256(b"previous").hexdigest().upper()
CATALOG = f"27,0.9.0,{OLD}\n28,0.9.1,{CURRENT}\n"
PATH = "/data/app/~~Example_1==/app.sitr.local-Current_1==/base.apk"
ADMIN = "app.sitr.local/.AdminReceiver"
SERIAL = "TEST1234"
USB = f"{SERIAL} device usb:1-4 product:demo model:Demo_One transport_id:17"
FEATURE = "feature:android.software.device_admin"
NO_OWNER = ("Current Device Policy Manager state:\n"
            "  Enabled Device Admins (User 0, provisioningState: 0):\n    mPasswordOwner=-1")
ASSIGN = "dpm set-device-owner --user 0 " + ADMIN
OPEN = ("am start --user 0 -W -a android.intent.action.MAIN "
        "-c android.intent.category.LAUNCHER -n app.sitr.local/.MainActivity")


class Bundle:
    catalog = CATALOG
    apk = APK
    metadata = dict(phone_code=27, phone_version="0.9.0", revision="2026.12.29.2")

    def __truediv__(self, name):
        if name == "filter.json":
            return type("Metadata", (), {"read_text": lambda _, enc: json.dumps(self.metadata)})()
        if name not in ("android.apk", "releases.csv"):
            raise AssertionError(name)
        return self

    def __str__(self):
        return "/usr/lib/sitr/android.apk"

    def read_text(self, *, encoding):
        return self.catalog

    def open(self, mode):
        return BytesIO(self.apk)


class FakeADB:
    def __init__(self):
        self.devices = USB
        self.serial = SERIAL
        self.actions = []
        self.commands = []
        self.version = None
        self.owner = ""
        self.adopt = True
        self.apply_install = True
        self.status = "Status: ok\nComplete"
        self.progress = "Row: 0 progress=v2_ready_locked_dns_pass"
        self.words = "Row: 0 words=current"
        self.completion = []
        self.usb_serial = SERIAL
        self.usb_reply = "0"
        self.values = {
            "getprop sys.boot_completed": "1",
            "cat /proc/sys/kernel/random/boot_id": "00000000-0000-4000-8000-000000000001",
            "settings get global boot_count": "8",
            "am get-current-user": "0",
            "getprop ro.product.model": "Demo One",
            "getprop ro.build.version.release": "16",
            "getprop ro.build.version.sdk": "36",
            "pm list features": FEATURE,
            "pm list users": "Users:\n UserInfo{0:Owner:4c13} running",
            phone._COUNTS: "Accounts: 0",
            "pm path --user 0 app.sitr.local": "package:" + PATH,
        }

    def run(self, cmd, **kw):
        assert cmd[0] == "/usr/bin/adb" and not kw.get("shell")
        assert kw["stdin"] == subprocess.DEVNULL and 0 < kw["timeout"] <= 120
        assert all(not key.startswith(("ANDROID", "ADB")) for key in kw["env"])
        self.commands.append(cmd[1:])
        value = self.dispatch(cmd[1:])
        if isinstance(value, tuple):
            return subprocess.CompletedProcess(cmd, value[0], value[1], value[2])
        return subprocess.CompletedProcess(cmd, 0, value, "")

    def dispatch(self, cmd):
        if cmd == ["devices", "-l"]:
            return "List of devices attached\n" + self.devices + "\n"
        if cmd == ["-d", "get-serialno"]:
            return self.usb_serial if "usb:" in self.devices else self.serial
        if cmd[:2] != ["-t", "17"]:
            raise AssertionError("Wrong transport")
        if cmd[2:] == ["get-serialno"]:
            return self.serial
        if cmd[2:] == ["install", "-r", "--user", "0", "/usr/lib/sitr/android.apk"]:
            self.actions.append("install")
            if self.apply_install:
                self.version = (28, CURRENT)
            return "Performing Streamed Install\nSuccess"
        if cmd[2] != "shell" or len(cmd) != 4:
            raise AssertionError(cmd)
        line = cmd[3]
        if line in self.values:
            return self.values[line]
        if line == "settings get global adb_enabled":
            return "1"
        if line == "settings put global adb_enabled 0 && settings get global adb_enabled":
            self.completion.append("close")
            return self.usb_reply
        if line in ("content call --user 0 --uri content://app.sitr.local.setup/v2 --method follow",
                    "content call --user 0 --uri content://app.sitr.local.setup/v2 --method end"):
            self.completion.append(line.split()[-1])
            return "Result: Bundle[EMPTY_PARCEL]"
        if line == "content query --user 0 --uri content://app.sitr.local.setup/v2":
            return self.progress
        if line == "content query --user 0 --uri content://app.sitr.local.setup/v2/words":
            return self.words
        if line == "pm list packages --user 0 --show-versioncode app.sitr.local":
            return "" if not self.version else f"package:app.sitr.local versionCode:{self.version[0]}"
        if line == "sha256sum " + PATH:
            return self.version[1].lower() + "  " + PATH
        if line == "dpm list-owners":
            if self.owner:
                return f"١ owner:\nUser  ٠: admin={self.owner},DeviceOwner,Affiliated"
            return "no owners"
        if line == "dumpsys device_policy":
            if self.owner:
                return ("Current Device Policy Manager state:\n"
                        f"  Device Owner:\n    admin=ComponentInfo{{{self.owner}}}\n"
                        f"    package={self.owner.split('/')[0]}\n    User ID: 0\n")
            return NO_OWNER
        if line == ASSIGN:
            self.actions.append("assign")
            if self.adopt:
                self.owner = ADMIN
            return "Success: Device owner set"
        if line == OPEN:
            self.actions.append("open")
            return self.status
        raise AssertionError(f"Unexpected command {line}")


class PhoneTests(unittest.TestCase):
    def setUp(self):
        self.fake = FakeADB()
        self.bundle = Bundle()
        for mock in (patch.object(phone, "_ROOT", self.bundle),
                     patch.object(phone.subprocess, "run", self.fake.run)):
            mock.start()
            self.addCleanup(mock.stop)

    def scan(self):
        return phone.inspect(phone.devices()[0])

    def test_install_then_separate_consent_then_open(self):
        initial = self.scan()
        self.assertEqual((initial.model, initial.android), ("Demo One", "16"))
        self.assertTrue(initial.can_install)
        self.assertFalse(initial.can_assign or initial.can_open)
        self.assertEqual(self.fake.actions, [])
        installed = phone.install(initial.target)
        self.assertEqual(installed.version, "0.9.1")
        self.assertFalse(installed.can_install)
        self.assertTrue(installed.can_assign and installed.can_open)
        for bad in (None, False, 1, "yes"):
            with self.assertRaises(RuntimeError):
                phone.assign(installed.target, confirmed=bad)
        with self.assertRaises(RuntimeError):
            phone.assign(installed.target)
        with self.assertRaises(RuntimeError):
            phone.assign(phone.devices()[0], confirmed=True)
        self.assertEqual(self.fake.actions, ["install"])
        assigned = phone.assign(installed.target, confirmed=True)
        self.assertEqual(assigned.owner, "سِتر")
        self.assertFalse(assigned.can_assign)
        self.assertEqual(self.fake.actions, ["install", "assign"])
        self.assertIn("USB", phone.open_app(assigned.target).message)
        self.assertEqual(self.fake.actions, ["install", "assign", "open"])

    def test_visible_usb_only_and_ambiguous_labels(self):
        self.fake.devices = "\n".join([
            USB, "emulator-5554 device model:Test transport_id:2",
            "10.0.0.10:38888 device model:WiFi transport_id:3",
            "abc._adb-tls-connect._tcp device model:WiFi transport_id:4",
            "X999 unauthorized usb:1-1 transport_id:5",
            "X888 offline usb:1-2 transport_id:6",
            "???????????? no permissions (check udev rules) transport_id:7",
        ])
        devices = phone.devices()
        self.assertEqual([d.state for d in devices], ["device", "unauthorized", "offline", "no permissions"])
        self.assertNotIn(SERIAL, devices[0].label)
        for device in devices[1:]:
            with self.assertRaises(RuntimeError):
                phone.inspect(device)
        self.fake.devices = USB + "\n" + USB.replace("TEST", "FAKE").replace("id:17", "id:18")
        self.assertTrue(all(not t.ready for t in phone.devices()))
        self.fake.devices = USB.replace("usb:1-4", "")
        self.assertTrue(phone.devices()[0].ready)
        self.fake.serial = "different"
        self.assertEqual(phone.devices(), [])

    def test_no_downgrades_no_untrusted_apk_no_split_or_injected_path(self):
        for code, digest in ((28, OLD), (29, CURRENT), (27, CURRENT), (28, "A" * 64)):
            self.fake.version = code, digest
            report = self.scan()
            self.assertFalse(report.can_open or report.can_install or report.can_assign)
            with self.assertRaises(RuntimeError):
                phone.install(report.target)
        self.fake.version = 28, CURRENT
        for path in (PATH + ";id", PATH + "\npackage:/other.apk", "/tmp/app.apk"):
            self.fake.values["pm path --user 0 app.sitr.local"] = "package:" + path
            self.assertFalse(self.scan().can_open)
        self.assertEqual(self.fake.actions, [])

    def test_upgrade_existing_owner_preserves_management(self):
        self.fake.version = 27, OLD
        self.fake.owner = "app.sitr.local/app.sitr.local.AdminReceiver"
        before = self.scan()
        self.assertTrue(before.can_install)
        self.assertFalse(before.can_assign)
        updated = phone.install(before.target)
        self.assertEqual((updated.owner, updated.version), ("سِتر", "0.9.1"))
        self.assertNotIn(phone._COUNTS, [c[-1] for c in self.fake.commands])
        self.assertEqual(self.fake.actions, ["install"])

    def test_corrupt_bundled_bytes_or_catalog(self):
        initial = self.scan()
        self.bundle.apk = b"other"
        with self.assertRaises(RuntimeError):
            phone.install(initial.target)
        for catalog in ("", "broken", CATALOG + CATALOG, CATALOG + f"29,0.9.2,{CURRENT}"):
            self.bundle.catalog = catalog
            with self.assertRaises(RuntimeError):
                self.scan()
        self.assertEqual(self.fake.actions, [])

    def test_fail_closed_for_owner_users_accounts_feature_and_primary_user(self):
        self.fake.version = 28, CURRENT
        for key, bad in (
            ("dpm list-owners", "Unrecognized OEM owner"),
            ("dpm list-owners", "1 owner:\nUser 0: admin=app.sitr.local/.AdminReceiver,DeviceOwner"),
            ("dumpsys device_policy", "Current Device Policy Manager state:"),
            ("dumpsys device_policy", NO_OWNER + "\nDevice Owner Type: 0"),
            ("dumpsys device_policy", NO_OWNER + "\nPermission Denial"),
            ("pm list features", ""),
            ("pm list users", "Users:\n UserInfo{10:Profile:20} running"),
            ("pm list users", "Users:\n UserInfo{0:Owner:4c13}\n UserInfo{10:Work:20}"),
            (phone._COUNTS, "Accounts: 0\nAccounts: 0"),
            (phone._COUNTS, "Accounts: 1"),
            (phone._COUNTS, "Account {name=private@test}"),
            ("am get-current-user", "10"),
            ("getprop ro.build.version.sdk", "28"),
        ):
            with self.subTest(key=key, bad=bad), patch.dict(self.fake.values, {key: bad}):
                report = self.scan()
                self.assertFalse(report.can_assign)
                self.assertNotIn("private@test", report.message)
                with self.assertRaises(RuntimeError):
                    phone.assign(report.target, confirmed=True)
        self.fake.owner = "company.policy/.Admin"
        report = self.scan()
        self.assertFalse(report.can_assign or report.can_install)
        self.assertEqual(self.fake.actions, [])

    def test_older_android_can_confirm_owner_with_complete_dump(self):
        self.fake.version = 28, CURRENT
        self.fake.values["dpm list-owners"] = (1, "", "Error: unknown command 'list-owners'")
        self.fake.values["cat /proc/sys/kernel/random/boot_id"] = (1, "", "Permission denied")
        self.assertTrue(self.scan().can_assign)
        self.fake.values["dumpsys device_policy"] = "Current Device Policy Manager state:"
        self.assertFalse(self.scan().can_assign)

    def test_recheck_transport_boot_serial_and_app_before_approval(self):
        self.fake.version = 28, CURRENT
        approved = self.scan().target
        for key, bad in (
            ("devices", USB.replace("id:17", "id:18")),
            ("serial", "other"),
            ("version", (27, OLD)),
            ("owner", "company.policy/.Admin"),
        ):
            with self.subTest(key=key), patch.object(self.fake, key, bad):
                with self.assertRaises(RuntimeError):
                    phone.assign(approved, confirmed=True)
        for key in ("cat /proc/sys/kernel/random/boot_id", "am get-current-user",
                    "getprop ro.product.model", "getprop ro.build.version.release", phone._COUNTS):
            with patch.dict(self.fake.values, {key: "different"}):
                with self.assertRaises(RuntimeError):
                    phone.assign(approved, confirmed=True)
        self.assertEqual(self.fake.actions, [])

    def test_disconnect_during_verification_and_after_assignment(self):
        self.fake.version = 28, CURRENT
        reviewed = self.scan().target
        original = self.fake.dispatch

        def switch_after_hash(cmd):
            result = original(cmd)
            if cmd[-1] == "sha256sum " + PATH:
                self.fake.devices = USB.replace("id:17", "id:18")
            return result

        with patch.object(self.fake, "dispatch", switch_after_hash):
            with self.assertRaises(RuntimeError):
                phone.assign(reviewed, confirmed=True)
        self.assertEqual(self.fake.actions, [])
        self.fake.devices = USB

        def reconnect_after_grant(cmd):
            result = original(cmd)
            if cmd[-1] == ASSIGN:
                self.fake.serial = "another"
            return result

        with patch.object(self.fake, "dispatch", reconnect_after_grant):
            with self.assertRaises(RuntimeError):
                phone.assign(reviewed, confirmed=True)
        self.assertEqual(self.fake.actions, ["assign"])

    def test_partial_stdout_of_failed_command_cannot_authorize(self):
        self.fake.version = 28, CURRENT
        for command, text in ((phone._COUNTS, "Accounts: 0"), ("dpm list-owners", "no owners")):
            with patch.dict(self.fake.values, {command: (1, text, "")}):
                self.assertFalse(self.scan().can_assign)
        self.assertEqual(self.fake.actions, [])

    def test_known_beta_and_unknown_variant_are_distinct(self):
        self.fake.version = 24, phone._BETA
        beta = self.scan()
        self.assertEqual(beta.version, "0.8.1")
        self.assertTrue(beta.can_install)
        self.assertTrue(beta.filter_update)
        self.assertFalse(beta.can_assign)
        self.fake.version = 24, OLD
        self.assertFalse(self.scan().can_install)
        self.assertEqual(self.fake.actions, [])

    def test_filter_revision_is_independent_of_helper_version(self):
        self.fake.version = 27, OLD
        self.assertFalse(self.scan().filter_update)
        self.bundle.metadata = dict(phone_code=28, phone_version="0.9.1", revision="2027.1")
        report = self.scan()
        self.assertTrue(report.filter_update)
        self.assertEqual(report.filter_revision, "2027.1")
        self.assertFalse(phone.install(report.target).filter_update)
        self.bundle.metadata["phone_code"] = 29
        with self.assertRaises(RuntimeError):
            self.scan()

    def managed(self):
        self.fake.owner = ADMIN
        self.fake.version = 28, CURRENT
        return self.scan().target

    def test_no_usb_write_without_specific_follow_approval_and_owner(self):
        self.fake.version = 28, CURRENT
        with self.assertRaises(RuntimeError):
            phone.monitor(self.scan().target, confirmed=True, auto_usb=True)
        target = self.managed()
        for approved in (1, None, "yes", False):
            with self.assertRaises(RuntimeError):
                phone.monitor(target, confirmed=approved, auto_usb=True)
        self.assertEqual(self.fake.completion, [])
        status = phone.monitor(target, confirmed=True)
        self.assertTrue(status.ready)
        self.assertEqual(self.fake.completion, ["follow", "end"])

    def test_cancelled_or_overlapping_follow_cannot_start_a_second_session(self):
        target = self.managed()
        stopped = threading.Event()
        stopped.set()
        with self.assertRaises(RuntimeError):
            phone.monitor(target, confirmed=True, auto_usb=True, cancel=stopped)
        self.assertEqual(self.fake.completion, [])

        def interrupt(_):
            with self.assertRaises(RuntimeError):
                phone.monitor(target, confirmed=True)
            stopped.set()

        stopped.clear()
        with self.assertRaises(RuntimeError):
            phone.monitor(target, confirmed=True, auto_usb=True, cancel=stopped, progress=interrupt)
        self.assertEqual(self.fake.completion, ["follow", "end"])
        self.assertTrue(phone.monitor(target, confirmed=True).ready)

    def test_fully_verified_or_intentional_dns_only_can_end_usb(self):
        for option in ("current", "off"):
            self.fake.completion.clear()
            self.fake.words = "Row: 0 words=" + option
            status = phone.monitor(self.managed(), confirmed=True, auto_usb=True)
            self.assertEqual(status.usb, "confirmed")
            self.assertEqual(status.words, option)
            self.assertEqual(self.fake.completion, ["follow", "end", "close"])

    def test_unfinished_checks_do_not_close_usb_or_claim_success(self):
        target = self.managed()
        for response in ("none_locked_dns_pass", "ready_partial_dns_pass", "ready_locked_vpn_pass",
                         "ready_locked_dns_testing", "ready_locked_dns_bypass", "ready_locked_dns_fail"):
            self.fake.progress = "Row: 0 progress=v2_" + response
            self.assertFalse(phone.monitor(target, confirmed=True).protected)
        self.fake.progress = "Row: 0 progress=v2_ready_locked_dns_pass"
        for words in ("partial", "update", "conflict", "unknown", "current injected", "missing"):
            self.fake.words = "Row: 0 words=" + words
            stop = threading.Event()
            with self.assertRaises(RuntimeError):
                phone.monitor(target, confirmed=True, auto_usb=True, cancel=stop, progress=lambda _: stop.set())
        self.fake.progress += "\nRow: 0 progress=v2_ready_locked_dns_pass"
        with self.assertRaises(RuntimeError):
            phone.monitor(target, confirmed=True, auto_usb=True)
        self.assertNotIn("close", self.fake.completion)

    def test_usb_requires_unique_transport_and_revalidation(self):
        for attr, value in (("devices", USB + "\n10.0.0.1:34000 device transport_id:21"),
                            ("usb_serial", "other"), ("version", (27, OLD)), ("owner", "other/.Admin"),
                            ("words", "Row: 0 words=update"), ("progress", "Row: 0 progress=v2_ready_off_down_fail")):
            with self.subTest(attr=attr), patch.object(self.fake, attr, getattr(self.fake, attr)):
                target = self.managed()
                with self.assertRaises(RuntimeError):
                    phone.monitor(target, confirmed=True, auto_usb=True,
                                  progress=lambda _: setattr(self.fake, attr, value))
        self.assertNotIn("close", self.fake.completion)

    def test_usb_disconnect_without_readback_is_unconfirmed(self):
        self.fake.usb_reply = (1, "", "error: closed")
        status = phone.monitor(self.managed(), confirmed=True, auto_usb=True)
        self.assertEqual(status.usb, "manual")
        self.assertEqual(self.fake.completion, ["follow", "end", "close"])

    def test_no_install_across_profiles_and_no_owner_with_accounts(self):
        self.fake.values["pm list users"] += "\n UserInfo{150:Secure Folder:20020}"
        self.assertFalse(self.scan().can_install)
        self.fake.values["pm list users"] = "Users:\n UserInfo{0:Owner:4c13} running"
        self.fake.values[phone._COUNTS] = "Accounts: 3"
        installed = phone.install(self.scan().target)
        self.assertTrue(installed.can_open)
        self.assertFalse(installed.can_assign)
        with self.assertRaises(RuntimeError):
            phone.assign(installed.target, confirmed=True)
        self.assertEqual(self.fake.actions, ["install"])

    def test_stale_consent_for_install_or_open_never_carries_over(self):
        initial = self.scan()
        self.fake.version = 28, CURRENT
        with self.assertRaises(RuntimeError):
            phone.install(initial.target)
        reviewed = self.scan()
        self.fake.version = 28, OLD
        with self.assertRaises(RuntimeError):
            phone.open_app(reviewed.target)
        self.assertEqual(self.fake.actions, [])

    def test_success_messages_do_not_establish_results(self):
        self.fake.apply_install = False
        with self.assertRaises(RuntimeError):
            phone.install(self.scan().target)
        self.fake.version = 28, CURRENT
        self.fake.adopt = False
        with self.assertRaises(RuntimeError):
            phone.assign(self.scan().target, confirmed=True)
        self.fake.status = "Error: Activity missing"
        with self.assertRaises(RuntimeError):
            phone.open_app(self.scan().target)

    def test_transport_errors_are_safe_messages(self):
        for problem in (FileNotFoundError(), OSError("secret"), subprocess.TimeoutExpired("secret", 1)):
            with patch.object(phone.subprocess, "run", side_effect=problem):
                with self.assertRaises(RuntimeError) as result:
                    phone.devices()
                self.assertNotIn("secret", str(result.exception))


if __name__ == "__main__":
    unittest.main()
