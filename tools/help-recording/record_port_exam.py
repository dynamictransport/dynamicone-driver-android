"""Records the port exam help video on the emulator: python record_port_exam.py <out-dir> [language].

The study guide comes with the app (docs/36), so the take runs on the demo build (-Pdriver.demoMode=true) and needs
no fake API. The demo account is invented data.
"""
import sys
import time
from pathlib import Path

import adbui as a
import flowlib as f
from record import PACKAGE, Take

TRANSLATION = {"tr": "Türkçe", "ru": "Русский"}


def fresh_app() -> None:
    a.shell(f"pm clear {PACKAGE}")
    for permission in ("POST_NOTIFICATIONS", "CAMERA", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"):
        a.shell(f"pm grant {PACKAGE} android.permission.{permission}")
    a.shell(f"cmd locale set-app-locales {PACKAGE} --user 0 --locales {f.lang}")
    a.shell(f"monkey -p {PACKAGE} -c android.intent.category.LAUNCHER 1")
    a.wait_for(f.text("login_submit"), 30, exact=True)
    time.sleep(2)
    a.tap(f.text("login_username"), exact=True)
    time.sleep(0.8)
    a.type_text("marek.kowalski")  # invented, as in the other recordings
    time.sleep(0.5)
    a.tap(f.text("login_password"), exact=True)
    time.sleep(0.8)
    a.type_text("demo")  # the demo backend's sign-in, see README
    a.shell("input keyevent 4")
    time.sleep(0.8)
    a.tap(f.text("login_submit"), exact=True)
    a.wait_for(f.text("nav_profile"), 30, exact=True)
    time.sleep(4)


def touch_node(node) -> None:
    x, y = node.center
    f.taps.append({"x": x, "y": y, "at": round(f.clock(), 2), "hold": 0})
    time.sleep(f.LEAD_IN)
    a.tap_at(x, y)


def first_option():
    """The first answer of the practice exam: the texts run counter, question, its translation, then the options."""
    a.wait_for(f.text("port_exam_question_count"), 20)
    time.sleep(1)
    shown = [n for n in a.nodes() if n.text]
    counter = next(i for i, n in enumerate(shown) if n.text.startswith(f.text("port_exam_question_count")))
    return shown[counter + 3]


def port_exam(take: Take) -> None:
    fresh_app()
    title = f.text("port_exam_title")
    take.start()
    time.sleep(3)
    take.mark("profile")
    f.touch(f.text("nav_profile"), exact=True, last=True)
    time.sleep(3)
    if not a.find(title):
        a.swipe_up()
        time.sleep(1)
    take.mark("open")
    f.touch(title, exact=True)
    time.sleep(5)
    take.mark("language")
    f.touch("Deutsch", exact=True)
    time.sleep(3)
    f.touch("Nederlands", exact=True)
    time.sleep(3)
    f.touch("English", exact=True)
    time.sleep(2.5)
    take.mark("translation")
    f.touch(TRANSLATION[f.lang], exact=True)
    time.sleep(4)
    take.mark("set")
    f.touch("ECT Delta", exact=True)
    time.sleep(4)
    take.mark("cards")
    f.touch(f.text("port_exam_study_cards"), exact=True)
    time.sleep(5)
    take.mark("answer")
    f.touch(f.text("port_exam_show_answer"), exact=True)
    time.sleep(5)
    take.mark("known")
    f.touch(f.text("port_exam_known"), exact=True)
    time.sleep(3.5)
    f.touch(f.text("port_exam_show_answer"), exact=True)
    time.sleep(4)
    take.mark("again")
    f.touch(f.text("port_exam_ask_again"), exact=True)
    time.sleep(4)
    a.shell("input keyevent 4")
    time.sleep(3)
    take.mark("exam")
    f.touch(f.text("port_exam_practice_exam"), exact=True)
    time.sleep(5)
    take.mark("choose")
    touch_node(first_option())
    time.sleep(5.5)
    take.mark("next")
    f.touch(f.text("port_exam_next"), exact=True)
    time.sleep(3.5)
    touch_node(first_option())
    time.sleep(6)
    take.stop()


if __name__ == "__main__":
    f.lang = sys.argv[2] if len(sys.argv) > 2 else "tr"
    port_exam(Take(Path(sys.argv[1])))
