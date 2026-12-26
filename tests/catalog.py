"""Large collections, incremental changes, folder preferences and thumbnail controls."""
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
    page.set_default_timeout(5000)
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("""
      window.Lumi={
        theme(){},frameRates(v,path){window.rates=[v,path]},
        initialize(){
          const sample=Array.from({length:20000},(_,i)=>({
            id:'m'+i, name:i===15437?'여행 Camera-15437.mp4':'Clip-'+i+'.mp4',
            path:i%2?'DCIM/Trip/':'Movies/Trip/', folder:'Trip', position:0,
            size:5_000_000_000+i,modified:1000*(i+1),duration:10,thumb:'mark.svg?v=1'
          }));
          for(let i=0;i<sample.length;i+=400)libraryPart(sample.slice(i,i+400),i===0);
          libraryLoaded(takeLibraryParts(),'full');
        },
        saveSettings(){},updateSettings(){},
        thumbnails(clear){window.clears=(window.clears||0)+Number(clear);cacheInfo(clear?0:2097152,clear)},
        play(id,ms,order){window.played=id;window.order=JSON.parse(order)}
      }
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def folder(path):
        loc(f'[data-folder="{path}"]').click()

    def sort(which, asc):
        click("sort")
        loc(f'[data-choice="sort"][data-value="{which}"]').click()
        loc(f'[data-choice="ascending"][data-value="{str(asc).lower()}"]').click()
        click("apply")

    def select_child():
        folder("DCIM/")
        folder("DCIM/Trip/")

    expect(loc(".folder")).to_have_count(2)
    click("search")
    loc("#search").fill("여행 cAmeRa")
    expect(loc("#heading b")).to_have_text("1")
    expect(loc(".card")).to_have_attribute("data-id", "m15437")
    loc("#search").fill("여행 camera-15437z")
    expect(loc(".empty")).to_be_visible()
    loc("#search").fill("clip-1999")
    expect(loc("#heading b")).to_have_text("11")
    click("close-search")
    select_child()
    sort(8, False)
    assert page.evaluate("window.rates") == [True, "DCIM/Trip/"]
    sort(1, True)
    click("back")
    assert not page.evaluate("window.rates[0]")
    assert page.evaluate("sort===0 && !ascending")
    click("back")
    folder("Movies/")
    folder("Movies/Trip/")
    sort(2, False)
    page.reload()
    select_child()
    assert page.evaluate("sort===1 && ascending")
    click("back")
    click("back")
    folder("Movies/")
    folder("Movies/Trip/")
    assert page.evaluate("sort===2 && !ascending")
    loc("nav button").nth(1).click()
    expect(loc("#heading b")).to_have_text("20000")
    assert loc(".card").count() <= 144
    assert page.evaluate("sort===0 && !ascending")
    loc(".card .entry").first.click()
    assert page.evaluate("played==='m19999' && order.length===20000 && order.at(-1)==='m0'")
    page.evaluate("window.keep=$('.card');window.first=byId('m19999');libraryDelta([{...byId('m19998'),name:'바뀐 파일.mp4'}],['m19997'],'full')")
    assert page.evaluate("window.keep===$('.card') && byId('m19999')===window.first && !byId('m19997')")
    expect(loc("#heading b")).to_have_text("19999")
    expect(loc(".card").nth(1)).to_contain_text("바뀐 파일")
    page.evaluate("window.scrollTo(0,document.body.scrollHeight)")
    page.wait_for_function("document.querySelector('.card[data-id=m0]')")
    assert loc(".card").count() < 72
    assert loc(".card[data-id=m19999]").count() == 0
    page.evaluate("window.scrollTo(0,0)")
    click("settings")
    click("catalog")
    assert page.evaluate("window.clears === undefined")
    click("back")
    click("general")
    expect(loc("#settingsGeneral #thumbCache")).to_be_visible()
    expect(loc("#cacheUsage")).to_contain_text("2 MB")
    click("clear-cache")
    click("close")
    assert page.evaluate("window.clears===0")
    click("clear-cache")
    click("empty-cache")
    expect(loc("#cacheUsage")).to_contain_text("0 B")
    assert page.evaluate("window.clears===1 && videos.length===19999")
    click("reset")
    click("confirm")
    assert page.evaluate("!prefs.folderSort")
    assert not errors, errors
    browser.close()
server.shutdown()
print("20k rows, incremental rendering, playback order, search, independent folder sorting and cache actions passed.")
