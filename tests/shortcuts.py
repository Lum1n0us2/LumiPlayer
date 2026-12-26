"""Exercise player layouts, overflow, hinge insets and TalkBack at the WebView boundary."""
import os
import shutil
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import sync_playwright, expect

web = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(web)))
threading.Thread(target=server.serve_forever, daemon=True).start()

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 360, "height": 700}, has_touch=True)
    page.set_default_timeout(4000)
    errors = []
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.add_init_script("""
        window.calls=[];
        window.Lumi={
          theme(){},initialize(){libraryLoaded(['a','b','c'].map(id=>({
            id, name:id+' 여행.mp4', path:'Movies/', duration:90, thumb:'mark.svg?v=1'
          })),'full')},
          control(key,value){calls.push([key,value])}
        };
        window.openTestTrack=()=>{
          nativeTrack('b',21000,false);
          nativeOptions('b',true,true,1.75,true);
          tick(21,90,false,false,'b');
        }
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc, run = page.locator, page.evaluate

    def tap(selector):
        loc(selector).tap()

    def check_controls():
        assert run("""()=>{
          const area=controls.getBoundingClientRect();
          const buttons=[...controls.querySelectorAll('button,input')].filter(b=>b.offsetWidth);
          const rectangles=buttons.map(b=>b.getBoundingClientRect());
          return rectangles.every((r,i)=>r.width>=48 && r.height>=48 && r.left>=area.left &&
            r.top>=area.top && r.right<=area.right+.1 && r.bottom<=area.bottom+.1 &&
            buttons[i].getAttribute('aria-label') &&
            rectangles.slice(i+1).every(s=>r.right<=s.left || r.left>=s.right ||
              r.top>=s.bottom || r.bottom<=s.top));
        }"""), run("""[...controls.querySelectorAll('button,input')].filter(b=>b.offsetWidth)
            .map(b=>[b.id||b.dataset.action,b.getBoundingClientRect().toJSON()])""")

    def settings():
        tap('[data-action=settings]')
        tap('[data-action=gestures]')
        tap('#editPlayerLayout')

    settings()
    for action in ['mute', 'speed', 'captions', 'rotation']:
        tap(f'[data-choice-key="{action}"]')
    expect(loc('[data-choice-key=lock]')).to_be_disabled()
    tap('#savePlayerLayout')
    page.reload()
    run("openTestTrack()")
    assert run("[...controls.querySelectorAll('[data-pinned]')].map(b=>b.dataset.action)") == [
        'mute', 'speed', 'captions', 'rotation'
    ]
    check_controls()
    expect(loc('#speed')).to_have_attribute('aria-label', '재생 속도 1.75배')
    expect(loc('#seek')).to_have_attribute('aria-valuetext', '00:21 / 01:30')
    tap('#mute')
    expect(loc('#mute')).to_have_attribute('aria-pressed', 'true')
    tap('#playerMore')
    expect(loc('[data-player-command=mute]')).to_have_count(0)
    tap('[data-player-command=options]')
    assert run('calls.at(-1)') == ['options', 0]
    run("calls.length=0")
    # Hinge and split-screen changes never rebuild the current video or reset speed and time.
    for w, h, x, y in [(790, 360, 360, 380), (660, 560, 340, 360), (260, 360, 0, 0),
                       (204, 168, 0, 0), (1280, 720, 0, 0), (320, 580, 0, 0)]:
        page.set_viewport_size({'width':w, 'height':h})
        run("([a,b])=>windowEnvironment(2,true,a,b)", [x,y])
        page.wait_for_timeout(70)
        check_controls()
        assert run("current.id==='b' && playhead===21 && speed===1.75 && muted && calls.length===0")
        assert run("JSON.parse(localStorage.preferences).playerShortcuts.length===4")
        if x:
            assert run("([a,b])=>{const r=controls.getBoundingClientRect();return r.left>=b || r.right<=a}", [x,y])
    run("prefs.hideDelay=2;reveal()")
    page.wait_for_timeout(2200)
    expect(loc('#controls')).not_to_have_class('off')
    for theme in range(4):
        run("theme=>{prefs.theme=theme;applyTheme()}", theme)
        tap('#playerMore')
        tap('[data-player-command=lock]')
        expect(loc('#unlock')).to_be_focused()
        if theme == 0:
            page.wait_for_timeout(3100)
        expect(loc('#unlock')).to_be_visible()
        tap('#unlock')
        expect(loc('#playerMore')).to_be_focused()
    assert run("calls") == [['touchLock',1],['touchLock',0]] * 4
    run("windowEnvironment(1,false,0,0);exitPlayer(true)")
    before = run("localStorage['video-state']")
    run("resetPlayerLayout();openTestTrack()")
    assert run('!prefs.playerShortcuts && !controls.hasAttribute("data-custom")')
    assert run("localStorage['video-state']") == before
    check_controls()
    for w,h in [(480,320),(568,320),(768,1024),(1280,720)]:
        page.set_viewport_size({'width':w, 'height':h})
        page.wait_for_timeout(70)
        check_controls()
    assert not errors, errors
    browser.close()
server.shutdown()
print("Shortcut order, overflow, safe rectangles, persistent playback, TalkBack and reset passed.")
