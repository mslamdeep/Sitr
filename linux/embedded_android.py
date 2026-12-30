"""Stage only the verified Android build input for both desktop CI jobs."""
from gzip import GzipFile
from hashlib import sha256
from io import BytesIO
from pathlib import Path, PurePosixPath
import re
import tarfile
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
MIB = 1024 * 1024
ANDROID = (30, "0.9.3")
PACKAGE = ("https://github.com/mslamdeep/Sitr/releases/download/"
           "linux-v0.2.0-beta1/Sitr-Linux-0.2.0-beta1-amd64.deb")
PACKAGE_SHA256 = "33A73C0B9CA551FB0C6BE3C9512D62880563641A14522BDD6342AE3CAF5598FD"


def release(catalog):
    entries = catalog.read_text("ascii").splitlines()
    record = re.fullmatch(r"([1-9][0-9]*),([0-9]+\.[0-9]+\.[0-9]+),([0-9A-F]{64})",
                          entries[-1] if entries else "")
    if not record:
        raise ValueError("Invalid Android release catalog")
    if (int(record[1]), record[2]) != ANDROID:
        raise ValueError(f"Update the pinned Linux source for Android {record[2]} ({record[1]})")
    return record[2], record[3]


def payload(package):
    """Read the fixed ar layout from linux/build.py without extracting any paths."""
    if len(package) > 32 * MIB or sha256(package).hexdigest().upper() != PACKAGE_SHA256:
        raise ValueError("Linux package too large or SHA-256 mismatch")
    stream = BytesIO(package)
    if stream.read(8) != b"!<arch>\n":
        raise ValueError("Invalid Debian package")
    for name in (b"debian-binary/", b"control.tar.gz/", b"data.tar.gz/"):
        header = stream.read(60)
        if (header[:16].rstrip() != name or header[58:] != b"\x60\n"
                or not header[48:58].strip().isdigit()):
            raise ValueError("Unexpected Debian package layout")
        size = int(header[48:58])
        member = stream.read(size)
        if len(member) != size or (size % 2 and stream.read(1) != b"\n"):
            raise ValueError("Truncated Debian package")
        if name == b"debian-binary/" and member != b"2.0\n":
            raise ValueError("Unsupported Debian package")
    if stream.read(1):
        raise ValueError("Unexpected trailing package data")
    with GzipFile(fileobj=BytesIO(member)) as compressed:
        data = compressed.read(64 * MIB + 1)
    if len(data) > 64 * MIB:
        raise ValueError("Oversized Debian payload")
    return data


def verified_apk(package, expected):
    apk = None
    with tarfile.open(fileobj=BytesIO(payload(package)), mode="r:") as archive:
        for index, item in enumerate(archive):
            path = PurePosixPath(item.name)
            if (index >= 256 or path.is_absolute() or ".." in path.parts or "\\" in item.name
                    or item.type not in (tarfile.REGTYPE, tarfile.DIRTYPE) or item.sparse is not None):
                raise ValueError("Unsafe Linux payload entry")
            if path.as_posix() == "usr/lib/sitr/android.apk":
                if apk is not None or not item.isfile() or not 0 < item.size <= 40 * MIB:
                    raise ValueError("Invalid or duplicate embedded APK")
                apk = archive.extractfile(item).read(item.size)
    if not apk or sha256(apk).hexdigest().upper() != expected:
        raise ValueError("Missing APK or Android release digest mismatch")
    return apk


def main():
    version, expected = release(ROOT / "activator/releases.csv")
    if not re.fullmatch(r"[A-F0-9]{64}", PACKAGE_SHA256):
        raise ValueError("Pin the Linux desktop package digest before building")
    with urlopen(PACKAGE, timeout=60) as response:
        package = response.read(32 * MIB + 1)
    apk = verified_apk(package, expected)
    folder = ROOT / "local"
    folder.mkdir(exist_ok=True)
    if folder.resolve() != folder:
        raise ValueError("Refusing redirected build directory")
    with (folder / f"Sitr-{version}-release.apk").open("xb") as output:
        output.write(apk)
    print(f"Verified Linux package and embedded Android {version} against activator/releases.csv")


if __name__ == "__main__":
    main()
