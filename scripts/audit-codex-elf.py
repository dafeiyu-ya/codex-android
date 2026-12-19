"""Read-only audit of the pinned binaries embedded in a release APK. Never executes them."""
from pathlib import Path
import argparse,hashlib,json,struct,zipfile

def audit(apk):
    pins=json.loads(Path(__file__).with_name('codex-pins.json').read_text())
    out={'codex':pins['version'],'package':Path(apk).name,'files':[]}
    with zipfile.ZipFile(apk) as z:
        for key,(_,expected) in pins['files'].items():
            name='lib/arm64-v8a/'+(key if key=='codex-code-mode-host' else 'lib'+key+'.so')
            if z.namelist().count(name)!=1:raise ValueError('Missing/duplicate: '+name)
            with z.open(name) as f:
                digest=hashlib.file_digest(f,'sha256').hexdigest()
            if digest!=expected:raise ValueError('Digest mismatch: '+key)
            with z.open(name) as f:
                hdr=f.read(64)
                if hdr[:6]!=b'\x7fELF\x02\x01':raise ValueError('Not ELF64 LE')
                kind,machine=struct.unpack_from('<HH',hdr,16)
                off=struct.unpack_from('<Q',hdr,32)[0]
                size,count=struct.unpack_from('<HH',hdr,54)
                if machine!=183 or size!=56 or not 0<count<1024 or not 64<=off<=1048576:raise ValueError('Invalid ARM64 program table')
                f.read(off-64);segments=[struct.unpack('<IIQQQQQQ',f.read(size))[0] for _ in range(count)]
            info=z.getinfo(name)
            out['files'].append({'name':key,'sha256':digest,'type':{2:'ET_EXEC',3:'ET_DYN'}.get(kind,str(kind)),
                'machine':'AArch64','PT_INTERP':3 in segments,'PT_DYNAMIC':2 in segments,
                'bytes':info.file_size,'compressed':info.compress_size})
    return out
if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('apk');args=parser.parse_args()
    print(json.dumps(audit(args.apk),indent=2))
