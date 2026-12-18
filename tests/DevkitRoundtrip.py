"""Exercise the workbench through signed requests with original signed archives, no external login."""
from pathlib import Path
import hashlib,json,shutil,time

def roundtrip(data,app,api):
    files=data/'files'; usr=files/'usr'; dk=usr/'libexec/devkit';dk.mkdir(parents=True,exist_ok=True)
    catalog=app/'catalog';pin=json.loads(Path('android/assets/devkit-pin.json').read_text());m=json.loads((catalog/'modules.json').read_text())
    shutil.copyfile(catalog/'modules.json',dk/'modules.json')
    (usr/'.devkit-ok').write_text(json.dumps(dict(base=pin['base'],sha256=pin['gz']['sha256'])))
    # Only Android-tar and postinst process launching are substituted. No third-party programs run on host.
    (usr/'bin').mkdir(exist_ok=True)
    for tool,binary in [('tar','/usr/bin/tar'),('sh','/usr/bin/true')]: (usr/'bin'/tool).symlink_to(binary)
    mod='/api/devkit/modules';com='/api/components'
    mods=api(mod);comps=api(com)
    assert mods['modular'] and len(mods['items'])==23
    assert len(comps['items'])==64 and all(e['signed'] for e in comps['items'])
    print('PASS catalogs',len(mods['items']),len(comps['items']),sum(bool(c['available']) for c in comps['items']),'compatible builds')
    assert api('/api/ext/skills/import',b'---\nname: demo\ndescription: Read text\n---\nUse the provided text.')['ok']
    assert api('/api/ext/skills')['items'][0]['name']=='demo'
    assert api('/api/ext/skills/mode',dict(dir='demo',mode='off'))['ok']
    assert api('/api/ext/skills/delete',dict(dir='demo'))['ok']
    assert api('/api/commands/save',dict(scope='user',name='echo',body='Example $1'))['ok']
    assert api('/api/commands')['scopes'][0]['items'][0]['name']=='echo'
    assert api('/api/commands/del',dict(scope='user',name='echo'))['ok']
    print('PASS import/manage SKILL.md and saved slash commands')
    stage=files/'components/.staging';modStage=files/'devkit-stage'
    cs=json.loads((catalog/'community-components.json').read_text())['components']
    for ident in ('cli','lua','gh'):
        isMod=ident=='cli'; url=mod if isMod else com
        sha=next(x['gz']['sha256'] for x in m['modules'] if x['id']=='cli') if isMod else cs[ident]['builds'][0]['sha256']
        source=Path('cache/real',ident+'.tar.gz'); assert hashlib.sha256(source.read_bytes()).hexdigest()==sha
        dest=modStage if isMod else stage;dest.mkdir(exist_ok=True,parents=True)
        shutil.copyfile(source,dest/f'{ident}-{sha[:12]}.tar.gz')
        r=api(url+'/install',dict(id=ident));assert r.get('ok'),r
        for i in range(220):
            time.sleep(.22)
            record=next(x for x in api(url)['items'] if x['id']==ident)
            if record['state'] in ('ok','error','damaged'): break
        assert record['state']=='ok',(ident,record['state'],record.get('error'))
        check=dk/('modules' if isMod else 'components')/ident
        assert (check/'MANIFEST').is_file()
        binary=usr/'bin'/('rg' if isMod else ident)
        if ident!='lua':
            assert binary.is_file(),list((usr/'bin').iterdir())[:15]
            raw=binary.read_bytes();assert b'data/data/ai.geminia/' not in raw and b'data/data/cc.codroid/' not in raw
        print('PASS installed',ident)
        assert api('/api/ext/off',dict(kind='mod' if isMod else 'comp',id=ident,on=False))['ok']
        assert api('/api/ext/off',dict(kind='mod' if isMod else 'comp',id=ident,on=True))['ok']
        result=api(url+'/remove',dict(id=ident));assert result['ok'],result
        assert not (check/'MANIFEST').exists() and not binary.exists()
        assert (dk/'modules.json').is_file();print('PASS removed',ident)
