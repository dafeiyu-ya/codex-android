"""ARM64 integration: real Codex + its sibling Host. Only the model is an offline SSE fixture.

Runs from a throwaway, verified APK layout. Nothing from this script enters the Android build.
"""
import base64
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class LocalModel(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        length = int(self.headers.get('Content-Length', '0'))
        if (self.path != self.server.route + '/responses' or self.headers.get('Authorization')
                or not 0 < length <= 4_194_304 or self.server.calls >= 2):
            self.send_error(400)
            return
        body = self.rfile.read(length)
        frames = json.loads(body)['input']
        self.server.calls += 1
        if self.server.calls == 1:
            assert self.server.marker.encode() not in body
            # Codex must start its real JS host which must in turn delegate the named tool.
            item = dict(type='custom_tool_call', id='cell', call_id='local', name='exec',
                        input=('text(JSON.stringify(await tools.pocket_read_sample({})));'
                               'text(JSON.stringify(await tools.pocket_read({path:"calc.py"})));'
                               'text(JSON.stringify(await tools.pocket_propose_edit({path:"calc.py",oldText:"a-b",newText:"a+b"})));'), status='completed')
        else:
            output = frames[-1]
            assert output['type'] == 'custom_tool_call_output' and output['call_id'] == 'local'
            result = json.dumps(output['output'])
            if 'host executable was not found' in result:
                self.server.problem = 'missing code-mode host'
            match = re.search(r'POCKET-[0-9a-f]{16}', result)
            value = match.group() if match else 'missing tool result'
            self.server.returned = value == self.server.marker and 'pending-review' in result and 'return a-b' in result
            item = dict(type='message', id='reply', role='assistant', status='completed',
                        content=[dict(type='output_text', text=value)])
        response = dict(id='r' + str(self.server.calls), object='response')
        events = [dict(type='response.created', response=dict(response, status='in_progress')),
                  dict(type='response.output_item.done', output_index=0, item=item),
                  dict(type='response.completed', response=dict(response, status='completed', output=[]))]
        payload = ''.join('event: ' + event['type'] + '\ndata: ' + json.dumps(event) + '\n\n'
                          for event in events).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def run(binary, home, server):
    work, profile, tmp = home/'demo', home/'profile', home/'tmp'
    for directory in (work, profile, tmp):
        directory.mkdir()
    path = work/'check.txt'
    server.marker = 'POCKET-' + secrets.token_hex(8)
    path.write_text(server.marker)
    project_file=work/'calc.py'
    project_file.write_text('def add(a,b): return a-b')
    server.route = '/' + secrets.token_hex(16)
    server.calls, server.returned, server.problem = 0, False, 'no verified tool response'
    # Only this isolated profile uses a local provider and requests a deterministic Code Mode turn.
    (profile/'config.toml').write_text(f'''model="gpt-6-luna"
model_provider="test"
[model_providers.test]
name="Local integration fixture"
base_url="http://127.0.0.1:{server.server_port}{server.route}"
wire_api="responses"
requires_openai_auth=false
request_max_retries=0
stream_max_retries=0
[features]
code_mode_only=true
[analytics]
enabled=false
''')
    env = dict(HOME=str(home), CODEX_HOME=str(profile), TMPDIR=str(tmp), PATH='/usr/bin:/bin',
               SHELL='/bin/sh', LANG='C.UTF-8')
    p = subprocess.Popen([binary, 'app-server', '--stdio'], cwd=work, env=env, text=True,
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

    def write(frame):
        print(json.dumps(frame), file=p.stdin, flush=True)

    def rpc(method, params, rid):
        write(dict(id=rid, method=method, params=params))
        for line in p.stdout:
            resp = json.loads(line)
            if 'method' not in resp and resp.get('id') == rid:
                if 'error' in resp: raise AssertionError((method,resp['error'].get('code')))
                return resp['result']
            if 'id' in resp:
                raise AssertionError('unexpected nested RPC')
        raise AssertionError('CLI exited during ' + method)

    try:
        rpc('initialize', dict(clientInfo=dict(name='pocket_test', version='1'),
                               capabilities=dict(experimentalApi=True)), 1)
        write(dict(method='initialized', params={}))
        spec = dict(type='function', name='pocket_read_sample', description='Read temporary local test file.',
                    deferLoading=False, inputSchema=dict(type='object', properties={}, required=[], additionalProperties=False))
        def tool(name, fields):
            return dict(type='function',name=name,description='Test document adapter.',deferLoading=False,
                        inputSchema=dict(type='object',properties={key:dict(type='string') for key in fields},required=fields,additionalProperties=False))
        docs=[tool('pocket_list',['path']),tool('pocket_read',['path']),tool('pocket_propose_edit',['path','oldText','newText']),tool('pocket_propose_create',['path','content'])]
        thread = rpc('thread/start', dict(cwd=str(work), ephemeral=False, sandbox='read-only',
                     approvalsReviewer='user', approvalPolicy='on-request', dynamicTools=[spec,*docs],
                     config=dict(features=dict(shell_tool=False, unified_exec=False))), 2)
        assert thread['modelProvider'] == 'test'
        assert thread['sandbox']['type'] == 'readOnly' and not thread['sandbox']['networkAccess']
        tid = thread['thread']['id']
        turn = rpc('turn/start', dict(threadId=tid, input=[dict(type='text', text='Call pocket_read_sample.')]), 3)['turn']['id']
        called=[];matched=completed=False
        for line in p.stdout:
            frame = json.loads(line)
            method, q = frame.get('method'), frame.get('params', {})
            if method == 'item/tool/call':
                assert q['threadId']==tid and q['turnId']==turn and not q.get('namespace')
                called.append(q['tool'])
                if q['tool']=='pocket_read_sample':
                    assert q['arguments']=={}
                    data=rpc('fs/readFile',dict(path=str(path)),4)
                    read=base64.b64decode(data['dataBase64'],validate=True).decode()
                    assert read==server.marker
                elif q['tool']=='pocket_read':
                    assert q['arguments']==dict(path='calc.py')
                    read=project_file.read_text()
                else:
                    assert q['tool']=='pocket_propose_edit' and q['arguments']==dict(path='calc.py',oldText='a-b',newText='a+b')
                    read='pending-review'
                write(dict(id=frame['id'], result=dict(success=True, contentItems=[dict(type='inputText', text=read)])))
            elif 'id' in frame:
                raise AssertionError('unexpected server request')
            elif method == 'item/completed' and q['item']['type'] == 'agentMessage':
                matched = q['item']['text'] == server.marker
            elif method == 'turn/completed':
                completed = q['turn']['status'] == 'completed'
                break
        assert called==['pocket_read_sample','pocket_read','pocket_propose_edit'] and completed and server.returned and matched,server.problem
        assert project_file.read_text()=='def add(a,b): return a-b'
        print('PASS: real Host delegated document read and edit proposal; no write during agent turn')
        assert not thread['thread']['ephemeral']
        rpc('thread/unsubscribe',dict(threadId=tid),5)
        restored=rpc('thread/resume',dict(threadId=tid,cwd=str(work),excludeTurns=True,
            sandbox='read-only',approvalPolicy='on-request',approvalsReviewer='user',
            config=dict(features=dict(shell_tool=False,unified_exec=False))),6)
        assert restored['thread']['id']==tid and not restored['thread']['ephemeral']
        assert restored['sandbox']['type']=='readOnly' and not restored['sandbox']['networkAccess']
        assert restored['cwd']==str(work) and restored['approvalsReviewer']=='user'
        print('PASS: thread/unsubscribe → thread/resume: same thread, private workspace and policy')
        print('PASS: real CLI → sibling Code Mode Host → item/tool/call → fs/readFile → result (model: local fixture)')
    finally:
        p.stdin.close()
        try:
            p.wait(timeout=5)
        except subprocess.TimeoutExpired:
            p.kill()
            p.wait()


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Run without -O')
    with tempfile.TemporaryDirectory() as folder, ThreadingHTTPServer(('127.0.0.1', 0), LocalModel) as listener:
        threading.Thread(target=listener.serve_forever, daemon=True).start()
        try:
            run(Path(sys.argv[1]).resolve(), Path(folder).resolve(), listener)
        finally:
            listener.shutdown()
