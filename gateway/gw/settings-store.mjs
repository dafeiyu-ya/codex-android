import { CFG } from './config.mjs';
import path from 'node:path';
import {loadState} from './statefile.mjs';
export const configFile=path.join(CFG.home,'appearance.json');
export const SETTINGS=loadState(configFile,{shape:j=>j && typeof j==='object' ? j:undefined, fallback:()=>({})}).data;
