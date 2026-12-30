"""Build embedded netstack for the release ABIs. Requires Go, Python 3 and Android NDK r28c."""
import os, subprocess, shutil, pathlib, platform, json, concurrent.futures, tempfile

root = pathlib.Path(__file__).resolve().parents[1]
source = root / 'src/main/tunnel'
out = root / 'build/generated/tunnel'
windows = os.name == 'nt'
sdk = pathlib.Path(os.environ['ANDROID_HOME'])
ndk = pathlib.Path(os.environ.get('ANDROID_NDK_HOME', sdk / 'ndk/28.2.13676358'))
host = ('windows' if windows else platform.system().lower()) + '-x86_64'
clang = ndk / 'toolchains/llvm/prebuilt' / host / 'bin' / ('clang.exe' if windows else 'clang')
go = shutil.which('go') or str(pathlib.Path(os.environ.get('LOCALAPPDATA',''))/'Programs/go1.26.12/bin/go.exe')
if not clang.is_file():
    raise SystemExit('Install Android NDK 28.2.13676358 or set ANDROID_NDK_HOME')
env = os.environ.copy()
for key in ('SITR_KEY_PASSWORD', 'SITR_SIGN_STORE'):
    env.pop(key, None)
env.update(GOTOOLCHAIN='go1.27.5', GOFLAGS='-mod=readonly', GOWORK='off')
def run(*args):
    return subprocess.check_output([go,*args], cwd=source, env=env, encoding='utf-8').strip()

# A warm module cache can conceal incomplete checksums. Require both pins for
# every explicit module before fetching missing files into a fresh cache.
pins = {(path, version): checksum for path, version, checksum in
        (line.split() for line in (source/'go.sum').read_text(encoding='utf-8').splitlines() if line.strip())}
for dep in json.loads(run('mod', 'edit', '-json'))['Require']:
    if any((dep['Path'], dep['Version'] + suffix) not in pins for suffix in ('', '/go.mod')):
        raise SystemExit('Missing go.sum entry for ' + dep['Path'])

# Prevent dependency downloads from silently changing the source tree.
with tempfile.TemporaryDirectory() as scratch:
    files = [source/'go.mod', source/'go.sum']
    for file in files:
        shutil.copyfile(file, pathlib.Path(scratch)/file.name)
    run('mod', 'download', '-modfile=' + str(pathlib.Path(scratch)/'go.mod'))
    if any(file.read_bytes() != (pathlib.Path(scratch)/file.name).read_bytes() for file in files):
        raise SystemExit('Go dependencies changed during download. Review go.mod and go.sum.')
run('mod','verify')
abis = {'x86_64':('amd64','x86_64'), 'arm64-v8a':('arm64','aarch64'), 'armeabi-v7a':('arm','armv7a'), 'x86':('386','i686')}
def build(abi):
    arch, target = abis[abi]
    work = out / 'jniLibs' / abi
    work.mkdir(parents=True,exist_ok=True)
    cc = '"' + clang.as_posix() + '" --target=' + target + '-linux-android' + ('eabi' if arch=='arm' else '')+'29'
    proc = dict(env, GOOS='android', GOARCH=arch, CGO_ENABLED='1', CC=cc, GOMAXPROCS='3')
    print('Building Sitr tunnel for '+abi,flush=True)
    subprocess.check_call([go,'build','-trimpath','-buildvcs=false','-buildmode=c-shared',
                            '-ldflags=-s -w -extldflags=-Wl,-z,max-page-size=16384',
                            '-o',str(work/'libsitr.so'),'.'],cwd=source,env=proc)
    (work/'libsitr.h').unlink(missing_ok=True)
    # Host-only package discovery omits Android dependencies such as x/sys.
    info = json.loads(run('version', '-m', '-json', str(work/'libsitr.so')))
    settings = {item['Key']: item['Value'] for item in info['Settings']}
    if settings.get('GOOS') != 'android' or settings.get('GOARCH') != arch or not info.get('Deps'):
        raise SystemExit('Missing or unexpected Android build metadata for ' + abi)
    return {(dep['Path'] + '@' + dep['Version'], dep['Sum']) for dep in info['Deps']}
with concurrent.futures.ThreadPoolExecutor(2) as pool:
    deps = set().union(*pool.map(build, abis))
notices = out / 'assets' / 'licenses'
notices.mkdir(exist_ok=True,parents=True)
shutil.copyfile(pathlib.Path(run('env','GOROOT'))/'LICENSE',notices/'Go.txt')
for module, checksum in sorted(deps):
    metadata = json.loads(run('mod','download','-json',module))
    if not checksum or metadata.get('Sum') != checksum or pins.get((metadata['Path'], metadata['Version'])) != checksum:
        raise SystemExit('Unexpected dependency checksum for ' + module)
    directory = pathlib.Path(metadata['Dir'])
    if not (directory/'LICENSE').is_file():
        raise SystemExit('Missing license for ' + module)
    for name in ['LICENSE','NOTICE','PATENTS']:
        info = directory/name
        if info.is_file():shutil.copyfile(info,notices/(module.replace('/','_')+'-'+name+'.txt'))

