"""E1 – exercise the actual grid, labels and options on a narrow phone and tablet."""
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
clips = [
    dict(id=f"v{i}", name="긴 이름 <동영상> " + "0123456789" * 10 + f"-{i}.mp4",
         path="Movies/", folder="Movies", thumb="mark.svg", duration=3700, size=2048,
         modified=1000 - i, status=3 if i == 1 else 1, seen=100 if i == 1 else 0)
    for i in range(12)
]
with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 320, "height": 650}, has_touch=True)
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.route("**/demo/library.json", lambda r: r.fulfill(json=clips))
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc, run = page.locator, page.evaluate
    first = loc(".card[data-id=v0]")
    title = first.locator("strong")
    thumb = first.locator(".thumb")

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def columns(n):
        page.wait_for_function(
            "n=>getComputedStyle(document.querySelector('#items')).gridTemplateColumns.split(' ').length===n",
            arg=n, timeout=3000)

    def choose(**kwargs):
        for key, value in kwargs.items():
            loc(f"[data-density={key}]").select_option(str(value))

    def check_bounds():
        assert first.evaluate("""card=>{
          const rect=s=>card.querySelector(s).getBoundingClientRect();
          const a=rect('strong'),b=rect('.more'),c=rect('.entry');
          return b.width>=48 && b.height>=48 && c.width>=48 && c.height>=48 &&
            b.right<=innerWidth && a.right<=b.left+1 && a.width>=48 && b.bottom<=c.bottom+1;
        }""")
        first.locator(".entry").dispatch_event("contextmenu")
        expect(first.locator(".check")).to_be_visible()
        assert first.evaluate("""card=>{
          const a=card.querySelector('strong').getBoundingClientRect();
          const b=card.querySelector('.check').getBoundingClientRect();
          return b.bottom<=a.top || b.right<=a.left;
        }""")
        click("deselect")

    loc("nav button").nth(1).click()
    expect(first.locator(".watchState")).to_have_text("새 영상")
    expect(first.locator(".watchState i")).to_be_visible()
    expect(loc(".card[data-id=v1] .watchState")).to_have_text("시청 완료")
    expect(loc(".card[data-id=v1] .watchState svg")).to_be_visible()
    columns(2)
    expect(title).to_have_css("white-space", "nowrap")
    original_height = thumb.bounding_box()["height"]
    click("sort")
    choose(columns=5, thumbSize="large")
    click("close")
    assert run("display.columns===0 && display.thumbSize==='normal'")
    click("sort")
    choose(columns=5, thumbSize="large", spacing="wide", nameLines=2)
    click("apply")
    assert run("JSON.parse(localStorage.preferences).display.columns===5")
    assert thumb.bounding_box()["height"] > original_height

    # Android uses WebView textZoom as well as the windowEnvironment signal.
    page.add_style_tag(content="""
      .large-type #items strong{font-size:28px}
      .large-type #items small{font-size:22px}
      .large-type .options button,.large-type .options label{font-size:26px}
    """)
    run("windowEnvironment(2,false,0,0)")
    columns(1)
    expect(title).to_have_css("-webkit-line-clamp", "2")
    assert title.evaluate("e=>e.scrollHeight>e.clientHeight")
    check_bounds()
    first.locator(".more").click()
    click("info")
    expect(loc("#panel p")).to_have_text(clips[0]["name"])
    assert run("document.querySelector('#panel p').scrollWidth<=innerWidth")
    click("close")

    click("sort")
    expect(loc("[data-density=columns]")).to_have_value("5")
    assert loc(".options").evaluate("e=>e.scrollWidth<=e.clientWidth+1")
    choose(nameLines=0)
    loc('[data-choice=list][data-value=true]').click()
    click("apply")
    expect(loc("#items.list")).to_be_visible()
    assert title.evaluate("e=>e.scrollHeight<=e.clientHeight+1")
    check_bounds()
    large_width = thumb.bounding_box()["width"]
    padding = first.locator(".entry").evaluate("e=>parseFloat(getComputedStyle(e).paddingTop)")
    click("sort")
    choose(thumbSize="small", spacing="tight", nameLines=1)
    click("apply")
    assert thumb.bounding_box()["width"] < large_width
    assert first.locator(".entry").evaluate("e=>parseFloat(getComputedStyle(e).paddingTop)") < padding
    check_bounds()
    click("sort")
    loc("summary").click()
    loc("[data-field=thumb]").uncheck()
    click("apply")
    expect(thumb).to_have_count(0)
    check_bounds()
    click("sort")
    loc('[data-choice=list][data-value=false]').click()
    click("apply")
    columns(1)
    check_bounds()

    run("windowEnvironment(1,false,0,0)")
    page.set_viewport_size({"width": 1400, "height": 900})
    columns(5)
    page.reload()
    loc("nav button").nth(1).click()
    columns(5)
    assert run("display.columns===5 && display.spacing==='tight' && display.thumbSize==='small' && !display.thumb")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Grid density, 200% text, selection, full filename, labels and persistence passed")
