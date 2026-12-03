# -*- coding: utf-8 -*-
"""
按 widget_4x2.xml / widget_2x2.xml（浅/深）的真实参数渲染 README 效果图。
dp -> px 用 2 倍密度。示例数据为真机常见读数。
"""
from PIL import Image, ImageDraw, ImageFont, ImageOps

RES = "app/src/main/res"
OUT = "docs/img"

def dp(v): return int(v * 2)

def argb(s):
    """Android #AARRGGBB -> PIL RGBA tuple"""
    s = s.lstrip("#")
    a, r, g, b = int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), int(s[6:8], 16)
    return (r, g, b, a)

def font(size_dp, bold=False):
    f = "C:/Windows/Fonts/msyhbd.ttc" if bold else "C:/Windows/Fonts/msyh.ttc"
    return ImageFont.truetype(f, dp(size_dp))

def rrect(d, box, radius_px, fill):
    d.rounded_rectangle(box, radius=radius_px, fill=fill)

def center_crop(img, w, h):
    return ImageOps.fit(img, (w, h), Image.LANCZOS)

THEMES = {
    "light": dict(
        text="#2C2C2A", sub="#5F5E5A", badge=argb("#EBFFFFFF"),
        panel=argb("#E0FFFFFF"), divider=argb("#33808080"),
        dot=argb("#FF1D9E75"), bar_bg=argb("#FFD3D1C7"),
        bar_fg=argb("#FF1D9E75"),
        btn_unlock_bg=argb("#FFFCEBEB"), btn_unlock_tx="#A32D2D",
        btn_gray_bg=argb("#FFF1EFE8"), btn_gray_tx="#444441", btn_more_tx="#5F5E5A",
        btn_blue_bg=argb("#FFE6F1FB"), btn_blue_tx="#185FA5",
        bg="a4l_bg.jpg",
    ),
    "dark": dict(
        text="#F1EFE8", sub="#B4B2A9", badge=argb("#D914161A"),
        panel=argb("#E614161A"), divider=argb("#55808080"),
        dot=argb("#FF5DCAA5"), bar_bg=argb("#FF444441"),
        bar_fg=argb("#FF5DCAA5"),
        btn_unlock_bg=argb("#FFA32D2D"), btn_unlock_tx="#FCEBEB",
        btn_gray_bg=argb("#FF3A3D42"), btn_gray_tx="#D3D1C7", btn_more_tx="#B4B2A9",
        btn_blue_bg=argb("#FF0C447C"), btn_blue_tx="#B5D4F4",
        bg="a4l_bg_dark.jpg",
    ),
}

DATA = dict(range="520", fuel=65, temp_out="8", volta="12.6", mileage="45312", time="14:20")


def render_4x2(theme):
    t = THEMES[theme]
    W, H = dp(360), dp(220)
    bg = center_crop(Image.open(f"{RES}/drawable/{t['bg']}").convert("RGBA"), W, H)
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    img.alpha_composite(bg)
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=dp(17), fill=255)
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    d = ImageDraw.Draw(out)

    # 顶部徽章：车型 + 绿点
    bx, by = dp(12), dp(10)
    f_title = font(11); pad_x, pad_y = dp(9), dp(4)
    tw = d.textlength("A4L 45 TFSI", font=f_title)
    dot_r = dp(3.5); gap = dp(5)
    bw = pad_x * 2 + tw + gap + dp(7)
    bh = dp(11) + pad_y * 2
    rrect(d, [bx, by, bx + bw, by + bh], dp(8), t["badge"])
    d.text((bx + pad_x, by + pad_y - dp(1.5)), "A4L 45 TFSI", font=f_title, fill=t["text"])
    dcx = bx + pad_x + tw + gap + dp(3.5); dcy = by + bh / 2
    d.ellipse([dcx - dot_r, dcy - dot_r, dcx + dot_r, dcy + dot_r], fill=t["dot"])
    # 右上：更新时间徽章
    f_time = font(11)
    tt = f"{DATA['time']} 更新"
    tw2 = d.textlength(tt, font=f_time)
    x2 = W - dp(12) - (pad_x * 2 + tw2)
    rrect(d, [x2, by, W - dp(12), by + bh], dp(8), t["badge"])
    d.text((x2 + pad_x, by + pad_y - dp(1.5)), tt, font=f_time, fill=t["sub"])

    # 中部信息面板
    p = [dp(12), dp(36), W - dp(12), H - dp(48)]
    rrect(d, p, dp(14), t["panel"])
    pad = dp(14)
    ix0, ix1 = p[0] + pad, p[2] - pad
    iy0, iy1 = p[1] + dp(8), p[3] - dp(8)
    # 左列（续航）权重 1.25 / 1.15 / 1.1
    total = 3.5
    w1 = (ix1 - ix0) * (1.25 / total) - dp(10)
    w2 = (ix1 - ix0) * (1.15 / total) - dp(20)
    w3 = (ix1 - ix0) * (1.10 / total)
    x1, x2c, x3 = ix0, ix0 + w1 + dp(21), ix0 + w1 + w2 + dp(42)

    cy = (iy0 + iy1) / 2
    # 左：续航大数字
    f_big = font(31, True); f_km = font(12); f_lbl = font(10)
    kb = d.textbbox((0, 0), DATA["range"], font=f_big)
    km_h = kb[3] - kb[1]
    d.text((x1, cy - dp(34)), DATA["range"], font=f_big, fill=t["text"])
    d.text((x1 + kb[2] + dp(2), cy - dp(34) + km_h - dp(12)), "km", font=f_km, fill=t["sub"])
    d.text((x1, cy - dp(2)), f"剩余续航 · 油量 {DATA['fuel']}%", font=f_lbl, fill=t["sub"])
    # 进度条 84dp
    barw, barh = dp(84), dp(4)
    bar_y = cy + dp(16)
    rrect(d, [x1, bar_y, x1 + barw, bar_y + barh], dp(2), t["bar_bg"])
    rrect(d, [x1, bar_y, x1 + int(barw * DATA["fuel"] / 100), bar_y + barh], dp(2), t["bar_fg"])
    # 中：车外/电瓶（标签紧随数字实际宽度，避免长数值重叠）
    f_mid = font(19, True); f_s = font(10)
    for i, (val, lbl) in enumerate([(DATA["temp_out"] + "°", "车外"), (DATA["volta"] + "V", "电瓶")]):
        yy = cy - dp(26) + i * dp(27)
        d.text((x2c, yy), val, font=f_mid, fill=t["text"])
        vw = d.textlength(val, font=f_mid)
        d.text((x2c + vw + dp(4), yy + dp(7)), lbl, font=f_s, fill=t["sub"])
    # 右：总里程
    kb2 = d.textbbox((0, 0), DATA["mileage"], font=f_mid)
    d.text((x3, cy - dp(26)), DATA["mileage"], font=f_mid, fill=t["text"])
    d.text((x3 + kb2[2] + dp(2), cy - dp(26) + dp(10)), "km", font=f_km, fill=t["sub"])
    d.text((x3, cy + dp(2)), "总里程", font=f_s, fill=t["sub"])
    # 竖分隔线
    for lx in (x2c - dp(21), x3 - dp(21)):
        d.rectangle([lx, iy0, lx + 1, iy1], fill=t["divider"])

    # 底部按钮
    f_btn = font(13)
    bh2 = dp(34); by2 = H - dp(10) - bh2
    bx0, bx1 = dp(12), W - dp(12)
    gapb = dp(7)
    bw2 = ((bx1 - bx0) - gapb * 3) / 4
    btns = [("解锁", "btn_unlock"), ("上锁", "btn_gray"), ("寻车", "btn_blue"), ("更多", "btn_gray")]
    for i, (lbl, kind) in enumerate(btns):
        x = bx0 + i * (bw2 + gapb)
        rrect(d, [x, by2, x + bw2, by2 + bh2], dp(9), t[kind + "_bg"])
        key = "btn_" + ("unlock_tx" if kind == "btn_unlock" else "blue_tx" if kind == "btn_blue" else "gray_tx" if kind == "btn_lock" else "more_tx")
        d.text((x + bw2 / 2, by2 + bh2 / 2), lbl, font=f_btn, fill=t[key], anchor="mm")
    return out


def render_2x2(theme):
    t = THEMES[theme]
    W, H = dp(172), dp(220)
    bg = center_crop(Image.open(f"{RES}/drawable/{t['bg']}").convert("RGBA"), W, H)
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    img.alpha_composite(bg)
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=dp(17), fill=255)
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    d = ImageDraw.Draw(out)
    # 顶部徽章
    bx, by = dp(12), dp(12)
    f_title = font(10); pad_x, pad_y = dp(8), dp(4)
    tw = d.textlength("A4L", font=f_title)
    dot_r = dp(3); gap = dp(4)
    bw = pad_x * 2 + tw + gap + dp(6)
    bh = dp(10) + pad_y * 2
    rrect(d, [bx, by, bx + bw, by + bh], dp(8), t["badge"])
    d.text((bx + pad_x, by + pad_y - dp(1)), "A4L", font=f_title, fill=t["text"])
    dcx = bx + pad_x + tw + gap + dp(3); dcy = by + bh / 2
    d.ellipse([dcx - dot_r, dcy - dot_r, dcx + dot_r, dcy + dot_r], fill=t["dot"])
    f_time = font(10)
    tw2 = d.textlength(DATA["time"], font=f_time)
    x2 = W - dp(12) - (pad_x * 2 + tw2)
    rrect(d, [x2, by, W - dp(12), by + bh], dp(8), t["badge"])
    d.text((x2 + pad_x, by + pad_y - dp(1)), DATA["time"], font=f_time, fill=t["sub"])
    # 数据面板
    p = [dp(12), dp(46), W - dp(12), dp(46) + dp(66)]
    rrect(d, p, dp(12), t["panel"])
    f_big = font(22, True); f_s = font(11); f_pct = font(10)
    half = (p[2] - p[0] - dp(24)) / 2
    x1 = p[0] + dp(12); x2c = p[0] + dp(12) + half
    d.text((x1, p[1] + dp(10)), DATA["range"], font=f_big, fill=t["text"])
    d.text((x1 + dp(50), p[1] + dp(24)), "km", font=f_pct, fill=t["sub"])
    d.text((x1, p[1] + dp(38)), "续航", font=f_s, fill=t["sub"])
    fb = d.textbbox((0, 0), str(DATA["fuel"]), font=font(17, True))
    d.text((x2c + half - fb[2] - dp(14), p[1] + dp(13)), str(DATA["fuel"]), font=font(17, True), fill=t["text"])
    d.text((x2c + half - dp(12), p[1] + dp(22)), "%", font=f_pct, fill=t["sub"])
    d.text((x2c + half - dp(22), p[1] + dp(38)), "油量", font=f_s, fill=t["sub"])
    # 底部按钮
    f_btn = font(12)
    bh2 = dp(30); by2 = H - dp(12) - bh2
    bx0, bx1 = dp(12), W - dp(12)
    bw2 = ((bx1 - bx0) - dp(6)) / 2
    rrect(d, [bx0, by2, bx0 + bw2, by2 + bh2], dp(9), t["btn_unlock_bg"])
    d.text((bx0 + bw2 / 2, by2 + bh2 / 2), "解锁", font=f_btn, fill=t["btn_unlock_tx"], anchor="mm")
    rrect(d, [bx0 + bw2 + dp(6), by2, bx1, by2 + bh2], dp(9), t["btn_gray_bg"])
    d.text((bx0 + bw2 + dp(6) + bw2 / 2, by2 + bh2 / 2), "上锁", font=f_btn, fill=t["btn_gray_tx"], anchor="mm")
    return out


def compose_banner(w4_light, w4_dark, w2_light, w2_dark):
    pad, gap = 40, 48
    h = w4_light.height
    w = pad * 2 + w4_light.width + gap + w2_light.width + gap + w2_dark.width + gap + w4_dark.width
    banner = Image.new("RGBA", (w, h + pad * 2), (245, 245, 242, 255))
    xs = [pad, pad + w4_light.width + gap]
    banner.alpha_composite(w4_light, (pad, pad))
    x = pad + w4_light.width + gap
    for im in (w2_light, w2_dark):
        banner.alpha_composite(im, (x, pad)); x += im.width + gap
    banner.alpha_composite(w4_dark, (x, pad))
    return banner


if __name__ == "__main__":
    imgs = {}
    for theme in ("light", "dark"):
        for kind in ("4x2", "2x2"):
            im = render_4x2(theme) if kind == "4x2" else render_2x2(theme)
            im.save(f"{OUT}/widget_{kind}_{theme}.png")
            imgs[(kind, theme)] = im
    compose_banner(imgs[("4x2", "light")], imgs[("4x2", "dark")],
                   imgs[("2x2", "light")], imgs[("2x2", "dark")]).save(f"{OUT}/widgets_all.png")
    print("done")
