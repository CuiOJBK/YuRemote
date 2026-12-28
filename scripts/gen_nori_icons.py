# -*- coding: utf-8 -*-
"""按用户提供的 NORI 参考图重出全部图标（保持比例、圆角、居中，不裁切）。"""
import os
from PIL import Image

REF = r"C:\Users\99541\.workbuddy\clipboard-images\clipboard-2026-12-28T15-09-56-118Z-48b496ff.png"
ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "..", "app", "src", "main", "res")
OUT_BRAND = r"C:\Users\99541\WorkBuddy\spaces\2026_12_01_15-14-48\nori-brand"

ref = Image.open(REF).convert("RGBA")
assert ref.size == (1024, 1024)
ref.save(os.path.join(OUT_BRAND, "nori_app_icon.png"), "PNG", optimize=True)


def save(im, rel):
    path = os.path.join(RES, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    im.save(path, "PNG", optimize=True)
    print("  ->", rel, im.size)


# 1) 传统图标 + 圆形变体：严格沿用参考图，按各密度缩放
for name, sz in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
    icon = ref.resize((sz, sz), Image.LANCZOS)
    save(icon, "mipmap-" + name + "/ic_launcher.png")
    save(icon, "mipmap-" + name + "/ic_launcher_round.png")

# 2) Android 自适应前景：只取参考图里的 N，居中于 66/108 dp 安全区（432px 画布内 84..348）
n = ref.crop((233, 256, 791, 770))  # N 实测包围盒 558x514
safe = 264  # 66dp * 4
scale = min(safe / n.width, safe / n.height)
nw, nh = round(n.width * scale), round(n.height * scale)
n = n.resize((nw, nh), Image.LANCZOS)
fg = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
fg.alpha_composite(n, ((432 - nw) // 2, (432 - nh) // 2))
save(fg, "mipmap-xxxhdpi/ic_launcher_foreground.png")

# 3) 首页顶栏 logo：同款圆角 N 图标（方形，放大后在 56dp 容器内清晰居中）
save(ref.resize((176, 176), Image.LANCZOS), "drawable-xxxhdpi/ic_logo.png")
print("done")
