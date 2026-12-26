"""Exercise touch controls and playlist order at the Android WebView boundary."""
import os
import shutil
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    page.set_default_timeout(4000)
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("""
        window.calls=[];
        const rows = [
          ['3','Trip 3.mp4','Movies/',true],
          ['1','Trip 1.mp4','Movies/',true],
          ['hidden','.Trip 1.mp4','Movies/',true],
          ['4','Trip 4.mp4','Other/',false],
          ['2','Trip 2.mp4','Movies/',false]
        ].map(([id,name,path,favorite])=>({id,name,path,favorite,thumb:'mark.svg?v=1',duration:90,position:20}));
        window.Lumi={
          initialize(){libraryLoaded(rows,'full')}, theme(){},
          inset(id,fraction){window.captionMargin=fraction},
          play(id,ms,order,resume){
            window.order=JSON.parse(order);
            window.resumeBanner=resume;
            this.track(id,ms);
          },
          track(id,ms){
            calls.push(['play',id,ms]);
            nativeTrack(id,ms,false);
            const i=order.indexOf(id);
            nativeOptions(id,i>0,i<order.length-1,1,false);
            tick(ms/1000,90,false,false,id);
          },
          level(id,volume,distance,first){
            calls.push(['level',id,volume,distance,first]);
            levelChanged(id,volume,Math.round(Math.min(100,Math.max(0,50+distance*100/.6))));
          },
          transform(id,factor,x,y,nextX,nextY){
            calls.push(['transform',id,factor,x,y,nextX,nextY]);
            displayChanged(id,displayMode,rotationLocked,200,true,true);
          },
          control(key,val){
            calls.push([key,val]);
            if(key==='move')this.track(order[order.indexOf(current.id)+val],0);
            if(key==='aspect')displayChanged(current.id,val,rotationLocked,100,val===1,false);
            if(key==='resetZoom')displayChanged(current.id,displayMode,rotationLocked,100,false,false);
            if(key==='rotation')displayChanged(current.id,displayMode,!!val,100,false,false);
            if(key==='pause'||key==='resume'||key==='seek')
              tick(key==='seek'?val/1000:current.position,90,key==='seek'?paused:key==='pause');
          }
        };
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator
    tap = page.touchscreen.tap

    def press(action):
        loc(f'[data-action="{action}"]:visible').first.tap()

    def command():
        return page.evaluate("calls.at(-1)")

    loc('[data-folder="Movies/"]').tap()
    expect(loc(".card")).to_have_count(3)
    loc('.card[data-id="2"] .entry').tap()
    assert page.evaluate("order") == ["1","2","3"]
    assert not page.evaluate("resumeBanner")
    expect(loc(".top b")).to_have_text("Trip 2.mp4")
    expect(loc("#controls [data-action=rewind],#controls [data-action=forward]")).to_have_count(0)
    page.evaluate("batteryChanged('2',81);batteryChanged('1',3);displayChanged('2',1,false,250,true,true)")
    expect(loc("#battery")).to_have_text("81%")
    assert page.evaluate("$('#localTime').textContent===pad(new Date().getHours())+':'+pad(new Date().getMinutes())")
    for w, h in [(320, 580), (360, 740), (412, 840), (480, 320), (568, 320), (599, 320), (600, 300),
                 (657, 416), (790, 360), (768, 1024), (1280, 720)]:
        page.set_viewport_size({"width": w, "height": h})
        assert page.evaluate("""()=>{
            const box=s=>document.querySelector(s).getBoundingClientRect();
            const prev=box('[data-action=previous-video]'), play=box('#toggle');
            const next=box('[data-action=next-video]'), pip=box('#pip');
            const landscape=innerWidth>innerHeight && innerWidth>=480;
            const aligned=landscape?
              box('#touchLock').right<=box('.audio').left && box('.audio').right<=prev.left
               && next.right<=box('.strip').left && box('.strip').right<=pip.left
               && box('#clock').right<=box('#seek').left && box('.bottom').height<=104:
              box('#clock').right<=box('.audio').left && box('.audio').right<=box('.strip').left
               && box('.strip').bottom<=box('#seek').top;
            return aligned && box('#playOptions').width>0 && box('.top b').width>0
              && box('.top b').right<=box('.status').left && box('#battery').right<=innerWidth
              && ['.top','.bottom'].every(s=>getComputedStyle(document.querySelector(s),'::before').backgroundImage.includes('linear-gradient'))
              && Math.abs(play.x+play.width/2-innerWidth/2)<1 && play.top>=box('#seek').bottom
              && box('#touchLock').right<=prev.left && prev.right<=play.left && play.right<=next.left && next.right<=pip.left
              && pip.right<=innerWidth && pip.bottom<=innerHeight && box('.top').bottom<innerHeight/2
              && !Array.from(document.querySelectorAll('#controls button')).some(b=>{
                const r=b.getBoundingClientRect();
                return r.left<0 || r.right>innerWidth || r.bottom>innerHeight || r.top<0;
              });
        }"""), (w, h)
    page.set_viewport_size({"width": 360, "height": 740})
    page.evaluate("displayChanged('2',0,false,100,false,false);batteryChanged('2',-1);reveal()")
    expect(loc("#battery")).to_be_hidden()

    # A double tap on a side must pause without also jumping by ten seconds.
    tap(315, 340)
    tap(314, 343)
    page.wait_for_timeout(360)
    assert page.evaluate("calls") == [["play", "2", 20000], ["pause", 0]]
    page.evaluate("reveal()")
    press("captions")
    assert command() == ["captions", 0]
    press("options")
    assert command() == ["options", 0]
    page.evaluate("nativeOptions('2',true,true,1.5,true)")
    expect(loc('#speed')).to_have_text('1.5×')
    expect(loc('#playOptions')).to_have_class('active')
    page.wait_for_function("captionMargin>0 && captionMargin<0.5")
    tap(319, 350)
    page.wait_for_function("current.position===30")
    tap(30, 350)
    page.wait_for_function("current.position===20")
    tap(180, 350)
    expect(loc("#controls")).to_have_class("off")
    tap(35, 350)
    tap(36, 353)
    expect(loc("#toggle")).to_have_attribute("aria-label", "일시 정지")
    assert command() == ["resume", 0]

    cdp = page.context.new_cdp_session(page)

    def touch(event, x=0, y=350):
        points = [{"x": x, "y": y}] if event in ("touchStart", "touchMove") else []
        cdp.send("Input.dispatchTouchEvent", {"type": event, "touchPoints": points})

    touch("touchStart", 90)
    touch("touchMove", 150)
    touch("touchMove", 270)
    expect(loc("#scrubTime")).to_contain_text("01:05")
    touch("touchEnd")
    assert command() == ["seek", 65000], command()
    touch("touchStart", 310)
    touch("touchMove", 16)
    touch("touchCancel")
    assert page.evaluate("current.position") == 65
    touch("touchStart", 310)
    touch("touchMove", 16)
    touch("touchEnd")
    assert command() == ["seek", 0]
    tap(30, 350)
    page.wait_for_timeout(370)
    assert command() == ["seek", 0]
    touch("touchStart", 180)
    touch("touchMove", 181, 120)
    expect(loc("#levelMeter")).to_contain_text("음량")
    assert loc("#levelMeter").bounding_box()["x"] > 180
    assert command()[:3] == ["level", "2", True] and command()[3] > 0 and command()[4]
    touch("touchEnd")
    page.wait_for_timeout(350)
    assert page.evaluate("current.position") == 0
    touch("touchStart", 80)
    touch("touchMove", 70, 420)
    assert command()[:3] == ["level", "2", False] and command()[3] < 0 and command()[4]
    touch("touchMove", 260, 470)
    assert command()[:3] == ["level", "2", False] and not command()[4]
    expect(loc("#levelMeter")).to_contain_text("밝기")
    assert loc("#levelMeter").bounding_box()["x"] < 90
    touch("touchCancel")
    expect(loc("#levelMeter")).to_be_hidden()

    # Releasing a hold on the left must not produce a tap, a seek or a permanent speed change.
    for end in ["touchEnd", "touchCancel"]:
        touch("touchStart", 60)
        expect(loc("#fast")).to_be_visible()
        assert command() == ["boost", 1]
        touch(end)
        page.wait_for_timeout(350)
        expect(loc("#fast")).to_be_hidden()
        assert command() == ["boost", 0]
    page.evaluate("reveal()")
    press("lock")
    expect(loc("#controls")).to_be_hidden()
    page.wait_for_function("captionMargin===0")
    page.evaluate("playerAction('captions')")
    page.evaluate("playerAction('options')")
    assert command() == ["touchLock", 1]
    count = page.evaluate("calls.length")
    tap(35, 345)
    tap(35, 345)
    touch("touchStart", 250)
    touch("touchMove", 245, 125)
    touch("touchEnd")
    touch("touchStart", 40)
    touch("touchMove", 270)
    touch("touchEnd")
    touch("touchStart", 120)
    page.wait_for_timeout(650)
    touch("touchEnd")
    assert page.evaluate("calls.length") == count
    expect(loc("#unlock")).to_be_hidden(timeout=4000)
    tap(220, 330)
    press("unlock")
    expect(loc("#controls")).to_be_visible()
    assert command() == ["touchLock", 0]

    # Only video-relative coordinates should cross the WebView bridge.
    cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [
        {"x": 120, "y": 370, "id": 1}, {"x": 240, "y": 370, "id": 2}]})
    cdp.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [
        {"x": 60, "y": 370, "id": 1}, {"x": 300, "y": 370, "id": 2}]})
    touch("touchEnd")
    expect(loc("#resetZoom")).to_contain_text("200%")
    touch("touchStart", 35)
    touch("touchMove", 35, 195)
    touch("touchEnd")
    assert command()[:3] == ["level", "2", False]
    touch("touchStart", 180)
    touch("touchMove", 180, 195)
    touch("touchEnd")
    assert command()[0] == "transform"
    touch("touchStart", 90)
    touch("touchMove", 270)
    touch("touchEnd")
    page.wait_for_timeout(350)
    last = command()
    assert last[:3] == ["transform", "2", 1] and last[3] == .25 and last[5] == .75, last
    assert page.evaluate("current.position") == 0
    press("resetZoom")
    expect(loc("#resetZoom")).to_be_hidden()
    for mode in [1, 2, 3, 0]:
        press("aspect")
        assert command() == ["aspect", mode]
    press("rotation")
    assert command() == ["rotation", 1]
    expect(loc("#rotation")).to_have_attribute("aria-label", "화면 회전 잠금 해제")
    press("rotation")
    assert command() == ["rotation", 0]
    expect(loc("#rotation")).to_have_attribute("aria-pressed", "false")

    # Full screen survives a track change. The first Back leaves full screen.
    press("fullscreen")
    assert command() == ["fullscreen", 1]
    expect(loc("#expand")).to_have_attribute("aria-label", "전체 화면 종료")
    press("lock")
    page.keyboard.press("Escape")
    assert command() == ["touchLock", 0] and page.evaluate("full && !touchLocked")
    page.set_viewport_size({"width": 740, "height": 360})
    press("next-video")
    assert page.evaluate("full && current.id==='3'")
    page.keyboard.press("Escape")
    assert command() == ["fullscreen", 0]
    expect(loc("#player")).to_be_visible()
    expect(loc("#expand")).to_have_attribute("aria-label", "전체 화면")
    press("previous-video")
    press("fullscreen")
    press("exit")
    assert command() == ["fullscreen", 0]
    page.set_viewport_size({"width": 360, "height": 740})
    press("pip")
    assert command() == ["pip", 0], (page.evaluate('calls'), errors)
    press("next-video")
    expect(loc(".top b")).to_have_text("Trip 3.mp4")
    expect(loc('[data-action="next-video"]')).to_be_disabled()
    page.evaluate("tick(45,90,true,false,'2')")
    assert page.evaluate("current.position") == 0
    press("previous-video")
    assert command() == ["play", "2", 0]
    press("previous-video")
    expect(loc('[data-action="previous-video"]')).to_be_disabled()
    press("exit")
    expect(loc(".card")).to_have_count(3)
    loc("nav button").nth(2).tap()
    loc(".card .entry").first.tap()
    press("next-video")
    expect(loc(".top b")).to_have_text("Trip 3.mp4")
    expect(loc('[data-action="next-video"]')).to_be_disabled()
    press("exit")
    loc("nav button").nth(1).tap()
    press("search")
    loc("#search").fill("Trip 4")
    loc(".card .entry").tap()
    expect(loc('[data-action="previous-video"]')).to_be_disabled()
    expect(loc('[data-action="next-video"]')).to_be_disabled()
    tap(315, 350)
    press("exit")
    page.wait_for_timeout(360)
    assert command() == ["stop", 0]
    page.evaluate("navigate(1)")
    loc("#hero [data-action=play]").tap()
    assert page.evaluate("resumeBanner")
    page.evaluate("window.scenes=[];Lumi.preview=(...args)=>scenes.push(args);prefs.hideDelay=2;reveal()")
    expect(loc("#controls")).to_have_class("off", timeout=3000)
    page.evaluate("reveal()")
    touch("touchStart", 80)
    touch("touchMove", 200)
    assert page.evaluate("scenes.at(-1)[0]===current.id && scenes.at(-1)[1]>0 && scenes.at(-1)[3]===true")
    page.wait_for_timeout(2200)
    assert page.evaluate("dragging && !controls.classList.contains('off')")
    touch("touchCancel")
    assert page.evaluate("scenes.at(-1)[1]===-1 && !dragging")
    page.evaluate("prefs.hideDelay=0;reveal()")
    page.wait_for_timeout(3200)
    assert page.evaluate("!paused && !controls.classList.contains('off')")
    # A late frame-rate update must not split the player and the catalog into two objects.
    page.evaluate("""
      window.openId=current.id; window.wasFavorite=!!current.favorite;
      libraryDelta([{...current,fps:30}],[], 'full');
      tick(48,90,false,false,openId);
      playerAction('heart');
      exitPlayer();
    """)
    assert page.evaluate("byId(openId).fps===30 && byId(openId).position===48 && byId(openId).favorite!==wasFavorite")
    page.evaluate("localStorage.setItem('preferences','{')")
    page.reload()
    expect(loc(".folder")).to_have_count(2)
    assert page.evaluate("videos.some(v=>v.position===48)")
    page.evaluate("""localStorage.setItem('preferences',JSON.stringify({sort:88,theme:42,folderSort:{'Movies/':{sort:-3}}}));
                     localStorage.setItem('video-state','null')""")
    page.reload()
    loc('[data-folder="Movies/"]').tap()
    expect(loc(".card")).to_have_count(3)
    page.evaluate("""Storage.prototype.setItem=()=>{throw new DOMException('full','QuotaExceededError')};
                     playVideo(byId('2'));tick(12,90,false,false,'2');exitPlayer()""")
    expect(loc("#player")).to_be_hidden()
    assert page.evaluate("byId('2').position===12 && sort===0")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Touch controls, scrubbing, layout, PiP dispatch and playlist checks passed.")
