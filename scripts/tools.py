"""Select the pinned base module's user-facing programs, their DT_NEEDED closure and data.
No wrapper or toolchain transform is applied to the three original Codex release files.
"""
from pathlib import Path, PurePosixPath
import re, posixpath, json, hashlib, subprocess, tarfile, struct, zipfile, shutil
ROOT=Path(__file__).resolve().parent.parent
BIN='bash dash git python3.14 coreutils curl diff find xargs gawk grep gzip less nano patch sed tar tree unzip xz zip zstd bzip2 openssl'.split()
SYSTEM={'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libstdc++.so','libz.so','libOpenSLES.so','libEGL.so','libGLESv2.so','libmediandk.so','libjnigraphics.so'}
PROTECTED={'libcodex.so','codex-code-mode-host','libbwrap.so'}

def sha(b):return hashlib.sha256(b).hexdigest()
def check(x,why):
    if not x:raise ValueError(why)

def needed(b):
    check(b[:6]==b'\x7fELF\2\1' and struct.unpack_from('<H',b,18)[0]==183,'not aarch64 ELF')
    ph,=struct.unpack_from('<Q',b,32);sz,n=struct.unpack_from('<HH',b,54)
    segs=[struct.unpack_from('<IIQQQQQQ',b,ph+i*sz) for i in range(n)]
    for kind,_,off,va,pa,size,mem,align in segs:
        if kind!=2:continue
        dyn=list(struct.iter_unpack('<QQ',b[off:off+size]));addr=next(v for k,v in dyn if k==5)
        start=next(s[2]+addr-s[3] for s in segs if s[0]==1 and s[3]<=addr<s[3]+s[5])
        return [b[start+i:b.index(b'\0',start+i)].decode() for k,i in dyn if k==1]
    return []

def prepare(archive, out, gw, relocate):
    dst=out/'native-tools';dst.mkdir(exist_ok=True);assets=out/'assets'
    subprocess.run(['bash','scripts/build-pty.sh',str(dst/'libccptyhost.so')],check=True)
    seven=ROOT/'android/prebuilt/libcc7zz.so'
    check(sha(seven.read_bytes())=='a022dff59ded93f359646759add2528a31899a6abcc5d247853f840f98fd7b52','7zz mismatch')
    shutil.copyfile(seven,dst/seven.name)
    libs={}; links={}; paths={}; data={}; aliases={}
    docs=('bash','dash','git','python','zstd','bzip2','attr','libandroid-support','libandroid-glob','libandroid-posix-semaphore','libcurl','libexpat','libffi','liblzma','libnghttp2','libnghttp3','libidn2','libunistring','libiconv','readline','ncurses','libbz2','libcrypt','pcre2','openssl','libuuid','libutil','libsqlite','gawk','grep','sed','diffutils','patch','tar','xz-utils','zip','unzip','coreutils','nano','less','tree','findutils','curl','gzip','nodejs')
    selected={'bin/'+name:name for name in BIN}
    selected['libexec/git-core/git-remote-http']='git-remote-http'
    with tarfile.open(archive,'r|gz') as tf:
        for m in tf:
            if not m.name.startswith('usr/'):continue
            name=m.name[4:];parts=PurePosixPath(name).parts
            if not name or '..' in parts or name.startswith('/'): continue
            if m.issym() or m.islnk():
                link=m.linkname
                if link.startswith('/data/data/ai.geminia/files/usr/'):link=link.split('/files/usr/',1)[1]
                elif m.islnk():link=link.removeprefix('usr/')
                else:link=posixpath.normpath(posixpath.join(posixpath.dirname(name),link))
                if not link.startswith(('../','/')):aliases[name]=link
                continue
            if not m.isfile():continue
            if len(parts)==4 and parts[:2]==('share','doc') and parts[2] in docs and parts[3].lower().startswith(('copy','license','notice')):
                text=tf.extractfile(m).read()
                if len(text)>40:data[name]=text
            elif name in selected or (len(parts)==2 and parts[0]=='lib' and '.so' in parts[1]):libs[name]=tf.extractfile(m).read()
            elif name.startswith(('lib/python3.14/','lib/node_modules/npm/','share/git-core/templates/','share/terminfo/x/xterm','share/terminfo/s/screen','share/terminfo/l/linux','share/nano/','etc/tls/cert.pem','etc/nanorc')):
                if '__pycache__' in parts or name.endswith(('.pyc','.pyo')):continue
                buf=tf.extractfile(m).read()
                if buf.startswith(b'\x7fELF'):
                    if name.startswith('lib/python3.14/lib-dynload/'):
                        libs[name]=buf;selected[name]=parts[-1]
                else:data[name]=relocate(buf) if b'\x00' not in buf else buf
    def resolve(name):
        for _ in range(14):
            if name not in aliases:return name
            name=aliases[name]
        raise ValueError('link cycle')
    def add(src,target):
        check(target not in PROTECTED and re.fullmatch('[A-Za-z0-9+._-]+',target),'invalid file name')
        if target in gw or target in paths:return
        raw=libs[resolve(src)];binary=relocate(raw)
        check(len(raw)==len(binary),'length changed')
        paths[target]=sha(binary)
        (dst/target).write_bytes(binary)
        for dep in needed(binary):
            if dep not in SYSTEM and dep not in gw:add('lib/'+dep,dep)
    for name,target in selected.items():add(name,target);links[name]=target
    for item in ['libccptyhost.so','libcc7zz.so']:paths[item]=sha((dst/item).read_bytes())
    links.update({'bin/node':'libworknode.so','bin/7zz':'libcc7zz.so','bin/7z':'libcc7zz.so','bin/sh':'dash','bin/python':'python3.14','bin/python3':'python3.14','bin/awk':'gawk','libexec/git-core/git-remote-https':'git-remote-http'})
    for key,dest in aliases.items():
        if key.startswith(('bin/','libexec/git-core/')) and resolve(key) in ('bin/git','bin/coreutils'): links[key]=resolve(key).split('/')[-1]
    for lib in set(paths)|set(gw):
        if lib.startswith('lib') and '.so' in lib:links['lib/'+lib]=lib
    data['etc/pocket.bashrc']=b'''export PS1='\\[\\033[36m\\]\\w \\[\\033[0m\\]$ '
function npm { node "$PREFIX/lib/node_modules/npm/bin/npm-cli.js" "$@"; }
function npx { node "$PREFIX/lib/node_modules/npm/bin/npx-cli.js" "$@"; }
function pip { python3 -m pip "$@"; }
'''
    check(all(k in data for k in ['lib/python3.14/os.py','lib/node_modules/npm/bin/npm-cli.js','etc/tls/cert.pem']),'incomplete base data')
    with zipfile.ZipFile(assets/'tools.zip','w',zipfile.ZIP_DEFLATED,compresslevel=4) as z:
        for name in sorted(data):z.writestr(name,data[name])
    meta={'sha256':sha((assets/'tools.zip').read_bytes()),'native':paths,'links':links,'files':len(data)}
    (assets/'tools.json').write_text(json.dumps(meta,sort_keys=True));shutil.copytree('third_party/7zip',assets/'licenses/7zip',dirs_exist_ok=True)
    print('Devkit: %d native files, %d data entries, %d links'%(len(paths),len(data),len(links)))
    return meta

def pack(out,z):
    for f in sorted((out/'native-tools').iterdir()):z.write(f,'lib/arm64-v8a/'+f.name)

def verify(z,gw):
    meta=json.loads(z.read('assets/tools.json'));native=meta['native'];root='lib/arm64-v8a/'
    check(sha(z.read('assets/tools.zip'))==meta['sha256'],'data mismatch')
    check(all(n in native for n in BIN+['git-remote-http','libcc7zz.so','libccptyhost.so']),'missing program')
    for k,digest in native.items():
        check(k not in PROTECTED and k not in gw and '/' not in k,'overlap')
        b=z.read(root+k);check(sha(b)==digest,'digest '+k)
        check(not set(needed(b))-set(native)-set(gw)-SYSTEM,'missing library '+k)
    for path,n in meta['links'].items():check(not path.startswith('/') and '..' not in path.split('/') and (n in native or n in gw),'bad alias')
    import io
    with zipfile.ZipFile(io.BytesIO(z.read('assets/tools.zip'))) as bundle:
        entries=set(bundle.namelist())
        check(len(entries)==meta['files'] and not entries.intersection(meta['links']),'runtime path collision')
        check(all(not k.startswith('/') and '..' not in k.split('/') and not k.endswith('/') for k in entries),'invalid runtime path')
    return [root+k for k in native]
