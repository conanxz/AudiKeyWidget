# -*- coding: utf-8 -*-
"""从真机截图中自动检测并裁出四个小部件，拼成 README 用图。"""
from PIL import Image, ImageOps

SRC = "docs/img/raw_now.png"
img = Image.open(SRC).convert("RGB")
W, H = img.size  # 1200x2608
px = img.load()

# 各小部件的大致搜索区（粗估 + 余量），区域内按"与页面背景差异"找包围盒
BG = px[10, 2500]  # 页面底色采样
def diff(c):
    return abs(c[0]-BG[0]) + abs(c[1]-BG[1]) + abs(c[2]-BG[2])

def bbox(x0, y0, x1, y1, thr=60):
    minx, miny, maxx, maxy = x1, y1, x0, y0
    for y in range(y0, y1, 2):
        for x in range(x0, x1, 2):
            if diff(px[x, y]) > thr:
                if x < minx: minx = x
                if x > maxx: maxx = x
                if y < miny: miny = y
                if y > maxy: maxy = y
    return (minx, miny, maxx + 2, maxy + 2)

regions = {
    "4x2_light": bbox(60, 420, 1160, 1010),
    "2x2_light": bbox(60, 1000, 590, 1580),
    "2x2_dark":  bbox(610, 1000, 1160, 1580),
    "4x2_dark":  bbox(60, 1560, 1160, 2150),
}
crops = {}
for name, box in regions.items():
    c = img.crop(box)
    c.save(f"docs/img/real_{name}.png")
    crops[name] = c
    print(name, box, c.size)

# 拼图：行1 = 4×2浅 全宽；行2 = 2×2浅 + 2×2深；行3 = 4×2深 全宽
pad, gap = 36, 28
w = pad*2 + max(crops["4x2_light"].width,
                crops["2x2_light"].width + gap + crops["2x2_dark"].width,
                crops["4x2_dark"].width)
row1_h = crops["4x2_light"].height
row2_h = max(crops["2x2_light"].height, crops["2x2_dark"].height)
row3_h = crops["4x2_dark"].height
h = pad*2 + row1_h + gap + row2_h + gap + row3_h
canvas = Image.new("RGB", (w, h), (245, 245, 242))
x = (w - crops["4x2_light"].width)//2
canvas.paste(crops["4x2_light"], (x, pad))
y2 = pad + row1_h + gap
canvas.paste(crops["2x2_light"], (pad, y2))
canvas.paste(crops["2x2_dark"], (pad + crops["2x2_light"].width + gap, y2))
y3 = y2 + row2_h + gap
x3 = (w - crops["4x2_dark"].width)//2
canvas.paste(crops["4x2_dark"], (x3, y3))
canvas.save("docs/img/widgets_real.png")
print("banner", canvas.size)
