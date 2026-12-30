"""The wireless assistant is exercised against local transcripts only."""

import subprocess
import sys
import unittest
from unittest.mock import Mock, patch

from sitr import phone, wireless

SERVICE = "adb-TESTPHONE-123abc"
ADDRESS = "192.168.1.25:34721"
PAIR = "192.168.1.25:37001"
ALIAS = SERVICE + "._adb-tls-connect._tcp"
CONNECT = f"{SERVICE} _adb-tls-connect._tcp. {ADDRESS}"
PAIRING = f"adb-TESTPHONE-999xyz _adb-tls-pairing._tcp {PAIR}"
HEADER = "List of devices attached\n"
ONLINE = f"{ALIAS} device model:Pixel_7 transport_id:18"


class WirelessTests(unittest.TestCase):
    def setUp(self):
        self.records = CONNECT + "\n" + PAIRING
        self.devices = HEADER
        self.calls = []
        self.buffer = None
        self.password = None
        self.alias = True
        self.guid = SERVICE
        self.ack = True
        for mock in (patch.object(phone.subprocess, "run", self.run_command),
                     patch.object(wireless.time, "sleep")):
            mock.start()
            self.addCleanup(mock.stop)

    def run_command(self, args, **kwargs):
        self.assertEqual(args[0], "/usr/bin/adb")
        self.assertFalse(kwargs.get("shell"))
        self.assertTrue(0 < kwargs["timeout"] <= 30)
        cmd = args[1:]
        self.calls.append(cmd)
        if cmd == ["devices", "-l"]:
            text = self.devices
        elif cmd == ["mdns", "services"]:
            text = self.records
        elif cmd == ["pair", PAIR]:
            self.buffer = kwargs["input"]
            self.password = bytes(self.buffer)
            if not self.ack:
                return subprocess.CompletedProcess(args, 1, self.password, b"pairing failure")
            if self.alias:
                self.devices = HEADER + ONLINE
            text = f"Enter pairing code: Successfully paired to {PAIR} [guid={self.guid}]".encode()
        elif cmd == ["connect", ADDRESS]:
            self.devices = HEADER + ONLINE.replace(ALIAS, ADDRESS)
            text = "connected to " + ADDRESS
        elif cmd == ["-t", "18", "get-serialno"]:
            text = ALIAS if self.alias else ADDRESS
        else:
            raise AssertionError("Unexpected action")
        return subprocess.CompletedProcess(args, 0, text, "")

    def test_discovery_uses_only_advertisements(self):
        self.assertEqual(wireless.nearby(), [
            wireless.Peer(ADDRESS, SERVICE, "adb-TESTPHONE-999xyz", PAIR)
        ])
        self.assertEqual(self.calls, [["devices", "-l"], ["mdns", "services"]])

    def test_avahi_fallback_respects_service_domain_address_and_removals(self):
        def replies(args, **kwargs):
            self.assertEqual(args[:4], ["/usr/bin/avahi-browse", "-rptk", "-d", "local"])
            kind = args[-1]
            port = "37001" if "pairing" in kind else "34721"
            record = f"=;ens2;IPv4;{SERVICE};{kind};local;android.local;192.168.1.25;{port};"
            invalid = [record.replace("192.168.1.25", "127.0.0.1"),
                       record.replace(";local;", ";example;"), record.replace("IPv4", "IPv6")]
            return subprocess.CompletedProcess(args, 0, "\n".join([record, *invalid]), "")

        self.records = "List of discovered mdns services"
        with patch.object(wireless, "subprocess", wraps=subprocess) as runner:
            runner.run.side_effect = replies
            self.assertEqual(wireless.nearby(), [wireless.Peer(ADDRESS, SERVICE, SERVICE, PAIR)])
            self.assertEqual(runner.run.call_count, 2)
        removed = (f"=;eth0;IPv4;{SERVICE};_adb-tls-connect._tcp;local;android.local;192.168.1.25;34721;\n"
                   f"-;eth0;IPv4;{SERVICE};_adb-tls-connect._tcp;local")
        with patch.object(wireless.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, removed)):
            self.assertEqual(wireless._avahi("connect"), set())

    def test_private_endpoints_and_consistent_service_ids_only(self):
        for replacement in ("127.0.0.1", "169.254.1.1", "8.8.8.8", "172.32.1.1", "192.168.1.025", "ip"):
            self.records = (CONNECT + "\n" + PAIRING).replace("192.168.1.25", replacement)
            self.assertEqual(wireless.nearby(), [])
        for service in (PAIRING.replace("37001", "5555"), PAIRING.replace("37001", "65536"),
                        PAIRING.replace("37001", "34721"), PAIRING.replace("37001", "443"),
                        PAIRING.replace("TESTPHONE", "OTHER"), PAIRING + ";id",
                        PAIRING + "\n" + PAIRING.replace("37001", "37002"),
                        PAIRING + "\n" + CONNECT.replace("34721", "34722")):
            self.records = CONNECT + "\n" + service
            self.assertEqual(wireless.nearby(), [])

    def test_code_on_stdin_only_correct_alias_and_cleanup(self):
        peer, = wireless.nearby()
        target = wireless.pair(peer, "٠١٢٣٤٥")
        self.assertEqual(self.password, b"012345\n")
        self.assertEqual(bytes(self.buffer), b"\x00" * 7)
        self.assertNotIn("012345", repr(self.calls))
        self.assertEqual(target.serial, ALIAS)
        self.assertEqual(target.model, "Pixel 7")
        self.assertTrue(target.wireless and wireless.current(target))
        self.assertFalse(phone._only_usb(target))
        self.assertNotIn(["connect", ADDRESS], self.calls)
        self.assertEqual(phone.devices(), [])

    def test_refuses_untrusted_codes_and_hides_adb_errors(self):
        peer, = wireless.nearby()
        for bad in ("01234", "0123456", "1 2345", "1;id", "123456\n", None):
            with self.assertRaises(RuntimeError):
                wireless.pair(peer, bad)
        self.assertIsNone(self.buffer)
        self.ack = False
        with self.assertRaises(RuntimeError) as caught:
            wireless.pair(peer, "123456")
        self.assertNotIn("123456", str(caught.exception))
        self.assertFalse(any(self.buffer))

    def test_pairing_rechecks_the_live_port_and_returned_guid(self):
        peer, = wireless.nearby()
        self.records = self.records.replace("37001", "37002")
        with self.assertRaises(RuntimeError):
            wireless.pair(peer, "123456")
        self.assertIsNone(self.buffer)
        self.guid = "adb-OTHER"
        self.records = CONNECT + "\n" + PAIRING
        with self.assertRaises(RuntimeError):
            wireless.pair(peer, "123456")
        self.assertNotIn(["connect", ADDRESS], self.calls)

    def test_explicit_connect_only_to_the_validated_tls_endpoint(self):
        self.alias = False
        target = wireless.pair(wireless.nearby()[0], "123456")
        self.assertEqual(target.serial, ADDRESS)
        self.assertEqual(self.calls.count(["connect", ADDRESS]), 1)
        self.assertEqual(phone.devices(), [])

    def test_existing_connection_rejects_identity_changes_and_duplicate_transports(self):
        self.devices = HEADER + ONLINE
        target = wireless.nearby()[0].connected
        self.assertTrue(wireless.current(target))
        self.assertFalse(phone._only_usb(target))
        for listing in (ONLINE.replace("id:18", "id:19"), ONLINE.replace("Pixel_7", "Other"),
                        ONLINE + "\n" + ONLINE.replace(ALIAS, ADDRESS),
                        ONLINE + "\nUSB device usb:3-2 transport_id:18", ONLINE.replace("device", "offline")):
            self.devices = HEADER + listing
            self.assertFalse(wireless.current(target))
            with self.assertRaises(RuntimeError):
                phone.inspect(target)
        self.devices = HEADER + ONLINE
        self.records = CONNECT.replace("34721", "34722")
        self.assertFalse(wireless.current(target))
        self.assertTrue(all(c[0] in ("devices", "mdns") for c in self.calls))

    def test_qr_invitation_is_local_temporary_single_use_and_matching(self):
        invitation = wireless.Invitation()
        self.assertRegex(invitation.name, r"^studio-[a-zA-Z0-9]{10}$")
        qr = Mock()
        qr.QRCode.return_value.get_matrix.return_value = [[True]]
        with patch.dict(sys.modules, {"qrcode": qr}):
            self.assertEqual(invitation.matrix(), [[True]])
        payload = qr.QRCode.return_value.add_data.call_args.args[0]
        self.assertTrue(payload.startswith(f"WIFI:T:ADB;S:{invitation.name};P:".encode()))
        self.assertTrue(payload.endswith(b";;"))
        self.assertEqual(wireless.nearby(invitation.name), [])
        self.records = f"{CONNECT}\n{invitation.name} _adb-tls-pairing._tcp {PAIR}"
        peer, = wireless.nearby(invitation.name)
        self.assertEqual(wireless.nearby(), [])
        self.assertTrue(wireless.pair(peer, invitation).wireless)
        self.assertRegex(self.password, rb"^[a-zA-Z0-9]{16}\n$")
        self.assertIn(self.password.strip(), payload)
        self.assertFalse(invitation.live or any(self.buffer))
        with self.assertRaises(RuntimeError):
            invitation.take()

    def test_duplicate_or_expired_qr_is_not_used(self):
        invitation = wireless.Invitation()
        self.records = f"{CONNECT}\n{invitation.name} _adb-tls-pairing._tcp {PAIR}"
        peer, = wireless.nearby(invitation.name)
        self.records += f"\n{invitation.name} _adb-tls-pairing._tcp 10.0.0.2:4444"
        with self.assertRaises(RuntimeError):
            wireless.nearby(invitation.name)
        self.records = self.records.rsplit("\n", 1)[0]
        invitation.expires = 0
        with self.assertRaises(RuntimeError):
            wireless.pair(peer, invitation)
        self.assertIsNone(self.buffer)
        self.assertFalse(invitation.live)


if __name__ == "__main__":
    unittest.main()
