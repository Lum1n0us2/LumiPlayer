'use strict';

// These index values are also used by Android's VideoGeometry and saved per video.
const modeNames=['화면 맞춤','화면 채우기','원본 크기','화면 비율 강제 맞춤'];
const modeLabels=['맞춤','채움','원본','늘림'];
let displayMode=0,rotationLocked=false,canPan=false;

function displayChanged(id,mode,locked,percent,movable,adjusted) {
  if(!current || current.id!==id)return;
  displayMode=mode;
  rotationLocked=locked;
  canPan=movable;
  const aspect=$('#aspect'),rotation=$('#rotation'),reset=$('#resetZoom');
  aspect.querySelector('span').textContent=modeLabels[mode];
  aspect.title=aspect.ariaLabel='화면 비율 변경 · '+modeNames[mode];
  rotation.title=rotation.ariaLabel=locked?'화면 회전 잠금 해제':'화면 회전 잠금';
  rotation.setAttribute('aria-pressed',String(locked));
  rotation.innerHTML=icon(locked?'rotation_locked':'rotation_open');
  reset.hidden=!adjusted;
  reset.ariaLabel='확대 및 위치 초기화 · '+percent+'%';
  reset.title='확대 및 위치 초기화';
  reset.innerHTML=icon('RotateCcw',15)+percent+'%';
  if(pinch)displayFeedback(percent+'%');
}

function displayFeedback(text) {
  clearScene();
  scrubTime.querySelector('span').textContent=text;
  scrubTime.hidden=false;
  feedbackTimer=setTimeout(()=>scrubTime.hidden=true,1000);
  reveal();
}

function openDisplay(id) {
  const saved=android?0:prefs.videoModes?.[id];
  displayChanged(id,modeNames[saved]?saved:0,rotationLocked,100,false,false);
  if(!android) {
    browserFrame.reset();
    video.style.width=video.style.height='0px';
  }
}

function changeAspect() {
  const mode=(displayMode+1)%modeNames.length;
  if(android)android.control('aspect',mode);
  else {
    displayMode=mode;
    if(!privateMode) {
      prefs.videoModes??={};
      if(mode)prefs.videoModes[current.id]=mode;
      else delete prefs.videoModes[current.id];
      writeLocal('preferences',prefs);
    }
    browserFrame.reset();
    browserFrame.render();
  }
  displayFeedback(modeNames[mode]);
}

function resetFrame() {
  if(android)android.control('resetZoom',0);
  else {browserFrame.reset();browserFrame.render()}
  displayFeedback(modeNames[displayMode]);
}

async function toggleRotation() {
  const locked=!rotationLocked;
  if(android)android.control('rotation',Number(locked));
  else {
    const id=current.id;
    try {
      if(locked)await screen.orientation.lock(screen.orientation.type);
      else if(full)await screen.orientation.lock('landscape');
      else screen.orientation.unlock();
    } catch {
      if(locked)return displayFeedback('이 브라우저에서는 회전을 잠글 수 없습니다');
      screen.orientation?.unlock?.();
    }
    if(current?.id!==id){screen.orientation?.unlock?.();return}
    rotationLocked=locked;
    browserFrame.render();
  }
  displayFeedback(locked?'화면 회전 잠금':'화면 회전 잠금 해제');
}

// Android renders its own SurfaceView. Only a standalone browser transforms the video element.
function moveFrame(factor,x,y,nextX,nextY) {
  const w=player.clientWidth,h=player.clientHeight;
  if(!w || !h || !current)return;
  if(android)android.transform(current.id,factor,x/w,y/h,nextX/w,nextY/h);
  else browserFrame.move(factor,x-w/2,y-h/2,nextX-w/2,nextY-h/2);
}

const browserFrame={
  zoom:1,x:0,y:0,width:0,height:0,
  reset(){this.zoom=1;this.x=this.y=this.width=this.height=0},
  move(factor,x,y,nextX,nextY) {
    const zoom=Math.min(5,Math.max(.5,this.zoom*factor));
    this.x=nextX+(this.x-x)*zoom/this.zoom;
    this.y=nextY+(this.y-y)*zoom/this.zoom;
    this.zoom=zoom;
    this.render();
  },
  render() {
    if(!current || android || !video.videoWidth || !video.videoHeight)return;
    const w=player.clientWidth,h=player.clientHeight;
    if(!w || !h)return;
    const sx=w/video.videoWidth,sy=h/video.videoHeight;
    const scale=displayMode===1?Math.max(sx,sy):displayMode===2?1/devicePixelRatio:Math.min(sx,sy);
    const width=displayMode===3?w:video.videoWidth*scale;
    const height=displayMode===3?h:video.videoHeight*scale;
    if(this.width && this.height){
      this.x*=width/this.width;
      this.y*=height/this.height;
    }
    this.width=width;this.height=height;
    const dx=Math.max(0,(width*this.zoom-w)/2),dy=Math.max(0,(height*this.zoom-h)/2);
    this.x=Math.min(dx,Math.max(-dx,this.x));
    this.y=Math.min(dy,Math.max(-dy,this.y));
    video.style.width=width+'px';
    video.style.height=height+'px';
    video.style.transform=`translate(-50%,-50%) translate(${this.x}px,${this.y}px) scale(${this.zoom})`;
    displayChanged(current.id,displayMode,rotationLocked,Math.round(this.zoom*100),
        dx>.25 || dy>.25,!!(this.zoom!==1 || this.x || this.y));
  }
};
