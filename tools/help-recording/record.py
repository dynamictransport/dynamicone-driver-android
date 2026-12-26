"""Records a help video on the emulator: python record.py <login-home|trip-flow> <out-dir> [language].

Drives the real app against fake_api.py (invented data) while `screenrecord` runs, and writes the raw mp4 plus
marks.json: the second each step starts (for the step texts, docs/35) and where and when each tap landed.
"""
import json
import subprocess
import sys
import time
import urllib.request
import ssl
from pathlib import Path

import adbui as a
import flowlib as f

PACKAGE = "com.dynamictransport.dynamicone"
REMOTE = "/sdcard/help-recording.mp4"


class Take:
    def __init__(self, out: Path):
        self.out = out
        self.marks: list[dict] = []
        self.process: subprocess.Popen | None = None
        self.started = 0.0

    def start(self) -> None:
        a.shell(f"rm -f {REMOTE}", check=False)
        self.process = subprocess.Popen([a.ADB, "-s", a.SERIAL, "shell", "screenrecord", "--bit-rate", "8000000", REMOTE],
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1.5)  # the encoder needs a moment; marks are corrected against the real length afterwards
        self.started = time.time()
        f.taps.clear()
        f.clock = lambda: time.time() - self.started

    def mark(self, step: str) -> None:
        self.marks.append({"step": step, "at": round(time.time() - self.started, 2)})
        print(f"{self.marks[-1]['at']:7.2f}  {step}", flush=True)

    def stop(self) -> None:
        ended = round(time.time() - self.started, 2)
        f.clock = None
        a.shell("pkill -INT screenrecord", check=False)
        self.process.wait(timeout=20)
        time.sleep(2)
        self.out.mkdir(parents=True, exist_ok=True)
        a.adb("pull", REMOTE, str(self.out / "raw.mp4"))
        (self.out / "marks.json").write_text(json.dumps({"ended": ended, "size": list(a.screen_size()), "marks": self.marks, "taps": f.taps}, indent=2), encoding="utf-8")


def fresh_app() -> None:
    """Signed-out app in the recording language, with permissions so no system dialog interrupts the take."""
    a.shell(f"pm clear {PACKAGE}")
    for permission in ("POST_NOTIFICATIONS", "CAMERA", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"):
        a.shell(f"pm grant {PACKAGE} android.permission.{permission}")
    a.shell(f"dumpsys deviceidle whitelist +{PACKAGE}")
    a.shell(f"cmd locale set-app-locales {PACKAGE} --user 0 --locales {f.lang}")
    context = ssl._create_unverified_context()  # the local fake API's self-signed certificate
    urllib.request.urlopen(f"https://localhost:7443/__reset?lang={f.lang}", context=context, timeout=10).read()
    a.shell(f"monkey -p {PACKAGE} -c android.intent.category.LAUNCHER 1")
    a.wait_for(f.text("login_submit"), 30, exact=True)
    time.sleep(2)


def login_home(take: Take) -> None:
    fresh_app()
    take.start()
    time.sleep(2)
    take.mark("sign-in")
    f.sign_in()
    a.wait_for(f.text("home_greeting_no_name"), 30)
    take.mark("home")
    time.sleep(6)
    for step, key in (("trips", "nav_trips"), ("documents", "nav_documents"), ("messages", "nav_messages"), ("profile", "nav_profile")):
        f.touch(f.text(key), exact=True, last=True)  # the bottom bar is the last one with this label
        take.mark(step)
        time.sleep(5)
    f.touch(f.text("nav_home"), exact=True, last=True)
    take.mark("back-home")
    time.sleep(4)
    take.stop()


def trip_flow(take: Take) -> None:
    fresh_app()
    f.sign_in()
    a.wait_for(f.text("action_review_new_trip"), 30)
    time.sleep(4)
    done = f.text("stop_flow_done")
    take.start()
    time.sleep(3)
    take.mark("open-trip")
    f.touch(f.text("action_review_new_trip"))
    time.sleep(6)
    take.mark("container-photo")
    f.photo("cam_container.jpg", document=False, look=4)
    time.sleep(4)
    take.mark("interchange")
    f.photo("cam_slip.jpg", document=True)
    time.sleep(4)
    take.mark("stop-done")
    f.touch(done, exact=True)
    time.sleep(5)
    take.mark("cmr")
    f.photo("cam_cmr.jpg", document=True)
    time.sleep(3.5)
    f.touch(done, exact=True)
    time.sleep(5)
    take.mark("empty-return")
    f.photo("cam_slip_return.jpg", document=True)
    time.sleep(4)
    take.mark("finish")
    f.touch(done, exact=True, hold_millis=2500)
    time.sleep(6)
    take.stop()


if __name__ == "__main__":
    scenario, out = sys.argv[1], Path(sys.argv[2])
    f.lang = sys.argv[3] if len(sys.argv) > 3 else "tr"
    {"login-home": login_home, "trip-flow": trip_flow}[scenario](Take(out))
