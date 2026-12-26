'use strict';
// Android owns playback order and saved lists. The standalone preview has a separate,
// mutable queue so reordering never changes the saved list or the library.
function playableId(id) {
  const v=byId(id);
  return v && !temporary(id) && listed(v);
}
function openPlaylists(ids) {
  const adding=ids.length>0;
  ids=ids.filter(playableId);
  if(adding && (!ids.length || privateMode))return;
  if(android)return android.playlists?.(JSON.stringify(ids));
  const lists=readLocal('saved-playlists').lists;
  const saved=Array.isArray(lists)?lists.filter(list=>typeof list?.name==='string' && Array.isArray(list.items)):[];
  const visibleItems=list=>list.items.filter(item=>item && (!byId(item.id) || playableId(item.id)));
  const create=adding?`<form class="newPlaylist">
    <input maxlength="80" placeholder="새 재생목록 이름" aria-label="새 재생목록 이름" required>
    <button class="primary">저장</button></form><p role="alert"></p>`:'';
  const rows=saved.map((list,i)=>`<button data-list="${i}">${icon(adding?'Plus':'Playlist',20)}
    <span>${escapeHtml(list.name)}</span><small>${visibleItems(list).length}개</small></button>`).join('');
  dialog(adding?'재생목록에 추가':'저장한 재생목록',create+rows+
    (!adding && !rows?'<p>동영상을 길게 누른 뒤 목록 추가를 선택하세요.</p>':''));
  const store=()=>writeLocal('saved-playlists',{lists:saved});
  const add=list=>{
    const known=new Set(list.items.map(item=>item.id));
    let duplicate=0;
    for(const id of ids) {
      if(known.has(id)){duplicate++;continue}
      const v=byId(id);
      if(!v || temporary(id) || !listed(v))continue;
      list.items.push({id,name:v.name});
      known.add(id);
    }
    store();
    hidePanel();
    toast(duplicate===ids.length?'중복 '+duplicate+'개 제외':
      `${ids.length-duplicate}개 추가${duplicate?' · 중복 '+duplicate+'개 제외':''}`);
  };
  if(adding)$('#panel form').onsubmit=e=>{
    e.preventDefault();
    const raw=e.target.querySelector('input').value,name=raw.trim();
    const alert=$('#panel [role=alert]');
    if(!name)return alert.textContent='이름을 입력해 주세요.';
    if(name.length>80)return alert.textContent='이름은 80자 이내로 입력해 주세요.';
    if(name.includes('://') || /[\x00-\x1f\x7f-\x9f\u2028\u2029]/.test(raw))
      return alert.textContent='이름에 URL이나 제어 문자를 넣을 수 없습니다.';
    const key=name.normalize('NFC').toLowerCase();
    if(saved.some(list=>list.name.normalize('NFC').toLowerCase()===key))
      return alert.textContent='이미 있는 이름입니다.';
    const list={name,items:[]};
    saved.push(list);
    add(list);
  };
  for(const button of document.querySelectorAll('#panel [data-list]'))button.onclick=()=>{
    const i=+button.dataset.list,list=saved[i];
    if(adding)return add(list);
    const ids=[];
    const items=visibleItems(list).map(item=>{
      const video=byId(item.id);
      const available=video && listed(video);
      if(!available)return '<li>연결할 수 없는 영상<small>재생 불가 · 건너뜀</small></li>';
      ids.push(item.id);
      return `<li><button data-saved-index="${ids.length-1}">${escapeHtml(video.name)}</button></li>`;
    });
    dialog(escapeHtml(list.name),`<ol class="savedTracks">${items.join('')}</ol><div class="confirm">
      <button id="deleteList">목록 삭제</button><button class="primary" id="playList" ${ids.length?'':'disabled'}>처음부터 재생</button></div>`);
    $('#playList').onclick=()=>requestBrowserQueue(ids,0,{fromSaved:true,position:0});
    for(const row of document.querySelectorAll('#panel [data-saved-index]')) {
      row.onclick=()=>requestBrowserQueue(ids,+row.dataset.savedIndex,{fromSaved:true});
    }
    $('#deleteList').onclick=()=>{
      dialog('재생목록을 삭제할까요?',`<p>원본 동영상은 유지됩니다.</p><div class="confirm">
        <button data-action="close">취소</button><button id="confirmDeleteList" class="primary">삭제</button></div>`);
      $('#confirmDeleteList').onclick=()=>{saved.splice(i,1);store();openPlaylists([])};
    };
  };
}

const playedQueue=[],failedTracks=new Set();
let repeatQueue=false,shuffleQueue=false,savedQueue=false,orderedQueue=[];
function requestBrowserQueue(ids,at,{fromSaved=false,position,resume=false}) {
  const v=byId(ids[at]);
  if(!v || !playableId(v.id))return;
  // Row zero still uses its checkpoint. Only an explicit start overrides it.
  position??=resumePosition(v);
  const play=seconds=>{
    if(!$('#shade').hidden)hidePanel();
    startQueue(ids,at,seconds,fromSaved);
  };
  if(resume || prefs.autoResume || position<1)return play(position);
  // Keep the saved order until a choice is confirmed. Closing the dialog changes nothing.
  dialog('이어서 재생할까요?',`<p>${escapeHtml(v.name)}<br>${time(position)}에서 멈췄습니다.</p>
    <div class="confirm"><button data-action="restart">처음부터</button>
    <button class="primary" data-action="continue">이어보기</button></div>`);
  $('#panel [data-action=restart]').onclick=()=>play(0);
  $('#panel [data-action=continue]').onclick=()=>play(position);
}
function resetQueue() {
  playedQueue.length=0;
  failedTracks.clear();
  repeatQueue=shuffleQueue=savedQueue=false;
  orderedQueue=[];
}
function startQueue(ids,at,position,fromSaved=false) {
  const visible=ids.filter(playableId);
  if(!visible.length)return;
  resetQueue();
  savedQueue=fromSaved;
  playlist=visible;
  muted=false;
  const next=playlist.indexOf(ids[at]);
  openTrack(Math.max(0,next),next<0?0:position);
}
function filterQueue() {
  if(!current || android)return;
  if(!playableId(current.id)) {
    if(!$('#shade').hidden)hidePanel();
    exitPlayer();
    return;
  }
  playlist=playlist.filter(playableId);
  orderedQueue=orderedQueue.filter(playableId);
  for(let i=playedQueue.length-1;i>=0;i--)if(!playableId(playedQueue[i]))playedQueue.splice(i,1);
  index=playlist.indexOf(current.id);
}
function advanceQueue(direction) {
  filterQueue();
  if(!current || privateMode)return false;
  let next=index+direction;
  if(direction<0 && playedQueue.length)next=playlist.indexOf(playedQueue.pop());
  if(next>=playlist.length && repeatQueue)next=0;
  if(!playlist[next])return false;
  if(direction>0 && !failedTracks.has(current.id))playedQueue.push(current.id);
  openTrack(next);
  if(!$('#shade').hidden && $('#panel .queueModes'))queueDialog();
  return true;
}
function skipFailedTrack() {
  if(started || (!repeatQueue && !savedQueue))return false;
  failedTracks.add(current.id);
  if(failedTracks.size<playlist.length && advanceQueue(1))return true;
  const count=failedTracks.size;
  if(!$('#shade').hidden)hidePanel();
  exitPlayer();
  toast('재생할 수 없는 동영상 '+count+'개로 재생을 중지했습니다.');
  return true;
}
function changeQueue(from,to) {
  if(from===to || from===index || !playlist[from])return;
  const [id]=playlist.splice(from,1);
  if(to==='next')to=playlist.indexOf(current.id)+1;
  if(to==='last')to=playlist.length;
  if(to==='remove') {
    for(let i=playedQueue.length-1;i>=0;i--)if(playedQueue[i]===id)playedQueue.splice(i,1);
  } else playlist.splice(to,0,id);
  index=playlist.indexOf(current.id);
  shuffleQueue=false;
  syncButtons();
  queueDialog();
}
function queueDialog() {
  filterQueue();
  if(!current || android || touchLocked || privateMode)return;
  if(document.fullscreenElement===player)player.append($('#shade'));
  const rows=playlist.map((id,i)=>`<div data-track="${i}" class="queueRow" ${i===index?'aria-current="true"':''}>
    ${i===index?icon('Play',20,true):'<button class="dragTrack" aria-label="순서 변경">'+icon('List',20)+'</button>'}
    <span>${escapeHtml(byId(id)?.name||'찾을 수 없는 영상')}
    ${i===index?'<small>현재 영상</small>':i===index+1?'<small>다음 영상</small>':''}</span>
    ${i===index?'':`<button class="trackActions" aria-label="대기열 작업">${icon('Ellipsis',20)}</button>`}
  </div>`).join('');
  dialog('재생 대기열',`<div class="queueModes">
    <button id="shuffleQueue" aria-pressed="${shuffleQueue}">랜덤 재생</button>
    <button id="repeatQueue" aria-pressed="${repeatQueue}">전체 반복</button>
    <button id="saveQueue">목록 저장</button><button data-action="info-scene">재생 정보</button></div>${rows}`);
  $('#shuffleQueue').onclick=()=>{
    if(shuffleQueue) {
      playlist=orderedQueue;
      index=playlist.indexOf(current.id);
    } else {
      orderedQueue=[...playlist];
      for(let i=playlist.length-1;i>index+1;i--) {
        const j=index+1+Math.floor(Math.random()*(i-index));
        [playlist[i],playlist[j]]=[playlist[j],playlist[i]];
      }
    }
    shuffleQueue=!shuffleQueue;
    syncButtons();
    queueDialog();
  };
  $('#repeatQueue').onclick=()=>{repeatQueue=!repeatQueue;syncButtons();queueDialog()};
  $('#saveQueue').onclick=()=>openPlaylists(playlist);
  for(const row of document.querySelectorAll('#panel .queueRow:not([aria-current])')) {
    const i=+row.dataset.track;
    row.querySelector('.trackActions').onclick=()=>{
      dialog(escapeHtml(byId(playlist[i]).name),`<button data-to="next">바로 다음에 재생</button>
        <button data-to="last">맨 뒤에 추가</button><button data-to="remove">대기열에서 빼기</button>`);
      for(const b of document.querySelectorAll('#panel [data-to]'))b.onclick=()=>changeQueue(i,b.dataset.to);
    };
    const handle=row.querySelector('.dragTrack');
    handle.onpointerdown=e=>{
      handle.setPointerCapture(e.pointerId);
      row.classList.add('moving');
    };
    const target=e=>document.elementFromPoint(e.clientX,e.clientY)?.closest('.queueRow');
    handle.onpointermove=e=>{
      if(!handle.hasPointerCapture(e.pointerId))return;
      $('#panel .dropTrack')?.classList.remove('dropTrack');
      target(e)?.classList.add('dropTrack');
    };
    handle.onpointerup=handle.onpointercancel=e=>{
      const dest=target(e);
      row.classList.remove('moving');
      $('#panel .dropTrack')?.classList.remove('dropTrack');
      if(dest && e.type==='pointerup')changeQueue(i,+dest.dataset.track);
    };
  }
}
