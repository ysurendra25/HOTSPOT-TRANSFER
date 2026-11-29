#!/usr/bin/env python3
"""Draws the PocketBridge Desktop icons from the Android launcher icon
(app/src/main/res/drawable/ic_launcher_foreground.xml: a white arrow
M54,26 L78,52 H62 V82 H46 V52 H30 Z on #0E8469, 108x108 viewport).

Writes icon.ico (16..256) and the PWA PNGs (192, 512, maskable 512) used by
the desktop control page. Needs Pillow. Run from anywhere:
    python3 tools/desktop/make-icons.py
"""
import os
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
WEB = os.path.join(HERE, '..', 'win-control', 'upstream-v0.1.0', 'web-remote-desktop-0.1.0', 'desktopweb')
GREEN = (0x0E, 0x84, 0x69, 255)
ARROW = [(54, 26), (78, 52), (62, 52), (62, 82), (46, 82), (46, 52), (30, 52)]


def draw(size, crop=18, radius=0.22, full_bleed=False):
    """crop: viewport units cut from each side (the adaptive icon's safe zone is 18..90)."""
    s = 1024
    img = Image.new('RGBA', (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    if full_bleed:
        d.rectangle([0, 0, s, s], fill=GREEN)
    else:
        d.rounded_rectangle([0, 0, s - 1, s - 1], radius=int(s * radius), fill=GREEN)
    span = 108 - 2 * crop
    pts = [((x - crop) * s / span, (y - crop) * s / span) for x, y in ARROW]
    d.polygon(pts, fill=(255, 255, 255, 255))
    return img.resize((size, size), Image.LANCZOS)


def main():
    os.makedirs(WEB, exist_ok=True)
    big = draw(256)
    big.save(os.path.join(HERE, 'icon.ico'), sizes=[(16, 16), (20, 20), (24, 24), (32, 32), (40, 40), (48, 48), (64, 64), (128, 128), (256, 256)])
    draw(256).save(os.path.join(HERE, 'icon-256.png'))
    draw(192).save(os.path.join(WEB, 'icon-192.png'))
    draw(512).save(os.path.join(WEB, 'icon-512.png'))
    # Maskable: full bleed, arrow inside the 80% safe circle (the whole 108 viewport).
    draw(512, crop=0, full_bleed=True).save(os.path.join(WEB, 'icon-maskable-512.png'))
    with open(os.path.join(HERE, 'icon.ico'), 'rb') as f:
        data = f.read()
    with open(os.path.join(WEB, 'favicon.ico'), 'wb') as f:
        f.write(data)


if __name__ == '__main__':
    main()
