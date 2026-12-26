"""Playwright checks for the packaged UI with an in-memory Android bridge."""
import os
import shutil
import threading
from pathlib import Path
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 390, "height": 844})
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("""
        const fixtures=[
          {id:'a',name:'동영상 10.mp4',path:'DCIM/Trip/',size:2000,modified:2000,seen:3000,position:7,duration:10,width:800,height:400,fps:24},
          {id:'b',name:'동영상 2.webm',path:'Movies/Trip/',size:4000,modified:1000,seen:1000,status:3,duration:25,width:640,height:360,fps:30},
          {id:'c',name:'동영상 3.avi',path:'DCIM/',size:1000,modified:3000,duration:20,width:1920,height:1080}
        ].map(v=>({thumb:'mark.svg?v=1',folder:v.path.split('/').at(-2),...v}));
        window.Lumi={
            theme(){},initialize(rates){window.askedRates=rates;libraryLoaded(fixtures,'limited')},
            refresh(){libraryLoaded(fixtures,'full')},frameRates(value){window.askedRates=value},
            grant(){this.refresh()},pick(){throw Error("unexpected file picker")}
        };
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def choice(key, value):
        loc(f'[data-choice="{key}"][data-value="{value}"]').click()

    def ids():
        return loc(".card").evaluate_all("cards=>cards.map(c=>c.dataset.id).join('')")

    expect(loc(".accessNote")).to_be_visible()
    click('grant')
    loc('nav button').nth(1).click()
    expect(loc(".accessNote")).to_have_count(0)
    assert ids() == "cab"
    for idx, (asc, desc) in enumerate([
        ("bac", "cab"), ("bca", "acb"), ("cab", "bac"), ("acb", "bca"),
        ("bac", "abc"), ("cab", "bac"), ("bac", "cab"), ("cab", "bac"),
        ("abc", "bac"), ("cab", "bac")
    ]):
        for direction, order in [("true", asc), ("false", desc)]:
            click('sort')
            choice('sort',idx)
            choice('ascending',direction)
            click('apply')
            assert ids() == order, (idx, order, ids())
            assert page.evaluate("window.askedRates") == (idx == 8)
    click('sort')
    choice('sort',2)
    click('close')
    assert ids() == 'bac'
    click('sort')
    choice('sort',1)
    choice('list','true')
    loc("summary").click()
    for key in ('extension','resolution','fps','path','thumb'):
        loc(f'[data-field="{key}"]').click()
    click('apply')
    page.reload()
    loc('nav button').nth(1).click()
    expect(loc("#items.list .card")).to_have_count(3)
    expect(loc("#items .thumb")).to_have_count(0)
    assert page.evaluate("window.askedRates") is True
    assert ids() == "bca"
    expect(loc(".card").first).to_contain_text("동영상 2.webm")
    expect(loc(".card").first).to_contain_text("30 fps")
    loc('nav button').nth(0).click()
    expect(loc('.folder')).to_have_count(2)
    click('folder')
    assert ids() == 'c'
    click('folder')
    assert ids() == 'a'
    click('back')
    assert ids() == 'c'
    click('back')
    click('sort')
    choice('flat','true')
    click('apply')
    expect(loc('.folder')).to_have_count(3)
    loc('[data-folder="Movies/Trip/"]').click()
    assert ids() == 'b'
    for w,h in [(320,568),(360,720),(412,915),(740,360),(1280,800)]:
        page.set_viewport_size({"width":w,"height":h})
        click("sort")
        loc("summary").click()
        assert page.evaluate("""document.documentElement.scrollWidth<=innerWidth &&
            [...document.querySelectorAll('#panel,.options')].every(e=>e.scrollWidth<=e.clientWidth+1)"""),w
        click("close")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Sorting, display, access and folder tests passed.")
