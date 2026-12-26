'use strict';

const pane=$('#folderPane'), rootElement=document.documentElement;
let paneGroups=[], paneLimit=0, panePath, paneKey, lastAnchor;
let creaseStart=0, creaseEnd=0;
const bookMode=()=>creaseStart>=280 && innerWidth-creaseEnd>=280;
const wideLibrary=()=>bookMode() || (innerWidth>=760 && innerHeight>=480);

// WindowManager supplies a crease in WebView coordinates. Other screens and
// controls fit on the larger page. A horizontal hinge is handled by the host.
function windowEnvironment(scale,exploring,left,right) {
  rootElement.style.setProperty('--text-scale',scale);
  rootElement.classList.toggle('large-type',scale>1.25);
  rootElement.classList.toggle('touch-exploration',exploring);
  creaseStart=left;
  creaseEnd=right;
  resizeLibrary();
  window.dispatchEvent(new Event('windowenvironment'));
}
function updateSafeArea() {
  const book=bookMode(), start=book?creaseStart:0, end=book?creaseEnd:0;
  const onRight=book && innerWidth-end>=start;
  const size=(name,n)=>rootElement.style.setProperty(name,n+'px');
  rootElement.classList.toggle('book',book);
  size('--fold-left',onRight?end+8:0);
  size('--fold-right',book && !onRight?innerWidth-start+8:0);
  size('--crease-start',start);
  size('--crease-end',end);
}

function drawBranches() {
  const part=paneGroups.slice(paneLimit,paneLimit+pageSize);
  paneLimit+=part.length;
  pane.querySelector('[data-action=more-folders]')?.remove();
  const html=part.map(g=>`<button class="entry branch" data-action="folder" data-folder="${escapeHtml(g.path)}">
    ${icon(pinned.has(g.path)?'Pin':'Folder',20)}
    <span>${escapeHtml(prefs.flat?g.path.slice(0,-1):g.name)}</span>
    <small aria-label="동영상 ${g.count}개">${g.count}</small></button>`).join('');
  pane.querySelector('.branches').insertAdjacentHTML('beforeend',html+(paneLimit<paneGroups.length?
    '<button data-action="more-folders">폴더 더 보기</button>':''));
}
function siblingFolders() {
  if(!folder)return [];
  const parent=parentPath(folder)||'', paths=new Set();
  for(const v of videos) {
    if(!listed(v) || !v.path)continue;
    if(!prefs.flat && (!v.path.startsWith(parent) || v.path===parent))continue;
    const path=prefs.flat?v.path:parent+v.path.slice(parent.length).split('/')[0]+'/';
    if(path!==folder)paths.add(path);
  }
  return [...paths].sort((a,b)=>Number(pinned.has(b))-Number(pinned.has(a)) || collate.compare(a,b));
}
function arrangeLibrary(items,query) {
  const result=browse(items);
  const split=wideLibrary() && tab===0 && $('#searchBox').hidden && !query && items.length>0;
  pane.hidden=!split;
  $('#libraryMain').classList.toggle('split',split);
  paneGroups=split?result.groups:[];
  if(!split) {
    pane.replaceChildren();
    paneKey=null;
    return result;
  }
  const siblings=siblingFolders();
  const key=JSON.stringify([folder,prefs.flat,siblings,paneGroups.map(g=>[g.path,g.count,pinned.has(g.path)])]);
  if(key!==paneKey) {
    const same=panePath===folder, y=same?pane.scrollTop:0, n=same?paneLimit:0;
    panePath=folder;
    paneKey=key;
    paneLimit=0;
    pane.innerHTML=`<h2>폴더</h2>
      ${folder?`<button data-action="back">${icon('ArrowLeft',19)}상위 폴더</button>`:''}
      <button data-action="home" ${folder?'':'aria-current="page"'}>${icon('SquarePlay',20)}모든 동영상</button>
      ${folder?`<div class="currentFolder" aria-current="page">${icon('Folder',20)}<span>${escapeHtml(folder.slice(0,-1))}</span></div>`:''}`;
    pane.insertAdjacentHTML('beforeend','<div class="branches"></div>');
    if(siblings.length) {
      const section=document.createElement('div');
      section.className='siblings';
      section.setAttribute('role','group');
      section.setAttribute('aria-label','같은 단계의 폴더');
      pane.append(section);
      let from=0;
      function showNext() {
        const paths=siblings.slice(from,from+pageSize);
        from+=paths.length;
        section.insertAdjacentHTML('beforeend',paths.map(path=>
          `<button data-action="sibling" data-path="${escapeHtml(path)}">${icon('Folder',20)}
            <span>${escapeHtml(prefs.flat?path.slice(0,-1):pathName(path))}</span></button>`).join(''));
        if(from<siblings.length) {
          const more=document.createElement('button');
          more.textContent='폴더 더 보기';
          more.onclick=()=>{more.remove();showNext()};
          section.append(more);
        }
      }
      showNext();
    }
    do {drawBranches()} while(paneLimit<n && paneLimit<paneGroups.length);
    pane.scrollTop=y;
  }
  // Do not reorder the underlying collection used by selection or alter the active queue.
  return {groups:[],files:items.slice()};
}

// Remember the first visible media identifier, not a pixel offset in the old grid.
function readAnchor() {
  if(!scrollY)return {first:-1};
  const cards=$('#items').children;
  let lo=0,hi=cards.length;
  while(lo<hi) {
    const mid=(lo+hi)>>1;
    if(cards[mid].getBoundingClientRect().bottom>0)hi=mid;
    else lo=mid+1;
  }
  const node=cards[lo], key=node?.dataset.id || node?.dataset.folder;
  return key?{first:0,keys:[key],offset:node.getBoundingClientRect().top}:null;
}
function rememberPlaybackView() {
  if(!$('#library').hidden)pendingView=readAnchor();
}
function noteAnchor() {
  if(!current && !$('#library').hidden)lastAnchor=readAnchor();
}
let layoutWidth=innerWidth, layoutHeight=innerHeight;
function resizeLibrary() {
  updateSafeArea();
  layoutWidth=innerWidth;
  layoutHeight=innerHeight;
  if(current || $('#library').hidden)return;
  if(!pendingView)pendingView=lastAnchor;
  render();
}
window.addEventListener('scroll',()=>{
  // Resizing can clamp scrollY before the resize event has fired.
  if(layoutWidth===innerWidth && layoutHeight===innerHeight)noteAnchor();
},{passive:true});
window.addEventListener('resize',resizeLibrary);

function askLayoutReset() {
  dialog('배치를 초기화할까요?',`<p>격자와 목록, 파일명 표시, 재생 버튼을 기본 배치로 되돌립니다. 북마크와 시청 기록은 유지됩니다.</p>
    <div class="confirm"><button data-action="close">취소</button>
    <button class="primary" data-action="restore-layout">초기화</button></div>`);
}
function restoreLayout() {
  const rates=needsRates();
  delete prefs.display;
  delete prefs.list;
  list=false;
  display={...defaults};
  resetPlayerLayout();
  writeLocal('preferences',prefs);
  updateRates(rates);
  render();
  refreshSettings();
  toast('기본 배치로 되돌렸습니다');
}
