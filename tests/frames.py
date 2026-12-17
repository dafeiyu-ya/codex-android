"""Offline stdio event fixture. Not a CLI and not part of the app."""
import sys,json,time

def emit(**v): print(json.dumps(v),flush=True)
def note(method, **p): emit(method=method,params=p)
def answer(**r): emit(id=m['id'],result=r)

signed=False
attempt=0
thread=0
for line in sys.stdin:
    m=json.loads(line)
    p=m.get('params',{})
    if 'result' in m:
        assert m['id']=='reject-this' and m['result']=={'decision':'decline'}
        note('turn/completed',threadId=tid,turn={'id':'one','status':'completed'})
        continue
    method=m['method']
    if method=='initialize': answer()
    elif method=='initialized': pass
    elif method=='command/exec': answer(exitCode=1, stderr='cannot establish app-server socket mount isolation')
    elif method=='account/read': answer(account={'type':'chatgpt'} if signed else None)
    elif method=='thread/start':
        assert p['config']['features']['shell_tool'] is False and p['sandbox']=='read-only'
        thread+=1
        tid=str(thread)
        answer(thread={'id':tid,'ephemeral':True},model='test',modelProvider='openai',approvalPolicy='on-request',approvalsReviewer='user',sandbox={'type':'readOnly','networkAccess':False},cwd=p['cwd'])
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
    elif method=='turn/start':
        assert p['threadId']==tid
        if p['input'][0]['text']=='first PRIVATE':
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
        assert p=={'threadId':tid,'turnId':'two'}
        answer()
        note('turn/completed',threadId=tid,turn={'id':'two','status':'interrupted'})
    elif method=='account/logout':
        assert m.get('params') is None
        signed=False
        answer()
    else: raise ValueError(method)
