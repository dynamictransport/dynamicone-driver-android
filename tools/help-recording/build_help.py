"""The video the app downloads, and its entry in help/<id>/definition.json (docs/35 §5).

python build_help.py <id> <language> <take-dir>

Reads help/<id>/<language>.json (title, summary, step texts), writes help/out/videos/<id>/<language>.mp4 (taps marked,
no texts in the picture) and puts title, summary, duration and the steps with their seconds into the definition.
"""
import json
import sys
from pathlib import Path

import build_preview

ROOT = Path(__file__).resolve().parents[2]


def main(video_id: str, lang: str, take: Path) -> None:
    folder = ROOT / "help" / video_id
    texts = json.loads((folder / f"{lang}.json").read_text(encoding="utf-8"))
    out = ROOT / "help" / "out" / "videos" / video_id / f"{lang}.mp4"
    steps = build_preview.build(take, folder / f"{lang}.json", out, lang, band=False)
    ended = json.loads((take / "marks.json").read_text(encoding="utf-8"))["ended"]
    definition_file = folder / "definition.json"
    definition = json.loads(definition_file.read_text(encoding="utf-8"))
    definition.setdefault("languages", {})[lang] = {
        "title": texts["title"], "summary": texts.get("summary"), "durationSeconds": round(ended + build_preview.LEAD), "steps": steps,
    }
    definition_file.write_text(json.dumps(definition, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], Path(sys.argv[3]))
