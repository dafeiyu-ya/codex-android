// A projection of client declarations, not a permission grant or a claim about model-side loading.
const reads = ['pocket_list','pocket_tree','pocket_search','pocket_read','pocket_read_lines'];
const basic = new Set(['device_status','notify','clipboard_read','clipboard_write','open','share_file','app_list']);
const known = new Set([...reads,'pocket_ask','android_exec',...basic]);
const safeNames = x => Array.isArray(x) && x.length<=known.size && x.every(n=>known.has(n)) && new Set(x).size===x.length;

export function declaredTools(s) {
  const record=s?.toolBinding;
  if (!s?.threadId || s.devThread || record?.thread!==s.threadId || !safeNames(record?.names)) return null;
  return record.names;
}

// Store only the names from an acknowledged thread/start. Never promote a resume to a new registration.
export function bindTools(s,m,mode) {
  const fresh = !s.threadId || s.devThread || s.threadId!==m.thread;
  if (fresh) {
    delete s.toolBinding;
    if (safeNames(m.toolNames)) s.toolBinding={thread:m.thread,names:m.toolNames.slice()};
    delete s.lastToolNotice;
  }
  const names=fresh ? s.toolBinding?.names : declaredTools(s);
  const expected=safeNames(m.expectedTools)?m.expectedTools:[];
  s.registeredExec=names!=null ? names.includes('android_exec') : (fresh?m.registeredExec===true:s.registeredExec===true);
  const readonly=mode==='plan'||mode==='review';
  let warning='';
  if (!expected.length && (readonly||mode==='insane')) warning='当前动态工具未就绪，不能依赖项目读取或特权命令。';
  else if (names!=null) {
    const needed=readonly ? reads : expected.filter(n=>basic.has(n));
    if (mode==='insane') needed.push('android_exec');
    if (needed.some(n=>!names.includes(n))) warning='该线程创建时未注册当前所需的部分工具。保留现有上下文；需要完整工具集时请新建对话。';
  } else if (mode==='insane' && !s.registeredExec) warning='旧线程未确认注册特权工具，普通命令不会自动提权。';
  else if (!readonly && expected.some(n=>basic.has(n))) warning='旧线程没有完整的工具注册记录。新启用的设备工具需在新对话中确认。';
  if (!warning) {delete s.lastToolNotice;return '';}
  if (s.lastToolNotice===warning) return '';
  s.lastToolNotice=warning;return warning;
}

export function toolsForMode(s,mode,hostReady,devices){
  const readonly=mode==='plan'||mode==='review';
  if (!['plan','review','fullAccess','insane'].includes(mode))return [];
  const view=readonly?[]:['Edit','Bash'];
  if (!hostReady)return view;
  const declared=declaredTools(s);
  // Older projections recorded only android_exec. Do not advertise unconfirmed device tools.
  const visible=n=>declared!==null ? declared.includes(n) :
    (!s?.threadId||s.devThread||(!basic.has(n)&&s.registeredExec===true));
  if(readonly)view.push(...reads.filter(visible));
  if(visible('pocket_ask'))view.push('pocket_ask');
  if(mode==='insane'&&visible('android_exec'))view.push('android_exec');
  if(!readonly&&devices?.on===true&&Array.isArray(devices.tools)){
    for(const t of devices.tools)if(t?.enabled===true&&basic.has(t.name)&&visible(t.name))view.push(t.name);
  }
  return view;
}

// Use qualified language for old records. A saved name is not proof of a live grant.
export function describeBinding(s,ready) {
  if(!ready)return '动态工具宿主未就绪';
  if(!s?.threadId||s.devThread)return '新线程将在创建时登记工具';
  const names=declaredTools(s);
  if(names===null)return '旧线程，工具登记记录不完整';
  return `创建时登记 ${names.length} 项，恢复时沿用原清单`;
}
