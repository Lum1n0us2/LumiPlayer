"""H3 on Linux. Pass the previous version's extracted web/ directory as argv[1].

The benchmark exercises the two shipped web UIs with the same in-memory bridge.
It does not measure Android MediaStore access, Media3, or device startup.
"""
import argparse
import json
import os
import shutil
import statistics
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from playwright.sync_api import sync_playwright


class Handler(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


# Time from the first library batch until one rendered frame has completed.
# The same catalog of 20k videos and a cached placeholder is used on both sides.
INIT = """
window.Lumi={
  theme(){},
  initialize(){
    const sample=Array.from({length:20000},(_,i)=>({
      id:'m'+i, name:i===15437?'여행 Camera-15437.mp4':'Clip-'+i+'.mp4',
      path:'',folder:'',position:0,size:5000000000+i,modified:1000*(i+1),duration:10,thumb:'mark.svg?v=1'
    }));
    const next=()=>new Promise(resolve=>requestAnimationFrame(resolve));
    window.firstFrame=(async()=>{
      await next();
      const start=performance.now();
      for(let i=0;i<sample.length;i+=400)libraryPart(sample.slice(i,i+400),i===0);
      libraryLoaded(takeLibraryParts(),'full');
      await next();
      if(document.querySelector('#items .card')?.dataset.id!=='m19999')throw Error('first row missing');
      return performance.now()-start;
    })();
  }
};
"""
SEARCH = """
async()=>{
  const next=()=>new Promise(resolve=>requestAnimationFrame(resolve));
  document.querySelector('[data-action=search]').click();
  await next();
  const field=document.querySelector('#search');
  const start=performance.now();
  field.value='여행 cAmeRa-15437';
  field.dispatchEvent(new Event('input',{bubbles:true}));
  while(document.querySelector('#items .card')?.dataset.id!=='m15437'){
    if(performance.now()-start>8000)throw Error('search timed out');
    await next();
  }
  await next();
  const duration=performance.now()-start;
  if(document.querySelector('#heading b').textContent!=='1')throw Error('unexpected search results');
  document.querySelector('[data-action=close-search]').click();
  await next();
  return duration;
}
"""
SCROLL = """
async()=>{
  const next=()=>new Promise(resolve=>requestAnimationFrame(resolve));
  let maxRows=0;
  for(let i=1;i<=180;i++){
    const y=i*740;
    let tries=0;
    do {
      if(++tries>60)throw Error('scroll stalled at '+y);
      scrollTo(0,y);
      await next();
    } while(scrollY<y-1);
    maxRows=Math.max(maxRows,document.querySelector('#items').childElementCount);
  }
  await next();
  if(!document.elementsFromPoint(60,300).some(e=>e.classList.contains('card')))
    throw Error('empty viewport after long scroll');
  return maxRows;
}
"""


def renderer_status(browser, page):
    # Chromium can create spare renderers and a separate renderer for browser UI.
    # Locate this exact document's PID with a trace mark outside the timed work.
    session = browser.new_browser_cdp_session()
    pids = set()

    def collect(batch):
        pids.update(event["pid"] for event in batch["value"] if event.get("name") == "catalog-renderer")

    session.on("Tracing.dataCollected", collect)
    session.send("Tracing.start", {"categories": "blink.user_timing", "transferMode": "ReportEvents"})
    page.evaluate("performance.mark('catalog-renderer')")
    session.send("Tracing.end")
    for _ in range(200):
        if pids:
            break
        page.wait_for_timeout(10)
    assert len(pids) == 1, pids
    session.detach()
    return Path("/proc") / str(pids.pop()) / "status"


def run(chromium, root):
    server = ThreadingHTTPServer(("127.0.0.1", 0), partial(Handler, directory=str(root)))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    browser = chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    try:
        page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script(INIT)
        page.goto(f"http://127.0.0.1:{server.server_port}/")
        first = page.evaluate("window.firstFrame")
        response = page.evaluate(SEARCH)
        status = renderer_status(browser, page)
        memory = []
        stop = threading.Event()

        def sample():
            while not stop.is_set():
                line = next(line for line in status.read_text().splitlines() if line.startswith("VmRSS:"))
                memory.append(int(line.split()[1])/1024)
                stop.wait(.01)

        watcher = threading.Thread(target=sample)
        watcher.start()
        try:
            rows = page.evaluate(SCROLL)
        finally:
            stop.set()
            watcher.join()
        assert len(memory) > 50 and not errors, (errors, len(memory))
        return dict(first_ms=round(first, 2), search_ms=round(response, 2),
                    peak_renderer_MiB=round(max(memory), 2), max_live_rows=rows)
    finally:
        browser.close()
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    roots = {"baseline": args.baseline, "candidate": Path(__file__).resolve().parents[1] / "web"}
    for folder in roots.values():
        assert (folder / "index.html").is_file(), folder
    results = {k: [] for k in roots}
    with sync_playwright() as p:
        # Alternate run order. Every sample has a fresh browser, renderer and storage.
        for i in range(5):
            for name in list(roots)[::(-1 if i % 2 else 1)]:
                result = run(p.chromium, roots[name])
                results[name].append(result)
                print(i+1, name, result, flush=True)
    medians = {name: {key: statistics.median(run[key] for run in runs) for key in runs[0]}
               for name, runs in results.items()}
    passed = all(medians["candidate"][key] <= medians["baseline"][key]*1.1
                 for key in ["first_ms", "search_ms", "peak_renderer_MiB"])
    print("Medians", medians, "PASS" if passed else "HOLD")
    if args.output:
        args.output.write_text(json.dumps(dict(samples=results, medians=medians, passed=passed), indent=2))
    raise SystemExit(0 if passed else 1)
