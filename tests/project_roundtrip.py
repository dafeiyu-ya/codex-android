"""Independent throwaway profile, original CLI/Host and production Java document bridge. No actual account."""
import json,threading,tempfile,subprocess,sys,os,secrets
from pathlib import Path
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
class Offline(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_POST(self):
        assert self.path=='/'+self.server.route+'/responses' and not self.headers.get('Authorization')
        req=json.loads(self.rfile.read(int(self.headers.get('Content-Length','0'))))
        n=self.server.n;self.server.n+=1
        assert n<4
        if n%2==0:
            calls=['pocket_tree({path:"."})','pocket_search({path:".",query:"return"})','pocket_read_lines({path:"calc.py",startLine:1,endLine:1})',
              'pocket_propose_edit({path:"calc.py",oldText:"a-b",newText:"a+b"})',
              'pocket_propose_create({path:"tests/unit/check.py",content:"assert add(1,2)==3"})','pocket_review({})'] if n==0 else ['pocket_read({path:"calc.py"})','pocket_read({path:"tests/unit/check.py"})']
            code=''.join('text(JSON.stringify(await tools.'+f+'));' for f in calls)
            item=dict(type='custom_tool_call',id='cell'+str(n),call_id='local'+str(n),name='exec',input=code,status='completed')
        else:
            output=json.dumps(req['input'][-1].get('output'))
            if n==1:assert 'Saved with user authorization: 2 file(s).' in output and 'a-b' in output,output[:400]
            if n==3:assert 'return a+b' in output and 'assert add(1,2)==3' in output,output[:400]
            item=dict(type='message',id='reply'+str(n),role='assistant',status='completed',content=[dict(type='output_text',text='ok')])
        response=dict(id='r'+str(n),object='response')
        events=[dict(type='response.created',response=dict(response,status='in_progress')),dict(type='response.output_item.done',output_index=0,item=item),dict(type='response.completed',response=dict(response,status='completed',output=[]))]
        payload=''.join('event: '+e['type']+'\ndata: '+json.dumps(e)+'\n\n' for e in events).encode()
        self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Content-Length',str(len(payload)));self.end_headers();self.wfile.write(payload)

def test(home,server):
    work=home/'demo';profile=home/'profile';tmp=home/'tmp'
    for d in (work,profile,tmp):d.mkdir()
    (work/'calc.py').write_text('def add(a,b): return a-b')
    server.n=0;server.route=secrets.token_hex(10)
    (profile/'config.toml').write_text(f'''model="gpt-6-luna"
model_provider="test"
[model_providers.test]
name="Local fixture"
base_url="http://127.0.0.1:{server.server_port}/{server.route}"
wire_api="responses"
requires_openai_auth=false
request_max_retries=0
stream_max_retries=0
[features]
code_mode_only=true
[analytics]
enabled=false
''')
    env=dict(HOME=str(home),CODEX_HOME=str(profile),TMPDIR=str(tmp),PATH='/usr/bin:/bin',SHELL='/bin/sh',LANG='C.UTF-8')
    cli=subprocess.Popen([str(Path(sys.argv[1]).resolve()),'app-server','--stdio'],cwd=work,env=env,text=True,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
    user=subprocess.Popen(['java','-cp',sys.argv[2],'ai.codexia.ProjectProtocol',work],text=True,stdin=subprocess.PIPE,stdout=subprocess.PIPE,env=env)
    def read():
        for line in cli.stdout:
            event=json.loads(line)
            if 'method' in event and 'id' in event:
                assert event['method']=='item/tool/call',event['method']
                print(line.strip(),file=user.stdin,flush=True);resp=json.loads(user.stdout.readline());assert resp['result']['success'],resp
                print(json.dumps(resp),file=cli.stdin,flush=True);continue
            return event
        raise AssertionError('server disconnected')
    def rpc(i,m,p):
        print(json.dumps(dict(id=i,method=m,params=p)),file=cli.stdin,flush=True)
        while True:
            ev=read()
            if ev.get('id')==i:
                assert 'result'in ev,ev
                return ev['result']
    try:
        rpc(1,'initialize',dict(clientInfo=dict(name='pocket_test',version='1'),capabilities=dict(experimentalApi=True)))
        print('{"method":"initialized","params":{}}',file=cli.stdin,flush=True)
        spec=json.loads(user.stdout.readline());options=dict(cwd=str(work),sandbox='read-only',approvalsReviewer='user',approvalPolicy='on-request',config=dict(features=dict(shell_tool=False,unified_exec=False)),developerInstructions=spec['developerInstructions'])
        tid=None
        for i in (0,1):
            if not i:r=rpc(2,'thread/start',dict(options,ephemeral=False,dynamicTools=spec['dynamicTools']))
            else:r=rpc(7,'thread/resume',dict(options,threadId=tid,excludeTurns=True))
            if tid:assert r['thread']['id']==tid
            tid=r['thread']['id'];assert r['sandbox']['type']=='readOnly' and not r['sandbox']['networkAccess']
            turn=rpc(3+i,'turn/start',dict(threadId=tid,input=[dict(type='text',text='Check the implementation.' if i else 'Fix add and add a test.')]))['turn']['id']
            while True:
                frame=read()
                if frame.get('method')=='turn/completed':
                    result=frame['params']['turn'];assert result['id']==turn and result['status']=='completed',result.get('status');break
            rpc(8+i,'thread/unsubscribe',dict(threadId=tid));print('finish',file=user.stdin,flush=True)
        assert server.n==4 and (work/'calc.py').read_text().endswith('a+b') and (work/'tests/unit/check.py').is_file()
        print('PASS real Codex + Host → Java source tree, search, lines, 2-file consent/save → CLI result → same-thread resume and read-back')
    finally:
        for p in (user,cli):
            p.stdin.close()
            try:p.wait(timeout=4)
            except subprocess.TimeoutExpired:p.kill();p.wait()
if __name__=='__main__':
    if not __debug__:raise RuntimeError('Assertions required')
    with tempfile.TemporaryDirectory() as folder,ThreadingHTTPServer(('127.0.0.1',0),Offline) as server:
        threading.Thread(target=server.serve_forever,daemon=True).start()
        try:test(Path(folder).resolve(),server)
        finally:server.shutdown()
