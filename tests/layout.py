"""E3 and E4. Check window transitions, active playback and accessible themes in the shared UI."""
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
    browser = p.chromium.launch(executable_path=os.getenv('CHROMIUM') or shutil.which('chromium'))
    page = browser.new_page(viewport=dict(width=360, height=760), has_touch=True)
    page.set_default_timeout(5000)
    errors = []
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.add_init_script("""
      window.calls=[];
      window.Lumi={
        theme(dark,oled){window.systemBars=[dark,oled]},
        initialize(){libraryLoaded(Array.from({length:160},(_,i)=>({
          id:'v'+i,name:'여행 '+i+'.mp4',thumb:'mark.svg?v=1',duration:1200,modified:500-i,
          path:i<155?'여행/해변/':'카메라/',seen:i===5?18:0,position:i===5?20:0,
          favorite:i===5, size:456
        })),'full')},
        play(id,ms,queue){calls.push('play');nativeTrack(id,ms,false);nativeOptions(id,true,true,1.75,false);tick(45,1200,false,false,id)},
        control(key,value){calls.push(key)}
      };
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc, run = page.locator, page.evaluate

    def tap(selector):
        loc(selector).first.tap()

    def resize(w, h, left=0, right=0):
        page.set_viewport_size(dict(width=w, height=h))
        run('([a,b])=>windowEnvironment(1,true,a,b)', [left, right])
        page.wait_for_function('([w,h])=>layoutWidth===w && layoutHeight===h', arg=[w,h])

    tap('[data-folder="여행/"]')
    tap('[data-folder="여행/해변/"]')
    tap('[data-action=list]')
    run("mediaRows.item(85).scrollIntoView();scrollBy(0,7)")
    before = loc('[data-id=v85]').bounding_box()['y']
    tap('[data-id=v86] .entry')
    for width, height, left, right in [(834,820,404,430),(1280,720,0,0),(480,650,0,0),
                                      (720,360,0,0),(660,690,312,340)]:
        resize(width, height, left, right)
        assert run("current.id==='v86' && speed===1.75 && playhead===45 && folder==='여행/해변/'")
        assert run('calls') == ['play']
    tap('[data-action=exit]')
    expect(loc('#folderPane')).to_be_visible()
    assert abs(loc('[data-id=v85]').bounding_box()['y']-before)<=1
    assert run("$('#folderPane').getBoundingClientRect().right<312 && $('main').getBoundingClientRect().left>340")
    assert run("""[...document.querySelectorAll('#library button')].every(b=>{
        const r=b.getBoundingClientRect();return !r.width || (r.width>=48 && r.height>=48 && (r.right<=312 || r.left>=340))
    })""")
    resize(360, 760)
    expect(loc('#folderPane')).to_be_hidden()
    assert abs(loc('[data-id=v85]').bounding_box()['y']-before)<=1
    assert run("folder==='여행/해변/'")
    resize(1140, 760)
    tap('#folderPane [data-action=back]')
    tap('#folderPane [data-action=sibling]')
    expect(loc('#items .card')).to_have_count(5)
    assert run("folder==='카메라/'")
    tap('#folderPane [data-action=home]')
    expect(loc('#folderPane .branch')).to_have_count(2)
    assert run('visibleFiles.length===160') and 0 < loc('#items .card').count() < 72
    loc('#folderPane .branch').first.dispatch_event('contextmenu')
    tap('[data-action=select-all]')
    assert run('selection().foldersOnly && selection().files.length===160')
    tap('[data-action=select-all]')
    expect(loc('#selectionBar')).to_be_hidden()
    resize(390, 740)
    for i in [1,2,0,3]:
        tap('button[data-action=settings]')
        tap('button[data-action=general]')
        tap('button[data-action=choose-theme]')
        tap(f'button[data-action=theme][data-i="{i}"]')
        if i==3:
            expect(loc('body')).to_have_css('background-color','rgb(0, 0, 0)')
            assert run("systemBars") == [True,True]
        tap('#settingsPage [data-action=back]')
        tap('#settingsPage [data-action=back]')
        tap('nav [data-i="1"]')
        tap('.card[data-id=v1] .entry')
        expect(loc('#toggle')).to_have_accessible_name('일시 정지')
        tap('#touchLock')
        expect(loc('#unlock')).to_have_accessible_name('터치 잠금 해제')
        expect(loc('#unlock')).to_be_focused()
        tap('#unlock')
        expect(loc('#touchLock')).to_have_attribute("aria-pressed","false")
        tap('[data-action=exit]')
    run("""prefs.playerShortcuts=['mute'];display.columns=5;prefs.display=display;
          prefs.speeds={v5:1.75};prefs.showBanner=false;writeLocal('preferences',prefs);
          window.historyBefore=historyEntry(byId('v5'));""")
    tap('button[data-action=settings]')
    tap('button[data-action=general]')
    tap('[data-action=reset-layout]')
    tap('[data-action=restore-layout]')
    assert run("""!prefs.list && !prefs.playerShortcuts && display.columns===0 && !list &&
      JSON.stringify(historyBefore)===JSON.stringify(historyEntry(byId('v5'))) && byId('v5').favorite &&
      !prefs.showBanner && prefs.speeds.v5===1.75 && prefs.theme===3 && !calls.includes('reset')""")
    page.reload()
    expect(loc('body')).to_have_css('background-color','rgb(0, 0, 0)')
    assert run('display.columns===0 && prefs.theme===3 && !prefs.playerShortcuts')
    assert not errors, errors
    browser.close()
server.shutdown()
print('Fold/unfold, split window, scroll anchor, four themes, touch exploration and layout reset passed.')
