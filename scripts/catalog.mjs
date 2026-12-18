import fs from 'node:fs';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
const key=crypto.createPublicKey('-----BEGIN PUBLIC KEY-----\nMCowBQYDK2VwAyEANBfL8MAgOn8QjKt8ez1LowyMa5To/je+0CMtyQCDEhE=\n-----END PUBLIC KEY-----\n');
const read=name=>fs.readFileSync('gateway/catalog/'+name);
for(const id of ['modules','official-components','community-components']){
 const bytes=read(id+'.json');
 assert(crypto.verify(null,bytes,key,Buffer.from(String(read(id+'.json.sig')).trim(),'base64')),id);
 const catalog=JSON.parse(bytes);
 if(id==='modules'){
   assert.equal(catalog.target,'ai.geminia');assert.equal(catalog.modules.length,23);
   assert.equal(crypto.createHash('sha256').update(bytes).digest('hex'),JSON.parse(fs.readFileSync('android/assets/devkit-pin.json')).modules.sha256);
   for(const m of catalog.modules)assert(!m.commands?.some(x=>/^(codex|codex-code-mode-host|bwrap|agy)$/.test(x)));
 }
 console.log('Ed25519 verified:',id,Object.keys(catalog.modules||catalog.components).length);
}
