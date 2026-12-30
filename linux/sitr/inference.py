"""Local classification of tightly packed RGB frames with the signed Android model."""
from base64 import b64encode
import io
import os
from pathlib import Path
import subprocess
import threading
from zipfile import ZipFile

LIB = Path("/usr/lib/sitr")
NODE = "/usr/bin/node"
LIMIT = 512
TIMEOUT = 60

# The subprocess receives only dimensions and base64-encoded RGB samples.
# There is no HTML renderer, remote image decoder, network request or user script.
_DRIVER = """
const rl = require('node:readline').createInterface({input: process.stdin, terminal: false});
(async () => {
  for await (const line of rl) {
    let result = 'error';
    try {
      const [w,h,payload] = line.split(' ');
      const width = Number(w), height = Number(h);
      const data = new Uint8Array(Buffer.from(payload, 'base64'));
      if (Number.isInteger(width) && Number.isInteger(height) && width > 0 && height > 0 &&
          width <= 512 && height <= 512 && data.length === 3*width*height) {
        const verdict = await globalThis.SitrVision.classify({width,height,data});
        if (verdict.safe === true) result = 'allow';
        if (verdict.safe === false) result = 'block';
      }
    } catch (_) {}
    process.stdout.write(result + '\\n');
  }
})().catch(() => process.exit(1));
"""


def classifier_source(apk):
    """Adapt only the canvas input. Keep Android's weights and thresholds unchanged."""
    with ZipFile(io.BytesIO(apk)) as source:
        entry = source.getinfo("assets/vision/vision.js")
        if not 0 < entry.file_size <= 16 * 1024 * 1024:
            raise ValueError("Invalid Sitr Vision asset")
        model = source.read(entry).decode("utf-8")
    for old, new in (
            ("if (!(canvas instanceof HTMLCanvasElement) || !canvas.width || !canvas.height)",
             "if (!(canvas.data instanceof Uint8Array) || !canvas.width || !canvas.height)"),
            ("tf.browser.fromPixels(canvas, 3)",
             'tf.tensor3d(canvas.data, [canvas.height, canvas.width, 3], "int32")')):
        if model.count(old) != 1:
            raise ValueError("Review the updated Sitr Vision input")
        model = model.replace(old, new)
    return (model + "\n" + _DRIVER).encode("utf-8")


class Classifier:
    def __enter__(self):
        env = {"LANG": "C.UTF-8", "PATH": "/usr/bin:/bin"}
        if os.name == "nt":  # Cross-platform build tests also exercise the real model.
            env["SystemRoot"] = os.environ["SystemRoot"]
        self.process = subprocess.Popen(
            [NODE, "--no-warnings", "--max-old-space-size=256", str(LIB / "classify.cjs")],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            env=env, cwd=LIB, close_fds=True)
        return self

    def safe(self, width, height, rgb):
        if (type(width) is not int or type(height) is not int or
                not (0 < width <= LIMIT and 0 < height <= LIMIT) or
                not isinstance(rgb, bytes) or len(rgb) != width * height * 3):
            return False
        process = self.process
        timer = threading.Timer(TIMEOUT, process.kill)
        timer.daemon = True
        timer.start()
        try:
            process.stdin.write(f"{width} {height} ".encode("ascii") + b64encode(rgb) + b"\n")
            process.stdin.flush()
            reply = process.stdout.readline(16)
            if reply not in (b"allow\n", b"block\n") or process.poll() is not None:
                raise RuntimeError("Incomplete classification")
            return reply == b"allow\n"
        finally:
            timer.cancel()

    def __exit__(self, *_):
        process = self.process
        try:
            process.stdin.close()
            process.wait(timeout=2)
        except (OSError, subprocess.TimeoutExpired):
            process.kill()
            process.wait()
        finally:
            process.stdout.close()
