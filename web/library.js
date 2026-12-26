'use strict';
const $ = s => document.querySelector(s);
const android = window.Lumi;
const escapeHtml = value => String(value).replace(/[&<>"']/g,c => '&#'+c.charCodeAt(0)+';');
const icon = (name,size=22,solid=false) => `<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 24 24" fill="${solid?'currentColor':'none'}" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">${paths[name]}</svg>`;
const button = (action,label,symbol,cls='',extra='') => `<button data-action="${action}" class="${cls}" aria-label="${label}" title="${label}" ${extra}>${icon(symbol,21)}</button>`;
const tabs = [['폴더','Folder'], ['동영상','SquarePlay'], ['즐겨찾기','Heart']];
const themeNames = ['시스템 설정','라이트','다크'];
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
  if (!bytes) return '';
  const i = bytes>=1073741824 ? 3 : bytes>=1048576 ? 2 : 1;
  return Number((bytes/1024**i).toFixed(1))+' '+['','KB','MB','GB'][i];
}
const title = v => escapeHtml(v.name.replace(/\.[^.]+$/,'') || v.name);
const ratio = v => Math.min(100,(v.position || 0) * 100/(v.duration||1));
const videoIndex=new Map();
const byId = id => videoIndex.get(id);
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
  } catch {
    if(!storageWarning)toast('저장 공간을 확인해 주세요. 일부 변경 사항을 저장하지 못했습니다.');
    storageWarning=true;
  }
}
const prefs=readLocal('preferences');
if(android?.readSettings)Object.assign(prefs,JSON.parse(android.readSettings()));
if(![0,1,2].includes(prefs.theme))delete prefs.theme;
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
function save(v) {
  const {favorite,position,seen}=v;
  state[v.id]={favorite,position,seen};
  writeLocal('video-state',state);
}
function applyTheme() {
  const dark=prefs.theme===2 || (!prefs.theme && matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.classList.toggle('dark',dark);
  $('meta[name=theme-color]').content=dark?'#191a1c':'#ffffff';
  if(android) android.theme(dark);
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
  if(prefs.nomedia!==false && v.nomedia)return false;
  return !!prefs.showHidden || (!v.name.startsWith('.') && !/(^|\/)\./.test(v.path));
}
function checkFolder() {
  if(folder&&!videos.some(v=>listed(v) && (prefs.flat?v.path===folder:v.path.startsWith(folder))))setFolder(null);
}
function renderHero() {
  const el=$('#banner');
  if(tab===2 || folder || !$('#searchBox').hidden){el.innerHTML='';return}
  const recent=[];
  for(const v of videos)if(v.position>0 && ratio(v)<99 && listed(v)) {
    if(recent.length===5 && v.seen<=recent[4].seen)continue;
    recent.push(v);
    recent.sort((a,b)=>b.seen-a.seen);
    if(recent.length>5)recent.pop();
  }
  if(!recent.length){el.innerHTML='';return}
  hero=(hero+recent.length)%recent.length;
  const v=recent[hero];
  el.innerHTML=`<article id="hero">
    <img alt="" src="${escapeHtml(v.thumb+(android?"&large=1":""))}" fetchpriority="high">
    <div class="heroContent">
      <div class="eyebrow">${icon('History',18)}이어보기</div>
      <h1>${title(v)}</h1>
      <div class="progress"><div><i style="width:${ratio(v)}%"></i></div>${time(v.position)} <span>/</span> ${time(v.duration)}</div>
      <button class="primary" data-action="play" data-id="${v.id}">${icon('Play',18,true)}이어 재생</button>
    </div>
    ${recent.length>1?`<div class="slides">
    ${button('prev','이전 영상','ChevronLeft')}
    <div>${recent.map((_,i)=>`<i class="${i===hero?'active':''}"></i>`).join('')}</div>
    ${button('next','다음 영상','ChevronRight')}</div>`:''}
  </article>`;
}
function card(v) {
  return `<article data-id="${v.id}" class="card">
    <button data-action="play" class="entry">
      ${display.thumb?`<div class="thumb">${icon('Film',32)}<img alt="" loading="lazy" src="${escapeHtml(v.thumb)}">
        ${display.length && display.overlay && v.duration?`<time>${time(v.duration)}</time>`:''}
        ${ratio(v)>0?`<i style="width:${ratio(v)}%"></i>`:''}
      </div>`:''}
      <div class="details"><strong>${display.extension?escapeHtml(v.name):title(v)}</strong><small>${metadata(v)}</small></div>
    </button>
    ${button('more','더보기','EllipsisVertical','more')}
  </article>`;
}
function empty(symbol,message,action='',label='') {
  return `<div class="empty">${icon(symbol,46)}<h3>${message}</h3>${action?`<button class="primary" data-action="${action}">${label}</button>`:''}</div>`;
}
const pageSize=72;
let displayedGroups=[],drawn=0,viewKey='',searchTimer;
const moreItems=$('#moreItems');
const moreObserver=new IntersectionObserver(entries=>{
  if(entries.some(entry=>entry.isIntersecting) && !moreItems.hidden && !current)loadMore();
},{rootMargin:'480px'});
function cardAt(i) {
  return i<displayedGroups.length?folderCard(displayedGroups[i]):card(visibleFiles[i-displayedGroups.length]);
}
function updateMore() {
  moreObserver.disconnect();
  moreItems.hidden=drawn>=displayedGroups.length+visibleFiles.length;
  if(!moreItems.hidden)moreObserver.observe(moreItems);
}
function loadMore() {
  const end=Math.min(drawn+pageSize,displayedGroups.length+visibleFiles.length);
  const fragment=document.createDocumentFragment();
  while(drawn<end)fragment.append(makeCard(cardAt(drawn++)));
  $('#items').append(fragment);
  updateMore();
}
function makeCard(html) {
  const template=document.createElement('template');
  template.innerHTML=html;
  const node=template.content.firstElementChild;
  node.sourceHTML=html;
  return node;
}
// Retain unchanged cards, including their decoded images and focus, across incremental updates.
function renderPage(box,groups,files,query) {
  const key=JSON.stringify([tab,folder,query,sort,ascending,prefs.flat,list,display]);
  const count=Math.min(key===viewKey?Math.max(drawn,pageSize):pageSize,groups.length+files.length);
  displayedGroups=groups;
  visibleFiles=files;
  const previous=new Map();
  for(const el of box.children) {
    const id=el.dataset.folder||el.dataset.id;
    if(id && key===viewKey)previous.set(id,el);
  }
  if(!previous.size)box.replaceChildren();
  else box.querySelector('.accessNote')?.remove();
  let cursor=box.firstElementChild;
  for(let i=0;i<count;i++) {
    const group=groups[i], file=files[i-groups.length];
    const id=group?group.path:file.id;
    let node=previous.get(id);
    const html=cardAt(i);
    if(!node || node.sourceHTML!==html)node=makeCard(html);
    if(node!==cursor)box.insertBefore(node,cursor);
    cursor=node.nextElementSibling;
  }
  while(cursor) {
    const next=cursor.nextElementSibling;
    cursor.remove();
    cursor=next;
  }
  drawn=count;
  viewKey=key;
  updateMore();
}
const normalized=name=>name.normalize('NFC').toLowerCase();
const searchNames=new WeakMap();
function matchName(v,query) {
  if(!searchNames.has(v))searchNames.set(v,normalized(v.name));
  return searchNames.get(v).includes(query);
}
let previousQuery='';
function render(refine=false) {
  clearTimeout(searchTimer);
  $('nav').innerHTML=tabs.map(([name,symbol],i)=>`<button data-action="tab" data-i="${i}" aria-pressed="${tab===i}">${icon(symbol,20)}${name}</button>`).join('');
  renderHero();
  const query=normalized($('#search').value.trim());
  const narrow=refine && previousQuery && query.startsWith(previousQuery);
  const items=narrow?visibleFiles.filter(v=>matchName(v,query)):
    videos.filter(v=>listed(v) && (!folder || (prefs.flat?v.path===folder:v.path.startsWith(folder)))
      && (tab!==2 || v.favorite) && (!query || matchName(v,query)));
  previousQuery=query;
  const {groups,files}=browse(items);
  if(!narrow)files.sort(compare);
  const label=query?'검색 결과':folder?escapeHtml(pathName(folder)):['폴더','모든 동영상','즐겨찾기'][tab];
  $('#heading').innerHTML=`${folder?button('back','폴더 목록','ArrowLeft'):''}<h2>${label}</h2>
  <b>${groups.length+files.length}</b>
  <div class="tools">
    <button data-action="sort" aria-label="보기 및 정렬" aria-haspopup="dialog">${icon('SlidersHorizontal',18)}${sorts[sort][0]}${icon(ascending?'ArrowUp':'ArrowDown',15)}</button>
    <span class="divider"></span>
    ${button('grid','격자 보기','LayoutGrid',list?'':'chosen')}
    ${button('list','목록 보기','List',list?'chosen':'')}
  </div>`;
  const box=$('#items');
  box.className=(list?'list':'grid')+(display.thumb?'':' compact');
  renderPage(box,groups,files,query);
  if(!items.length) {
    if(permission==='loading') box.innerHTML='<div class="loading"></div>'.repeat(4);
    else if(query) box.innerHTML=empty('Search','검색 결과가 없습니다','close-search','검색 닫기');
    else if(tab===2) box.innerHTML=empty('Heart','즐겨찾는 동영상이 없습니다');
    else if(permission==='denied') box.innerHTML=empty('FileVideo','동영상을 보려면 접근을 허용해 주세요','grant','동영상 접근 허용');
    else if(permission==='error') box.innerHTML=empty('RefreshCw','동영상을 불러올 수 없습니다','refresh','다시 시도');
    else box.innerHTML=android?empty('FolderOpen','동영상이 없습니다','refresh','새로고침'):empty('FolderOpen','동영상이 없습니다','open','파일 열기');
  }
  if(tab!==2 && !query && (permission==='limited' || (permission==='denied' && items.length))) {
    const label=permission==='limited'?'선택한 동영상만 표시 중':'전체 동영상 접근이 꺼져 있습니다';
    box.insertAdjacentHTML('afterbegin',`<div class="accessNote">${label}<button data-action="grant">권한 변경</button></div>`);
  }
  syncSelection();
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
  Object.assign(v,state[v.id]);
  // Metadata can arrive after playback starts, before the next progress save.
  if(current?.id===v.id) {
    const {favorite,seen,position}=current;
    current=Object.assign(v,{favorite,seen,position});
    $('.top b').textContent=v.name;
  }
  if(menuVideo?.id===v.id)menuVideo=v;
  videoIndex.set(v.id,v);
  return v;
}
function libraryLoaded(data,access) {
  permission=access;
  videoIndex.clear();
  videos=data.map(indexVideo);
  checkFolder();
  render();
}
function libraryDelta(updates,removed,access) {
  permission=access;
  for(const id of removed)videoIndex.delete(id);
  for(const v of updates)indexVideo(v);
  videos=Array.from(videoIndex.values());
  checkFolder();
  if(!current)render();
}
function hidePanel() {
  $('#shade').hidden=true;
  lastFocus?.focus({preventScroll:true});
}
function panel(content,anchor) {
  const modal=$('#panel'), shade=$('#shade');
  if(shade.hidden) lastFocus=document.activeElement;
  shade.hidden=false;
  modal.removeAttribute('aria-label');
  modal.innerHTML=content;
  modal.scrollTop=0;
  modal.style.cssText='';
  shade.className=anchor?'menu':'';
  if(anchor){
    const r=anchor.getBoundingClientRect();
    modal.style.left=Math.max(12,Math.min(innerWidth-modal.offsetWidth-12,r.right-modal.offsetWidth))+'px';
    modal.style.top=(r.bottom+modal.offsetHeight+12>innerHeight ? Math.max(10,r.top-modal.offsetHeight) : r.bottom+2)+'px';
  }
  modal.focus();
}
function dialog(title,body) {
  panel(`<div class="dialogTitle"><h3>${title}</h3>${button('close','닫기','X')}</div>${body}`);
}
function toggleFavorite(v) {
  v.favorite=!v.favorite; save(v); render();
  toast(v.favorite?'즐겨찾기에 추가했습니다':'즐겨찾기에서 삭제했습니다');
}
function navigate(i) {
  tab=i; setFolder(null); hero=0;
  $('#search').value=''; $('#searchBox').hidden=true;
  render(); window.scrollTo(0,0);
}
function back() {
  if(current && touchLocked)setTouchLock(false);
  else if(!$('#shade').hidden) hidePanel();
  else if(current && full)playerAction("fullscreen");
  else if(current)exitPlayer();
  else if(!$('#settingsPage').hidden) closeSettings();
  else if(selected) selectEntry(null);
  else if(!$('#searchBox').hidden) closeSearch();
  else if(folder) {setFolder(prefs.flat?null:parentPath(folder));render();window.scrollTo(0,0);}
  else if(tab) navigate(0);
  else if(android) android.finishApp();
}
function closeSearch() {
  $('#search').value=''; $('#searchBox').hidden=true; render();
}
$('#search').oninput=()=>{
  clearTimeout(searchTimer);
  if(videos.length<=300)return render();
  searchTimer=setTimeout(()=>render(true),110);
};
document.addEventListener('error',e=>{if(e.target.tagName==='IMG')e.target.hidden=true},true);
document.addEventListener('click',e=>{
  if(e.target===$('#shade'))return hidePanel();
  const b=e.target.closest('[data-action]');
  if(!b)return;
  const a=b.dataset.action, i=Number(b.dataset.i),v=byId(b.closest('[data-id]')?.dataset.id);
  if(selected && !b.closest('#selectionBar')) {
    if(b.matches('.entry')) return selectEntry(b);
    selectEntry(null);
  }
  if(!$('#shade').hidden) hidePanel();
  switch(a) {
    case 'home': return navigate(0);
    case 'tab': return navigate(i);
    case 'clear-cache': return confirmCache();
    case 'empty-cache': return android?.thumbnails(true);
    case 'more-items': return loadMore();
    case 'folder': setFolder(b.dataset.folder); render(); window.scrollTo(0,0); return;
    case 'back': return back();
    case 'search': $('#searchBox').hidden=false; $('#search').focus(); window.scrollTo(0,0); render(); return;
    case 'close-search': return closeSearch();
    case 'open': return android?android.pick():$('#file').click();
    case 'grant': return android.grant();
    case 'refresh': return android.refresh();
    case 'prev': case 'next': hero+=a==='prev'?-1:1; return renderHero();
    case 'play': return playVideo(v,!!b.closest('#hero'));
    case 'restart': return playVideo(v,true,0);
    case 'continue': return playVideo(v,true);
    case 'grid': case 'list': prefs.list=list=a==='list'; break;
    case 'sort': return optionsPanel();
    case 'apply': applyOptions();break;
    case 'settings': return openSettings();
    case 'general': case 'catalog': return settingsSection(a);
    case 'choose-theme': return chooseTheme();
    case 'choose-delay': return chooseDelay();
    case 'delay': prefs.hideDelay=i; return saveSettings();
    case 'theme': prefs.theme=i; applyTheme(); return saveSettings();
    case 'link-folder': return android.linkFolder();
    case 'unlink-folder': return android.unlinkFolder(b.dataset.key);
    case 'clear': case 'reset': return confirmSettings(a);
    case 'confirm': return updateSettings(b.dataset.option);
    case 'deselect': return selectEntry(null);
    case 'rename': case 'delete': return editSelected(a==='delete');
    case 'more':
      menuVideo=v;
      return panel(`<button data-action="favorite">${icon('Heart',18,v.favorite)}즐겨찾기 ${v.favorite?'해제':'추가'}</button><button data-action="info">${icon('Info',18)}파일 정보</button>`,b);
    case 'favorite': return toggleFavorite(menuVideo);
    case 'info': {
      const f=menuVideo;
      return dialog('파일 정보',`<p>${escapeHtml(f.name)}</p><dl>${[['경로',escapeHtml(f.path)],['해상도',resolution(f)],['프레임률',frameRate(f)],['크기',size(f.size)],['재생 시간',time(f.duration)],['수정 날짜',date(f.modified)]].map(([k,d])=>`<dt>${k}</dt><dd>${d||'—'}</dd>`).join('')}</dl>`);
    }
    default: if(current) playerAction(a); return;
  }
  writeLocal('preferences',prefs); render();
});
window.addEventListener('resize',()=>{if($('#shade').className==='menu'&&!$('#shade').hidden)hidePanel()});
