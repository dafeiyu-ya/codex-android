"""Guest-only supervisor. The second port accepts a single seal signal, never commands or paths."""
import hashlib,os,signal,stat,struct,subprocess,time
from pathlib import Path

class Reject(Exception): pass

def send(fd,b):
    buf=memoryview(b)
    while buf:
        n=os.write(fd,buf)
        if not n: raise OSError()
        buf=buf[n:]

def quiesce(uid):
    # All project processes run as this guest user. No Android PIDs are visible here.
    for _ in range(40):
        found=False
        for ent in os.scandir('/proc'):
            if not ent.name.isdigit():continue
            try:
                with open(ent.path+'/status','rb') as f: lines=f.read().splitlines()
                ids=next(x for x in lines if x.startswith(b'Uid:')).split()[1:]
                if str(uid).encode() not in ids or any(x.startswith(b'State:\tZ') for x in lines):continue
                found=True;os.kill(int(ent.name),signal.SIGKILL)
            except (ProcessLookupError,FileNotFoundError):pass
        if not found:return
        time.sleep(.045)
    raise Reject(2)

def manifest(root):
    records={};size=0;scanned=0;ignored=0
    def walk(folder,level):
        nonlocal size,scanned,ignored
        if level>24:raise Reject(3)
        for item in os.scandir(folder):
            scanned+=1
            if scanned>15000:raise Reject(3)
            st=item.stat(follow_symlinks=False); name=item.path[len(root)+1:];rel=name.encode('utf-8')
            if not 0<len(rel)<=600 or st.st_dev!=dev:raise Reject(4)
            if stat.S_ISDIR(st.st_mode):
                if item.name in ('__pycache__','.pytest_cache','.mypy_cache'):
                    ignored+=1;continue
                walk(item.path,level+1);continue
            if not stat.S_ISREG(st.st_mode) or st.st_nlink!=1 or st.st_size>1048576 or st.st_mode & 0o7111:raise Reject(4)
            size+=st.st_size
            if size>24*1024*1024 or len(records)>=3000:raise Reject(3)
            with open(item.path,'rb') as f:data=f.read()
            if b'\x00' in data:raise Reject(4)
            data.decode('utf8');records[rel]=(len(data),hashlib.sha256(data).digest(),stat.S_IMODE(st.st_mode) | (0o200 if root=="/baseline" else 0))
    dev=os.stat(root).st_dev;walk(root,0)
    return records,ignored

def check_frozen(base,final):
    def test(n):return n.split(b'/')[-1].startswith(b'test_') and n.endswith(b'.py')
    names=sorted(n for n in final if test(n))
    if not names:return 0,0
    if any(final[n]!=v for n,v in base.items() if test(n)):return 3,0
    if len(names)>12 or not any(test(n) for n in base):return 4,0
    # Recheck once on the frozen filesystem. Neither the project nor the model can supply a command.
    env=dict(PATH='/opt/codex:/usr/bin:/bin',HOME='/home/verify',CODEX_HOME='/home/verify/.codex',SHELL='/bin/bash',LANG='C.UTF-8',PYTHONDONTWRITEBYTECODE='1')
    try:
        proc=subprocess.run(['/opt/codex/codex','sandbox','--','/usr/bin/python3.12','-I','-B','-S','/verify.py',*[os.fsdecode(x) for x in names]],cwd='/workspace',env=env,user=1001,group=1001,extra_groups=[],stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=38)
        return ({72:1,73:2,74:4}.get(proc.returncode,5),len(names))
    except subprocess.TimeoutExpired:return 6,len(names)
    finally:quiesce(1001)

def export(fd,ticket):
    quiesce(1000)
    subprocess.run(['/bin/mount','-o','remount,ro,nodev,nosuid','/workspace'],check=True)
    if not os.statvfs('/workspace').f_flag & os.ST_RDONLY:raise Reject(2)
    base,_=manifest('/baseline');final,skip=manifest('/workspace')
    if not base.keys()<=final.keys():raise Reject(1)
    changed=set();size=0
    for k,(length,digest,mode) in final.items():
        if k in base and base[k][2]!=mode:raise Reject(4)
        if k in base and base[k][1]==digest:continue
        if k not in base and (length>65536 or mode not in (0o600,0o644)):raise Reject(4)
        changed.add(k);size+=length
        if size>3*1024*1024 or len(changed)>12:raise Reject(3)
    verdict,checks=check_frozen(base,final)
    if manifest('/workspace')[0]!=final:raise Reject(2)
    info=struct.pack('>BHII',verdict,checks,skip,len(final));frame=hashlib.sha256(ticket+info)
    send(fd,b'WCP1'+info)
    for k in sorted(final):
        length,digest,_=final[k];meta=struct.pack('>H',len(k))+k+struct.pack('>I',length)+digest
        frame.update(meta);send(fd,meta)
        if k in changed:send(fd,Path('/workspace',k.decode('utf8')).read_bytes())
    send(fd,b'DONE'+frame.digest())
    os.read(fd,1)  # wait for receipt so QEMU cannot truncate the last frame at poweroff

def main():
    ticket=Path('/root/seal-ticket').read_bytes();os.unlink('/root/seal-ticket')
    if len(ticket)!=32:raise Reject(8)
    fd=os.open('/dev/vport0p2',os.O_RDWR|os.O_CLOEXEC)
    send(fd,b'PKT7'+ticket)
    if os.read(fd,1)!=b'S':return
    try:export(fd,ticket)
    except Exception as error:
        send(fd,b'FAIL'+bytes([error.args[0] if isinstance(error,Reject) else 7]));os.read(fd,1)

if __name__=='__main__':main()
