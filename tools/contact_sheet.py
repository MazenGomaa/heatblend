"""Puts one phone's screenshot-test PNGs on a labelled sheet for review.

Usage: python tools/contact_sheet.py <phone> [out.png]   e.g. main_port_x1.2 (a folder under app/build/screens)
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFont

phone = sys.argv[1]
src = os.path.join('app/build/screens', phone)
out = sys.argv[2] if len(sys.argv) > 2 else os.path.join('app/build/screens', f'sheet_{phone}.png')
SCALE = 0.4
GAP = 24
LABEL = 44

try:
    font = ImageFont.truetype('arial.ttf', 28)
except OSError:
    font = ImageFont.load_default()


def sheet(names, path, per_row):
    imgs = [Image.open(os.path.join(src, n)).convert('RGB') for n in names]
    imgs = [i.resize((int(i.width * SCALE), int(i.height * SCALE))) for i in imgs]
    w = max(i.width for i in imgs)
    h = max(i.height for i in imgs)
    rows = (len(imgs) + per_row - 1) // per_row
    canvas = Image.new('RGB', (per_row * (w + GAP) + GAP, rows * (h + LABEL + GAP) + GAP), (40, 42, 48))
    d = ImageDraw.Draw(canvas)
    for k, (n, im) in enumerate(zip(names, imgs)):
        x = GAP + (k % per_row) * (w + GAP)
        y = GAP + (k // per_row) * (h + LABEL + GAP)
        d.text((x, y + 6), n[:-4], fill=(232, 230, 227), font=font)
        canvas.paste(im, (x, y + LABEL))
    canvas.save(path)
    print(path)


files = sorted(f for f in os.listdir(src) if f.endswith('.png'))
sheet(files, out, 5 if '_port_' in phone else 3)
