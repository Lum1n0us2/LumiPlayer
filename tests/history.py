"""Exercise the 1.0.1 handoff, service-owned history and folder navigation in WebView."""
import os
import shutil
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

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
        if(!localStorage.seeded) {
          localStorage.seeded='yes';
          localStorage['video-state']=JSON.stringify({
            legacy:{favorite:true,position:27.5,seen:100},
            ambiguous:{position:0,seen:500},
            recent:{position:15,seen:60}, invalid:{position:-5,seen:'bad'}
          });
          localStorage.service=JSON.stringify({recent:{position:600.4,seen:800,status:2}});
        }
        window.saved=()=>JSON.parse(localStorage.service);
        window.sample=id=>({id,name:id+'.mp4',path:'Movies/',duration:900,thumb:'mark.svg?v=1'});
        window.Lumi={
          theme(){},control(){},
          initialize(){libraryLoaded(['legacy','recent','ambiguous','new','invalid'].map(sample),'full')},
          readHistory(){return localStorage.service},
          syncFavorites(data){
            const change=JSON.parse(data);
            if(window.fullDisk)return null;
            const ids=new Set(JSON.parse(localStorage.nativeFavorites||'[]'));
            if(!change.initial || !localStorage.nativeFavorites){
              for(const [id,on] of Object.entries(change.values))on?ids.add(id):ids.delete(id);
            }
            localStorage.nativeFavorites=JSON.stringify([...ids]);
            return localStorage.nativeFavorites;
          },
          importHistory(data){
            window.imported=JSON.parse(data);
            if(!localStorage.retired)localStorage.service=JSON.stringify({...imported,...saved()});
            return true;
          },
          play(id,ms){window.playArgs=[id,ms];nativeTrack(id,ms,false)},
          updateSettings(clear){if(clear){localStorage.service='{}';localStorage.retired='yes'}}
        };
        window.persist=function(id,position,seen,status) {
          localStorage.service=JSON.stringify({...saved(),[id]:{position,seen,status}});
          nativeHistory(id,position,seen,status);
        }
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator
    run = page.evaluate

    # A3. Keep legacy favorites, resume points and ambiguous watch dates. Native position wins.
    assert run("imported.ambiguous.status===1 && imported.legacy.status===2 && !imported.invalid")
    assert run("byId('legacy').favorite && byId('legacy').position===27.5 && byId('ambiguous').seen===500")
    assert run("byId('recent').position===600.4 && byId('new').status===1 && byId('invalid').status===1")
    expect(loc("#hero .progress")).to_contain_text("10:00")
    loc("#hero .primary").click()
    assert run("playArgs") == ["recent", 600400]
    # A1. Opening, closing or receiving a pre-start tick must not persist a new watch.
    run("tick(0,900,true,false,'recent');exitPlayer(true);playVideo(byId('new'));exitPlayer(true)")
    assert run("!saved().new && byId('new').status===1 && byId('recent').position===600.4")
    run("playVideo(byId('recent'));tick(0,900,true,true,'recent');exitPlayer(true)")
    assert run("byId('recent').status===2 && byId('recent').position===600.4")
    run("playVideo(byId('new'));persist('new',0,1000,2);tick(25,900,false,false,'new');seekTo(0)")
    assert run("current.status===2 && current.position===0 && !state.new")
    run("persist('new',0,1100,3);nativeTrack('legacy',27500,false);exitPlayer(true)")
    assert run("byId('new').status===3 && byId('new').position===0")
    run("playVideo(byId('new'));exitPlayer(true)")
    assert run("playArgs") == ["new", 0]
    run("persist('new',899,1150,2)")
    expect(loc("#hero h1")).to_have_text("new")
    run("persist('new',900,1160,2)")
    expect(loc("#hero h1")).to_have_text("recent")
    run("playVideo(byId('new'));exitPlayer(true)")
    assert run("playArgs") == ["new", 0]
    run("persist('new',0,1170,3)")

    # A2. Service events may arrive after a rescan or after the controls have closed.
    run("""playVideo(byId('legacy'));persist('legacy',590,1200,2);
        libraryDelta([sample('legacy')],[],'full');persist('legacy',600.85,1300,2);
        tick(601,900,true,false,'legacy')""")
    assert run("current===byId('legacy') && current.position===600.85 && current.favorite")
    run("exitPlayer(true);persist('legacy',600.9,1400,2);Lumi.initialize()")
    assert run("JSON.parse(localStorage['video-state']).legacy.position===undefined")
    page.reload()
    assert run("!window.imported && byId('new').status===3 && byId('legacy').favorite")
    expect(loc("#hero h1")).to_have_text("legacy")
    expect(loc("#hero .progress")).to_contain_text("10:00")
    loc("#hero .primary").click()
    assert run("playArgs") == ["legacy", 600900]
    run("exitPlayer(true);navigate(1);sort=5;ascending=false;render()")
    expect(loc(".card").first).to_contain_text("완료")
    run("persist('new',0,1500,2)")
    expect(loc("[data-id=new].card")).to_contain_text("시청 중")
    expect(loc("[data-id=ambiguous].card")).to_contain_text("미재생")
    run("updateSettings('clear')")
    page.reload()
    assert run("!window.imported && byId('legacy').favorite && videos.length===5 && videos.every(v=>v.status===1)")
    expect(loc("#hero")).to_have_count(0)

    # A stale WebView store can outlive a successful native clear.
    run("localStorage['video-state']=JSON.stringify({legacy:{favorite:true,position:67,seen:99}})")
    page.reload()
    assert run("byId('legacy').favorite && !byId('legacy').position && !state.legacy.seen")
    expect(loc("#hero")).to_have_count(0)

    # H1. The WebView and Compose projection use the same native favorites.
    assert run("JSON.parse(localStorage.nativeFavorites)") == ["legacy"]
    run("window.fullDisk=true;toggleFavorite(byId('legacy'))")
    assert run("byId('legacy').favorite")
    run("window.fullDisk=false;toggleFavorite(byId('legacy'));toggleFavorite(byId('new'))")
    assert run("JSON.parse(localStorage.nativeFavorites)") == ["new"]
    run("localStorage['video-state']=JSON.stringify({legacy:{favorite:true}})")
    page.reload()
    assert run("!byId('legacy').favorite && byId('new').favorite && !saved().new")
    assert run("JSON.parse(localStorage['video-state']).new.favorite")

    # A4. Keep a partially visible top row beyond the first 72 items. A refresh may remove it.
    run("""list=true;libraryLoaded(Array.from({length:100},(_,i)=>({
        ...sample('f'+(i+1)),path:'Folder '+(i+1)+'/Sub/',modified:100-i
    })),'full');window.scrollTo(0,document.body.scrollHeight)""")
    expect(loc('[data-folder="Folder 100/"]')).to_be_visible()
    assert run("displayedGroups.length===100") and loc(".folder").count()<72
    run("mediaRows.item(79).scrollIntoView()")
    row = loc('[data-folder="Folder 80/"]')
    row.evaluate("el=>{el.scrollIntoView();scrollBy(0,13)}")
    # Let the scroll handler rebind rows and verify the requested partial row
    # is still first, rather than recording a position snapped to its neighbor.
    def settle():
        run("new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve())))")

    settle()
    offset = row.bounding_box()["y"]
    assert abs(offset+13) <= 1
    scroll = run("scrollY")
    page.touchscreen.tap(120, 30)
    assert run("folder==='Folder 80/'")
    loc(".folder").tap()
    page.keyboard.press("Escape")
    expect(loc(".folder")).to_contain_text("Sub")
    page.keyboard.press("Escape")
    settle()
    assert abs(row.bounding_box()["y"] - offset) <= 1
    assert abs(run("scrollY") - scroll) <= 1
    neighbor = loc('[data-folder="Folder 81/"]')
    page.touchscreen.tap(120, neighbor.bounding_box()["y"] + 35)
    run("libraryDelta([],['f4','f80'],'full')")
    page.keyboard.press("Escape")
    settle()
    assert abs(neighbor.bounding_box()["y"] - offset) <= 1
    page.touchscreen.tap(120, neighbor.bounding_box()["y"] + 35)
    run("libraryDelta([],['f81'],'full')")
    settle()
    assert abs(loc('[data-folder="Folder 82/"]').bounding_box()["y"] - offset) <= 1
    assert not errors, errors
    browser.close()
server.shutdown()
print("History migration, native checkpoints, clearing and 100-folder scroll restoration passed.")
