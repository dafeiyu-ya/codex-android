const assert=require('node:assert/strict'),u=require(process.cwd()+'/gateway/gw/ui-blocks.js');
const fmt=text=>u.parseMarkdownBlocks(text,{msgId:'a',role:'assistant',streaming:false});
for(const input of ['|模块|说明|\n|:---|---:|\n|`a|b`|甲<br>乙|','模块 | 说明\n:--- | ---:\n`a|b` | 甲<br/>乙','模块 | 说明\n:--- | ---:\na\\|b | 甲<br />乙']){
 const table=fmt(input)[0];assert.equal(table.type,'table');assert.deepEqual(table.alignments,['left','right']);assert.deepEqual(table.rows,[['a|b','甲\n乙']]);
}
assert.equal(fmt('hello | world')[0].type,'paragraph');
const meta=u.summarizeGroupTitle(['pocket_list','pocket_propose_create','pocket_propose_edit','pocket_read','pocket_review','android_exec','clipboard_write'].map(name=>({name,kind:'tool',status:'done'})));
assert(!meta.summary.includes('其他')&&meta.summary.includes('拟议变更 2 项'));console.log(meta.summary);
let state=u.createLiveTurnState('r','s',1,{mergeProse:true});for(const x of [{type:'delta',text:'前文\n\n修正前'},{type:'assistant_text',replaceChars:3,text:'修正后'}])u.reduceLiveEvent(state,x);
assert.equal(state.segText,'前文\n\n修正后');console.log('PASS markdown table variants, step grouping, suffix replacement');
