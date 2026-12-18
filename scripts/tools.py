"""Upstream Android PTY/loader and a verbatim signed Devkit base cache. No CLI inputs."""
import hashlib,json,shutil,subprocess,zipfile
from pathlib import Path
if __package__:from . import sandbox_bundle
else:import sandbox_bundle
NAMES={'libcc'+s+'.so' for s in ('ptyhost','execshim','execshimb','enosys','enosysrun','nodump','run','7zz')}|{'libldlinux.so'}
def sha(b): return hashlib.sha256(b).hexdigest()
def check(ok,msg):
    if not ok: raise RuntimeError(msg)
def prepare(archive,out,pins,relocate):
    subprocess.run(['node','scripts/catalog.mjs'],check=True)
    dst=out/'native-tools';dst.mkdir(exist_ok=True)
    pre=Path('android/prebuilt'); ld=pre/'glibc/ld-linux-aarch64.so.1'; seven=pre/'libcc7zz.so'
    check(sha(seven.read_bytes())=='a022dff59ded93f359646759add2528a31899a6abcc5d247853f840f98fd7b52','7zz mismatch')
    check(sha(ld.read_bytes())=='ca4af7c4022222bb405b0b601d818506ea608a2242f3cce43bd0b56b71f94530','glibc mismatch')
    original=ld.read_bytes()
    for prefix in (b'data/data/',b'data/user/0/'):
        original=original.replace(prefix+b'com.termux/',prefix+b'ai.geminia/')
    check(sha(original)=='411d68fd9eff00a27e8f10c03c8d4d24113afda82813ca1bd21e8f8ac93765fa','glibc base mismatch')
    (dst/'libldlinux.so').write_bytes(relocate(original))
    shutil.copy(seven,dst/seven.name)
    shutil.copytree('third_party/glibc',out/'assets/licenses/glibc',dirs_exist_ok=True)
    subprocess.run(['bash','scripts/build-pty.sh',dst/'libccptyhost.so',dst],check=True)
    for name in NAMES:pins[name]=sha((dst/name).read_bytes())
    (out/'assets/native-devkit.json').write_text(json.dumps({n:pins[n] for n in NAMES},sort_keys=True))
    shutil.copytree('third_party/7zip',out/'assets/licenses/7zip',dirs_exist_ok=True)
    shutil.copyfile(archive,out/'base.cache')
    sandbox_bundle.prepare(out)
def pack(out,z):
    for n in sorted(NAMES|set(sandbox_bundle.NAMES.values())):z.write(out/'native-tools'/n,'lib/arm64-v8a/'+n)
    z.write(out/'base.cache','assets/devkit-base.tar.gz',compress_type=zipfile.ZIP_STORED)
def verify(z,gw):
    native=json.loads(z.read('assets/native-devkit.json'));root='lib/arm64-v8a/'
    check(set(native)==NAMES and not set(native)&gw,'unexpected native files')
    for k,d in native.items():check(sha(z.read(root+k))==d,'digest '+k)
    m=z.read('assets/app/catalog/modules.json'); pin=json.loads(z.read('assets/devkit-pin.json'))
    check(sha(m)==pin['modules']['sha256'],'bad release')
    base=json.loads(m)['modules'][0]['gz']
    with z.open('assets/devkit-base.tar.gz') as s:check(hashlib.file_digest(s,'sha256').hexdigest()==base['sha256'],'base cache')
    sandbox_bundle.verify(z)
    return [root+k for k in list(native)+list(sandbox_bundle.NAMES.values())]
