"""Draws the two things the emulator camera looks at while the help videos are recorded (docs/35):
a container door with an invented number and an invented terminal slip. Nothing here is a real document.

    python make_props.py <output folder>
"""
from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FONT_DIR = Path("C:/Windows/Fonts")


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    for name in (("arialbd.ttf", "segoeuib.ttf") if bold else ("arial.ttf", "segoeui.ttf")):
        path = FONT_DIR / name
        if path.is_file():
            return ImageFont.truetype(str(path), size)
    return ImageFont.load_default()


def container(path: Path) -> None:
    width, height = 1600, 1600
    image = Image.new("RGB", (width, height), (96, 104, 112))
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 1380, width, height), fill=(70, 72, 76))  # ground
    body = (140, 120, 1460, 1400)
    draw.rectangle(body, fill=(22, 86, 150))
    for x in range(body[0] + 30, body[2] - 20, 66):  # corrugation
        draw.rectangle((x, body[1] + 20, x + 30, body[3] - 20), fill=(28, 98, 168))
    middle = (body[0] + body[2]) // 2
    draw.rectangle((middle - 6, body[1], middle + 6, body[3]), fill=(14, 60, 108))
    for x in (middle - 330, middle - 110, middle + 110, middle + 330):  # locking bars
        draw.rectangle((x - 9, body[1] + 10, x + 9, body[3] - 10), fill=(196, 202, 208))
        draw.rectangle((x - 34, 820, x + 34, 850), fill=(150, 156, 162))
    draw.rectangle(body, outline=(12, 48, 88), width=14)
    plate = (middle + 60, 190, body[2] - 50, 520)
    draw.rectangle(plate, fill=(22, 86, 150))
    draw.text((plate[0] + 20, plate[1] + 10), "DEMU", font=font(110, True), fill="white")
    draw.text((plate[0] + 20, plate[1] + 130), "482173 5", font=font(110, True), fill="white")
    draw.text((plate[0] + 20, plate[1] + 260), "45G1", font=font(70, True), fill="white")
    draw.text((body[0] + 70, 1180), "MAX GROSS  30 480 KG\nTARE         3 750 KG\nNET         26 730 KG", font=font(40), fill="white", spacing=10)
    image.save(path)


PICKUP_ROWS = [
    ("Receipt no.", "EIR-2026-048213"),
    ("Container", "DEMU 482173 5"),
    ("Size / type", "45G1"),
    ("Status", "FULL  ·  GATE OUT"),
    ("Seal", "SL 0048217"),
    ("Truck", "PZ 4821X"),
    ("Haulier", "Sample Transport"),
    ("Reference", "REL-48213"),
    ("Date / time", "26.12.2026  08:42"),
    ("Gate", "2"),
]
RETURN_ROWS = [
    ("Receipt no.", "EIR-2026-048390"),
    ("Container", "DEMU 482173 5"),
    ("Size / type", "45G1"),
    ("Status", "EMPTY  ·  GATE IN"),
    ("Seal", "—"),
    ("Truck", "PZ 4821X"),
    ("Haulier", "Sample Transport"),
    ("Reference", "RET-48213"),
    ("Date / time", "26.12.2026  16:15"),
    ("Gate", "4"),
]
CMR_ROWS = [
    ("CMR no.", "PL 0077120"),
    ("Sender", "Sample Shipper Ltd"),
    ("Consignee", "Nordwind Logistics"),
    ("Place", "Magazynowa 12, Poznan"),
    ("Container", "DEMU 482173 5"),
    ("Goods", "22 pallets  ·  18 400 kg"),
    ("Carrier", "Sample Transport"),
    ("Truck", "PZ 4821X"),
    ("Received", "26.12.2026  13:20"),
    ("Remarks", "none"),
]


def sheet(path: Path, title: str, subtitle: str, rows: list[tuple[str, str]], note: str,
          signature: str, stamp_label: str, stamp: str) -> None:
    """An invented sheet of paper on a dark desk."""
    width, height = 1600, 1600
    image = Image.new("RGB", (width, height), (38, 40, 44))  # dark desk
    draw = ImageDraw.Draw(image)
    page = (330, 110, 1270, 1490)
    draw.rectangle((page[0] + 14, page[1] + 14, page[2] + 14, page[3] + 14), fill=(24, 25, 28))
    draw.rectangle(page, fill=(250, 250, 246))
    x, y = page[0] + 60, page[1] + 60
    draw.text((x, y), title, font=font(44, True), fill=(20, 20, 20))
    draw.text((x, y + 62), subtitle, font=font(30), fill=(70, 70, 70))
    draw.line((x, y + 120, page[2] - 60, y + 120), fill=(20, 20, 20), width=4)
    top = y + 160
    for index, (label, value) in enumerate(rows):
        line = top + index * 86
        draw.text((x, line), label, font=font(32), fill=(90, 90, 90))
        draw.text((x + 300, line - 4), value, font=font(38, True), fill=(20, 20, 20))
        draw.line((x, line + 58, page[2] - 60, line + 58), fill=(205, 205, 200), width=2)
    bottom = top + len(rows) * 86 + 40
    draw.text((x, bottom), note, font=font(32), fill=(40, 40, 40))
    draw.text((x, bottom + 110), signature, font=font(28), fill=(90, 90, 90))
    draw.line((x, bottom + 200, x + 330, bottom + 200), fill=(20, 20, 20), width=3)
    draw.line((x + 20, bottom + 185, x + 90, bottom + 140, x + 150, bottom + 190, x + 230, bottom + 135, x + 300, bottom + 180),
              fill=(20, 40, 140), width=5)
    draw.text((x + 450, bottom + 110), stamp_label, font=font(28), fill=(90, 90, 90))
    draw.ellipse((x + 470, bottom + 150, x + 650, bottom + 290), outline=(150, 30, 30), width=5)
    draw.text((x + 508, bottom + 200), stamp, font=font(24, True), fill=(150, 30, 30))
    image.save(path)


def camera_frame(source: Path, target: Path, paper: bool) -> None:
    """Fits a prop into the part of the image the emulator camera shows (x 0–900, y 200–1400 of 1600×1600)."""
    image = Image.open(source).convert("RGB")
    if paper:
        image = image.crop((330, 110, 1270, 1490))
        size, backdrop = (736, 1080), [(118, 94, 70), (118, 94, 70)]
    else:
        size, backdrop = (900, 900), [(176, 196, 214), (92, 96, 100)]
    canvas = Image.new("RGB", (1600, 1600), backdrop[1])
    canvas.paste(Image.new("RGB", (1600, 800), backdrop[0]), (0, 0))
    canvas.paste(image.resize(size, Image.LANCZOS), ((900 - size[0]) // 2, 200 + (1200 - size[1]) // 2))
    canvas.save(target, quality=92)


if __name__ == "__main__":
    target = Path(sys.argv[1])
    target.mkdir(parents=True, exist_ok=True)
    container(target / "container.png")
    sheet(target / "slip.png", "EQUIPMENT INTERCHANGE RECEIPT", "Baltic Container Terminal  ·  SAMPLE", PICKUP_ROWS,
          "Damage noted:  none", "Driver signature", "Terminal stamp", "BCT\nGATE 2")
    sheet(target / "slip_return.png", "EQUIPMENT INTERCHANGE RECEIPT", "Baltic Container Terminal  ·  SAMPLE", RETURN_ROWS,
          "Damage noted:  none", "Driver signature", "Depot stamp", "BCT\nDEPOT")
    sheet(target / "cmr.png", "CMR  ·  CONSIGNMENT NOTE", "International carriage by road  ·  SAMPLE", CMR_ROWS,
          "Goods received in good order.", "Consignee signature", "Consignee stamp", "NWL\nPOZNAN")
    camera_frame(target / "container.png", target / "cam_container.jpg", paper=False)
    for name in ("slip", "slip_return", "cmr"):
        camera_frame(target / f"{name}.png", target / f"cam_{name}.jpg", paper=True)
    print("props in", target)
