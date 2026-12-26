// A restore touches two WebView stores and one native preferences file. Keep
// the original values until the native commit marker confirms the whole merge.
(() => {
  const journal='restore-journal', keys=['preferences','video-state'];
  function recover() {
    const raw=localStorage.getItem(journal);
    if(!raw)return;
    const {id,old}=JSON.parse(raw);
    if(window.Lumi.lastRestore()!==id){
      for(const key of keys) {
        if(old[key]===null)localStorage.removeItem(key);
        else localStorage.setItem(key,old[key]);
      }
    }
    localStorage.removeItem(journal);
  }
  window.finishRestore=()=>{try {recover();return true} catch {return false}};
  window.stageRestore=(id,patch)=>{
    try {
      recover();
      const old={}, next={};
      for(const key of keys){
        old[key]=localStorage.getItem(key);
        next[key]=JSON.parse(old[key]||'{}');
        if(!next[key]||Array.isArray(next[key])||typeof next[key]!=='object')return false;
      }
      Object.assign(next.preferences,patch.preferences);
      for(const video of Object.keys(patch['video-state'])){
        next['video-state'][video]={...next['video-state'][video],favorite:true};
      }
      localStorage.setItem(journal,JSON.stringify({id,old}));
      for(const key of keys)localStorage.setItem(key,JSON.stringify(next[key]));
      return true;
    } catch {
      window.finishRestore();
      return false;
    }
  };
  if(window.Lumi?.lastRestore && window.finishRestore()){
    const pending=window.Lumi.pendingRestore?.();
    if(pending){
      const id=window.Lumi.lastRestore();
      const temp=id+'-fallback';
      if(window.stageRestore(temp,JSON.parse(pending))){
        localStorage.removeItem(journal);
        window.Lumi.acknowledgeRestore(id);
      }
    }
  }
})();
