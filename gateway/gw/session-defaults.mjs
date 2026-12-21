// One provider is active for the workbench. Project selections belong to that
// provider; only explicitly chosen session fields override future defaults.
import {identity} from './runs.mjs';
import {projectById,projectOfDir} from './projects.mjs';
import {defaults} from './model-providers.mjs';
import {SETTINGS} from './settings-store.mjs';
import {currentMode} from './document-modes.mjs';
import {CFG} from './config.mjs';

export function effectiveSession(s,projectId='',pending=null){
  const project=s?projectOfDir(s.cwd):projectId?projectById(projectId):projectOfDir(CFG.workspace);
  const global=defaults(identity,SETTINGS);
  const provider=identity.provider||'codex',defaultModel=identity.model||'';
  const inheritedModel=project?.model||global.model||'';
  const supported=(id,value)=>identity.models.find(m=>m.id===id)?.efforts?.includes(value)?value:'';
  const inheritedEffort=supported(inheritedModel,project?.effort||global.effort);
  const inherited={provider,model:inheritedModel,defaultModel,effort:inheritedEffort,effortRun:inheritedEffort};
  const pin=s||pending||{};
  const model=pin.model||inheritedModel;
  const effort=supported(model,pin.effort||project?.effort||global.effort);
  return {provider,model,effort,effortRun:effort,defaultModel,inherited,own:!!(pin.model||pin.effort),
    cwd:s?.cwd||project?.path||CFG.workspace,permissionMode:currentMode(s,project?.id)};
}
