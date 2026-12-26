'use strict';
const player=$('#player'), video=$('video'), controls=$('#controls'), seek=$('#seek');
const scrubTime=$('#scrubTime');
const sceneCanvas=$('#scrubTime canvas');
let probeFrame,frameTimer,minuteTimer,browserBattery;
const meter=$('#levelMeter'),fast=$('#fast'),unlock=$('#unlock');
let touchLocked=false,unlockTimer,meterTimer,holdTimer,boosting=false,brightness=1;
let current=null, paused=true, muted=false, speed=1, timer, dragging=false, full=false;
let privateMode=false;
let playhead=0, requestedPosition=0, started=false, completed=false, checkpointTimer, trackSerial=0;
let playlist=[], index=-1, gesture=null, pendingTap=null, feedbackTimer;
const pointers=new Map();
let pinch=null;
$('#captions').hidden=!android;
$('#playOptions').hidden=false;

// The original buttons keep their native actions, focus semantics and state when moved.
const playerLabels={
  'previous-video':'이전 영상','next-video':'다음 영상',lock:'터치 잠금',mute:'음소거',
  speed:'재생 속도',options:'재생 옵션',fullscreen:'전체 화면',pip:'화면 속 화면 (PiP)',
  captions:'자막 및 오디오',aspect:'화면 비율',rotation:'화면 회전 잠금',heart:'즐겨찾기'
};
const shortcutLimit=4;
const shortcuts=new Map();
for(const key of Object.keys(playerLabels)) {
  const control=$('#controls [data-action="'+key+'"]');
  if(key==='captions' && !android)continue;
  const home=document.createComment(key);
  control.before(home);
  control.dataset.shortcut=key;
  shortcuts.set(key,{control,home});
}

function playerSelection() {
  if(!Array.isArray(prefs.playerShortcuts))return null;
  return [...new Set(prefs.playerShortcuts)].filter(key=>shortcuts.has(key)).slice(0,shortcutLimit);
}
function refreshLayoutSummary() {
  const selection=playerSelection();
  $('#layoutSummary').textContent=selection===null?'기본 배치':
    selection.length?selection.map(key=>playerLabels[key]).join(' · '):'더보기로 모으기';
}
function resetPlayerLayout() {
  delete prefs.playerShortcuts;
  writeLocal('preferences',prefs);
  refreshLayoutSummary();
  if(current)layoutPlayer();
}

function chooseShortcuts() {
  const draft=playerSelection()||[];
  const choices=Array.from(shortcuts.keys(),key=>
    `<button data-choice-key="${key}"><i aria-hidden="true"></i><span>${playerLabels[key]}</span></button>`).join('');
  dialog('재생 버튼 배치',`<div id="shortcutPicker">
    <p>선택한 순서대로 재생 버튼 양쪽에 최대 4개를 놓습니다. 나머지는 더보기에서 열 수 있습니다.</p>
    <div class="shortcutChoices">${choices}</div>
    <div class="layoutConfirm"><button id="defaultPlayerLayout">기본 배치</button>
      <button id="savePlayerLayout" class="primary">적용</button></div></div>`);
  $('#panel').setAttribute('aria-label','재생 버튼 배치');
  const items=$('#shortcutPicker').querySelectorAll('[data-choice-key]');
  function updateChoices() {
    for(const b of items) {
      const key=b.dataset.choiceKey;
      const slot=draft.indexOf(key)+1;
      b.querySelector('i').textContent=slot||'';
      b.setAttribute('aria-pressed',String(slot>0));
      b.setAttribute('aria-label',playerLabels[key]+(slot?' · '+slot+'번째':''));
      b.disabled=!slot && draft.length>=shortcutLimit;
    }
  }
  for(const b of items)b.onclick=()=>{
    const key=b.dataset.choiceKey;
    if(draft.includes(key))draft.splice(draft.indexOf(key),1);
    else if(draft.length<shortcutLimit)draft.push(key);
    updateChoices();
  };
  updateChoices();
  $('#defaultPlayerLayout').onclick=()=>{resetPlayerLayout();hidePanel()};
  $('#savePlayerLayout').onclick=()=>{
    prefs.playerShortcuts=draft;
    writeLocal('preferences',prefs);
    refreshLayoutSummary();
    hidePanel();
  };
}
$('#editPlayerLayout').onclick=chooseShortcuts;
refreshLayoutSummary();
new MutationObserver(refreshLayoutSummary).observe($('#settingsGestures'),{attributes:true,attributeFilter:['hidden']});

const exploring=()=>document.documentElement.classList.contains('touch-exploration');
function layoutPlayer() {
  if(!current || touchLocked || !controls.clientWidth)return;
  const width=controls.clientWidth, height=controls.clientHeight;
  const scale=parseFloat(getComputedStyle(controls).getPropertyValue('--text-scale'))||1;
  const landscape=width>=480 && width>height;
  // Preserve the familiar controls at their original sizes. Fall back to the
  // same compact bar as custom layouts when enlarged controls no longer fit.
  let keys=playerSelection();
  if(keys===null && (width<304 || height<262 || (scale>1.1 && width<760)
      || (paused && !landscape && height<332)
      || (!landscape && width<364 && current.duration>=3600))) {
    keys=['previous-video','next-video','lock','options'];
  }
  const compact=keys!==null;
  const slotWidth=keys?.includes('speed')?Math.max(54,Math.ceil(42*scale)):48;
  const perSide=Math.max(0,Math.min(2,Math.floor((width-80)/(2*slotWidth))));
  const shown=compact?keys.filter(key=>!shortcuts.get(key).control.hidden).slice(0,2*perSide):[];
  const key=compact?'bar:'+shown.join(','):'default';
  controls.toggleAttribute('data-short',height<202);
  controls.toggleAttribute('data-tiny',height<158);
  controls.toggleAttribute('data-small',width<Math.max(260,230*scale));
  refreshSceneTools();
  if(controls.dataset.layout===key)return;
  controls.dataset.layout=key;
  controls.toggleAttribute('data-custom',compact);
  $('#playerMore').hidden=!compact;
  const focused=document.activeElement;
  for(const [action,{control,home}] of shortcuts) {
    const pinned=shown.includes(action);
    control.toggleAttribute('data-pinned',pinned);
    if(!pinned && control.previousSibling!==home)home.after(control);
  }
  // Keep the two transport directions on their intuitive sides in narrow defaults.
  if(!playerSelection() && shown.length===4)shown.splice(0,4,'lock','previous-video','next-video','options');
  shown.forEach((action,i)=>{
    const side=i<Math.ceil(shown.length/2)?'#quickStart':'#quickEnd';
    $(side).append(shortcuts.get(action).control);
  });
  if(focused?.dataset?.shortcut) {
    (focused.offsetWidth?focused:$('#playerMore')).focus({preventScroll:true});
  }
}

function playerOverflow() {
  clearTimeout(timer);
  if(document.fullscreenElement===player)player.append($('#shade'));
  const choices=[];
  const sceneAction=(key,label,symbol)=>choices.push(`<button data-player-command="${key}">${icon(symbol)}${label}</button>`);
  if(paused && sceneTools.hidden) {
    sceneAction('frame-prev','이전 프레임','FramePrev');
    sceneAction('frame-next','다음 프레임','FrameNext');
  }
  if(sceneTools.hidden)sceneAction('capture','화면 캡처','Camera');
  sceneAction('info-scene','재생 정보','Info');
  for(const [key,{control}] of shortcuts) {
    if(control.hidden || control.hasAttribute('data-pinned'))continue;
    const pressed=control.getAttribute('aria-pressed');
    const label=control.getAttribute('aria-label')||playerLabels[key];
    choices.push(`<button data-player-command="${key}" ${control.disabled?'disabled':''}
      ${pressed===null?'':'aria-pressed="'+pressed+'"'}>${control.querySelector('svg')?.outerHTML||icon('Gauge')}
      <span>${escapeHtml(label)}</span>${pressed==='true'?icon('Check',18):''}</button>`);
  }
  dialog('재생 버튼 더보기',`<div class="playerCommands">${choices.join('')}</div>`);
  $('#panel').setAttribute('aria-label','재생 버튼 더보기');
  for(const b of $('#panel').querySelectorAll('[data-player-command]'))b.onclick=()=>{
    hidePanel();
    playerAction(b.dataset.playerCommand);
  };
}
new ResizeObserver(layoutPlayer).observe(controls);
window.addEventListener('windowenvironment',layoutPlayer);
new MutationObserver(()=>{
  if(!current)return;
  layoutPlayer();
  if(touchLocked)showUnlock();else reveal();
}).observe(document.documentElement,{attributes:true,attributeFilter:['class','style']});
new MutationObserver(()=>{
  if(current && $('#shade').hidden && $('#panel .playerCommands'))reveal();
}).observe($('#shade'),{attributes:true,attributeFilter:['hidden']});
controls.addEventListener('focusin',e=>{
  if(e.target.matches(':focus-visible'))reveal();
});

// The native subtitle layer stays above the video and below these transparent controls.
function captionInset() {
  if(!current || !android?.inset || !player.clientHeight)return;
  const hidden=controls.hidden || controls.classList.contains('off');
  const height=$('.bottom').offsetHeight+(sceneTools.hidden?0:sceneTools.offsetHeight+5);
  android.inset(current.id,hidden?0:height/player.clientHeight);
}
if(android) {
  new ResizeObserver(captionInset).observe($('.bottom'));
  new ResizeObserver(captionInset).observe(sceneTools);
  new MutationObserver(captionInset).observe(controls,{attributes:true,attributeFilter:['class','hidden']});
}
function updateLocalTime() {
  clearTimeout(minuteTimer);
  if(!current)return;
  const now=new Date();
  $('#localTime').textContent=pad(now.getHours())+':'+pad(now.getMinutes());
  minuteTimer=setTimeout(updateLocalTime,60000-now.getTime()%60000);
}
function batteryChanged(id,percent) {
  if(!current || current.id!==id)return;
  const battery=$('#battery');
  battery.hidden=!(percent>=0 && percent<=100);
  if(battery.hidden)return;
  battery.querySelector('span').textContent=percent+'%';
  battery.setAttribute('aria-label','배터리 '+percent+'%');
  battery.style.setProperty('--charge',percent+'%');
}
function reveal() {
  if(touchLocked)return;
  controls.classList.remove('off');
  clearTimeout(timer);
  const delay=hideDelay();
  if(!paused && !dragging && delay && !exploring())timer=setTimeout(()=>{
    if(!exploring() && !controls.querySelector(':focus-visible') && $('#shade').hidden)
      controls.classList.add('off');
  },delay*1000);
}
function showUnlock() {
  clearTimeout(unlockTimer);
  unlock.hidden=false;
  if(!exploring())unlockTimer=setTimeout(()=>{
    if(!exploring() && !unlock.matches(':focus-visible'))unlock.hidden=true;
  },3000);
}
function touchLockChanged(id,locked) {
  if(current?.id!==id || touchLocked===locked)return;
  cancelGesture();
  clearTimeout(timer);
  clearTimeout(unlockTimer);
  controls.hidden=touchLocked=locked;
  unlock.hidden=true;
  $('#touchLock').setAttribute('aria-pressed',String(locked));
  if(locked) {
    showUnlock();
    if(exploring())unlock.focus({preventScroll:true});
  } else {
    layoutPlayer();
    reveal();
    const lock=$('#touchLock');
    if(exploring())(lock.offsetWidth?lock:$('#playerMore')).focus({preventScroll:true});
  }
}
function setTouchLock(locked) {
  touchLockChanged(current.id,locked);
  android?.control('touchLock',Number(locked));
}
function levelChanged(id,volume,percent) {
  if(current?.id!==id || touchLocked || pinch || boosting)return;
  clearTimeout(meterTimer);
  const label=volume?'음량':'밝기';
  meter.classList.toggle('volume',volume);
  meter.querySelector('span').innerHTML=icon(volume?percent===0?'VolumeX':'Volume2':'Sun',20)+label;
  meter.querySelector('i').hidden=percent<0;
  meter.style.setProperty('--level',percent+'%');
  meter.querySelector('b').textContent=percent<0?'조절 불가':percent+'%';
  meter.hidden=false;
  if(!gesture)fadeMeter();
}
function fadeMeter(){
  clearTimeout(meterTimer);
  meterTimer=setTimeout(()=>meter.hidden=true,650);
}
function adjustLevel(g,distance) {
  const first=g.initial===undefined;
  if(first)g.initial=g.volume?video.volume:brightness;
  if(android)return android.level(current.id,g.volume,distance,first);
  const value=Math.min(1,Math.max(g.volume?0:.01,g.initial+distance/.6));
  if(g.volume)video.volume=value;
  else {
    brightness=value;
    video.style.filter='brightness('+value+')';
  }
  levelChanged(current.id,g.volume,Math.round(value*100));
}
function beginHold(){
  if(!gesture || gesture.axis || !current || touchLocked || pinch)return;
  clearTap();
  gesture.axis='hold';
  const action=controlSettings().holdAction;
  if(action!=='boost')return runGesture(action,gesture.x);
  if(paused || (!android && !setBrowserRate(2)))return;
  boosting=true;
  clearScene();
  meter.hidden=true;
  fast.hidden=false;
  if(android)android.control('boost',1);
}
function endHold(){
  clearTimeout(holdTimer);
  if(!boosting)return;
  boosting=false;
  fast.hidden=true;
  if(android)android.control('boost',0);else setBrowserRate(speed);
}
function syncButtons() {
  $('#toggle').innerHTML=icon(paused?'Play':'Pause',28,true);
  $('#toggle').ariaLabel=paused?'재생':'일시 정지';
  $('#playState').textContent=paused?'일시 정지됨':'재생 중';
  if(!android){
    $('[data-action=previous-video]').disabled=index<=0 && !playedQueue.length;
    $('[data-action=next-video]').disabled=index>=playlist.length-1 && !repeatQueue;
  }
  $('#mute').innerHTML=icon(muted?'VolumeX':'Volume2');
  $('#mute').ariaLabel=muted?'음소거 해제':'음소거';
  $('#mute').setAttribute('aria-pressed',String(muted));
  $('#speed').textContent=speed+'×';
  $('#speed').setAttribute('aria-label','재생 속도 '+speed+'배');
  $('#expand').innerHTML=icon(full?'Minimize':'Maximize');
  $('#expand').ariaLabel=full?'전체 화면 종료':'전체 화면';
  $('#expand').setAttribute('aria-pressed',String(full));
  $('.top [data-action=exit]').ariaLabel=full?'전체 화면 종료':'목록으로 돌아가기';
  const heart=shortcuts.get('heart').control;
  $('#pip').hidden=privateMode || privacySettings.appLock;
  $('#playOptions').hidden=privateMode && !android;
  heart.hidden=privateMode || temporary(current.id);
  heart.innerHTML=icon('Heart',22,current.favorite);
  heart.setAttribute('aria-pressed',String(!!current.favorite));
  layoutPlayer();
}
function updateClock(seconds) {
  $('#clock').textContent=time(seconds)+' / '+time(current.duration);
  seek.setAttribute('aria-valuetext',time(seconds)+' / '+time(current.duration));
  seek.max=current.duration||1;
  seek.value=seconds;
  seek.style.setProperty('--played',(+seek.value/+seek.max*100)+'%');
  if(paused && !dragging)refreshSceneTools();
}
// A requested start, a metadata event and a scrub preview are not proof of playback.
// Use a separate playhead until the browser starts or the service reports history.
function checkpoint(newStart=false) {
  if(privateMode || serviceHistory || !current || temporary(current.id) || !started)return;
  const position=completed?0:android || video.error?playhead:video.currentTime;
  const status=completed?COMPLETED:WATCHING;
  if(!Number.isFinite(position) || (!newStart && current.position===position && current.status===status))return;
  Object.assign(current,{position,status,seen:Date.now()});
  save(current);
}
function tick(position,duration,stopped,ended=false,id) {
  if(!current || (id && id!==current.id))return;
  if(stopped && boosting)endHold();
  if(duration>0 && isFinite(duration) && duration!==current.duration) {
    current.duration=duration;
    layoutPlayer();
  }
  playhead=position;
  if(!dragging)updateClock(ended?duration:position);
  if(android && !serviceHistory) {
    // Compatibility with older hosts that only send playback ticks.
    if(!stopped && !ended)started=true;
    if(started)completed=ended;
    checkpoint();
  }
  if(paused!==stopped){paused=stopped;syncButtons();reveal()}
}
function playVideo(v,resume=false,position=resumePosition(v)) {
  if(!v || !listed(v))return;
  if(v.status===COMPLETED || (v.duration && position>=v.duration))position=0;
  // Freeze the order before play date, progress or favorites can change it.
  const files=visibleFiles.includes(v)?visibleFiles.filter(listed):videos.filter(listed).sort(compare);
  playlist=files.map(item=>item.id);
  if(!playlist.includes(v.id))playlist=[v.id];
  if(android)return android.play(v.id,Math.round(position*1000),JSON.stringify(playlist),resume);
  if(!resume && !prefs.autoResume && position>=1) {
    return dialog('이어서 재생할까요?',`<p>${escapeHtml(v.name)}<br>${time(position)}에서 멈췄습니다.</p>
      <div class="confirm" data-id="${escapeHtml(v.id)}"><button data-action="restart">처음부터</button>
      <button class="primary" data-action="continue">이어보기</button></div>`);
  }
  startQueue(playlist,playlist.indexOf(v.id),position);
}
function playPrivate(v) {
  if(!v || !listed(v) || temporary(v.id))return;
  menuVideo=null;
  if(android)return android.playPrivate(v.id);
  resetQueue();
  playlist=[v.id];
  muted=false;
  openTrack(0,0,true);
}
function clearPrivateSession() {
  clearTimeout(searchTimer);
  $('#search').value=previousQuery='';
  $('#searchBox').hidden=true;
  if($('#shade').hidden) {
    $('#panel').removeAttribute('aria-label');
    $('#panel').replaceChildren();
    lastFocus=null;
  }
  $('.top b').textContent=$('#clock').textContent=scrubTime.querySelector('span').textContent='';
  seek.value=0;
  seek.max=1;
  seek.removeAttribute('aria-valuetext');
  seek.style.removeProperty('--played');
  sceneCanvas.width=0;
  started=completed=false;
  playhead=requestedPosition=0;
  privateMode=false;
}
// Android owns the playlist so advancing also works while WebView is hidden.
let externalVideo;
function nativeExternal(row) {
  if(android && temporary(row?.id))externalVideo={...row,status:UNPLAYED,favorite:false,position:0,seen:0};
}
function nativeTrack(id,ms,silent,isPrivate=false) {
  const v=temporary(id)?(externalVideo?.id===id?externalVideo:null):byId(id);
  if(!android || !v)return;
  if(!temporary(id) && !listed(v))return android.control('stop',0);
  if(!$('#shade').hidden)hidePanel();
  if(!temporary(id))externalVideo=null;
  muted=silent;
  displayTrack(v,ms/1000,isPrivate);
}
function nativeOptions(id,prev,next,rate,active) {
  if(!android || current?.id!==id)return;
  $('[data-action=previous-video]').disabled=privateMode || !prev;
  $('[data-action=next-video]').disabled=privateMode || !next;
  $('#playOptions').classList.toggle('active',active);
  speed=rate;
  syncButtons();
}
function displayTrack(v,position,isPrivate=false) {
  stopStepping();
  cancelGesture();
  $('#toast').hidden=true;
  if(current)checkpoint();
  else {
    full=rotationLocked=false;
    rememberPlaybackView();
  }
  clearInterval(checkpointTimer);
  trackSerial++;
  started=completed=false;
  if(privateMode)clearPrivateSession();
  privateMode=isPrivate;
  if(privateMode) {
    // Keep player events and library re-indexing independent of the saved row.
    v={...v,...historyEntry({})};
    playlist=[v.id];
    $('[data-action=previous-video]').disabled=$('[data-action=next-video]').disabled=true;
  }
  current=v;
  requestedPosition=playhead=position;
  paused=true;
  document.body.classList.add('playing');
  player.hidden=false;
  updateLocalTime();
  $('#battery').hidden=true;
  if(!android && navigator.getBattery)navigator.getBattery().then(b=>{
    if(current!==v)return;
    browserBattery=b;
    batteryChanged(v.id,Math.round(b.level*100));
    b.onlevelchange=()=>batteryChanged(v.id,Math.round(b.level*100));
  }).catch(()=>{});
  openDisplay(v.id);
  $('.top b').textContent=(privateMode?'기록 없이 재생 · ':'')+v.name;
  updateClock(playhead);syncButtons();reveal();
  if(exploring() && !touchLocked)$('#toggle').focus({preventScroll:true});
}
function setBrowserRate(rate) {
  const before=video.playbackRate;
  try {
    video.playbackRate=rate;
    if(video.playbackRate===rate)return true;
  } catch {}
  try {video.playbackRate=before} catch {}
  displayFeedback('지원하지 않는 재생 속도입니다');
  return false;
}
function openTrack(next,position=0,isPrivate=false) {
  const v=byId(playlist[next]);
  if(!v || !listed(v))return;
  index=next;
  displayTrack(v,position,isPrivate);
  const requested=prefs.speeds?.[v.id]||controlSettings().defaultSpeed;
  video.src=v.src;
  video.muted=muted;
  if(!setBrowserRate(requested) && video.playbackRate!==speed)setBrowserRate(speed);
  speed=video.playbackRate;
  syncButtons();
  video.currentTime=position;
  playBrowser();
}
function playBrowser() {
  const session=trackSerial;
  video.play().catch(e=>{
    if(session===trackSerial && e.name!=='AbortError')playbackError(video.error || e);
  });
}
function playbackError(error) {
  if(!current || android)return;
  if(skipFailedTrack())return;
  const item=current,wasPrivate=privateMode;
  exitPlayer();
  const position=started?item.position:requestedPosition;
  showMediaError(error,item,()=>wasPrivate?playPrivate(item):playVideo(item,true,position));
}
function showMediaError(error,file,retry) {
  let text='동영상을 재생할 수 없습니다.',label='다시 시도',action=retry;
  if(['NotAllowedError','SecurityError'].includes(error?.name)) {
    text='파일을 열 수 없습니다. 접근 권한을 확인해 주세요.';
    label='파일 다시 선택';
    action=()=>$('#file').click();
  } else if(error?.name==='NotSupportedError' || error?.code===4 || error?.code===3) {
    // Browsers can also report a missing source or damaged data as a format error.
    text='파일이나 형식을 확인해 주세요.';
    label='파일 정보';
    action=()=>showFileInfo(file);
  } else if(error?.name==='NotReadableError' || error?.code===2) {
    text='동영상 데이터를 읽지 못했습니다.';
  }
  dialog('재생 오류',`<p>${escapeHtml(file.name)}<br>${text}</p>
    <div class="confirm"><button data-action="close">닫기</button>
    <button class="primary" id="recover">${label}</button></div>`);
  $('#recover').onclick=()=>{hidePanel();action()};
}
function exitPlayer(stoppedByAndroid=false) {
  if(!current)return;
  stopStepping();
  cancelGesture();
  checkpoint();
  clearInterval(checkpointTimer);
  trackSerial++;
  touchLockChanged(current.id,false);
  brightness=1;video.style.filter='';
  if(android) {if(!stoppedByAndroid)android.control('stop',0)}
  else {
    if(rotationLocked)screen.orientation?.unlock?.();
    if(document.pictureInPictureElement===video)document.exitPictureInPicture().catch(()=>{});
    if(document.fullscreenElement)document.exitFullscreen();
    video.pause();video.removeAttribute('src');video.load();
  }
  externalVideo=null;
  if(privateMode)clearPrivateSession();
  current=null;playlist=[];index=-1;
  if(!android)resetQueue();
  clearTimeout(timer);clearTimeout(minuteTimer);hero=0;
  if(browserBattery){browserBattery.onlevelchange=null;browserBattery=null}
  document.body.classList.remove('playing');player.hidden=true; render();
}
async function pictureInPicture() {
  if(privateMode || privacySettings.appLock)return;
  if(android)return android.control('pip',0);
  try {
    if(document.pictureInPictureElement===video)await document.exitPictureInPicture();
    else if(document.pictureInPictureEnabled && video.requestPictureInPicture)await video.requestPictureInPicture();
    else if(video.webkitSupportsPresentationMode?.('picture-in-picture'))video.webkitSetPresentationMode('picture-in-picture');
    else toast('이 기기에서는 화면 속 화면을 지원하지 않습니다');
  } catch {toast('화면 속 화면을 열 수 없습니다')}
}
function playerAction(action) {
  if(!current)return;
  if(action==='unlock')return setTouchLock(false);
  if(touchLocked)return;
  if(action==='player-more')return playerOverflow();
  if(action==='frame-prev' || action==='frame-next')return stepScene(action==='frame-prev'?-1:1);
  if(action==='capture')return captureScene();
  if(action==='info-scene')return sceneInfo();
  if(action==='lock')return setTouchLock(true);
  if(action==='exit')return back();
  if(action==='previous-video' || action==='next-video') {
    if(privateMode)return;
    const direction=action==='previous-video'?-1:1;
    return android?android.control('move',direction):advanceQueue(direction);
  }
  if(action==='options')return android?android.control('options',0):queueDialog();
  if(action==='pip')return pictureInPicture();
  if(action==='captions')return android?.control('captions',0);
  if(action==='aspect')return changeAspect();
  if(action==='rotation')return toggleRotation();
  if(action==='resetZoom')return resetFrame();
  if(action==='toggle') {
    stopStepping();
    if(android) android.control(paused?'resume':'pause',0);
    else if(paused) playBrowser(); else video.pause();
  }
  if(action==='heart' && !privateMode) toggleFavorite(current);
  if(action==='mute'){
    muted=!muted;
    if(android)android.control('mute',Number(muted));else video.muted=muted;
  }
  if(action==='fullscreen'){
    if(android){full=!full;android.control('fullscreen',Number(full))}
    else if(document.fullscreenElement)document.exitFullscreen();
    else if(player.requestFullscreen)player.requestFullscreen().then(async()=>{
      // Mobile browsers may support full screen but decline orientation locks.
      try {if(document.fullscreenElement===player && !rotationLocked)await screen.orientation?.lock?.('landscape')} catch {}
    }).catch(()=>toast('전체 화면을 열 수 없습니다'));
    else if(video.webkitEnterFullscreen)video.webkitEnterFullscreen();
  }
  if(action==='speed'){
    const next=speedChoices[(speedChoices.indexOf(speed)+1)%speedChoices.length];
    if(android)android.control('speed',next);
    else if(setBrowserRate(next)) {
      speed=next;
      if(!privateMode) {
        prefs.speeds??={};
        prefs.speeds[current.id]=speed;
        writeLocal('preferences',prefs);
      }
    }
  }
  syncButtons();reveal();
}
function bounded(seconds) {
  return Math.max(0,Math.min(seconds,current.duration||0));
}
function seekTo(seconds) {
  const target=bounded(seconds);
  playhead=target;updateClock(target);
  if(android) android.control('seek',Math.round(target*1000));
  else {
    video.currentTime=target;
    completed=false;
    checkpoint();
  }
  reveal();
}
function clearScene() {
  clearTimeout(feedbackTimer);
  clearTimeout(frameTimer);
  frameTimer=null;
  if(android?.preview && current && !privateMode)android.preview(current.id,-1,0,false);
  if(probeFrame) {
    probeFrame.onseeked=null;
    probeFrame.removeAttribute('src');
    probeFrame.load();
    probeFrame=null;
  }
  scrubTime.hidden=sceneCanvas.hidden=true;
}
// The browser preview has a separate, muted playhead. Android draws above the WebView.
function browserScene(target) {
  if(!current.src)return;
  if(!probeFrame) {
    const probe=probeFrame=document.createElement('video');
    probe.muted=probe.playsInline=true;
    probe.onseeked=()=>{
      if(probeFrame!==probe || probe.seeking || !probe.videoWidth)return;
      const scale=Math.min(336/probe.videoWidth,189/probe.videoHeight);
      sceneCanvas.width=Math.max(1,Math.round(scale*probe.videoWidth));
      sceneCanvas.height=Math.max(1,Math.round(scale*probe.videoHeight));
      sceneCanvas.getContext('2d').drawImage(probe,0,0,sceneCanvas.width,sceneCanvas.height);
      sceneCanvas.hidden=false;
    };
    probe.src=current.src;
  }
  probeFrame.targetTime=target;
  if(!frameTimer)frameTimer=setTimeout(()=>{
    frameTimer=null;
    probeFrame.currentTime=probeFrame.targetTime;
  },50);
}
function feedback(target,origin,hold=false) {
  clearTimeout(feedbackTimer);
  meter.hidden=true;
  if(android?.preview && !privateMode) {
    scrubTime.hidden=true;
    return android.preview(current.id,Math.round(target*1000),Math.round(origin*1000),hold);
  }
  if(!android && !privateMode)browserScene(target);
  const diff=Math.round(target-origin);
  scrubTime.querySelector('span').textContent=time(target)+(diff?'  ('+(diff>0?'+':'−')+time(Math.abs(diff))+')':'');
  scrubTime.hidden=false;
  if(!hold)feedbackTimer=setTimeout(clearScene,800);
}
function skip(seconds) {
  const origin=+seek.value;
  seekTo(origin+seconds);
  feedback(+seek.value,origin);
}
seek.onpointerdown=beginBar;
seek.onpointermove=moveBar;
seek.onpointerup=endBar;
seek.onlostpointercapture=e=>{if(barDrag?.id===e.pointerId)cancelGesture()};
seek.onkeydown=e=>{
  if(!current || dragging || touchLocked || !['ArrowLeft','ArrowRight','ArrowDown','ArrowUp'].includes(e.key))return;
  e.preventDefault();
  skip(e.key==='ArrowLeft' || e.key==='ArrowDown'?-1:1);
};
seek.oninput=()=>{
  if(barDrag || !current || touchLocked)return;
  dragging=true;
  updateClock(+seek.value);
  feedback(+seek.value,playhead,true);
  reveal();
};
function commitSeek() {
  if(barDrag || !dragging || !current || touchLocked)return;
  dragging=false;
  feedback(+seek.value,playhead);
  seekTo(+seek.value);
}
seek.onchange=commitSeek;

function clearTap() {
  clearTimeout(pendingTap?.timer);
  pendingTap=null;
}
function cancelGesture() {
  releaseBar();
  endHold();
  clearTimeout(meterTimer);
  meter.hidden=true;
  pointers.clear();
  pinch=null;
  clearTap();
  clearScene();
  const seeking=dragging;
  if(seeking && current)updateClock(playhead);
  dragging=false;
  gesture=null;
  if(seeking && current){refreshSceneTools();reveal()}
}
function midpoint() {
  const [a,b]=pointers.values();
  return {x:(a.x+b.x)/2,y:(a.y+b.y)/2,span:Math.hypot(b.x-a.x,b.y-a.y)};
}
function runGesture(action,x) {
  if(!current || touchLocked)return;
  if(action==='toggle')playerAction('toggle');
  if(action==='seek')skip((x<player.clientWidth/2?-1:1)*controlSettings().seekSeconds);
}
function singleTap(x) {
  if(!current || touchLocked)return;
  const side=x/player.clientWidth;
  if(side<1/3 || side>2/3)runGesture(controlSettings().tapAction,x);
  else if(exploring() || controls.classList.contains('off'))reveal();
  else controls.classList.add('off');
}
function tap(x,y) {
  // A side tap must not seek if a second tap pauses the video.
  if(pendingTap) {
    const first=pendingTap;
    clearTap();
    if(Math.hypot(x-first.x,y-first.y)<48)return runGesture(controlSettings().doubleAction,x);
    singleTap(first.x);
  }
  pendingTap={x,y,timer:setTimeout(()=>{pendingTap=null;singleTap(x)},300)};
}
// Suppress the native fling after a swipe, which can consume the next button tap.
player.addEventListener('touchstart',e=>{
  if(e.cancelable && !e.target.closest('button,input,#shade'))e.preventDefault();
},{passive:false});
player.oncontextmenu=e=>e.preventDefault();
player.onpointerdown=e=>{
  if(e.button!==0 || !current || barDrag)return;
  if(touchLocked){
    if(!e.target.closest('#unlock'))showUnlock();
    return;
  }
  if(e.target.closest('button,input,#shade')){clearTap();return}
  if(!pointers.size && !e.isPrimary)return;
  player.setPointerCapture(e.pointerId);
  pointers.set(e.pointerId,{x:e.clientX,y:e.clientY});
  if(pointers.size>1) {
    clearTap();
    endHold();
    meter.hidden=true;
    if(gesture?.axis==='x')updateClock(gesture.origin);
    gesture=null;dragging=false;
    clearScene();
    pinch=midpoint();
    return;
  }
  // The second press can begin just before the timeout and end after it.
  if(pendingTap)clearTimeout(pendingTap.timer);
  gesture={id:e.pointerId,x:e.clientX,y:e.clientY,origin:+seek.value,pan:canPan};
  holdTimer=setTimeout(beginHold,500);
};
player.onpointermove=e=>{
  if(touchLocked)return;
  const point=pointers.get(e.pointerId);
  if(point){point.x=e.clientX;point.y=e.clientY}
  if(pinch) {
    if(!point || pointers.size!==2)return;
    const next=midpoint();
    if(pinch.span && next.span)moveFrame(next.span/pinch.span,pinch.x,pinch.y,next.x,next.y);
    pinch=next;
    return;
  }
  if(!gesture) {
    if(e.pointerType==='mouse')reveal();
    return;
  }
  if(gesture.id!==e.pointerId)return;
  const dx=e.clientX-gesture.x,dy=e.clientY-gesture.y;
  if(!gesture.axis) {
    if(Math.max(Math.abs(dx),Math.abs(dy))<8)return;
    clearTap();
    clearTimeout(holdTimer);
    const side=gesture.x/player.clientWidth;
    const vertical=Math.abs(dy)>Math.abs(dx);
    // Once zoomed, preserve free panning in the middle half of the image.
    if(vertical && (!gesture.pan || side<.25 || side>.75)) {
      gesture.axis='level';
      gesture.volume=side>=.5;
      clearScene();
    } else gesture.axis=gesture.pan?'pan':'x';
  }
  if(gesture.axis==='level') {
    adjustLevel(gesture,-dy/player.clientHeight);
    return;
  }
  if(gesture.axis==='pan') {
    moveFrame(1,gesture.x,gesture.y,e.clientX,e.clientY);
    gesture.x=e.clientX;gesture.y=e.clientY;
    return;
  }
  if(gesture.axis!=='x')return;
  dragging=true;
  const span=Math.min(current.duration||0,120);
  gesture.target=bounded(gesture.origin+span*dx/player.clientWidth);
  updateClock(gesture.target);
  feedback(gesture.target,gesture.origin,true);
  reveal();
};
player.onpointerup=e=>{
  pointers.delete(e.pointerId);
  if(pinch) {
    // Ignore the last finger until it lifts so a pinch never becomes a tap/seek.
    if(!pointers.size)pinch=null;
    else if(pointers.size===2)pinch=midpoint();
    return;
  }
  if(gesture?.id!==e.pointerId)return;
  const g=gesture;
  gesture=null;
  endHold();
  if(g.axis==='level')fadeMeter();
  if(g.axis==='x') {
    dragging=false;
    seekTo(g.target);
    feedback(g.target,g.origin);
  } else if(!g.axis)tap(g.x,g.y);
};
player.onpointercancel=cancelGesture;
player.onlostpointercapture=e=>{if(pointers.has(e.pointerId))cancelGesture()};
window.addEventListener('blur',cancelGesture);
function fullscreenChanged(value) {
  full=value;
  if(current){syncButtons();reveal()}
}
document.addEventListener('fullscreenchange',()=>{
  if(!document.fullscreenElement) {
    rotationLocked=false;
    try {screen.orientation?.unlock?.()} catch {}
  }
  fullscreenChanged(document.fullscreenElement===player);
  browserFrame.render();
});
window.addEventListener('resize',()=>{
  if(!current)return;
  cancelGesture();
  layoutPlayer();
  browserFrame.render();
});
video.addEventListener('loadedmetadata',()=>browserFrame.render());
document.addEventListener('visibilitychange',async()=>{
  if(!document.hidden)return;
  cancelGesture();
  if(android || !current || document.pictureInPictureElement===video)return;
  const session=trackSerial;
  if(!privateMode && controlSettings().autoPip && !video.paused && document.pictureInPictureEnabled && video.requestPictureInPicture) {
    try {await video.requestPictureInPicture();return} catch {}
  }
  if(session===trackSerial && document.hidden && !prefs.backgroundAudio && document.pictureInPictureElement!==video)video.pause();
});
if(!android) {
  for(const e of ['timeupdate','play','playing','pause','ended','loadedmetadata','seeked']){
    video.addEventListener(e,()=>tick(video.currentTime,video.duration,video.paused,video.ended));
  }
  video.addEventListener('playing',()=>{
    if(!current || video.paused || video.readyState<2)return;
    failedTracks.clear();
    const first=!started || completed;
    started=true;
    completed=false;
    if(first)checkpoint(true);
    clearInterval(checkpointTimer);
    if(!privateMode)checkpointTimer=setInterval(()=>checkpoint(),5000);
  });
  video.addEventListener('pause',()=>{
    if(!video.paused)return;
    clearInterval(checkpointTimer);
    checkpoint();
  });
  video.addEventListener('ended',()=>{
    if(!current || !started || !video.ended || video.error)return;
    completed=true;
    clearInterval(checkpointTimer);
    checkpoint();
    if(prefs.autoNext!==false || repeatQueue)advanceQueue(1);
  });
  video.addEventListener('error',()=>{if(current && video.error)playbackError(video.error)});
  window.addEventListener('pagehide',()=>checkpoint());
}
document.onkeydown=e=>{
  if(e.key==='Escape' && barDrag)return cancelGesture();
  if(e.key==='Escape')return back();
  if(!$('#shade').hidden)return;
  if(touchLocked){
    if(!e.target.closest('#unlock')){showUnlock();unlock.focus({preventScroll:true});e.preventDefault()}
    return;
  }
  if(current && !e.target.closest('input,button')){
    if(e.key==='ArrowRight'||e.key==='ArrowLeft'){
      e.preventDefault();skip((e.key==='ArrowRight'?1:-1)*controlSettings().seekSeconds);return;
    }
    const actions={' ':'toggle',m:'mute',f:'fullscreen'};
    if(actions[e.key]){e.preventDefault();playerAction(actions[e.key])}
  }
};
async function importFile(f) {
  const id='file'+f.size+'-'+f.lastModified+'-'+Array.from(f.name).reduce((a,c)=>(31*a+c.codePointAt(0))>>>0,0);
  const previous=byId(id);
  const src=URL.createObjectURL(f), probe=document.createElement('video');
  probe.muted=true;probe.playsInline=true;
  try{
    await new Promise((resolve,reject)=>{
      const timeout=setTimeout(reject,10000);
      probe.onloadeddata=()=>{clearTimeout(timeout);resolve()};
      probe.onerror=()=>{clearTimeout(timeout);reject(probe.error)};
      probe.src=src;
    });
    if(!probe.videoWidth)throw new DOMException('','NotSupportedError');
    if(previous) {
      URL.revokeObjectURL(previous.src);
      previous.src=src;
      previous.file=f;
      return previous;
    }
    const c=document.createElement('canvas');
    c.width=Math.min(1280,probe.videoWidth);c.height=c.width*probe.videoHeight/probe.videoWidth;
    c.getContext('2d').drawImage(probe,0,0,c.width,c.height);
    const item=indexVideo({id,src,thumb:c.toDataURL('image/jpeg',.86),name:f.name,duration:probe.duration,size:f.size,modified:f.lastModified,width:probe.videoWidth,height:probe.videoHeight,mime:f.type,folder:'불러온 파일',path:'불러온 파일/'});
    item.file=f;
    videos.unshift(item);
    return item;
  }catch(error){
    URL.revokeObjectURL(src);
    showMediaError(error,f,()=>importFiles([f]));
  }
}
async function importFiles(files) {
  const added=[];
  for(const f of files){const v=await importFile(f);if(v)added.push(v)}
  navigate(1);
  if(added.length===1 && $('#shade').hidden)playVideo(added[0]);
}
$('#file').onchange=e=>{
  const files=[...e.target.files];e.target.value='';
  importFiles(files);
};
// Expired legacy entries must not be re-imported into Android's service.
privacyPrune(privacySettings.historyDays);
render();
if(android){
  applyFileChanges();
  loadHistory();
  privacyPrune(privacySettings.historyDays);
  document.body.classList.add('native');video.hidden=true;
  const refresh=$('.actions [data-action=open]');
  refresh.dataset.action='refresh';
  refresh.ariaLabel='동영상 새로고침';
  refresh.innerHTML=icon('RefreshCw',19)+'<span>새로고침</span>';
  android.initialize(needsRates());
} else {
  document.addEventListener('visibilitychange',()=>{if(!document.hidden)privacyPrune(privacySettings.historyDays)});
  fetch('demo/library.json').then(r=>r.ok?r.json():[]).catch(()=>[]).then(data=>libraryLoaded([...videos,...data],'browser'));
}
