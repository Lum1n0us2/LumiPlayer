'use strict';
const $ = s => document.querySelector(s);
const android = window.Lumi;
const escapeHtml = value => String(value).replace(/[&<>"']/g,c => '&#'+c.charCodeAt(0)+';');
const icon = (name,size=22,solid=false) => `<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 24 24" fill="${solid?'currentColor':'none'}" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">${paths[name]}</svg>`;
const button = (action,label,symbol,cls='',extra='') => `<button data-action="${action}" class="${cls}" aria-label="${label}" title="${label}" ${extra}>${icon(symbol,21)}</button>`;
const tabs = [['폴더','Folder'], ['동영상','SquarePlay'], ['즐겨찾기','Heart']];
const themeNames = ['시스템 설정','라이트','다크','OLED 블랙'];
const pad = n => String(n).padStart(2,'0');
function time(sec) {
  const s=Math.floor(sec||0);
  return (s>=3600 ? Math.floor(s/3600)+':' : '')+pad(Math.floor(s/60)%60)+':'+pad(s%60);
}
function date(ms) {
  const d=new Date(ms);
  return ms ? `${d.getFullYear()}.${pad(d.getMonth()+1)}.${pad(d.getDate())}` : '';
}
function size(bytes) {
  if (!bytes || bytes<0) return '';
  if (bytes<1024) return bytes+' B';
  const i = bytes>=1073741824 ? 3 : bytes>=1048576 ? 2 : 1;
  return Number((bytes/1024**i).toFixed(1))+' '+['','KB','MB','GB'][i];
}
const title = v => escapeHtml(v.name.replace(/\.[^.]+$/,'') || v.name);
const ratio = v => Math.min(100,(v.position || 0) * 100/(v.duration||1));
const videoIndex=new Map();
const byId = id => videoIndex.get(id);
const temporary=id=>typeof id==='string' && id.startsWith('once_');
// An interrupted migration or a full WebView store must not block startup or player exit.
const record=value=>value!==null && typeof value==='object' && !Array.isArray(value);
function readLocal(key) {
  try {
    const data=JSON.parse(localStorage.getItem(key));
    if(record(data))return data;
  } catch {}
  return {};
}
let storageWarning=false;
function writeLocal(key,data) {
  try {
    if(data===undefined)localStorage.removeItem(key);
    else localStorage.setItem(key,JSON.stringify(data));
    return true;
  } catch {
    if(!storageWarning)toast('저장 공간을 확인해 주세요. 일부 변경 사항을 저장하지 못했습니다.');
    storageWarning=true;
    return false;
  }
}
const prefs=readLocal('preferences');
// Authentication belongs to the device. Never take it from a web preference or backup.
const privacySettings={appLock:false,lockMinutes:0,hideRecents:false,historyDays:0};
function readPrivacy(values) {
  if(!record(values))return;
  for(const key of ['appLock','hideRecents'])if(typeof values[key]==='boolean')privacySettings[key]=values[key];
  if([0,1,5].includes(values.lockMinutes))privacySettings.lockMinutes=values.lockMinutes;
  if([0,7,30,90].includes(values.historyDays))privacySettings.historyDays=values.historyDays;
}
if(android?.readSettings) {
  const nativeSettings=JSON.parse(android.readSettings());
  readPrivacy(nativeSettings);
  Object.assign(prefs,nativeSettings);
} else if(!android)readPrivacy({historyDays:readLocal('privacy').historyDays});
for(const key of Object.keys(privacySettings))delete prefs[key];
if(![0,1,2,3].includes(prefs.theme))delete prefs.theme;
for(const key of ['folderSort','display','videoModes','speeds'])if(!record(prefs[key]))delete prefs[key];
function validOrder(order) {
  return record(order) && Number.isInteger(order.sort) && order.sort>=0 && order.sort<sorts.length;
}
if(!validOrder(prefs))delete prefs.sort;
if(typeof prefs.ascending!=='boolean')delete prefs.ascending;
const state=readLocal('video-state');
for(const id of Object.keys(state))if(!record(state[id]))delete state[id];
let videos=[], visibleFiles=[], tab=0, folder=null, hero=0, sort=prefs.sort||0, list=!!prefs.list;
let ascending=prefs.ascending??(sort===1), display={...defaults,...prefs.display};
let permission='loading', menuVideo, lastFocus, toastTimer;
const UNPLAYED=1,WATCHING=2,COMPLETED=3;
const serviceHistory=android?.readHistory?new Map():null;
function historyEntry(v) {
  const position=Number.isFinite(v.position) && v.position>0 && v.position*1000<=2147483647?v.position:0;
  const seen=Number.isSafeInteger(v.seen) && v.seen>0?v.seen:0;
  // Before 1.0.2 a zero position could mean an error, a rewind or a normal end.
  const status=v.status===COMPLETED?COMPLETED:v.status===WATCHING || position?WATCHING:UNPLAYED;
  return {position:status===COMPLETED?0:position,seen,status};
}
function resumePosition(v) {
  return v?.status===WATCHING && (!v.duration || v.position<v.duration)?v.position:0;
}
// Import after interrupted restore and file moves. Do not acknowledge a failed
// WebView read as an empty legacy library. Native deltas can also come from backup.
function loadFavorites() {
  if(!android?.syncFavorites)return;
  try {
    const raw=localStorage.getItem('video-state');
    if(raw!==null && !record(JSON.parse(raw)))return;
    const values=Object.create(null);
    for(const [id,row] of Object.entries(state))if(row.favorite===true && !temporary(id))values[id]=true;
    const ids=JSON.parse(android.syncFavorites(JSON.stringify({initial:true,values})));
    if(!Array.isArray(ids))throw Error();
    const favorites=new Set(ids);
    let changed=false;
    for(const id of Object.keys(values))if(!favorites.has(id)){
      delete state[id].favorite;
      changed=true;
    }
    for(const id of favorites)if(!values[id] && !temporary(id)){
      (state[id]??={}).favorite=true;
      changed=true;
    }
    if(changed)writeLocal('video-state',state);
  } catch {toast('즐겨찾기를 동기화하지 못해 기존 목록을 표시합니다.')}
}
function loadHistory() {
  loadFavorites();
  if(!serviceHistory)return;
  const legacy=Object.create(null);
  for(const [id,v] of Object.entries(state)) {
    const entry=historyEntry(v);
    if(entry.position || entry.seen || entry.status!==UNPLAYED)legacy[id]=entry;
  }
  let migrated=false;
  if(Object.keys(legacy).length) {
    try {migrated=android.importHistory?.(JSON.stringify(legacy))}
    catch {toast('이전 재생 기록을 옮기지 못했습니다.')}
  }
  try {
    const entries=JSON.parse(android.readHistory());
    if(!record(entries))return;
    for(const [id,v] of Object.entries(entries))if(record(v))serviceHistory.set(id,historyEntry(v));
    // Only drop old progress once the service has persisted it. Keep favorites here.
    if(migrated) {
      for(const id of Object.keys(legacy)) {
        const {favorite,bannerDismissedAt}=state[id];
        if(favorite || bannerDismissedAt!==undefined)state[id]={favorite,bannerDismissedAt};
        else delete state[id];
      }
      writeLocal('video-state',state);
    }
  } catch {toast('이전 재생 기록을 불러오지 못했습니다.')}
}
function nativeHistory(id,position,seen,status) {
  if(!serviceHistory || temporary(id) || (privateMode && current?.id===id))return;
  const entry=historyEntry({position,seen,status});
  serviceHistory.set(id,entry);
  const v=byId(id);
  if(v)Object.assign(v,entry);
  if(current?.id===id && current!==v)Object.assign(current,entry);
  if(v && !current){hero=0;render()}
}
function save(v) {
  if(temporary(v.id) || (privateMode && current?.id===v.id))return;
  const item=state[v.id]??={};
  item.favorite=v.favorite;
  // The native service alone checkpoints playback, including during background audio.
  if(!serviceHistory)Object.assign(item,historyEntry(v));
  writeLocal('video-state',state);
}
function applyTheme() {
  const oled=prefs.theme===3;
  const dark=oled || prefs.theme===2 || (!prefs.theme && matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.classList.toggle('dark',dark);
  document.documentElement.classList.toggle('oled',oled);
  $('meta[name=theme-color]').content=oled?'#000000':dark?'#191a1c':'#ffffff';
  if(android) android.theme(dark,oled);
}
matchMedia('(prefers-color-scheme: dark)').addListener(applyTheme);
applyTheme();
document.querySelectorAll('[data-icon]').forEach(el=>el.insertAdjacentHTML('afterbegin',icon(el.dataset.icon)));
function toast(message) {
  $('#toast').textContent=message;
  $('#toast').hidden=false;
  clearTimeout(toastTimer);
  toastTimer=setTimeout(()=>$('#toast').hidden=true,2300);
}
// A hidden ancestor hides its entire subtree, including matches in search and favorites.
function listed(v) {
  if(excludedPath(v.path))return false;
  if(prefs.nomedia!==false && v.nomedia)return false;
  return !!prefs.showHidden || (!v.name.startsWith('.') && !/(^|\/)\./.test(v.path));
}
function checkFolder() {
  while(folder && !videos.some(v=>listed(v) && (prefs.flat?v.path===folder:v.path.startsWith(folder))))upFolder();
}
function renderHero() {
  const el=$('#banner');
  if(prefs.showBanner===false || tab===2 || folder || !$('#searchBox').hidden){el.innerHTML='';return}
  const recent=[];
  for(const v of videos)if(resumePosition(v)>0 && state[v.id]?.bannerDismissedAt!==v.seen && listed(v)) {
    if(recent.length===5 && v.seen<=recent[4].seen)continue;
    recent.push(v);
    recent.sort((a,b)=>b.seen-a.seen);
    if(recent.length>5)recent.pop();
  }
  if(!recent.length){el.innerHTML='';return}
  hero=(hero+recent.length)%recent.length;
  const v=recent[hero];
  el.innerHTML=`<article id="hero" aria-label="이어보기 ${hero+1} / ${recent.length}">
    <img alt="" src="${escapeHtml(v.thumb+(android?"&large=1":""))}" fetchpriority="high">
    <div class="heroContent">
      <div class="heroHead">
        <div class="eyebrow">${icon('History',18)}이어보기</div>
        <button data-action="recent" aria-label="최근 재생 전체 보기" aria-haspopup="dialog">전체 보기${icon('ChevronRight',16)}</button>
        ${button('dismiss-banner','이 영상만 배너에서 빼기','X','','data-id="'+escapeHtml(v.id)+'"')}
      </div>
      <h1>${title(v)}</h1>
      <div class="progress"><div><i style="width:${ratio(v)}%"></i></div>${time(v.position)} <span>/</span> ${time(v.duration)}</div>
      <div class="heroFooter">
        <button class="primary" data-action="play" data-id="${escapeHtml(v.id)}">${icon('Play',18,true)}이어 재생</button>
        ${recent.length>1?`<div class="slides">
          ${button('prev','이전 영상','ChevronLeft')}
          <div>${recent.map((_,i)=>`<i class="${i===hero?'active':''}"></i>`).join('')}</div>
          ${button('next','다음 영상','ChevronRight')}</div>`:''}
      </div>
    </div>
  </article>`;
}
function dismissBanner(v) {
  if(!v || !resumePosition(v))return;
  // A canceled resume prompt is not a new viewing. Only a playback checkpoint
  // changes the watch date, even when playback happens with the WebView closed.
  (state[v.id]??={}).bannerDismissedAt=v.seen;
  save(v);
  renderHero();
  ($('#hero .primary') || $('[data-action=settings]')).focus({preventScroll:true});
  toast('배너에서 뺐습니다. 다시 재생하면 표시됩니다.');
}

function showRecent(index=0) {
  const entries=videos.filter(v=>listed(v) && !temporary(v.id) && (v.seen || v.status!==UNPLAYED))
    .sort((a,b)=>b.seen-a.seen);
  const start=Math.floor(Math.min(index,Math.max(0,entries.length-1))/pageSize)*pageSize;
  const rows=entries.slice(start,start+pageSize).map((v,i)=>{
    const detail=v.status===COMPLETED?'시청 완료':resumePosition(v)?time(v.position)+'에서 이어보기':'다시 재생';
    return `<li data-id="${escapeHtml(v.id)}">
      <button data-action="recent-play">
        <img alt="" loading="lazy" src="${escapeHtml(v.thumb)}">
        <span>${escapeHtml(v.name)}<small>${[date(v.seen),detail].filter(Boolean).join(' · ')}</small></span>
      </button>
      ${button('forget',escapeHtml(v.name)+' 재생 기록 삭제','Trash2','','data-i="'+(start+i)+'"')}
    </li>`;
  }).join('');
  const pages=entries.length<=pageSize?'':`<div class="recentPages">
    <button data-action="recent" data-i="${start-pageSize}" ${start?'':'disabled'}>이전</button>
    <span>${1+start/pageSize} / ${Math.ceil(entries.length/pageSize)}</span>
    <button data-action="recent" data-i="${start+pageSize}" ${start+pageSize>=entries.length?'disabled':''}>다음</button>
  </div>`;
  dialog('최근 재생 전체 보기',rows?`<ol class="recentList">${rows}</ol>${pages}`:'<p>최근 재생한 영상이 없습니다.</p>');
  $('#panel').setAttribute('aria-label','최근 재생 전체 보기');
  if(index>start)$('#panel .recentList')?.children[Math.min(index,entries.length-1)-start]
    ?.querySelector('button').focus();
}
function playRecent(v) {
  if(!v || !listed(v))return;
  if(!$('#settingsPage').hidden) {
    section='root';
    closeSettings();
  }
  playVideo(v,true);
}
function confirmForget(v,index) {
  if(!v)return showRecent(index);
  dialog('재생 기록을 삭제할까요?',`<p>${escapeHtml(v.name)}</p>
    <p>이 영상의 재생 위치와 시청 기록을 지웁니다. 즐겨찾기와 북마크는 유지됩니다.</p>
    <div class="confirm" data-id="${escapeHtml(v.id)}">
      <button data-action="recent" data-i="${index}">취소</button>
      <button class="primary" data-action="forget-confirm" data-i="${index}">기록 삭제</button>
    </div>`);
}
function forgetRecent(v,index) {
  if(!v || temporary(v.id))return showRecent(index);
  if(serviceHistory && !android.clearHistory?.(v.id)) {
    toast('재생 기록을 삭제하지 못했습니다.');
    return showRecent(index);
  }
  serviceHistory?.delete(v.id);
  Object.assign(v,historyEntry({}));
  // Preview fixtures carry their own progress, so persist explicit empty values.
  if(!serviceHistory)state[v.id]={favorite:v.favorite,...historyEntry(v)};
  else if(v.favorite)state[v.id]={favorite:true};
  else delete state[v.id];
  const saved=writeLocal('video-state',state);
  hero=0;
  render();
  showRecent(index);
  if(saved)toast('재생 기록을 삭제했습니다.');
}
function mediaKey(i) {
  return displayedGroups[i]?.path ?? visibleFiles[i-displayedGroups.length].id;
}
function bindMedia(i,node) {
  const group=displayedGroups[i],v=group||visibleFiles[i-displayedGroups.length];
  if(!node || !!group!==node.classList.contains('folder')) {
    node=document.createElement(group?'button':'article');
    node.className=group?'entry folder':'card';
    if(group)node.dataset.action='folder';
    else node.innerHTML=`<button data-action="play" class="entry"></button>
      ${button('more','','EllipsisVertical','more','aria-haspopup="dialog"')}`;
    const entry=group?node:node.firstElementChild;
    entry.insertAdjacentHTML('beforeend','<div class="details"><strong></strong><small></small></div>');
  }
  const entry=group?node:node.firstElementChild;
  let thumb=entry.querySelector('.thumb');
  if(display.thumb) {
    if(!thumb) {
      entry.insertAdjacentHTML('afterbegin',`<div class="thumb">${icon(group?'Folder':'Film',group?36:32)}
        <img alt="" loading="lazy">${group?'':'<time hidden></time><i hidden></i>'}</div>`);
      thumb=entry.firstElementChild;
    }
    const image=thumb.querySelector('img'),src=group?v.cover:v.thumb;
    if(image.getAttribute('src')!==src) {
      image.hidden=false;
      image.src=src;
    }
    if(!group) {
      const label=thumb.querySelector('time'),progress=thumb.querySelector('i'),percent=ratio(v);
      label.hidden=!(display.length && display.overlay && v.duration);
      if(!label.hidden)label.textContent=time(v.duration);
      progress.hidden=percent<=0;
      if(percent>0)progress.style.width=percent+'%';
    }
  } else thumb?.remove();
  const details=entry.querySelector('.details');
  if(group) {
    const pinnedHere=pinned.has(v.path);
    const fields=[`동영상 ${v.count}개`,display.size?size(v.size):'',prefs.flat?v.path:''].filter(Boolean);
    node.dataset.folder=v.path;
    node.setAttribute('aria-label',[v.name,pinnedHere?'상단 고정됨':'',...fields].filter(Boolean).join(', '));
    details.firstElementChild.innerHTML=(pinnedHere?`<span title="상단 고정됨">${icon('Pin',18,true)}</span>`:
      icon('Folder',18,true))+escapeHtml(v.name);
    details.lastElementChild.innerHTML=fields.map(escapeHtml).join('<em>·</em>');
  } else {
    node.dataset.id=v.id;
    const more=node.lastElementChild;
    more.setAttribute('aria-label',more.title=v.name+' 더보기');
    details.firstElementChild.innerHTML=display.extension?escapeHtml(v.name):title(v);
    details.lastElementChild.innerHTML=metadata(v);
  }
  syncEntrySelection(entry);
  return node;
}
function empty(symbol,message,action='',label='') {
  return `<div class="empty">${icon(symbol,46)}<h3>${message}</h3>${action?`<button class="primary" data-action="${action}">${label}</button>`:''}</div>`;
}
const pageSize=72;
let displayedGroups=[],resultVideos=[],searchTimer;
const mediaRows=new WindowedList($('#items'),window,mediaKey,bindMedia);
// Each parent keeps its own anchor even when a child uses a different sort order.
const folderViews=new Map();
let pendingView;
const orderedKeys=()=>displayedGroups.map(g=>g.path).concat(visibleFiles.map(v=>v.id));
function folderAnchor() {
  if(!scrollY)return {first:-1};
  const node=[...$('#items').children].find(el=>el.itemKey!==undefined && el.getBoundingClientRect().bottom>0);
  return node?{keys:orderedKeys(),first:node.itemIndex,offset:node.getBoundingClientRect().top}:{first:-1};
}
function rememberFolder() {
  folderViews.set(folder,folderAnchor());
}
function rememberBeforeRescan() {
  if(!scrollY || current || pendingView || $('#library').hidden)return;
  pendingView=folderAnchor();
}
function upFolder() {
  setFolder(prefs.flat?null:parentPath(folder));
  pendingView=folderViews.get(folder) || {first:-1};
  folderViews.delete(folder);
}
function restoreFolder() {
  if(!pendingView || current || $('#library').hidden)return;
  const {keys,first,offset}=pendingView;
  pendingView=null;
  if(first<0 || !mediaRows.size)return window.scrollTo(0,0);
  const positions=new Map(orderedKeys().map((key,i)=>[key,i]));
  let target=positions.get(keys[first]);
  if(target===undefined && keys.length===1) {
    // A video visible in the right pane may be inside a folder in single-pane mode.
    const path=byId(keys[0])?.path;
    const group=path && displayedGroups.find(g=>prefs.flat?path===g.path:path.startsWith(g.path));
    if(group)target=positions.get(group.path);
    else if(!pane.hidden) {
      const video=visibleFiles.find(v=>prefs.flat?v.path===keys[0]:v.path.startsWith(keys[0]));
      if(video)target=positions.get(video.id);
    }
  }
  // Prefer the next surviving neighbor at equal distance. Indices alone drift after a rescan.
  for(let d=1;target===undefined && d<keys.length;d++)
    target=positions.get(keys[first+d]) ?? positions.get(keys[first-d]);
  target??=Math.min(first,positions.size-1);
  const node=mediaRows.item(target);
  const bounds=node.getBoundingClientRect();
  window.scrollBy(0,bounds.top-Math.max(1-bounds.height,Math.min(offset,innerHeight-48)));
}
const normalized=name=>name.normalize('NFC').toLowerCase();
const searchNames=new WeakMap();
function matchName(v,query) {
  let name=searchNames.get(v);
  if(name===undefined) {
    name=normalized(v.path?v.name+'\n'+v.path:v.name);
    searchNames.set(v,name);
  }
  return name.includes(query);
}
let previousQuery='';
function render(refine=false) {
  clearTimeout(searchTimer);
  $('nav').innerHTML=tabs.map(([name,symbol],i)=>`<button data-action="tab" data-i="${i}" aria-pressed="${tab===i}">${icon(symbol,20)}${name}</button>`).join('')+
    `<button data-action="playlists" aria-haspopup="dialog">${icon('Playlist',20)}재생목록</button>`;
  renderHero();
  const query=normalized($('#search').value.trim());
  if(query!==previousQuery && !pendingView && !current)window.scrollTo(0,0);
  const narrow=refine && previousQuery && query.startsWith(previousQuery);
  const items=narrow?visibleFiles.filter(v=>listed(v) && matchName(v,query)):
    videos.filter(v=>listed(v) && (!folder || (prefs.flat?v.path===folder:v.path.startsWith(folder)))
      && (tab!==2 || v.favorite) && (!query || matchName(v,query)));
  previousQuery=query;
  resultVideos=items;
  const {groups,files}=arrangeLibrary(items,query);
  if(!narrow)files.sort(compare);
  const label=query?'검색 결과':folder?escapeHtml(pathName(folder)):[pane.hidden?'폴더':'모든 동영상','모든 동영상','즐겨찾기'][tab];
  $('#heading').innerHTML=`${folder && pane.hidden?button('back','폴더 목록','ArrowLeft'):''}<h2>${label}</h2>
  <b>${groups.length+files.length}</b>
  <div class="tools">
    <button data-action="sort" aria-label="보기 및 정렬" aria-haspopup="dialog">${icon('SlidersHorizontal',18)}${sorts[sort][0]}${icon(ascending?'ArrowUp':'ArrowDown',15)}</button>
    <span class="divider"></span>
    ${button('grid','격자 보기','LayoutGrid',list?'':'chosen')}
    ${button('list','목록 보기','List',list?'chosen':'')}
  </div>`;
  const box=$('#items');
  box.className=(list?'list':'grid')+(display.thumb?'':' compact');
  applyDensity(box);
  $('[data-action=grid]').setAttribute('aria-pressed',!list);
  $('[data-action=list]').setAttribute('aria-pressed',list);
  if(box.previousElementSibling?.matches('.accessNote'))box.previousElementSibling.remove();
  if(tab!==2 && !query && (permission==='limited' || (permission==='denied' && items.length))) {
    const label=permission==='limited'?'선택한 동영상만 표시 중':'전체 동영상 접근이 꺼져 있습니다';
    box.insertAdjacentHTML('beforebegin',`<div class="accessNote">${label}<button data-action="grant">권한 변경</button></div>`);
  }
  displayedGroups=groups;
  visibleFiles=files;
  const columns=list?1:Number(box.style.getPropertyValue('--columns'))||1;
  const gap=list?0:parseFloat(getComputedStyle(box).rowGap)||0;
  const typical=list?96:display.thumb?box.clientWidth/columns*.56+75+gap:84+gap;
  mediaRows.update(groups.length+files.length,columns,gap,typical);
  if(!items.length) {
    if(permission==='loading') box.innerHTML='<div class="loading"></div>'.repeat(4);
    else if(query) box.innerHTML=empty('Search','검색 결과가 없습니다','close-search','검색 닫기');
    else if(tab===2) box.innerHTML=empty('Heart','즐겨찾는 동영상이 없습니다');
    else if(permission==='denied') box.innerHTML=empty('FileVideo','동영상을 보려면 접근을 허용해 주세요','grant','동영상 접근 허용');
    else if(permission==='error') box.innerHTML=empty('RefreshCw','동영상을 불러올 수 없습니다','refresh','다시 시도');
    else box.innerHTML=android?empty('FolderOpen','동영상이 없습니다','refresh','새로고침'):empty('FolderOpen','동영상이 없습니다','open','파일 열기');
  }
  syncSelection();
  restoreFolder();
  noteAnchor();
}
let libraryParts=[];
function libraryPart(part,first) {
  if(first)libraryParts=[];
  libraryParts.push(...part);
}
function takeLibraryParts() {
  const rows=libraryParts;
  libraryParts=[];
  return rows;
}
function indexVideo(v) {
  v.path=v.path??v.folder+'/';
  searchNames.delete(v);
  const saved=state[v.id];
  if(saved?.favorite!==undefined)v.favorite=!!saved.favorite;
  const playback=serviceHistory?.get(v.id);
  if(!playback && !saved && !v.position && !v.seen && !v.status) {
    // The common case on a fresh scan does not need a temporary history object.
    v.position=v.seen=0;
    v.status=UNPLAYED;
  } else Object.assign(v,playback || historyEntry(saved || v));
  if(privacySettings.historyDays && v.seen && v.seen<=Date.now()-privacySettings.historyDays*86400000)
    Object.assign(v,historyEntry({}));
  // Metadata can arrive after playback starts, before the next progress save.
  if(current?.id===v.id && !privateMode) {
    const {favorite,seen,position,status}=current;
    current=Object.assign(v,{favorite,seen,position,status});
    $('.top b').textContent=v.name;
  }
  if(menuVideo?.id===v.id)menuVideo=v;
  videoIndex.set(v.id,v);
  return v;
}
function libraryLoaded(data,access) {
  rememberBeforeRescan();
  permission=access;
  videoIndex.clear();
  videos=data.map(indexVideo);
  filterQueue();
  checkFolder();
  if(!privateMode)render();
}
function libraryDelta(updates,removed,access) {
  rememberBeforeRescan();
  permission=access;
  for(const id of removed)videoIndex.delete(id);
  for(const v of updates)indexVideo(v);
  videos=Array.from(videoIndex.values());
  filterQueue();
  checkFolder();
  if(!current)render();
}
function hidePanel() {
  $('#capturedFrame')?.remove();
  if($('#shade').parentElement!==document.body)document.body.append($('#shade'));
  $('#shade').hidden=true;
  lastFocus?.focus({preventScroll:true});
}
function panel(content,anchor) {
  const modal=$('#panel'), shade=$('#shade');
  if(shade.hidden) lastFocus=document.activeElement;
  shade.hidden=false;
  modal.removeAttribute('aria-label');
  modal.innerHTML=content;
  modal.setAttribute('aria-label',modal.querySelector('h3')?.textContent || anchor?.getAttribute('aria-label') || '메뉴');
  modal.scrollTop=0;
  modal.style.cssText='';
  shade.className=anchor?'menu':'';
  if(anchor){
    const r=anchor.getBoundingClientRect();
    const area=shade.getBoundingClientRect();
    modal.style.left=Math.max(12,Math.min(area.width-modal.offsetWidth-12,r.right-area.left-modal.offsetWidth))+'px';
    modal.style.top=(r.bottom+modal.offsetHeight+12>innerHeight ? Math.max(10,r.top-modal.offsetHeight) : r.bottom+2)+'px';
  }
  modal.focus();
}
function dialog(title,body) {
  panel(`<div class="dialogTitle"><h3>${title}</h3>${button('close','닫기','X')}</div>${body}`);
}
function showFileInfo(f) {
  return dialog('파일 정보',`<p>${escapeHtml(f.name)}</p><dl>${[['경로',escapeHtml(f.path||'')],['해상도',resolution(f)],['프레임률',frameRate(f)],['크기',size(f.size)],['재생 시간',time(f.duration)],['수정 날짜',date(f.modified)]].map(([k,d])=>`<dt>${k}</dt><dd>${d||'—'}</dd>`).join('')}</dl>`);
}
function toggleFavorite(v) {
  if(temporary(v.id))return;
  if(android?.syncFavorites) {
    try {
      const result=android.syncFavorites(JSON.stringify({values:{[v.id]:!v.favorite}}));
      if(!result)throw Error();
    } catch {return toast('즐겨찾기를 저장하지 못했습니다. 저장 공간을 확인해 주세요.')}
  }
  v.favorite=!v.favorite; save(v); render();
  toast(v.favorite?'즐겨찾기에 추가했습니다':'즐겨찾기에서 삭제했습니다');
}
function navigate(i) {
  folderViews.clear();
  pendingView=null;
  tab=i; setFolder(null); hero=0;
  $('#search').value=''; $('#searchBox').hidden=true;
  render(); window.scrollTo(0,0);
}
function back() {
  if(barDrag)cancelGesture();
  else if(current && touchLocked)setTouchLock(false);
  else if(!$('#shade').hidden) hidePanel();
  else if(current && full)playerAction("fullscreen");
  else if(current)exitPlayer();
  else if(!$('#settingsPage').hidden) closeSettings();
  else if(selected.size) selectEntry(null);
  else if(!$('#searchBox').hidden) closeSearch();
  else if(folder) {upFolder();render()}
  else if(tab) navigate(0);
  else if(android) android.finishApp();
}
function closeSearch() {
  $('#search').value=''; $('#searchBox').hidden=true; render();
}
$('#search').oninput=()=>{
  if(selected.size)selectEntry(null);
  clearTimeout(searchTimer);
  if(videos.length<=300)return render();
  searchTimer=setTimeout(()=>render(true),70);
};
document.addEventListener('error',e=>{if(e.target.tagName==='IMG')e.target.hidden=true},true);
document.addEventListener('click',e=>{
  if(e.target===$('#shade'))return hidePanel();
  const b=e.target.closest('[data-action]');
  if(!b)return;
  const a=b.dataset.action, i=Number(b.dataset.i),v=byId(b.closest('[data-id]')?.dataset.id);
  if(selected.size && !b.closest('#selectionBar,#panel')) {
    if(b.matches('.entry')) return selectEntry(b);
    selectEntry(null);
  }
  if(!$('#shade').hidden) hidePanel();
  switch(a) {
    case 'home': return navigate(0);
    case 'tab': return navigate(i);
    case 'clear-cache': return confirmCache();
    case 'empty-cache': return android?.thumbnails(true);
    case 'sibling': setFolder(b.dataset.path);render();window.scrollTo(0,0);return;
    case 'folder': rememberFolder(); setFolder(b.dataset.folder); render(); window.scrollTo(0,0); return;
    case 'back': return back();
    case 'search': $('#searchBox').hidden=false; $('#search').focus(); window.scrollTo(0,0); render(); return;
    case 'close-search': return closeSearch();
    case 'open': return android?android.pick():$('#file').click();
    case 'grant': return android.grant();
    case 'refresh': return android.refresh();
    case 'prev': case 'next': hero+=a==='prev'?-1:1; return renderHero();
    case 'dismiss-banner': return dismissBanner(v);
    case 'recent': return showRecent(i||0);
    case 'recent-play': return playRecent(v);
    case 'forget': return confirmForget(v,i);
    case 'forget-confirm': return forgetRecent(v,i);
    case 'play': return playVideo(v,!!b.closest('#hero'));
    case 'restart': return playVideo(v,true,0);
    case 'continue': return playVideo(v,true);
    case 'grid': case 'list': prefs.list=list=a==='list'; break;
    case 'sort': return optionsPanel();
    case 'apply': applyOptions();break;
    case 'settings': return openSettings();
    case 'general': case 'catalog': case 'gestures': case 'privacy': return settingsSection(a);
    case 'backup-export': case 'backup-import':
      return android?.backup?.(a==='backup-export',JSON.stringify({preferences:prefs,'video-state':state}));
    case 'choose-theme': return chooseTheme();
    case 'choose-delay': return chooseDelay();
    case 'delay': prefs.hideDelay=i; return saveSettings();
    case 'theme': prefs.theme=i; applyTheme(); return saveSettings();
    case 'reset-layout': return askLayoutReset();
    case 'restore-layout': return restoreLayout();
    case 'clear': case 'reset': return confirmSettings(a);
    case 'confirm': return updateSettings(b.dataset.option);
    case 'excluded-folders': return excludedFolders();
    case 'restore-folder': return restoreExcluded(b.dataset.path);
    case 'deselect': return selectEntry(null);
    case 'select-all': return selectAll();
    case 'playlists': return openPlaylists([]);
    case 'playlist-add': {
      const ids=selection().files.map(v=>v.id);
      selectEntry(null);
      if(ids.length)openPlaylists(ids);
      return;
    }
    case 'selection-more': return selectionMenu(b);
    case 'pin': case 'exclude': case 'remove': case 'rename':
    case 'move': case 'copy': case 'share': case 'delete': return editSelected(a);
    case 'more':
      menuVideo=v;
      return panel(`<button data-action="favorite">${icon('Heart',18,v.favorite)}즐겨찾기 ${v.favorite?'해제':'추가'}</button>
        <button data-action="private-play">${icon('Lock',18)}기록 없이 재생</button>
        <button data-action="info">${icon('Info',18)}파일 정보</button>`,b);
    case 'private-play': return playPrivate(menuVideo);
    case 'favorite': return toggleFavorite(menuVideo);
    case 'info': return showFileInfo(menuVideo);
    default: if(current) playerAction(a); return;
  }
  writeLocal('preferences',prefs); render();
});
window.addEventListener('resize',()=>{if($('#shade').className==='menu'&&!$('#shade').hidden)hidePanel()});
