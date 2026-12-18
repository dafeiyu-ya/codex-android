"""Pinned VM runtime. Only the Termux QEMU closure is relocated; never touch Codex binaries."""
from pathlib import Path
import base64,hashlib,shutil,os,subprocess,tarfile,struct,json,re,stat,zipfile,sys,gzip
ROOT=Path(__file__).resolve().parent.parent
PIN=json.loads((ROOT/'scripts/sandbox-deps.json').read_text())
CACHE=Path(os.getenv('POCKET_VM_CACHE',ROOT/'cache/phone-vm'))
HOST=sorted(PIN['host'])
NAMES={n:('libpocketvm.so' if n=='qemu-system-aarch64' else 'libpocketvm%03d.so'%i)for i,n in enumerate(HOST)}
def check(ok,why):
    if not ok:raise RuntimeError(why)
def digest(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def get(n,m):
    CACHE.mkdir(exist_ok=True,parents=True);p=CACHE/n
    if not p.exists():
        tmp=p.with_suffix('.part');subprocess.run(['curl','-fsSL','--proto','=https','--proto-redir','=https','--retry','2',m['url'],'-o',tmp],check=True)
        check(digest(tmp)==m['sha256'],n);tmp.replace(p)
    check(digest(p)==m['sha256'],'VM source digest: '+n);return p

def cpio(buf,n,mode,data=b''):
    name=n.encode()+b'\x00';ino=len(buf)+1
    buf.extend(b'070701'+''.join('%08x'%i for i in (ino,mode,0,0,1,0,len(data),0,0,0,0,len(name),0)).encode()+name)
    buf.extend(b'\0'*(-len(buf)%4));buf.extend(data);buf.extend(b'\0'*(-len(buf)%4))

def corehash(out,lib):
    h=hashlib.sha256();h.update(base64.b64decode(PIN['core']['header']))
    for n in ('bwrap','codex'):
        with lib(n) as f:
            for chunk in iter(lambda:f.read(1024**2),b''):h.update(chunk)
    h.update(base64.b64decode(PIN['core']['tail']));check(h.hexdigest()==PIN['core']['sha256'],'VM program disk differs from release')

def prepare(out):
    assets=out/'assets';root=assets/'linuxvm';root.mkdir(parents=True,exist_ok=True);letters=assets/'licenses/linuxvm';letters.mkdir(parents=True,exist_ok=True)
    guest=out/'guest-tools';guest.mkdir(exist_ok=True);native=out/'native-tools';boot=bytearray();libs={};data={}
    for name in ['bin','dev','proc','sys','tmp','usr','home','home/user','workspace','opt','opt/codex','run','etc','newroot','root']:
        cpio(boot,name,stat.S_IFDIR|0o755)
    for name in ['init','start','launch']:cpio(boot,name,stat.S_IFREG|0o755,(ROOT/'android/sandbox'/name).read_bytes())
    for name in ['seal.py','verify.py']:cpio(boot,('root/' if name=='seal.py' else '')+name,stat.S_IFREG|0o644,(ROOT/'android/sandbox'/name).read_bytes())
    cpio(boot,'etc/passwd',stat.S_IFREG|0o644,b'root:x:0:0:root:/root:/bin/sh\nuser:x:1000:1000:User:/home/user:/bin/bash\nverify:x:1001:1001:Verify:/home/verify:/bin/sh\n')
    cpio(boot,'etc/group',stat.S_IFREG|0o644,b'root:x:0:\nuser:x:1000:\n')
    for pkg,m in PIN['packages'].items():
        path=get(pkg,m);label=pkg.split('_')[0].removesuffix('.deb')
        wants={v[1]:k for k,v in PIN['host'].items() if v[0]==pkg}
        with subprocess.Popen(['dpkg-deb','--fsys-tarfile',str(path)],stdout=subprocess.PIPE)as proc:
            with tarfile.open(fileobj=proc.stdout,mode='r|')as tf:
                for member in tf:
                    n=member.name.removeprefix('./')
                    if not member.isfile():continue
                    if n in wants:
                        key=wants[n];raw=tf.extractfile(member).read();check(raw[:6]==b'\x7fELF\x02\x01','not a native ELF: '+n)
                        for pref in [b'data/data/',b'data/user/0/']:
                            raw=raw.replace(pref+b'com.termux/',pref+b'ai.codexia/')
                        dest=native/NAMES[key];dest.write_bytes(raw);libs[key]={'file':dest.name,'sha256':digest(dest)}
                    elif n in m.get('license',[]) or re.match('usr/share/doc/[^/]+/copyright$',n):
                        (letters/(label+'-'+hashlib.sha256(n.encode()).hexdigest()[:7]+'.txt')).write_bytes(tf.extractfile(member).read())
                    elif wants:continue
                    elif n=='usr/bin/busybox':cpio(boot,'bin/busybox',stat.S_IFREG|0o755,tf.extractfile(member).read())
                    elif n.startswith('boot/vmlinuz-'):
                        b=tf.extractfile(member).read();check(b[:2]==b'\x1f\x8b','unrecognized kernel');(root/'kernel.gz').write_bytes(b)
                    elif n in ('usr/bin/bash-static','usr/bin/rg','usr/bin/git','usr/bin/python3.12') or n.startswith(('usr/lib/python3.12/','usr/lib/locale/C.utf8/')) or re.fullmatch('usr/lib/aarch64-linux-gnu/[^/]+[.]so([.][0-9]+)*',n):
                        rel=n[4:].replace('bin/bash-static','bin/bash');check('..' not in rel.split('/'),'invalid guest path')
                        dest=guest/rel;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(tf.extractfile(member).read());dest.chmod(0o755 if n.startswith('usr/bin/') or n.endswith('/ld-linux-aarch64.so.1') else 0o644)
        check(proc.returncode==0,'archive: '+pkg)
    check(libs.keys()==NAMES.keys(),'incomplete QEMU runtime')
    lib=guest/'lib/aarch64-linux-gnu';(guest/'lib/ld-linux-aarch64.so.1').unlink(missing_ok=True);(guest/'lib/ld-linux-aarch64.so.1').symlink_to('aarch64-linux-gnu/ld-linux-aarch64.so.1')
    for f in list(lib.iterdir()):
        if '.so.' not in f.name:continue
        key=f.name.split('.so.')[0]+'.so.'+f.name.split('.so.')[1].split('.')[0]
        if not (lib/key).exists():(lib/key).symlink_to(f.name)
    if (lib/"libbz2.so.1.0.4").exists() and not (lib/"libbz2.so.1.0").exists():(lib/"libbz2.so.1.0").symlink_to("libbz2.so.1.0.4")
    for d in [guest,*guest.rglob('*')]:
        if d.is_dir():d.chmod(0o755)
    for f in ['libz.so.1','libexpat.so.1','libpcre2-8.so.0','libc.so.6','ld-linux-aarch64.so.1']:check((lib/f).is_file(),'missing '+f)
    for f in ['bin/bash','bin/rg','bin/git','bin/python3.12','lib/python3.12/encodings/__init__.py']:check((guest/f).is_file(),'missing '+f)
    env=os.environ.copy();squash=shutil.which('mksquashfs')
    if not squash:
        local=ROOT/'cache/sbox/vmhost';squash=str(local/'usr/bin/mksquashfs');env['LD_LIBRARY_PATH']=str(local/'usr/lib/aarch64-linux-gnu')+':'+str(local/'lib/aarch64-linux-gnu')
    subprocess.run([squash,guest,root/'tools.img','-all-root','-noappend','-processors','2','-comp','gzip','-no-xattrs','-no-progress','-all-time','0','-mkfs-time','0'],check=True,stdout=subprocess.DEVNULL,env=env)
    (root/'base.cpio').write_bytes(boot)
    corehash(out,lambda k:open(out/k,'rb'))
    for f in root.iterdir():data[f.name]=digest(f)
    data['kernel']=hashlib.sha256(gzip.decompress((root/'kernel.gz').read_bytes())).hexdigest()
    (assets/'linuxvm.json').write_text(json.dumps(dict(libs=libs,data=data,core=PIN['core']),sort_keys=True))
    (letters/'sources.json').write_text(json.dumps(PIN['packages'],indent=1))
    for name in ['GPL-2','GPL-3','LGPL-2.1','LGPL-3']:
        path=Path('/usr/share/common-licenses')/name
        if path.exists():shutil.copyfile(path,letters/(name+'.txt'))
    print('Sandbox: verified guest image metadata and',len(libs),'Android runtime entries')
def verify(z):
    cfg=json.loads(z.read('assets/linuxvm.json'));check(cfg['core']==PIN['core'],'program layout');check(set(cfg['libs'])==set(NAMES),'QEMU closure')
    for k,v in cfg['libs'].items():
        check(v['file']==NAMES[k] and hashlib.sha256(z.read('lib/arm64-v8a/'+v['file'])).hexdigest()==v['sha256'],'QEMU library: '+k)
    for n in ('kernel.gz','tools.img','base.cpio'):check(hashlib.sha256(z.read('assets/linuxvm/'+n)).hexdigest()==cfg['data'][n],'sandbox asset: '+n)
    corehash(None,lambda n:z.open('lib/arm64-v8a/lib'+n+'.so'))
if __name__=='__main__':
    out=Path(sys.argv[1]);out.mkdir(parents=True,exist_ok=True);(out/'native-tools').mkdir(exist_ok=True);prepare(out)
