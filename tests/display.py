"""Check actual MP4 dimensions, multi-touch, track changes and saved display settings."""
import os
import shutil
import subprocess
import tempfile
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()

with tempfile.TemporaryDirectory() as tmp, sync_playwright() as p:
    clips = []
    for name, size in [("wide", "320x180"), ("tall", "180x320")]:
        clip = Path(tmp) / (name + ".mp4")
        subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                        f"testsrc2=duration=30:size={size}:rate=5", "-c:v", "libx264", str(clip)], check=True)
        clips.append(str(clip))
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 720, "height": 360}, has_touch=True, device_scale_factor=2)
    page.set_default_timeout(5000)
    page.route("**/demo/library.json", lambda r: r.fulfill(json=[]))
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator
    cdp = page.context.new_cdp_session(page)

    def press(action):
        loc(f'[data-action="{action}"]:visible').first.tap()

    def open_paused(name):
        loc(".entry").filter(has_text=name).first.tap()
        page.wait_for_function("video.currentTime>0 && !paused && video.readyState>=2")
        press("toggle")
        page.wait_for_function("video.paused && paused")

    def frame(width, height, left=None, top=None):
        box = loc("video").bounding_box()
        for key, value in dict(width=width, height=height, x=left, y=top).items():
            if value is not None:
                assert abs(box[key] - value) < 1, (key, value, box)

    def touch(event, *points):
        cdp.send("Input.dispatchTouchEvent", {"type": event, "touchPoints": [
            {"x": x, "y": y, "id": i + 1} for i, (x, y) in enumerate(points)]})

    def pinch(start, end):
        touch("touchStart", (360-start, 170), (360+start, 170))
        touch("touchMove", (360-end, 170), (360+end, 170))
        touch("touchEnd")
        page.wait_for_timeout(350)

    loc("#file").set_input_files(clips)
    open_paused("wide")
    position = page.evaluate("video.currentTime")
    frame(640, 360, 40, 0)
    press("aspect")
    frame(720, 405, 0, -22.5)
    press("aspect")
    frame(160, 90, 280, 135)  # A source pixel is a physical display pixel.
    press("aspect")
    frame(720, 360, 0, 0)
    press("aspect")
    pinch(50, 100)
    frame(1280, 720, -280, -170)
    expect(loc("#resetZoom")).to_contain_text("200%")
    touch("touchStart", (120, 160))
    touch("touchMove", (530, 220))
    touch("touchEnd")
    frame(1280, 720, 0, -110)
    assert page.evaluate("video.paused && video.currentTime") == position
    press("resetZoom")
    frame(640, 360, 40, 0)
    expect(loc("#resetZoom")).to_be_hidden()
    pinch(125, 25)
    frame(320, 180, 200, 90)
    press("resetZoom")
    pinch(25, 200)
    frame(3200, 1800)
    assert page.evaluate("video.paused && video.currentTime") == position
    press("aspect")
    frame(720, 405)
    press("exit")
    open_paused("tall")
    frame(202.5, 360)
    page.set_viewport_size({"width": 360, "height": 720})
    page.wait_for_function("player.clientHeight===720 && browserFrame.height===640")
    frame(360, 640, 0, 40)
    press("aspect")
    press("aspect")
    frame(90, 160)
    press("exit")

    page.reload()
    loc("#file").set_input_files(clips)
    open_paused("wide")
    expect(loc("#aspect")).to_contain_text("채움")
    frame(1280, 720)
    press("exit")
    open_paused("tall")
    frame(90, 160)
    press("exit")
    press("settings")
    press("general")
    press("reset")
    press("confirm")
    page.evaluate("back();back()")
    open_paused("wide")
    frame(360, 202.5)
    assert not errors, errors
    browser.close()
server.shutdown()
print("Four display modes, multi-touch, pan bounds and saved per-video settings passed.")
