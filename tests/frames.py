"""Offline stdio event fixture. Not a CLI and not part of the app."""
import sys,json,time,base64,pathlib

def emit(**v): print(json.dumps(v),flush=True)
def note(method, **p): emit(method=method,params=p)
def answer(**r): emit(id=m['id'],result=r)

signed=False
attempt=0
thread=0
lanes={}
for line in sys.stdin:
    m=json.loads(line)
    p=m.get('params',{})
    if m.get('id')=='user-choice' and 'result' in m:
        assert m['result']=={'answers':{'lang':{'answers':['Java']}}}
        assert set(lanes)=={'task-A','task-B'}
        note('item/completed',threadId=lanes['task-B'],turnId='task-B',item={'id':'m','type':'agentMessage','text':'B only'})
        note('turn/completed',threadId=lanes['task-B'],turn={'id':'task-B','status':'completed'});continue
    if 'result' in m and m['id']=='project-read':
        assert m['result']['success'] and m['result']['contentItems'][0]['text']=='old input'
        emit(id='proposal',method='item/tool/call',params={'threadId':tid,'turnId':'edit-turn','callId':'pc2','tool':'pocket_propose_edit','arguments':{'path':'trial.txt','oldText':'old','newText':'new'}})
        continue
    if 'result' in m and m['id']=='proposal':
        assert m['result']['success'] and 'pending' in m['result']['contentItems'][0]['text']
        note('turn/completed',threadId=tid,turn={'id':'edit-turn','status':'completed'});continue
    if 'result' in m and m['id']=='sample-tool':
        assert m['result']=={'success':True,'contentItems':[{'type':'inputText','text':sample}]}
        note('item/completed',threadId=tid,turnId='read-test',item={'id':'msg1','type':'agentMessage','text':sample})
        note('turn/completed',threadId=tid,turn={'id':'read-test','status':'completed'})
        continue
    if 'result' in m:
        assert m['id']=='reject-this' and m['result']=={'decision':'decline'}
        note('turn/completed',threadId=tid,turn={'id':'one','status':'completed'})
        continue
    method=m['method']
    if method=='initialize':
        assert p['capabilities']['experimentalApi'] is True
        answer()
    elif method=='initialized': pass
    elif method=='command/exec': answer(exitCode=1, stderr='cannot establish app-server socket mount isolation')
    elif method=='account/read': answer(account={'type':'chatgpt'} if signed else None)
    elif method=='model/list': answer(data=[{'model':'test','displayName':'Test','supportedReasoningEfforts':[{'reasoningEffort':'medium'}]}])
    elif method=='thread/resume':
        assert 'ephemeral' not in p and 'dynamicTools' not in p and p['excludeTurns'] and p['sandbox']=='read-only'
        tid=p['threadId']
        cwd=pathlib.Path(p['cwd'])
        answer(thread={'id':tid,'ephemeral':False},model='test',modelProvider='openai',approvalPolicy='on-request',approvalsReviewer='user',sandbox={'type':'readOnly','networkAccess':False},cwd=p['cwd'])
    elif method=='thread/start':
        assert p['config']['features']['shell_tool'] is False and p['sandbox']=='read-only'
        names=[v['name'] for v in p.get('dynamicTools',[])]
        assert names in ([],['pocket_read_sample'],['pocket_read_sample','pocket_list','pocket_read','pocket_propose_edit','pocket_propose_create','pocket_tree','pocket_search','pocket_read_lines','pocket_review','pocket_ask'])
        cwd=pathlib.Path(p['cwd'])
        thread+=1
        tid='session-'+str(thread)
        answer(thread={'id':tid,'ephemeral':p['ephemeral']},model='test',modelProvider='openai',approvalPolicy='on-request',approvalsReviewer='user',sandbox={'type':'readOnly','networkAccess':False},cwd=p['cwd'])
    elif method=='account/login/start' and p=={'type':'chatgpt'}:
        attempt+=1
        url=('https://auth.openai.com/oauth/authorize?response_type=code&client_id=PRIVATE'
             '&redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback'
             '&code_challenge_method=S256&code_challenge='+'Q'*43+'&state='+'x'*43)
        answer(loginId=str(attempt),type='chatgpt',authUrl=url)
        if attempt==5:
            note('account/login/completed',loginId='4',success=True)
            note('account/login/completed',loginId='5',success=False,error='Login timed out PRIVATE')
        elif attempt==6:
            note('account/login/completed',loginId='6',success=False,
                 error='Login server error: Token exchange failed: token endpoint returned status 403 Forbidden: unknown error (request id: PRIVATE)')
        elif attempt==7:
            note('account/login/completed',loginId='7',success=False,error='Login server error: Sign-in failed: 403 Forbidden PRIVATE')
        elif attempt==8:
            signed=True
            note('account/login/completed',loginId='8',success=True)
    elif method=='account/login/start':
        assert p=={'type':'chatgptDeviceCode'}
        attempt+=1
        if attempt==3:
            emit(id=m['id'],error={'code':-32603, 'message':'failed to request device code: device code request failed with status 403 Forbidden PRIVATE'})
            continue
        answer(loginId=str(attempt),type='chatgptDeviceCode',userCode='TEST-1234',verificationUrl='https://auth.openai.com/codex/device')
        if attempt>1:
            note('account/login/completed',loginId='1',success=False,error='PRIVATE')
            signed=True
            note('account/login/completed',loginId=str(attempt),success=True)
    elif method=='account/login/cancel': answer(status='canceled')
    elif method=='thread/unsubscribe': answer(status='unsubscribed')
    elif method=='fs/readFile':
        path=pathlib.Path(p['path'])
        assert path.parent.resolve()==cwd.resolve() and path.name.startswith('read-check-')
        sample=path.read_text()
        assert sample.startswith('POCKET-') and sample not in prompt
        answer(dataBase64=base64.b64encode(sample.encode()).decode())
    elif method=='turn/steer':
        assert p['threadId']==lanes['task-A'] and p['expectedTurnId']=='task-A' and p['input'][0]['text']=='steer me'
        answer(turnId='task-A');continue
    elif method=='turn/start':
        if p['input'][0]['text'].startswith('task-'):
            label=p['input'][0]['text'];lanes[label]=p['threadId']
            answer(turn={'id':label})
            if len(lanes)==2:
                assert lanes['task-A']!=lanes['task-B']
                note('turn/plan/updated',threadId=lanes['task-A'],turnId='task-A',plan=[dict(step='Check source',status='inProgress')])
                note('item/agentMessage/delta',threadId=lanes['task-A'],turnId='task-B',itemId='x',delta='wrong lane')
                emit(id='user-choice',method='item/tool/requestUserInput',params=dict(threadId=lanes['task-B'],turnId='task-B',itemId='q1',isBlocking=True,questions=[dict(id='lang',header='Language',question='Which language?',options=[dict(label='Java',description='JDK')])]))
            continue
        assert p['threadId']==tid
        prompt=p['input'][0]['text']
        if prompt=='document-fixture':
            assert 'pocket_read' in names
            answer(turn={'id':'edit-turn'})
            emit(id='project-read',method='item/tool/call',params={'threadId':tid,'turnId':'edit-turn','callId':'pc1','tool':'pocket_read','arguments':{'path':'trial.txt'}})
        elif prompt.startswith('relay-check'):
            if prompt.endswith(':auto'):assert not names
            turn=prompt.split(':')[1]
            answer(turn={'id':turn})
            note('item/agentMessage/delta',threadId=tid,turnId=turn,itemId='row',delta='原生')
            note('item/completed',threadId=tid,turnId=turn,item={'id':'row','type':'agentMessage','text':'原生工作台'})
            note('turn/completed',threadId=tid,turn={'id':turn,'status':'completed'})
        elif prompt.startswith('missing-host'):
            answer(turn={'id':'no-tool'})
            note('item/completed',threadId=tid,turnId='no-tool',item={'id':'bad','type':'agentMessage',
                 'text':'failed to spawn code-mode host: host executable was not found'})
            note('turn/completed',threadId=tid,turn={'id':'no-tool','status':'completed'})
        elif 'pocket_read_sample' in prompt:
            answer(turn={'id':'read-test'})
            emit(id='sample-tool',method='item/tool/call',params={'threadId':tid,'turnId':'read-test',
                 'callId':'sample-call','tool':'pocket_read_sample','arguments':{}})
        elif prompt=='first PRIVATE':
            note('turn/started',threadId=tid,turn={'id':'one'})
            answer(turn={'id':'one'})
            for t,u,s in [('other','one','wrong'),(tid,'old','wrong'),(tid,'one','correct')]:
                note('item/agentMessage/delta',threadId=t,turnId=u,itemId=u,delta=s)
            note('item/completed',threadId=tid,turnId='one',item={'id':'one','type':'agentMessage','text':'correct!'})
            emit(id='reject-this',method='item/commandExecution/requestApproval',params={'threadId':tid,'turnId':'one'})
        else:
            note('turn/started',threadId=tid,turn={'id':'one'})
            time.sleep(.14)
            answer(turn={'id':'two'})
    elif method=='turn/interrupt':
        if p.get('turnId')=='task-A':
            assert p['threadId']==lanes['task-A']
            answer();note('turn/completed',threadId=lanes['task-A'],turn={'id':'task-A','status':'interrupted'});continue
        assert p=={'threadId':tid,'turnId':'two'}
        answer()
        note('turn/completed',threadId=tid,turn={'id':'two','status':'interrupted'})
    elif method=='account/logout':
        assert m.get('params') is None
        signed=False
        answer()
    else: raise ValueError(method)
