"""Isolated outbound transport check. No account, no remote target or TLS interception.
The CLI is pointed ONLY at an unresolvable .invalid test provider. The loopback stub
checks CONNECT framing and answers 502 before TLS, without forwarding any bytes.
"""
from pathlib import Path
import base64, json, secrets, socket, subprocess, sys, tempfile

with tempfile.TemporaryDirectory() as area, socket.socket(socket.AF_INET) as server:
    base=Path(area);profile=base/'config';tmp=base/'tmp';work=base/'work'
    for d in [profile,tmp,work]:d.mkdir()
    (profile/'config.toml').write_text('''model = "gpt-6-luna"
model_provider = "local_test"
[model_providers.local_test]
name="No-network CONNECT test"
base_url="https://pocket-test.invalid/v1"
requires_openai_auth=false
wire_api="responses"
request_max_retries=0
stream_max_retries=0
[analytics]
enabled=false
''')
    server.bind(('127.0.0.1',0));server.listen(2);server.settimeout(15)
    secret=secrets.token_urlsafe(32);endpoint='http://app:'+secret+'@127.0.0.1:'+str(server.getsockname()[1])
    env=dict(HTTPS_PROXY=endpoint,https_proxy=endpoint,NO_PROXY='localhost,127.0.0.1,::1',no_proxy='localhost,127.0.0.1,::1',
             HOME=str(base),TMPDIR=str(tmp),CODEX_HOME=str(profile),LANG='C.UTF-8',SHELL='/bin/sh',PATH='/usr/bin:/bin')
    p=subprocess.Popen([Path(sys.argv[1]).resolve(),'app-server','--stdio'],cwd=work,env=env,
          text=True,stderr=subprocess.DEVNULL,stdout=subprocess.PIPE,stdin=subprocess.PIPE)
    def send(method,params,rid=None):
        frame=dict(method=method,params=params)
        if rid:frame['id']=rid
        print(json.dumps(frame),file=p.stdin,flush=True)
        if rid:
            for line in p.stdout:
                msg=json.loads(line)
                if msg.get('id')==rid and 'method' not in msg:return msg['result']
            raise RuntimeError('missing response')
    try:
        send('initialize',dict(clientInfo=dict(name='pocket_test',version='1')),1);send('initialized',{})
        t=send('thread/start',dict(cwd=str(work),ephemeral=True,sandbox='read-only',approvalPolicy='on-request',approvalsReviewer='user'),2)
        assert t['modelProvider']=='local_test' and t['thread']['ephemeral']
        send('turn/start',dict(threadId=t['thread']['id'],input=[dict(type='text',text='offline')]),3)
        client,_=server.accept()
        with client:
            client.settimeout(3); header=b''
            while not header.endswith(b'\r\n\r\n'):
                chunk=client.recv(1);assert chunk and len(header)<4096;header+=chunk
            lines=header.split(b'\r\n'); assert lines[0]==b'CONNECT pocket-test.invalid:443 HTTP/1.1'
            expected=b'Basic '+base64.b64encode(('app:'+secret).encode())
            assert any(k.lower()==b'proxy-authorization' and v.strip()==expected for k,_,v in (x.partition(b':') for x in lines))
            client.sendall(b'HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n')
            print('PASS: unmodified CLI uses authenticated loopback CONNECT (test provider only; no OAuth replay)')
    finally:
        p.stdin.close()
        try:p.wait(timeout=4)
        except subprocess.TimeoutExpired:p.kill();p.wait()
