"""Browser checks for the shared UI. Requires Python Playwright, chromium and ffmpeg."""
import os
import shutil
import subprocess
import tempfile
import threading
from pathlib import Path
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
with tempfile.TemporaryDirectory() as tmp, sync_playwright() as p:
    clip = Path(tmp) / "test-video.mp4"
    subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                    "testsrc2=duration=24:size=320x180:rate=12", "-f", "lavfi", "-i",
                    "sine=frequency=440:duration=24", "-c:v", "libx264", "-c:a", "aac", str(clip)], check=True)
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    errors = []
    page = browser.new_page()
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.route("**/demo/library.json", lambda r: r.fulfill(json=[]))
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    locate = page.locator

    def click(action):
        locate(f'[data-action="{action}"]:visible').first.click()

    expect(locate(".empty")).to_be_visible()
    locate("#file").set_input_files(str(clip))
    page.wait_for_function("document.querySelector('video').currentTime>0.2")
    click("toggle")
    assert page.evaluate("document.querySelector('video').paused")
    page.mouse.click(page.viewport_size["width"] * .85, page.viewport_size["height"] / 2)
    page.wait_for_function("document.querySelector('video').currentTime>=10")
    # Confirm actual Fullscreen API transitions keep this MP4 and the paused position.
    position = page.evaluate("video.currentTime")
    click("fullscreen")
    page.wait_for_function("document.fullscreenElement===player && full")
    expect(locate("#expand")).to_have_attribute("aria-label", "전체 화면 종료")
    click("exit")
    page.wait_for_function("!document.fullscreenElement && !full")
    assert page.evaluate("video.paused && current!==null && video.currentTime") == position
    click("mute")
    assert page.evaluate("document.querySelector('video').muted")
    click("speed")
    assert page.evaluate("document.querySelector('video').playbackRate") == 1.25
    click("heart")
    click("exit")
    expect(locate("#hero h1")).to_have_text("test-video")
    for width in [320, 360, 390, 720, 768, 921, 1024, 1440]:
        page.set_viewport_size({"width": width, "height": 800})
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), width
    click("play")
    page.wait_for_function("document.querySelector('video').currentTime>=10")
    assert page.evaluate("video.playbackRate") == 1.25
    click("exit")
    click("list")
    expect(locate("#items.list .entry")).to_have_count(1)
    locate(".entry").click()
    expect(locate("#panel")).to_contain_text("이어서 재생할까요?")
    click("close")
    expect(locate("#hero")).to_be_visible()
    locate(".entry").click()
    click("continue")
    page.wait_for_function("video.currentTime>=10 && !video.paused")
    click("exit")
    locate(".entry").click()
    click("restart")
    page.wait_for_function("video.currentTime>0 && video.currentTime<3 && !video.paused")
    assert page.evaluate("video.playbackRate") == 1.25
    click("exit")
    click("grid")
    click("sort")
    locate('[data-choice=sort]').nth(2).click()
    click('apply')
    click("more")
    click("info")
    expect(locate("#panel")).to_contain_text("test-video.mp4")
    click("close")
    locate("nav button").nth(0).click()
    click("folder")
    expect(locate("#items .card")).to_have_count(1)
    locate("nav button").nth(2).click()
    expect(locate("#items .card")).to_have_count(1)
    click("search")
    locate("#search").fill("missing")
    expect(locate(".empty")).to_be_visible()
    click("close-search")
    click("home")
    click("settings")
    click("general")
    click("choose-theme")
    locate('[data-action=theme]').nth(2).click()
    expect(locate('html')).to_have_class('dark')
    click("clear")
    click("confirm")
    click("back")
    click("back")
    expect(locate("#hero")).to_have_count(0)
    assert not errors, errors
    browser.close()
server.shutdown()
print("All library checks passed.")
