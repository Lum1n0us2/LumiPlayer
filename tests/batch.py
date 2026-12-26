"""Selection under filters, folder preferences, preview edits, and Android ID handoff."""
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
url = f"http://127.0.0.1:{server.server_port}/"
with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    errors = []
    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    page.set_default_timeout(4000)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("""
      if(!localStorage.folders) {
        localStorage.folders=JSON.stringify({pinned:[],excluded:['제외/']});
        localStorage['video-state']=JSON.stringify({
          old:{favorite:true,position:37,seen:25,status:2},deleted:{favorite:true},kept:{favorite:true},
          merged:{favorite:true},direct:{favorite:false}
        });
        localStorage.preferences=JSON.stringify({videoModes:{old:3,deleted:4},speeds:{old:1.25}});
        localStorage.changes=JSON.stringify([['old','temp'],['temp','clip1'],['missing','kept'],
          ['direct','merged'],['deleted','']]);
      }
      const row=(id,name,path)=>({id,name,path,duration:100,thumb:'mark.svg?v=1',size:1048576});
      window.Lumi={
        theme(){},folderOptions(){return localStorage.folders},
        setFolderOptions(data){localStorage.folders=data},
        takeFileChanges(){return localStorage.changes},
        savedFileChanges(val){if(localStorage.changes===val)localStorage.changes='[]'},
        initialize(){
          const rows=Array.from({length:330},(_,i)=>({
            ...row('clip'+i,(i>=100 && i<120?'여행 ':'')+'clip '+i+'.mp4',
              i<50?'여행/':i<100?'여행/바다/':'Movies/'),direct:i<2
          }));
          rows.push(row('hidden','.secret.mp4','여행/'),row('private','private.mp4','여행/.secret/'),
            row('excluded','여행.mp4','제외/아래/'),{...row('blocked','a.mp4','여행/'),nomedia:true});
          libraryLoaded(rows,'full');
        },
        batch(action,ids,folder){window.requested={action,ids:JSON.parse(ids),folder}}
      };
    """)
    page.goto(url)

    def click(action):
        page.locator(f'[data-action="{action}"]:visible').first.click()

    def hold(selector):
        entry = page.locator(selector).first
        entry.dispatch_event("contextmenu")
        expect(entry).to_have_attribute("aria-pressed", "true")

    def select_folder(action):
        hold('[data-folder="여행/"]')
        click("selection-more")
        click(action)

    run = page.evaluate
    loc = page.locator
    assert run("localStorage.changes==='[]'")
    assert run("""byId('clip1').favorite && byId('clip1').position===37 && !state.deleted &&
        !state.old && !state.temp && state.kept.favorite && state.merged.favorite && prefs.speeds.clip1===1.25 &&
        prefs.videoModes.clip1===3 && !prefs.videoModes.deleted""")

    # B1. 100 by folder name, 20 by filename. Four hidden/excluded matches must stay out.
    click("search")
    loc("#search").fill("여행")
    expect(loc("#heading b")).to_have_text("120")
    assert loc(".card").count() < 120
    hold(".card .entry")
    click("select-all")
    expect(loc("#selectionBar strong")).to_have_text("동영상 120개 · 120 MB")
    for width, height in [(320,568),(740,360),(360,740)]:
        page.set_viewport_size(dict(width=width,height=height))
        assert run("""document.documentElement.scrollWidth<=innerWidth &&
            document.getElementById('selectionBar').scrollWidth<=innerWidth""")
    page.wait_for_function("layoutWidth===innerWidth && layoutHeight===innerHeight")
    run("scrollTo(0,document.body.scrollHeight)")
    page.wait_for_function("mediaRows.end===120")
    assert run("selected.size===120 && selection().files.length===120")
    assert 0 < loc(".entry.selected").count() == loc("#items .entry").count() < 120
    click("share")
    assert run("requested.action==='share' && !requested.folder && requested.ids.length===120")
    assert set(run("requested.ids")) == {f"clip{i}" for i in range(120)}
    click("close-search")
    select_folder("pin")
    expect(loc(".folder").first).to_have_attribute("data-folder", "여행/")
    select_folder("exclude")
    expect(loc("#hero")).to_have_count(0)
    expect(loc('[data-folder="여행/"]')).to_have_count(0)
    click("search")
    loc("#search").fill("여행")
    expect(loc("#heading b")).to_have_text("20")
    click("close-search")
    run("updateSettings('reset')")
    page.reload()
    expect(loc('[data-folder="여행/"]')).to_have_count(0)
    click("settings")
    click("catalog")
    click("excluded-folders")
    loc('[data-action=restore-folder][data-path="여행/"]').click()
    click("close")
    click("back")
    click("back")
    expect(loc(".folder").first).to_have_attribute("data-folder", "여행/")
    expect(loc("#hero")).to_be_visible()
    hold('[data-folder="여행/"]')
    expect(loc("#selectionBar strong")).to_have_text("동영상 100개 · 100 MB")
    click("delete")
    assert run("requested.action==='delete' && requested.folder && requested.ids.length===100")
    assert set(run("requested.ids")) == {f"clip{i}" for i in range(100)}
    run("moveFolderSort('여행/','여행2/')")
    assert run("JSON.parse(localStorage.folders).pinned[0]==='여행2/'")

    loc('nav button').nth(1).click()
    # The localized title order can put clip0 beyond the initial viewport.
    run("mediaRows.item(visibleFiles.indexOf(byId('clip0'))).scrollIntoView({block:'center'})")
    hold('[data-id=clip0].card .entry')
    loc('[data-id=clip1].card .entry').click()
    click("selection-more")
    expect(loc("[data-action=rename]:visible")).to_have_count(0)
    click("remove")
    assert run("requested.action==='remove' && !requested.folder && requested.ids.length===2")
    run("byId('clip0').size=-1")
    hold('[data-id=clip0].card .entry')
    expect(loc("#selectionBar strong")).to_have_text("동영상 1개 · 용량 미상")
    loc('[data-id=clip2].card .entry').click()
    expect(loc("#selectionBar strong")).to_have_text("동영상 2개 · 1 MB (일부 용량 미상)")
    expect(loc('[data-action=selection-more]')).to_be_hidden()
    click("copy")
    assert run("requested.action==='copy' && requested.ids.length===2")
    hold('[data-id=clip1].card .entry')
    click("move")
    assert run("requested.action==='move' && requested.ids[0]==='clip1'")
    run("""prefs.videoModes={clip1:3};prefs.speeds={clip1:1.25};
      localStorage.changes=JSON.stringify([['clip1','renamed'],['renamed','moved']]);
      applyFileChanges();
      libraryDelta([{id:'moved',name:'renamed.mp4',path:'New/',duration:100,thumb:'mark.svg?v=1'}],
        ['clip1'],'full')""")
    assert run("""byId('moved').favorite && byId('moved').position===37 && prefs.videoModes.moved===3 &&
        prefs.speeds.moved===1.25 && !prefs.speeds.clip1 && !state.clip1""")
    page.close()

    # Standalone preview never touches disk. A copy has its own ID and no playback state.
    page = browser.new_page(viewport={"width": 320, "height": 620}, has_touch=True)
    page.set_default_timeout(4000)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.route("**/demo/library.json",lambda r:r.fulfill(json=[
        dict(id="a",name="Holiday.mp4",path="Trips/",thumb="mark.svg",favorite=True,position=4,duration=10),
        dict(id="b",name="Holiday.mp4",path="Movies/",thumb="mark.svg",duration=10)
    ]))
    page.goto(url)
    loc, run = page.locator, page.evaluate
    loc('nav button').nth(1).click()
    for policy, count in [("skip",2),("rename",3)]:
        hold("[data-id=a].card .entry")
        click("copy")
        loc("#destination").select_option("Movies/")
        loc("#conflict").select_option(policy)
        loc("form [type=submit]").click()
        expect(loc(".card")).to_have_count(count)
    assert run("""videos[2].id!=='a' && videos[2].name==='Holiday (2).mp4' &&
        !videos[2].favorite && !videos[2].position && videos[2].status===1""")
    hold("[data-id=a].card .entry")
    click("move")
    loc("#childFolder").fill("보관함")
    loc("form [type=submit]").click()
    assert run("byId('a').path==='보관함/' && byId('a').favorite && byId('a').position===4")
    assert not errors, errors
    browser.close()
server.shutdown()
print("120 filtered selections, folder settings, ID migration and preview copy/move passed.")
