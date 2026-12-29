"""Package the phone beta's additional notices, independent of the signing process."""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from pathlib import Path
import sys
from urllib.request import HTTPSHandler, HTTPRedirectHandler, ProxyHandler, build_opener


# Source revisions for the coordinates in build.gradle. SPAKE's gitlink and the
# BoringSSL revision in org/conscrypt/conscrypt.properties are separate trees.
ADB = 'MuntashirAkon/libadb-android/c849886ebc6d48e7b46d967e78a6bb65c90c3b74'
SPAKE = 'MuntashirAkon/spake2-java/7615ddd680b990e14513ebb66eac4cb0dbf82464'
NATIVE = 'MuntashirAkon/spake2-c/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31'
CONS = 'google/conscrypt/fd209de6167201e4f3bca5b99c6db9f08d1843c6'
BORING = 'google/boringssl/49f0329110a1d93a5febc2bceceedc655d995420'
BC = 'bcgit/bc-java/228211ecb973fe87fdd0fc4ab16ba0446ec1a29c'

# Pin the *complete* upstream files before extracting any license comments.
# Both SPAKE libraries ship the same LGPL text. The Netty and Harmony license
# files referenced by Conscrypt's NOTICE are its Apache 2.0 text, modulo whitespace.
FILES = (
    (ADB, 'COPYING', 'dd5314a7504dc2c80aba35db43a8db2f9362bd5768af07e94539a3e2b6fc3275'),
    (ADB, 'LICENSES/BSD-3-Clause', '8a094def3661adcb92d2e9f462052fe2bd6365ecf659f229ae9703bd4c412024'),
    (ADB, 'LICENSES/MIT', '57a5669100695db12465be9fb3995322e87da6aa64d06cccdbccbb53b1839821'),
    (ADB, 'LICENSES/GPL-3.0-or-later', '4cf69a0c7c6f0eea4f323a85554a11cd2e16fa2a92c97a2d5de1d2c696d8e597'),
    (SPAKE, 'LICENSE', 'a5681bf9b05db14d86776930017c647ad9e6e56ff6bbcfdf21e5848288dfaf1b'),
    (NATIVE, 'spake2.c', 'a8a9e957e713e1f797c21fd7fdf3f9ae455388063c7bd317d5580f153afb7490'),
    (NATIVE, 'ed25519.h', '025b9839b932d510521442b543917c7dadb718903dc2811df08ded9b38d94316'),
    (NATIVE, 'curve25519_32.h', '538b3e1c8537b0d67ba4d3ea19fd98e0bc318b3534623b228f676c24682da9ed'),
    (NATIVE, 'sha512.c', '09bf1952f890a956fa4a72ad82a5ce23fcdfcc2f0501baedb6b110829c7a5836'),
    (NATIVE, 'include/spake2/spake2.h', 'd9279ed896c56b8a2f36e9670e2c5f3179ff7255b2bdbcff63cf14c88307fb07'),
    (CONS, 'LICENSE', 'cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30'),
    (CONS, 'NOTICE', '378a858f72823759ec0cff19b32e70b7d355dbf8f5810df484dc5e3d60ea8dbd'),
    (BORING, 'LICENSE', '60bd7c54856bf9387221bde5ab55d516d7cea15870d0fed69406bcd1c8ec7c9d'),
    (BC, 'LICENSE.md', '7c20547eca5a50aca23852d5b0eb30de23ded9a04110b2ec355a9543d88aacc8'),
)


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise ValueError('Unexpected redirect from the pinned notice source')


def fetch(item):
    source, path, expected = item
    url = 'https://raw.githubusercontent.com/' + source + '/' + path
    client = build_opener(ProxyHandler({}), HTTPSHandler(), NoRedirect())
    with client.open(url, timeout=25) as response:
        data = response.read(131072)
    if sha256(data).hexdigest() != expected:
        raise ValueError('Unexpected notice content at ' + url)
    text = data.decode('utf-8')
    if source == NATIVE:
        # Only the attribution at the head of each file belongs in the APK.
        text = text[:text.index('*/') + 2]
    if path.startswith('LICENSES/'):
        text = text.split('License-Text:\n', 1)[1]
    return text.strip()


def tree(revision):
    name, commit = revision.rsplit('/', 1)
    return 'https://github.com/' + name + '/tree/' + commit


def assemble():
    with ThreadPoolExecutor(max_workers=4) as pool:
        texts = {(repo, path): text for (repo, path, _), text in zip(FILES, pool.map(fetch, FILES))}
    bsd = texts[ADB, 'LICENSES/BSD-3-Clause'].replace(
        'Copyright (c) <year> <owner> . All rights reserved.',
        'Copyright (c) 2013 Cameron Gutman. All rights reserved.\n'
        'Copyright (c) 2020 Sam Palmer. All rights reserved.')
    mit = texts[ADB, 'LICENSES/MIT'].replace(
        'Copyright (c) <year> <copyright holders>', 'Copyright (c) 2013 Google Inc.')
    native = '\n\n'.join(path + '\n' + text for (repo, path), text in texts.items() if repo == NATIVE)
    sitr = (Path(__file__).resolve().parent.parent / 'LICENSE').read_text(encoding='utf-8').strip()
    return f"""Sitr for Android | Phone beta
Application code and third-party notices

{sitr}

LibADB Android 3.1.1
{tree(ADB)}
Copyright 2021 Muntashir Al-Islam
Sitr uses the Apache License 2.0 option. Additional upstream licenses follow.

{texts[ADB, 'COPYING']}

AdbConnection, AdbProtocol, AdbStream and AdbAuthenticationFailedException
{bsd}

PRNGFixes
{mit}

SPAKE2-Android 2.2.1 and SPAKE2-C
Copyright 2021 Muntashir Al-Islam
This application uses SPAKE2-Android and its native SPAKE2-C library under
the GNU Lesser General Public License version 3. The native library also
allows later versions. Both LGPLv3 and GPLv3 appear below.
Java, JNI and build files
{tree(SPAKE)}
Native submodule at android/src/main/cpp/spake2-c
{tree(NATIVE)}

Source, modification and relinking
The corresponding Sitr source and build files are available at
https://github.com/mslamdeep/Sitr/tree/v0.8.1
https://github.com/mslamdeep/Sitr/releases/tag/v0.8.1
You may modify the LGPL libraries, reverse engineer to debug those changes,
and rebuild the application with a compatible modified version.
Use the matching Sitr source and the two pinned SPAKE trees above, placing
the native tree at the submodule path. Build the Android library with
Gradle's :android:assembleRelease task. In Sitr's app/build.gradle exclude
the transitive spake2-android dependency from libadb for phoneBeta and add
the rebuilt AAR as a phoneBetaImplementation file dependency. Follow the
prerequisites in BUILD.md. For your own build, use your own keystore and
set EnrollmentIdentity.SIGNER in your source to the SHA-256 fingerprint
of your own signing certificate. Keep the identity checks in place.
Run gradle -PsitrPhoneBeta=true :app:packagePhoneBeta and install the
self-signed APK on a clean test device separate from any official
installation. The Sitr production signing key is private.

SPAKE2-C notices
The GNU C Library SHA-512 portions allow LGPL 2.1 or later. The LGPLv3
option applies here. The Java project credits EdDSA-Java under CC0.
{native}

Conscrypt Android 2.5.3
{tree(CONS)}
The Netty and Apache Harmony license references in the notice below use
the Apache License 2.0 text reproduced in this file.
{texts[CONS, 'NOTICE']}

BoringSSL bundled by Conscrypt
{tree(BORING)}
This product includes software developed by the OpenSSL Project
for use in the OpenSSL Toolkit (http://www.openssl.org/)
This product includes cryptographic software written by Eric Young (eay@cryptsoft.com)
This product includes software written by Tim Hudson (tjh@cryptsoft.com)
{texts[BORING, 'LICENSE']}

Bouncy Castle 1.81 | bcprov, bcutil and bcpkix (jdk15to18)
{tree(BC)}
Copyright (c) 2000-2023 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)
{texts[BC, 'LICENSE.md']}

Apache License 2.0
{texts[CONS, 'LICENSE']}

{texts[SPAKE, 'LICENSE']}

{texts[ADB, 'LICENSES/GPL-3.0-or-later']}
"""


if __name__ == '__main__':
    content = assemble()
    output = Path(sys.argv[1]) / 'licenses' / 'Sitr-phone-beta.txt'
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(content.encode('utf-8'))
