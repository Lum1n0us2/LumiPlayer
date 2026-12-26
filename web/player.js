'use strict';
const player=$('#player'), video=$('video'), controls=$('#controls'), seek=$('#seek');
const scrubTime=$('#scrubTime');
const sceneCanvas=$('#scrubTime canvas');
let probeFrame,frameTimer,minuteTimer,browserBattery;
const meter=$('#levelMeter'),fast=$('#fast'),unlock=$('#unlock');
let touchLocked=false,unlockTimer,meterTimer,holdTimer,boosting=false,brightness=1;
let current=null, paused=true, muted=false, speed=1, timer, dragging=false, full=false;
let playlist=[], index=-1, gesture=null, pendingTap=null, feedbackTimer;
const pointers=new Map();
let pinch=null;
$('#captions').hidden=!android;
$('#playOptions').hidden=!android;
// The native subtitle layer stays above the video and below these transparent controls.
function captionInset() {
  if(!current || !android?.inset || !player.clientHeight)return;
  const hidden=controls.hidden || controls.classList.contains('off');
  android.inset(current.id,hidden?0:$('.bottom').offsetHeight/player.clientHeight);
}
if(android) {
  new ResizeObserver(captionInset).observe($('.bottom'));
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
  if(!paused && !dragging && delay)timer=setTimeout(()=>controls.classList.add('off'),delay*1000);
}
function showUnlock() {
  clearTimeout(unlockTimer);
  unlock.hidden=false;
  unlockTimer=setTimeout(()=>unlock.hidden=true,3000);
}
function touchLockChanged(id,locked) {
  if(current?.id!==id || touchLocked===locked)return;
  cancelGesture();
  clearTimeout(timer);
  clearTimeout(unlockTimer);
  controls.hidden=touchLocked=locked;
  unlock.hidden=true;
  if(locked)showUnlock();else reveal();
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
  if(paused)return;
  boosting=true;
  clearScene();
  meter.hidden=true;
  fast.hidden=false;
  if(android)android.control('boost',1);else video.playbackRate=2;
}
function endHold(){
  clearTimeout(holdTimer);
  if(!boosting)return;
  boosting=false;
  fast.hidden=true;
  if(android)android.control('boost',0);else video.playbackRate=speed;
}
function syncButtons() {
  $('#toggle').innerHTML=icon(paused?'Play':'Pause',28,true);
  $('#toggle').ariaLabel=paused?'재생':'일시 정지';
  if(!android){
    $('[data-action=previous-video]').disabled=index<=0;
    $('[data-action=next-video]').disabled=index>=playlist.length-1;
  }
  $('#mute').innerHTML=icon(muted?'VolumeX':'Volume2');
  $('#mute').ariaLabel=muted?'음소거 해제':'음소거';
  $('#speed').textContent=speed+'×';
  $('#expand').innerHTML=icon(full?'Minimize':'Maximize');
  $('#expand').ariaLabel=full?'전체 화면 종료':'전체 화면';
  $('#expand').setAttribute('aria-pressed',String(full));
  $('.top [data-action=exit]').ariaLabel=full?'전체 화면 종료':'목록으로 돌아가기';
  $('.top [data-action=heart]').innerHTML=icon('Heart',22,current.favorite);
}
function updateClock(seconds) {
  $('#clock').textContent=time(seconds)+' / '+time(current.duration);
  seek.max=current.duration||1;
  seek.value=seconds;
  seek.style.setProperty('--played',(+seek.value/+seek.max*100)+'%');
}
function tick(position,duration,stopped,ended=false,id) {
  if(!current || (id && id!==current.id))return;
  if(stopped && boosting)endHold();
  if(duration>0 && isFinite(duration)) current.duration=duration;
  if(!dragging){
    current.position=ended?0:position;
    updateClock(ended?duration:position);
    if(ended || stopped!==paused || Math.floor(position)!==current.lastSave){
      current.lastSave=Math.floor(position);save(current);
    }
  }
  if(paused!==stopped){paused=stopped;syncButtons();reveal()}
}
function playVideo(v,resume=false,position=v?.position||0) {
  if(!v)return;
  // Freeze the order before play date, progress or favorites can change it.
  const files=visibleFiles.includes(v)?visibleFiles:videos.filter(listed).sort(compare);
  playlist=files.map(item=>item.id);
  if(!playlist.includes(v.id))playlist=[v.id];
  if(android)return android.play(v.id,Math.round(position*1000),JSON.stringify(playlist),resume);
  if(!resume && !prefs.autoResume && position>=1) {
    return dialog('이어서 재생할까요?',`<p>${escapeHtml(v.name)}<br>${time(position)}에서 멈췄습니다.</p>
      <div class="confirm" data-id="${escapeHtml(v.id)}"><button data-action="restart">처음부터</button>
      <button class="primary" data-action="continue">이어보기</button></div>`);
  }
  muted=false;
  openTrack(playlist.indexOf(v.id),position);
}
// Android owns the playlist so advancing also works while WebView is hidden.
function nativeTrack(id,ms,silent) {
  const v=byId(id);
  if(!android || !v)return;
  muted=silent;
  displayTrack(v,ms/1000);
}
function nativeOptions(id,prev,next,rate,active) {
  if(!android || current?.id!==id)return;
  $('[data-action=previous-video]').disabled=!prev;
  $('[data-action=next-video]').disabled=!next;
  $('#playOptions').classList.toggle('active',active);
  speed=rate;
  syncButtons();
}
function displayTrack(v,position) {
  cancelGesture();
  if(current)save(current);
  else full=rotationLocked=false;
  current=v;v.seen=Date.now();v.position=position;
  delete v.lastSave;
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
  $('.top b').textContent=v.name;
  updateClock(v.position||0);syncButtons();reveal();
}
function openTrack(next,position=0) {
  const v=byId(playlist[next]);
  if(!v)return;
  index=next;
  displayTrack(v,position);
  speed=prefs.speeds?.[v.id]||1;
  syncButtons();
  video.src=v.src;
  video.muted=muted;
  video.playbackRate=speed;
  video.currentTime=v.position||0;
  video.play().catch(e=>{if(e.name!=='AbortError' && current===v)playbackError()});
}
function playbackError() {
  exitPlayer(); toast('이 동영상을 재생할 수 없습니다');
}
function exitPlayer(stoppedByAndroid=false) {
  if(!current)return;
  cancelGesture();
  touchLockChanged(current.id,false);
  brightness=1;video.style.filter='';
  if(android) {if(!stoppedByAndroid)android.control('stop',0)}
  else {
    if(rotationLocked)screen.orientation?.unlock?.();
    if(document.pictureInPictureElement===video)document.exitPictureInPicture().catch(()=>{});
    if(document.fullscreenElement)document.exitFullscreen();
    video.pause();video.removeAttribute('src');video.load();
  }
  save(current);current=null;playlist=[];index=-1;
  clearTimeout(timer);clearTimeout(minuteTimer);hero=0;
  if(browserBattery){browserBattery.onlevelchange=null;browserBattery=null}
  document.body.classList.remove('playing');player.hidden=true; render();
}
async function pictureInPicture() {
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
  if(action==='lock')return setTouchLock(true);
  if(action==='exit')return back();
  if(action==='previous-video' || action==='next-video') {
    const direction=action==='previous-video'?-1:1;
    return android?android.control('move',direction):openTrack(index+direction);
  }
  if(action==='options')return android?.control('options',0);
  if(action==='pip')return pictureInPicture();
  if(action==='captions')return android?.control('captions',0);
  if(action==='aspect')return changeAspect();
  if(action==='rotation')return toggleRotation();
  if(action==='resetZoom')return resetFrame();
  if(action==='toggle') {
    if(android) android.control(paused?'resume':'pause',0);
    else if(paused) video.play().catch(()=>playbackError()); else video.pause();
  }
  if(action==='heart') toggleFavorite(current);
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
    const choices=[0.5,0.75,1,1.25,1.5,2];
    speed=choices[(choices.indexOf(speed)+1)%choices.length];
    if(android)android.control('speed',speed);
    else {
      video.playbackRate=speed;
      prefs.speeds??={};
      prefs.speeds[current.id]=speed;
      localStorage.setItem('preferences',JSON.stringify(prefs));
    }
  }
  syncButtons();reveal();
}
function bounded(seconds) {
  return Math.max(0,Math.min(seconds,current.duration||0));
}
function seekTo(seconds) {
  const target=bounded(seconds);
  current.position=target;updateClock(target);
  if(android) android.control('seek',Math.round(target*1000)); else video.currentTime=target;
  reveal();
}
function clearScene() {
  clearTimeout(feedbackTimer);
  clearTimeout(frameTimer);
  frameTimer=null;
  if(android?.preview && current)android.preview(current.id,-1,0,false);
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
  if(android?.preview) {
    scrubTime.hidden=true;
    return android.preview(current.id,Math.round(target*1000),Math.round(origin*1000),hold);
  }
  if(!android)browserScene(target);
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
seek.onpointerdown=()=>{dragging=true;reveal()};
seek.oninput=()=>{
  dragging=true;
  updateClock(+seek.value);
  feedback(+seek.value,current.position,true);
  reveal();
};
function commitSeek() {
  if(!dragging || !current || touchLocked)return;
  dragging=false;
  feedback(+seek.value,current.position);
  seekTo(+seek.value);
}
seek.onchange=seek.onpointerup=commitSeek;

function clearTap() {
  clearTimeout(pendingTap?.timer);
  pendingTap=null;
}
function cancelGesture() {
  endHold();
  clearTimeout(meterTimer);
  meter.hidden=true;
  pointers.clear();
  pinch=null;
  clearTap();
  clearScene();
  const seeking=dragging;
  if(seeking && current)updateClock(current.position);
  dragging=false;
  gesture=null;
  if(seeking && current)reveal();
}
function midpoint() {
  const [a,b]=pointers.values();
  return {x:(a.x+b.x)/2,y:(a.y+b.y)/2,span:Math.hypot(b.x-a.x,b.y-a.y)};
}
function singleTap(x) {
  if(touchLocked)return;
  const side=x/player.clientWidth;
  if(side<1/3 || side>2/3)skip(side<.5?-10:10);
  else if(controls.classList.contains('off'))reveal();
  else controls.classList.add('off');
}
function tap(x,y) {
  // A side tap must not seek if a second tap pauses the video.
  if(pendingTap) {
    const first=pendingTap;
    clearTap();
    if(Math.hypot(x-first.x,y-first.y)<48)return playerAction('toggle');
    singleTap(first.x);
  }
  pendingTap={x,y,timer:setTimeout(()=>{pendingTap=null;singleTap(x)},300)};
}
// Suppress the native fling after a swipe, which can consume the next button tap.
player.addEventListener('touchstart',e=>{
  if(e.cancelable && !e.target.closest('button,input'))e.preventDefault();
},{passive:false});
player.oncontextmenu=e=>e.preventDefault();
player.onpointerdown=e=>{
  if(e.button!==0 || !current)return;
  if(touchLocked){
    if(!e.target.closest('#unlock'))showUnlock();
    return;
  }
  if(e.target.closest('button,input')){clearTap();return}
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
  browserFrame.render();
});
video.addEventListener('loadedmetadata',()=>browserFrame.render());
document.addEventListener('visibilitychange',()=>{
  if(document.hidden)cancelGesture();
  if(android || !current || document.pictureInPictureElement===video)return;
  if(document.hidden && !prefs.backgroundAudio)video.pause();
});
for(const e of ['timeupdate','play','pause','ended','loadedmetadata']){
  video.addEventListener(e,()=>tick(video.currentTime,video.duration,video.paused,video.ended));
}
video.addEventListener('ended',()=>{
  if(!android && current && prefs.autoNext!==false)openTrack(index+1);
});
document.onkeydown=e=>{
  if(e.key==='Escape')return back();
  if(touchLocked){
    if(!e.target.closest('#unlock')){showUnlock();e.preventDefault()}
    return;
  }
  if(current && !e.target.closest('input,button')){
    if(e.key==='ArrowRight'||e.key==='ArrowLeft'){
      e.preventDefault();skip(e.key==='ArrowRight'?10:-10);return;
    }
    const actions={' ':'toggle',m:'mute',f:'fullscreen'};
    if(actions[e.key]){e.preventDefault();playerAction(actions[e.key])}
  }
};
async function importFile(f) {
  const id='file'+f.size+'-'+f.lastModified+'-'+Array.from(f.name).reduce((a,c)=>(31*a+c.codePointAt(0))>>>0,0);
  if(byId(id))return byId(id);
  const src=URL.createObjectURL(f), probe=document.createElement('video');
  probe.muted=true;probe.playsInline=true;
  try{
    await new Promise((resolve,reject)=>{
      const timeout=setTimeout(reject,10000);
      probe.onloadeddata=()=>{clearTimeout(timeout);resolve()};
      probe.onerror=()=>{clearTimeout(timeout);reject()};
      probe.src=src;
    });
    if(!probe.videoWidth)throw Error();
    const c=document.createElement('canvas');
    c.width=Math.min(1280,probe.videoWidth);c.height=c.width*probe.videoHeight/probe.videoWidth;
    c.getContext('2d').drawImage(probe,0,0,c.width,c.height);
    const item={id,src,thumb:c.toDataURL('image/jpeg',.86),name:f.name,duration:probe.duration,size:f.size,modified:f.lastModified,width:probe.videoWidth,height:probe.videoHeight,mime:f.type,folder:'불러온 파일',path:'불러온 파일/',...state[id]};
    videos.unshift(item);
    videoIndex.set(item.id,item);
    return item;
  }catch{URL.revokeObjectURL(src);toast('재생 가능한 동영상을 선택해 주세요')}
}
$('#file').onchange=async e=>{
  const files=[...e.target.files];e.target.value='';
  const added=[];
  for(const f of files){const v=await importFile(f);if(v)added.push(v)}
  navigate(1);
  if(added.length===1)playVideo(added[0]);
};
render();
if(android){
  document.body.classList.add('native');video.hidden=true;
  const refresh=$('.actions [data-action=open]');
  refresh.dataset.action='refresh';
  refresh.ariaLabel='동영상 새로고침';
  refresh.innerHTML=icon('RefreshCw',19)+'<span>새로고침</span>';
  android.initialize(needsRates());
} else {
  fetch('demo/library.json').then(r=>r.ok?r.json():[]).catch(()=>[]).then(data=>libraryLoaded([...videos,...data],'browser'));
}
