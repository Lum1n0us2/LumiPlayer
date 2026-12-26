"""F2–F4: private playback, retention, hidden videos, settings and restore journal."""
import os
import shutil
import subprocess
import tempfile
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
url = f"http://127.0.0.1:{server.server_port}/"
with sync_playwright() as p, tempfile.TemporaryDirectory() as tmp:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    errors = []

    def open_page():
        page = browser.new_page(viewport={"width": 320, "height": 660}, has_touch=True)
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.set_default_timeout(4500)
        return page, page.locator, page.evaluate

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    page, loc, run = open_page()
    page.add_init_script("""
      const ago=days=>Date.now()-86400000*days;
      window.sample=(id,path='Movies/')=>({id,path,name:id+'.mp4',duration:900,thumb:'mark.svg?v=21'});
      window.historyRow=(position,days)=>({position,seen:ago(days),status:2});
      if(!localStorage.device){
        localStorage.device=JSON.stringify({appLock:false,lockMinutes:0,hideRecents:false,historyDays:0});
        localStorage.preferences=JSON.stringify({list:true,appLock:true});
        localStorage['video-state']=JSON.stringify({fresh:{favorite:true},hidden:{favorite:true},
          older:{favorite:true,bannerDismissedAt:ago(31)},masked:{favorite:true}});
        localStorage['search-history']=JSON.stringify([{query:'old',time:ago(31)},{query:'keep',seen:ago(29)},'undated']);
        localStorage['folder-options']=JSON.stringify({excluded:['Hidden/']});
      }
      window.previewCalls=0;
      window.Lumi={
        theme(){},updateSettings(){},control(){},preview(){previewCalls++},
        readSettings(){return localStorage.device},
        initialize(){libraryLoaded([sample('fresh'),sample('older'),sample('hidden','Hidden/Sub/'),
            sample('masked','.secret/')],'full')},
        readHistory(){return JSON.stringify({fresh:historyRow(180,29),older:historyRow(200,31),
            hidden:historyRow(75,1),masked:historyRow(90,1)})},
        playPrivate(id){nativeTrack(id,0,false,true);nativeOptions(id,true,true,1,false)},
        play(id,ms,ids){window.order=JSON.parse(ids)},
        playlists(ids){window.added=JSON.parse(ids)},
        privacy(key,value){
          if(window.cancelAuth)return privacyChanged(JSON.parse(this.readSettings()));
          const device=JSON.parse(this.readSettings());
          device[key]=typeof device[key]==='boolean'?!!value:value;
          localStorage.device=JSON.stringify(device);
          privacyChanged(device);
        },
        lastRestore(){return localStorage.restored || ''},
        backup(exporting,input){window.backupCall=[exporting,JSON.parse(input)]}
      };
    """)
    page.goto(url)
    expect(loc("#hero h1")).to_have_text("fresh")
    loc("nav button").nth(2).click()
    expect(loc(".card")).to_have_count(2)
    click("search")
    loc("#search").fill("hidden")
    expect(loc(".card")).to_have_count(0)
    loc("#search").fill("fresh")
    expect(loc(".card")).to_have_count(1)

    # F2. Starting from search, seek past the existing 3 minute resume point.
    original = run("[localStorage['video-state'],localStorage['search-history']]")
    click("more")
    click("private-play")
    expect(loc(".top b")).to_contain_text("기록 없이 재생")
    expect(loc("#pip")).to_be_hidden()
    run("""tick(480,900,false,false,'fresh');feedback(480,0);checkpoint();
           nativeHistory('fresh',480,Date.now(),2);libraryDelta([sample('fresh')],[],'full')""")
    assert run("""privateMode && current!==byId('fresh') && byId('fresh').position===180 &&
       serviceHistory.get('fresh').position===180 && previewCalls===0 && playlist.length===1""")
    run("exitPlayer(true)")
    expect(loc("#searchBox")).to_be_hidden()
    assert run("!privateMode && !current && !playhead && !previousQuery && !document.querySelector('#search').value")
    assert run("[localStorage['video-state'],localStorage['search-history']]") == original
    page.reload()
    assert run("byId('fresh').position===180 && byId('fresh').favorite")
    run("""playVideo(byId('fresh'));openPlaylists(['hidden','masked','fresh'])""")
    assert run("order.sort().join(',')==='fresh,older' && added.join(',')==='fresh'")

    click("settings")
    click("privacy")
    expect(loc("#settingsPrivacy")).to_contain_text("다른 파일 관리자")
    expect(loc("#appLock")).not_to_be_checked()
    expect(loc("#lockMinutes")).to_be_disabled()
    run("window.cancelAuth=true")
    loc("label:has(#appLock)").click()
    expect(loc("#appLock")).not_to_be_checked()
    run("window.cancelAuth=false")
    loc("#appLock").check()
    expect(loc("#autoPip")).to_be_disabled()
    loc("#lockMinutes").select_option("5")
    loc("#hideRecents").check()
    assert run("document.documentElement.scrollWidth<=innerWidth")
    assert loc("#settingsPrivacy :is(label,button,select)").evaluate_all(
        "rows=>rows.every(r=>r.offsetHeight>=48 && r.offsetWidth>=48)")

    # F3. Preserve a newer record, undated legacy searches, favorites and bookmarks.
    run("""state.extra={...historyRow(17,31),favorite:true,bookmarks:[42]};
           state.later=historyRow(11,29);state.lost=historyRow(5,31)""")
    loc("#historyDays").select_option("30")
    assert run("""!serviceHistory.has('older') && !byId('older').position && byId('older').favorite &&
        !state.older.bannerDismissedAt && byId('fresh').position===180 && !state.extra.seen &&
        state.extra.favorite && state.extra.bookmarks[0]===42 && !state.lost && state.later.position===11""")
    assert run("JSON.parse(localStorage['search-history']).map(v=>v.query||v)") == ["keep", "undated"]
    click("backup-export")
    assert run("""backupCall[0] && backupCall[1].preferences.list && !('appLock' in backupCall[1].preferences) &&
        backupCall[1]['video-state'].older.favorite && !backupCall[1]['search-history']""")
    click("backup-import")
    assert run("!backupCall[0]")
    run("updateSettings('reset')")
    assert run("""privacySettings.appLock && privacySettings.lockMinutes===5 &&
               privacySettings.hideRecents && privacySettings.historyDays===30""")
    page.reload()
    assert run("!byId('older').position && byId('fresh').position===180 && privacySettings.appLock")

    # F4. Roll back interruption and quota failure, then apply the same favorite twice.
    run("""window.patch={preferences:{theme:3},'video-state':{newFav:{favorite:true}}};
        window.beforeRestore=[localStorage.preferences,localStorage['video-state']]""")
    assert run("""stageRestore('interrupted',patch) && finishRestore() &&
        beforeRestore[0]===localStorage.preferences && beforeRestore[1]===localStorage['video-state']""")
    assert run("""()=>{
      const original=Storage.prototype.setItem;
      let fail=true;
      Storage.prototype.setItem=function(key,value){
        if(key==='video-state' && fail){fail=false;throw new DOMException('full','QuotaExceededError')}
        return original.call(this,key,value);
      };
      try {return !stageRestore('full',patch) && !fail && !localStorage['restore-journal'] &&
         beforeRestore[0]===localStorage.preferences && beforeRestore[1]===localStorage['video-state']}
      finally{Storage.prototype.setItem=original}
    }""")
    for token in ["first", "second"]:
        assert run("id=>stageRestore(id,patch)", token)
        run("id=>localStorage.restored=id", token)
        assert run("finishRestore() && !localStorage['restore-journal']")
    assert run("""JSON.parse(localStorage.preferences).theme===3 &&
        JSON.parse(localStorage['video-state']).newFav.favorite &&
        JSON.parse(localStorage['video-state']).extra.bookmarks[0]===42""")
    assert run("stageRestore('crash', {preferences:{theme:1},'video-state':{}})")
    page.reload()
    assert run("prefs.theme===3 && !localStorage['restore-journal']")
    page.close()

    # Real media in the standalone player exercises pause, seek, rate and aspect.
    page, loc, run = open_page()
    page.route("**/demo/library.json", lambda r: r.fulfill(json=[]))
    page.goto(url)
    clips = [Path(tmp) / f"{name}.mp4" for name in ["first", "hidden"]]
    subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                    "color=size=96x64:duration=540:rate=1", "-c:v", "libx264", str(clips[0])], check=True)
    shutil.copy2(clips[0], clips[1])
    loc("#file").set_input_files(clips)
    expect(loc(".card")).to_have_count(2)
    run("""window.item=videos.find(v=>v.name==='first.mp4');
      const hidden=videos.find(v=>v!==item);
      hidden.path='Hidden/';
      excluded.add('Hidden/');
      Object.assign(item,{seen:Date.now(),status:2,position:180});save(item);
      localStorage['saved-playlists']=JSON.stringify({lists:[{name:'목록',items:videos.map(({id,name})=>({id,name}))}]});
      render()""")
    click("playlists")
    loc("[data-list]").first.click()
    expect(loc(".savedTracks li")).to_have_text(["first.mp4"])
    click("close")
    click("more")
    click("private-play")
    page.wait_for_function("started && !paused")
    run("seekTo(480);playerAction('speed');changeAspect();video.pause();checkpoint();exitPlayer()")
    assert run("""!privateMode && item.position===180 && state[item.id].position===180 &&
               !prefs.speeds && !prefs.videoModes && !localStorage['search-history']""")
    assert not errors, errors
    browser.close()
server.shutdown()
print("F2–F4 private playback, hidden queues, retention, settings and restore journal passed.")
