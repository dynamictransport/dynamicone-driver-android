"""Legacy launcher icons (Android 6/7) from the adaptive icon's layers: white background + foreground."""
import sys, os
from PIL import Image, ImageDraw

res = sys.argv[1]
SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
SS = 4  # supersampling for smooth edges

for density, size in SIZES.items():
    folder = os.path.join(res, f"mipmap-{density}")
    fg = Image.open(os.path.join(folder, "ic_launcher_foreground.png")).convert("RGBA")
    # The adaptive canvas is 108dp; a launcher shows its middle 72dp.
    w = fg.width
    inset = round(w * 18 / 108)
    visible = fg.crop((inset, inset, w - inset, w - inset))
    big = size * SS
    for name, round_shape in (("ic_launcher.png", False), ("ic_launcher_round.png", True)):
        # Legacy icons keep a small margin; the shape is a rounded square or a circle.
        margin = round(big * (1 / 48 if round_shape else 3 / 48))
        box = big - 2 * margin
        mask = Image.new("L", (big, big), 0)
        draw = ImageDraw.Draw(mask)
        if round_shape:
            draw.ellipse((margin, margin, big - margin - 1, big - margin - 1), fill=255)
        else:
            draw.rounded_rectangle((margin, margin, big - margin - 1, big - margin - 1), radius=round(box * 0.16), fill=255)
        tile = Image.new("RGBA", (big, big), (255, 255, 255, 255))
        logo = visible.resize((box, box), Image.LANCZOS)
        tile.alpha_composite(logo, (margin, margin))
        out = Image.new("RGBA", (big, big), (0, 0, 0, 0))
        out.paste(tile, (0, 0), mask)
        out = out.resize((size, size), Image.LANCZOS)
        out.save(os.path.join(folder, name), optimize=True)
        print(density, name, out.size)
