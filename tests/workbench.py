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
    def api(url,body=None,method=None,expect=200,*,signed_body=None,raw_result=False):
        method=method or ('POST' if body is not None else 'GET');c=connect();b=(body if isinstance(body,bytes) else json.dumps(body).encode()) if body is not None else b''
        ts=str(int(time.time()*1000));nonce=secrets.token_hex(16);digest=sha(b if signed_body is None else signed_body)
        sig=mac(token,':'.join(['sig2',boot,bind,method,ts,nonce,digest,url]));headers={'X-CC-Sig':ts+'.'+nonce+'.'+sig,'X-CC-Body':digest,'X-CC-Lang':'zh'}
        c.request(method,url,b if body is not None else None,headers);r=c.getresponse()
        if (url.startswith('/api/native/events') or url.endswith('/stream')) and r.status==200:return c,r
        raw=r.read();c.close();assert r.status==expect,(url,r.status,raw[:180]);return raw if raw_result else json.loads(raw)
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
        audio=b'ID3'+bytes(64)
        upload='/api/bgm?name='+quote('片段.mp3')
        api(upload,audio,expect=403,signed_body=b'other')
        assert not api('/api/bgm')['items'] and not list((home/'bgm').glob('.upload.*'))
        music=api(upload,audio)['item']
        assert api('/api/bgm/file/'+music['id'],raw_result=True)==audio
        assert api('/api/bgm/del',dict(id=music['id']))['ok']
        print('PASS signed binary BGM upload/read/delete and mismatched body cleanup')
        if os.environ.get('TEST_DEVKIT')=='1':
            from DevkitRoundtrip import roundtrip
            roundtrip(data,app,api)
        assert api('/api/app/upd_status')['items'][1]['id']=='devkit'
        caps=api('/api/capabilities'); assert 'Bash' in caps['tools'] and 'pocket_read' not in caps['tools']
        assert api('/api/storage')['ok'] and api('/api/energy?view=day')['ok']
        assert api('/api/reconcile?run=1')['ok'] and api('/api/ledger')['ok']
        assert api('/api/settings',dict(autoCompactWindow=120000,model='other',effort='high'))['ok']
        assert api('/api/models')['current']=='other' and api('/api/models')['effort']=='high'
        api('/api/settings',dict(model='unknown'),expect=400)
        assert api('/api/safe-mode',dict(on=True))['safeMode']
        caps=api('/api/capabilities');assert 'pocket_read' in caps['tools'] and 'Bash' not in caps['tools']
        assert not api('/api/safe-mode',dict(on=False))['safeMode']
        assert api('/api/files')['path']==str(workspace)
        api('/api/files?path='+quote(str(home)),expect=403)
        project=api('/api/projects',dict(name='本机项目',mode='new',instr='readme'))['project']
        assert Path(project['path'],'AGENTS.md').read_text().strip()=='readme'
        instr='/api/projects/'+project['id']+'/instr';doc=api(instr)
        assert doc['exists'] and doc['text']=='readme\n' and len(doc['revision'])==64
        updated=api(instr,dict(revision=doc['revision'],text='changed'),'PUT')
        api(instr,dict(revision=doc['revision'],text='stale'),'PUT',409)
        assert updated['text']==api(instr)['text']=='changed\n'
        assert api('/api/projects/'+project['id']+'/memory')['files']==[]
        print('PASS signed project instructions and stale revision rejection')
        target=Path(project['path'],'test.txt');url=quote(str(target),safe='');f=api('/api/file/new?path='+url,{})
        assert api('/api/file/save?path='+url+'&mtime='+str(f['mtime']),b'new text')['ok'];assert target.read_text()=='new text'
        api('/api/file/save?path='+url+'&mtime=1',b'outdated',expect=409)
        assert target.read_text()=='new text'
        image=target.with_name('图 1.png');image.write_bytes(b'\x89PNG\r\n\x1a\n'+bytes(24))
        assert api('/api/file?path='+quote(str(image),safe=''),raw_result=True)==image.read_bytes()
        html=target.with_name('page.html');html.write_text('<p>preview</p>')
        grant=api('/api/preview',dict(path=str(html),net=False))
        assert not grant['net'] and grant['url'].startswith('http://localhost:')
        print('PASS signed local image bytes and offline preview grant')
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
        write(dict(op='workStatus',probe=8));status=recv()
        assert status['op']=='workStatus' and status['terminals']==1 and status['probe']==8
        assert not set(status).difference({'op','running','queued','terminals','waiting','installing','writing','probe'})
        write(dict(op='maintenance'));status=recv();assert not status['ok'] and status['terminals']==1
        print('PASS live PTY blocks maintenance and service snapshot contains only counts and status')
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
        import base64
        assert cmd['message']=='hello' and cmd['attachmentHashes']==[base64.b64encode(hashlib.sha256(target.read_bytes()).digest()).decode()]
        assert api('/api/chat',body)['duplicate'];write(dict(op='thread',id=rid,thread='t'*32,model=cmd['model'],instructions='agents'))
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
        assert api(instr)['source']=='agents'
        assert any(x.get('role')=='user' and x.get('text')=='📎 '+str(target) for x in page['blocks'])
        assert 'new text' not in str(page['blocks']) and cmd['attachmentHashes'][0] not in str(page)
        print('PASS signed separate file input, scoped source evidence and history without raw contents')
        assert api('/api/sessions')['sessions'][0]['id']==sid
        stats=next(iter(api('/api/usage')['quarters'].values()))
        assert stats['i']==10 and stats['o']==6 and stats['c']==3 and stats['m']==1
        assert page['lastRunOutputTokens']==6 and page['contextWindow']==100000
        print('PASS: duplicate Codex token events counted once, session context restored')
        assert api('/api/sessions/search?q=Title')['results'][0]['id']==sid
        assert api('/api/session/'+sid+'/rename',dict(title='renamed'))['ok']
        assert api('/api/sessions')['sessions'][0]['title']=='renamed'
        assert api('/api/models')['provider']=='codex'
        rid=api('/api/chat',dict(message='follow up',sessionId=sid))['id'];assert recv()['thread']=='t'*32
        # Go beyond both the compact run log (1,200) and the independent event ring
        # (4,000). A denied provider lock is an ordered barrier on the host pipe.
        def barrier():
            write(dict(op='providerLock',ticket='fixture-lock'))
            assert recv()==dict(op='providerLock',ticket='fixture-lock',ok=False)
        def reconnect(cursor,expect_resume):
            global stream
            client,stream=api('/api/native/events?focus='+sid+'&skipRunId='+rid+'&since='+cursor)
            hello=frame();assert hello['type']=='hello' and hello['resume'] is expect_resume
            frames=[]
            for _ in range(5000):
                event=frame()
                if event['type']=='sync':break
                frames.append(event)
            else:raise AssertionError('SSE replay did not reach sync')
            stream.close();client.close();return json.dumps(frames)
        stale=api('/api/native/session/'+sid)
        write(dict(op='delta',id=rid,text='segment-before-tools'))
        write(dict(op='tool',id=rid,key='left',name='Bash',input={'command':'pwd'},done=False))
        write(dict(op='output',id=rid,key='left',text='earlier-preview'))
        for n in range(2050):write(dict(op='tokens',id=rid,total=counts,last=counts,window=100000))
        write(dict(op='tool',id=rid,key='right',name='Bash',input={'command':'ls'},done=False))
        write(dict(op='output',id=rid,key='left',text='new-preview'))
        barrier()
        cursor=lambda page:page['busBoot']+'.'+str(page['busSeq'])
        replay=reconnect(cursor(stale),False)
        assert all(x in replay for x in ('segment-before-tools',rid+':left',rid+':right','new-preview'))
        assert 'earlier-preview' not in replay
        fresh=api('/api/native/session/'+sid)
        write(dict(op='output',id=rid,key='right',text='right-preview'));barrier()
        resumed=reconnect(cursor(fresh),True)
        assert 'right-preview' in resumed and 'segment-before-tools' not in resumed
        print('PASS expired SSE cursor: both steps and current output; warm resume: new preview without duplicate prose')
        # In this disposable HOME only, make just the usage path unwritable. End-of-run
        # processing should persist the conversation without publishing an unsaved bucket.
        before=api('/api/usage')['quarters'];usage=home/'usage';saved=home/'usage.saved'
        usage.rename(saved);usage.write_bytes(b'fixture')
        try:
            api('/api/abort',dict(id=rid));assert recv()['op']=='stop';write(dict(op='end',id=rid,aborted=True))
            write(dict(op='providerLock',ticket='after-stop'))
            assert recv()==dict(op='providerLock',ticket='after-stop',ok=True)
            write(dict(op='providerUnlock',ticket='after-stop'))
            assert api('/api/usage')['quarters']==before
            assert 'segment-before-tools' in str(api('/api/native/session/'+sid)['blocks'])
        finally:
            usage.unlink();saved.rename(usage)
        print('PASS usage write failure keeps previous totals and does not lose the turn')
        if os.environ.get('FRAME_OUT'):Path(os.environ['FRAME_OUT']).write_text('\n'.join(json.dumps(v) for v in [page,*evs])+'\n')
        write(dict(op='identity',scope='b'*64,ready=True,loggedIn=True));time.sleep(.06);assert not api('/api/sessions')['sessions'];api('/api/native/session/'+sid,expect=404)
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True));time.sleep(.06)
        assert api('/api/sessions')['sessions'][0]['title']=='renamed'
        print('PASS native SSE, live + final Markdown, idempotency, abort, session search, account-scoped history reload')
        import concurrent.futures
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True,model='other',documents=True,models=[dict(id='other',name='Other',efforts=['high'])]));time.sleep(.06)
        assert api('/api/settings',dict(maxParallel=2))['maxParallel']==2
        api('/api/settings',dict(maxParallel=5),expect=400)
        assert api('/api/projects/'+project['id'],dict(model='other',effort='high'),method='PATCH')['project']['effort']=='high'
        assert api('/api/perm/mode',dict(mode='fullAccess'))['mode']=='fullAccess'
        assert api('/api/settings')['permissionMode']=='fullAccess'
        for retired in ('bypassPermissions','turnRead','sessionRead','linux','workcopy'):
            api('/api/perm/mode',dict(mode=retired),expect=400)
        assert api('/api/projects/'+project['id'],dict(perm='insane'),method='PATCH')['ok']
        assert api('/api/session-model?id='+sid)['permissionMode']=='insane'
        assert api('/api/perm/mode',dict(mode='fullAccess',sessionId=sid))['mode']=='fullAccess'
        assert api('/api/session-model?id='+sid)['permissionMode']=='fullAccess'
        assert api('/api/safe-mode',dict(on=True))['ok']
        api('/api/perm/mode',dict(mode='insane',sessionId=sid),expect=400)
        assert api('/api/safe-mode',dict(on=False))['ok']
        assert api('/api/perm/mode',dict(mode='follow',sessionId=sid))['mode']=='insane'
        assert api('/api/perm/mode',dict(mode='fullAccess',sessionId=sid))['mode']=='fullAccess'
        runA=api('/api/chat',dict(message='first',sessionId=sid))['id'];a=recv();assert a['id']==runA and a['mode']=='fullAccess'
        after=api('/api/chat',dict(message='next',sessionId=sid));assert not after['started']
        # fullAccess/insane lanes are exclusive: a second session waits in queue until runA finishes
        startB=api('/api/chat',dict(message='second',projectId=project['id']));assert not startB['started']
        write(dict(op='end',id=runA));nextCmd=recv();assert nextCmd['id']==after['id']
        write(dict(op='end',id=after['id']));cmd=recv();assert cmd['id']==startB['id'] and cmd['id']!=runA
        runB=startB['id'];sidB=cmd['sid'];assert sidB!=sid and cmd['mode']=='insane'
        print('PASS independent global, project and session settings, inherited mode, safe mode, exclusive fullAccess/insane queue')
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
        # The 180-entry history timeline is independent of the rolling reconnect log.
        for n in range(185):write(dict(op='note',id=runB,text='note '+str(n)))
        with concurrent.futures.ThreadPoolExecutor() as pool:
            request=pool.submit(api,'/api/chat',dict(sessionId=sidB,message='adjust',mode='inject',idem='ticket-one'))
            cmd=recv();assert cmd['op']=='steer' and cmd['id']==runB and cmd['text']=='adjust'
            write(dict(op='steered',id=runB,ticket=cmd['ticket'],ok=True));assert request.result(4)['injected']
        write(dict(op='delta',id=runB,text='after'));write(dict(op='end',id=runB));time.sleep(.08)
        view=str(api('/api/native/session/'+sidB)['blocks']);assert all(n in view for n in ('before','after','adjust','pocket_read','read OK')) and 'DO_NOT_KEEP' not in view,view[:900]
        print('PASS signed interleaving, question card, cross-run denial, acknowledged steer, queued follow-up and history with tools')
        assert api('/api/sessions/search?q=adjust')['results'][0]['id']==sidB
        packed=api('/api/sessions/export',dict(ids=[sidB]))
        with zipfile.ZipFile(packed['file']) as z:
            portable=json.loads(z.read('pocket-sessions.json'))['sessions'][0]
            assert 'threadId' not in portable and 'other-thread' not in str(portable) and 'cwd' not in portable
            assert portable['turns'][0]['inserts']==[dict(at=6,text='adjust')]
        archive=Path(packed['file']).read_bytes()
        assert len(api('/api/sessions/import',archive)['imported'])==1
        clone=next(x['id'] for x in api('/api/sessions/search?q=adjust')['results'] if x['id']!=sidB)
        cloneView=api('/api/native/session/'+clone)
        assert cloneView['cwd']==str(workspace) and 'adjust' in str(cloneView['blocks'])
        api('/api/session/'+clone,method='DELETE')
        deleted=api('/api/trash');item=deleted['items'][0]
        assert item['id']==clone and item['size']>0 and item['deletedAt']>0 and deleted['keepDays']==0
        assert api('/api/trash/restore',dict(ids=[clone]))['done']==[clone]
        assert api('/api/sessions/trash',dict(ids=[clone,'missing']))['done']==[clone]
        assert api('/api/trash/purge',dict(ids=[clone]))['purged']==1
        api('/api/native/session/'+clone,expect=404)
        moved=api('/api/sessions/'+sidB+'/move',dict(projectId=None));assert moved['cwd']==str(workspace)
        assert api('/api/native/session/'+sidB)['cwd']==str(workspace)
        resumed=api('/api/chat',dict(message='moved',sessionId=sidB));cmd=recv()
        assert cmd['id']==resumed['id'] and cmd['cwd']==str(workspace) and cmd['previousCwd']==project['path']
        assert cmd['mode']=='fullAccess' and cmd['thread']=='other-thread'
        write(dict(op='end',id=resumed['id']))
        print('PASS signed ZIP, interjection history, removal, restore, purge, session move and same-thread dispatch')
        interrupted=api('/api/chat',dict(message='lost-request',sessionId=sid))['id'];assert recv()['id']==interrupted
        write(dict(op='thread',id=interrupted,thread='t'*32,model='other'))
        write(dict(op='accepted',id=interrupted,thread='t'*32))
        write(dict(op='delta',id=interrupted,text='partial text'))
        queued=api('/api/chat',dict(message='not-started',sessionId=sid))['id']
        write(dict(op='delta',id=interrupted,text=' on background'))
        write(dict(op='background'));write(dict(op='workStatus',probe=9));status=recv()
        assert status['probe']==9 and status['running']==status['queued']==1 and status['terminals']==0
        p.kill();p.wait();p.stdin.close()
        p=subprocess.Popen(['node','--input-type=module','-e',(app/'boot.mjs').read_text(),str(app),str(port)],cwd=app,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
        key=secrets.token_hex(32);write(key);assert recv()['op']=='ready'
        token=(home/'.gateway-token').read_text().strip();n=secrets.token_hex(16)
        c=connect();c.request('GET','/__proof?n='+n);boot,proof=c.getresponse().read().decode().strip().split();c.close();assert proof==mac(mac(token,'spawn:'+key),f'proof:{n}:{boot}:{bind}')
        write(dict(op='identity',scope='a'*64,ready=True,loggedIn=True,model='test'));time.sleep(.1)
        c,stream=api('/api/native/events');hello=frame();stream.close();c.close()
        assert interrupted in str(hello) and queued in str(hello),str(hello)[:240]
        assert 'partial text on background' in str(api('/api/native/session/'+sid)['blocks'])
        restored={x['id']:x for x in hello['interrupted']}
        assert restored[interrupted]['canContinue'] and not restored[queued]['canContinue']
        assert api('/api/chat',body)['duplicate'] and not hello.get('runs') and not hello.get('queue')
        print('PASS background checkpoint survives abrupt process death; no duplicate run, only accepted turn can continue')
        assert api('/api/interrupted/dismiss',dict(id=interrupted))['ok']
        assert api('/api/interrupted/dismiss',dict(id=queued))['ok']
        step=api('/api/chat',dict(message='new user action',sessionId=sid))['id'];assert recv()['id']==step
        write(dict(op='delta',id=step,text='before termination'))
        write(dict(op='delta',id=step,text=' final tail'))
        write(dict(op='workStatus',probe=10));assert recv()['probe']==10
        p.terminate();p.wait(timeout=6)
        saved=json.loads((home/'sessions'/('a'*64)/'recovery.json').read_text())
        assert saved['current'][0]['partial']=='before termination final tail'
        print('PASS gateway restart, explicit dismiss, no automatic replay and SIGTERM tail flush')
    finally:
        p.stdin.close()
        try:p.wait(timeout=5)
        except subprocess.TimeoutExpired:p.kill();p.wait()
