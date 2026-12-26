"""Help video from a take: every tap is marked with a ring.

python build_preview.py <take-dir> <texts.json> <out.mp4> [language]
    A preview for people: the step texts run under the picture, the way the in-app player shows them.
build_help.py uses [build] without the texts: the app shows them itself.

texts.json (help/<id>/<language>.json): {"title", "summary", "steps": [{"mark": "<step, or null for the start>", "text"}]}
"""
import json
import subprocess
import sys
import textwrap
from pathlib import Path

import imageio_ffmpeg
from PIL import Image, ImageDraw, ImageFont

WIDTH, VIDEO_HEIGHT, BAND = 720, 1616, 230
LEAD = 0.8  # the picture starts this long before the take's clock
RING = 150
STEP_WORD = {"tr": "Adım", "ru": "Шаг", "en": "Step", "pl": "Krok"}


def caption(path: Path, heading: str, text: str) -> None:
    image = Image.new("RGB", (WIDTH, BAND), (16, 42, 67))
    draw = ImageDraw.Draw(image)
    draw.text((32, 22), heading, font=ImageFont.truetype("C:/Windows/Fonts/segoeuib.ttf", 26), fill=(140, 200, 170))
    body = ImageFont.truetype("C:/Windows/Fonts/segoeui.ttf", 34)
    for line_index, line in enumerate(textwrap.wrap(text, 40)[:3]):
        draw.text((32, 66 + line_index * 48), line, font=body, fill="white")
    image.save(path)


def ring(path: Path) -> None:
    """The tap mark: an orange ring with a soft centre, readable on light and dark screens."""
    scale = 4
    image = Image.new("RGBA", (RING * scale, RING * scale), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    edge = RING * scale
    draw.ellipse((6 * scale, 6 * scale, edge - 6 * scale, edge - 6 * scale), fill=(255, 140, 0, 70), outline=(255, 255, 255, 255), width=12 * scale)
    draw.ellipse((10 * scale, 10 * scale, edge - 10 * scale, edge - 10 * scale), outline=(255, 120, 0, 255), width=7 * scale)
    draw.ellipse((edge // 2 - 12 * scale, edge // 2 - 12 * scale, edge // 2 + 12 * scale, edge // 2 + 12 * scale), fill=(255, 120, 0, 235))
    image.resize((RING, RING), Image.LANCZOS).save(path)


def build(take: Path, texts_file: Path, out: Path, lang: str, band: bool) -> list[dict]:
    """Writes the video and returns its steps as the Mobile API names them: [{atSeconds, text}]."""
    marks = json.loads((take / "marks.json").read_text(encoding="utf-8"))
    at = {m["step"]: m["at"] + LEAD for m in marks["marks"]}
    captions = json.loads(texts_file.read_text(encoding="utf-8"))["steps"]
    starts = [0.0 if c["mark"] is None else max(0.0, at[c["mark"]] - 0.5) for c in captions]
    ends = starts[1:] + [10_000.0]
    out.parent.mkdir(parents=True, exist_ok=True)
    work = out.parent / f"{out.stem}-parts"
    work.mkdir(exist_ok=True)
    ring(work / "ring.png")
    inputs, filters, last = ["-i", str(take / "raw.mp4"), "-i", str(work / "ring.png")], [], "base"
    filters.append(f"[0:v]fps=15,scale={WIDTH}:{VIDEO_HEIGHT},pad={WIDTH}:{VIDEO_HEIGHT + (BAND if band else 0)}:0:0:color=0x102A43[base]")
    taps = marks.get("taps", [])
    if taps:
        filters.append(f"[1:v]split={len(taps)}" + "".join(f"[r{i}]" for i in range(len(taps))))
    screen_width, screen_height = marks.get("size", [1080, 2424])
    for index, tap in enumerate(taps):
        x = round(tap["x"] * WIDTH / screen_width - RING / 2)
        y = round(tap["y"] * VIDEO_HEIGHT / screen_height - RING / 2)
        begin = tap["at"] + LEAD - 0.1
        end = begin + 1.1 + tap.get("hold", 0)
        filters.append(f"[{last}][r{index}]overlay={x}:{y}:enable='between(t,{begin:.2f},{end:.2f})'[t{index}]")
        last = f"t{index}"
    for index, item in enumerate(captions if band else []):
        png = work / f"caption-{index + 1}.png"
        caption(png, f"{STEP_WORD.get(lang, 'Step')} {index + 1} / {len(captions)}", item["text"])
        inputs += ["-i", str(png)]
        filters.append(f"[{last}][{index + 2}:v]overlay=0:{VIDEO_HEIGHT}:enable='between(t,{starts[index]:.2f},{ends[index]:.2f})'[v{index}]")
        last = f"v{index}"
    subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), "-v", "error", "-y", *inputs, "-filter_complex", ";".join(filters),
                    "-map", f"[{last}]", "-an", "-c:v", "libx264", "-preset", "medium", "-crf", "24", "-g", "15",
                    "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(out)], check=True)
    print(f"{len(taps)} tap marks, {len(captions)} steps -> {out}")
    return [{"atSeconds": round(start, 1), "text": item["text"]} for item, start in zip(captions, starts)]


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]), sys.argv[4] if len(sys.argv) > 4 else "tr", band=True)
