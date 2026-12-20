#!/usr/bin/env python3
"""Validate and compile Pocket CLI's Markdown-only prompt sources. Never reads user storage."""
import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

try:
    import yaml
except ImportError:
    sys.exit('Prompt compiler requires PyYAML (Ubuntu: apt install python3-yaml).')

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'prompts'
SLOT = re.compile(r'\{\{([a-z][a-z0-9_]*)\}\}')
# These signatures describe the real data available at each call site, never policy decisions.
PROFILES = {
    'full-access': ('installed_tools', 'additional_directories'),
    'insane': ('device_source', 'installed_tools', 'additional_directories'),
    'plan': (), 'review': (), 'safe': (), 'conversation-only': (),
}
ARGS = {
    'context.privileged-identity': ('device_source',),
    'context.installed-tools': ('installed_tools',),
    'context.additional-directories': ('additional_directories',),
    'attachments.pdf-document': ('file_path', 'page_count'),
    'attachments.text-file': ('file_path', 'file_content'),
    'attachments.large-file-reference': ('file_path', 'file_size'),
    'feedback.filesystem.saved-batch': ('file_count',),
    'drafts.git.commit-selected-files': ('repo_path', 'selected_files'),
    'drafts.git.resolve-divergence': ('target',),
    'extensions.skill-names': ('skill_names',),
    'extensions.skill-injection': ('user_request', 'skill_name', 'skill_content'),
    'extensions.custom-command': ('command_body', 'arguments_text'),
}
EXAMPLES = {
    'device_source': 'Shizuku · ADB · UID 2000', 'installed_tools': '["bash","git","python3"]',
    'additional_directories': '["/example/android","/example/shared docs"]',
    'file_path': 'demo/readme.txt', 'page_count': '2', 'file_size': '24 MB', 'file_content': 'example\n{{device_source}}',
    'file_count': '3', 'repo_path': '/example/demo', 'selected_files': 'a.txt、b.txt', 'target': '/example/demo',
    'skill_names': '["example"]', 'user_request': '示例请求', 'skill_name': 'example', 'skill_content': 'Example {{user_request}}',
    'command_body': '示例指令', 'arguments_text': 'example {{command_body}}',
}
INJECTION = {
    'developer-supplement': ('thread/start | thread/resume','developerInstructions','append'),
    'developer-instructions': ('thread/start | thread/resume','developerInstructions','replace'),
    'tool-description': ('thread/start','dynamicTools[].description','replace'),
    'tool-feedback': ('item/tool/call','result.contentItems[].text','replace'),
    'user-input': ('turn/start','input[].text','render'),
    'history-reference': ('draft-recovery','attachment-label','render'),
    'user-draft': ('composer','draft','render'),
    'gateway-template': ('before-enqueue','message','render'),
    'test-guide': ('test','developerInstructions','replace'),
}
STATUS = {'active':'生效', 'compatibility':'兼容', 'test-only':'仅测试'}
LANGS = {'zh','zh-Hant','en','fr','ar','es','ko','ja','ru','id'}


def require(cond, message):
    if not cond:
        raise ValueError(message)


class StrictLoader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        result = {}
        for k, v in node.value:
            key = self.construct_object(k, deep=True)
            require(isinstance(key, str) and key not in result, f'非法或重复 YAML 键：{key}')
            result[key] = self.construct_object(v, deep=deep)
        return result


def load_yaml(text):
    for event in yaml.parse(text, Loader=StrictLoader):
        require(not getattr(event, 'anchor', None), '禁止在提示词配置中使用锚点和别名')
    obj = yaml.load(text, Loader=StrictLoader)
    require(isinstance(obj, dict), '需要 YAML 映射')
    return obj


def method(key):
    words = re.split('[.-]', key)
    return words[0] + ''.join(x[0].upper()+x[1:] for x in words[1:])


def read_md(file):
    text = file.read_text(encoding='utf-8')
    require(text.startswith('---\n') and '\n---\n' in text[4:], '缺少 YAML 元数据边界')
    head, body = text[4:].split('\n---\n', 1)
    body = body.removesuffix('\n')  # One final Markdown line terminator is not part of the prompt.
    require(body.strip() and '\x00' not in body and len(body.encode()) <= 32000, '正文为空、含 NUL 或超过 32000 字节')
    meta = load_yaml(head)
    keys = {'id','name','description','type','status','applies_to','injection','variables','references'}
    require(keys <= meta.keys() <= keys | {'locale','translation_of','tool_name','notes','trailing_newline'}, '元数据缺项或包含未知字段')
    for k in ('id','name','description','type','status'):
        require(isinstance(meta[k], str) and meta[k].strip(), f'{k} 不能为空')
    for k in ('applies_to','variables','references'):
        values = meta[k]
        require(isinstance(values,list) and (values or k=='variables') and all(isinstance(v,str) and v for v in values)
                and len(set(values))==len(values), f'{k} 必须为无重复字符串列表')
    key = meta['id']; typ = meta['type']; base = meta.get('translation_of',key)
    require(re.fullmatch(r'[a-z][a-z0-9]*(?:[-.][a-z0-9]+)*',key), 'ID 应使用英文小写、数字、短横线和点')
    require(meta['status'] in STATUS and typ in INJECTION, '未知类型或状态')
    binding=dict(zip(('stage','field','strategy'),INJECTION[typ]))
    require(isinstance(meta['injection'],dict),'injection 必须为映射')
    if typ=='developer-instructions' and meta['injection'].get('strategy')=='append':binding['strategy']='append'
    require(meta['injection']==binding, '注入信息与调用类型不符')
    require(type(meta.get('trailing_newline',False)) is bool,'trailing_newline 仅接受 true / false')
    if meta.get('trailing_newline'):body+='\n'
    require((typ=='test-guide')==(meta['status']=='test-only')==(key.startswith('legacy.')), '测试提示必须单独放在 legacy 中')
    require((typ=='tool-description')==('tool_name' in meta), '工具说明必须且仅能声明一个 tool_name')
    require((typ=='user-draft')==('locale' in meta) and ('translation_of' not in meta or typ=='user-draft'), '仅草稿声明语言')
    if typ=='user-draft':
        require(meta['locale'] in LANGS and (meta['locale']=='zh')==('translation_of' not in meta), '无效的草稿语言或翻译来源')
    rest=SLOT.sub('',body)
    require('{{' not in rest and '}}' not in rest, '不合法的占位符：仅支持 {{variable_name}}')
    require(set(SLOT.findall(body))==set(meta['variables'])==set(ARGS.get(base,())), '变量声明、正文和调用端不一致')
    for ref in meta['references']:
        require(ref.startswith(('android/java/','gateway/gw/','tests/')) and '..' not in Path(ref).parts and (ROOT/ref).is_file(), '源码引用不存在：'+ref)
    return dict(meta,body=body)


def load(directory=SOURCE):
    data={};tools=set();symbols=set();locales={}
    for f in sorted(directory.rglob('*.md')):
        if f in (directory/'README.md',directory/'INDEX.md'):continue
        try:
            require(not f.is_symlink() and f.resolve().is_relative_to(directory.resolve()), '提示词必须是目录中的普通文件')
            m=read_md(f);key=m['id'];symbol=method(key)
            require(key not in data and symbol not in symbols,'重复的提示词 ID 或生成方法名：'+key)
            require(f.relative_to(directory).as_posix()==key.replace('.','/')+'.md', '文件路径与 id 不匹配')
            if 'tool_name' in m:
                t=m['tool_name'];require(re.fullmatch('[a-z][a-z0-9_]*',t) and t not in tools,'重复或非法工具名');tools.add(t)
            if 'locale' in m:
                langs=locales.setdefault(m.get('translation_of',key),set())
                require(m['locale'] not in langs,'重复翻译');langs.add(m['locale'])
            symbols.add(symbol);data[key]=m
        except (ValueError,TypeError,yaml.YAMLError) as e:
            raise ValueError(f'{f}: {e}') from e
    # Cross-check the declared tool names against their actual Java protocol constants.
    java=ROOT/'android/java/ai/codexia'
    official=set(re.findall(r'="(pocket_[a-z_]+)"', (java/'WorkspaceFiles.java').read_text()))
    for f,field in [('TurnQuestion','ASK'),('AndroidCommand','NAME')]:
        match=re.search(r'\b'+field+r'\s*=\s*"(\w+)"',(java/(f+'.java')).read_text())
        require(match is not None,'未找到工具常量：'+f);official.add(match[1])
    basic=re.search(r'String\[\] BASIC\s*=\s*\{([^}]+)\}',(java/'DeviceTools.java').read_text())
    require(basic is not None,'未找到基础设备工具列表')
    official.update(re.findall(r'"(\w+)"',basic[1]))
    require(tools==official,f'工具名与 Java 注册不符：{tools ^ official}')
    require(data.keys() >= ARGS.keys(), '缺少动态模板：'+str(ARGS.keys()-data.keys()))
    for key,langs in locales.items():
        require(key in data and data[key].get('locale')=='zh' and langs==LANGS, f'{key} 未覆盖当前应用全部语言')
    cfg=load_yaml((directory/'manifest.yaml').read_text(encoding='utf-8'))
    require(set(cfg)=={'version','separator','profiles'} and cfg['version']==1 and isinstance(cfg['separator'],str),'组合清单格式错误')
    require(isinstance(cfg['profiles'],dict) and cfg['profiles'].keys()==PROFILES.keys(),'组合清单必须覆盖现有六条会话分支')
    users={key:set() for key in data}; calls={}
    for profile,row in cfg['profiles'].items():
        require(set(row)=={'description','parts'} and isinstance(row['description'],str) and row['description'].strip() and isinstance(row['parts'],list) and row['parts'], '配置不完整：'+profile)
        calls['Prompts.'+method('profile.'+profile)]={'android/java/ai/codexia/Session.java'}
        for position,part in enumerate(row['parts']):
            if isinstance(part,str):key=part;when=None
            else:
                require(isinstance(part,dict) and set(part)=={'id','when'} and part['when']=='additional_directories','不支持的条件：'+str(part))
                key=part['id'];when=part['when']
            require(key in data and data[key]['type']=='developer-instructions' and data[key]['status']=='active',f'{profile}: 引用缺失或不是当前指令：{key}')
            require(data[key]['injection']['strategy']==('replace' if position==0 else 'append'), f'{profile}: 第一段必须标记 replace，后续为 append：{key}')
            require(profile not in users[key] and set(data[key]['variables'])<=set(PROFILES[profile]),f'{profile}: 重复引用或变量不可用：{key}')
            require((key=='context.additional-directories')==bool(when), '附加目录必须且仅在内容存在时拼接')
            users[key].add(profile)
    for key,m in data.items():
        if m['type']=='developer-instructions':
            require(users[key]==set(m['applies_to']),f'{key}: 未使用或适用模式与组合清单不一致');continue
        if 'translation_of' in m:
            require(m['references']==data[m['translation_of']]['references'],f'{key}: 翻译引用不一致');continue
        prefix={'gateway-template':'prompts.', 'test-guide':'TestPrompts.'}.get(m['type'],'Prompts.')
        calls[prefix+method(key)]=set(m['references'])
    # Fail before packaging when an entry becomes orphaned or a call names a nonexistent template.
    expected={(name,ref) for name,refs in calls.items() for ref in refs}
    actual=set()
    for folder,pattern in [('android/java','*.java'),('gateway/gw','*.mjs'),('tests','*.java')]:
        for path in (ROOT/folder).rglob(pattern):
            source=path.read_text(encoding='utf-8');ref=path.relative_to(ROOT).as_posix()
            if ref=='gateway/gw/prompts.generated.mjs':continue
            for name in re.findall(r'\b((?:TestPrompts|Prompts|prompts)\.[a-zA-Z0-9]+)\s*\(',source):
                # Assertions may call live templates. They cannot make an orphaned production template valid.
                if folder=='tests' and name.startswith('Prompts.'):
                    require(name in calls, f'{ref}: 测试引用了未定义模板 {name}')
                    continue
                actual.add((name,ref))
            if folder=='android/java':
                require(not re.search(r'"(?:developerInstructions|baseInstructions)"\s*,\s*"',source), '不要在 Java 直接写入指令：'+ref)
                require(not re.search(r'\bspec\(\w+,\s*"',source), '不要在工具注册中直接写入工具描述：'+ref)
    require(expected==actual, f'缺少调用或引用不正确：{sorted(expected-actual)}；缺少模板：{sorted(actual-expected)}')
    return cfg,data


def quote(s):
    return json.dumps(s,ensure_ascii=False).replace('\u2028','\\u2028').replace('\u2029','\\u2029')


def expression(body):
    # Only identifiers checked against ARGS can enter the generated source. No eval or repeated replacement.
    chunks=SLOT.split(body)
    return ' + '.join(quote(s) if i%2==0 else 'arg_'+s for i,s in enumerate(chunks) if s or i==0)


def java_source(cfg,data,test=False):
    cls='TestPrompts' if test else 'Prompts'
    lines=['// Generated by scripts/prompts.py. Edit prompts/**/*.md instead.', 'package ai.codexia;',
           'public final class '+cls+' {','    private '+cls+'() {}']
    def signature(key,params):
        return '    public static String '+method(key)+'('+', '.join('String arg_'+x for x in params)+') {'
    for key,m in data.items():
        if test!=(m['status']=='test-only') or 'translation_of' in m or m['type']=='gateway-template':continue
        params=ARGS.get(key,())
        if 'locale' in m:
            lines.append(signature(key,('lang',*params)))
            for v in data.values():
                if v.get('translation_of')==key:
                    lines.append('        if ('+quote(v['locale'])+'.equals(arg_lang)) return '+expression(v['body'])+';')
        else:lines.append(signature(key,params))
        lines+=['        return '+expression(m['body'])+';', '    }']
    if not test:
        for profile,row in cfg['profiles'].items():
            lines+=[signature('profile.'+profile,PROFILES[profile]),'        java.util.List<String> parts = new java.util.ArrayList<>();']
            for part in row['parts']:
                key=part if isinstance(part,str) else part['id']
                condition='' if isinstance(part,str) else 'if (!arg_'+part['when']+'.isEmpty()) '
                params=', '.join('arg_'+x for x in ARGS.get(key,()))
                lines.append('        '+condition+'parts.add('+method(key)+'('+params+'));')
            lines+=['        return String.join('+quote(cfg['separator'])+', parts);','    }']
    return '\n'.join(lines+['}',''])


def js_source(data):
    lines=['// Generated by scripts/prompts.py. No user data or front matter.']
    for key,m in data.items():
        if m['type']!='gateway-template':continue
        args=', '.join('arg_'+x for x in ARGS[key])
        lines += ['export function '+method(key)+'('+args+') {',
                  '  if (arguments.length !== '+str(len(ARGS[key]))+' || !['+args+'].every(x=>typeof x==="string")) throw TypeError("Invalid prompt arguments");',
                  '  return '+expression(m['body'])+';', '}']
    return '\n'.join(lines)+'\n'


def render(body,values):return SLOT.sub(lambda m:values[m[1]],body)


def preview(cfg,data,profile,values):
    parts=[]
    for part in cfg['profiles'][profile]['parts']:
        if isinstance(part,dict) and not values[part['when']]:continue
        key=part if isinstance(part,str) else part['id']
        parts.append(render(data[key]['body'],values))
    return cfg['separator'].join(parts)


def link(key):return '['+key+']('+key.replace('.','/')+'.md)'


def index(cfg,data):
    counts=Counter(v['status'] for v in data.values())
    rows=['# Pocket CLI 内置提示词索引','', '由 `python3 scripts/prompts.py index` 生成。请修改对应的 Markdown，不要直接改此表。见 [维护说明](README.md)。','',
          f"共 **{len(data)}** 份，含翻译：生效 {counts['active']}，兼容路径 {counts['compatibility']}，仅测试 {counts['test-only']}。不是单次请求的注入数量。",'',
          '## 会话组合顺序','', '实际顺序来自 [manifest.yaml](manifest.yaml)；条件项仅在变量非空时追加。','']
    for k,r in cfg['profiles'].items():
        parts=[link(x) if isinstance(x,str) else link(x['id'])+'（可选）' for x in r['parts']]
        rows.append('- **'+r['description']+'** `'+k+'`：'+' → '.join(parts))
    for cat in dict.fromkeys(k.split('.')[0] for k in data):
        rows+=['','## '+cat,'','| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |','|---|---|---|---|---|---|---|']
        for key,m in data.items():
            if not key.startswith(cat+'.'):continue
            refs='、'.join('['+Path(r).name+'](../'+r+')' for r in m['references'])
            rows.append('| '+' | '.join([link(key),m['name'].replace('|','\\|'),'`'+m.get('tool_name',m['type'])+'`',', '.join(m['applies_to']),', '.join(m['variables']) or '—',refs,STATUS[m['status']]])+' |')
    return '\n'.join(rows)+'\n'


def write(path,text):
    path.parent.mkdir(parents=True,exist_ok=True)
    if not path.exists() or path.read_text(encoding='utf-8')!=text:path.write_text(text,encoding='utf-8')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['check','index','build','java','test','preview','dev'])
    parser.add_argument('name',nargs='?',help='profile or prompt ID for preview')
    parser.add_argument('--out',type=Path,default=ROOT/'out/work')
    parser.add_argument('--with-directories',action='store_true')
    parser.add_argument('--json',action='store_true')
    args=parser.parse_args();cfg,data=load();dest=args.out
    if args.action=='preview':
        values=dict(EXAMPLES)
        if not args.with_directories and args.name!='context.additional-directories':values['additional_directories']=''
        names=[args.name] if args.name else list(cfg['profiles'])
        results={}
        for name in names:
            if name in cfg['profiles']:results[name]=preview(cfg,data,name,values)
            elif name in data:results[name]=render(data[name]['body'],values)
            else:parser.error('无此模式或 ID：'+name)
        if args.json:print(json.dumps(results,ensure_ascii=False,indent=2))
        elif args.name:sys.stdout.write(results[args.name])
        else:print('\n\n'.join('## '+name+'\n\n'+text for name,text in results.items()))
        return
    if args.name:parser.error('名称仅适用于 preview')
    doc=index(cfg,data)
    if args.action in ('index','build','dev'):write(SOURCE/'INDEX.md',doc)
    if args.action=='check':require((SOURCE/'INDEX.md').read_text(encoding='utf-8')==doc,'索引已过期，请运行 index')
    if args.action in ('java','build','test','dev'):write(dest/'Prompts.java',java_source(cfg,data))
    if args.action=='test':write(dest/'TestPrompts.java',java_source(cfg,data,True))
    if args.action=='build':write(dest/'assets/app/gw/prompts.generated.mjs',js_source(data))
    if args.action=='dev':write(ROOT/'gateway/gw/prompts.generated.mjs',js_source(data))
    print(f"Prompt sources OK: {len(data)} files, {len(cfg['profiles'])} profiles ({args.action})")


if __name__=='__main__':
    try:main()
    except (OSError,ValueError,TypeError,KeyError,yaml.YAMLError) as problem:sys.exit('prompts: '+str(problem))
