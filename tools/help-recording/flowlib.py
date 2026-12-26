"""Shared steps for the help recordings: invented data only, against the local fake API.

Button texts come from the app's own string resources, so the same script records every language.
"""
import re
import shutil
import time
from pathlib import Path

import adbui as a

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "app" / "src" / "main" / "res"
PROPS = ROOT / "help" / "out" / "props"
LEAD_IN = 0.7  # the tap mark is on screen this long before the tap itself

_strings: dict[str, dict[str, str]] = {}
lang = "tr"
clock = None  # set by a running take: seconds since the take started
taps: list[dict] = []


def text(key: str) -> str:
    """The app's text for [key] in the recording language, without format arguments."""
    for folder in (f"values-{lang}", "values"):
        if folder not in _strings:
            found: dict[str, str] = {}
            for file in (RES / folder).glob("strings*.xml"):
                for name, value in re.findall(r'<string name="([^"]+)"[^>]*>(.*?)</string>', file.read_text(encoding="utf-8"), re.S):
                    found[name] = value.replace("\\'", "'").replace("&amp;", "&")
            _strings[folder] = found
        if key in _strings[folder]:
            return _strings[folder][key].split("%")[0].strip()
    raise KeyError(key)


def touch(label: str, exact: bool = False, timeout: float = 20, hold_millis: int = 0, last: bool = False) -> None:
    """Taps (or holds) the element with [label]; a running take notes where and when, for the tap mark."""
    if last:
        a.wait_for(label, timeout, exact)
        node = [n for n in a.nodes() if n.text == label][-1]
    else:
        node = a.wait_for(label, timeout, exact)
    x, y = node.center
    if clock is not None:
        taps.append({"x": x, "y": y, "at": round(clock(), 2), "hold": round(hold_millis / 1000, 2)})
        time.sleep(LEAD_IN)
    if hold_millis:
        a.shell(f"input swipe {x} {y} {x} {y} {hold_millis}")
    else:
        a.tap_at(x, y)


def camera_shows(name: str) -> None:
    shutil.copy(PROPS / name, PROPS / "camera.jpg")


def sign_in() -> None:
    touch(text("login_username"), exact=True)
    time.sleep(0.8)
    a.type_text("marek.kowalski")
    time.sleep(0.5)
    touch(text("login_password"), exact=True)
    time.sleep(0.8)
    a.type_text("sample-only")
    time.sleep(0.5)
    a.shell("input keyevent 4")
    time.sleep(0.8)
    touch(text("login_submit"), exact=True)


def photo(prop: str, document: bool, look: float = 3.0, review: float = 3.5) -> None:
    """Opens the scanner from the stop's photo button. A document is shot by the green frame, a container by the button."""
    use = text("scan_use")
    camera_shows(prop)
    touch(text("stop_flow_take_photo"))
    time.sleep(look)
    if document:
        started = time.time()
        while time.time() - started < 10 and not a.find(use):
            time.sleep(0.4)
    if not a.find(use):
        touch(text("scan_capture"), exact=True)
    a.wait_for(use, 15)
    time.sleep(review)
    touch(use)
