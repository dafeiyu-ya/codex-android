"""Offline prompt parity checks; no Android, account, server, model or privileged process."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'scripts'))
import prompts as p


def sha(text):
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


def fingerprint(data):
    return sha(json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(',', ':')))


def runtime_parity(cfg, data, work):
    # Generate the exact production methods and call them with public examples only.
    p.write(work/'Prompts.java',p.java_source(cfg,data))
    p.write(work/'TestPrompts.java',p.java_source(cfg,data,True))
    p.write(work/'prompts.generated.mjs',p.js_source(data))
    java=['package ai.codexia;','class Check {',
          'static void print(String s){System.out.println(java.util.Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}',
          'public static void main(String[] argv){']
    js=["import * as prompts from './prompts.generated.mjs';", "const print=s=>console.log(Buffer.from(s).toString('base64'));"]
    expected={'java':{}, 'js':{}}
    values=dict(p.EXAMPLES)
    values.update(file_content='{{file_path}}\n"字"\n',skill_content='${raw}` {{skill_name}} 🔍\n',
                  arguments_text='\\n{{command_body}}',selected_files='{{repo_path}}、中文.java',device_source='{{installed_tools}}')
    for k,m in data.items():
        base=m.get('translation_of',k)
        args=([m['locale']] if 'locale' in m else [])+[values[x] for x in p.ARGS.get(base,())]
        target='js' if m['type']=='gateway-template' else 'java'
        receiver='prompts' if target=='js' else 'TestPrompts' if m['status']=='test-only' else 'Prompts'
        (js if target=='js' else java).append(f"print({receiver}.{p.method(base)}({','.join(map(p.quote,args))}));")
        expected[target][k]=p.render(m['body'],values)
    for mode,args in p.PROFILES.items():
        for dirs in (['',p.EXAMPLES['additional_directories']] if 'additional_directories' in args else ['']):
            v=dict(p.EXAMPLES,additional_directories=dirs)
            java.append(f"print(Prompts.{p.method('profile.'+mode)}({','.join(p.quote(v[x]) for x in args)}));")
            expected['java']['profile:'+mode+('-dirs' if dirs else '')]=p.preview(cfg,data,mode,v)
    p.write(work/'Check.java','\n'.join(java+['}}']))
    p.write(work/'check.mjs','\n'.join(js))
    subprocess.run(['javac','--release','17','-encoding','UTF-8','-d','.', 'Prompts.java','TestPrompts.java','Check.java'],cwd=work,check=True)
    import base64
    for lang,cmd in [('java',['java','-cp','.','ai.codexia.Check']),('js',['node','check.mjs'])]:
        got=subprocess.check_output(cmd,cwd=work).splitlines()
        for pair,row in zip(expected[lang].items(),got,strict=True):
            key,text=pair
            p.require(base64.b64decode(row)==text.encode(),f'{key}: generated output differs from preview')
    return {k[8:]:v for k,v in expected['java'].items() if k.startswith('profile:')}


def reject_invalid(work):
    copy=work/'bad';shutil.copytree(p.SOURCE,copy)
    def invalid(file,before,after):
        path=copy/file;source=path.read_text();p.require(before in source,'test precondition: '+before)
        path.write_text(source.replace(before,after,1))
        try:
            p.load(copy)
        except ValueError:
            return
        finally:
            path.write_text(source)
        raise AssertionError('accepted invalid '+file)
    invalid('modes/plan-mode.md','id: modes.plan-mode','id: modes.full-access')
    invalid('modes/plan-mode.md','status: active','status: active\nstatus: active')
    invalid('context/installed-tools.md','{{installed_tools}}','{{typo}}')
    invalid('context/installed-tools.md','{{installed_tools}}','{{invalid + 1}}')
    invalid('manifest.yaml','core.native-development','core.missing')
    invalid('manifest.yaml','modes.plan-mode','legacy.workspace-guide')
    invalid('manifest.yaml','when: additional_directories','when: arbitrary_expression')
    invalid('tools/android/device-status.md','android/java/ai/codexia/DeviceTools.java','android/java/ai/codexia/Wire.java')


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--baseline',action='store_true',help='also compare frozen v0.21.0 hashes, only for this migration')
    opts=parser.parse_args();cfg,data=p.load()
    with tempfile.TemporaryDirectory() as d:
        work=Path(d);profiles=runtime_parity(cfg,data,work);reject_invalid(work)
    print('PASS: Java/JS vs preview,',len(data),'templates,',len(profiles),'profile variants, destructive config tests in temporary copies')
    if opts.baseline:
        gold=json.loads((ROOT/'tests/prompts-0.21.sha256.json').read_text())
        p.require(fingerprint({k:m['body'] for k,m in data.items()})==gold['templates'],'template snapshot differs from v0.21.0')
        p.require({k:sha(v) for k,v in profiles.items()}==gold['profiles'],'developer instructions changed vs v0.21.0')
        print('PASS: frozen v0.21.0 template fingerprint and byte-exact developer instructions, including whitespace')


if __name__=='__main__':main()
