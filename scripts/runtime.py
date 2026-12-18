"""Transport pinned original files only. No ELF rewriting, alignment edits, or stripping."""
import hashlib, os, shutil, subprocess, sys, tarfile, zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

if __package__:
    from . import workbench
else:
    import workbench
VERSION = '0.178.0'
BASE = f'https://github.com/openai/codex/releases/download/rust-v{VERSION}/'
CACHE = Path(os.getenv('CODEX_CACHE', 'cache'))
# GitHub release asset SHA-256, then the SHA-256 of the sole ELF member.
FILES = {
    'codex': ('bb12c2b70cfbdddf9a3026799980a02657e91bf295a94a1490b54f760b869dea',
              'fc56ff3620a5b77ec2514f989311e9fcfd5ecef297d2bd8586fa88fa39ee3511'),
    'codex-code-mode-host': ('44d094d45a2d73605ff7fce26c67b6b38499194a7585e3eebadc2f2fd26e1518',
                             '0773310dbad6a13077377004ce94bef1d9861ea27b4bb4b94cd9bb9c0fed6fa8'),
    'bwrap': ('c35accde7d695b72e8f6c6770887e3947299eba17d8c6218ad2028dc38aff5f0',
              '0d784834f1674ff02aee25b42f2cbcfd27c5305863806cd6475d0eac8e33c378'),
}

def check(stream, expected):
    h = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b''):
        h.update(chunk)
    if h.hexdigest() != expected:
        raise ValueError('SHA-256 mismatch; refusing to build: ' + h.hexdigest())

def prepare(out):
    CACHE.mkdir(exist_ok=True, parents=True)
    out.mkdir(exist_ok=True, parents=True)
    for tool, (packed, raw) in FILES.items():
        name = tool + '-aarch64-unknown-linux-musl'
        archive = CACHE / (name + '.tar.gz')
        if not archive.exists():
            tmp = archive.with_suffix('.tmp')
            subprocess.run(['curl', '-fLSs', '--proto', '=https', '--proto-redir', '=https',
                            '--retry', '3', '--connect-timeout', '20', '-o', tmp, BASE + archive.name], check=True)
            with tmp.open('rb') as stream: check(stream, packed)
            tmp.replace(archive)
        with archive.open('rb') as stream:
            check(stream, packed)
            stream.seek(0)
            with tarfile.open(fileobj=stream, mode='r:gz') as t:
                entry = t.next()
                if not entry or entry.name != name or not entry.isfile() or entry.size > 400_000_000:
                    raise ValueError('Unexpected release layout')
                dest = out / tool
                with t.extractfile(entry) as src, dest.open('wb') as binary:
                    shutil.copyfileobj(src, binary, 1024 * 1024)
                if t.next() is not None: raise ValueError('Unexpected extra member')
        with dest.open('rb') as stream: check(stream, raw)
        dest.chmod(0o755)
        print(tool, VERSION, raw)
    with (out / 'Pins.java').open('w') as j:
        print('package ai.codexia; final class Pins {', file=j)
        app = ET.parse('android/AndroidManifest.xml').getroot().attrib['{http://schemas.android.com/apk/res/android}versionName']
        print(f'    static final String APP_VERSION = "{app}";', file=j)
        print(f'    static final String VERSION = "{VERSION}";', file=j)
        for tool, (_, raw) in FILES.items():
            constant = tool.upper().replace('-', '_')
            print(f'    static final String {constant} = "{raw}";', file=j)
        print('}', file=j)

def lib(tool):
    # Codex looks next to current_exe(), NOT on PATH. Keep this basename intact.
    name = tool if tool == 'codex-code-mode-host' else f'lib{tool}.so'
    return f'lib/arm64-v8a/{name}'

def pack(out):
    with zipfile.ZipFile(out / 'base.apk', 'a', zipfile.ZIP_DEFLATED, compresslevel=3) as z:
        for dex in sorted((out/'dex').glob('classes*.dex')): z.write(dex,dex.name)
        workbench.pack(out,z)
        for tool in FILES: z.write(out / tool,lib(tool))

def verify(apk):
    with zipfile.ZipFile(apk) as z:
        extras=workbench.tools.verify(z,{Path(workbench.entry(k)).name for k in workbench.GW})
        if sorted(n for n in z.namelist() if n.startswith('lib/')) != sorted([*extras,*map(lib,FILES),*map(workbench.entry,workbench.GW)]):
            raise ValueError('Unexpected native payload')
        workbench.verify(z)
        for tool, (_, expected) in FILES.items():
            with z.open(lib(tool)) as f: check(f,expected)
            print('verified APK:', tool, expected)

if __name__ == '__main__':
    {'prepare':prepare,'pack':pack,'verify':verify}[sys.argv[1]](Path(sys.argv[2]))
