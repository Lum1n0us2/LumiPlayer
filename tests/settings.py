"""Mobile settings navigation, theme and visibility checks for the shared UI."""
import os
import shutil
import threading
from pathlib import Path
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1] / "web"
server = ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=str(root)))
threading.Thread(target=server.serve_forever, daemon=True).start()
with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM") or shutil.which("chromium"))
    page = browser.new_page(viewport={"width": 360, "height": 740}, has_touch=True)
    page.set_default_timeout(4000)
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("""
        const sample = [
          ['a','Normal.mp4','Movies/',false],
          ['b','.Hidden.mp4','Movies/',false],
          ['c','Private.mp4','DCIM/.secret/Day/',false],
          ['d','Marked.mp4','Downloads/Nested/',true],
          ['e','.Both.mp4','Downloads/',true]
        ].map(([id,name,path,nomedia])=>({id,name,path,nomedia,favorite:true,
                seen:id==='b'?500:0,position:id==='b'?8:0,duration:20,thumb:'mark.svg?v=1'}));
        window.Lumi={
          initialize(){libraryLoaded(sample,'full')}, theme(){},
          readSettings(){return localStorage.getItem('native') || '{}'},
          saveSettings(theme,nomedia,showHidden,backgroundAudio,autoResume,autoNext,hideDelay,resumeAfterInterruption){
              localStorage.setItem('native',JSON.stringify({theme,nomedia,showHidden,backgroundAudio,autoResume,autoNext,hideDelay,resumeAfterInterruption}));
          },
          updateSettings(clear){if(!clear)localStorage.removeItem('native')}
        };
        if(localStorage.getItem('trial'))window.Lumi.trial=()=>{
            const native=JSON.parse(Lumi.readSettings());
            Object.assign(native,{theme:3,autoResume:true,autoNext:false,hideDelay:10,
                defaultSpeed:1.75,seekSeconds:30,holdAction:'seek'});
            localStorage.setItem('native',JSON.stringify(native));
            trialChanged();
        };
    """)
    page.goto(f"http://127.0.0.1:{server.server_port}/")
    loc = page.locator

    def click(action):
        loc(f'[data-action="{action}"]:visible').first.click()

    def ids():
        return loc(".card").evaluate_all("cards=>cards.map(c=>c.dataset.id).sort().join('')")

    def back():
        page.keyboard.press("Escape")

    def settings(section):
        click("settings")
        expect(loc("#settingsRoot .setting")).to_have_text(["일반", "목록", "재생 및 제스처", "개인정보 보호와 백업"])
        click(section)

    expect(loc(".folder")).to_have_count(1)
    expect(loc("#hero")).to_have_count(0)
    settings("general")
    expect(loc("#settingsPage h2")).to_have_text("일반")
    expect(loc("#currentDelay")).to_have_text("3초")
    click("choose-delay")
    expect(loc(".delays button")).to_have_text(["2초","3초","5초","10초","계속 표시"])
    loc(".delays button").last.click()
    expect(loc("#currentDelay")).to_have_text("계속 표시")
    assert page.evaluate("JSON.parse(Lumi.readSettings()).hideDelay === 0")
    expect(loc("#settingsGeneral #thumbCache")).to_be_hidden()
    expect(loc("#settingsGeneral .setting").first).to_contain_text("테마")
    click("choose-theme")
    expect(loc("#panel")).to_be_visible()
    expect(loc(".themes button")).to_have_text(["시스템 설정", "라이트", "다크", "OLED 블랙"])
    back()
    expect(loc("#settingsGeneral")).to_be_visible()
    expect(loc("#currentTheme")).to_have_text("시스템 설정")
    click("choose-theme")
    loc(".themes button").nth(2).click()
    expect(loc("#shade")).to_be_hidden()
    expect(loc("#currentTheme")).to_have_text("다크")
    expect(loc("html")).to_have_class("dark")
    click("back")
    click("catalog")
    expect(loc("#settingsPage h2")).to_have_text("목록")
    expect(loc("#nomedia")).to_be_checked()
    expect(loc("#showHidden")).not_to_be_checked()
    expect(loc("#settingsCatalog > *")).to_have_count(9)
    assert loc("#settingsCatalog input").evaluate_all("inputs=>inputs.map(i=>i.id)") == [
        "nomedia", "showHidden", "showBanner", "autoResume", "autoNext", "backgroundAudio", "resumeAfterInterruption"
    ]
    expect(loc("#backgroundAudio")).not_to_be_checked()
    expect(loc("#resumeAfterInterruption")).not_to_be_checked()
    expect(loc("#autoResume")).not_to_be_checked()
    expect(loc("#autoNext")).to_be_checked()
    loc("#autoResume").check()
    loc("#autoNext").uncheck()
    assert page.evaluate("JSON.parse(Lumi.readSettings()).autoResume && !JSON.parse(Lumi.readSettings()).autoNext")
    loc("#backgroundAudio").check()
    loc("#resumeAfterInterruption").check()
    assert page.evaluate("JSON.parse(Lumi.readSettings()).resumeAfterInterruption")
    assert page.evaluate("JSON.parse(Lumi.readSettings()).backgroundAudio")
    loc("#settingsCatalog label:has(#showHidden)").tap()
    expect(loc("#showHidden")).to_be_checked()
    back()
    expect(loc("#settingsRoot")).to_be_visible()
    back()
    expect(loc("#hero")).to_have_count(1)
    loc("nav button").nth(1).click()
    assert ids() == "abc"
    settings("catalog")
    loc("#nomedia").uncheck()
    back()
    back()
    assert ids() == "abcde"
    page.reload()
    expect(loc("html")).to_have_class("dark")
    settings("catalog")
    expect(loc("#nomedia")).not_to_be_checked()
    expect(loc("#showHidden")).to_be_checked()
    expect(loc("#backgroundAudio")).to_be_checked()
    expect(loc("#resumeAfterInterruption")).to_be_checked()
    expect(loc("#autoResume")).to_be_checked()
    expect(loc("#autoNext")).not_to_be_checked()
    loc("#showHidden").uncheck()
    back()
    back()
    loc("nav button").nth(2).click()
    assert ids() == "ad"
    click("search")
    loc("#search").fill("Private")
    expect(loc(".empty")).to_be_visible()
    click("close-search")
    settings("general")
    expect(loc("#currentDelay")).to_have_text("계속 표시")
    click("reset")
    click("confirm")
    expect(loc("#currentDelay")).to_have_text("3초")
    expect(loc("#currentTheme")).to_have_text("시스템 설정")
    back()
    click("catalog")
    expect(loc("#nomedia")).to_be_checked()
    expect(loc("#showHidden")).not_to_be_checked()
    expect(loc("#autoResume")).not_to_be_checked()
    expect(loc("#autoNext")).to_be_checked()
    expect(loc("#backgroundAudio")).not_to_be_checked()
    expect(loc("#resumeAfterInterruption")).not_to_be_checked()
    back()
    back()
    assert ids() == "a"
    expect(loc("#hero")).to_have_count(0)
    for w,h in [(320,568),(360,740),(740,360),(1280,800)]:
        page.set_viewport_size({"width":w,"height":h})
        settings("general")
        click("choose-theme")
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth && $('#panel').scrollWidth<=$('#panel').clientWidth")
        back()
        back()
        click("catalog")
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        back()
        back()
    # The old and browser-only screens must still work without the trial bridge.
    expect(loc("#trialScreens")).to_have_count(0)
    page.evaluate("localStorage.setItem('trial','true')")
    page.reload()
    click("settings")
    loc("#trialScreens").click()
    expect(loc("html")).to_have_class("dark oled")
    click("catalog")
    expect(loc("#autoResume")).to_be_checked()
    expect(loc("#autoNext")).not_to_be_checked()
    loc("#backgroundAudio").check()
    back()
    click("gestures")
    expect(loc("#seekSeconds")).to_have_value("30")
    expect(loc("#defaultSpeed")).to_have_value("1.75")
    expect(loc("#holdAction")).to_have_value("seek")
    back()
    click("general")
    expect(loc("#currentDelay")).to_have_text("10초")
    assert page.evaluate("JSON.parse(Lumi.readSettings()).autoResume && !JSON.parse(Lumi.readSettings()).autoNext")
    assert not errors, errors
    browser.close()
server.shutdown()
print("Settings, theme, navigation and filter combinations passed.")
