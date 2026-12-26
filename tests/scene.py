"""G1–G3: timeline precision, decoded frame stepping, compositing and saved images."""
import json
import os
import shutil
import subprocess
import tempfile
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
url = f"http://127.0.0.1:{server.server_port}/"


def numbered_clip(name, rate, size):
    clip = Path(tmp) / (name + ".mp4")
    pattern = "select='not(mod(n,4))+gt(n,30)'," if name == "vfr" else ""
    subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                    f"testsrc2=duration=3:size={size}:rate={rate}",
                    "-vf", pattern + "drawtext=text='%{n}':x=12:y=8:fontsize=30:fontcolor=white",
                    "-fps_mode", "vfr", "-c:v", "libx264", str(clip)], check=True)
    frames = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_frames", "-of", "json",
                                                 "-show_entries", "frame=pts_time", str(clip)]))
    return clip, [float(frame["pts_time"]) for frame in frames["frames"]]


with tempfile.TemporaryDirectory() as tmp, sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    errors = []

    def new_page():
        page = browser.new_page(viewport={"width": 390, "height": 720}, has_touch=True)
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.set_default_timeout(4500)
        return page, page.locator, page.evaluate, page.wait_for_function

    def press(action):
        loc(f'[data-action="{action}"]:visible').first.tap()

    page, loc, run, wait = new_page()
    page.add_init_script("""
        window.calls=[];
        window.Lumi={
          initialize(){libraryLoaded([{id:'a',name:'test.mp4',path:'Movies/',duration:100,thumb:'mark.svg'}],'full')},
          theme(){},control(key,n){calls.push([key,n])},preview(){}
        };
    """)
    page.goto(url)
    run("nativeTrack('a',30000,false);tick(30,100,true)")
    expect(loc("#sceneTime")).to_have_text("00:30.000")
    press("frame-prev")
    press("frame-next")
    press("capture")
    assert run("calls") == [["frame", -1], ["frame", 1], ["capture", 0]]
    for w, h, scale in [(320, 568, 1), (480, 320, 1), (660, 308, 2), (260, 320, 2), (204, 168, 2)]:
        page.set_viewport_size({"width": w, "height": h})
        run("scale=>windowEnvironment(scale,false,0,0)", scale)
        page.wait_for_timeout(60)
        assert run("""()=>{
          const rects=[...controls.querySelectorAll('button,input')].filter(b=>b.offsetWidth)
            .map(b=>b.getBoundingClientRect());
          return rects.every((r,i)=>r.width>=48 && r.height>=48 && r.top>=0 && r.left>=0 &&
            r.bottom<=innerHeight && r.right<=innerWidth && rects.slice(i+1).every(s=>
              r.left>=s.right || r.right<=s.left || r.top>=s.bottom || r.bottom<=s.top));
        }"""), (w, h)
    press("player-more")
    expect(loc("[data-player-command=frame-prev]")).to_be_visible()
    loc("[data-player-command=info-scene]").click()
    assert run("calls.at(-1)") == ["info", 0]

    page.set_viewport_size({"width": 390, "height": 720})
    run("windowEnvironment(1,false,0,0); tick(30,100,false);prefs.hideDelay=2;reveal(); calls.length=0")
    expect(loc("#sceneTools")).to_be_hidden()
    cdp = page.context.new_cdp_session(page)
    bar = loc("#seek").bounding_box()
    y = bar["y"] + bar["height"]/2

    def touch(event, x=0, rise=0):
        points = [{"x": bar["x"] + bar["width"] * x, "y": y-rise}] if event in ("touchStart", "touchMove") else []
        cdp.send("Input.dispatchTouchEvent", {"type": event, "touchPoints": points})

    touch("touchStart", .5)
    touch("touchMove", .5, 50)
    touch("touchMove", .7, 50)
    expect(loc("#seekPrecision")).to_contain_text("1/4")
    wait("Math.abs(+seek.value - 55) < .01")
    touch("touchMove", .7, 90)
    touch("touchMove", .9, 90)
    expect(loc("#seekPrecision")).to_contain_text("1/10")
    wait("Math.abs(+seek.value - 57) < .01")
    page.wait_for_timeout(2200)
    assert run("dragging && !controls.classList.contains('off') && playhead===30 && calls.length===0")
    touch("touchCancel")
    assert run("!barDrag && !dragging && +seek.value===30 && calls.length===0")
    touch("touchStart", .3)
    touch("touchMove", .3, 135)
    touch("touchMove", .6, 135)
    expect(loc("#seekPrecision")).to_contain_text("1/100")
    touch("touchEnd")
    expect(loc("#seekPrecision")).to_be_hidden()
    assert run("calls.length===1 && calls[0][0]==='seek' && Math.abs(calls[0][1]-30300)<3"), run("calls")
    page.close()

    clips = [numbered_clip(str(rate), rate, "180x320" if rate == 30 else "320x180") for rate in (24, 30, 60)]
    clips.append(numbered_clip("vfr", 60, "320x180"))
    page, loc, run, wait = new_page()
    page.route("**/demo/library.json", lambda r: r.fulfill(json=[]))
    page.goto(url)
    loc("#file").set_input_files([str(clip) for clip, _ in clips])
    expect(loc(".card")).to_have_count(4)
    for clip, frames in clips:
        run("name=>playVideo(videos.find(v=>v.name===name),true)", clip.name)
        wait("!paused && video.readyState>=2")
        at = 7 if clip.stem == "vfr" else 1
        run("t=>{video.pause();seekTo(t)}", frames[at]+.001)
        wait("paused && !video.seeking")
        for direction in [1, 1, -1, -1, -1, 1]:
            press("frame-prev" if direction < 0 else "frame-next")
            wait("!stepProbe && !video.seeking")
            at += direction
            actual = run("displayedTime(video)")
            assert abs(actual-frames[at]) < .00001, (clip.name, actual, frames[at], run("scrubTime.textContent"))
        # Compare every pixel with a fresh draw of the decoded video, without the controls.
        press("capture")
        assert run("""()=>{
          const image=document.createElement('canvas');
          image.width=video.videoWidth;image.height=video.videoHeight;
          image.getContext('2d').drawImage(video,0,0);
          return image.toDataURL()===document.querySelector('#capturedFrame').toDataURL();
        }"""), clip.name
        with page.expect_download() as downloaded:
            loc("#saveScene").click()
        assert downloaded.value.path().read_bytes().startswith(b"\x89PNG")
        expect(loc("#capturedFrame")).to_have_count(0)
        run("exitPlayer()")

    run("playPrivate(videos[0])")
    wait("!paused && video.readyState>=2")
    run("video.pause()")
    press("capture")
    expect(loc("#panel")).to_contain_text("재생을 마친 뒤에도 남습니다")
    click_cancel = loc("#panel .confirm [data-action=close]")
    click_cancel.click()
    expect(loc("#capturedFrame")).to_have_count(0)
    run("Object.defineProperty(video,'mediaKeys',{configurable:true,value:{}})")
    press("capture")
    expect(loc("#scrubTime")).to_contain_text("보호된 영상")
    expect(loc("#capturedFrame")).to_have_count(0)
    run("delete video.mediaKeys")
    press("capture")
    run("()=>{document.querySelector('#capturedFrame').toBlob=callback=>callback(null)}")
    loc("#saveScene").click()
    expect(loc("#scrubTime")).to_contain_text("저장할 수 없습니다")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Fine seeking, frame PTS (24, 30, 60, VFR), clean landscape/portrait PNG and capture guards passed.")
