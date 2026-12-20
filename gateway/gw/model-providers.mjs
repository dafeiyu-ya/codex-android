// Only identifiers, labels and model capabilities provided by the Android owner. No credential routes.
export const apiId=id=>typeof id==='string'&&/^p_[0-9a-f]{32}$/.test(id);
export function selection(identity){
  const id=apiId(identity.provider)?identity.provider:'codex';
  const chat=id==='codex';
  const profiles=(identity.providers||[]).filter(v=>apiId(v?.id)).map(v=>({id:v.id,label:v.label,
      defaultModel:v.defaultModel,hidden:!!v.hidden,hasKey:!!v.hasKey,configured:!!v.usable,
      login:false,keyMode:'key',group:'codex',protocol:'responses',nativeModels:true}));
  const entries=[{id:'codex',label:'OpenAI · ChatGPT',group:'codex',keyMode:'login',login:true,nativeModels:true,protocol:'codex',configured:true},...profiles];
  const providers=entries.map(v=>({...v,usable:v.id===id&&identity.loggedIn,hidden:v.id!==id&&(v.hidden||!v.configured)}));
  const active=providers.find(v=>v.id===id)??{id,label:'Responses API',keyMode:'key',login:false};
  active.defaultModel=identity.model;
  if(chat)active.hasKey=identity.loggedIn;
  return {id,chat,active,providers:[active,...providers.filter(v=>v.id!==id)]};
}
export function defaults(identity,settings){
  const custom=settings.providerDefaults?.[identity.provider];
  const stored=apiId(identity.provider)?(custom?.baseModel===identity.model?custom:null):settings;
  const model=identity.models.some(m=>m.id===stored?.model)?stored.model:identity.model;
  const row=identity.models.find(m=>m.id===model);
  return {model,effort:row?.efforts?.includes(stored?.effort)?stored.effort:''};
}
export function scopedPatch(identity,settings,changes){
  const id=identity.provider;
  if(!apiId(id)||!('model' in changes||'effort' in changes))return changes;
  const {model,effort,...rest}=changes;
  const old=settings.providerDefaults?.[id];
  const previous=old?.baseModel===identity.model?old:{};
  return {...rest,providerDefaults:{...settings.providerDefaults,[id]:{baseModel:identity.model,model:model??previous.model??'',effort:effort??previous.effort??''}}};
}
export function projectView(project,id){
  if(!project)return null;
  const {providerDefaults,...stored}=project;
  if(!apiId(id))return stored;
  const saved=providerDefaults?.[id];
  return {...stored,provider:'',model:saved?.model||'',effort:saved?.effort||''};
}
