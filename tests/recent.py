"""E2. Dismiss a banner, replay from its original offset, then delete just one viewing."""
import os
import shutil
import threading
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

root = Path(__file__).resolve().parents[1] / 'web'
server = ThreadingHTTPServer(('127.0.0.1', 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
url = f'http://127.0.0.1:{server.server_port}/'

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv('CHROMIUM') or shutil.which('chromium'))
    page = browser.new_page(viewport={'width': 360, 'height': 780}, has_touch=True)
    page.set_default_timeout(4000)
    errors = []
    page.on('pageerror', lambda error: errors.append(error.stack))
    page.add_init_script("""
        window.saved=()=>JSON.parse(localStorage.nativeHistory);
        window.sample=id=>({id,name:id+'.mp4',path:'Videos/',duration:900,thumb:'mark.svg?v=1'});
        if(!localStorage.nativeHistory) {
          localStorage['video-state']=JSON.stringify({first:{favorite:true}});
          localStorage.nativeHistory=JSON.stringify({
            first:{position:12.345,status:2,seen:400},
            other:{position:5,status:2,seen:300},
            watched:{position:0,status:3,seen:200},
            hidden:{position:60,status:2,seen:500}
          });
        }
        window.Lumi={
          theme(){},control(){},
          initialize(){libraryLoaded(['first','other','watched','new'].map(sample)
            .concat({...sample('hidden'),path:'.Hidden/'}),'full')},
          readHistory(){return localStorage.nativeHistory},
          play(id,ms){window.request=[id,ms];nativeTrack(id,ms,false)},
          clearHistory(id){
            const records=saved();
            delete records[id];
            localStorage.nativeHistory=JSON.stringify(records);
            return true;
          },
          updateSettings(clear){if(clear)localStorage.nativeHistory='{}'}
        };
    """)
    page.goto(url)
    loc, run = page.locator, page.evaluate

    def catalog():
        loc('[data-action=settings]').tap()
        loc('[data-action=catalog]').tap()

    expect(loc('#hero h1')).to_have_text('first')
    original = run('saved()')
    loc('#hero [data-action=dismiss-banner]').tap()
    expect(loc('#hero h1')).to_have_text('other')
    page.reload()
    expect(loc('#hero h1')).to_have_text('other')
    assert run('saved()') == original
    assert run("byId('first').position===12.345 && byId('first').favorite")

    # A canceled or failed start keeps the dismissal. Confirmed output at the
    # same position counts as a new viewing and re-enables this item alone.
    loc('nav [data-i="1"]').tap()
    loc('.card[data-id=first] .entry').tap()
    assert run('request') == ['first', 12345]
    run('exitPlayer(true)')
    expect(loc('#hero h1')).to_have_text('other')
    loc('.card[data-id=first] .entry').tap()
    run("""localStorage.nativeHistory=JSON.stringify({...saved(),first:{position:12.345,status:2,seen:600}});
           nativeHistory('first',12.345,600,2);exitPlayer(true)""")
    page.reload()
    expect(loc('#hero h1')).to_have_text('first')
    loc('#hero [data-action=recent]').tap()
    expect(loc('.recentList li')).to_have_count(3)
    expect(loc('.recentList [data-id=watched]')).to_contain_text('시청 완료')
    loc('.recentList [data-id=first] [data-action=forget]').tap()
    loc('.confirm [data-action=recent]').tap()
    assert run("byId('first').position===12.345")
    page.keyboard.press('Escape')

    catalog()
    expect(loc('#showBanner')).to_be_checked()
    loc('#showBanner').uncheck()
    page.reload()
    expect(loc('#hero')).to_have_count(0)
    catalog()
    expect(loc('#showBanner')).not_to_be_checked()
    loc('#settingsCatalog [data-action=recent]').tap()
    loc('.recentList [data-id=first] [data-action=recent-play]').tap()
    assert run('request') == ['first', 12345]
    run('exitPlayer(true)')
    expect(loc('#library')).to_be_visible()
    expect(loc('#hero')).to_have_count(0)
    catalog()
    loc('#settingsCatalog [data-action=recent]').tap()
    loc('.recentList [data-id=first] [data-action=forget]').tap()
    loc('[data-action=forget-confirm]').tap()
    expect(loc('.recentList li')).to_have_count(2)
    page.reload()
    del original['first']
    assert run('saved()') == original
    assert run("byId('first').favorite && !byId('first').seen && !byId('first').position && byId('first').status===1")
    run("updateSettings('reset')")
    expect(loc('#hero h1')).to_have_text('other')
    assert run('saved()') == original

    # Large histories stay navigable. Excluded folders and hidden files do not leak into the dialog.
    run("""excluded.add('Private/');
      libraryLoaded(Array.from({length:80},(_,i)=>({...sample('video'+i),
        seen:1000+i,position:6,path:i===79?'Private/':'Videos/'})),'full')""")
    loc('#hero [data-action=recent]').tap()
    expect(loc('.recentList li')).to_have_count(72)
    expect(loc('.recentList [data-id=video79]')).to_have_count(0)
    loc('.recentPages button').last.tap()
    expect(loc('.recentList li')).to_have_count(7)
    page.keyboard.press('Escape')
    # Verify banner geometry in a narrow tablet pane and with doubled text.
    page.set_viewport_size({'width': 1080, 'height': 900})
    for width in [360, 280]:
        assert run("""width=>{
          const banner=$('#banner');
          banner.style.width=width+'px';
          renderHero();
          for(const node of banner.querySelectorAll('button, .eyebrow, h1, .progress'))
            node.style.fontSize=2*parseFloat(getComputedStyle(node).fontSize)+'px';
          const bounds=[...banner.querySelectorAll('button')].map(b=>b.getBoundingClientRect());
          const area=banner.getBoundingClientRect();
          return bounds.length===5 && bounds.every((b,i)=>b.width>=48 && b.height>=48 &&
            b.left>=area.left && b.right<=area.right && b.bottom<=area.bottom &&
            bounds.slice(i+1).every(c=>c.left>=b.right || c.right<=b.left || c.top>=b.bottom || c.bottom<=b.top));
        }""", width)
    assert not errors, errors

    # Plain browser preview keeps the dismissal even when a favorite is toggled.
    preview = browser.new_page(viewport={'width': 320, 'height': 700})
    preview.on('pageerror', lambda error: errors.append(error.stack))
    preview.route('**/demo/library.json', lambda route: route.fulfill(json=[
        dict(id='demo', name='여행.mp4', path='Movies/', thumb='mark.svg', position=8, duration=25, seen=99)
    ]))
    preview.goto(url)
    preview.locator('#hero [data-action=dismiss-banner]').click()
    preview.evaluate("toggleFavorite(byId('demo'))")
    preview.reload()
    expect(preview.locator('.folder')).to_have_count(1)
    expect(preview.locator('#hero')).to_have_count(0)
    assert preview.evaluate("byId('demo').favorite && byId('demo').position===8")
    preview.evaluate("Object.assign(byId('demo'),{seen:100});save(byId('demo'));render()")
    expect(preview.locator('#hero h1')).to_have_text('여행')
    preview.locator('#hero [data-action=recent]').click()
    preview.locator('.recentList [data-action=forget]').click()
    preview.locator('[data-action=forget-confirm]').click()
    preview.reload()
    expect(preview.locator('.folder')).to_have_count(1)
    assert preview.evaluate("byId('demo').favorite && !byId('demo').position && !byId('demo').seen")
    assert not errors, errors
    browser.close()
server.shutdown()
print('E2 dismissal, playback, individual deletion, favorites, recent pagination and 48px controls passed.')
