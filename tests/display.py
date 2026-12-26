"""Check actual MP4 playback, speed holds, touch controls and per-video display settings."""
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
        if loc("[data-action=continue]").is_visible():
            press("continue")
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
    expect(loc(".card")).to_have_count(2)
    # A1. Neither an immediate close nor a failure before the first frame records playback.
    page.evaluate("playVideo(visibleFiles[0]);exitPlayer()")
    assert page.evaluate("visibleFiles[0].status===1 && !visibleFiles[0].seen && !state[visibleFiles[0].id]")
    for failure, action in [("NotAllowedError","파일 다시 선택"), ("NotReadableError","다시 시도"),
                            ("NotSupportedError","파일 정보"), ("UnknownError","다시 시도")]:
        page.evaluate("""name=>{
            video.play=()=>Promise.reject(new DOMException('',name));
            playVideo(visibleFiles[0]);
            delete video.play;
        }""", failure)
        expect(loc("#recover")).to_have_text(action)
        assert page.evaluate("current===null && visibleFiles[0].status===1 && !visibleFiles[0].seen")
        if failure == "NotSupportedError":
            loc("#recover").click()
            expect(loc("#panel")).to_contain_text("파일 정보")
        press("close")
    open_paused("wide")
    page.evaluate("seekTo(0)")
    assert page.evaluate("current.position===0 && current.status===2 && state[current.id].status===2")
    # A hold while paused should neither start playback nor trigger a side tap.
    paused_at = page.evaluate("video.currentTime")
    touch("touchStart", (90, 175))
    page.wait_for_timeout(650)
    touch("touchEnd")
    page.wait_for_timeout(350)
    assert page.evaluate("video.paused && video.currentTime") == paused_at
    press("speed")
    press("toggle")
    page.wait_for_function("!paused && video.playbackRate===1.25")
    for end in ["touchEnd", "touchCancel", "blur"]:
        touch("touchStart", (610, 170))
        page.wait_for_function("video.playbackRate===2")
        expect(loc("#fast")).to_be_visible()
        if end == "blur":
            page.evaluate("window.dispatchEvent(new Event('blur'))")
            touch("touchEnd")
        else:
            touch(end)
        assert page.evaluate("video.playbackRate===1.25 && !video.paused && video.currentTime<10")
        expect(loc("#fast")).to_be_hidden()
    page.evaluate("reveal()")
    press("toggle")
    page.wait_for_function("paused")
    position = page.evaluate("video.currentTime")
    # Scrub the actual MP4 on another playhead and verify two different frames.
    touch("touchStart", (120, 170))
    touch("touchMove", (260, 170))
    expect(loc("#scrubTime canvas")).to_be_visible()
    assert 5 < page.evaluate("probeFrame.currentTime") - position < 7
    page.evaluate("window.firstFrame=sceneCanvas.toDataURL()")
    touch("touchMove", (530, 170))
    page.wait_for_function("probeFrame.currentTime-video.currentTime>16 && firstFrame!==sceneCanvas.toDataURL()")
    assert page.evaluate("video.currentTime") == position
    touch("touchCancel")
    expect(loc("#scrubTime")).to_be_hidden()
    assert page.evaluate("probeFrame===null && video.currentTime") == position
    bar = loc("#seek").bounding_box()
    y = bar["y"] + bar["height"]/2
    touch("touchStart", (bar["x"]+20, y))
    touch("touchMove", (bar["x"]+bar["width"]*.70, y))
    expect(loc("#scrubTime canvas")).to_be_visible()
    page.wait_for_function("probeFrame.currentTime>20 && probeFrame.currentTime<22")
    assert page.evaluate("video.currentTime") == position
    touch("touchEnd")
    page.wait_for_function("video.currentTime>20 && video.currentTime<22")
    expect(loc("#scrubTime")).to_be_hidden()
    committed = page.evaluate("video.currentTime")
    touch("touchStart", (bar["x"]+bar["width"]*.70, y))
    touch("touchMove", (bar["x"]+bar["width"]*.20, y))
    expect(loc("#scrubTime canvas")).to_be_visible()
    touch("touchCancel")
    expect(loc("#scrubTime")).to_be_hidden()
    assert page.evaluate("video.currentTime") == committed
    page.evaluate("seekTo(1)")
    page.wait_for_function("video.currentTime===1 && !video.seeking")
    position = page.evaluate("video.currentTime")
    touch("touchStart", (110, 120))
    touch("touchMove", (110, 228))
    expect(loc("#levelMeter")).to_contain_text("밝기50%")
    touch("touchEnd")
    assert page.evaluate("brightness===.5 && video.volume===1")
    touch("touchStart", (580, 120))
    touch("touchMove", (580, 174))
    expect(loc("#levelMeter")).to_contain_text("음량75%")
    touch("touchEnd")
    assert page.evaluate("brightness===.5 && video.volume===.75")
    press("lock")
    pinch(50, 100)
    frame(640, 360, 40, 0)
    assert page.evaluate("video.paused && video.currentTime") == position
    press("unlock")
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
    assert page.evaluate("video.playbackRate") == 1
    assert page.evaluate("brightness===1 && !video.style.filter && !touchLocked")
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
    assert page.evaluate("video.playbackRate") == 1.25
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
    assert page.evaluate("video.playbackRate") == 1
    frame(360, 202.5)
    press("exit")
    # End a real file and check the next file starts at its beginning.
    page.evaluate("playVideo(visibleFiles[0],true,0)")
    page.wait_for_function("video.currentTime>0 && video.readyState>=2")
    page.evaluate("seekTo(video.duration-.35)")
    page.wait_for_function("index===1 && current.id===playlist[1] && !paused && video.currentTime>0 && video.currentTime<3")
    assert page.evaluate("state[playlist[0]].status===3 && state[playlist[0]].position===0")
    press("exit")
    press("settings")
    press("catalog")
    loc("#autoResume").check()
    loc("#autoNext").uncheck()
    page.evaluate("back();back();playVideo(visibleFiles[0],true,0)")
    page.wait_for_function("video.currentTime>0 && video.readyState>=2")
    page.evaluate("seekTo(video.duration-.35)")
    page.wait_for_function("video.ended && paused && current.position===0")
    assert page.evaluate("index===0 && current.id===playlist[0] && state[current.id].status===3")
    page.evaluate("seekTo(6)")
    assert page.evaluate("state[current.id].position===6 && state[current.id].status===2")
    press("exit")
    loc(".card .entry").first.tap()
    page.wait_for_function("started && !paused && video.currentTime>=6")
    expect(loc("#shade")).to_be_hidden()
    # Retry at the last real playhead. A failed restart must leave that progress untouched
    # while retrying from the requested start (zero).
    page.evaluate("video.currentTime=12;playbackError(new DOMException('','NotReadableError'))")
    loc("#recover").click()
    page.wait_for_function("started && !paused && video.currentTime>=12")
    page.evaluate("""exitPlayer();
        video.play=()=>Promise.reject(new DOMException('','NotReadableError'));
        playVideo(visibleFiles[0],true,0);
        delete video.play;""")
    expect(loc("#recover")).to_have_text("다시 시도")
    assert page.evaluate("visibleFiles[0].position>=12 && visibleFiles[0].status===2")
    loc("#recover").click()
    page.wait_for_function("!paused && video.currentTime>0 && video.currentTime<3")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Speed, gestures, display modes, auto resume and continuous playback passed.")
