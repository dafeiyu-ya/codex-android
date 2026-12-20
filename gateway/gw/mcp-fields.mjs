// No secret values in errors. Accept both named maps and legacy Android list payloads.
const keyId = (key, http) => http ? key.toLowerCase() : key;
const protectedEnv = /^(?:LD_|CCAPP_|TERMUX_EXEC__|POCKET_|CODEX_HOME$|PATH$|PREFIX$|SHELL$|HOME$|TMPDIR$|NODE_OPTIONS$|GOROOT$|TERM$|LANG$|SSL_CERT_FILE$|GIT_SSL_CAINFO$|CURL_CA_BUNDLE$|ANDROID__BUILD_VERSION_SDK$|TERMUX_APP__|ENV$|BASH_ENV$)/;
function invalid(http) {throw Error(http?'MCP 请求头无效或重复，请按每行 Header: 值 填写':'MCP 环境变量无效、受保护或重复，请按每行 KEY=值 填写');}
export function namedFields(value, http) {
  const fields=Object.create(null), seen=new Set();
  if(value==null)return fields;
  if(typeof value!=='object')invalid(http);
  const entries=Object.entries(value);
  for(let [key,v] of entries){
    if(typeof v!=='string'||/[\r\n\0]/.test(v))invalid(http);
    // v0.23.0 could persist {"0":"Authorization: ..."}. Only parse intact key/value lines.
    if(Array.isArray(value)||/^\d+$/.test(key)){
      const split=v.indexOf(http?':':'=');if(split<=0)invalid(http);
      key=v.slice(0,split).trim();v=v.slice(split+1);if(http)v=v.trim();
    }
    const normalized=keyId(key,http);
    if(!(http?/^[A-Za-z0-9_-]+$/:/^[A-Za-z_][A-Za-z0-9_]*$/).test(key)||Object.hasOwn(Object.prototype,key)
        ||seen.has(normalized)||!v.trim()||(!http&&protectedEnv.test(key)))invalid(http);
    seen.add(normalized);fields[key]=v;
  }
  return fields;
}
export function mergeFields(prior,provided,dropped,http,changed){
  const original=namedFields(prior,http),updates=namedFields(provided,http);
  if(!Array.isArray(dropped)||dropped.some(k=>typeof k!=='string'))invalid(http);
  const replace=new Set([...dropped,...Object.keys(updates)].map(k=>keyId(k,http)));
  const merged=Object.create(null);
  for(const [k,v] of Object.entries(original))if(!replace.has(keyId(k,http))){
    if(changed)throw Error('目标已改变，请移除或重新输入原有密钥');
    merged[k]=v;
  }
  return Object.assign(merged,updates);
}
