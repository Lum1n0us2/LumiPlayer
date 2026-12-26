'use strict';
const player=$('#player'), video=$('video'), controls=$('#controls'), seek=$('#seek');
let current=null, paused=true, muted=false, speed=1, timer, dragging=false, full=false;
function reveal() {
  controls.classList.remove('off');
  clearTimeout(timer);
  if(!paused && !dragging) timer=setTimeout(()=>controls.classList.add('off'),3100);
}
function syncButtons() {
  $('#toggle').innerHTML=icon(paused?'Play':'Pause',32,true);
  $('#toggle').ariaLabel=paused?'재생':'일시 정지';
  $('#mute').innerHTML=icon(muted?'VolumeX':'Volume2');
  $('#mute').ariaLabel=muted?'음소거 해제':'음소거';
  $('#speed').textContent=speed+'×';
  $('#expand').innerHTML=icon(full?'Minimize':'Maximize');
  $('#expand').ariaLabel=full?'전체 화면 종료':'전체 화면';
  $('.top button:last-child').innerHTML=icon('Heart',22,current.favorite);
}
function updateClock(seconds) {
  $('#clock').textContent=time(seconds)+' / '+time(current.duration);
  seek.max=current.duration||1;
  seek.value=seconds;
}
function tick(position,duration,stopped,ended=false) {
  if(!current)return;
  if(duration>0 && isFinite(duration)) current.duration=duration;
  if(!dragging){
    current.position=ended?0:position;
    updateClock(ended?duration:position);
    if(ended || stopped || Math.floor(position)!==current.lastSave){
      current.lastSave=Math.floor(position);save(current);
    }
  }
  if(paused!==stopped){paused=stopped;syncButtons();reveal()}
}
function playVideo(v) {
  if(!v)return;
  current=v; v.seen=Date.now();
  paused=true; speed=1; muted=false; full=false; dragging=false;
  document.body.classList.add('playing');
  player.hidden=false;
  $('.top b').textContent=v.name;
  updateClock(v.position||0); syncButtons(); reveal();
  if(android) return android.play(v.id,Math.round((v.position||0)*1000));
  video.src=v.src;
  video.muted=false;
  video.currentTime=v.position||0;
  video.play().catch(e=>{if(e.name!=='AbortError' && current) playbackError()});
}
function playbackError() {
  exitPlayer(); toast('이 동영상을 재생할 수 없습니다');
}
function exitPlayer() {
  if(!current)return;
  if(android) android.control('stop',0);
  else {
    if(document.fullscreenElement)document.exitFullscreen();
    video.pause();video.removeAttribute('src');video.load();
  }
  save(current);current=null;
  clearTimeout(timer);hero=0;
  document.body.classList.remove('playing');player.hidden=true; render();
}
function playerAction(action) {
  if(!current)return;
  if(controls.classList.contains('off')) {reveal();return}
  if(action==='exit')return exitPlayer();
  if(action==='toggle') {
    if(android) android.control(paused?'resume':'pause',0);
    else if(paused) video.play().catch(playbackError); else video.pause();
  }
  if(action==='heart') toggleFavorite(current);
  if(action==='mute'){
    muted=!muted;
    if(android)android.control('mute',Number(muted));else video.muted=muted;
  }
  if(action==='fullscreen'){
    if(android){full=!full;android.control('fullscreen',Number(full))}
    else if(document.fullscreenElement)document.exitFullscreen();
    else if(player.requestFullscreen)player.requestFullscreen().catch(()=>toast('전체 화면을 열 수 없습니다'));
    else if(video.webkitEnterFullscreen)video.webkitEnterFullscreen();
  }
  if(action==='speed'){
    const choices=[0.5,0.75,1,1.25,1.5,2];
    speed=choices[(choices.indexOf(speed)+1)%choices.length];
    if(android) android.control('speed',speed); else video.playbackRate=speed;
  }
  if(action==='rewind'||action==='forward') seekTo(+seek.value+(action==='forward'?10:-10));
  syncButtons();reveal();
}
function seekTo(seconds) {
  const target=Math.max(0,Math.min(seconds,current.duration));
  current.position=target;updateClock(target);
  if(android) android.control('seek',target*1000); else video.currentTime=target;
}
seek.oninput=()=>{dragging=true;updateClock(+seek.value);reveal()};
seek.onchange=()=>{dragging=false;seekTo(+seek.value);reveal()};
seek.onpointercancel=()=>{dragging=false;reveal()};
player.onclick=e=>{
  if(e.target.closest('button,input'))return;
  if(controls.classList.contains('off')||paused)reveal();
  else controls.classList.add('off');
};
player.onpointermove=e=>{if(e.pointerType==='mouse')reveal()};
document.addEventListener('fullscreenchange',()=>{full=!!document.fullscreenElement;if(current)syncButtons()});
for(const e of ['timeupdate','play','pause','ended','loadedmetadata']){
  video.addEventListener(e,()=>tick(video.currentTime,video.duration,video.paused,video.ended));
}
document.onkeydown=e=>{
  if(e.key==='Escape')return back();
  if(current && !e.target.closest('input,button')){
    const actions={' ':'toggle',ArrowRight:'forward',ArrowLeft:'rewind',m:'mute',f:'fullscreen'};
    if(actions[e.key]){e.preventDefault();reveal();playerAction(actions[e.key])}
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
    return item;
  }catch{URL.revokeObjectURL(src);toast('재생 가능한 동영상을 선택해 주세요')}
}
$('#file').onchange=async e=>{
  const files=[...e.target.files];e.target.value='';
  const added=[];
  for(const f of files){const v=await importFile(f);if(v)added.push(v)}
  navigate(0);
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
