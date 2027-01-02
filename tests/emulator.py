"""Uses the installed app on an emulator: taps what is on the screen, and looks at what happens.

The pages come from this file, through 10.0.2.2, the address under which an emulator sees its host.
"""
import http.server
import os
import re
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

APP = 'io.github.retrothenoobie.tidelight'
SITE = 'http://10.0.2.2:8765'
SHOTS = 'dist/shots'
SCREEN = 640  # its height; the emulator of the tests is a small phone
FILE = b'tide table\n' * 500
BIG = bytes(range(256)) * 4 * 12 * 1024  # 12 MB
ranges = []
slow = 0.02
requests = []
tides = 0
uploads = []


def page(title, body):
    return ('<!doctype html><meta name=viewport content="width=device-width"><title>%s</title>'
            '<body style="font:22px sans-serif;margin:24px"><h1>%s</h1>%s' % (title, title, body)).encode()


BUTTON = '<p><button style="font-size:24px;padding:16px" onclick="%s">%s</button>'
PAGES = {
    '/one': page('Harbour page', '<p>High tide at noon.<p><a href="/two">Go to the lighthouse</a>'
                 '<img src="http://ad.doubleclick.net/x.png"><img src="/pixel?host=self">'),
    '/two': page('Lighthouse page', '<p>The light is on.<p><a target=_blank href="/three">Open the new window</a>'),
    '/three': page('Third page', '<p>Opened by another.'),
    '/leave': page('Leaving page', '<p><a href="intent://x/#Intent;scheme=nothing;end">Leave now</a>'),
    '/place': page('Place page', BUTTON % ("navigator.geolocation.getCurrentPosition(()=>{document.title='Place given'},"
                                           "()=>{document.title='Place refused'})", 'Ask place')),
    '/camera': page('Camera page', BUTTON % ("try{navigator.mediaDevices.getUserMedia({video:true}).then(()=>{document.title='Camera given'},"
                                             "()=>{document.title='Camera refused'})}catch(e){document.title='Camera refused'}", 'Ask camera')),
    '/full': page('Film page', '<div id=f style="background:#246;color:#fff;font-size:40px">The film</div>'
                  + BUTTON % ("document.getElementById('f').requestFullscreen()", 'Play large')),
    '/upload': page('Upload page', '<form method=post enctype=multipart/form-data><input type=file name=f style="font-size:22px"'
                    ' onchange="this.form.submit()"></form>'),
    '/ads': page('Advert page', '<p class="tide-advert">Buy a boat now</p><p id=later></p><p>Calm sea today.'
                 '<img src="/tracker/t.png?x=1"><script>setTimeout(function(){var p=document.createElement("p");p.className="late-advert";'
                 'p.textContent="Buy an anchor";document.body.appendChild(p)},900)</script>'),
    '/sign': page('Sign page', '<p>Please sign in<input type=password>'),
    '/typed': page('Typing page', '<p>Write here<p><input style="font-size:24px" placeholder="Your note">'),
    '/probe': page('Probe page', '<p>Looking<script>document.title="Cores "+navigator.hardwareConcurrency+" gpc "+navigator.globalPrivacyControl'
                   '+" motion "+(typeof DeviceMotionEvent)</script>'),
    '/links': page('Links page', '<p><a href="/two?utm_source=tide&a=1">Follow the tide</a>'),
    '/login': page('Login page', '<form action="/in"><input name=mail placeholder=Mail><p><input name=pw type=password placeholder=Word>'
                   '<p><button>Go in</button></form><script>setInterval(()=>{let p=document.querySelector("[name=pw]").value;'
                   'document.title="Login has "+(p?p.length:"nothing")},300)</script>'),
    '/leaky': page('Leaky page', '<form action="http://10.0.2.2:8765/in"><input name=mail><p><input name=pw type=password></form>'
                   '<script>setInterval(()=>document.title="Leaky has "+(document.querySelector("[name=pw]").value||"nothing"),300)</script>'),
    '/in': page('Inside page', '<p>Signed in.'),
    '/stamp': page('Stamp page', '<script>document.title="Stamp "+(document.cookie.match(/who=([a-z]+)/)||["","of nobody"])[1];'
                   'if(location.search)document.cookie="who="+location.search.slice(1)+";max-age=9999"</script>'),
    '/files': page('Files page', '<p><a href="/tides.bin">Get the file</a><p><a href="/moved">Get the big one</a><p><a href="/gone.bin">Get the lost one</a>'
                  '<p><a href="#" onclick="var a=document.createElement(\'a\');a.href=window.URL.createObjectURL(new Blob([\'made here\'],{type:\'text/plain\'}));'
                  'a.download=\'made.txt\';document.body.appendChild(a);a.click();return false">Get the made one</a>'),
    '/secret': page('Secretpage', '<script>document.cookie="secretmark=1;max-age=99999";localStorage.secretmark="secretmark"</script>'),
}


class Handler(http.server.BaseHTTPRequestHandler):
    def answer(self, body, kind='text/html; charset=utf-8', extra=()):
        self.send_response(200)
        for name, value in (('Content-Type', kind), ('Content-Length', str(len(body))), *extra):
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        global tides
        requests.append((self.server.server_port, self.path, self.headers.get('User-Agent', '')))
        if self.path == '/tide-table':
            tides += 1
            self.answer(page('Tide table', '<p>Updated %d times<p>Same as ever<p><a href="/two?token=hush">The lighthouse</a><script>'
                             'document.title="Scripted"</script>' % tides))
        elif self.path == '/gone.bin' and not any(r[1] == '/gone.bin' for r in requests[:-1]):
            self.answer(FILE, 'application/octet-stream', [('Content-Disposition', 'attachment')])
        elif self.path == '/moved':
            self.send_response(302)
            self.send_header('Location', '/big.bin?key=1')
            self.send_header('Content-Length', '0')
            self.end_headers()
        elif self.path == '/big.bin?key=1':
            self.big()
        elif self.path == '/tides.bin':
            self.answer(FILE, 'application/octet-stream', [('Content-Disposition', 'attachment; filename="tides.bin"')])
        elif self.path.split('?')[0] in PAGES:
            self.answer(PAGES[self.path.split('?')[0]])
        else:
            self.send_error(404)

    def big(self):
        """A large file, slowly, and in parts."""
        asked = re.match(r'bytes=(\d+)-(\d*)', self.headers.get('Range', ''))
        first = int(asked[1]) if asked else 0
        last = int(asked[2]) if asked and asked[2] else len(BIG) - 1
        ranges.append((first, last, self.headers.get('If-Range')))
        self.send_response(206 if asked else 200)
        self.send_header('ETag', '"big-1"')
        self.send_header('Content-Type', 'application/octet-stream')
        self.send_header('Content-Disposition', "attachment; filename*=UTF-8''big%20tide.bin")
        self.send_header('Content-Length', str(last - first + 1))
        if asked:
            self.send_header('Content-Range', 'bytes %d-%d/%d' % (first, last, len(BIG)))
        self.end_headers()
        try:
            for at in range(first, last + 1, 32768):
                self.wfile.write(BIG[at:min(at + 32768, last + 1)])
                time.sleep(slow)
        except OSError:
            pass

    def do_POST(self):
        uploads.append(self.rfile.read(int(self.headers['Content-Length'])))
        self.answer(page('Upload arrived', ''))

    def log_message(self, *args):
        pass


def serve(port, tls=False):
    server = http.server.ThreadingHTTPServer(('', port), Handler)
    if tls:
        folder = tempfile.mkdtemp()
        key, cert = folder + '/k.pem', folder + '/c.pem'
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '2', '-subj', '/CN=10.0.2.2',
                        '-addext', 'subjectAltName=IP:10.0.2.2', '-keyout', key, '-out', cert], check=True, capture_output=True)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=server.serve_forever, daemon=True).start()


def adb(*args, check=True, raw=False):
    done = subprocess.run(['adb', *args], capture_output=True, timeout=120)
    if check and done.returncode:
        raise RuntimeError('adb %s: %s%s' % (' '.join(args), done.stdout.decode(), done.stderr.decode()))
    return done.stdout if raw else done.stdout.decode(errors='replace')


def shell(command, check=False):
    return adb('shell', command, check=check)


def screen():
    """What is on the screen: a list of (text, name, class, middle x, middle y)."""
    for _ in range(5):
        shell('rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml')
        text = adb('exec-out', 'cat /sdcard/ui.xml', check=False)
        if '<hierarchy' in text:
            items = []
            for node in ET.fromstring(text[text.index('<hierarchy'):]).iter('node'):
                a, b, c, d = map(int, re.findall(r'-?\d+', node.get('bounds')))
                items.append((node.get('text'), node.get('content-desc'), node.get('class'), (a + c) // 2, (b + d) // 2))
            # Under a panel Android goes on telling the page and its bar, whose last button is the menu. Nobody sees them.
            bar = max([i for i, item in enumerate(items) if item[1] == 'Menu'], default=-1)
            return items[bar + 1:] if any(item[1] in ('Close', 'Close menu', 'Clear text') for item in items[bar + 1:]) else items
        time.sleep(1)
    raise RuntimeError('The screen could not be read')


def find(what, items):
    for exact in (True, False):
        for item in items:
            for text in item[:2]:
                if text and (text == what if exact else what.lower() in text.lower()):
                    return item
    return None


def wait(what, seconds=30):
    end = time.time() + seconds
    nudge = time.time() + 7
    while True:
        items = screen()
        # Android's own message about a slow emulator is not about this app.
        if not find('Tidelight', items) and find("isn't responding", items) and find('Wait', items):
            tap_at(find('Wait', items))
            continue
        item = find(what, items)
        if item:
            return item
        names = {i[1] for i in items}
        if time.time() > nudge and {'Menu', 'Reload'} <= names and not {'Close', 'Close menu', 'Clear text'} & names:
            # Android sometimes goes on telling the texts of the page before. Covering the page wakes it up.
            # Back only when the menu is there, or it would leave the page or the app.
            nudge = time.time() + 7
            tap_at(find('Menu', items))
            if 'Close menu' in {i[1] for i in screen()}:
                back()
            continue
        if time.time() > end:
            shot('failed')
            print(shell("logcat -d -b events -b system | grep %s | grep -E 'am_|wm_|has died|Killing|Force' | tail -25" % APP), flush=True)
            raise AssertionError('"%s" is not on the screen, but: %s' % (what, [t for i in items for t in i[:2] if t]))
        time.sleep(0.5)


def absent(what):
    items = screen()
    assert not find(what, items), '"%s" is on the screen' % what


def tap_at(item):
    shell('input tap %d %d' % item[3:])
    time.sleep(0.7)


def tap(what, seconds=30):
    tap_at(wait(what, seconds))


def shot(name):
    os.makedirs(SHOTS, exist_ok=True)
    with open('%s/%02d-%s.png' % (SHOTS, len(os.listdir(SHOTS)) + 1, name), 'wb') as f:
        f.write(adb('exec-out', 'screencap', '-p', raw=True))


def light_pixel():
    """Whether the middle of the screen is light. The raw picture has width, height and other numbers first."""
    raw = adb('exec-out', 'screencap', raw=True)
    width, height = int.from_bytes(raw[:4], 'little'), int.from_bytes(raw[4:8], 'little')
    start = len(raw) - width * height * 4 + (height // 2 * width + width // 2) * 4
    return min(raw[start:start + 3]) > 200


def address_bar():
    """The written address, as the middle of the whole field can be the key of the vault."""
    items = screen()
    for i, item in enumerate(items[:-1]):
        if (item[1] or '').startswith('Address: '):
            return next((each for each in items[i + 1:i + 4] if each[0]), item)
    return find('Search or address', items) or wait('Search or address')


def type_address(text):
    tap_at(address_bar())
    for _ in range(4):
        time.sleep(1)
        items = screen()
        if find('Clear text', items):
            break
        # The tap came while a panel was still closing.
        print('   taps the address again', flush=True)
        tap_at(address_bar())
    wait('Clear text')
    shell("input text '%s'" % text.replace(' ', '%s'))
    time.sleep(0.5)
    shell('input keyevent ENTER')


def visit(path, title):
    type_address(path if '://' in path else SITE + path)
    wait(title)


def menu(entry):
    tap('Menu')
    tap(entry)


def settings(entry):
    """Opens an entry of the settings by its whole name, as headings may hold the same word."""
    menu('Settings')
    for _ in range(9):
        items = [i for i in screen() if i[0] == entry and i[4] < SCREEN - 20]
        if items:
            time.sleep(0.5)
            tap_at(([i for i in screen() if i[0] == entry] or items)[0])
            return
        swipe_up()
    raise AssertionError(entry + ' is not in the settings')


def swipe_up():
    width, height = map(int, re.findall(r'(\d+)x(\d+)', shell('wm size'))[-1])
    shell('input swipe %d %d %d %d 300' % (width // 2, height * 3 // 4, width // 2, height // 4))
    time.sleep(1)


def wait_title(text):
    # The list tells the titles of the moment it was opened, so it is opened again until the page has come.
    for _ in range(8):
        tap('tab open' if find('1 tab open', screen()) else 'tabs open')
        wait('More for tabs')
        there = find(text, screen())
        tap('Close')
        if there:
            return
        time.sleep(1.5)
    raise AssertionError('No tab has the title "%s"' % text)


def close_panels():
    """The page under a panel stays in the list of Android, so the sign is that nothing has a button to close it."""
    for _ in range(10):
        items = screen()
        names = {i[1] for i in items}
        if 'Close' in names:
            # Not with Back: when the list is late, that would leave the app.
            tap_at([i for i in items if i[1] == 'Close'][-1])
        elif 'Menu' in names and 'Close menu' not in names:
            return
        elif not find('Tidelight', items) and APP not in shell('dumpsys activity activities | grep -m1 ResumedActivity'):
            start()
        else:
            back()
    raise AssertionError('The page does not come back')


def toast_or(text):
    # Messages of Android vanish and are not in the picture of the screen, so the list tells.
    time.sleep(3)
    return wait(text)


def scroll_to(what, up=False):
    for _ in range(8):
        found = find(what, screen())
        if found and found[4] < SCREEN - 20:
            return
        swipe_down() if up else swipe_up()
    raise AssertionError(what + ' is nowhere in the list')


def swipe_down():
    width, height = map(int, re.findall(r'(\d+)x(\d+)', shell('wm size'))[-1])
    shell('input swipe %d %d %d %d 300' % (width // 2, height // 4, width // 2, height * 3 // 4))
    time.sleep(1)


def back():
    shell('input keyevent BACK')
    time.sleep(0.8)


def start():
    adb('shell', 'am', 'start', '-W', '-n', APP + '/.BrowserActivity')


def alive():
    return shell('pidof ' + APP).strip()


def step(name):
    print('--', name, flush=True)


def install(apk, *more):
    serve(8765)
    serve(8443, tls=True)
    print('Android API', api(), shell('dumpsys package com.google.android.webview com.android.webview | grep versionName').strip())
    for scale in ('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale'):
        shell('settings put global %s 0' % scale)
    adb('uninstall', APP, check=False)
    adb('install', *more, apk)
    adb('logcat', '-c')


def api():
    return int(shell('getprop ro.build.version.sdk'))


def fresh(apk):
    install(apk)
    start()
    wait('Tap the bar below')


def hold(what):
    x, y = wait(what)[3:]
    shell('input swipe %d %d %d %d 900' % (x, y, x, y))
    time.sleep(0.7)


def confirm(what):
    """The buttons of a message: old versions of Android write them large."""
    tap(what.upper() if any(item[0] == what.upper() for item in screen()) else what)


def basics(apk):
    install(apk)

    step('starts with an empty tab')
    start()
    wait('Tap the bar below')
    shot('empty-tab')

    step('opens a page and marks http as not secure')
    visit('/one', 'High tide at noon')
    wait('Not secure')
    shot('page')
    agent = [r[2] for r in requests if r[1] == '/one'][0]
    assert 'wv' not in agent and 'Mobile' in agent, agent

    step('blocks an ad host and lets the site load from itself')
    assert any(r[1] == '/pixel?host=self' for r in requests)
    tap('Menu')
    wait('1 blocked on this page')
    shot('menu')

    step('adds a bookmark')
    tap('Bookmark')
    time.sleep(1)

    step('follows a link, goes back and forward')
    tap('Go to the lighthouse')
    wait('The light is on')
    tap('Back')
    wait('High tide at noon')
    menu('Forward')
    wait('The light is on')

    step('finds words in the page')
    menu('Find')
    wait('Find in page')
    shell('input text light')
    wait('1 of ')
    shot('find')
    tap('Close search')

    step('opens a window that a page asks for, and closes it with Back')
    tap('Open the new window')
    wait('Opened by another')
    wait('2 tabs open')
    back()
    wait('The light is on')
    wait('1 tab open')

    step('opens and switches tabs')
    menu('New tab')
    wait('Tap the bar below')
    visit('/one', 'High tide at noon')
    tap('2 tabs open')
    wait('Current tab: Harbour page')
    shot('tabs')
    tap('Tab: Lighthouse page')
    wait('The light is on')

    step('restarts and finds the tabs again')
    time.sleep(2)
    shell('am force-stop ' + APP)
    assert not alive()
    start()
    wait('The light is on')
    tap('2 tabs open')
    wait('Tab: Harbour page')
    wait('Current tab: Lighthouse page')
    shot('tabs-after-restart')
    tap('Close Harbour page')
    absent('Tab: Harbour page')
    tap('Close')
    wait('1 tab open')

    step('refuses a site with a false certificate')
    before = len(requests)
    type_address('https://10.0.2.2:8443/one')
    wait('This connection is not safe')
    shot('not-safe')
    assert not any(r[0] == 8443 for r in requests[before:]), 'the page was loaded'
    tap('Back')
    wait('The light is on')

    step('explains a page that does not open')
    type_address('http://10.0.2.2:8999/')
    wait("This page didn't open")
    shot('no-answer')
    tap('Back')
    wait('The light is on')

    step('asks before a link opens another app')
    visit('/leave', 'Leave now')
    tap('Leave now')
    wait('Open another app?')
    shot('leaving')
    tap('Stay here')
    wait('Leave now')

    step('asks before a site learns the place or uses the camera')
    # Websites may only ask on a safe connection, and as such counts the device itself.
    adb('reverse', 'tcp:8765', 'tcp:8765')
    local = 'http://localhost:8765'
    type_address(local + '/place')
    tap('Ask place')
    wait('know where you are')
    shot('place')
    tap("Don't allow")
    tap('1 tab open')
    wait('Place refused')
    tap('Close')
    type_address(local + '/camera')
    tap('Ask camera')
    wait('use your camera')
    tap("Don't allow")
    tap('1 tab open')
    wait('Camera refused')
    tap('Close')
    type_address(local + '/camera')
    wait('Ask camera')
    tap('Reload')
    tap('Ask camera')
    tap('Allow this time')
    tap('While using the app' if api() >= 29 else 'Allow')
    time.sleep(4)
    tap('1 tab open')
    wait('Camera given')
    tap('Close')

    step('shows a film on the whole screen')
    visit('/full', 'Play large')
    tap('Play large')
    time.sleep(2)
    absent('Menu')
    shot('fullscreen')
    back()
    wait('Play large')
    wait('Menu')

    step('searches the history')
    menu('History')
    wait('Harbour page')
    shot('history')
    tap('Close')

    step('uploads a file')
    shell('mkdir -p /sdcard/Download')
    with tempfile.NamedTemporaryFile() as f:
        f.write(FILE)
        f.flush()
        adb('push', f.name, '/sdcard/Download/tides.bin')
    shell('content call --uri content://media --method scan_file --arg /sdcard/Download/tides.bin')
    visit('/upload', 'Upload page')
    try:
        item = [i for i in screen() if 'choose file' in (i[0] + i[1]).lower()][0]
        tap_at(item)
        if not find('tides.bin', screen()):
            tap('Show roots', 15)
            tap('Downloads', 15)
        tap('tides.bin', 15)
        wait('Upload arrived')
        assert FILE in uploads[0]
        print('   uploaded')
    except (AssertionError, IndexError) as e:
        # The screen for choosing files belongs to Android and differs between versions.
        assert not uploads or FILE in uploads[0], 'the upload arrived broken'
        print('   NOT TESTED, the file could not be chosen:', str(e)[:300])
        shot('upload-not-tested')
        start()
        if not find('Menu', screen()):
            back()

    private = api() >= 28
    if private:
        step('private tabs leave nothing behind')
        menu('New private tab')
        wait('Private tab')
        type_address(SITE + '/secret')
        wait('Secretpage')
        adb('root', check=False)
        adb('wait-for-device')
        time.sleep(2)
        data = '/data/data/' + APP
        there = shell('ls %s %s/cache' % (data, data))
        assert 'tidelightprivate' in there, there
        menu('Close all private tabs')
        time.sleep(5)
        there = shell('ls %s %s/cache' % (data, data))
        assert 'files' in there and 'tidelightprivate' not in there, there
        left = shell('grep -rlE "secretmark|Secretpage|/secret" %s' % data).strip()
        assert not left, left
        start()
        menu('History')
        wait('Search history')
        absent('Secretpage')
        tap('Close')

        step('private tabs also end when they are killed')
        menu('New private tab')
        wait('Private tab')
        type_address(SITE + '/secret')
        wait('Secretpage')
        shell('am kill %s; kill -9 $(pidof %s:private)' % (APP, APP))
        time.sleep(2)
        start()
        time.sleep(5)
        assert 'tidelightprivate' not in shell('ls %s %s/cache' % (data, data))
        left = shell('grep -rlE "secretmark|Secretpage|/secret" %s' % data).strip()
        assert not left, left

    step('shows a desktop site')
    visit('/one', 'High tide at noon')
    before = len(requests)
    menu('Desktop site')
    time.sleep(3)
    agents = [r[2] for r in requests[before:] if r[1] == '/one']
    assert agents and 'X11' in agents[-1] and 'Mobile' not in agents[-1], agents


    visit('/two', 'The light is on')
    menu('Settings')

    step('changes the theme and keeps the tabs')
    tap('Theme')
    tap('Dark')
    wait('The light is on')
    assert light_pixel(), 'a page without colours of its own is dark, so its black text is unreadable'
    menu('Settings')
    shot('settings-dark')

    step('shows the credit and the licenses')
    for _ in range(9):
        if find('About & licenses', screen()):
            break
        swipe_up()
    tap('About & licenses')
    wait('unofficial, separate project')
    assert find('https://github.com/Hansolox80/gunwale', screen())
    scroll_to('License of Gunwale')
    swipe_up()
    items = screen()
    assert find('Copyright (c) 2026 The Gunwale Contributors', items) and find('THE SOFTWARE IS PROVIDED', items)
    shot('about')
    tap('Close')
    tap('Close')

    step('opens a real website and a search over https')
    type_address('example.com')
    wait('Address: example.com, encrypted')
    wait('Example Domain')
    shot('https')
    type_address('tide times')
    wait('Address: duckduckgo.com, encrypted')
    time.sleep(4)
    shot('search')

    step('opens a link from another app')
    shell('am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d %s/two -p %s' % (SITE, APP))
    wait('The light is on')
    shell('am start -W -a android.intent.action.VIEW -d file:///data/data/%s/files/session.txt -n %s/.BrowserActivity' % (APP, APP))
    time.sleep(2)
    wait('The light is on')

    step('survives turning, many tabs, and the end of a page')
    shell('settings put system accelerometer_rotation 0; settings put system user_rotation 1')
    time.sleep(3)
    shot('turned')
    shell('settings put system user_rotation 0')
    time.sleep(3)
    # With many pages the emulator stops telling the texts inside them, so the title has to do.
    def asked():
        return sum(r[1] == '/two' for r in requests)

    for _ in range(4):
        menu('New tab')
        before = asked()
        type_address(SITE + '/two')
        wait('Lighthouse page')
        assert asked() > before
    shot('dark-page')
    pid = alive()
    renderers = shell("ps -A | grep sandboxed_process | awk '{print $2}'").split()
    assert renderers, 'no page process was found'
    for renderer in renderers:
        shell('kill -9 ' + renderer)
    wait('This page stopped')
    shot('page-ended')
    assert alive() == pid, 'the app ended with the page'
    before = asked()
    tap('Try again')
    wait('Lighthouse page')
    assert asked() > before
    print('   memory:', shell('dumpsys meminfo %s | grep "TOTAL PSS"' % APP).strip())




def protection(apk):
    fresh(apk)
    visit('/one', 'High tide at noon')

    step('turns blocking off for one site')
    menu('Block ads on this site')
    wait('High tide at noon')
    time.sleep(1)
    tap('Menu')
    wait('Nothing blocked on this page')
    tap('Settings')
    scroll_to('Ad and tracker blocking')
    shot('settings')

    step('has the public lists, and says which one did not come')
    tap('Ad and tracker blocking')
    # They come some seconds after the start, from their own servers.
    wait('EasyPrivacy')
    for _ in range(30):
        shown = ' '.join(t for i in screen() for t in i[:2] if t)
        if 'Not here yet' not in shown and 'Fetching' not in shown:
            break
        time.sleep(2)
    print('   lists:', re.findall(r'(?:Checked|Could not be fetched)[^.\n]*', shown))
    assert 'Checked' in shown, shown
    shot('lists')
    shell('svc wifi disable; svc data disable')
    time.sleep(3)
    scroll_to('Update the lists now')
    tap('Update the lists now')
    wait('no connection to its server', 90)
    wait('The last version stays in use')
    shot('lists-failed')
    shell('svc wifi enable; svc data enable')
    time.sleep(8)

    step('follows own rules, for requests and for parts of a page')
    scroll_to('My own rules', up=True)
    tap('My own rules')
    tap('Rules')
    for line in ('/tracker/t.png^', '10.0.2.2##.tide-advert', '##.late-advert', 'a.com##+js(x)'):
        shell("input text '%s'" % line)
        shell('input keyevent ENTER')
    shot('rules')
    tap('Save')
    wait('these do nothing here')
    wait('+js(x)')
    tap('OK')
    close_panels()
    # Blocking was turned off for this site above.
    tap('Menu')
    tap('Block ads on this site')
    time.sleep(1)
    before = len(requests)
    visit('/ads', 'Calm sea today')
    time.sleep(7)
    shot('hidden-ads')
    absent('Buy a boat')
    absent('Buy an anchor')
    assert not any(r[1].startswith('/tracker') for r in requests[before:]), 'the own rule did not block'
    tap('Menu')
    wait('1 blocked on this page')
    back()

    step('cleans links, and warns before a site without encryption')
    close_panels()
    visit('/links', 'Follow the tide')
    tap('Follow the tide')
    wait('The light is on')
    assert requests[-1][1] != '/two?utm_source=tide&a=1' and any(r[1] == '/two?a=1' for r in requests[-3:]), requests[-3:]
    settings('Privacy')
    shot('privacy')
    tap('Strict')
    wait('Strict')
    close_panels()
    type_address(SITE + '/probe')
    wait('No encrypted connection', 60)
    shot('no-encryption')
    time.sleep(3)
    absent('Webpage not available')
    tap('Open it without encryption')
    wait_title('Cores 4 gpc true motion undefined')
    menu('This site')
    tap('Privacy protections')
    tap('Close')
    # With the protections it was true.
    wait_title('gpc undefined')
    settings('Privacy')
    tap('Standard')
    tap('Close')



def keeping(apk):
    fresh(apk)
    menu('Settings')

    step('keeps copies of pages only when it may')
    scroll_to('Time Machine')
    tap('Time Machine')
    wait('Private tabs, typed text')
    data = '/data/data/' + APP
    if api() < 30 or 'root' in adb('root', check=False):
        adb('wait-for-device')
        time.sleep(1)
        assert 'timemachine' not in shell('ls %s/files' % data), 'it is off and wrote something'
    tap('Save pages')
    tap('Only when you ask')
    tap('Close')
    close_panels()
    for path, title, message in (('/sign', 'Please sign in', 'never saved'), ('/tide-table', 'Updated 1 times', 'Saved in'),
                                 ('/tide-table', 'Updated 2 times', 'Saved in')):
        visit(path, title)
        menu('Time Machine')
        tap('Save this page now')
        saw = toast_or('Saved sites' if message == 'Saved in' else 'Save this page now')
        close_panels()
    visit('/typed', 'Write here')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][-1])
    shell('input text secretnote')
    time.sleep(1)
    back()
    menu('Time Machine')
    tap('Save this page now')
    time.sleep(4)
    close_panels()
    menu('Time Machine')
    wait('2 copies')
    shot('time-machine')
    if 'timemachine' in shell('ls %s/files' % data):
        assert not shell('grep -rl secretnote %s/files/timemachine' % data).strip()

    step('shows a copy without internet and without scripts, and what changed')
    shell('svc wifi disable; svc data disable')
    tap('10.0.2.2')
    # The page names itself anew, so the address tells.
    tap_at(wait('/tide-table'))
    wait('Updated 2 times')
    shot('copy')
    tap('Links')
    wait('The lighthouse')
    absent('hush')
    tap('Compare')
    wait('Compare with')
    tap_at([i for i in screen() if re.search(r'20\d\d', i[0] or '') and i[0] != 'Compare with'][0])
    wait('− Updated 1 times')
    wait('+ Updated 2 times')
    shot('changes')
    tap('Appearance')
    time.sleep(3)
    shot('divider')
    shell('svc wifi enable; svc data enable')
    close_panels()
    menu('Time Machine')
    scroll_to('Tabs of another day')
    scroll_to('Delete all copies')
    tap('Delete all copies')
    confirm('Delete')
    time.sleep(2)
    close_panels()



def tabs(apk):
    fresh(apk)

    step('completes addresses, and searches with an own engine')
    visit('/one', 'High tide at noon')
    visit('/two', 'The light is on')
    time.sleep(1)
    tap('Address: ')
    wait('Clear text')
    shell('input text 10.0')
    wait(SITE[7:])
    shot('completed')
    shell('input keyevent ENTER')
    time.sleep(4)
    assert requests[-1][1] in ('/', '/favicon.ico'), requests[-1]
    settings('Your own search engines')
    tap('Add a search engine')
    for field, text in (('Name', 'Tide finder'), ('Keyword', 'tf'), ('Address with', SITE + '/two?q=%')):
        tap(field)
        shell("input text '%s'" % text.replace(' ', '%s'))
    # Together these two would be a space for this command.
    shell('input text s')
    confirm('Save')
    time.sleep(1)
    shot('engines')
    close_panels()
    type_address('tf low water')
    wait('The light is on')
    assert any(r[1] == '/two?q=low%20water' for r in requests[-3:]), requests[-3:]


    step('pins a tab, and puts one into a group')
    menu('New tab')
    visit('/one', 'High tide at noon')
    menu('New tab')
    visit('/three', 'Opened by another')
    tap('3 tabs open')
    hold('Tab: Harbour page')
    tap('Pin')
    hold('Tab: Harbour page')
    wait('Unpin')
    back()
    hold('Current tab: Third page')
    tap('Add to a new group')
    tap('Name')
    shell('input text Boats')
    confirm('Save')
    wait('Group Boats')
    shot('tab-pictures')
    tap('Group Boats')
    absent('Current tab: Third page')
    tap('Search tabs')
    shell('input text third')
    wait('Current tab: Third page')
    absent('Tab: Harbour page')
    close_panels()
    tap('3 tabs open')
    tap('More for tabs')
    tap('Show as a list')
    shot('tab-list')
    tap('Group Boats')

    step('opens a closed tab again, and remembers all after a restart')
    tap('Close Third page')
    absent('Group Boats')
    tap('Open again: Third page')
    wait('Opened by another')
    time.sleep(2)
    shell('am force-stop ' + APP)
    start()
    tap('3 tabs open')
    hold('Tab: Harbour page')
    wait('Unpin')
    back()

    step('has workspaces')
    tap('Workspaces')
    tap('New workspace')
    tap('Name')
    shell('input text Work')
    confirm('Save')
    wait('Tap the bar below')
    wait('1 tab open')
    visit('/links', 'Follow the tide')
    tap('1 tab open')
    tap('Workspaces')
    wait('3 tabs')
    shot('workspaces')
    tap('First workspace')
    wait('3 tabs open')
    wait('Opened by another')

    step('shows two pages at once')
    tap('3 tabs open')
    hold('Tab: Harbour page')
    tap('Show beside the current tab')
    wait('High tide at noon')
    wait('Opened by another')
    shot('split')
    tap('High tide at noon')
    tap('3 tabs open')
    wait('Current tab: Harbour page')
    tap('More for tabs')
    tap('End the split view')
    wait('High tide at noon')
    absent('Opened by another')

    step('lets tabs sleep, but none with typed text')
    settings('Tabs and energy')
    tap('Most pages awake at once')
    tap('1, the lightest')
    shot('energy')
    close_panels()
    visit('/typed', 'Write here')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][-1])
    shell('input text secretnote')
    time.sleep(1)
    back()
    before = sum(r[1] == '/typed' for r in requests)
    tap('3 tabs open')
    wait('asleep')
    tap('Tab: Third page')
    wait('Opened by another')
    tap('3 tabs open')
    tap('Tab: Typing page')
    wait('secretnote')
    assert sum(r[1] == '/typed' for r in requests) == before, 'the page with typed text was loaded again'
    settings('Tabs and energy')
    scroll_to('Save energy')
    tap('Save energy')
    tap('Always')
    tap('Close')
    scroll_to('Saving energy now')


def size_of(name):
    return shell("cat '/sdcard/Download/%s' 2>/dev/null | wc -c" % name).strip()


def downloads(apk):
    global slow
    fresh(apk)
    step('downloads a file')
    visit('/files', 'Get the file')
    tap('Get the file')
    wait('Download this file?')
    wait('tides.bin')
    shot('download')
    confirm('Download')
    time.sleep(2)
    if api() >= 33:
        # Android asks once whether the notification may be shown.
        tap('Allow')
    menu('Downloads')
    wait('tides.bin')
    for _ in range(30):
        if size_of('tides.bin') == str(len(FILE)):
            break
        time.sleep(1)
    assert size_of('tides.bin') == str(len(FILE)), size_of('tides.bin')
    close_panels()

    step('downloads in parts, pauses, and goes on after the app ended')
    # The emulator reads the screen slowly, so the file has to come slowly too.
    slow = 0.6
    tap('Get the big one')
    wait('big tide.bin')
    confirm('Download')
    time.sleep(3)
    assert len({r[0] for r in ranges}) >= 4, ranges
    menu('Downloads')
    wait('connections')
    shot('downloading')
    notes = shell('dumpsys notification --noredact | grep -c "pkg=%s"' % APP).strip()
    assert notes != '0', 'there is no notification'
    tap('Pause big tide.bin')
    wait('Paused')
    count = len(ranges)
    time.sleep(3)
    assert len(ranges) == count, 'it goes on although it is paused'
    shell('am force-stop ' + APP)
    start()
    menu('Downloads')
    wait('Paused')
    slow = 0.002
    tap('Resume big tide.bin')
    for _ in range(60):
        if size_of('big tide.bin') == str(len(BIG)):
            break
        time.sleep(1)
    later = ranges[count:]
    assert later[0][0] > 0 and all(r[2] == '"big-1"' for r in later), later
    shell("cat '/sdcard/Download/big tide.bin' > /dev/null")
    import hashlib
    said = shell("sha256sum '/sdcard/Download/big tide.bin'").split()[0]
    assert said == hashlib.sha256(BIG).hexdigest(), 'the file arrived broken: %s, %s' % (size_of('big tide.bin'), ranges)
    wait('12 MB') if find('12 MB', screen()) else wait('13 MB')
    shot('downloaded')
    close_panels()

    step('says why a download failed, and saves what a page made itself')
    visit('/files', 'Get the file')
    tap('Get the lost one')
    wait('gone.bin')
    confirm('Download')
    menu('Downloads')
    wait('The file is not there any more')
    wait('Try again gone.bin')
    close_panels()
    tap('Get the made one')
    wait('made.txt')
    confirm('Download')
    for _ in range(20):
        if size_of('made.txt') == '9':
            break
        time.sleep(1)
    assert shell('cat /sdcard/Download/made.txt') == 'made here'
    tap('Menu')
    tap('Downloads')
    wait('made.txt')
    tap('Search downloads')
    shell('input text big')
    absent('made.txt')
    tap('More for big tide.bin')
    tap('Delete the file')
    confirm('Delete')
    time.sleep(2)
    assert size_of('big tide.bin') == '0'
    close_panels()


def pixel(x, y):
    raw = adb('exec-out', 'screencap', raw=True)
    width, height = int.from_bytes(raw[:4], 'little'), int.from_bytes(raw[4:8], 'little')
    at = len(raw) - width * height * 4 + (y * width + x) * 4
    return tuple(raw[at:at + 3])


def looks(apk):
    fresh(apk)
    step('changes theme and accent, and keeps the page')
    visit('/two', 'The light is on')
    settings('Looks')
    shot('looks')
    tap('Light theme')
    shot('themes')
    tap('Sandbank')
    wait('The light is on')
    # An empty corner of the bar at the bottom.
    menu('Settings')
    assert pixel(3, 300) == (0xF5, 0xEF, 0xE4), pixel(3, 300)
    tap('Looks')
    tap('Accent B4472F')
    wait('The light is on')

    step('makes a theme, and warns about colors that are hard to read')
    settings('Looks')
    tap('Light theme')
    scroll_to('Make a theme')
    tap('Make a theme')
    wait('Everything is easy to read')
    tap_at([i for i in screen() if i[0] == 'Text'][0])
    wait('Brightness')
    tap([i for i in screen() if (i[0] or '').startswith('#')][0][0])
    shell('input keyevent MOVE_END ' + 'DEL ' * 7)
    shell("input text 'F0E8DC'")
    time.sleep(1)
    shot('mixing')
    tap('USE') if find('USE', screen()) else tap('Use')
    wait('Hard to read: Text')
    shot('maker')
    back()
    close_panels()

    step('has a start page with clock, notes and sites')
    menu('Bookmark')
    settings('Looks')
    scroll_to('Layout')
    tap('Layout')
    tap('Board')
    time.sleep(1)
    scroll_to('Picture')
    tap('Picture')
    tap('Waves')
    close_panels()
    menu('New tab')
    wait('Lighthouse page')
    tap('Notes')
    shell('input text buyrope')
    time.sleep(2)
    back()
    shot('board')
    shell('am force-stop ' + APP)
    start()
    wait('buyrope')
    tap('Lighthouse page')
    wait('The light is on')

    step('moves the bar and changes its buttons')
    settings('Looks')
    scroll_to('Button: New tab')
    tap('Button: New tab')
    scroll_to('Place', up=True)
    tap('Place')
    tap('At the top')
    wait('The light is on')
    menu_at = wait('Menu')
    assert menu_at[4] < 150, menu_at
    shot('bar-on-top')
    tap('New tab')
    wait('buyrope')
    back() if not find('Lighthouse page', screen()) else None
    tap('Lighthouse page')

    step('uses own styles and scripts for a site')
    menu('This site')
    tap('Your styles')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][0])
    shell("input text 'body{background:#00ff00!important}'")
    confirm('Save')
    close_panels()
    time.sleep(4)
    assert pixel(300, 400) == (0, 255, 0), pixel(300, 400)
    menu('This site')
    tap('Your script')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][0])
    shell("input text 'document.title=String(4711)'")
    confirm('Save')
    close_panels()
    time.sleep(3)
    wait_title('4711')
    shot('own-style')

    step('makes websites dark')
    menu('This site')
    tap('Your styles')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][0])
    shell('input keyevent MOVE_END')
    shell('input keyevent ' + 'DEL ' * 40)
    confirm('Save')
    close_panels()
    settings('Theme')
    tap('Dark')
    wait('The light is on')
    time.sleep(2)
    assert light_pixel(), 'websites are dark although nobody asked'
    settings('Looks')
    scroll_to('Dark colors on websites')
    tap('Dark colors on websites')
    close_panels()
    time.sleep(3)
    shot('dark-website')
    assert not light_pixel(), 'the website stays light'


def unlock():
    """The screen lock of the emulator, which the vault asks for."""
    for _ in range(20):
        if 'ConfirmDeviceCredential' in shell('dumpsys activity activities | grep ResumedActivity') or \
                'ConfirmLock' in shell('dumpsys activity activities | grep ResumedActivity'):
            break
        time.sleep(0.5)
    else:
        raise AssertionError('The vault opened without asking for the screen lock')
    time.sleep(1)
    shell('input text 1234')
    shell('input keyevent ENTER')
    time.sleep(2)


def type_into(name, text):
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText' and name in (i[0], i[1])][0])
    time.sleep(0.5)
    shell("input text '%s'" % text)
    back() if 'mInputShown=true' in shell('dumpsys input_method | grep mInputShown') else None


def vault(apk):
    # On the phone itself http counts as safe, and the test server has no certificate that a phone would accept.
    adb('reverse', 'tcp:8765', 'tcp:8765')
    fresh(apk)
    shell('locksettings set-pin 1234')
    local = 'http://localhost:8765'
    try:
        step('makes a vault behind the screen lock')
        visit('/two', 'The light is on')
        settings('Vault')
        wait('Make a vault?')
        confirm('Make it')
        unlock()
        wait('Passwords')
        tap('Passwords')
        tap('Add')
        type_into('Site address', local + '/login')
        type_into('User name', 'sailor')
        type_into('Password', 'Tide-4711')
        tap('Save')
        wait('sailor')

        step('refuses a password for a site without encryption')
        tap('Add')
        type_into('Site address', 'http://shop.example')
        type_into('Password', 'x')
        tap('Save')
        time.sleep(1)
        assert find('Site address', screen()) or find('http://shop.example', screen()), 'it was saved'
        close_panels()

        step('fills in only on the same origin')
        visit(local + '/login', 'Login page')
        wait_title('Login has nothing')
        tap('Fill in')
        tap('sailor')
        wait_title('Login has 9')
        tap('Go in')
        wait('Signed in')
        time.sleep(3)
        absent('Save this password?')
        visit('/login', 'Login page')
        wait_title('Login has nothing')
        absent('Fill in')
        menu('Fill in')
        wait('not encrypted')
        absent('sailor')
        close_panels()
        visit(local + '/leaky', 'Leaky page')
        tap('Fill in')
        tap('sailor')
        time.sleep(2)
        close_panels()
        wait_title('Leaky has nothing')

        step('offers to save a new password')
        visit(local + '/login', 'Login page')
        fields = [i for i in screen() if i[2] == 'android.widget.EditText']
        tap_at(fields[0])
        shell('input text newcomer')
        shell('input keyevent TAB')
        shell('input text Reef-22')
        time.sleep(4)
        shell('input keyevent ENTER')
        wait('Save this password?')
        confirm('Save')
        time.sleep(1)
        settings('Vault')
        tap('Passwords')
        wait('newcomer')

        step('shows, changes and deletes an entry')
        tap('newcomer')
        absent('Reef-22')
        tap('Show')
        wait('Reef-22')
        scroll_to('Delete')
        tap('Delete')
        confirm('Delete')
        wait('sailor')
        absent('newcomer')

        step('keeps a card, and has no place for its security code')
        back()
        tap('Cards')
        tap('Add')
        wait('The security code on the card is not kept')
        type_into('Card number', '4242424242424242')
        type_into('Month it ends', '7')
        type_into('Year it ends', '31')
        tap('Save')
        wait('4242')
        close_panels()

        step('closes, and asks again')
        settings('Vault')
        scroll_to('Close the vault now')
        tap('Close the vault now')
        absent('Passwords')
        time.sleep(16)
        settings('Vault')
        unlock()
        tap('Passwords')
        wait('sailor')
        shell('input keyevent HOME')
        time.sleep(65)
        start()
        time.sleep(2)
        absent('sailor')
        shell('am force-stop ' + APP)
        start()
        time.sleep(16)
        settings('Vault')
        unlock()
        tap('Passwords')
        wait('sailor')
        close_panels()

        step('is not in private tabs')
        menu('New private tab')
        visit(local + '/login', 'Login page')
        time.sleep(3)
        absent('Fill in')
        tap('Menu')
        wait('Close all private tabs')
        absent('Fill in')
        tap('Close all private tabs')

        step('exports and imports passwords')
        settings('Vault')
        scroll_to('Export passwords')
        tap('Export passwords')
        confirm('Export')
        unlock()
        time.sleep(2)
        text = shell('cat /sdcard/Download/tidelight-passwords.csv')
        assert 'sailor' in text and 'Tide-4711' in text and '4242' not in text, 'the file is wrong'

        step('says honestly when the key is gone')
        close_panels()
        shell('am force-stop ' + APP)
        shell('locksettings clear --old 1234')
        shell('locksettings set-pin 1234')
        start()
        settings('Vault')
        time.sleep(1)
        if not find('The vault does not open', screen()):
            unlock()
        wait('The vault does not open')
        shot('vault-lost')
        confirm('Delete the vault')
        confirm('Delete everything in it')
        time.sleep(1)
        close_panels()
        settings('Vault')
        wait('Make a vault?')
    finally:
        shell('locksettings clear --old 1234')


def extras(apk):
    fresh(apk)
    step('welcomes, and can be put away')
    start()
    tap('New here?')
    wait('These are the choices that matter most')
    shot('welcome')
    tap('Start browsing')
    absent('New here?')

    step('keeps the sign-ins of a workspace apart')
    visit('/stamp?first', 'Stamp page')
    visit('/stamp', 'Stamp page')
    wait_title('Stamp first')
    tap('1 tab open')
    tap('Workspaces')
    tap('New workspace')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][0])
    shell('input text Crew')
    confirm('Save')
    time.sleep(2)
    tap('1 tab open')
    tap('Workspaces')
    if find('Sign-ins for each workspace need a newer', screen()):
        print('   NOT TESTED: the WebView of this emulator is too old for sign-ins of a workspace', flush=True)
        close_panels()
    else:
        tap('Sign-ins of its own')
        confirm('OK')
        time.sleep(1)
        visit('/stamp', 'Stamp page')
        wait_title('Stamp of nobody')
        visit('/stamp?second', 'Stamp page')
        visit('/stamp', 'Stamp page')
        wait_title('Stamp second')
        tap('1 tab open')
        tap('Workspaces')
        shot('own-sign-ins')
        tap('First workspace')
        time.sleep(2)
        visit('/stamp', 'Stamp page')
        wait_title('Stamp first')

    step('puts bookmarks into folders, and takes them out of a file')
    visit('/two', 'The light is on')
    menu('Bookmark')
    menu('Bookmarks')
    hold('Lighthouse page')
    tap('Move to a folder')
    tap('New folder')
    tap_at([i for i in screen() if i[2] == 'android.widget.EditText'][0])
    shell('input text Coast')
    confirm('Save')
    time.sleep(1)
    tap('Folder Coast')
    wait('Lighthouse page')
    shot('folder')
    close_panels()
    menu('Bookmarks')
    tap('More for bookmarks')
    tap('Export to a file')
    time.sleep(3)
    text = shell('cat /sdcard/Download/*ookmarks*.html')
    assert 'NETSCAPE-Bookmark-file-1' in text and 'Coast' in text and '/two' in text, text[:300]
    close_panels()

    step('counts for the person')
    visit('/one', 'High tide')
    settings('Statistics')
    wait('Pages visited')
    wait('Blocked ads and trackers')
    shot('statistics')
    close_panels()

    step('finds out why a page does not open')
    type_address('http://10.0.2.2:8999/')
    tap('Find out what is wrong')
    wait('The server refuses the connection', 40)
    wait('Your phone is in a network')
    shot('checkup')
    close_panels()
    type_address('http://no-such-harbour.invalid/')
    wait('The site was not found')
    tap('Find out what is wrong')
    wait('The name was not found', 40)
    close_panels()

    step('exports the customization, without personal things')
    settings('Customization as a file')
    tap('Export')
    time.sleep(3)
    text = shell('cat /sdcard/Download/tidelight-customization*.txt')
    assert text.startswith('tidelight 1') and '8765' not in text and 'Coast' not in text, text[:300]
    close_panels()

    step('follows a keyboard')
    visit('/two', 'The light is on')
    shell('input keycombination 113 48')
    wait('2 tabs open')
    shell('input keycombination 113 51')
    wait('1 tab open')
    shell('input keycombination 113 36')
    wait('Search history')
    close_panels()

    step('prints, and offers an icon for the home screen')
    menu('This site')
    scroll_to('Add to home screen')
    tap('Add to home screen')
    confirm('Save')
    time.sleep(2)
    shot('home-screen')
    back() if APP not in shell('dumpsys activity activities | grep -m1 ResumedActivity') else None
    start()
    close_panels()
    shell('am start -W -a android.intent.action.VIEW -d %s/two --ez io.github.retrothenoobie.tidelight.SITE true -n %s/.BrowserActivity' % (SITE, APP))
    time.sleep(2)
    wait('1 tab open')
    menu('This site')
    scroll_to('Print')
    tap('Print')
    time.sleep(4)
    assert 'printspooler' in shell('dumpsys activity activities | grep ResumedActivity'), 'no print window'
    shot('print')
    back()
    time.sleep(1)
    start()
    close_panels()

    step('looks for a new version')
    settings('Look for a new version')
    time.sleep(6)
    shot('update')
    close_panels()

    step('speaks another language')
    settings('Language')
    tap('Deutsch')
    time.sleep(2)
    tap('Menü')
    wait('Lesezeichen')
    tap('Einstellungen')
    wait('Suchmaschine')
    shot('german')
    scroll_to('Sprache')
    tap('Sprache')
    tap('Wie auf dem Handy')
    time.sleep(2)
    wait('Menu')

    step('deletes browsing data, and resets')
    settings('Delete browsing data')
    wait('From what time')
    tap('Cookies and site data')
    confirm('Delete')
    time.sleep(1)
    confirm('Delete')
    time.sleep(2)
    close_panels()
    menu('History')
    absent('Harbour page')
    close_panels()
    settings('Reset')
    tap('Delete everything')
    confirm('Go on')
    confirm('Delete everything')
    time.sleep(3)
    start()
    wait('New here?')
    absent('Lighthouse page')


def upgrade(apk):
    """From the version before, with the same key: all that the person has must still be there."""
    install(os.environ['OLD_APK'])
    step('uses the version before')
    start()
    wait('Tap the bar below')
    visit('/one', 'High tide at noon')
    menu('Bookmark')
    time.sleep(1)
    menu('New tab')
    visit('/two', 'The light is on')
    settings('Theme')
    tap('Dark')
    wait('The light is on')
    settings('Search engine')
    tap('Bing')
    time.sleep(2)
    close_panels()
    shell('input keyevent HOME')
    time.sleep(2)

    step('updates, and finds tabs, bookmarks, history and settings')
    adb('install', '-r', apk)
    assert open('VERSION').read().strip() in shell('dumpsys package %s | grep versionName' % APP)
    start()
    wait('The light is on')
    shot('upgraded')
    tap('2 tabs open')
    wait('Current tab: Lighthouse page')
    wait('Tab: Harbour page')
    tap('Close')
    menu('Bookmarks')
    wait('Harbour page')
    tap('Close')
    menu('History')
    wait('Lighthouse page')
    wait('Harbour page')
    tap('Close')
    menu('Settings')
    wait('Dark')
    wait('Bing')
    shot('upgraded-settings')


PARTS = {'basics': basics, 'protection': protection, 'keeping': keeping, 'tabs': tabs, 'downloads': downloads, 'looks': looks, 'vault': vault, 'extras': extras, 'upgrade': upgrade}


def crashes():
    log = adb('logcat', '-d')
    with open('dist/logcat.txt', 'w') as f:
        f.write(log)
    found = []
    lines = log.splitlines()
    for i, line in enumerate(lines):
        near = '\n'.join(lines[i:i + 25])
        if ('FATAL EXCEPTION' in line or 'Fatal signal' in line or 'ANR in' in line) and APP in near:
            found.append(near)
        if 'The core failed' in line:
            found.append(line)
    return found


if __name__ == '__main__':
    failure = None
    try:
        PARTS[os.environ['PART']](sys.argv[1])
    except Exception as e:  # Any failure still has to leave the log and a picture.
        failure = e
        try:
            shot('at-the-end')
        except Exception:
            pass
    found = crashes()
    for crash in found:
        print('CRASH:\n' + crash)
    if failure:
        raise failure
    if found:
        sys.exit(1)
    print('Everything works, and nothing crashed')
