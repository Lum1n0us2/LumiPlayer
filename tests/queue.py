"""Check saved-list isolation, queue edits, gesture settings and one-time external tracks."""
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

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def select_files():
        loc(".card .entry").first.dispatch_event("contextmenu")
        click("select-all")
        click("playlist-add")

    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    page.set_default_timeout(5000)
    page.on("pageerror",lambda e: errors.append(str(e)))
    page.route("**/demo/library.json",lambda r:r.fulfill(json=[]))
    page.goto(url)
    loc, run, wait = page.locator, page.evaluate, page.wait_for_function
    clips = [Path(tmp) / f"{i}.mp4" for i in range(1,4)]
    subprocess.run(["ffmpeg","-loglevel","error","-f","lavfi","-i","testsrc2=duration=45:size=160x90:rate=5",
                    "-c:v","libx264",str(clips[0])],check=True)
    for clip in clips[1:]:
        shutil.copy2(clips[0], clip)
    loc("#file").set_input_files(clips)
    expect(loc(".card")).to_have_count(3)
    select_files()
    loc(".newPlaylist input").fill("content://provider/document/1")
    loc(".newPlaylist button").click()
    expect(loc("#panel [role=alert]")).to_contain_text("URL")
    assert run("!localStorage.getItem('saved-playlists')")
    loc(".newPlaylist input").fill("  여행  ")
    loc(".newPlaylist button").click()
    select_files()
    loc(".newPlaylist input").fill("\u110b\u1167\u1112\u1162\u11bc")
    loc(".newPlaylist button").click()
    expect(loc("#panel [role=alert]")).to_contain_text("이미 있는 이름")
    assert run("JSON.parse(localStorage['saved-playlists']).lists[0].name==='여행'")
    loc("[data-list]").first.click()
    expect(loc("#toast")).to_contain_text("중복 3개 제외")
    click("settings")
    click("gestures")
    loc("#defaultSpeed").select_option("1.25")
    click("back")
    click("back")

    def open_saved():
        click("playlists")
        loc("[data-list]").first.click()
        expect(loc(".savedTracks li")).to_have_text(["1.mp4","2.mp4","3.mp4"])
        expect(loc("#playList")).to_have_text("처음부터 재생")

    # Selecting the first track follows resume preferences. Explicit restart
    # bypasses them even for the same track, and cancel never changes history.
    for auto in [False, True]:
        run("""automatic=>{
            prefs.autoResume=automatic;
            const first=videos.find(v=>v.name==='1.mp4');
            Object.assign(first,{position:12.5,status:WATCHING,seen:Date.now()});
            save(first);
            window.prior=localStorage['video-state'];
        }""", auto)
        open_saved()
        loc(".savedTracks button").first.click()
        if not auto:
            expect(loc("#panel")).to_contain_text("이어서 재생할까요?")
            click("close")
            assert run("!current && !playlist.length && prior===localStorage['video-state']")
            open_saved()
            loc(".savedTracks button").first.click()
            click("continue")
        wait("started && !paused")
        assert run("savedQueue && index===0 && requestedPosition===12.5 && video.currentTime>=12")
        click("exit")
        open_saved()
        loc("#playList").click()
        wait("started && !paused")
        assert run("savedQueue && index===0 && requestedPosition===0 && video.currentTime<4")
        if not auto:
            click("exit")
    assert run("current.name==='1.mp4' && video.playbackRate===1.25")
    run("""Object.defineProperty(video,'playbackRate',{configurable:true,get(){return 1.25},
        set(rate){if(rate!==1.25)throw new DOMException('','NotSupportedError')}});playerAction('speed');
        delete video.playbackRate""")
    assert run("speed===1.25 && !prefs.speeds")
    # C1. Reorder by dragging. The active media element must neither seek nor reload.
    run("window.sessionBefore=trackSerial;window.startBefore=video.currentTime;reveal()")
    click("options")
    drag = loc('[data-track="2"] .dragTrack').bounding_box()
    drop = loc('[data-track="1"]').bounding_box()
    page.mouse.move(drag["x"]+12,drag["y"]+12)
    page.mouse.down()
    page.mouse.move(drop["x"]+15,drop["y"]+15,steps=6)
    page.mouse.up()
    expect(loc('[data-track="1"]')).to_contain_text("3.mp4")
    assert run("""trackSerial===sessionBefore && video.currentTime>=startBefore && !paused &&
        JSON.parse(localStorage['saved-playlists']).lists[0].items.map(i=>i.name).join(',')==='1.mp4,2.mp4,3.mp4'""")
    click("close")
    run("seekTo(video.duration-.4)")
    wait("started && current.name==='3.mp4' && !paused")
    click("previous-video")
    wait("started && current.name==='1.mp4'")
    click("options")
    loc("#shuffleQueue").click()
    click("close")
    click("next-video")
    wait("started && current.name!=='1.mp4'")
    click("previous-video")
    wait("started && current.name==='1.mp4'")
    click("options")
    for action in ["next","last","remove"]:
        loc(".trackActions").last.click()
        loc(f'[data-to="{action}"]').click()
    assert run("playlist.length===2 && videos.length===3")
    click("close")
    click("exit")
    # A missing leading entry must not transfer its index or a resume position
    # to another file. Picking a later row must keep the saved queue order.
    run("""window.originalLists=localStorage['saved-playlists'];
        const data=JSON.parse(originalLists),items=data.lists[0].items;
        items.reverse();
        for(const {id} of items)Object.assign(byId(id),{position:21,status:WATCHING});
        items.unshift({id:'missing'});
        writeLocal('saved-playlists',data)""")
    click("playlists")
    loc("[data-list]").first.click()
    loc("#playList").click()
    wait("started && !paused")
    assert run("current.name==='3.mp4' && requestedPosition===0 && video.currentTime<4")
    click("exit")
    run("prefs.autoResume=false")
    click("playlists")
    loc("[data-list]").first.click()
    loc(".savedTracks button").nth(1).click()
    click("continue")
    wait("started && !paused")
    assert run("""current.name==='2.mp4' && requestedPosition===21 && index===1 &&
        playlist.map(id=>byId(id).name).join(',')==='3.mp4,2.mp4,1.mp4'""")
    click("exit")
    run("localStorage['saved-playlists']=originalLists")
    # C2. One failed pass is enough, even when repeating the entire queue.
    run("""videos.forEach(v=>v.src='data:video/mp4,invalid');
        startQueue(videos.map(v=>v.id),0,0,true);repeatQueue=true""")
    wait("current===null && !repeatQueue")
    expect(loc("#toast")).to_contain_text("3개")
    page.reload()
    click("playlists")
    loc("[data-list]").first.click()
    expect(loc(".savedTracks small")).to_have_count(3)
    expect(loc("#playList")).to_be_disabled()
    page.close()

    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    page.set_default_timeout(4000)
    page.on("pageerror",lambda e: errors.append(str(e)))
    page.add_init_script("""
        window.calls=[];
        window.Lumi={
          theme(){},initialize(){libraryLoaded(['a','b','c'].map(id=>({
            id,name:id+'.mp4',path:'Movies/',duration:90,thumb:'mark.svg?v=1'
          })),'full')},
          readSettings(){return localStorage.controls || '{}'},
          saveControls(data){localStorage.controls=data},
          playlists(ids){window.request=JSON.parse(ids)},
          control(key,value){
            calls.push([key,value]);
            if(key==='seek')tick(value/1000,90,false,false,current.id)
          }
        }
    """)
    page.goto(url)
    loc, run, wait = page.locator, page.evaluate, page.wait_for_function
    click("playlists")
    assert run("request.length===0")
    loc("nav button").nth(1).click()
    select_files()
    assert run("request.join(',')==='a,b,c'")
    click("settings")
    click("gestures")
    expect(loc("#autoPip")).not_to_be_checked()
    expect(loc("#seekSeconds option")).to_have_text(["5초","10초","15초","30초","60초"])
    expect(loc("#defaultSpeed option")).to_have_count(16)
    loc("#autoPip").check()
    loc("#seekSeconds").select_option("30")
    loc("#defaultSpeed").select_option("4")
    loc("#doubleAction").select_option("off")
    loc("#holdAction").select_option("seek")
    assert run("JSON.parse(localStorage.controls)") == {
        "tapAction":"seek","doubleAction":"off","holdAction":"seek","seekSeconds":30,
        "defaultSpeed":4,"autoPip":True
    }
    page.reload()
    run("nativeTrack('a',25000,false);tick(25,90,false,false,'a')")
    click("lock")
    tap = page.touchscreen.tap
    tap(330,350)
    page.wait_for_timeout(400)
    assert run("!calls.some(c=>c[0]==='seek')")
    click("unlock")
    tap(330,350)
    wait("playhead===55")
    tap(330,350)
    tap(330,350)
    page.wait_for_timeout(400)
    assert run("playhead===55")
    run("tick(88,90,false,false,'a')")
    tap(330,350)
    wait("playhead===90")
    run("tick(2,90,false,false,'a')")
    page.mouse.move(20,350)
    page.mouse.down()
    wait("playhead===0")
    page.mouse.up()
    run("exitPlayer(true)")
    # C4. A detached native track is never indexed or persisted. WebView does not run a
    # second player on visibility change, regardless of native PiP availability.
    run("""window.before=JSON.stringify(localStorage);window.calls=[];
      nativeExternal({id:'once_ext',name:'외부.mp4',duration:90});
      nativeTrack('once_ext',0,false);tick(5,90,false,false,'once_ext')""")
    expect(loc(".top b")).to_have_text("외부.mp4")
    expect(loc('[data-action="heart"]')).to_be_hidden()
    for allowed in [True, False]:
        run("""allowed=>{
            Object.defineProperty(document,'pictureInPictureEnabled',{value:allowed,configurable:true});
            Object.defineProperty(document,'hidden',{value:true,configurable:true});
            document.dispatchEvent(new Event('visibilitychange'));
            delete document.hidden;
        }""",allowed)
    run("playerAction('heart');exitPlayer(true)")
    assert run("""!externalVideo && !byId('once_ext') && videos.length===3 && before===JSON.stringify(localStorage) &&
        !calls.length && video.paused""")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Saved-list isolation, queue edits, shuffle, gestures and one-time playback passed.")
