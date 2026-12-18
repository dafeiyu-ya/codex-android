"""Offline ARM64 acceptance for the guest. Host QEMU is Ubuntu's native build; on APK it's Termux's bionic build."""
import hashlib, json, subprocess, shutil, socket, sys, tempfile, threading, time, secrets, zipfile, os, shlex
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

class Fixture(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_POST(self):
        assert self.path=='/mock/responses' and not self.headers.get('Authorization')
        count=self.server.calls; self.server.calls+=1
        req=json.loads(self.rfile.read(int(self.headers['content-length'])))
        if count%2==0:
            cmd='''pwd; id; cat README.txt; grep ^Seccomp /proc/self/status; if (echo bad >README.txt) 2>/dev/null; then echo WRITE_LEAK; else echo WRITE_BLOCKED; fi; if (echo bad >/home/user/probe/sentinel.txt) 2>/dev/null; then echo WRITE_LEAK; else echo HOME_BLOCKED; fi; python3 -c 'import socket;socket.socket()' 2>&1 | tail -1; rg --version | head -1; git --version; python3 -B tests/main.py; if test -e .env || test -e hidden-link.py || test -e credentials.json;then echo SECRET_LEAK;fi'''
            args=dict(cmd=cmd,login=False,yield_time_ms=15000)
            item=dict(type='custom_tool_call',id='cell'+str(count),call_id='job'+str(count),name='exec',input='text(JSON.stringify(await tools.exec_command('+json.dumps(args)+')));',status='completed')
        else:
            text=str(req['input'][-1].get('output',''))
            for key in [self.server.marker,'/workspace','uid=1000','Seccomp','WRITE_BLOCKED','HOME_BLOCKED','Operation not permitted','git version','ripgrep','PY_OK']:
                if key not in text:raise AssertionError(('missing',key[:12],text[:700]))
            assert 'LEAK' not in text and 'PRIVATE_SENTINEL' not in text
            item=dict(type='message',id='reply'+str(count),role='assistant',status='completed',content=[dict(type='output_text',text='ok')])
        response=dict(id='r'+str(count),object='response')
        events=[dict(type='response.created',response=dict(response,status='in_progress')),dict(type='response.output_item.done',output_index=0,item=item),dict(type='response.completed',response=dict(response,status='completed',output=[]))]
        payload=''.join('event: '+e['type']+'\ndata: '+json.dumps(e)+'\n\n' for e in events).encode()
        self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Content-Length',str(len(payload)));self.end_headers();self.wfile.write(payload)

def init(base,src):
    host=Path(os.environ.get('VMHOST','cache/sbox/vmhost')).resolve()
    runner=host/'usr/bin/qemu-system-aarch64'
    lib=base/'native';lib.mkdir();assets=base/'assets';assets.mkdir();(assets/'linuxvm').mkdir()
    with zipfile.ZipFile(src) if src.is_file() else open(os.devnull) as z:
        for name in ['linuxvm.json','linuxvm/kernel.gz','linuxvm/tools.img','linuxvm/base.cpio']:
            if src.is_file():(assets/name).write_bytes(z.read('assets/'+name))
            else:shutil.copyfile(src/'assets'/name,assets/name)
        for name in ('libcodex.so','libbwrap.so','codex-code-mode-host'):
            if src.is_file():
                with z.open('lib/arm64-v8a/'+name) as f,open(lib/name,'wb')as out:shutil.copyfileobj(f,out,1<<20)
            else:shutil.copyfile(Path('out/work')/dict(zip(['libcodex.so','libbwrap.so','codex-code-mode-host'],['codex','bwrap','codex-code-mode-host']))[name],lib/name)
            (lib/name).chmod(0o755)
    manifest=json.loads((assets/'linuxvm.json').read_text());sh=lib/'libpocketvm.so'
    sh.write_text('#!/bin/sh\nexport LD_LIBRARY_PATH='+shlex.quote(str(host/'usr/lib/aarch64-linux-gnu')+':'+str(host/'lib/aarch64-linux-gnu'))+'\nexec '+shlex.quote(str(runner))+' "$@"\n');sh.chmod(0o755)
    manifest['libs']={'qemu-system-aarch64':dict(file=sh.name,sha256=hashlib.sha256(sh.read_bytes()).hexdigest())}
    (assets/'linuxvm.json').write_text(json.dumps(manifest));(lib/'bwrap').symlink_to('libbwrap.so')

def run(base,server,cp):
    native=base/'native';work=base/'project';work.mkdir();profile=base/'profile';profile.mkdir();server.calls=0
    (work/'tests').mkdir();(work/'tests/main.py').write_text('import unittest\nassert 1+1==2\nprint("PY_OK")\n')
    for name in ('.env','credentials.json'):(work/name).write_text('PRIVATE_SENTINEL')
    (work/'hidden-link.py').symlink_to(work/'.env')
    (profile/'config.toml').write_text(f'''model="gpt-6-luna"
model_provider="test"
[model_providers.test]
name="Loopback sandbox test"
base_url="http://127.0.0.1:{server.server_port}/mock"
wire_api="responses"
requires_openai_auth=false
request_max_retries=0
stream_max_retries=0
[features]
code_mode_only=true
[analytics]
enabled=false
''')
    env=dict(HOME=str(base),CODEX_HOME=str(profile),PATH=str(native)+':/usr/bin:/bin',SHELL='/bin/sh',TMPDIR=str(base),LANG='C.UTF-8')
    cli=subprocess.Popen([native/'libcodex.so','app-server','--stdio'],env=env,cwd=work,text=True,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
    def send(o): print(json.dumps(o),file=cli.stdin,flush=True)
    def read():
        f=json.loads(cli.stdout.readline());p=f.get('params',{})
        if f.get('method')=='item/completed' and p['item']['type']=='commandExecution':
            print('command status:',p['item']['status'],'exit:',p['item'].get('exitCode'))
        if f.get('method') and 'id'in f:send(dict(id=f['id'],result=dict(decision='decline')));raise AssertionError('unexpected request: '+f['method'])
        return f
    def rpc(n,m,p):
        send(dict(id=n,method=m,params=p))
        while True:
            f=read()
            if f.get('id')==n and not f.get('method'):
                assert 'result'in f,(m,f.get('error',{}).get('code'))
                return f['result']
    try:
        rpc(1,'initialize',dict(capabilities=dict(experimentalApi=True),clientInfo=dict(name='pocket_test',version='1')));send(dict(method='initialized',params={}))
        tid=None
        for n in range(2):
            server.marker='RANDOM-'+secrets.token_hex(5);(work/'README.txt').write_text(server.marker+'\n')
            vm=subprocess.Popen(['java','-cp',cp,'ai.codexia.VmFixture',base],env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
            try:
                assets=json.loads(vm.stdout.readline());reg=assets['registration'];port=urlparse(reg['execServerUrl']).port
                with socket.create_connection(('127.0.0.1',port)) as bad:
                    bad.sendall(b'GET / HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer wrong\r\n\r\n');assert not bad.recv(1)
                rpc(8,'environment/add',reg);target=dict(environmentId=reg['environmentId'])
                for _ in range(55):
                    st=rpc(9,'environment/status',target)['status']
                    if st=='ready':break
                    time.sleep(.23)
                assert st=='ready',st
                info=rpc(10,'environment/info',target);assert info['cwd']=='file:///workspace' and info['shell']['path']=='/bin/bash'
                opts=dict(cwd=str(work),sandbox='read-only',approvalPolicy='on-request',approvalsReviewer='user',developerInstructions=assets['guide'],config=dict(features=dict(shell_tool=True,unified_exec=True)))
                if not tid:r=rpc(11,'thread/start',dict(opts,ephemeral=False,dynamicTools=assets['tools'],environments=[dict(environmentId='local',cwd=str(work))]))
                else:r=rpc(12,'thread/resume',dict(opts,threadId=tid,excludeTurns=True));assert r['thread']['id']==tid
                assert r['sandbox']['type']=='readOnly' and not r['sandbox']['networkAccess'] and r['cwd']==str(work)
                tid=r['thread']['id'];rpc(13,'turn/start',dict(threadId=tid,environments=assets['selected'],input=[dict(type='text',text='Run an offline command.')]))
                while True:
                    f=read()
                    if f.get('method')=='turn/completed':assert f['params']['turn']['status']=='completed';break
                assert server.calls==2*n+2
                assert (work/'README.txt').read_text().strip()==server.marker
                print('PASS actual VM turn',n+1,': project snapshot, Bash, Python, rg, Git; write denied, socket denied, secrets excluded')
            finally:
                vm.stdin.close();rc=vm.wait(timeout=8);assert rc==0
            rpc(14,'thread/unsubscribe',dict(threadId=tid))
    finally:cli.stdin.close();cli.wait(8)
if __name__=='__main__':
    if not __debug__:raise RuntimeError('assertions required')
    with tempfile.TemporaryDirectory() as d,ThreadingHTTPServer(('127.0.0.1',0),Fixture) as server:
        base=Path(d).resolve();init(base,Path(sys.argv[1]));threading.Thread(target=server.serve_forever,daemon=True).start()
        try:run(base,server,sys.argv[2])
        finally:server.shutdown()
