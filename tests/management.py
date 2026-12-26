"""Exercise folder and video management, long presses and settings on mobile."""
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
fixtures = [
    dict(id="a", name="첫 영상.mp4", path="DCIM/Trip/", seen=10, position=5, duration=20),
    dict(id="b", name="두 번째.mp4", path="DCIM/Trip/"),
    dict(id="c", name="테스트.mov", path="DCIM/Trip/Day 2/"),
    dict(id="d", name="첫 영상.mp4", path="Movies/Trip/"),
    dict(id="e", name="다른 폴더.mov", path="DCIM/Trips/"),
]
for item in fixtures:
    item.update(thumb="mark.svg", folder=item["path"].split("/")[-2])

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    loc = page.locator
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.route("**/demo/library.json", lambda r: r.fulfill(json=fixtures))
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    page.set_default_timeout(3500)

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def hold(selector, touch=False):
        entry = loc(selector)
        entry.scroll_into_view_if_needed()
        box = entry.bounding_box()
        x, y = (box["x"] + 20, box["y"] + 15)
        if touch:
            session = page.context.new_cdp_session(page)
            session.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x, "y": y}]})
            page.wait_for_timeout(640)
            session.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
            session.detach()
        else:
            page.mouse.move(x, y)
            page.mouse.down()
            page.wait_for_timeout(600)
            page.mouse.up()
        expect(loc("#selectionBar")).to_be_visible()
        expect(loc(selector)).to_have_attribute("aria-pressed", "true")
        expect(loc("#player")).to_be_hidden()

    def submit():
        loc("form [type=submit]").click()

    expect(loc(".folder")).to_have_count(2)
    expect(loc("nav button")).to_have_text(["폴더", "동영상", "즐겨찾기", "재생목록"])
    expect(loc("nav [aria-pressed=true]")).to_have_text("폴더")
    expect(loc("#hero")).to_be_visible()
    loc('[data-folder="DCIM/"]').click()
    trip = '[data-folder="DCIM/Trip/"]'
    hold(trip, touch=True)
    page.keyboard.press("Escape")
    expect(loc("#selectionBar")).to_be_hidden()
    hold(trip)
    click("selection-more")
    click("rename")
    for invalid in ["/tmp", "..", "Trips"]:
        loc("#newName").fill(invalid)
        submit()
        expect(loc("[role=alert]")).to_be_visible()
    page.evaluate("prefs.folderSort={'DCIM/Trip/':{sort:1,ascending:true},'DCIM/Trip/Day 2/':{sort:2,ascending:false}}")
    loc("#newName").fill("여행")
    submit()
    renamed = '[data-folder="DCIM/여행/"]'
    loc(renamed).click()
    assert page.evaluate("sort===1 && ascending && prefs.folderSort['DCIM/여행/Day 2/'].sort===2 && !prefs.folderSort['DCIM/Trip/']")
    expect(loc('[data-folder="DCIM/여행/Day 2/"]')).to_have_count(1)
    expect(loc(".card")).to_have_count(2)
    first = '[data-id=a].card .entry'
    hold(first)
    click("selection-more")
    click("rename")
    expect(loc("#newName")).to_have_value("첫 영상")
    loc("#newName").fill("새 영상")
    submit()
    assert page.evaluate("byId('a').name") == "새 영상.mp4"
    hold(first)
    click("delete")
    click("close")
    expect(loc(first)).to_have_count(1)
    hold(first)
    click("delete")
    submit()
    expect(loc(first)).to_have_count(0)
    click("back")
    hold(renamed)
    click("delete")
    submit()
    assert page.evaluate("videos.map(v=>v.id)") == ["d", "e"]
    page.reload()
    loc('nav button').nth(1).click()
    expect(loc(".card")).to_have_count(5)
    hold(first, touch=True)
    loc('[data-id=b] .entry').click()
    expect(loc("#selectionBar strong")).to_contain_text("동영상 2개")
    expect(loc(".selected")).to_have_count(2)
    click("deselect")
    click("list")
    click("more")
    click("favorite")
    click("search")
    loc("#search").fill("첫 영상")
    page.evaluate("""() => {
      localStorage.setItem("search-history",'["첫 영상"]');
      state.hidden={favorite:true,position:20,seen:200};
    }""")
    click("settings")
    expect(loc("#shade")).to_be_hidden()
    expect(loc("#library")).to_be_hidden()
    expect(loc("#settingsPage")).to_be_visible()
    expect(loc("#settingsPage .setting:visible")).to_have_count(4)
    click("general")
    expect(loc("#settingsGeneral .setting")).to_have_count(7)
    expect(loc("#settingsGeneral .setting").last).to_contain_text("LumiPlayer 1.2.0 (v23)")
    assert loc("#settingsGeneral .setting").last.evaluate("el=>!el.matches('button,a')")
    click("choose-theme")
    loc('[data-action=theme]').nth(2).click()
    click("reset")
    click("close")
    expect(loc("html")).to_have_class("dark")
    click("reset")
    click("confirm")
    assert page.evaluate("!list && sort===0 && !ascending && !prefs.theme && byId('a').seen===10")
    click("clear")
    click("confirm")
    assert page.evaluate("""!localStorage.getItem('search-history') && !byId('a').seen &&
        !state.hidden.seen && state.hidden.favorite && Object.values(state).filter(s=>s.favorite).length===2""")
    for w, h in [(320, 568), (360, 740), (740, 360), (1280, 800)]:
        page.set_viewport_size(dict(width=w, height=h))
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), w
    click("back")
    click("back")
    expect(loc("#searchBox")).to_be_hidden()
    expect(loc("nav [aria-pressed=true]")).to_have_text("동영상")
    expect(loc("#items.grid .card")).to_have_count(5)
    page.reload()
    expect(loc("#folderPane .branch")).to_have_count(2)
    expect(loc("#items .card")).to_have_count(5)
    expect(loc("#hero")).to_have_count(0)

    # The packaged UI uses immutable library keys, not user-supplied file paths.
    page.add_init_script("""window.Lumi={
        theme(){},initialize(){},edit(...args){window.requested=args},
        batch(action,ids,folder){window.requested=[action,JSON.parse(ids),folder]},
        updateSettings(clear){window.cleared=clear}
    }""")
    page.reload()
    page.evaluate("data=>libraryLoaded(data,'full')", fixtures)
    hold('[data-folder="Movies/"]')
    click("selection-more")
    click("rename")
    assert page.evaluate("requested") == [True, "Movies/", False]
    loc("nav button").nth(1).click()
    hold(first)
    click("delete")
    assert page.evaluate("requested") == ["delete", ["a"], False]
    assert page.evaluate("!!byId('a')")
    click("settings")
    click("general")
    click("clear")
    click("confirm")
    assert page.evaluate("cleared") is True
    page.keyboard.press("Escape")
    expect(loc("#settingsRoot")).to_be_visible()
    page.keyboard.press("Escape")
    expect(loc("#settingsPage")).to_be_hidden()
    assert not errors, errors
    browser.close()
server.shutdown()
print("Long press, selection, rename, delete and settings checks passed.")
