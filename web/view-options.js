'use strict';
// Keep indices 0–3 stable for preferences stored by previous versions.
const sorts = [
  ['수정일','CalendarDays','오래된 순','최신순',v=>v.modified],
  ['제목','ArrowDownAZ','가나다순','역순',v=>v.name],
  ['크기','HardDrive','작은 순','큰 순',v=>v.size],
  ['길이','Timer','짧은 순','긴 순',v=>v.duration],
  ['재생일','History','오래된 순','최근 재생순',v=>v.seen],
  ['재생 상태','CirclePlay','미재생 먼저','완료 먼저',v=>v.status],
  ['해상도','Monitor','낮은 순','높은 순',v=>v.width*v.height],
  ['경로','Route','가나다순','역순',v=>v.path],
  ['프레임률','Gauge','낮은 순','높은 순',v=>v.fps],
  ['파일 형식','FileVideo','가나다순','역순',v=>v.kind||extension(v)||v.mime]
];
const fields = {
  thumb:'썸네일', length:'재생 시간', extension:'확장자', modified:'수정일',
  size:'파일 크기', seen:'재생일', resolution:'해상도', fps:'프레임률', path:'경로', status:'재생 상태'
};
const defaults={thumb:true,length:true,modified:true,size:true,overlay:true,status:true,
  columns:0,thumbSize:'normal',spacing:'normal',nameLines:1};
const densityFields={
  columns:['격자 열 수',[[0,'자동'],[2,'2열'],[3,'3열'],[4,'4열'],[5,'5열']]],
  thumbSize:['썸네일 크기',[['small','작게'],['normal','보통'],['large','크게']]],
  spacing:['목록 간격',[['tight','좁게'],['normal','보통'],['wide','넓게']]],
  nameLines:['파일명 표시',[[1,'한 줄'],[2,'두 줄'],[0,'전체 표시']]]
};
function densityValue(key) {
  return densityFields[key][1].some(([value])=>value===display[key])?display[key]:defaults[key];
}
// Keep the user's column preference intact when text scaling, split view or folding
// leaves too little room for a filename beside its 48px menu button.
let observingDensity=false;
function applyDensity(box) {
  if(!observingDensity) {
    observingDensity=true;
    const refresh=()=>applyDensity(box);
    new ResizeObserver(refresh).observe(box);
    new MutationObserver(refresh).observe(document.documentElement,{attributes:true,attributeFilter:['style']});
    window.addEventListener('resize',refresh);
  }
  for(const key of ['thumbSize','spacing','nameLines'])box.dataset[key]=densityValue(key);
  const width=box.clientWidth;
  if(!width)return;
  const style=getComputedStyle(box);
  const scale=Math.max(1,parseFloat(style.getPropertyValue('--text-scale'))||1,parseFloat(style.fontSize)/16);
  const font=innerWidth<768?14:17;
  const gap=parseFloat(style.columnGap)||0;
  const minimum=48+5.5*font*scale+8;
  const requested=densityValue('columns') || Number(style.getPropertyValue('--auto-columns')) || 2;
  const fit=Math.max(1,Math.floor((width+gap)/(minimum+gap)));
  const count=Math.min(requested,fit);
  box.style.setProperty('--columns',count);
  box.style.setProperty('--max-thumb',Math.max(64,width-68-5*font*scale)+'px');
  const thumbWidth=list?box.querySelector('.thumb')?.offsetWidth:(width+gap)/count-gap;
  box.classList.toggle('inlineTime',display.thumb && thumbWidth<90*scale);
}
const collate=new Intl.Collator('ko',{numeric:true,sensitivity:'base'});
const extension=v=>v.name.match(/\.([^.]+)$/)?.[1].toUpperCase();
const resolution=v=>v.width && v.height?`${v.width} × ${v.height}`:'';
const frameRate=v=>v.fps?`${v.fps} fps`:'';
const needsRates=()=>sort===8 || !!display.fps;
const pathName=path=>path.split('/').filter(Boolean).pop();
function parentPath(path) {
  const parent=path.split('/').slice(0,-2).join('/');
  return parent ? parent+'/' : null;
}

// These preferences affect visibility. Keep them through a playback/settings reset.
const pinned=new Set(),excluded=new Set();
function loadFolderOptions() {
  let options=readLocal('folder-options');
  if(android?.folderOptions) {
    try {
      const native=JSON.parse(android.folderOptions());
      if(record(native))options=native;
    } catch {toast('폴더 설정을 불러오지 못했습니다.')}
  }
  for(const [paths,dest] of [[options.pinned,pinned],[options.excluded,excluded]]) {
    if(Array.isArray(paths))for(const path of paths)
      if(typeof path==='string' && path.endsWith('/'))dest.add(path);
  }
}
function saveFolderOptions() {
  const options={pinned:[...pinned],excluded:[...excluded]};
  writeLocal('folder-options',options);
  android?.setFolderOptions?.(JSON.stringify(options));
}
function excludedPath(path) {
  if(!excluded.size)return false;
  for(let i=path.indexOf('/');i>=0;i=path.indexOf('/',i+1))
    if(excluded.has(path.slice(0,i+1)))return true;
  return false;
}

function compare(a,b) {
  const key=sorts[sort][4], x=key(a), y=key(b);
  // Keep unavailable data (e.g. never played) last in either direction.
  if(Boolean(x)!==Boolean(y)) return x?-1:1;
  const order=!x?0:typeof x==='string'?collate.compare(x,y):x-y;
  return (ascending?order:-order) || collate.compare(a.name,b.name) || collate.compare(a.path,b.path);
}

function browse(items) {
  if(tab!==0 || $('#search').value.trim() || (folder && prefs.flat))
    return {files:items,groups:[]};
  const files=[], groups=new Map();
  const prefix=folder||'';
  for (const v of items) {
    if(v.path===prefix) {files.push(v);continue}
    const key=prefs.flat?v.path:prefix+v.path.slice(prefix.length).split('/')[0]+'/';
    if(!groups.has(key)) {
      groups.set(key,{...v,name:pathName(key),path:key,kind:extension(v)||v.mime,cover:v.thumb,representative:v,count:0,size:0,duration:0});
    }
    const g=groups.get(key);
    if(compare(v,g.representative)<0) {
      g.representative=v;
      g.cover=v.thumb;
      g.kind=extension(v)||v.mime;
      g.fps=v.fps;
      g.width=v.width;
      g.height=v.height;
    }
    g.count++;
    g.size+=v.size||0;
    g.duration+=v.duration||0;
    g.modified=Math.max(g.modified||0,v.modified||0);
    if(v.seen>g.seen || (v.seen===g.seen && v.status>g.status)) {
      g.seen=v.seen;
      g.position=v.position;
      g.status=v.status;
    }
  }
  return {files,groups:[...groups.values()].sort((a,b)=>Number(pinned.has(b.path))-Number(pinned.has(a.path)) || compare(a,b))};
}
function folderCard(group) {
  const detail=[`동영상 ${group.count}개`,display.size?size(group.size):'',prefs.flat?group.path:''];
  const label=[group.name,pinned.has(group.path)?'상단 고정됨':'',...detail].filter(Boolean).join(', ');
  return `<button class="entry folder" data-action="folder" data-folder="${escapeHtml(group.path)}" aria-label="${escapeHtml(label)}">
    ${display.thumb?`<div class="thumb">${icon('Folder',36)}<img loading="lazy" alt="" src="${escapeHtml(group.cover)}"></div>`:''}
    <div class="details"><strong>${pinned.has(group.path)?`<span title="상단 고정됨">${icon('Pin',18,true)}</span>`:icon('Folder',18,true)}${escapeHtml(group.name)}</strong>
    <small>${detail.filter(Boolean).map(escapeHtml).join('<em>·</em>')}</small></div></button>`;
}
function metadata(v) {
  const overlay=display.thumb && display.overlay;
  const status=['','미재생','시청 중','완료'][v.status];
  const fresh=v.status===UNPLAYED && !v.seen;
  const badge=display.status && (fresh || v.status===COMPLETED);
  const text=fresh?'새 영상':'시청 완료';
  const symbol=fresh?'<i aria-hidden="true"></i>':icon('Check',14);
  const label=badge?`<span class="watchState">${symbol}${text}</span>`:sort===5?`<span>${status}</span>`:'';
  const parts={modified:date(v.modified),size:size(v.size),length:v.duration?time(v.duration):'',
    resolution:resolution(v),fps:frameRate(v),seen:v.seen?'재생 '+date(v.seen):label?'':status,path:v.path};
  return label+Object.entries(parts).filter(([key,value])=>display[key] && value)
    .map(([key,value])=>`<span${key==='length' && overlay?' class="timeFallback"':''}>${escapeHtml(value)}</span>`).join('');
}

let draft;
function optionsPanel() {
  draft={sort,ascending,list,flat:!!prefs.flat,display:{...display}};
  const pick=(key,value,label,symbol)=>`<button data-choice="${key}" data-value="${value}">${symbol?icon(symbol,18):''}${label}</button>`;
  const checkbox=(key,label)=>`<label><input type="checkbox" data-field="${key}" ${display[key]?'checked':''}>${label}</label>`;
  const density=Object.entries(densityFields).map(([key,[label,choices]])=>
    `<label>${label}<select aria-label="${label}" data-density="${key}">${choices.map(([value,text])=>
      `<option value="${value}" ${densityValue(key)===value?'selected':''}>${text}</option>`).join('')}</select></label>`
  ).join('');
  const options=sorts.map(([name,symbol],i)=>pick('sort',i,name,symbol)).join('');
  panel(`<div class="dialogTitle"><h3>보기 및 정렬</h3>${button('close','닫기','X')}</div>
    <div class="options">
      <h4>정렬 기준</h4>
      <div class="criteria">${options}</div>
      <div class="direction">${pick('ascending',true,'','ArrowUp')}${pick('ascending',false,'','ArrowDown')}</div>
      <div class="layoutChoice">
        <section><h4>배치</h4><div>${pick('list',false,'격자','LayoutGrid')}${pick('list',true,'목록','List')}</div></section>
        <section><h4>폴더 표시</h4><div>${pick('flat',false,'계층별')}${pick('flat',true,'한눈에')}</div></section>
      </div>
      <div class="densityChoices">${density}</div>
      <details><summary>표시 항목 ${icon('ChevronDown',18)}</summary>
        <div class="fields">${Object.entries(fields).map(([k,v])=>checkbox(k,v)).join('')}</div>
        ${checkbox('overlay','재생 시간을 썸네일 위에 표시')}
      </details>
    </div>
    <div class="optionFooter"><button data-action="close">취소</button><button class="primary" data-action="apply">적용</button></div>`);
  const el=$('#panel');
  $('#shade').className='optionsModal';
  el.setAttribute('aria-label','보기 및 정렬');
  const refresh=()=>{
    for(const b of el.querySelectorAll('[data-choice]')) {
      const key=b.dataset.choice, value=JSON.parse(b.dataset.value);
      b.setAttribute('aria-pressed',draft[key]===value);
      if(key==='ascending')b.innerHTML=icon(value?'ArrowUp':'ArrowDown',17)+sorts[draft.sort][value?2:3];
    }
    $('[data-field=overlay]').disabled=!draft.display.thumb || !draft.display.length;
  };
  for(const b of el.querySelectorAll('[data-choice]')) b.onclick=()=>{
    const field=b.dataset.choice, value=JSON.parse(b.dataset.value);
    if(field==='sort' && draft.sort!==value)draft.ascending=[1,5,7,9].includes(value);
    draft[field]=value;
    refresh();
  };
  for(const select of el.querySelectorAll('[data-density]'))select.onchange=()=>{
    const key=select.dataset.density;
    draft.display[key]=typeof defaults[key]==='number'?Number(select.value):select.value;
  };
  for(const input of el.querySelectorAll('[data-field]'))input.onchange=()=>{
    draft.display[input.dataset.field]=input.checked;refresh();
  };
  refresh();
}
function updateRates(oldRates,oldFolder=folder) {
  if(android && (oldRates!==needsRates() || (needsRates() && oldFolder!==folder))) {
    if(needsRates())toast('동영상 프레임률을 확인하고 있습니다');
    android.frameRates(needsRates(),folder||'');
  }
}
function setFolder(path) {
  const oldRates=needsRates(),oldFolder=folder;
  folder=path;
  const local=path && prefs.folderSort?.[path];
  const order=validOrder(local)?local:prefs;
  sort=order.sort||0;
  ascending=order.ascending??(sort===1);
  updateRates(oldRates,oldFolder);
}
function moveFolderSort(from,to) {
  let changed=false;
  for(const paths of [pinned,excluded])for(const key of [...paths]) {
    if(!key.startsWith(from))continue;
    paths.delete(key);
    if(to)paths.add(to+key.slice(from.length));
    changed=true;
  }
  if(changed)saveFolderOptions();
  if(!prefs.folderSort)return;
  for(const [key,value] of Object.entries(prefs.folderSort)) {
    if(!key.startsWith(from))continue;
    if(to)prefs.folderSort[to+key.slice(from.length)]=value;
    delete prefs.folderSort[key];
  }
  writeLocal('preferences',prefs);
}
function applyOptions() {
  const oldRates=needsRates(),oldFolder=folder;
  Object.assign(prefs,{list:draft.list,display:draft.display,flat:draft.flat});
  ({sort,ascending,list,display}=draft);
  if(folder) {
    prefs.folderSort??={};
    prefs.folderSort[folder]={sort,ascending};
  } else Object.assign(prefs,{sort,ascending});
  if(draft.flat && folder && !videos.some(v=>v.path===folder)) {
    folder=null;
    sort=prefs.sort||0;
    ascending=prefs.ascending??(sort===1);
  }
  updateRates(oldRates,oldFolder);
}
