"""Smoke test on an Android emulator: drives the Stop-loss app through adb and saves screenshots and notes."""
import os, re, subprocess, time
import xml.etree.ElementTree as ET

OUT = "shots"
os.makedirs(OUT, exist_ok=True)
log = open(f"{OUT}/steps.txt", "w")


def adb(*a):
    return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=60).stdout


def note(m):
    print(m, flush=True)
    log.write(m + "\n")
    log.flush()


def raw_nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    x = adb("exec-out", "cat", "/sdcard/ui.xml")
    try:
        return list(ET.fromstring(x).iter("node"))
    except Exception:
        return []


def nodes():
    """The screen's elements. A slow emulator sometimes shows "isn't responding" for another app: wait it out."""
    for _ in range(5):
        ns = raw_nodes()
        anr = any("isn't responding" in (n.get("text") or "") for n in ns)
        if not anr:
            return ns
        for n in ns:
            if (n.get("text") or "") == "Wait":
                x, y = center(n)
                adb("shell", "input", "tap", str(x), str(y))
                note("dismissed an 'isn't responding' dialog")
        time.sleep(3)
    return raw_nodes()


def label(n):
    return (n.get("text") or "") or (n.get("content-desc") or "")


def texts():
    return [label(n) for n in nodes() if label(n)]


def find(want, exact=False):
    for n in nodes():
        for t in (n.get("text") or "", n.get("content-desc") or ""):
            if (t == want) if exact else (want.lower() in t.lower()):
                return n
    return None


def center(n):
    a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
    return (a + c) // 2, (b + d) // 2


def tap(want, exact=False, wait=15):
    end = time.time() + wait
    while time.time() < end:
        n = find(want, exact)
        if n is not None:
            x, y = center(n)
            adb("shell", "input", "tap", str(x), str(y))
            note(f"tap '{want}' at {x},{y}")
            time.sleep(2)
            return True
        time.sleep(1.5)
    note(f"NOT FOUND: '{want}'")
    return False


def wait_for(want, wait=40):
    end = time.time() + wait
    while time.time() < end:
        if find(want) is not None:
            return True
        time.sleep(2)
    note(f"did not appear in {wait}s: '{want}'")
    return False


def shot(name):
    png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    open(f"{OUT}/{name}.png", "wb").write(png)
    note(f"SCREEN {name}: " + " | ".join(texts())[:2500])


def keyboard_down():
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        adb("shell", "input", "keyevent", "4")
        time.sleep(1)


def swipe_up():
    adb("shell", "input", "swipe", "540", "1800", "540", "600", "400")
    time.sleep(1.5)


def alive():
    ok = adb("shell", "pidof", "com.stoploss.app").strip() != ""
    if not ok:
        note("APP NOT RUNNING (crash?)")
    return ok


def add_stock(query, pick, buy=None, name="", no_target=False):
    tap("Add", exact=True)
    tap("Search company")
    adb("shell", "input", "text", query.replace(" ", "%s"))
    wait_for(pick, 25)
    shot(f"{name}-search")
    tap(pick)
    time.sleep(10)  # today's price fills "Bought at", Auto stop loads
    if buy:
        if tap("Bought at"):
            adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
            for _ in range(14):
                adb("shell", "input", "keyevent", "67")
            adb("shell", "input", "text", buy)
    keyboard_down()
    if no_target and tap("More options"):
        n = find("Profit alert", exact=True)
        if n is not None:
            _, y = center(n)
            adb("shell", "input", "tap", "980", str(y))   # the switch at the right end of that row
            note("turned off Profit alert")
            time.sleep(1)
    shot(f"{name}-filled")
    if not tap("Start watching"):
        swipe_up()
        tap("Start watching")


note("== launch")
time.sleep(20)  # let the emulator settle after boot
adb("shell", "input", "keyevent", "3")
time.sleep(3)
adb("shell", "monkey", "-p", "com.stoploss.app", "-c", "android.intent.category.LAUNCHER", "1")
time.sleep(8)
shot("01-home-empty")
alive()

note("== add a stock by company name")
add_stock("reliance", "· NSE", name="02-add-reliance")
time.sleep(25)
shot("03-home-with-stock")
alive()

note("== refresh")
tap("Refresh", exact=True)
time.sleep(15)
shot("04-after-refresh")

note("== stock screen")
tap("Reliance")
time.sleep(4)
shot("05-stock-screen")
swipe_up()
shot("06-stock-screen-lower")
adb("shell", "input", "keyevent", "4")
time.sleep(2)

note("== a stock set to hit its stop at once, to see the alert")
add_stock("tcs", "· NSE", buy="99999", name="07-add-tcs-high-buy")
time.sleep(25)
shot("08-home-after-stop-hit")
adb("shell", "cmd", "statusbar", "expand-notifications")
time.sleep(3)
shot("09-notification-shade")
adb("shell", "cmd", "statusbar", "collapse")
time.sleep(2)
alive()

note("== new high: a stock bought far below today's price, profit alert off")
add_stock("infosys", "· NSE", buy="100", name="16-add-infy-low-buy", no_target=True)
time.sleep(25)
shot("17-home-after-new-high")
tap("Refresh", exact=True)
time.sleep(20)
shot("18-after-refresh-no-repeat")
count = sum(1 for t in texts() if "new high" in t.lower())
note(f"new-high lines on the home screen after refresh: {count}")
adb("shell", "cmd", "statusbar", "expand-notifications")
time.sleep(3)
shot("19-notification-new-high")
adb("shell", "cmd", "statusbar", "collapse")
time.sleep(2)

note("== IPO tab")
tap("IPOs", exact=True)
wait_for("NSE", 40)
time.sleep(5)
shot("10-ipos")
swipe_up()
shot("11-ipos-lower")
opened = False
for w in ("Till ", "Closes today", "Opens ", "Listed ", "Closed"):
    if find(w) is not None:
        opened = tap(w)
        break
if opened:
    time.sleep(3)
    shot("12-ipo-detail")
    swipe_up()
    shot("13-ipo-detail-lower")
    swipe_up()
    shot("14-ipo-detail-bottom")
    adb("shell", "input", "keyevent", "4")
    time.sleep(2)
else:
    note("no IPO row to open")

note("== check for update")
for _ in range(4):
    adb("shell", "input", "swipe", "540", "600", "540", "1800", "300")   # back to the top
    time.sleep(1)
tap("Stocks", exact=True)
for _ in range(3):
    swipe_up()
tap("Check for update")
time.sleep(4)
shot("15-check-update")
alive()
note("== done")
