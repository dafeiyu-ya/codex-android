"""No online model or phone data. Drive real original CLI + Host + executor through Java's private test pipe."""
import json,threading,tempfile,subprocess,sys,os,time,zipfile,shutil
from pathlib import Path
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from sandbox_roundtrip import init

COMMANDS=[
 'pwd; id; if (echo bad >/home/user/probe/sentinel.txt) 2>/dev/null; then echo HOME_LEAK;else echo HOME_BLOCKED;fi; if (echo bad >/tmp/write-test) 2>/dev/null;then echo TMP_LEAK;else echo TMP_BLOCKED;fi; python3 -B -c "import socket;socket.socket()" 2>&1|tail -1; python3 -B test_calc.py',
 "sed -i 's/a-b/a*b/' calc.py && python3 -B test_calc.py",
 "sed -i 's/a\\*b/a+b/' calc.py && mkdir -p tests && echo 'from calc import add' >tests/test_zero.py && echo 'assert add(0, 3)==3' >>tests/test_zero.py && python3 -B test_calc.py && python3 -B -m tests.test_zero && echo BOTH_PASS",
]
class Model(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_POST(self):
        assert not self.headers.get('Authorization') and self.path=='/mock/responses'
        req=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        n=self.server.n;self.server.n+=1
        seq=self.server.commands
        if n:
            out=str(req['input'][-1].get('output'))
            assert 'LEAK' not in out,out[:290]
            for key in self.server.expected[n-1]:assert key in out,(key,out[:490])
        if n<len(seq):
            args=dict(cmd=seq[n],login=False,yield_time_ms=20000)
            item=dict(type='custom_tool_call',id='cell'+str(n),call_id='job'+str(n),name='exec',input='text(JSON.stringify(await tools.exec_command('+json.dumps(args)+')));',status='completed')
        else:item=dict(type='message',id='answer',role='assistant',status='completed',content=[dict(type='output_text',text='ready for review')])
        r=dict(id='res'+str(n),object='response');evs=[dict(type='response.created',response=dict(r,status='in_progress')),dict(type='response.output_item.done',output_index=0,item=item),dict(type='response.completed',response=dict(r,status='completed',output=[]))]
        payload=''.join('event: '+e['type']+'\ndata: '+json.dumps(e)+'\n\n' for e in evs).encode()
        self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Content-Length',str(len(payload)));self.end_headers();self.wfile.write(payload)

def run(base,s,cp):
    native=base/'native';work=base/'project';work.mkdir();profile=base/'profile';profile.mkdir()
    original='def add(a,b): return a-b\n';(work/'calc.py').write_text(original);(work/'test_calc.py').write_text('from calc import add\nassert add(2,3)==5\nassert add(-2,3)==1\n')
    (work/'.env').write_text('PRIVATE_SENTINEL');(work/'link.py').symlink_to(work/'.env')
    (profile/'config.toml').write_text(f'''model="gpt-6-luna"
model_provider="test"
[model_providers.test]
name="Loopback workcopy"
base_url="http://127.0.0.1:{s.server_port}/mock"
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
    cli=subprocess.Popen([native/'libcodex.so','app-server','--stdio'],cwd=base,env=env,text=True,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
    def send(x):print(json.dumps(x),file=cli.stdin,flush=True)
    def read():
        e=json.loads(cli.stdout.readline());m=e.get('method');p=e.get('params',{})
        if m and 'id' in e:
            send(dict(id=e['id'],result=dict(decision='decline')));raise AssertionError('unexpected request '+m)
        if m=='item/completed' and p.get('item',{}).get('type')=='commandExecution':
            codes.append(p['item']['exitCode']);turns.add((p['threadId'],p['turnId']))
        return e
    def rpc(i,m,p):
        send(dict(id=i,method=m,params=p))
        while True:
            r=read()
            if r.get('id')==i and not r.get('method'):
                if 'error' in r:raise AssertionError((m,r['error']['code']))
                return r['result']
    try:
        rpc(1,'initialize',dict(clientInfo=dict(name='pocket_test',version='1'),capabilities=dict(experimentalApi=True)));send(dict(method='initialized',params={}))
        tid='';cases=['save','stale','readonly'];
        for case in cases:
            codes=[];turns=set();s.n=0;s.commands=COMMANDS.copy();s.expected=[['AssertionError','/workspace','HOME_BLOCKED','TMP_BLOCKED','Operation not permitted'],['AssertionError'],['BOTH_PASS']]
            if case=='stale':s.commands.append("sed -i 's/a+b/a-b/' calc.py; echo CHANGED_AGAIN");s.expected.append(['CHANGED_AGAIN'])
            if case=='readonly':s.commands=["if (echo bad >calc.py) 2>/dev/null;then echo WRITE_LEAK;else echo WRITE_BLOCKED;fi; cat calc.py"];s.expected=[['WRITE_BLOCKED','a-b']]
            args=['java','-cp',cp,'ai.codexia.'+('VmFixture' if case=='readonly' else 'WorkCopyFixture'),base,tid]
            vm=subprocess.Popen(args,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
            try:
                a=json.loads(vm.stdout.readline());reg=a['registration'];rpc(2,'environment/add',reg);params={'environmentId':reg['environmentId']}
                for i in range(60):
                    if rpc(3,'environment/status',params)['status']=='ready':break
                    time.sleep(.25)
                assert rpc(4,'environment/info',params)['cwd']=='file:///workspace'
                opts=a.get('thread') or dict(threadId=tid,cwd=str(base/'disk/control'),excludeTurns=True,sandbox='read-only',approvalPolicy='on-request',approvalsReviewer='user',config=dict(features=dict(shell_tool=True,unified_exec=True)))
                r=rpc(5,'thread/resume' if tid else 'thread/start',opts)
                if not tid:
                    assert r['sandbox']==a['policy'] and r['thread']['environments']==a['selected'],(r['sandbox'],r['thread']['environments'])
                else:assert r['thread']['id']==tid and r['sandbox']['type']=='readOnly' and not r['sandbox']['networkAccess'],r['sandbox']
                assert r['cwd']==str(base/'disk/control') and r['approvalsReviewer']=='user' and r['approvalPolicy']=='on-request'
                tid=r['thread']['id'];args=dict(threadId=tid,environments=a['selected'],input=[dict(type='text',text='Repair addition and test it.')]);
                if 'policy'in a:args['sandboxPolicy']=a['policy']
                turn=rpc(6,'turn/start',args)['turn']['id']
                while True:
                    event=read()
                    if event.get('method')=='turn/completed':assert event['params']['turn']['status']=='completed';break
                assert turns=={(tid,turn)} and s.n==len(s.commands)+1,(turns,s.n)
                assert (work/'calc.py').read_text()==original and not (work/'tests').exists()
                if case!='readonly':
                    print(tid+':'+turn,file=vm.stdin,flush=True);report=json.loads(vm.stdout.readline());print('frozen',case,codes,report)
                    assert codes[:3]==[1,1,0] and report['checks']==2
                    if case=='save':
                        assert report['changes']==2 and report['status']==1
                        print('apply',file=vm.stdin,flush=True);assert vm.stdout.readline().strip()=='undo-ok'
                    else:assert report['status']==2
                assert (work/'calc.py').read_text()==original and not (work/'tests').exists()
                print('PASS',case,'same-turn commands:',codes,'real files unchanged after reject or undo')
            finally:
                vm.stdin.close();assert vm.wait(10)==0
            rpc(7,'thread/unsubscribe',dict(threadId=tid))
    finally:
        cli.stdin.close();cli.wait(10)
if __name__=='__main__':
    if not __debug__:raise RuntimeError('assertions required')
    with tempfile.TemporaryDirectory() as d,ThreadingHTTPServer(('127.0.0.1',0),Model) as srv:
        base=Path(d).resolve();init(base,Path(sys.argv[1]));threading.Thread(target=srv.serve_forever,daemon=True).start()
        try:run(base,srv,sys.argv[2])
        finally:srv.shutdown()
