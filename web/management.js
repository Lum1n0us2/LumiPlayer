'use strict';
let libraryScroll=0, section='root';
loadFolderOptions();
const themeIcons=['Monitor','Sun','Moon','Monitor'];
const hideDelays=[2,3,5,10,0];
const hideDelay=()=>hideDelays.includes(prefs.hideDelay)?prefs.hideDelay:3;
const delayLabel=seconds=>seconds?seconds+'초':'계속 표시';
const speedChoices=Array.from({length:16},(_,i)=>(i+1)/4);
const seekSteps=[5,10,15,30,60];
const controlDefaults={tapAction:'seek',doubleAction:'toggle',holdAction:'boost',seekSeconds:10,defaultSpeed:1,autoPip:false};
const actionLabels={seek:'좌우 이동',toggle:'재생/일시 정지',boost:'2배속',off:'끄기'};
function refreshPrivacy() {
  $('#devicePrivacy').hidden=!android?.privacy;
  $('#deviceBackup').hidden=!android?.backup;
  $('#privacyPreview').hidden=!!android;
  $('#appLock').checked=privacySettings.appLock;
  $('#hideRecents').checked=privacySettings.hideRecents;
  $('#lockMinutes').disabled=!privacySettings.appLock;
  $('#lockMinutes').value=privacySettings.lockMinutes;
  $('#historyDays').value=privacySettings.historyDays;
  $('#autoPip').disabled=$('#pipHelp').hidden=privacySettings.appLock;
  $('#pipLocked').hidden=!privacySettings.appLock;
  $('#autoPip').setAttribute('aria-describedby',privacySettings.appLock?'pipLocked':'pipHelp');
}
// Search is never logged. Only prune dated rows from earlier storage formats.
function pruneSearch(expired) {
  let rows;
  try {rows=JSON.parse(localStorage.getItem('search-history'))}catch{return}
  const old=row=>expired(record(row)?row.seen??row.time??row.timestamp??row.at:row);
  if(Array.isArray(rows)) {
    const kept=rows.filter(row=>!old(row));
    if(kept.length!==rows.length)writeLocal('search-history',kept.length?kept:undefined);
  } else if(record(rows)) {
    const entries=Object.entries(rows),kept=entries.filter(([,row])=>!old(row));
    if(kept.length!==entries.length)writeLocal('search-history',kept.length?Object.fromEntries(kept):undefined);
  }
}
function privacyPrune(days,now=Date.now()) {
  if(![7,30,90].includes(days) || !Number.isFinite(now))return;
  const cutoff=now-days*86400000;
  const expired=timestamp=>Number.isSafeInteger(timestamp) && timestamp>0 && timestamp<=cutoff;
  let changed=false,dirty=false;
  if(serviceHistory)for(const [id,row] of serviceHistory)if(expired(row.seen))serviceHistory.delete(id);
  for(const [id,row] of Object.entries(state)) {
    if(expired(row.seen)) {
      delete row.seen;
      delete row.position;
      delete row.status;
      dirty=true;
    }
    if(expired(row.bannerDismissedAt)) {
      delete row.bannerDismissedAt;
      dirty=true;
    }
    if(!Object.keys(row).length){delete state[id];dirty=true}
  }
  if(dirty)writeLocal('video-state',state);
  pruneSearch(expired);
  for(const v of videos)if(expired(v.seen)) {
    Object.assign(v,historyEntry({}));
    changed=true;
  }
  if(changed && !current) {
    hero=0;
    render();
    if(!$('#shade').hidden && $('#panel .recentList'))showRecent();
  }
}
function privacyChanged(settings) {
  readPrivacy(settings);
  refreshPrivacy();
  if(current)syncButtons();
  privacyPrune(privacySettings.historyDays);
}
for(const key of Object.keys(privacySettings)) {
  const field=$('#'+key);
  field.onchange=()=>{
    const value=field.type==='checkbox'?Number(field.checked):Number(field.value);
    // Authentication can be cancelled. Reflect only values confirmed by Android.
    refreshPrivacy();
    if(android)return android.privacy?.(key,value);
    if(key==='historyDays' && writeLocal('privacy',{historyDays:value}))privacyChanged({historyDays:value});
  };
}
function controlSettings() {
  const result={...controlDefaults};
  for(const key of ['tapAction','doubleAction','holdAction']) {
    const choice=prefs[key];
    if(['seek','toggle','off'].includes(choice) || (key==='holdAction' && choice==='boost'))result[key]=choice;
  }
  if(seekSteps.includes(prefs.seekSeconds))result.seekSeconds=prefs.seekSeconds;
  if(speedChoices.includes(prefs.defaultSpeed))result.defaultSpeed=prefs.defaultSpeed;
  result.autoPip=prefs.autoPip===true;
  return result;
}
for(const key of Object.keys(controlDefaults)) {
  const field=$('#'+key);
  if(key==='seekSeconds')for(const n of seekSteps)field.add(new Option(n+'초',n));
  else if(key==='defaultSpeed')for(const rate of speedChoices)field.add(new Option(rate+'×',rate));
  else if(key!=='autoPip')for(const [action,label] of Object.entries(actionLabels)) {
    if(action!=='boost' || key==='holdAction')field.add(new Option(label,action));
  }
  field.onchange=()=>{
    prefs[key]=key==='autoPip'?field.checked:typeof controlDefaults[key]==='number'?+field.value:field.value;
    writeLocal('preferences',prefs);
    android?.saveControls?.(JSON.stringify(controlSettings()));
  };
}
function refreshSettings() {
  refreshPrivacy();
  for(const [key,value] of Object.entries(controlSettings())) {
    if(key==='autoPip')$('#autoPip').checked=value;
    else $('#'+key).value=value;
  }
  $('#excludedCount').textContent=excluded.size+'개';
  const theme=prefs.theme||0;
  $('#currentDelay').textContent=delayLabel(hideDelay());
  $('#currentTheme').textContent=themeNames[theme];
  $('[data-action=choose-theme] svg').outerHTML=icon(themeIcons[theme]);
  $('#backgroundAudio').checked=!!prefs.backgroundAudio;
  $('#resumeAfterInterruption').checked=prefs.resumeAfterInterruption===true;
  $('#showBanner').checked=prefs.showBanner!==false;
  $('#autoResume').checked=!!prefs.autoResume;
  $('#autoNext').checked=prefs.autoNext!==false;
  $('#nomedia').checked=prefs.nomedia!==false;
  $('#showHidden').checked=!!prefs.showHidden;
  if(section==='general' && android?.thumbnails) {
    $('#thumbCache').hidden=false;
    android.thumbnails(false);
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
  writeLocal('preferences',prefs);
  android?.saveSettings?.(prefs.theme||0,prefs.nomedia!==false,!!prefs.showHidden,!!prefs.backgroundAudio,
    !!prefs.autoResume,prefs.autoNext!==false,hideDelay(),prefs.resumeAfterInterruption===true);
  refreshSettings();
  if(filterChanged){checkFolder();render()}
}
for(const key of ['nomedia','showHidden','backgroundAudio','autoResume','autoNext','resumeAfterInterruption']) {
  $('#'+key).onchange=e=>{prefs[key]=e.target.checked;saveSettings(key==='nomedia'||key==='showHidden')};
}
$('#showBanner').onchange=e=>{
  prefs.showBanner=e.target.checked;
  writeLocal('preferences',prefs);
  renderHero();
};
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
  $('#settingsPage h2').textContent={root:'설정',general:'일반',catalog:'목록',gestures:'재생 및 제스처',privacy:'개인정보 보호와 백업'}[section];
  $('#settingsRoot').hidden=section!=='root';
  $('#settingsGeneral').hidden=section!=='general';
  $('#settingsCatalog').hidden=section!=='catalog';
  $('#settingsGestures').hidden=section!=='gestures';
  $('#settingsPrivacy').hidden=section!=='privacy';
  refreshSettings();
  window.scrollTo(0,0);
  const focus=section==='root' && previous!=='root' ? `[data-action="${previous}"]` : '#settingsPage [data-action=back]';
  $(focus).focus({preventScroll:true});
}
// The trial uses the same preferences. Re-read them before another edit in the
// original screen can overwrite a change made in Compose.
function trialChanged() {
  if(!android?.readSettings)return;
  const updated=JSON.parse(android.readSettings());
  for(const key of ['theme','hideDelay','autoResume','autoNext','backgroundAudio',
    'resumeAfterInterruption',...Object.keys(controlDefaults)]) {
    if(Object.hasOwn(updated,key))prefs[key]=updated[key];
  }
  writeLocal('preferences',prefs);
  applyTheme();
  refreshSettings();
}
if(android?.trial) {
  const trial=document.createElement('button');
  trial.className='setting';
  trial.id='trialScreens';
  trial.innerHTML=icon('SlidersHorizontal')+'새 화면 체험<i>'+icon('ChevronRight')+'</i>';
  trial.onclick=()=>android.trial();
  $('#settingsRoot').append(trial);
}
function openSettings() {
  $('#toast').hidden=true;
  libraryScroll=window.scrollY;
  rememberPlaybackView();
  $('#library').hidden=true;
  $('#settingsPage').hidden=false;
  settingsSection('root');
}
function closeSettings() {
  if(section!=='root')return settingsSection('root');
  $('#settingsPage').hidden=true;
  $('#library').hidden=false;
  window.scrollTo(0,libraryScroll);
  render();
  $('[data-action=settings]').focus({preventScroll:true});
}
function confirmSettings(option) {
  const clear=option==='clear';
  dialog(clear?'사용 기록을 삭제할까요?':'설정을 초기화할까요?',
    `<p>${clear?'재생 위치와 재생 및 검색 기록을 삭제합니다. 동영상과 즐겨찾기, 북마크는 유지됩니다.':
    '재생 속도, 화면 비율, 자막 연결과 모양, 음성 트랙과 싱크, 테마, 재생 및 목록 설정을 초기화합니다. 개인정보 보호 설정, 사용 기록과 즐겨찾기, 북마크, 폴더 고정 및 제외는 유지됩니다.'}</p>
    <div class="confirm"><button data-action="close">취소</button>
    <button class="primary" data-action="confirm" data-option="${option}">${clear?'기록 삭제':'초기화'}</button></div>`);
}
function updateSettings(option,fromNative=false) {
  if(option==='clear') {
    serviceHistory?.clear();
    for(const id of Object.keys(state)) {
      if(state[id].favorite)state[id]={favorite:true};
      else delete state[id];
    }
    for(const v of videos) {
      v.position=v.seen=0;
      v.status=UNPLAYED;
      // Preview media has pre-filled resume points. Keep them cleared on reload.
      if(!android)state[v.id]={favorite:v.favorite,...historyEntry(v)};
    }
    writeLocal('video-state',state);
    writeLocal('search-history');
    $('#search').value='';
    $('#searchBox').hidden=true;
    hero=0;
  } else {
    const rates=needsRates();
    for(const key of Object.keys(prefs))delete prefs[key];
    writeLocal('preferences');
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

function excludedFolders() {
  dialog('제외한 폴더',excluded.size?[...excluded].sort(collate.compare).map(path=>
    `<div class="restoreRow"><span>${escapeHtml(path)}</span><button data-action="restore-folder" data-path="${escapeHtml(path)}">복원</button></div>`
  ).join(''):'<p>제외한 폴더가 없습니다.</p>');
}
function restoreExcluded(path) {
  excluded.delete(path);
  saveFolderOptions();
  refreshSettings();
  render();
  if(excluded.size)excludedFolders();
  else toast('목록에 폴더를 다시 표시합니다.');
}

// Track keys across incremental updates. Expand folders against the full filtered result,
// never the page of cards currently attached to the DOM.
const itemsBox=$('#items'), bar=$('#selectionBar');
const selected=new Map();
function keyOf(entry) { return entry.dataset.folder || entry.closest('[data-id]').dataset.id; }
function selectEntry(entry) {
  if(!entry)selected.clear();
  else {
    const key=keyOf(entry);
    if(selected.has(key))selected.delete(key);
    else selected.set(key,entry.hasAttribute('data-folder'));
  }
  syncSelection();
}
function selectingBranches() {
  return paneGroups.length>0 && selected.size>0 && [...selected.values()].every(Boolean);
}
function allSelected() {
  if(selectingBranches())return selected.size===paneGroups.length;
  return selected.size===displayedGroups.length+visibleFiles.length &&
    (pane.hidden || ![...selected.values()].some(Boolean));
}
function selectAll() {
  if(allSelected())return selectEntry(null);
  // The same files may be represented in both panes. Select all in the pane
  // the user is working in without stacking duplicate file and folder keys.
  const branches=selectingBranches();
  selected.clear();
  for(const g of branches?paneGroups:displayedGroups)selected.set(g.path,true);
  if(!branches)for(const v of visibleFiles)selected.set(v.id,false);
  syncSelection();
}
function selection() {
  const folders=[...selected.keys()].filter(key=>selected.get(key));
  const rows=new Map();
  for(const v of displayedGroups.length?resultVideos:visibleFiles) {
    if(selected.has(v.id))rows.set(v.id,v);
    else if(folders.length) {
      const start=folder?.length||0;
      const path=prefs.flat?v.path:v.path.slice(0,v.path.indexOf('/',start)+1);
      if(selected.get(path))rows.set(v.id,v);
    }
  }
  const files=[...rows.values()];
  let bytes=0,unknown=0;
  for(const v of files) {
    if(Number.isFinite(v.size) && v.size>=0)bytes+=v.size;
    else unknown++;
  }
  const capacity=unknown===files.length?'용량 미상':(size(bytes)||'0 B')+(unknown?' (일부 용량 미상)':'');
  const summary=`동영상 ${files.length}개 · ${capacity}`;
  const foldersOnly=folders.length>0 && folders.length===selected.size;
  const directOnly=android && !folders.length && files.length>0 && files.every(v=>v.direct);
  return {folders,files,foldersOnly,directOnly,summary};
}
function syncEntrySelection(entry) {
  const active=selected.has(keyOf(entry));
  if(entry.classList.contains('selected')===active)return;
  entry.classList.toggle('selected',active);
  if(active) {
    entry.setAttribute('aria-pressed','true');
    entry.insertAdjacentHTML('beforeend',`<i class="check">${icon('Check',16)}</i>`);
  } else {
    entry.removeAttribute('aria-pressed');
    entry.querySelector('.check')?.remove();
  }
}
function syncSelection() {
  if(selected.size) {
    const keys=new Set(orderedKeys());
    for(const group of paneGroups)keys.add(group.path);
    for(const key of selected.keys())if(!keys.has(key))selected.delete(key);
  }
  for(const entry of $('#libraryMain').querySelectorAll(selected.size?'.entry':'.entry.selected'))
    syncEntrySelection(entry);
  bar.hidden=!selected.size;
  $('#library').classList.toggle('selecting',!!selected.size);
  if(!selected.size)return;
  const {summary,files,foldersOnly,directOnly}=selection();
  bar.querySelector('strong').textContent=summary;
  bar.querySelector('[data-action=select-all]').textContent=allSelected()?'전체 해제':'전체 선택';
  bar.querySelector('[data-action=selection-more]').hidden=selected.size>1 && !foldersOnly && !directOnly;
  bar.querySelector('[data-action=share]').hidden=!android && (!navigator.share || files.some(v=>!v.file));
}
function selectionMenu(anchor) {
  const {folders,foldersOnly,directOnly}=selection();
  const action=(key,name,symbol)=>`<button data-action="${key}">${icon(symbol,18)}${name}</button>`;
  let html=selected.size===1?action('rename','이름 변경','Pencil'):'';
  if(foldersOnly) {
    html+=action('pin',folders.every(path=>pinned.has(path))?'고정 해제':'상단 고정','Pin');
    html+=action('exclude','목록에서 제외','Exclude');
  }
  if(directOnly)html+=action('remove','목록에서 제거','Exclude');
  panel(html,anchor);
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
  if(!selected.has(keyOf(entry)))selectEntry(entry);
}
document.addEventListener('pointerdown',e=>{
  cancelHold();
  suppressClick=false;
  const entry=e.target.closest('#libraryMain .entry');
  if(!entry || !e.isPrimary || e.button!==0)return;
  hold={x:e.clientX,y:e.clientY,id:e.pointerId,timer:setTimeout(()=>longPress(entry),500)};
},true);
document.addEventListener('pointermove',e=>{
  if(hold && (e.pointerId!==hold.id || Math.hypot(e.clientX-hold.x,e.clientY-hold.y)>10))cancelHold();
});
for(const event of ['pointerup','pointercancel','scroll'])window.addEventListener(event,cancelHold,true);
window.addEventListener('blur',cancelHold);
$('#libraryMain').addEventListener('contextmenu',e=>{
  const entry=e.target.closest('.entry');
  if(entry){e.preventDefault(); longPress(entry)}
});
$('#libraryMain').addEventListener('click',e=>{
  if(suppressClick && e.detail) {
    e.preventDefault();e.stopPropagation();suppressClick=false;
  }
},true);
function editSelected(action) {
  if(!selected.size)return;
  const {files,folders,foldersOnly,directOnly,summary}=selection();
  if(!files.length || (action==='remove' && !directOnly))return;
  const [[key,isFolder]]=selected;
  const single=selected.size===1;
  selectEntry(null);
  if(action==='pin' || action==='exclude') {
    if(!foldersOnly)return;
    const unpin=folders.every(path=>pinned.has(path));
    for(const path of folders) {
      if(action==='exclude')excluded.add(path);
      else if(unpin)pinned.delete(path);
      else pinned.add(path);
    }
    saveFolderOptions();
    checkFolder();
    render();
    if(action==='exclude')toast('설정 > 목록 > 제외한 폴더에서 복원할 수 있습니다.');
    return;
  }
  if(action==='rename') {
    if(!single)return;
    return android?android.edit(isFolder,key,false):previewRename(isFolder,key);
  }
  if(android)return android.batch(action,JSON.stringify(files.map(v=>v.id)),folders.length>0);
  if(action==='delete')return previewDelete(files,summary);
  if(action==='share') {
    const data={files:files.map(v=>v.file)};
    if(!navigator.canShare?.(data))return toast('이 브라우저에서 파일을 공유할 수 없습니다.');
    return navigator.share(data).catch(e=>{if(e.name!=='AbortError')toast('파일을 공유하지 못했습니다.')});
  }
  previewTransfer(action,files,summary);
}

function saveFileState() {
  const saved=writeLocal('video-state',state);
  return writeLocal('preferences',prefs) && saved;
}
function moveVideoState(from,to,save=true) {
  if(!from || !to || from===to)return;
  for(const data of [state,prefs.videoModes,prefs.speeds]) {
    if(!data || !Object.prototype.hasOwnProperty.call(data,from))continue;
    if(data===state && data[to]?.favorite)data[from].favorite=true;
    data[to]=data[from];
    delete data[from];
  }
  if(serviceHistory?.has(from)) {
    serviceHistory.set(to,serviceHistory.get(from));
    serviceHistory.delete(from);
  }
  if(byId(to))indexVideo(byId(to));
  if(save)saveFileState();
}
function discardDeleted(key,save=true) {
  if(key.endsWith('/')) {
    moveFolderSort(key);
    discardState(videos.filter(v=>v.path.startsWith(key)).map(v=>v.id),save);
  } else discardState([key],save);
}
function discardState(ids,save=true) {
  for(const id of ids) {
    delete state[id];
    serviceHistory?.delete(id);
    delete prefs.videoModes?.[id];
    delete prefs.speeds?.[id];
  }
  if(save)saveFileState();
}
function applyFileChanges() {
  if(!android?.takeFileChanges)return;
  const pending=android.takeFileChanges();
  const changes=JSON.parse(pending);
  if(!changes.length)return;
  for(const [from,to] of changes) {
    if(to)moveVideoState(from,to,false);
    else discardDeleted(from,false);
  }
  if(saveFileState())android.savedFileChanges?.(pending);
}

// The browser can change the current preview only. Never imply access to a local file.
function invalidName(value) { return !value || /[\\/:*?"<>|\x00-\x1f]/.test(value) || /^\.+$/.test(value) || value.endsWith('.'); }
function previewRename(isFolder,key) {
  const target=byId(key);
  const name=isFolder?pathName(key):target.name;
  const match=v=>isFolder?v.path.startsWith(key):v.id===key;
  const suffix=!isFolder && name.lastIndexOf('.')>0 ? name.slice(name.lastIndexOf('.')) : '';
  const stem=name.slice(0,name.length-suffix.length);
  dialog('이름 변경',`<form>
    <input id="newName" aria-label="새 이름" autocomplete="off" maxlength="255"><p role="alert"></p>
    <small>미리보기에만 적용됩니다.${suffix?' 확장자는 유지됩니다.':''}</small>
    <div class="confirm"><button type="button" data-action="close">취소</button>
    <button class="primary" type="submit">변경</button></div></form>`);
  const input=$('#newName');
  input.value=stem;input.focus();input.select();
  $('#panel form').onsubmit=e=>{
    e.preventDefault();
    const value=input.value.trim();
    const error=message=>{ $('#panel [role=alert]').textContent=message;input.focus() };
    if(invalidName(value))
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
    hidePanel();
    libraryLoaded(videos,permission);
    toast('이름을 변경했습니다');
  };
}
function previewDelete(files,summary) {
  dialog('미리보기에서 삭제할까요?',`<form><p>${summary}</p><small>기기의 원본 파일은 유지됩니다.</small>
    <div class="confirm"><button type="button" data-action="close">취소</button>
    <button class="primary" type="submit">삭제</button></div></form>`);
  $('#panel form').onsubmit=e=>{
    e.preventDefault();
    const ids=new Set(files.map(v=>v.id));
    discardState(ids);
    for(const v of files)if(v.src?.startsWith('blob:'))URL.revokeObjectURL(v.src);
    hidePanel();
    libraryLoaded(videos.filter(v=>!ids.has(v.id)),permission);
    toast('미리보기에서 삭제했습니다.');
  };
}
function previewTransfer(action,files,summary) {
  const label=action==='copy'?'복사':'이동';
  const folders=new Set();
  for(const v of videos)if(listed(v)) {
    for(let path=v.path;path && !folders.has(path);path=parentPath(path))folders.add(path);
  }
  const options=[...folders].sort(collate.compare).map(path=>`<option>${escapeHtml(path)}</option>`).join('');
  dialog('미리보기에서 '+label,`<form class="transfer"><p>${summary}</p><small>기기의 원본 파일은 유지됩니다.</small>
    <label>대상 폴더<select id="destination"><option value="">최상위 폴더</option>${options}</select></label>
    <label>새 폴더 이름 (선택)<input id="childFolder" maxlength="255" autocomplete="off"></label>
    <label>같은 이름의 파일<select id="conflict"><option value="skip">건너뛰기</option><option value="rename">다른 이름으로 저장</option></select></label>
    <p role="alert"></p><div class="confirm"><button type="button" data-action="close">취소</button>
    <button class="primary" type="submit">${label}</button></div></form>`);
  $('#panel form').onsubmit=e=>{
    e.preventDefault();
    const child=$('#childFolder').value.trim();
    const path=$('#destination').value+(child?child+'/':'');
    if((child && invalidName(child)) || excludedPath(path)) {
      $('#panel [role=alert]').textContent='사용할 수 없는 폴더입니다.';
      return;
    }
    const occupied=new Set(videos.filter(v=>v.path===path).map(v=>v.name));
    const rename=$('#conflict').value==='rename';
    let count=0;
    for(const item of files) {
      let name=item.name;
      if(occupied.has(name)) {
        if(!rename)continue;
        const dot=name.lastIndexOf('.');
        const base=dot>0?name.slice(0,dot):name,ext=dot>0?name.slice(dot):'';
        let n=2;
        do name=`${base} (${n++})${ext}`;while(occupied.has(name));
      }
      occupied.add(name);
      const target={name,path,folder:pathName(path)||''};
      if(action==='move')Object.assign(item,target);
      else {
        const id='copy-'+Date.now()+'-'+videos.length;
        const src=item.file?URL.createObjectURL(item.file):item.src;
        videos.push({...item,...target,id,src,favorite:false,position:0,seen:0,status:UNPLAYED});
      }
      count++;
    }
    hidePanel();
    libraryLoaded(videos,permission);
    toast(`${label} ${count}개 · 건너뜀 ${files.length-count}개`);
  };
}
if(android?.takeSettingsChanges) {
  const pending=android.takeSettingsChanges();
  if(pending&1)updateSettings('clear',true);
  if(pending&2)updateSettings('reset',true);
}
