'use strict';

const sceneTools=$('#sceneTools'),precision=$('#seekPrecision'),sceneTime=$('#sceneTime');
let barDrag,stepProbe;
function preciseTime(seconds) {
  const ms=Math.max(0,Math.round(seconds*1000));
  return time(ms/1000)+'.'+String(ms%1000).padStart(3,'0');
}
function displayedTime(element) {
  if(typeof VideoFrame==='undefined' || element.seeking || element.readyState<2)return null;
  try {
    const frame=new VideoFrame(element);
    try{return frame.timestamp/1e6}finally{frame.close()}
  } catch {return null}
}
function refreshSceneTools() {
  const small=controls.clientHeight<228;
  sceneTools.hidden=!paused || !current || dragging || small || touchLocked;
  if(sceneTools.hidden)return;
  const pos=android?playhead:displayedTime(video)??playhead;
  const value=preciseTime(pos);
  if(sceneTime.textContent!==value)sceneTime.textContent=value;
  const pending=!!stepProbe || !current.duration || (!android && video.seeking);
  const noStep=!android && typeof VideoFrame==='undefined' && !(current.fps>0);
  $('[data-action=frame-prev]').disabled=pending || noStep || pos<=0;
  $('[data-action=frame-next]').disabled=pending || noStep || pos>=current.duration;
  $('[data-action=capture]').disabled=pending;
}
function stopStepping() {
  if(!stepProbe)return;
  const probe=stepProbe;
  stepProbe=null;
  probe.removeAttribute('src');
  probe.load();
}
function probeTime(probe,time) {
  return new Promise((resolve,reject)=>{
    const timeout=setTimeout(fail,3000);
    let frameCheck;
    function done(value) {
      clearTimeout(timeout);
      cancelAnimationFrame(frameCheck);
      probe.onloadedmetadata=probe.onseeked=probe.onerror=probe.onemptied=null;
      if(value===null)reject(new Error('frame unavailable'));else resolve(value);
    }
    function fail(){done(null)}
    // A seek can finish before the compositor exposes the new decoded image.
    function sample() {
      const stamp=displayedTime(probe);
      if(stamp!==null)done(stamp);
      else frameCheck=requestAnimationFrame(sample);
    }
    probe.onseeked=sample;
    probe.onerror=probe.onemptied=fail;
    if(probe.readyState===0)probe.onloadedmetadata=()=>{probe.currentTime=time};
    else probe.currentTime=time;
  });
}
// Seek only a muted, detached probe. A requested time is not a frame timestamp.
// Read the decoded presentation time before the boundary, including on VFR video.
async function adjacentTime(probe,pos,direction,duration) {
  const epsilon=.0001;
  if(direction<0)return probeTime(probe,Math.max(0,pos-epsilon));
  let candidate=pos;
  for(let interval=.01;candidate<=pos;interval*=2) {
    const end=Math.min(duration,pos+interval);
    candidate=await probeTime(probe,end);
    if(end===duration && candidate<=pos)return pos;
  }
  // The exponential search can cross several short frames after a long frame.
  // Find the first transition and use its actual PTS, not the tested boundary.
  if(await probeTime(probe,Math.max(0,candidate-epsilon))===pos)return candidate;
  let low=pos;
  while(candidate-low>epsilon) {
    const mid=(low+candidate)/2;
    const stamp=await probeTime(probe,mid);
    if(stamp<=pos)low=mid;
    else if(stamp<candidate)candidate=stamp;
    else break;
  }
  return candidate;
}
async function stepScene(direction) {
  if(!current || !paused || dragging || touchLocked || stepProbe)return;
  if(android)return android.control('frame',direction);
  if(video.seeking || video.readyState<2)return;
  const pos=displayedTime(video);
  if(pos===null) {
    if(!(current.fps>0))return displayFeedback('프레임 이동을 지원하지 않습니다');
    seekTo(video.currentTime+direction/current.fps);
    return displayFeedback('근사 이동');
  }
  const probe=stepProbe=document.createElement('video');
  probe.muted=probe.playsInline=true;
  probe.src=video.currentSrc;
  refreshSceneTools();
  const origin=video.currentTime;
  try {
    const next=await adjacentTime(probe,pos,direction,video.duration);
    if(probe!==stepProbe || !paused || video.currentTime!==origin || touchLocked)return;
    if(next===pos)return displayFeedback(direction<0?'첫 프레임입니다':'마지막 프레임입니다');
    // HTMLMediaElement seeks truncate to microseconds in some engines.
    seekTo(next+.000001);
  } catch {
    if(probe===stepProbe)displayFeedback('프레임 시각을 확인할 수 없습니다');
  } finally {
    if(probe===stepProbe){stopStepping();refreshSceneTools()}
  }
}

function captureScene() {
  if(android)return android.control('capture',0);
  if(video.mediaKeys)return displayFeedback('보호된 영상은 캡처할 수 없습니다');
  if(video.readyState<2 || video.seeking || !video.videoWidth)return displayFeedback('영상이 준비된 뒤 시도해 주세요');
  const image=document.createElement('canvas');
  const area=player.getBoundingClientRect(),frame=video.getBoundingClientRect();
  const x=Math.max(area.left,frame.left),y=Math.max(area.top,frame.top);
  const width=Math.min(area.right,frame.right)-x,height=Math.min(area.bottom,frame.bottom)-y;
  const sx=video.videoWidth/frame.width,sy=video.videoHeight/frame.height;
  const scale=Math.min(sx,sy);
  image.width=Math.round(width*scale);
  image.height=Math.round(height*scale);
  if(!image.width || !image.height)return displayFeedback('보이는 영상이 없습니다');
  try {
    image.getContext('2d').drawImage(video,(x-frame.left)*sx,(y-frame.top)*sy,
      width*sx,height*sy,0,0,image.width,image.height);
  } catch {return displayFeedback('화면을 캡처할 수 없습니다')}
  if(document.fullscreenElement===player)player.append($('#shade'));
  const when=preciseTime(displayedTime(video)??video.currentTime);
  const warning=privateMode?'<p>기록 없이 재생 중입니다. 저장한 이미지는 재생을 마친 뒤에도 남습니다.</p>':'';
  dialog('화면 캡처',`${warning}<p>${when} · ${image.width} × ${image.height} · PNG</p>
    <div class="confirm"><button data-action="close">취소</button>
    <button id="saveScene" class="primary">다운로드</button></div>`);
  image.id='capturedFrame';
  image.setAttribute('aria-label',when+' 장면');
  $('#panel .dialogTitle').after(image);
  const save=$('#saveScene');
  save.onclick=()=>{
    save.disabled=true;
    const fail=()=>{hidePanel();displayFeedback('이미지를 저장할 수 없습니다')};
    try {
      image.toBlob(blob=>{
        if(!save.isConnected || $('#shade').hidden)return;
        if(!blob?.size)return fail();
        const link=document.createElement('a');
        link.download='LumiPlayer-'+Date.now()+'.png';
        link.href=URL.createObjectURL(blob);
        link.click();
        setTimeout(()=>URL.revokeObjectURL(link.href),30000);
        hidePanel();
        displayFeedback('브라우저에 다운로드를 요청했습니다');
      },'image/png');
    } catch {fail()}
  };
}
function sceneInfo() {
  if(android)return android.control('info',0);
  if(document.fullscreenElement===player)player.append($('#shade'));
  const kbps=current.size>0 && current.duration>0 ? Math.round(current.size*8/current.duration/1000):0;
  const rows=[['파일 형식',current.mime||extension(current)],['영상 코덱',current.videoCodec],
    ['음성 코덱',current.audioCodec],['해상도',resolution(current)],['프레임률',frameRate(current)],
    ['평균 비트레이트',kbps?'약 '+kbps+' kbps':''],['디코더',current.decoder]];
  dialog('재생 정보',`<dl>${rows.map(([k,v])=>`<dt>${k}</dt><dd>${escapeHtml(v||'확인 불가')}</dd>`).join('')}</dl>`);
}

// Keep the playhead untouched until release. Accumulating horizontal deltas avoids
// jumps when crossing precision levels or moving vertically without moving in time.
function showBarPreview() {
  updateClock(barDrag.target);
  feedback(barDrag.target,barDrag.origin,true);
  const label=barDrag.divisor===1?'위로 끌어 정밀 탐색':
    '정밀 1/'+barDrag.divisor+' · '+preciseTime(barDrag.target);
  if(barDrag.divisor>1)seek.setAttribute('aria-valuetext',label);
  if(precision.textContent!==label)precision.textContent=label;
  precision.hidden=false;
  reveal();
}
function beginBar(e) {
  if(!current || !current.duration || touchLocked || dragging || !e.isPrimary || e.button!==0)return;
  e.preventDefault();
  clearTap();
  stopStepping();
  const rect=seek.getBoundingClientRect();
  const secondsPerPixel=current.duration/rect.width;
  const target=bounded((e.clientX-rect.left)*secondsPerPixel);
  seek.setPointerCapture(e.pointerId);
  barDrag={id:e.pointerId,x:e.clientX,y:e.clientY,origin:playhead,target,secondsPerPixel,divisor:1};
  dragging=true;
  refreshSceneTools();
  showBarPreview();
}
function moveBar(e) {
  if(!barDrag || barDrag.id!==e.pointerId)return;
  const rise=barDrag.y-e.clientY;
  barDrag.divisor=rise>=120?100:rise>=80?10:rise>=40?4:1;
  barDrag.target=bounded(barDrag.target+(e.clientX-barDrag.x)*barDrag.secondsPerPixel/barDrag.divisor);
  barDrag.x=e.clientX;
  showBarPreview();
}
function releaseBar() {
  if(!barDrag)return;
  const id=barDrag.id;
  barDrag=null;
  precision.hidden=true;
  if(seek.hasPointerCapture(id))seek.releasePointerCapture(id);
}
function endBar(e) {
  if(!barDrag || e.pointerId!==barDrag.id)return;
  moveBar(e);
  const {origin,target}=barDrag;
  releaseBar();
  dragging=false;
  seekTo(Math.round(target*1000)/1000);
  feedback(target,origin);
  refreshSceneTools();
}
