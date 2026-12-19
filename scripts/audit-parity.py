"""Offline inventory. No execution, export or embedding of upstream code."""
import re,sys,subprocess,html,json
from pathlib import Path
from collections import Counter
from xml.etree import ElementTree as ET
repo=Path(__file__).resolve().parents[1]; ref=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else repo.parent/'reference-tmp/gemini'
if not (ref/'android/java/ai/geminia').is_dir():sys.exit('Provide a path to the local Gemini reference checkout')
out=repo/'out/parity';out.mkdir(exist_ok=True,parents=True)
def source(r,d):
    return {str(p.relative_to(r/d)):p.read_text(errors='replace').replace('ai.geminia','ai.codexia') for p in (r/d).rglob('*') if p.suffix in {'.java','.mjs','.js','.c','.h','.cpp'}}
parts=[('Android','android/java/ai/geminia','android/java/ai/codexia'),('网关','gateway/gw','gateway/gw'),('原生库','android/native','android/native')]
rows=[];stats=[];bodies=[];vis=[]
for label,d1,d2 in parts:
    a,b=source(ref,d1),source(repo,d2);bodies.append((a,b));cnt=Counter()
    for name in sorted(a.keys()|b.keys()):
        x=a.get(name,'');y=b.get(name,'');status='仅旧版' if name not in b else '仅当前' if name not in a else '一致' if x==y else '有变化';cnt[status]+=1
        rows.append([label,name,status,len(x.splitlines()),len(y.splitlines())]);
        if name.startswith('ui/') and status=='有变化':
            for i,l in enumerate(y.splitlines(),1):
                if re.search(r'setVisibility\((?:View\.)?GONE\)',l) and l.strip() not in x:vis.append([name,i,'检查是否受条件控制'])
    stats.append([label,len(a),len(b),*[cnt[s] for s in ['一致','有变化','仅旧版','仅当前']]])
def manifest(r):
    root=ET.parse(r/'android/AndroidManifest.xml');return {(el.tag,el.get('{http://schemas.android.com/apk/res/android}name','').replace('ai.geminia','ai.codexia')) for el in root.iter() if el.tag in {'uses-permission','service','receiver','provider','activity','package'}}
x,y=manifest(ref),manifest(repo);manifestRows=[[tag,key,'仅旧版' if (tag,key) in x else '仅当前'] for tag,key in sorted(x^y)]
api=re.compile(r'/api/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*')
client={};backend='\n'.join(bodies[1][1].values()).replace('\\/','/')
for name,text in bodies[0][1].items():
    for m in api.finditer(text):client.setdefault(m[0],set()).add(name.split('/')[-1])
endpoints=[]
for path,names in sorted(client.items()):
    state='字面路径命中' if path in backend else '分派名候选' if re.search(r'''['"]'''+re.escape(path.split('/')[-1])+r'''['"]''',backend) else '待查动态路由或缺口'
    endpoints.append([path,state,', '.join(sorted(names))])
flags=[]
for name,text in bodies[1][1].items():
    for i,l in enumerate(text.splitlines(),1):
        if l.strip().startswith('//'):continue
        m=re.search(r'supported:\s*false|return ok\(\{items:\[\]|tasks:\[\]|return \{\s*ok:\s*false',l)
        if m:flags.append([name,i,m[0]])
sections=[('源码规模',['层','原版','当前','一致','有变化','仅旧版','仅当前'],stats),('安装权限及组件差异',['类型','名称','位置'],manifestRows),('接口映射候选',['Android 路径','静态证据','调用方'],endpoints),('视图隐藏候选',['文件','行号','备注'],vis),('后端空结果与失败分支候选',['文件','行号','标记'],flags),('源码文件清单',['层','相对路径','状态','原行数','现行数'],rows)]
print(stats,Counter(r[1] for r in endpoints),'visibility',len(vis),'branches',len(flags))
(out/'inventory.json').write_text(json.dumps(sections,ensure_ascii=False,indent=1))
def esc(t):return html.escape(str(t))
page='''<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>Pocket CLI · 功能审计</title><style>body{font:15px/1.65 system-ui;margin:20px auto;padding:0 14px;max-width:1000px;color:#203834;background:#f6faf8}summary,h1{color:#00664d;font-weight:bold}details{padding:12px;background:white;border-radius:12px;margin:12px 0}div{overflow:auto}table{border-collapse:collapse;width:100%;font-size:13px}td,th{border-bottom:1px solid #e2ece6;text-align:left;padding:6px;white-space:nowrap}summary{cursor:pointer}pre{white-space:pre-wrap;font:inherit}</style><h1>Pocket CLI · 工作台对照</h1>'''
base=subprocess.check_output(['git','-C',ref,'rev-parse','--short','HEAD'],text=True).strip();version=ET.parse(repo/'android/AndroidManifest.xml').getroot().get('{http://schemas.android.com/apk/res/android}versionName');page+=f'<p>Gemini {esc(base)} → Pocket CLI {esc(version)} · 静态盘点</p><p>仅归一化包名。一致指源码文本，不代表真机可用。旧文件缺席可能是替换、合并或不适用；动态路由、隐藏视图和失败分支只是复核候选，不能按数量计算完工率。未统计资源、第三方依赖和生成文件。</p>'
notes=repo/'docs/parity.zh-CN.md'
if notes.exists():page+='<pre>'+esc(notes.read_text())+'</pre>'
for i,(title,cols,data) in enumerate(sections):
    page+='<details '+('open' if not i else '')+'><summary>'+title+' · '+str(len(data))+'</summary><div><table><tr>'+''.join('<th>'+c+'</th>' for c in cols)+'</tr>'+''.join('<tr>'+''.join('<td>'+esc(v)+'</td>' for v in row)+'</tr>' for row in data)+'</table></div></details>'
(out/'audit.html').write_text(page+'</html>')
