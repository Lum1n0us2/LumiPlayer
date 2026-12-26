"""H3: real scrolling, recycled controls, item anchors and large folder panes."""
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
    errors = []
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.set_default_timeout(5000)
    page.add_init_script("""
      window.clip=(i,path='')=>({
        id:'v'+i,path,name:'영상 '+i+' <테스트>.mp4',duration:80,size:1000000,
        modified:20001-i,position:i%3===0?20:0,seen:i%3===0?5:0,thumb:'mark.svg?i='+i
      });
      window.Lumi={theme(){},initialize(){libraryLoaded(Array.from({length:20000},(_,i)=>clip(i)),'full')},
        play(id,ms,ids){window.requested=[id,ms,JSON.parse(ids).length]}}
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    run, loc, wait = page.evaluate, page.locator, page.wait_for_function

    def bottom():
        run("window.scrollTo(0,document.body.scrollHeight)")
        wait("mediaRows.end===mediaRows.size")

    def top():
        run("window.scrollTo(0,0)")
        wait("mediaRows.first===0")

    expect(loc("#heading b")).to_have_text("20000")
    assert 0 < loc(".card").count() < 72
    run("""window.before=new Set(document.querySelectorAll('#items .card'));
        window.images=new Set(document.querySelectorAll('#items img'))""")
    loc(".card .entry").first.dispatch_event("contextmenu")
    expect(loc(".entry.selected")).to_have_count(1)
    bottom()
    assert run("""Array.from(document.querySelectorAll('#items .card')).some(card=>before.has(card) &&
        images.has(card.querySelector('img')))""")
    expect(loc(".entry.selected")).to_have_count(0)
    assert run("selected.size===1 && selected.has('v0')")
    assert run("""[...document.querySelectorAll('.card')].every(card=>{
      const v=byId(card.dataset.id);
      return card.querySelector('strong').textContent===v.name.slice(0,-4)
        && card.querySelector('img').getAttribute('src')===v.thumb
        && card.querySelector('.more').ariaLabel===v.name+' 더보기'
        && card.querySelector('.thumb i').hidden===!v.position;
    })""")
    top()
    expect(loc(".card[data-id=v0] .check")).to_have_count(1)
    loc('[data-action=select-all]').tap()
    bottom()
    assert run("selected.size===20000 && !document.querySelector('.card .entry:not(.selected)')")
    loc('[data-action=deselect]').tap()
    loc(".card[data-id=v19999] .entry").click()
    assert run("requested") == ["v19999", 0, 20000]

    # Reindex at a deep scroll offset. Keep the first visible key; if it goes
    # away the next visible item takes its place, including on permission loss.
    run("list=true;render();mediaRows.item(10600).scrollIntoView();scrollBy(0,6)")
    wait("readAnchor()?.keys?.[0]==='v10600'")
    offset = loc('[data-id=v10600]').bounding_box()["y"]
    run("libraryDelta([{...clip(4),name:'수정됨.mp4'}],['v2','v3'],'full')")
    assert abs(loc('[data-id=v10600]').bounding_box()["y"]-offset) <= 1
    run("libraryDelta([],['v10600'],'limited')")
    assert abs(loc('[data-id=v10601]').bounding_box()["y"]-offset) <= 1
    assert run("!byId('v10600') && !visibleFiles.some(v=>v.id==='v10600')")

    # Very tall full names interspersed with short rows must not leave blank pages.
    top()
    run("""display.nameLines=0;display.thumb=false;
      libraryLoaded(Array.from({length:2000},(_,i)=>({...clip(i),name:
        (i<25 || i%23===0?'아주 긴 이름 '.repeat(90):'짧은 제목 ')+i+'.mp4'})),'full')""")
    for fraction in [.45, .01, .93, .5, .2]:
        run("y=>window.scrollTo(0,document.body.scrollHeight*y)", fraction)
        wait("""[...document.querySelectorAll('.card')].some(node=>{
            const r=node.getBoundingClientRect();return r.bottom>0 && r.top<innerHeight-80
        })""")
        assert loc(".card").count() < 72
    bottom()
    expect(loc('.card[data-id=v1999]')).to_be_attached()

    top()
    page.set_viewport_size({"width": 1120, "height": 750})
    wait("layoutWidth===innerWidth")
    run("""display.nameLines=1;libraryLoaded(Array.from({length:2000},(_,i)=>
      clip(i,'Folder '+i+'/')),'full')""")
    expect(loc("#folderPane")).to_be_visible()
    assert 0 < loc("#folderPane .branch").count() < 72
    run("pane.scrollTop=pane.scrollHeight")
    wait("branchRows.end===2000")
    loc('#folderPane [data-folder="Folder 1999/"]').click()
    expect(loc(".card")).to_have_count(1)
    expect(loc(".card")).to_have_attribute("data-id", "v1999")
    assert 0 < loc(".siblings button").count() < 72
    run("pane.scrollTop=pane.scrollHeight")
    wait("siblingRows.end===1999")
    loc('.siblings [data-path="Folder 1998/"]').click()
    expect(loc(".card")).to_have_attribute("data-id", "v1998")
    assert not errors, errors
    browser.close()
server.shutdown()
print("20k grid and list: recycling, selection, deep delta anchors, variable heights and folder panes passed.")
