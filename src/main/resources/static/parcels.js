'use strict';
const $=id=>document.getElementById(id);
const text=(id,msg)=>{$(id).textContent=msg};
const show=(id,v)=>{$(id).hidden=!v};
const el=(tag,msg,cls)=>{
  const item=document.createElement(tag);
  if(msg!=null)item.textContent=msg;
  if(cls)item.className=cls;
  return item;
};

const value=id=>$(id).value;

let dark=false;
try{
  dark=localStorage.dark==='true';
}catch{}
function theme(d){
  document.body.classList.toggle('dark',d);
  text('theme',d?'Light mode':'Dark mode');
}
theme(location.hash==='#dark'||(!location.hash&&dark));
$('theme').onclick=()=>{
  const d=!document.body.classList.contains('dark');
  theme(d);
  try{localStorage.dark=String(d)}catch{}
};



const M=1048576,storage='parcel-demo';
const mib=n=>{
  if(n>0&&n<1024)return n+(n===1?' byte':' bytes');
  if(n>=1024&&n<M)return Number((n/1024).toFixed(3))+' KiB';
  return Number((n/M).toFixed(3))+' MiB';
};
const short=id=>'parcel-'+id.slice(0,8)+'.txt';
const links=new Map();
let files=[],filtered=[],last='',generation=0,check=0,selected='',plan=null;
let busy=false,paused=false,current=null;
try{current=JSON.parse(localStorage.getItem(storage))}catch{}
$('seed').value=current?.seed||crypto.randomUUID();
if(current){
  $('size').value=current.size;
  $('kind').selectedIndex=current.blocked;
}
function notice(msg,error=false){
  text('notice',msg);
  $('notice').className=error?'warning':'info';
}
function lock(active,upload=false){
  busy=active;
  for(const id of ['seed','reset','size','kind','send','restart'])$(id).disabled=active;
  $('pause').disabled=!upload;
  text('send',upload?'Transferring…':current?'Resume transfer':'Start transfer');
}
lock(false);
$('reset').onclick=()=>{
  current=null;
  try{localStorage.removeItem(storage)}catch{}
  $('seed').value=crypto.randomUUID();
  $('progress').value=0;
  notice('New code ready. Existing reservations remain in history.');
  lock(false);
};
$('transfer').oninput=()=>{
  $('progress').value=0;
  text('send','Start transfer');
  notice('Start with the original settings to resume existing content.');
};
$('pause').onclick=()=>{
  paused=true;
  $('pause').disabled=true;
  notice('Pausing after the current step…');
};
async function hash(data){
  const bytes=new Uint8Array(await crypto.subtle.digest('SHA-256',data));
  return Array.from(bytes,n=>n.toString(16).padStart(2,'0')).join('');
}
async function api(path,method='GET',body,digest){
  const headers={'X-Parcel':'local'};
  if(digest)headers['X-Digest']=digest;
  if(method!=='GET')headers['Content-Type']=method==='PUT'?'application/octet-stream':'application/json';
  const r=await fetch('/api'+path,{method,headers,cache:'no-store',body:method==='PUT'?body:JSON.stringify(body)});
  if(!r.ok)throw Error(r.status===409?'Quota or part conflict. Check reservations and inspect the parcel before retrying.':
    'Request failed ('+r.status+'). Check the transfer before retrying.');
  return r.json();
}
function drawPlan(p,conflict=false){
  plan=p;
  selected=p.id;
  show('verify',true);
  show('details',true);
  text('identity',p.id+' · '+p.state);
  text('integrity',p.integrity+' · '+mib(p.verifiedBytes)+' of '+mib(p.bytes)+' staged parts verified');
  $('integrity').className=p.integrity==='VERIFIED'?'info':'warning';
  $('verified').max=p.bytes;
  $('verified').value=p.verifiedBytes;
  text('expected',p.digest);
  text('computed',p.wholeDigest||'Requires all parts');
  $('parts').replaceChildren();
  $('digests').replaceChildren();
  for(const part of p.parts){
    const title='Part '+(part.index+1);
    const tile=el('div',title+' · '+mib(part.bytes),part.status);
    tile.append(el('small',part.status));
    $('parts').append(tile);
    $('digests').append(el('p',title),el('code',part.digest||'No recorded digest'));
  }
  const restart=p.state==='Uploading'&&(p.integrity==='MISMATCH'||conflict);
  show('restart',restart);
  text('guide',restart?'The original content and recorded digests disagree. Archive the staged parts to start over.':
    p.state==='Uploading'?'Enter the same code, size and content to resume. Only unverified parts are sent again.':
    'This check covers staged parts. Scan status is separate from file integrity.');
  document.querySelectorAll('.inspect').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.id===p.id)));
}
async function inspect(id,focus=false){
  const ticket=++check;
  selected=id;
  plan=null;
  show('details',false);
  show('verify',true);
  text('identity',id);
  text('integrity','Checking staged parts…');
  if(focus)$('planHeading').focus();
  try{
    const p=await api('/'+id+'/plan');
    if(ticket===check)drawPlan(p);
  }catch(e){
    if(ticket===check){
      text('integrity',e.message);
      $('integrity').className='warning';
    }
  }
}
$('verify').onclick=()=>inspect(selected);
$('restart').onclick=()=>{
  text('target',plan.id+' · '+mib(plan.bytes));
  $('confirm').showModal();
};
$('cancel').onclick=()=>$('confirm').close();
$('archive').onclick=async()=>{
  const p=plan;
  $('confirm').close();
  if(!p||busy)return;
  lock(true);
  try{
    await api('/'+p.id+'/restart','POST',{},p.digest);
    notice('Archived staged parts. Resume with the original settings.');
  }catch(e){notice(e.message,true)}
  finally{lock(false);await refresh();await inspect(p.id,true)}
};
function pausedNow(){
  if(paused)notice('Paused. Resume when ready.');
  return paused;
}
$('transfer').onsubmit=async event=>{
  event.preventDefault();
  if(busy)return;
  paused=false;
  lock(true,true);
  $('progress').value=0;
  let id='';
  try{
    current={size:Number(value('size')),blocked:$('kind').selectedIndex,seed:value('seed')};
    try{localStorage.setItem(storage,JSON.stringify(current))}catch{}
    notice('Generating text and hashing the file…');
    const data=new Uint8Array(current.size*M).fill(65);
    for(let i=79;i<data.length;i+=80)data[i]=10;
    data.set(new TextEncoder().encode((current.blocked?'BLOCK_TEST ':'')+current.seed));
    const digest=await hash(data);
    const file=await api('','POST',{bytes:data.length,digest});
    id=file.id;
    const p=await api('/'+id+'/plan');
    if(digest!==p.digest||p.bytes!==data.length)throw Error('File mismatch. Check your original settings.');
    ++check;
    drawPlan(p);
    let verified=p.verifiedBytes;
    $('progress').value=100*verified/data.length;
    if(p.state==='Uploading'){
      if(p.integrity==='MISMATCH'){
        notice('Whole file mismatch. Review integrity details.',true);
        return;
      }
      let start=0;
      for(const part of p.parts){
        const bytes=data.subarray(start,start+part.bytes);
        start+=part.bytes;
        if(pausedNow())return;
        const sha=await hash(bytes);
        if(part.digest&&part.digest!==sha){
          ++check;
          drawPlan(p,true);
          notice('Part '+(part.index+1)+' has a different recorded digest. Review integrity details.',true);
          return;
        }
        if(part.status==='VERIFIED')continue;
        if(pausedNow())return;
        notice('Sending part '+(part.index+1)+' of '+p.parts.length+'…');
        await api('/'+id+'/'+part.index,'PUT',bytes,sha);
        verified+=part.bytes;
        $('progress').value=100*verified/data.length;
      }
      if(pausedNow())return;
    }
    $('pause').disabled=true;
    if(['Uploading','Queued'].includes(p.state)){
      notice('Checking the assembled file and requesting a scan…');
      await api('/'+id+'/finish','POST',{});
    }
    $('progress').value=100;
    current=null;
    try{localStorage.removeItem(storage)}catch{}
    notice('Transfer complete. Check scan status in parcel history.');
  }catch(error){
    notice(error.message+' Resume using the same settings to recheck stored parts.',true);
  }finally{
    lock(false);
    await refresh();
    if(id&&(!selected||selected===id)&&$('restart').hidden)await inspect(id);
  }
};
function linkControl(f){
  const existing=links.get(f.id);
  if(existing&&existing.until>Date.now()){
    const a=el('a','Download · 2 min');
    a.href=existing.url;
    return a;
  }
  const b=el('button','Create link','link');
  b.onclick=async()=>{
    b.disabled=true;
    try{
      const result=await api('/'+f.id+'/link','POST',{});
      const record={url:result.url,until:Date.now()+120000};
      links.set(f.id,record);
      const a=linkControl(f);
      b.replaceWith(a);
      a.focus();
      setTimeout(()=>{
        if(links.get(f.id)===record){links.delete(f.id);render()}
      },120000);
    }catch(error){notice(error.message,true)}
    finally{b.disabled=false}
  };
  return b;
}
function render(){
  const query=value('q').trim().toLowerCase();
  filtered=files.filter(f=>f.id.includes(query)&&(!value('state')||f.state===value('state')));
  text('count',filtered.length+' of '+files.length+' parcels');
  $('export').disabled=!filtered.length;
  const focus=document.activeElement;
  const focusID=focus.closest('.file')?.dataset.id;
  text('list',filtered.length?'':files.length?'No matching parcels.':'No parcels yet.');
  for(const f of filtered){
    const row=el('div',null,'row file');
    row.dataset.state=f.state;
    row.dataset.id=f.id;
    const info=el('div'),actions=el('div',null,'group');
    const desc=mib(f.bytes)+' · '+f.parts.length+' recorded · '+f.state+
      (f.state==='Clean'?' · '+f.lines.toLocaleString()+(f.lines===1?' line':' lines'):'');
    info.append(el('code',short(f.id)),el('p',desc));
    const button=el('button','Inspect','inspect');
    button.dataset.id=f.id;
    button.setAttribute('aria-label','Inspect '+short(f.id));
    button.setAttribute('aria-pressed',String(f.id===selected));
    button.onclick=()=>inspect(f.id,true);
    actions.append(button);
    if(f.state==='Clean')actions.append(linkControl(f));
    row.append(info,actions);
    $('list').append(row);
    if(focusID===f.id)(focus.classList.contains('inspect')?button:actions.lastChild).focus({preventScroll:true});
  }
}
$('q').oninput=$('state').onchange=render;
$('export').onclick=()=>{
  const lines=['state,bytes,recorded_parts,lines',...filtered.map(f=>[f.state,f.bytes,f.parts.length,f.state==='Clean'?f.lines:''].join(','))];
  const url=URL.createObjectURL(new Blob([lines.join('\r\n')],{type:'text/csv;charset=utf-8'}));
  const a=el('a');
  a.href=url;
  a.download='parcel-summary.csv';
  a.click();
  setTimeout(()=>URL.revokeObjectURL(url),30000);
};
async function refresh(){
  const ticket=++generation;
  try{
    const d=await api('');
    if(ticket!==generation)return;
    text('health',d.online?'Scanner online':'Scanner retrying');
    const next=JSON.stringify(d);
    if(next===last)return;
    const u=d.usage;
    text('quota',mib(u.reservedBytes)+' / '+mib(d.quota)+' reserved');
    $('usage').max=d.quota;
    $('usage').value=u.reservedBytes;
    text('capacity',mib(u.remainingBytes)+' available · '+mib(u.partBytes)+' parts · '+mib(u.maxBytes)+' per file');
    text('files',u.files+' / '+u.maxFiles);
    text('recorded',mib(u.recordedBytes));
    text('archived',mib(u.archivedBytes));
    files=d.files.reverse();
    render();
    last=next;
    if(plan&&!busy&&files.some(f=>f.id===plan.id&&f.state!==plan.state))await inspect(selected);
  }catch{
    if(ticket===generation)text('health','Disconnected · retrying');
  }
}
async function poll(){await refresh();setTimeout(poll,1600)}
poll();
