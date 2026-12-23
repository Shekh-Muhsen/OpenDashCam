"""Records, pauses and stops with the real APK on an emulator, then measures the saved video."""
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from PIL import Image, ImageStat

PKG = "io.github.shekhmuhsen.opendashcam.test"
SERVICE = f"{PKG}/io.github.shekhmuhsen.opendashcam.LabService"
OUT = pathlib.Path("smoke")
RECORD, PAUSE = 10, 6


def adb(*args, check=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=90)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout}{r.stderr}")
    return r.stdout


def sh(cmd, check=True):
    return adb("shell", cmd, check=check)


def nodes():
    sh("uiautomator dump /sdcard/ui.xml", check=False)
    text = sh("cat /sdcard/ui.xml", check=False)
    return list(ET.fromstring(text[text.index("<?xml"):]).iter("node")) if "<?xml" in text else []


def tap(pattern, tries=10, scroll=False):
    for _ in range(tries):
        for n in nodes():
            if re.search(pattern, n.get("text", ""), re.I):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                return True
        if scroll:
            sh("input swipe 300 900 300 400 300")
        time.sleep(1)
    return False


def shot(name):
    (OUT / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def log():
    return adb("logcat", "-d", "-s", "OpenDashCam:*", "AndroidRuntime:E")


def wait_log(text, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        if text in log():
            return
        time.sleep(1)
    shot("failure")
    raise SystemExit(f"FAIL: '{text}' never appeared.\n{log()}")


def check_camera_picture():
    """The floating camera must show a real picture; a dead camera is one flat colour."""
    x, y, w, h = map(int, re.findall(r"Floating camera at (\d+),(\d+) size (\d+)x(\d+)", log())[-1])
    patch = Image.open(OUT / "3-floating.png").convert("L").crop((x + w // 4, y + h // 3, x + w - 8, y + h - 8))
    spread = ImageStat.Stat(patch).stddev[0]
    print(f"Camera picture spread {spread:.1f}")
    if spread < 5:
        raise SystemExit(f"FAIL: the floating camera picture is blank\n{log()}")


def main():
    OUT.mkdir(exist_ok=True)
    adb("root", check=False)
    adb("wait-for-device")
    adb("install", "-r", "-g", sys.argv[1])
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    adb("logcat", "-c", check=False)
    sh(f"am start -W -n {PKG}/io.github.shekhmuhsen.opendashcam.MainActivity")
    time.sleep(5)
    shot("1-setup")
    if not tap(r"^Test C", scroll=True):
        shot("failure")
        raise SystemExit(f"FAIL: Test C button not found.\n{log()}")
    time.sleep(3)
    shot("2-consent")
    if "Recording started" not in log():
        tap(r"^(start now|start|start recording|share screen|record screen|next)$")
    wait_log("Recording started")
    sh("input keyevent KEYCODE_HOME")
    wait_log("Floating window shown")
    time.sleep(RECORD)
    shot("3-floating")
    sh(f"am startservice -n {SERVICE} -a toggle")
    wait_log("Paused")
    time.sleep(PAUSE)
    shot("4-paused")
    sh(f"am startservice -n {SERVICE} -a toggle")
    wait_log("Resumed")
    time.sleep(RECORD)
    sh(f"am startservice -n {SERVICE} -a stop")
    wait_log("Saved ODC_")
    text = log()
    print(text)
    if "FATAL EXCEPTION" in text:
        raise SystemExit("FAIL: the app crashed")
    adb("pull", "/sdcard/Movies/OpenDashCam", str(OUT))
    video = next(OUT.rglob("*.mp4"))
    seconds = float(subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(video)], text=True))
    clock = [int(m) * 60 + int(s) for m, s in re.findall(r"Saved ODC_.* (\d+):(\d+)", text)][-1]
    print(f"Video {seconds:.1f} s, app timer {clock} s")
    if abs(seconds - clock) > 2.5:
        raise SystemExit("FAIL: video length does not match the recorded time")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-ss", "4", "-i", str(video), "-frames:v", "1", str(OUT / "5-video-frame.png")])
    check_camera_picture()
    print("PASS")


try:
    main()
finally:
    OUT.mkdir(exist_ok=True)
    (OUT / "logcat.txt").write_text(adb("logcat", "-d", check=False), encoding="utf8")
