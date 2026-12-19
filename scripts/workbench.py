"""Build the upstream native workspace and relocate only its signed-off Termux runtime."""
from pathlib import Path
import hashlib,json,os,shutil,sys,subprocess,tarfile,zipfile
from xml.etree import ElementTree as ET
if __package__:
    from . import tools
else:
    import tools
ROOT=Path(__file__).resolve().parent.parent
PKG='ai.codexia'
BASE='https://github.com/dafeiyu-ya/gemini-devkit/releases/download/devkit-2026.12.14/devkit-base-ai.geminia.tar.gz'
ARCHIVE='6ee89b9c2e98150b87f4fee4e908a4bb05dd7cf57750823305367b7c6bb0c037'
SRC=json.loads((ROOT/'scripts/source-gwpin.json').read_text())
GW=SRC['gw']

def sha(data):return hashlib.sha256(data).hexdigest()
def require(ok,msg):
    if not ok:raise RuntimeError(msg)
def relocate(data,target=PKG):
    require(target.isascii() and len(target)==len(SRC['target'])==len('com.termux'),'package must be exactly 10 ASCII bytes')
    for prefix in (b'data/data/',b'data/user/0/'):
        data=data.replace(prefix+SRC['target'].encode()+b'/',prefix+target.encode()+b'/')
    return data

def prepare(out):
    require(ET.parse('android/AndroidManifest.xml').getroot().attrib['package']==PKG,'manifest prefix mismatch')
    archive=Path(os.getenv('CODEX_CACHE','cache'))/'devkit-base.tar.gz'
    if not archive.exists():
        tmp=archive.with_suffix('.part')
        subprocess.run(['curl','-fsSL','--proto','=https','--proto-redir','=https','--retry','3','-o',tmp,BASE],check=True)
        require(sha(tmp.read_bytes())==ARCHIVE,'bad base archive');tmp.replace(archive)
    require(sha(archive.read_bytes())==ARCHIVE,'bad base archive')
    pins={};hits=0
    # This build-only input produces hashes and legal notices, not a runtime payload.
    # Some upstream doc files are dangling links or a 14-byte 404 body. Ship checked-in license texts instead.
    for notice in ['ICU','libcxx','OpenSSL','SQLite','Apache-2.0']:
        require((Path('android/assets/licenses')/(notice+'.txt')).stat().st_size>50,'missing runtime notice '+notice)
    legal={name:f'usr/share/doc/{name}/copyright' for name in ('nodejs','zlib','libffi','c-ares')}
    licenses={}
    with tarfile.open(archive,'r|gz') as tf:
        for t in tf:
            if t.name in legal.values() and t.isfile():licenses[t.name.split('/')[-2]]=tf.extractfile(t).read()
            raw=None  # libz.so and libz.so.1 share the same archive entry. Read a stream only once.
            for k,expected in GW.items():
                if t.name!='usr/'+expected['src']:continue
                require(t.isfile() and t.size<100000000 and k not in pins,'invalid runtime entry')
                if raw is None:raw=tf.extractfile(t).read()
                require(sha(raw)==expected['sha256'],'source mismatch '+k)
                hits+=raw.count(b'data/data/ai.geminia/')+raw.count(b'data/user/0/ai.geminia/')
                new=relocate(raw);require(len(new)==len(raw) and b'data/data/ai.geminia/' not in new,'relocation failed')
                pins[k]=dict(src=expected['src'],sourceSha256=expected['sha256'],sha256=sha(new),size=len(raw))
    require(len(pins)==len(GW) and hits>0,'gateway runtime incomplete')
    print('Gateway manifest only:',len(pins),'pinned entries,',hits,'prefix matches')
    assets=out/'assets';shutil.copytree('android/assets',assets,dirs_exist_ok=True)
    require(set(licenses)==set(legal),'missing license in base archive')
    for name,body in licenses.items():(assets/'licenses'/('runtime-'+name+'.txt')).write_bytes(body)
    shutil.copytree('ThirdPartyLicenses',assets/'licenses'/'workbench',dirs_exist_ok=True)
    (assets/'gwpin.json').write_text(json.dumps(dict(target=PKG,gw=pins),sort_keys=True))
    tools.prepare(out,relocate)
    app=assets/'app';shutil.copytree('gateway',app,ignore=shutil.ignore_patterns('fonts','tests','*.md','*.test.mjs','*.map','prompts.generated.mjs'),dirs_exist_ok=True)
    # Generate the gateway module before sealing TAG/FILES. Do not package Markdown or metadata.
    subprocess.run([sys.executable,'scripts/prompts.py','build','--out',out],check=True)
    subprocess.run(['node','scripts/extract-native-fonts.mjs','gateway/web/fonts',assets/'native-fonts'],check=True)
    def listing():return ''.join(sha(f.read_bytes())+' '+str(f.relative_to(app))+'\n' for f in sorted(app.rglob('*')) if f.is_file() and f.name!='FILES')
    (app/'TAG').write_text(sha(listing().encode())[:14]+'\n');(app/'FILES').write_text(listing())

def pack(out,z):
    tools.pack(out,z)

def verify(z):
    meta=json.loads(z.read('assets/gwpin.json'));require(meta['target']==PKG,'gateway target mismatch')
    require(set(meta['gw'])==set(GW),'runtime pin mismatch')
    for name,g in meta['gw'].items():
        require(g['src']==GW[name]['src'] and g['sourceSha256']==GW[name]['sha256'] and len(g['sha256'])==64 and 0<g['size']<100000000,'bad runtime pin '+name)
        require('lib/arm64-v8a/'+name not in z.namelist(),'embedded gateway library '+name)
    require('lib/arm64-v8a/libworknode.so' not in z.namelist(),'unexpected bundled node')
    require('assets/app/gw/prompts.generated.mjs' in z.namelist(),'missing gateway prompts')
    require(not any(n.startswith(('assets/prompts/','assets/app/prompts/')) for n in z.namelist()),'prompt sources must stay on the host')
    for line in z.read('assets/app/FILES').decode().splitlines():
        digest,name=line.split(' ',1);require(sha(z.read('assets/app/'+name))==digest,'app file mismatch '+name)
    print('APK: verified gateway pins and embedded workbench FILES')
if __name__=='__main__':prepare(Path(sys.argv[1]))
