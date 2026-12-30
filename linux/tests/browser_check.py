"""Verify the installed browser policies inside an isolated Ubuntu test machine."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import tempfile
import threading


class Probe(BaseHTTPRequestHandler):
    def do_GET(self):
        self.server.received.add(self.path)
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.end_headers()
        self.wfile.write(b"<p>SITR_LOCAL_PAGE</p>")

    def log_message(self, *args):
        pass


def check():
    if not Path("/etc/opt/chrome/policies/managed/sitr.json").is_symlink():
        raise RuntimeError("Install Sitr and enable browser policies in the test VM first")
    cases = [("/photos/flowers", False), ("/photos/sexy-hot-girls", True),
             ("/?query=nude", True), ("/?q=porno", True),
             ("/?q=hot+girls", True), ("/?q=hot+coffee", False),
             ("/search?format=search&term=hot+girls", True),
             ("/search?format=search&term=hot%20girls", True),
             ("/search?term=sexy%20hot%20girls&format=search", True),
             ("/search?term=hot+coffee", False), ("/search?term=hot%20weather", False)]
    with ThreadingHTTPServer(("127.0.0.1", 0), Probe) as server, tempfile.TemporaryDirectory() as temp:
        server.received = set()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            for i, (path, blocked) in enumerate(cases):
                url = f"http://127.0.0.1:{server.server_port}{path}"
                output = subprocess.run(["/usr/bin/google-chrome-stable", "--headless", "--dump-dom",
                    "--disable-background-networking", "--no-first-run", "--no-proxy-server",
                    "--disable-gpu", f"--user-data-dir={temp}/{i}", url],
                    capture_output=True, timeout=120)
                reached = path in server.received
                denied = b"ERR_BLOCKED_BY_ADMINISTRATOR" in output.stdout + output.stderr
                allowed = reached and b"SITR_LOCAL_PAGE" in output.stdout and output.returncode == 0
                if not (denied and not reached if blocked else allowed):
                    raise RuntimeError(f"Unexpected Chrome result for {path}, received={reached}, "
                                       f"rc={output.returncode}, error={output.stderr[-400:]!r}")
                print("Blocked" if blocked else "Loaded", path, flush=True)
        finally:
            server.shutdown()


if __name__ == "__main__":
    check()
