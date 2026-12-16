# 2.0.1 构建时生成 TopShelf 静态海报，覆盖 brandassets 里的旧截图图。
# 根因：静态 Top Shelf Image 本身就是两天前 BMI 截图，扩展又因免费签名/
# 共享容器限制不生效，系统一直显示旧图。现去掉扩展、构建时重绘静态图。
from PIL import Image, ImageDraw, ImageFont
import pathlib
import os
FONT = next((f for f in ["/System/Library/Fonts/STHeiti Medium.ttc",
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/Supplemental/Songti.ttc",
    "/Library/Fonts/Arial Unicode.ttf"] if os.path.exists(f)), None)
assert FONT, "no CJK font on runner"
def make(w, h, path):
    k = h / 720  # 2.0.2 @2x 海报等比放大（缺 @2x 时 4K 机型回退纯色）
    img = Image.new("RGB", (w, h), (8, 26, 20))
    d = ImageDraw.Draw(img)
    for y in range(h):
        t = y / h
        d.line([(0, y), (w, y)], fill=(int(10 + 8 * t), int(38 - 14 * t), int(30 - 10 * t)))
    cx = w // 2
    d.rounded_rectangle([cx - 90*k, 110*k, cx + 90*k, 290*k], radius=int(40*k), fill=(230, 41, 36))
    d.polygon([(cx - 32*k, 155*k), (cx - 32*k, 245*k), (cx + 48*k, 200*k)], fill=(255, 255, 255))
    f1 = ImageFont.truetype(FONT, int(110*k))
    f2 = ImageFont.truetype(FONT, int(44*k))
    for text, font, y, fill in [("电信TV", f1, 330*k, (255, 255, 255)),
                                ("正在直播 · 电信高清", f2, 490*k, (190, 210, 200))]:
        tw = d.textlength(text, font=font)
        d.text((cx - tw / 2, y), text, font=font, fill=fill)
    img.save(path)
    print("poster", path, img.size)
base = pathlib.Path(__file__).parent / "Sources/TelecomTV/Assets.xcassets/App Icon & Top Shelf Image.brandassets"
make(1920, 720, base / "Top Shelf Image.imageset/topshelf.png")
make(3840, 1440, base / "Top Shelf Image.imageset/topshelf@2x.png")
make(2320, 720, base / "Top Shelf Image Wide.imageset/topshelf.png")
make(4640, 1440, base / "Top Shelf Image Wide.imageset/topshelf@2x.png")
