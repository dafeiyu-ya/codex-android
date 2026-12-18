"""Stage an explicit stable upstream version. Never edit the runtime or auto-activate a download."""
from pathlib import Path
import hashlib,json,re,sys,subprocess,tempfile,tarfile,shutil
version=sys.argv[1]
if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+',version):raise ValueError('stable version required')
tag='rust-v'+version
folder=Path('cache')/tag;folder.mkdir(exist_ok=True,parents=True)
def fetch(url,p):
    subprocess.run(['curl','-fsSL','--max-time','250','--retry','2','--proto','=https','--proto-redir','=https','-o',p,url],check=True)
fetch('https://api.github.com/repos/openai/codex/releases/tags/'+tag,folder/'release.json')
j=json.loads((folder/'release.json').read_text());assert j['tag_name']==tag and not j['prerelease'] and not j['draft']
def digest(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def asset(name):
    a,=[x for x in j['assets'] if x['name']==name];p=folder/name
    url='https://github.com/openai/codex/releases/download/'+tag+'/'+name
    if a['browser_download_url']!=url or not re.fullmatch('sha256:[0-9a-f]{64}',a['digest'] or ''):raise ValueError(name)
    if not p.exists() or 'sha256:'+digest(p)!=a['digest']:
        tmp=folder/(name+'.part');fetch(url,tmp)
        if 'sha256:'+digest(tmp)!=a['digest'] or tmp.stat().st_size!=a['size']:raise ValueError(name)
        tmp.replace(p)
    return p
pins={}
for tool in ('codex','codex-code-mode-host','bwrap'):
    member=tool+'-aarch64-unknown-linux-musl';archive=asset(member+'.tar.gz');dest=folder/tool
    with tarfile.open(archive,'r:gz') as t:
        m,=t.getmembers()
        if m.name!=member or not m.isfile() or m.size>400000000:raise ValueError(member)
        with t.extractfile(m) as src,dest.open('wb') as out:shutil.copyfileobj(src,out)
    pins[tool]=[digest(archive),digest(dest)];print(tool,pins[tool],flush=True)
config=asset('config-schema.json');keys=json.loads(config.read_text())['properties']
assert {'approval_policy','sandbox_mode','mcp_servers','shell_environment_policy','features'}<=keys.keys()
cli=folder/'codex';cli.chmod(0o755)
with tempfile.TemporaryDirectory() as d:
    subprocess.run([cli,'app-server','generate-json-schema','--experimental','--out',d],check=True)
    src=Path(d);methods=(src/'ClientRequest.json').read_text()
    for method in ['thread/start','thread/resume','turn/start','thread/compact/start','plugin/installed','config/value/write','command/exec','account/read','turn/steer']:
        if '"'+method+'"' not in methods:raise ValueError(method)
    for schema,props in [('ThreadStartParams',{'sandbox','approvalPolicy','dynamicTools','config'}),('ThreadResumeParams',{'threadId','approvalPolicy','sandbox','config'}),('TurnStartParams',{'sandboxPolicy','approvalPolicy','threadId','input'}),('ThreadStartResponse',{'sandbox','thread','modelProvider','approvalsReviewer','cwd'})]:
        f=src/'v2'/(schema+'.json');data=json.loads(f.read_text());assert props<=data['properties'].keys(),schema
    for k in ['danger-full-access','workspace-write','read-only']:
        if k not in (src/'v2/ThreadStartParams.json').read_text():raise ValueError(k)
    shutil.copytree(src,folder/'schema',dirs_exist_ok=True)
(folder/'pins.json').write_text(json.dumps(dict(version=version,files=pins,configSchemaSha256=digest(config)),indent=2)+'\n')
print('Release and required schema checked. Review pins.json before adopting it.')
