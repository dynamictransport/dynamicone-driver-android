"""Small adb helpers for recording the help videos (docs/35): find things on screen by their text and tap them."""
from __future__ import annotations

import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = str(Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "platform-tools" / "adb.exe")
SERIAL = os.environ.get("HELP_RECORDING_SERIAL", "emulator-5554")
PACKAGE = "com.dynamictransport.dynamicone"


def adb(*args: str, check: bool = True, timeout: int = 60) -> str:
    result = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    if check and result.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {result.stderr.decode(errors='replace')}")
    return result.stdout.decode("utf-8", errors="replace")


def shell(command: str, check: bool = True) -> str:
    return adb("shell", command, check=check)


class Node:
    def __init__(self, element: ET.Element):
        self.text = element.get("text") or ""
        self.description = element.get("content-desc") or ""
        self.clickable = element.get("clickable") == "true"
        left, top, right, bottom = map(int, re.findall(r"-?\d+", element.get("bounds") or "[0,0][0,0]"))
        self.bounds = (left, top, right, bottom)

    @property
    def center(self) -> tuple[int, int]:
        left, top, right, bottom = self.bounds
        return (left + right) // 2, (top + bottom) // 2

    def __repr__(self) -> str:
        return f"Node({self.text or self.description!r}, {self.bounds})"


def nodes() -> list[Node]:
    for _ in range(4):
        raw = adb("exec-out", "uiautomator", "dump", "/dev/tty", check=False)
        start = raw.find("<?xml")
        end = raw.rfind("</hierarchy>")
        if start >= 0 and end > start:
            root = ET.fromstring(raw[start:end + len("</hierarchy>")])
            return [Node(element) for element in root.iter("node")]
        time.sleep(0.5)
    return []


def texts() -> list[str]:
    return [n.text or n.description for n in nodes() if n.text or n.description]


def find(text: str, exact: bool = False) -> Node | None:
    wanted = text.lower()
    for node in nodes():
        for value in (node.text, node.description):
            if value and (value.lower() == wanted if exact else wanted in value.lower()):
                return node
    return None


def wait_for(text: str, timeout: float = 20, exact: bool = False) -> Node:
    deadline = time.time() + timeout
    while time.time() < deadline:
        node = find(text, exact)
        if node:
            return node
        time.sleep(0.4)
    raise TimeoutError(f"'{text}' did not appear; on screen: {texts()[:40]}")


def tap_at(x: int, y: int) -> None:
    shell(f"input tap {x} {y}")


def tap(text: str, timeout: float = 20, exact: bool = False) -> Node:
    node = wait_for(text, timeout, exact)
    tap_at(*node.center)
    return node


def hold(text: str, millis: int = 1500, timeout: float = 20) -> Node:
    node = wait_for(text, timeout)
    x, y = node.center
    shell(f"input swipe {x} {y} {x} {y} {millis}")
    return node


def swipe_up(fraction: float = 0.35, millis: int = 600) -> None:
    width, height = screen_size()
    x = width // 2
    shell(f"input swipe {x} {int(height * 0.70)} {x} {int(height * (0.70 - fraction))} {millis}")


def screen_size() -> tuple[int, int]:
    match = re.search(r"(\d+)x(\d+)", shell("wm size"))
    return int(match.group(1)), int(match.group(2))


def screenshot(path: str | Path) -> None:
    data = subprocess.run([ADB, "-s", SERIAL, "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_bytes(data)


def type_text(value: str) -> None:
    shell("input text " + value.replace(" ", "%s"))
