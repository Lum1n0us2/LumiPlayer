'use strict';
let libraryScroll=0, section='root';
const themeIcons=['Monitor','Sun','Moon'];
const hideDelays=[2,3,5,10,0];
const hideDelay=()=>hideDelays.includes(prefs.hideDelay)?prefs.hideDelay:3;
const delayLabel=seconds=>seconds?seconds+'초':'계속 표시';
function refreshSettings() {
  const theme=prefs.theme||0;
  $('#currentDelay').textContent=delayLabel(hideDelay());
  $('#currentTheme').textContent=themeNames[theme];
  $('[data-action=choose-theme] svg').outerHTML=icon(themeIcons[theme]);
  $('#backgroundAudio').checked=!!prefs.backgroundAudio;
  $('#autoResume').checked=!!prefs.autoResume;
  $('#autoNext').checked=prefs.autoNext!==false;
  $('#nomedia').checked=prefs.nomedia!==false;
  $('#showHidden').checked=!!prefs.showHidden;
  if(section==='catalog' && android?.thumbnails) {
    $('#thumbCache').hidden=false;
    android.thumbnails(false);
  }
  if(section==='catalog' && android?.linkedFolders) {
    const links=JSON.parse(android.linkedFolders());
    $('#linkedFolders').hidden=!links.length && !prefs.showHidden && prefs.nomedia!==false;
    $('#linkedPaths').innerHTML=links.map(link=>`<div><span>${escapeHtml(link.path)}</span>
      <button data-action="unlink-folder" data-key="${escapeHtml(link.key)}" aria-label="${escapeHtml(link.path)} 연결 해제">해제</button></div>`).join('');
  }
}
function cacheInfo(bytes,cleared) {
  $('#cacheUsage').textContent='저장 공간 '+(size(bytes)||'0 B');
  if(cleared)toast('썸네일 캐시를 비웠습니다');
}
function confirmCache() {
  dialog('썸네일 캐시를 비울까요?',`<p>동영상과 재생 기록은 유지됩니다. 썸네일은 필요할 때 다시 만듭니다.</p>
    <div class="confirm"><button data-action="close">취소</button><button class="primary" data-action="empty-cache">비우기</button></div>`);
}
function saveSettings(filterChanged=false) {
  localStorage.setItem('preferences',JSON.stringify(prefs));
  android?.saveSettings?.(prefs.theme||0,prefs.nomedia!==false,!!prefs.showHidden,!!prefs.backgroundAudio,
    !!prefs.autoResume,prefs.autoNext!==false,hideDelay());
  refreshSettings();
  if(filterChanged){checkFolder();render()}
}
for(const key of ['nomedia','showHidden','backgroundAudio','autoResume','autoNext']) {
  $('#'+key).onchange=e=>{prefs[key]=e.target.checked;saveSettings(key==='nomedia'||key==='showHidden')};
}
function chooseDelay() {
  dialog('조작 버튼 자동 숨김',`<div class="themes delays">${hideDelays.map(seconds=>
    `<button data-action="delay" data-i="${seconds}" aria-pressed="${seconds===hideDelay()}">${delayLabel(seconds)}${seconds===hideDelay()?icon('Check',20):''}</button>`
  ).join('')}</div>`);
  $('.delays [aria-pressed=true]').focus();
}
function chooseTheme() {
  dialog('테마',`<div class="themes">${themeNames.map((name,i)=>
    `<button data-action="theme" data-i="${i}" aria-pressed="${i===(prefs.theme||0)}">${icon(themeIcons[i],20)}${name}${i===(prefs.theme||0)?icon('Check',20):''}</button>`
  ).join('')}</div>`);
  $('#panel').setAttribute('aria-label','테마');
  $('.themes [aria-pressed=true]').focus();
}
function settingsSection(next) {
  const previous=section;
  section=next;
  $('#settingsPage h2').textContent={root:'설정',general:'일반',catalog:'목록'}[section];
  $('#settingsRoot').hidden=section!=='root';
  $('#settingsGeneral').hidden=section!=='general';
  $('#settingsCatalog').hidden=section!=='catalog';
  refreshSettings();
  window.scrollTo(0,0);
  const focus=section==='root' && previous!=='root' ? `[data-action="${previous}"]` : '#settingsPage [data-action=back]';
  $(focus).focus({preventScroll:true});
}
function openSettings() {
  libraryScroll=window.scrollY;
  $('#library').hidden=true;
  $('#settingsPage').hidden=false;
  settingsSection('root');
}
function closeSettings() {
  if(section!=='root')return settingsSection('root');
  $('#settingsPage').hidden=true;
  $('#library').hidden=false;
  window.scrollTo(0,libraryScroll);
  $('[data-action=settings]').focus({preventScroll:true});
}
function confirmSettings(option) {
  const clear=option==='clear';
  dialog(clear?'사용 기록을 삭제할까요?':'설정을 초기화할까요?',
    `<p>${clear?'재생 위치와 재생 및 검색 기록을 삭제합니다. 동영상과 즐겨찾기, 북마크는 유지됩니다.':
    '재생 속도, 화면 비율, 자막, 테마, 재생 및 목록 설정을 초기화합니다. 사용 기록과 즐겨찾기, 북마크는 유지됩니다.'}</p>
    <div class="confirm"><button data-action="close">취소</button>
    <button class="primary" data-action="confirm" data-option="${option}">${clear?'기록 삭제':'초기화'}</button></div>`);
}
function updateSettings(option,fromNative=false) {
  if(option==='clear') {
    for(const id of Object.keys(state)) {
      if(state[id].favorite)state[id]={favorite:true};
      else delete state[id];
    }
    for(const v of videos) {
      v.position=v.seen=0;
      // Preview media has pre-filled resume points. Keep them cleared on reload.
      if(!android)state[v.id]={favorite:v.favorite,position:0,seen:0};
    }
    localStorage.setItem('video-state',JSON.stringify(state));
    localStorage.removeItem('search-history');
    $('#search').value='';
    $('#searchBox').hidden=true;
    hero=0;
  } else {
    const rates=needsRates();
    for(const key of Object.keys(prefs))delete prefs[key];
    localStorage.removeItem('preferences');
    sort=0;
    list=ascending=false;
    display={...defaults};
    applyTheme();
    refreshSettings();
    checkFolder();
    if(android && rates)android.frameRates(false,'');
  }
  if(!fromNative) {
    android?.updateSettings?.(option==='clear');
    toast(option==='clear'?'사용 기록을 삭제했습니다':'설정을 초기화했습니다');
  }
  render();
}

// Track one item by its library key, even if a metadata refresh replaces the DOM.
const itemsBox=$('#items'), bar=$('#selectionBar');
let selected=null;
function keyOf(entry) { return entry.dataset.folder || entry.closest('[data-id]').dataset.id; }
function selectEntry(entry) {
  selected=entry && selected?.key!==keyOf(entry) ?
    {key:keyOf(entry),folder:entry.hasAttribute('data-folder')} : null;
  syncSelection();
}
function syncSelection() {
  const previous=itemsBox.querySelector('.selected');
  if(previous) {
    previous.classList.remove('selected');
    previous.removeAttribute('aria-pressed');
    previous.querySelector('.check')?.remove();
  }
  if(selected) {
    const entry=selected.folder ?
      itemsBox.querySelector(`[data-folder="${CSS.escape(selected.key)}"]`) :
      itemsBox.querySelector(`[data-id="${CSS.escape(selected.key)}"] .entry`);
    if(!entry)selected=null;
    else {
      entry.classList.add('selected');
      entry.setAttribute('aria-pressed','true');
      entry.insertAdjacentHTML('beforeend',`<i class="check">${icon('Check',16)}</i>`);
      bar.querySelector('strong').textContent=selected.folder?pathName(selected.key):byId(selected.key).name;
    }
  }
  bar.hidden=!selected;
  $('#library').classList.toggle('selecting',!!selected);
}
let hold, suppressClick=false;
function cancelHold() {
  if(hold)clearTimeout(hold.timer);
  hold=null;
}
function longPress(entry) {
  cancelHold();
  if(!entry.isConnected || suppressClick)return;
  suppressClick=true;
  if(selected?.key!==keyOf(entry))selectEntry(entry);
}
document.addEventListener('pointerdown',e=>{
  cancelHold();
  suppressClick=false;
  const entry=e.target.closest('#items .entry');
  if(!entry || !e.isPrimary || e.button!==0)return;
  hold={x:e.clientX,y:e.clientY,id:e.pointerId,timer:setTimeout(()=>longPress(entry),500)};
},true);
document.addEventListener('pointermove',e=>{
  if(hold && (e.pointerId!==hold.id || Math.hypot(e.clientX-hold.x,e.clientY-hold.y)>10))cancelHold();
});
for(const event of ['pointerup','pointercancel','scroll'])window.addEventListener(event,cancelHold,true);
window.addEventListener('blur',cancelHold);
itemsBox.addEventListener('contextmenu',e=>{
  const entry=e.target.closest('.entry');
  if(entry){e.preventDefault(); longPress(entry)}
});
itemsBox.addEventListener('click',e=>{
  if(suppressClick && e.detail) {
    e.preventDefault();e.stopPropagation();suppressClick=false;
  }
},true);
function editSelected(deleting) {
  if(!selected)return;
  const {key,folder:isFolder}=selected;
  selectEntry(null);
  // Android supplies its own confirmation UI and requests access to the exact target.
  if(android)return android.edit(isFolder,key,deleting);
  previewEdit(isFolder,key,deleting);
}
function discardDeleted(key) {
  if(key.endsWith('/'))moveFolderSort(key);
  discardState(videos.filter(v=>v.id===key || (key.endsWith('/') && v.path.startsWith(key))).map(v=>v.id));
}
function discardState(ids) {
  for(const id of ids)delete state[id];
  if(prefs.videoModes || prefs.speeds){
    for(const id of ids){
      delete prefs.videoModes?.[id];
      delete prefs.speeds?.[id];
    }
    localStorage.setItem('preferences',JSON.stringify(prefs));
  }
  localStorage.setItem('video-state',JSON.stringify(state));
}

// The browser can change the current preview only. Never imply access to a local file.
function previewEdit(isFolder,key,deleting) {
  const target=byId(key);
  const name=isFolder?pathName(key):target.name;
  const match=v=>isFolder?v.path.startsWith(key):v.id===key;
  const suffix=!isFolder && name.lastIndexOf('.')>0 ? name.slice(name.lastIndexOf('.')) : '';
  const stem=name.slice(0,name.length-suffix.length);
  const body=deleting?`<p>‘${escapeHtml(name)}’${isFolder?' 폴더의 모든 동영상을':' 파일을'} 미리보기 목록에서 삭제합니다. 기기의 파일은 유지됩니다.</p>`:
    `<input id="newName" aria-label="새 이름" autocomplete="off" maxlength="255"><p role="alert"></p><small>미리보기에만 적용됩니다.${suffix?' 확장자는 유지됩니다.':''}</small>`;
  dialog(deleting?'삭제할까요?':'이름 변경',`<form>${body}<div class="confirm">
    <button type="button" data-action="close">취소</button>
    <button class="primary" type="submit">${deleting?'삭제':'변경'}</button></div></form>`);
  const input=$('#newName');
  if(input){input.value=stem;input.focus();input.select()}
  $('#panel form').onsubmit=e=>{
    e.preventDefault();
    if(deleting) {
      const removed=videos.filter(match);
      if(isFolder)moveFolderSort(key);
      discardState(removed.map(v=>v.id));
      for(const v of removed)if(v.src?.startsWith('blob:'))URL.revokeObjectURL(v.src);
      videos=videos.filter(v=>!match(v));
    } else {
      const value=input.value.trim();
      const error=message=>{ $('#panel [role=alert]').textContent=message;input.focus() };
      if(!value || /[\\/:*?"<>|\x00-\x1f]/.test(value) || /^\.+$/.test(value) || value.endsWith('.'))
        return error('사용할 수 없는 이름입니다.');
      const next=(isFolder?parentPath(key)||'':target.path)+value+(isFolder?'/':suffix);
      if(videos.some(v=>!match(v) && (isFolder?v.path.startsWith(next):v.path+v.name===next)))
        return error('같은 이름이 있습니다.');
      if(isFolder) {
        moveFolderSort(key,next);
        for(const v of videos.filter(match)) {
          v.path=next+v.path.slice(key.length);
          v.folder=pathName(v.path);
        }
      } else target.name=value+suffix;
    }
    hidePanel();
    libraryLoaded(videos,permission);
    toast(deleting?'목록에서 삭제했습니다':'이름을 변경했습니다');
  };
}
if(android?.takeSettingsChanges) {
  const pending=android.takeSettingsChanges();
  if(pending&1)updateSettings('clear',true);
  if(pending&2)updateSettings('reset',true);
}
