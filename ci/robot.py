"""Drives the store build from outside, like Play's pre-launch robot: no test code inside the app.

1. Offline: "Compress PDF", pick a file in the system picker, "Create file", "Save to device", then check the saved PDF.
2. Offline: Android closes the app behind the "save as" and file screens, a PDF is shared into the app, one photo is
   picked with "Photos", and the app is opened again and again.
3. Online with Google's demo ads: random taps.
Fails on a crash, an "app not responding" or a wrong result. Needs adb, pypdf and pillow.
"""
import glob, io, os, re, subprocess, sys, time
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw, ImageFilter
from pypdf import PdfReader

PKG = 'com.tallowbird.sizescan'
ACT = f'{PKG}/io.github.hyunjunghoon.docscan.MainActivity'
OUT = 'robot-out'
API = int(sys.argv[1])
SEEDS = [int(s) for s in (sys.argv[2] if len(sys.argv) > 2 else '11,22,33').split(',') if s.strip()]
EVENTS = int(sys.argv[3]) if len(sys.argv) > 3 else 3000
os.makedirs(OUT, exist_ok=True)
problems = []
OLD = []


def adb(*a, timeout=180, raw=False):
    p = subprocess.run(['adb', *a], capture_output=True, timeout=timeout)
    return p.stdout if raw else (p.stdout + p.stderr).decode('utf-8', 'replace')


def sh(cmd, timeout=180):
    return adb('shell', cmd, timeout=timeout)


def say(*a):
    print(f'[api {API}]', *a, flush=True)


def shot(name):
    try:
        im = Image.open(io.BytesIO(adb('exec-out', 'screencap', '-p', raw=True))).convert('RGB')
        im.thumbnail((540, 1100))
        im.save(f'{OUT}/{name}.jpg', quality=80)
    except Exception as e:
        say('screenshot failed', name, e)


def nodes():
    for _ in range(5):
        sh('uiautomator dump /sdcard/ui.xml')
        x = sh('cat /sdcard/ui.xml')
        try:
            return [n for n in ET.fromstring(x[x.index('<'):x.rindex('>') + 1]).iter('node')]
        except Exception:
            time.sleep(1.5)
    return []


def label(n):
    return (n.get('text') or '').strip() or (n.get('content-desc') or '').strip()


def find(pattern, ns=None):
    for n in nodes() if ns is None else ns:
        if re.search(pattern, label(n), re.I):
            x0, y0, x1, y1 = map(int, re.findall(r'\d+', n.get('bounds')))
            if x1 > x0 and y1 > y0:
                return (x0 + x1) // 2, (y0 + y1) // 2, label(n)
    return None


def tap(pattern, timeout=40, optional=False):
    end = time.time() + timeout
    while time.time() < end:
        hit = find(pattern)
        if hit:
            sh(f'input tap {hit[0]} {hit[1]}')
            say('tap', repr(hit[2]))
            time.sleep(2)
            return hit
        # A slow emulator, not our app.
        wait = find(r'^(Wait|Close app)$')
        if wait:
            say('system dialog on screen:', [label(n) for n in nodes() if label(n)][:4])
            sh(f'input tap {wait[0]} {wait[1]}')
        time.sleep(1)
    if optional:
        return None
    shot('stuck')
    say('on screen:', [label(n) for n in nodes() if label(n)][:40])
    raise RuntimeError(f'not found on screen: {pattern}')


def pick(pattern, gone, tries=6):
    """Taps a file in a system picker until the picker has closed."""
    for i in range(tries):
        if i % 2 == 0:
            if not tap(pattern, timeout=15, optional=True):
                break
        else:
            # Android 11's picker ignores "input tap" (no finger behind it), so touch the emulated screen itself.
            hit = find(pattern)
            if not hit:
                break
            adb('emu', 'event', 'mouse', str(hit[0]), str(hit[1]), '0', '1')
            time.sleep(0.08)
            adb('emu', 'event', 'mouse', str(hit[0]), str(hit[1]), '0', '0')
            say('touch', repr(hit[2]))
        time.sleep(2)
        ns = nodes()
        if not find(pattern, ns) or find(gone, ns):
            return
    if not find(gone):
        shot('stuck_picker')
        say('on screen:', [label(n) for n in nodes() if label(n)][:40])


def result(name, timeout=180):
    """Waits for the result dialog and returns its texts."""
    end = time.time() + timeout
    while time.time() < end and not find(r'^Save to device$'):
        time.sleep(2)
    shot(name)
    texts = [label(n) for n in nodes() if label(n)]
    say('result:', texts[:14])
    return texts


def app_log():
    for l in adb('logcat', '-d', '-s', 'SizeScan').splitlines()[-25:]:
        print('   ', l[:300], flush=True)


def readable(text):
    """Class and method names instead of the shrunk ones, when the build's mapping is at hand."""
    tools = sorted(glob.glob(os.path.expandvars('$ANDROID_HOME/cmdline-tools/*/bin/retrace')))
    if not (tools and os.path.exists('mapping.txt')):
        return text
    open('trace.txt', 'w', encoding='utf-8').write(text)
    p = subprocess.run([tools[-1], 'mapping.txt', 'trace.txt'], capture_output=True, text=True)
    return p.stdout or text


def crashed(stage):
    crash = adb('logcat', '-d', '-b', 'crash')
    log = crash + adb('logcat', '-d', '-b', 'events', '-s', 'am_crash', 'am_anr')
    hits = [l for l in log.splitlines() if PKG in l and re.search(r'Process: |>>> |am_crash|am_anr', l)]
    if hits:
        problems.append(f'{stage}: {[h[:160] for h in hits[:3]]}')
        say('CRASH/ANR in', stage)
        stack = [re.sub(r'^.*? E AndroidRuntime: ', '', l) for l in crash.splitlines() if ' E AndroidRuntime: ' in l]
        print(readable('\n'.join(stack[-60:])), flush=True)
        if any('am_anr' in h for h in hits):
            box = sh('dumpsys dropbox --print data_app_anr')
            last = box[box.rfind(f'Process: {PKG}'):]
            print('\n'.join(last.splitlines()[:14]), flush=True)
            m = re.search(r'^"main" .*?(?=^\s*$)', last, re.S | re.M)
            print(readable(m.group(0)[:9000]) if m else '(no main thread stack)', flush=True)
            for name in ('DefaultDispatcher-worker', 'Binder', 'RenderThread'):
                for t in re.findall(rf'^"{name}[^\n]*(?:Runnable|Native)\b.*?(?=^\s*$)', last, re.S | re.M)[:2]:
                    print(readable(t[:2500]), flush=True)
    adb('logcat', '-b', 'all', '-c')
    return bool(hits)


def network(on):
    for c in ('wifi', 'data'):
        sh(f'svc {c} {"enable" if on else "disable"}')
    if API >= 30:
        sh(f'cmd connectivity airplane-mode {"disable" if on else "enable"}')
    time.sleep(4)


def scan_files():
    if API >= 29:
        sh('content call --uri content://media --method scan_volume --arg external_primary')
    else:
        for f in ('Download/robot-sample.pdf', 'Pictures/robot-photo.jpg'):
            sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/{f}')
    time.sleep(3)


def samples():
    """A 6-page PDF: real text plus a detailed colour picture on every page, about 3 MB."""
    import random
    objs = [b'<</Type/Catalog/Pages 2 0 R>>', b'', b'<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>']
    kids = []
    for i in range(6):
        rnd = random.Random(i)
        im = Image.effect_noise((1500, 1000), 60).convert('RGB')
        d = ImageDraw.Draw(im, 'RGBA')
        for _ in range(60):
            x, y, r = rnd.randrange(1500), rnd.randrange(1000), rnd.randrange(20, 220)
            d.ellipse((x - r, y - r, x + r, y + r), fill=tuple(rnd.randrange(256) for _ in range(3)) + (110,))
        b = io.BytesIO()
        im.filter(ImageFilter.GaussianBlur(0.7)).save(b, 'JPEG', quality=88)
        if i == 0:
            im.save('robot-photo.jpg', quality=92)
        j = b.getvalue()
        text = ''.join(f'1 0 0 1 50 {800 - 18 * k} Tm (Page {i + 1} line {k + 1}: name, address and declaration) Tj ' for k in range(20))
        c = f'BT /F 12 Tf {text}ET q 480 0 0 320 50 60 cm /I Do Q'.encode()
        n = len(objs) + 1
        kids.append(n)
        objs += [
            f'<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Resources<</Font<</F 3 0 R>>/XObject<</I {n + 1} 0 R>>>>/Contents {n + 2} 0 R>>'.encode(),
            f'<</Type/XObject/Subtype/Image/Width 1500/Height 1000/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length {len(j)}>>stream\n'.encode() + j + b'\nendstream',
            f'<</Length {len(c)}>>stream\n'.encode() + c + b'\nendstream',
        ]
    objs[1] = ('<</Type/Pages/Count 6/Kids[%s]>>' % ' '.join(f'{k} 0 R' for k in kids)).encode()
    out, pos = b'%PDF-1.4\n', []
    for i, o in enumerate(objs):
        pos.append(len(out))
        out += f'{i + 1} 0 obj'.encode() + o + b'\nendobj\n'
    x = len(out)
    out += f'xref\n0 {len(objs) + 1}\n0000000000 65535 f \n'.encode() + b''.join(b'%010d 00000 n \n' % p for p in pos)
    out += f'trailer<</Size {len(objs) + 1}/Root 1 0 R>>\nstartxref\n{x}\n%%EOF'.encode()
    open('robot-sample.pdf', 'wb').write(out)
    return len(out)


def start(how=''):
    """Opens the app exactly as its launcher icon does."""
    say(sh(f'am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {how or "-f 0x10200000"} -n {ACT}').strip().splitlines()[-1:])
    time.sleep(4)


def reopen_flow():
    """First opened with "Open" in the Play Store, later from its icon: it must stay one screen."""
    sh(f'am force-stop {PKG}')
    start(f'-f 0x10000000 -p {PKG}')  # The store names the package in its intent, the icon does not.
    for _ in range(5):
        sh('input keyevent KEYCODE_HOME')
        time.sleep(1.5)
        start()
    n = len(set(re.findall(r'Hist\s+#\d+: ActivityRecord\{(\w+) [^}]*MainActivity', sh('dumpsys activity activities'))))
    say('opened from the store, then 5 times from the icon: screens open =', n)
    if n != 1:
        problems.append(f'reopening the app piled up {n} screens')
    sh('input keyevent KEYCODE_MENU')  # Some keyboards and old phones have this key; the app has no menu to open.
    time.sleep(2)
    focus = re.findall(r'mCurrentFocus=(.*)', sh('dumpsys window'))
    say('after a MENU key, in front:', [f.strip() for f in focus][-1:])
    if any('AtchDlg' in f for f in focus):
        problems.append('a MENU key opens an empty menu that takes the focus')


def old_flow():
    """1.1.x, for comparison: no direct size question after the pick."""
    tap(r'^Reduce a PDF file$')
    time.sleep(3)
    if not find(r'robot-sample'):
        tap(r'^Show roots$', timeout=10, optional=True)
        tap(r'^Downloads?$', timeout=10, optional=True)
    pick(r'^robot-sample.pdf$', r'^(Create file|Max file size|Save / Share)$')
    tap(r'^Save / Share$', timeout=60)
    tap(r'^Create file$', timeout=20)
    result('3_result')
    OLD.append(True)


def compress_flow(size):
    start()
    shot('1_start')
    if not find(r'^Compress PDF$') or find(r'^(OK|Got it|Close)$'):
        tap(r'^(OK|Got it|Close|Start)$', timeout=8, optional=True)
    if not find(r'^Compress PDF$') and find(r'^Reduce a PDF file$'):
        return old_flow()
    tap(r'^Compress PDF$')
    time.sleep(3)
    if not find(r'robot-sample'):
        shot('2_picker')
        tap(r'^Show roots$', timeout=10, optional=True)
        tap(r'^Downloads?$', timeout=10, optional=True)
    pick(r'^robot-sample.pdf$', r'^(Create file|Max file size)$')
    tap(r'^Create file$', timeout=90)
    texts = result('3_result')
    if not any('→' in t for t in texts):
        problems.append(f'no before/after size on the result: {texts[:14]}')
    if not any('Text can still be selected' in t for t in texts):
        problems.append(f'text was not kept: {texts[:14]}')
    before = set(sh('ls /sdcard/Download').split('\n'))
    tap(r'^Save to device$')
    tap(r'^SAVE$')
    time.sleep(4)
    shot('4_saved')
    listing = sh('ls -l /sdcard/Download')
    new = [f.strip() for f in sh('ls /sdcard/Download').split('\n') if f not in before and f.strip()]
    say('new files:', new)
    if not new:
        problems.append(f'nothing was saved: {listing}')
        return
    adb('pull', f'/sdcard/Download/{new[0]}', 'saved.pdf')
    n = os.path.getsize('saved.pdf')
    r, s = PdfReader('saved.pdf'), PdfReader('robot-sample.pdf')
    same = [a.extract_text() == b.extract_text() for a, b in zip(r.pages, s.pages)]
    say(f'saved PDF: {size} -> {n} bytes, pages {len(r.pages)}, same text {all(same)}')
    if n > 200_000 or len(r.pages) != 6 or not all(same):
        problems.append(f'wrong file: {n} bytes, {len(r.pages)} pages, same text {same}')


def close_in_background():
    """What Android does to an app behind another one when a phone runs short of memory."""
    pid = sh(f'pidof {PKG}').strip()
    sh(f'am kill {PKG}')
    time.sleep(2)
    if sh(f'pidof {PKG}').strip() == pid:
        sh(f'su 0 kill -9 {pid}')
        time.sleep(2)
    say(f'app closed behind the picker: process {pid} -> {sh(f"pidof {PKG}").strip() or "none"}')


def home():
    """Leaves the result, the size sheet, the document and the demo ad that may follow a finished file."""
    seen = []
    for _ in range(16):
        ns = nodes()
        if find(r'^Photos$', ns) and not find(r'^(Close|Create file)$', ns):
            break
        ad = 'com.google.android.gms.ads.AdActivity' in ''.join(re.findall(r'mCurrentFocus=.*', sh('dumpsys window')))
        seen.append('ad' if ad else next((label(n) for n in ns if label(n)), '-')[:24])
        if ad:
            time.sleep(3)  # A full-screen ad can be left only after some seconds.
        sh('input keyevent KEYCODE_BACK')
        time.sleep(2)
    say('back to the home screen through', seen)


def killed_flow():
    """Runs right after compress_flow: Android closes the app while a system screen is in front. Nothing may get lost."""
    listing = lambda: {f.strip() for f in sh('ls /sdcard/Download').split('\n') if f.strip()}
    before = listing()
    tap(r'^Save to device$')
    time.sleep(2)
    close_in_background()
    tap(r'^SAVE$')
    time.sleep(6)
    shot('4b_saved_after_close')
    new = sorted(listing() - before)
    say('closed while saving: new files', new, 'on screen:', [label(n) for n in nodes() if label(n)][:14])
    if not new:
        problems.append('closed while saving: the finished file was lost')
    else:
        adb('pull', f'/sdcard/Download/{new[0]}', 'saved2.pdf')
        if open('saved2.pdf', 'rb').read() != open('saved.pdf', 'rb').read():
            problems.append(f'closed while saving: a different file, {os.path.getsize("saved2.pdf")} bytes')
    start()
    home()
    tap(r'^Compress PDF$')
    time.sleep(3)
    if not find(r'robot-sample'):
        tap(r'^Show roots$', timeout=10, optional=True)
        tap(r'^Downloads?$', timeout=10, optional=True)
    close_in_background()
    pick(r'^robot-sample.pdf$', r'^(Create file|Max file size)$')
    if tap(r'^Create file$', timeout=60, optional=True):
        result('4c_picked_after_close')
    else:
        shot('4c_picked_after_close')
        problems.append(f'closed while picking a PDF: it did not open, on screen {[label(n) for n in nodes() if label(n)][:14]}')


def within_limit(texts):
    """True for a result line such as "1 file · 192 KB (limit 200 KB)" that keeps its limit."""
    m = next((re.search(r'([\d.]+) KB \(limit (\d+) KB\)', t) for t in texts if '(limit' in t), None)
    return bool(m) and float(m.group(1)) <= int(m.group(2))


def photo_flow():
    start()
    home()
    tap(r'^Photos$')
    time.sleep(4)
    shot('7_photo_picker')
    if find(r'robot-photo'):
        pick(r'robot-photo', r'^(Create file|Max file size)$')
    else:
        say('photo picker:', [label(n) for n in nodes() if label(n)][:14])
        tap(r'^(Photo|Media|Image)\b.*(taken|\d)', timeout=20)
        tap(r'^(Add|Done|Select|Open)\b', timeout=10, optional=True)
    tap(r'^Create file$', timeout=60)
    texts = result('8_photo_result', 60)
    if not within_limit(texts) or not any('→' in t for t in texts):
        problems.append(f'photo: {texts[:14]}')


def share_flow():
    """Runs right after compress_flow: shares its result (199 KB) back into the app, as another app would."""
    sh('input keyevent KEYCODE_HOME')
    say(sh(f'am start -W -a android.intent.action.SEND -t application/pdf '
           f'--eu android.intent.extra.STREAM content://{PKG}.files/exports/robot-sample.pdf -n {ACT}').strip().splitlines()[:2])
    hit = tap(r'^Create file$', timeout=40, optional=True)
    shot('5_shared')
    app_log()
    if not hit:
        problems.append('shared PDF: the size sheet did not open')
        return
    texts = result('6_shared_result', 60)
    if not within_limit(texts) or not any('already within the limit' in t for t in texts):
        problems.append(f'shared PDF: {texts[:14]}')


def memory(stage):
    """What the app holds on to: a rising number of activities, views or web views means a leak."""
    sh('input keyevent KEYCODE_HOME')
    time.sleep(15)  # Ads still on the way arrive, or give up.
    for _ in range(2):  # Ask the app to collect garbage first (images without the Play Store allow it).
        sh(f'su 0 kill -10 $(pidof {PKG})')
        time.sleep(3)
    x = sh(f'dumpsys meminfo {PKG}')
    get = lambda k: (re.search(rf'{k}:\s*(\d+)', x) or [0, '?'])[1]
    say(f'memory after {stage}: total {get("TOTAL PSS") if "TOTAL PSS" in x else get("TOTAL")} KB, java {get("Java Heap")}, native {get("Native Heap")}, '
        f'graphics {get("Graphics")}, views {get("Views")}, windows {get("ViewRootImpl")}, contexts {get("AppContexts")}, activities {get("Activities")}, web views {get("WebViews")}')


def stuck():
    """The random taps stopped moving: whose fault is it? Prints what is in front and what each side is doing."""
    shot('9_stuck')
    keep = re.compile(r'mCurrentFocus|mFocusedApp|mResumedActivity|mInputMethodTarget|Application Not Responding')
    print('\n'.join(l.strip() for l in sh('dumpsys window; dumpsys activity activities').splitlines() if keep.search(l)), flush=True)
    print(sh('dumpsys input | grep -A40 "Input Dispatcher State"')[:4000], flush=True)
    for name in (PKG, 'com.android.commands.monkey'):
        pid = (sh(f'pidof {name}').split() or ['0'])[0]
        trace = sh(f'su 0 debuggerd -j {pid}', timeout=60)
        m = re.search(r'^"main" .*?(?=^\s*$)', trace, re.S | re.M)
        print(f'--- {name} {pid}\n' + readable(m.group(0)[:5000] if m else trace[:1500]), flush=True)


def monkey(seed):
    if not os.environ.get('HEAP'):  # Every round starts from the same place, except when memory is what we look at.
        sh(f'am force-stop {PKG}')
    start()
    t0 = time.time()
    # Trouble in other apps of a slow emulator must not end the run; ours is read from the system log.
    cmd = (f'monkey -p {PKG} -s {seed} --ignore-crashes --ignore-timeouts --ignore-security-exceptions '
           f'--throttle 100 --pct-syskeys 2 --pct-appswitch 4 --pct-anyevent 0 -v {EVENTS}')
    if API == 29:
        # No MENU key here: Android 10 itself stops answering keys once an empty menu opens, and the full-screen
        # page of the ads library still opens one (ours does not, see reopen_flow). Phones do not have this key.
        cmd = cmd.replace('--pct-syskeys', '--pct-majornav 0 --pct-syskeys')
    with open('monkey.txt', 'w') as f:
        p = subprocess.Popen(['adb', 'shell', cmd], stdout=f, stderr=subprocess.STDOUT)
    sent, moved = 0, time.time()
    while p.poll() is None:
        time.sleep(3)
        log = open('monkey.txt', encoding='utf-8', errors='replace').read()
        n = int((re.findall(r'Sending event #(\d+)', log) or [0])[-1])  # One line for every 100 events.
        if n != sent:
            sent, moved = n, time.time()
        elif time.time() - moved > 90:
            say(f'random taps, seed {seed}: stuck after event {n}, {len(log)} characters of output')
            print(log[-3000:], flush=True)
            stuck()
            sh('pkill -9 -f com.android.commands.monkey')
            p.kill()
            break
    out = open('monkey.txt', encoding='utf-8', errors='replace').read()
    done = re.search(r'Events injected: (\d+)', out)
    say(f'random taps, seed {seed}:', done.group(0) if done else out[-600:], f'in {time.time() - t0:.0f} s')
    bad = 'aborted due to error' in out
    if bad or not done or int(done.group(1)) != EVENTS:
        problems.append(f'random taps, seed {seed}: the run stopped early')
        print(out[-5000:], flush=True)
    shot(f'9_monkey_{seed}')


adb('logcat', '-b', 'all', '-c')
adb('logcat', '-G', '8M')
# The switch Google's own test devices have: the app shows demo ads there.
sh('settings put system firebase.test.lab true')
say('test device switch:', sh('settings get system firebase.test.lab').strip())
size = samples()
adb('push', 'robot-sample.pdf', '/sdcard/Download/robot-sample.pdf')
sh('mkdir -p /sdcard/Pictures')
adb('push', 'robot-photo.jpg', '/sdcard/Pictures/robot-photo.jpg')
if API < 33:  # Pickers before Android 13 may open in Downloads.
    adb('push', 'robot-photo.jpg', '/sdcard/Download/robot-photo.jpg')
scan_files()
for name, step in (('compress', lambda: compress_flow(size)), ('closed', killed_flow), ('share', share_flow), ('photo', photo_flow), ('reopen', reopen_flow)):
    if OLD:
        continue
    try:
        network(False)
        step()
    except Exception as e:
        problems.append(f'{name}: {e}')
    crashed(name)
memory('the flows')
network(True)
time.sleep(10)
for seed in SEEDS:
    try:
        monkey(seed)
    except Exception as e:
        problems.append(f'random taps {seed}: {e}')
    crashed(f'random taps {seed}')
    memory(f'random taps {seed}')
if os.environ.get('HEAP'):  # Emulator images without the Play Store allow a heap dump of any app.
    pid = sh(f'pidof {PKG}').strip()
    sh(f'am dumpheap {pid} /data/local/tmp/app.hprof', timeout=300)
    time.sleep(25)
    say(adb('pull', '/data/local/tmp/app.hprof', 'app.hprof', timeout=600).strip().splitlines()[-1:])
say('PROBLEMS' if problems else 'ALL GOOD', *problems)
sys.exit(1 if problems else 0)
