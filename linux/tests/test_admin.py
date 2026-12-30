"""Exercise the real activation and rollback logic against a simulated Linux host."""
import stat
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

from sitr import admin as a


class ActivationTests(unittest.TestCase):
    def setUp(self):
        self.links = {}
        self.calls = []
        self.active = self.enabled = False
        self.dns = self.domains = ""
        self.routes = "Link 2 (ens3): lan"
        self.stub = Mock()
        self.stub.read_text.return_value = "nameserver 127.0.0.53\nsearch .\n"
        self.fail = None
        self.show = None
        self.fault = None
        self.patch(a, "received", lambda: {})
        self.patch(a, "record", lambda full: None)
        self.patch(a, "STUB", self.stub)
        self.patch(a, "execute", self.execute)
        self.patch(a.time, "sleep", lambda _: None)
        self.patch(a, "safe_parent", lambda path, create=False: None)
        self.patch(a, "owned", lambda link, target: self.links.get(link) == target)
        self.patch(a.os.path, "lexists", lambda path: path in self.links)
        self.patch(Path, "exists", lambda path: False)
        self.patch(Path, "is_file", lambda path: True)
        self.patch(Path, "symlink_to", lambda path, source: self.link(path, source))
        self.patch(Path, "unlink", lambda path: self.links.pop(path))

    def patch(self, obj, key, value):
        override = patch.object(obj, key, value)
        self.addCleanup(override.stop)
        override.start()

    def link(self, path, source):
        if path == self.fault:
            raise OSError("read-only")
        self.assertNotIn(path, self.links)
        self.links[path] = source

    def execute(self, program, which, *args, timeout=20):
        self.calls.append(which)
        if which == self.fail:
            return None
        if program == a.DAEMON:
            self.assertIn(which, ("--check", "--probe", "--verify"))
            return "" if (which == "--probe" or self.active) else None
        if program == a.RESOLVECTL:
            if which == "domain":
                return f"Global: {self.domains}\n{self.routes}"
            self.assertEqual(which, "dns")
            return f"Global: {self.dns}\nLink 2 (ens3): 10.0.2.3"
        self.assertEqual(program, a.SYSTEMCTL)
        if which == "show":
            return (self.show if self.show is not None else
                    f"ActiveState={'active' if self.active else 'inactive'}\n"
                    f"UnitFileState={'enabled' if self.enabled else 'disabled'}")
        if which == "is-active":
            return "active" if self.active or args == (a.SYSTEM,) else None
        if which == "is-enabled":
            return "enabled" if self.enabled else None
        if which == "restart":
            self.assertEqual(args, (a.SYSTEM,))
            self.dns, self.domains = (a.ENDPOINT, "~.") if a.DNS in self.links else ("", "")
        elif which in ("start", "stop"):
            self.active = which == "start"
        elif which in ("enable", "disable"):
            self.enabled = which == "enable"
        else:
            self.failTest(which)
        return ""

    def denied(self, code):
        with self.assertRaises(a.Problem) as failure:
            a.activate(True)
        self.assertEqual(failure.exception.args, (code,))

    def test_activation_idempotent_and_cleanup(self):
        a.activate(True)
        self.assertTrue(self.active and self.enabled and a.live_check())
        self.assertEqual(a.browser_state(True), len(a.BROWSERS))
        self.assertLess(self.calls.index("--check"), self.calls.index("restart"))
        self.assertLess(self.calls.index("restart"), self.calls.index("--verify"))
        a.activate(True)
        self.assertEqual(self.calls.count("restart"), 1)
        self.assertEqual(self.calls.count("start"), 1)
        a.remove()
        self.assertFalse(self.links or self.active or self.enabled or self.dns or self.domains)
        self.assertLess(self.calls.index("disable"), self.calls.index("stop"))

    def test_browser_only_never_changes_network(self):
        a.activate(False)
        self.assertEqual(set(self.links.values()), {a.POLICY})
        self.assertEqual(a.browser_state(False), len(a.BROWSERS))
        self.assertEqual(a.browser_state(True), 0)
        self.assertEqual(self.calls, [])
        a.activate(True)
        self.assertEqual(a.browser_state(True), len(a.BROWSERS))
        a.activate(False)
        self.assertTrue(self.active and self.enabled and a.live_check())

    def test_unsupported_network_or_vpn_does_not_start(self):
        self.domains = "lan"
        self.denied(11)
        self.domains = ""
        self.dns = "192.168.4.3"
        self.denied(11)
        self.dns = ""
        self.routes += "\n        ~."
        self.denied(11)
        self.routes = ""
        self.stub.read_text.return_value += "nameserver 10.0.2.3\n"
        self.denied(11)
        self.assertFalse(self.links)
        self.assertNotIn("--probe", self.calls)

    def test_live_status_is_not_an_installed_or_running_flag(self):
        self.assertEqual(a.protection_state(), (False, False, True, False))
        a.activate(False)
        self.assertEqual(a.protection_state(), (True, False, True, False))
        self.assertNotIn("--probe", self.calls)
        a.activate(True)
        for failure in ("--check", "--verify", "--probe"):
            self.fail = failure
            self.assertEqual(a.protection_state(), (True, True, True, False))
            self.fail = None
            self.assertEqual(a.protection_state(), (True, True, True, True))
        self.active = False
        self.assertFalse(a.protection_state()[3])

    def test_route_changed_during_check_cannot_show_success(self):
        a.activate(True)
        def change_route(program, option, *args, **kwargs):
            if option == "--verify":
                self.routes += "\nLink 3 (vpn): ~."
            return self.execute(program, option, *args, **kwargs)
        with patch.object(a, "execute", change_route):
            self.assertEqual(a.protection_state(), (True, True, False, False))
        self.calls.clear()
        self.assertFalse(a.protection_state()[3])
        self.assertNotIn("--probe", self.calls)

    def test_failed_probe_or_indeterminate_service_changes_nothing(self):
        self.fail = "--probe"
        self.denied(13)
        self.assertEqual(self.calls.count("--probe"), 3)
        self.fail = None
        for response in ("", "ActiveState=active", "UnitFileState=enabled\nActiveState=activating",
                         "ActiveState=inactive\nUnitFileState=masked"):
            self.show = response
            self.denied(14)
        self.assertFalse(self.links)
        self.assertNotIn("start", self.calls)
        self.assertNotIn("stop", self.calls)

    def test_temporary_connection_failure_repeats_the_whole_probe(self):
        self.fail = "--probe"
        with patch.object(a.time, "sleep", side_effect=lambda _: setattr(self, "fail", None)):
            a.activate(True)
        self.assertEqual(self.calls.count("--probe"), 2)
        self.assertEqual(self.calls.count("start"), 1)
        self.assertTrue(a.live_check())

    def test_port_unavailable_or_local_check_failed_keeps_network(self):
        for reason in ("start", "--check", "enable"):
            self.fail = reason
            self.denied(14)
            self.assertFalse(self.links or self.active or self.enabled)
        self.assertNotIn("restart", self.calls)

    def test_stub_failed_reverts_before_stopping_service(self):
        self.fail = "--verify"
        self.denied(15)
        self.assertEqual(self.calls.count("restart"), 2)
        self.assertFalse(self.links or self.active or self.enabled or self.dns or self.domains)
        self.assertEqual(self.calls[-3:], ["restart", "disable", "stop"])

    def test_failed_restore_does_not_stop_live_listener(self):
        self.fail = "restart"
        self.denied(17)
        self.assertTrue(self.active and self.enabled)
        self.assertNotIn("stop", self.calls)

    def test_preexisting_service_survives_a_failed_activation(self):
        self.active = self.enabled = True
        self.fail = "--verify"
        self.denied(15)
        self.assertTrue(self.active and self.enabled)
        self.assertFalse(self.links)
        self.assertNotIn("stop", self.calls)
        self.assertNotIn("disable", self.calls)

    def test_policy_write_failure_preserves_preexisting_browser_rules(self):
        a.activate(False)
        before = self.links.copy()
        self.fault = a.policies(a.BROWSERS["Edge"])[1][0]
        with self.assertRaises(OSError):
            a.activate(True)
        self.assertEqual(before, self.links)
        self.assertFalse(self.active or self.enabled or self.dns)

    def test_foreign_admin_policy_is_not_replaced_or_removed(self):
        link = a.policies(a.BROWSERS["Brave"])[0][0]
        self.links[link] = Path("/etc/example.json")
        self.denied(12)
        self.assertFalse(self.calls)
        a.remove()
        self.assertEqual(self.links, {link: Path("/etc/example.json")})

    def test_unrelated_managed_policy_is_respected(self):
        with patch.object(Path, "exists", return_value=True), patch.object(
                Path, "iterdir", return_value=[Path("/company.JSON")]):
            self.denied(12)
        self.assertFalse(self.calls or self.links)

    def test_uninstall_error_puts_back_routing(self):
        a.activate(True)
        self.fail = "restart"
        with self.assertRaises(a.Problem):
            a.remove()
        self.assertTrue(a.owned(a.DNS, a.DROPIN))
        self.assertTrue(self.active and self.enabled)


class PathTests(unittest.TestCase):
    def test_updates_compare_each_enabled_filter_against_its_last_check(self):
        current = dict(revision="rev", words_sha256="a", sites_sha256="b")
        for sites, words, receipt, expected in (
                (False, False, {}, (False, False, "")),
                (True, True, {}, (True, True, "rev")),
                (False, True, {}, (True, False, "rev")),
                (True, True, dict(current, words_sha256="older"), (True, False, "rev")),
                (True, True, dict(current, sites_sha256="older"), (False, True, "rev")),
                (True, True, current, (False, False, "rev"))):
            with patch.object(a, "current", return_value=current), patch.object(a, "received", return_value=receipt), \
                    patch.object(a, "owned", side_effect=lambda link, src: sites if link == a.DNS else words):
                self.assertEqual(a.updates(), expected)

    def test_insecure_or_indirect_parent_is_refused(self):
        for uid, mode in ((999, stat.S_IFDIR | 0o755), (0, stat.S_IFDIR | 0o775),
                          (0, stat.S_IFLNK | 0o755)):
            with patch.object(Path, "lstat", return_value=SimpleNamespace(st_uid=uid, st_mode=mode)):
                with self.assertRaises(a.Problem):
                    a.safe_parent(a.DNS, create=True)
