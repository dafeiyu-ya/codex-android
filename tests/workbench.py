"""Run the staged gateway, original signature + SSE contracts and local data routes in a clean directory."""
import hashlib,hmac,os,json,socket,tempfile,subprocess,time,secrets,http.client,sys,shutil,zipfile
from pathlib import Path
from urllib.parse import quote

def mac(k,m):return hmac.new(k.encode(),m.encode(),hashlib.sha256).hexdigest()
with tempfile.TemporaryDirectory() as folder:
    data=Path(folder);home=data/'files/home'; workspace=home/'workspace';workspace.mkdir(parents=True);app=data/'files/app'
    if len(sys.argv)>1:
        with zipfile.ZipFile(sys.argv[1]) as z:
            for entry in z.namelist():
                if not entry.startswith('assets/app/') or entry.endswith('/'):continue
                f=app/entry[11:];assert f.resolve().is_relative_to(app)
                f.parent.mkdir(exist_ok=True,parents=True);f.write_bytes(z.read(entry))
    else:shutil.copytree('out/work/assets/app',app)
    bind='127.0.0.1'
    with socket.socket() as sock:
        sock.bind((bind,0));port=sock.getsockname()[1]
    env=dict(CCAPP_COMP_TARGET_PKG='ai.codexia',POCKET_FIXTURE='1',PATH=os.environ['PATH'],HOME=str(home),CCAPP_HOME=str(home),CCAPP_WORKSPACE=str(workspace),CCAPP_UI_HOST=bind,
             CCAPP_DATA_DIR=str(data),CCAPP_PREFIX=str(data/'files/usr'),CCAPP_RUNTIME=str(data/'files'),CCAPP_SPAWN_KEY='stdin',
             CCAPP_FILES_SHA=hashlib.sha256((app/'FILES').read_bytes()).hexdigest())
    p=subprocess.Popen(['node','--input-type=module','-e',(app/'boot.mjs').read_text(),str(app),str(port)],cwd=app,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
    def write(m):print(m if isinstance(m,str) else json.dumps(m),file=p.stdin,flush=True)
    def recv():
        for line in p.stdout:
            if line.startswith('@pocket '):return json.loads(line[8:])
        raise RuntimeError('gateway exited')
    def connect():return http.client.HTTPConnection(bind,port,timeout=6)
    def sha(b):return hashlib.sha256(b).hexdigest()
    def api(url,body=None,method=None,expect=200):
        method=method or ('POST' if body is not None else 'GET');c=connect();b=(body if isinstance(body,bytes) else json.dumps(body).encode()) if body is not None else b''
        ts=str(int(time.time()*1000));nonce=secrets.token_hex(16);digest=sha(b)
        sig=mac(token,':'.join(['sig2',boot,bind,method,ts,nonce,digest,url]));headers={'X-CC-Sig':ts+'.'+nonce+'.'+sig,'X-CC-Body':digest,'X-CC-Lang':'zh'}
        c.request(method,url,b if body is not None else None,headers);r=c.getresponse()
        if (url.startswith('/api/native/events') or url.endswith('/stream')) and r.status==200:return c,r
        raw=r.read();c.close();assert r.status==expect,(url,r.status,raw[:180]);return json.loads(raw)
    def frame():
        while True:
            raw=stream.readline();assert raw
            if raw.startswith(b'data: '):return json.loads(raw[6:])
    try:
        key=secrets.token_hex(32);write(key);assert recv()['op']=='ready'
        token=(home/'.gateway-token').read_text().strip();n=secrets.token_hex(16)
        c=connect();c.request('GET','/__proof?n='+n);boot,proof=c.getresponse().read().decode().strip().split();c.close();assert proof==mac(mac(token,'spawn:'+key),f'proof:{n}:{boot}:{bind}')
        c=connect();c.request('GET','/api/sessions');assert c.getresponse().status==403;c.close()
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True,model='test',documents=True,models=[dict(id='test',name='test',efforts=['low']),dict(id='other',name='Other',efforts=['high'])]));time.sleep(.08)
        assert api('/api/login/status')['loggedIn'];assert api('/api/status')['keyMode']=='login'
        assert api('/api/sessions')['workspace']==str(workspace)
        assert api('/api/ui',dict(navPins=['sessions','projects']))['navPins']==['sessions','projects']
        print('PASS gateway boot, proof, signed requests, rejection, UI preferences')
        if os.environ.get('TEST_DEVKIT')=='1':
            from DevkitRoundtrip import roundtrip
            roundtrip(data,app,api)
        assert api('/api/app/upd_status')['items'][1]['id']=='devkit'
        assert 'pocket_read' in api('/api/capabilities')['tools']
        assert api('/api/storage')['ok'] and api('/api/energy?view=day')['ok']
        assert api('/api/reconcile?run=1')['ok'] and api('/api/ledger')['ok']
        assert api('/api/settings',dict(autoCompactWindow=120000,model='other',effort='high'))['ok']
        assert api('/api/models')['current']=='other' and api('/api/models')['effort']=='high'
        api('/api/settings',dict(model='unknown'),expect=400)
        assert api('/api/safe-mode',dict(on=True))['safeMode']
        assert not api('/api/safe-mode',dict(on=False))['safeMode']
        assert api('/api/files')['path']==str(workspace)
        api('/api/files?path='+quote(str(home)),expect=403)
        project=api('/api/projects',dict(name='本机项目',mode='new',instr='readme'))['project']
        assert Path(project['path'],'AGENTS.md').read_text().strip()=='readme'
        target=Path(project['path'],'test.txt');url=quote(str(target),safe='');f=api('/api/file/new?path='+url,{})
        assert api('/api/file/save?path='+url+'&mtime='+str(f['mtime']),b'new text')['ok'];assert target.read_text()=='new text'
        api('/api/file/save?path='+url+'&mtime=1',b'outdated',expect=409)
        assert target.read_text()=='new text'
        # Third-party credentials, real projects and the Android Shell are not used in this test.
        api('/api/git/status?dir='+quote(str(home)),expect=403)
        repo=api('/api/git/init',dict(dir=project['path']))
        assert repo['ok'] and Path(project['path'],'.git').is_dir()
        git=api('/api/git/status?dir='+quote(project['path']))
        assert git.get('root')==project['path'] and len(git['files'])>=1,git
        arc=Path(project['path'])/'read.zip'
        with zipfile.ZipFile(arc,'w') as z:z.writestr('document.txt','hello')
        assert api('/api/arc/list',dict(path=str(arc)))['count']==1
        assert api('/api/term/list')['available']
        term=api('/api/term/new',dict(cwd=project['path'],cols=90,rows=32))['term']['id']
        assert api('/api/term/'+term+'/resize',dict(cols=80,rows=26))['ok']
        assert api('/api/term/'+term+'/in',b'echo WORKBENCH_PTY_TEST\n')['ok']
        time.sleep(.6)
        assert api('/api/term/list')['terms'][0]['alive']
        tc,stream=api('/api/term/'+term+'/stream');content=frame()['data']
        while 'WORKBENCH_PTY_TEST' not in content:content+=str(frame())
        stream.close();tc.close()
        assert api('/api/term/'+term+'/kill',{})['ok']
        print('PASS Git init/status, private path denial, ZIP directory and PTY API')
        print('PASS original project creation, editor save, conflict rejection, private path block')
        client,stream=api('/api/native/events');assert frame()['type']=='hello';assert frame()['type']=='sync'
        api('/api/chat',dict(message='secret',attachments=[str(home/'.gateway-token')]),expect=400)
        body=dict(message='hello',projectId=project['id'],idem='test-1',cid='t1',attachments=[str(target)])
        rid=api('/api/chat',body)['id'];cmd=recv();assert cmd['id']==rid and cmd['cwd']==project['path'] and cmd['attachments']==[str(target)];sid=cmd['sid']
        assert cmd['model']=='other' and cmd['effort']=='high' and cmd['autoCompactWindow']==120000
        assert api('/api/chat',body)['duplicate'];write(dict(op='thread',id=rid,thread='t'*32,model='test'))
        write(dict(op='delta',id=rid,text='## Title\n\n中文 **test**\n\n```js\nconst x=1;\n```'))
        counts=dict(inputTokens=10,outputTokens=6,cachedInputTokens=3,totalTokens=16)
        for repeat in range(2):write(dict(op='tokens',id=rid,total=counts,last=counts,window=100000))
        time.sleep(.13);live=api('/api/native/session/'+sid);assert live['blocks'] and live['liveRunId']==rid
        write(dict(op='end',id=rid,note='校验通过'));evs=[]
        for _ in range(40):
            ev=frame();evs.append(ev)
            if ev['type']=='run_end':break
        assert 'patch_blocks' in [e['type'] for e in evs] and 'session_created' in [e['type'] for e in evs]
        stream.close();client.close();time.sleep(.05)
        page=api('/api/native/session/'+sid);assert not page['liveRunId'];assert '中文' in str(page['blocks']);assert 'code' in str(page['blocks']);assert 'Codex' in str(page['blocks'])
        assert api('/api/sessions')['sessions'][0]['id']==sid
        stats=next(iter(api('/api/usage')['quarters'].values()))
        assert stats['i']==10 and stats['o']==6 and stats['c']==3 and stats['m']==1
        assert page['lastRunOutputTokens']==6 and page['contextWindow']==100000
        print('PASS: duplicate Codex token events counted once, session context restored')
        assert api('/api/sessions/search?q=Title')['results'][0]['id']==sid
        bm=api('/api/bookmarks',dict(session=sid,role='assistant',head='## Title',para=0,excerpt='Title'))['item']
        assert api('/api/bookmarks')['items'][0]['id']==bm['id']
        assert api('/api/bookmarks/del',dict(ids=[bm['id']]))['removed']==1
        assert api('/api/session/'+sid+'/rename',dict(title='renamed'))['ok']
        assert api('/api/sessions')['sessions'][0]['title']=='renamed'
        assert api('/api/models')['provider']=='codex'
        rid=api('/api/chat',dict(message='follow up',sessionId=sid))['id'];assert recv()['thread']=='t'*32
        api('/api/abort',dict(id=rid));assert recv()['op']=='stop';write(dict(op='end',id=rid,aborted=True));time.sleep(.06)
        if os.environ.get('FRAME_OUT'):Path(os.environ['FRAME_OUT']).write_text('\n'.join(json.dumps(v) for v in [page,*evs])+'\n')
        write(dict(op='identity',scope='b'*64,ready=True,loggedIn=True));time.sleep(.06);assert not api('/api/sessions')['sessions'];api('/api/native/session/'+sid,expect=404)
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True));time.sleep(.06)
        assert api('/api/sessions')['sessions'][0]['title']=='renamed'
        assert api('/api/sched')['allowLogin'] is False
        freq={'kind':'cron','cron':'0 11 * * 1-5'}
        assert len(api('/api/sched/preview',dict(freq=freq))['next'])==2
        t=api('/api/sched',dict(name='test',prompt='local fixture',freq=freq,perm='ro'))['task']
        target='/api/sched/'+t['id']
        api(target+'/run',{},expect=409)
        api('/api/sched/allow-login',dict(on=True),method='PUT')
        taskrun=api(target+'/run',dict(trial=True))['id']; cmd=recv();assert cmd['id']==taskrun and cmd['scheduled']
        write(dict(op='end',id=taskrun));time.sleep(.06)
        assert api(target)['runs'][0]['st']=='ok'
        assert api(target+'/pause',dict(mode='1d'))['task']['pausedUntil']>0
        assert not api('/api/sched/allow-login',dict(on=False),method='PUT')['allowLogin']
        api(target,method='DELETE');assert not api('/api/sched')['tasks']
        print('PASS scheduler: opt-in, cron, trial dispatch, record, pause, revocation and removal')
        print('PASS native SSE, live + final Markdown, idempotency, abort, session search, bookmarks, account-scoped history reload')
        import concurrent.futures
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True,model='other',documents=True,models=[dict(id='other',name='Other',efforts=['high'])]));time.sleep(.06)
        assert api('/api/settings',dict(maxParallel=2))['maxParallel']==2
        api('/api/settings',dict(maxParallel=5),expect=400)
        assert api('/api/projects/'+project['id'],dict(model='other',effort='high'),method='PATCH')['project']['effort']=='high'
        assert api('/api/perm/mode',dict(mode='turnRead'))['mode']=='turnRead'
        assert api('/api/settings')['permissionMode']=='turnRead'
        api('/api/perm/mode',dict(mode='bypassPermissions'),expect=400)
        assert api('/api/projects/'+project['id'],dict(perm='plan'),method='PATCH')['ok']
        assert api('/api/session-model?id='+sid)['permissionMode']=='plan'
        assert api('/api/perm/mode',dict(mode='sessionRead',sessionId=sid))['mode']=='sessionRead'
        assert api('/api/session-model?id='+sid)['permissionMode']=='sessionRead'
        assert api('/api/safe-mode',dict(on=True))['ok']
        assert api('/api/session-model?id='+sid)['permissionMode']=='default'
        assert api('/api/safe-mode',dict(on=False))['ok']
        assert api('/api/perm/mode',dict(mode='follow',sessionId=sid))['mode']=='plan'
        assert api('/api/perm/mode',dict(mode='sessionRead',sessionId=sid))['mode']=='sessionRead'
        runA=api('/api/chat',dict(message='first',sessionId=sid))['id'];a=recv();assert a['id']==runA and a['mode']=='sessionRead'
        after=api('/api/chat',dict(message='next',sessionId=sid));assert not after['started']
        startB=api('/api/chat',dict(message='second',projectId=project['id']));cmd=recv();assert cmd['id']==startB['id'] and cmd['id']!=runA
        runB=startB['id'];sidB=cmd['sid'];assert sidB!=sid and cmd['mode']=='plan'
        print('PASS independent global, project and session settings, inherited mode, safe mode, parallel isolation')
        write(dict(op='thread',id=runB,thread='other-thread',model='other'))
        write(dict(op='delta',id=runB,text='before'))
        write(dict(op='tool',id=runB,key='t',name='pocket_read',input={'path':'a.java','content':'DO_NOT_KEEP'},done=False))
        write(dict(op='tool',id=runB,key='t',name='pocket_read',done=True,text='read OK'))
        write(dict(op='question',id=runB,token='challenge-one',questions=[dict(question='choose?',options=[dict(label='a')])]))
        time.sleep(.09)
        snap=api('/api/native/session/'+sidB);assert 'perm_card' in str(snap) and 'challenge-one' in str(snap),str(snap)[:450]
        choice=dict(runId=runB,id='challenge-one',behavior='allow',answers={'choose?':'a'})
        api('/api/perm/answer',dict(choice,runId=runA),expect=409)
        api('/api/perm/answer',dict(choice,always=True),expect=400)
        assert api('/api/perm/answer',choice)['ok'];assert recv()==dict(op='answer',id=runB,token='challenge-one',answers={'choose?':'a'})
        write(dict(op='resolved',id=runB,token='challenge-one',accepted=True));time.sleep(.05)
        api('/api/perm/answer',choice,expect=409)
        with concurrent.futures.ThreadPoolExecutor() as pool:
            request=pool.submit(api,'/api/chat',dict(sessionId=sidB,message='adjust',mode='inject',idem='ticket-one'))
            cmd=recv();assert cmd['op']=='steer' and cmd['id']==runB and cmd['text']=='adjust'
            write(dict(op='steered',id=runB,ticket=cmd['ticket'],ok=True));assert request.result(4)['injected']
        write(dict(op='delta',id=runB,text='after'));write(dict(op='end',id=runB));time.sleep(.08)
        view=str(api('/api/native/session/'+sidB)['blocks']);assert all(n in view for n in ('before','after','adjust','pocket_read','read OK')) and 'DO_NOT_KEEP' not in view,view[:900]
        write(dict(op='end',id=runA));assert recv()['id']==after['id']
        write(dict(op='end',id=after['id']));time.sleep(.05)
        assert api('/api/perm/mode',dict(sessionId=sid,mode='linux'))['mode']=='linux'
        vmrun=api('/api/chat',dict(message='offline guest',sessionId=sid))['id'];cmd=recv();assert cmd['id']==vmrun and cmd['mode']=='linux'
        wait=api('/api/chat',dict(message='wait for guest',sessionId=sidB));assert not wait['started']
        write(dict(op='tool',id=vmrun,name='Bash',key='vm',input={'command':'do-not-record'},done=False))
        write(dict(op='tool',id=vmrun,name='Bash',key='vm',display='private output',text='Linux · exit 0',done=True))
        write(dict(op='end',id=vmrun));assert recv()['id']==wait['id'];write(dict(op='end',id=wait['id']));time.sleep(.07)
        text=str(api('/api/native/session/'+sid));assert 'Linux · exit 0' in text and 'private output' not in text and 'do-not-record' not in text
        assert api('/api/perm/mode',dict(sessionId=sid,mode='default'))['ok']
        api('/api/perm/mode',dict(mode='workcopy'),expect=400)
        api('/api/perm/mode',dict(sessionId=sid,mode='workcopy'),expect=400)
        api('/api/chat',dict(message='missing project',pin={'perm':'workcopy'}),expect=409)
        api('/api/safe-mode',dict(on=True))
        api('/api/chat',dict(message='safe',projectId=project['id'],pin={'perm':'workcopy'}),expect=409)
        api('/api/safe-mode',dict(on=False))
        task=api('/api/chat',dict(message='fix tests',projectId=project['id'],pin={'perm':'workcopy'}))
        cmd=recv();assert cmd['mode']=='workcopy' and not cmd['devThread']
        write(dict(op='thread',id=task['id'],thread='new-isolated',model='test'));time.sleep(.05)
        w=api('/api/chat',dict(message='must wait',sessionId=sid));assert not w['started']
        write(dict(op='end',id=cmd['id']));assert recv()['id']==w['id'];write(dict(op='end',id=w['id']));time.sleep(.06)
        again=api('/api/chat',dict(message='next',sessionId=cmd['sid']));more=recv();assert more['devThread'] and more['mode']=='workcopy'
        write(dict(op='end',id=again['id']));time.sleep(.06)
        api('/api/perm/mode',dict(sessionId=cmd['sid'],mode='default'),expect=400)
        assert api('/api/perm/mode',dict(sessionId=cmd['sid'],mode='linux'))['ok']
        print('PASS dedicated workcopy thread, explicit project, safe-mode exclusion and scoped queue')
        print('PASS sandbox exclusivity and history minimisation')
        print('PASS signed interleaving, question card, cross-run denial, acknowledged steer, queued follow-up and history with tools')
        interrupted=api('/api/chat',dict(message='lost-request',sessionId=sid))['id'];assert recv()['id']==interrupted
        write(dict(op='delta',id=interrupted,text='partial text'))
        queued=api('/api/chat',dict(message='not-started',sessionId=sid))['id']
        time.sleep(.1);p.kill();p.wait();p.stdin.close()
        p=subprocess.Popen(['node','--input-type=module','-e',(app/'boot.mjs').read_text(),str(app),str(port)],cwd=app,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
        key=secrets.token_hex(32);write(key);assert recv()['op']=='ready'
        token=(home/'.gateway-token').read_text().strip();n=secrets.token_hex(16)
        c=connect();c.request('GET','/__proof?n='+n);boot,proof=c.getresponse().read().decode().strip().split();c.close();assert proof==mac(mac(token,'spawn:'+key),f'proof:{n}:{boot}:{bind}')
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True,model='test'));time.sleep(.1)
        c,stream=api('/api/native/events');hello=frame();stream.close();c.close()
        assert interrupted in str(hello) and queued in str(hello),str(hello)[:240]
        assert 'partial text' in str(api('/api/native/session/'+sid)['blocks'])
        assert api('/api/interrupted/dismiss',dict(id=interrupted))['ok']
        assert api('/api/interrupted/dismiss',dict(id=queued))['ok']
        step=api('/api/chat',dict(message='new user action',sessionId=sid))['id'];assert recv()['id']==step
        write(dict(op='end',id=step));print('PASS gateway kill + restart: interrupted and unsent markers, explicit dismiss, no auto-replay')
    finally:
        p.stdin.close()
        try:p.wait(timeout=5)
        except subprocess.TimeoutExpired:p.kill();p.wait()
