"""Drives the real APK on an emulator: records, pauses, changes speed, exports, and measures the saved videos."""
import functools
import hashlib
import http.server
import json
import pathlib
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

from PIL import Image, ImageStat

PKG = "io.github.shekhmuhsen.opendashcam.test"
SERVICE = f"{PKG}/io.github.shekhmuhsen.opendashcam.service.RecordingService"
OUT = pathlib.Path("smoke")
problems = []


def adb(*args, check=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=120)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout}{r.stderr}")
    return r.stdout


def sh(cmd, check=True):
    return adb("shell", cmd, check=check)


def nodes():
    sh("uiautomator dump /sdcard/ui.xml", check=False)
    text = sh("cat /sdcard/ui.xml", check=False)
    return list(ET.fromstring(text[text.index("<?xml"):]).iter("node")) if "<?xml" in text else []


def tap(pattern, tries=8, need=True):
    for _ in range(tries):
        # Slow emulators show this about Android itself. An answer about our app still fails the test.
        texts = [n.get("text", "") for n in nodes()]
        if any("responding" in t and "OpenDashCam" not in t for t in texts):
            print("emulator:", texts)
            for n in nodes():
                if n.get("text") == "Wait":
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(8)
        for n in sorted(nodes(), key=lambda n: int(re.findall(r"\d+", n.get("bounds"))[1])):
            if re.search(pattern, n.get("text", "") + "|" + n.get("content-desc", "")):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                return True
        time.sleep(1)
    if need:
        shot("not-found")
        raise SystemExit(f"FAIL: '{pattern}' not on screen: {[n.get('text') for n in nodes() if n.get('text')]}")
    return False


def shot(name):
    (OUT / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def log():
    return adb("logcat", "-d", "-s", "OpenDashCam:*", "AndroidRuntime:E")


def wait_log(text, count=1, seconds=45):
    end = time.time() + seconds
    while time.time() < end:
        if log().count(text) >= count:
            return
        time.sleep(1)
    shot("failure")
    raise SystemExit(f"FAIL: '{text}' did not appear {count} time(s)")


def send(action):
    sh(f"am startservice -n {SERVICE} -a {action}")


def drive(stop):
    """Drives north through Dhaka at about 50 km/h."""
    lat = 23.75
    while not stop.is_set():
        subprocess.run(["adb", "emu", "geo", "fix", "90.3950", f"{lat:.6f}", "12", "8", "27"], capture_output=True)
        lat += 0.000125
        stop.wait(1)


def blank(name, box=None):
    image = Image.open(OUT / f"{name}.png").convert("L")
    return ImageStat.Stat(image.crop(box) if box else image).stddev[0] < 5


def check(ok, text):
    print(("ok    " if ok else "WRONG ") + text)
    if not ok:
        problems.append(text)


def probe(path):
    out = subprocess.check_output(["ffprobe", "-v", "error", "-show_entries", "format=duration:stream=codec_name,width,height", "-of", "default=nw=1", str(path)], text=True)
    return float(re.search(r"duration=([\d.]+)", out)[1]), " ".join(re.findall(r"(?:codec_name|width|height)=(\S+)", out))


def version():
    return re.search(r"versionName=(\S+)", sh(f"dumpsys package {PKG}"))[1]


def update_test():
    """Offers a newer build from this computer. The app must find it, and install it by itself in the background."""
    apk = pathlib.Path(sys.argv[2])
    folder = pathlib.Path("update"); folder.mkdir(exist_ok=True)
    (folder / "app.apk").write_bytes(apk.read_bytes())

    def offer(digest):
        (folder / "latest.json").write_text(json.dumps({"tag_name": "v0.0.2", "assets": [{
            "name": "app.apk", "size": apk.stat().st_size, "digest": f"sha256:{digest}", "browser_download_url": "http://127.0.0.1:8099/app.apk"}]}))
    good = hashlib.sha256(apk.read_bytes()).hexdigest()
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 8099), functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(folder)))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", "tcp:8099", "tcp:8099")
    page = f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity --ez update true"

    # By hand, with a wrong checksum first: nothing may be installed.
    sh(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    offer("0" * 64)
    sh(page); tap(r"^Check for updates\|"); wait_log("Update found 0.0.2"); time.sleep(2); shot("9-update")
    tap(r"^Update now"); wait_log("The checksum is wrong")
    check(version() == "0.0.1-test", "an update with a wrong checksum is refused")

    # By itself: a fresh start runs the daily check, and the app must wait while it is on the screen.
    offer(good)
    sh(f"am force-stop {PKG}"); sh(f"pm clear {PKG}"); sh(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS", check=False)
    sh(page); time.sleep(20)
    check(version() == "0.0.1-test", "no update while the app is open")
    sh("input keyevent KEYCODE_HOME")
    end = time.time() + 90
    while time.time() < end and version() != "0.0.2-test":
        time.sleep(2)
    check(version() == "0.0.2-test", f"updated by itself without a question: {version()}")
    if version() == "0.0.2-test":
        wait_log("Updated to 0.0.2")
        sh("cmd statusbar expand-notifications"); time.sleep(2); shot("9-updated"); sh("cmd statusbar collapse")
        sh(page); time.sleep(4)
        check(sh(f"pidof {PKG}", check=False).strip() != "", "the new version starts")
    server.shutdown()


def main():
    OUT.mkdir(exist_ok=True)
    adb("root", check=False)
    adb("wait-for-device")
    time.sleep(45)  # A new emulator is still busy after it reports that it has started.
    adb("install", "-r", "-g", sys.argv[1])
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    adb("logcat", "-c", check=False)
    sh(f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity")
    tap(r"^Continue\|", need=False)
    time.sleep(5)
    shot("1-ready")
    stop = threading.Event()
    threading.Thread(target=drive, args=(stop,), daemon=True).start()

    # Trip 1: normal speed, driving screen, floating window, pause, impact.
    tap(r"^REC\|")
    wait_log("Recording started")
    time.sleep(12)
    shot("2-driving")
    sh("input keyevent KEYCODE_HOME")
    wait_log("Floating window shown")
    time.sleep(8)
    shot("3-floating")
    x, y, w, h = map(int, re.findall(r"Floating camera at (\d+),(\d+) size (\d+)x(\d+)", log())[-1])
    check(not blank("3-floating", (x + w // 4, y + h // 3, x + w - 8, y + h - 8)), "floating camera shows a picture")
    for i in (1, 2, 3):
        send("toggle"); wait_log("Paused", i); time.sleep(3)
        send("toggle"); wait_log("Resumed", i); time.sleep(4)
    send("photo"); send("highlight"); send("impact")
    time.sleep(6)
    # Stop from the floating window asks first. The window is not visible to uiautomator, so its places come from the log.
    def middle(name):
        x, y, w, h = map(int, re.findall(rf"Floating {name} at (\d+),(\d+) size (\d+)x(\d+)", log())[-1])
        return x + w // 2, y + h // 2, w
    x, y, _ = middle("stop")
    ask = f"input tap {x} {y}; sleep 1; "
    sh(ask); wait_log("Floating confirm"); shot("3-floating-stop")
    time.sleep(9)
    check("Trip saved" not in log(), "one tap on Stop does not end the recording")
    x, y, w = middle("confirm")
    sh(ask + f"input tap {x + int(w * 1.1)} {y}"); time.sleep(10)
    check("Trip saved" not in log(), "No keeps recording")
    sh(ask + f"input tap {x} {y}"); wait_log("Trip saved")
    check(True, "Stop works in the floating window")
    # Trips 2 and 3: faster recording.
    for n, speed in ((2, "5x"), (3, "10x")):
        sh(f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity")
        time.sleep(2)
        for _ in range(4):
            if tap(rf"^{speed}\|", 1, need=False):
                break
            chip = next((n for n in nodes() if re.fullmatch(r"\d+x", n.get("text", ""))), None)
            if chip is not None:
                y1, y2 = map(int, re.findall(r"\d+", chip.get("bounds"))[1::2])
                sh(f"input swipe 900 {(y1 + y2) // 2} 200 {(y1 + y2) // 2} 300")
        time.sleep(1)
        tap(r"^REC\|")
        wait_log("Recording started", n)
        time.sleep(30)
        shot(f"4-speed-{speed}")
        send("stop"); wait_log("Trip saved", n)
    stop.set()

    text = log()
    clips = re.findall(r"Clip saved (\S+) speed ([\d.]+) real (\d+) video (\d+) bytes (\d+) (\S+)", text)
    adb("pull", f"/sdcard/Android/data/{PKG}/files/clips", str(OUT))
    speeds = set()
    for name, speed, real, video, size, shape in clips:
        path = next(OUT.rglob(name), None)
        if path is None:
            check(False, f"{name} is missing"); continue
        seconds, streams = probe(path)
        want = int(real) / 1000 / float(speed)
        speeds.add(float(speed))
        check(abs(seconds - want) <= 0.5, f"{speed}x real {int(real) / 1000:.1f}s -> {seconds:.2f}s, expected {want:.2f}s, {int(size) / 1000:.0f} kB, {streams}")
        if float(speed) == 1:
            check("aac" in streams, "1x clip has sound")
            if seconds > 3:
                last = float(subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "packet=pts_time", "-of", "csv=p=0", str(path)], text=True).split()[-1].strip(","))
                check(abs(last - want) < 1.0, f"sound ends at {last:.2f}s")
        if abs(seconds - want) > 0.3:
            print(subprocess.check_output(["ffprobe", "-v", "error", "-count_packets", "-show_entries", "stream=codec_name,start_time,duration,nb_read_packets", "-of", "csv", str(path)], text=True))
            for s in "va":
                pts = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", s, "-show_entries", "packet=pts_time", "-of", "csv=p=0", str(path)], text=True).split()
                print("      ", s, pts[:3], pts[-3:])
    check({1.0, 5.0, 10.0} <= speeds, f"speeds recorded: {sorted(speeds)}")
    check("Map picture ready" in text, "map tiles are drawn in the video")
    check(len(clips) >= 7, f"{len(clips)} clips saved")

    # Join a whole trip without re-encoding.
    sh(f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity")
    time.sleep(2); shot("5-ready-again")
    tap(r"^Recordings\|"); time.sleep(3); shot("5-recordings")
    # The newest recording is short. When it has ended, its controls stay on the screen.
    tap(r"\|Play recording$"); wait_log("Player ready seekable true"); wait_log("Player ended")
    time.sleep(2); shot("5-player")
    bar = next((n for n in nodes() if n.get("resource-id", "").endswith("exo_progress")), None)
    check(bar is not None, "player shows its time bar")
    if bar is not None:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", bar.get("bounds")))
        sh(f"input tap {x1 + (x2 - x1) // 3} {(y1 + y2) // 2}"); wait_log("Player moved to")
        moved = int(re.findall(r"Player moved to (\d+)", log())[-1])
        length = int(re.findall(r"Player ready seekable true length (\d+)", log())[-1])
        check(0.15 < moved / length < 0.5, f"jump inside the video: {moved} of {length} ms")
        wait_log("Player ended", 2)
    check("Clip cannot be played" not in log(), "clips play")
    sh("input keyevent KEYCODE_BACK"); time.sleep(2)
    tap(r"km/h\|"); time.sleep(3); shot("6-trip")
    tap(r"^Save to phone\|")
    end = time.time() + 60
    while time.time() < end and ".mp4" not in sh("ls /sdcard/Movies/OpenDashCam", check=False):
        time.sleep(2)
    time.sleep(2)
    adb("pull", "/sdcard/Movies/OpenDashCam", str(OUT / "movies"), check=False)
    movie = next((OUT / "movies").rglob("*.mp4"), None)
    check(movie is not None, "trip exported to Movies")
    if movie:
        print("exported", probe(movie))
    check(".jpg" in sh("ls /sdcard/Pictures/OpenDashCam", check=False), "photo saved")
    sh("input keyevent KEYCODE_BACK"); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
    for page in ("Map", "Settings", "Check"):
        sh(f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity")
        if tap(rf"^{page}\|", 3, need=False):
            time.sleep(6 if page == "Map" else 2); shot(f"7-{page.lower()}"); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
        else:
            check(False, f"{page} page did not open")
    if clips:
        first = next(OUT.rglob(clips[0][0]))
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-sseof", "-1", "-i", str(first), "-frames:v", "1", str(OUT / "8-video-frame.png")])
    update_test()
    check("FATAL EXCEPTION" not in log(), "no crash")
    for old in OUT.rglob("*.mp4"):
        old.unlink()
    if problems:
        raise SystemExit("FAIL: " + "; ".join(problems))
    print("PASS")


try:
    main()
finally:
    OUT.mkdir(exist_ok=True)
    text = log()
    print(text[-7000:])
    (OUT / "logcat.txt").write_text(adb("logcat", "-d", check=False), encoding="utf8")
