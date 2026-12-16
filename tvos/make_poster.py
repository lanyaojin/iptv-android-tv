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
    img = Image.new("RGB", (w, h), (8, 26, 20))
    d = ImageDraw.Draw(img)
    for y in range(h):
        t = y / h
        d.line([(0, y), (w, y)], fill=(int(10 + 8 * t), int(38 - 14 * t), int(30 - 10 * t)))
    cx = w // 2
    d.rounded_rectangle([cx - 90, 110, cx + 90, 290], radius=40, fill=(230, 41, 36))
    d.polygon([(cx - 32, 155), (cx - 32, 245), (cx + 48, 200)], fill=(255, 255, 255))
    f1 = ImageFont.truetype(FONT, 110)
    f2 = ImageFont.truetype(FONT, 44)
    for text, font, y, fill in [("电信TV", f1, 330, (255, 255, 255)),
                                ("正在直播 · 电信高清", f2, 490, (190, 210, 200))]:
        tw = d.textlength(text, font=font)
        d.text((cx - tw / 2, y), text, font=font, fill=fill)
    img.save(path)
    print("poster", path, img.size)
base = pathlib.Path(__file__).parent / "Sources/TelecomTV/Assets.xcassets/App Icon & Top Shelf Image.brandassets"
make(1920, 720, base / "Top Shelf Image.imageset/topshelf.png")
make(2320, 720, base / "Top Shelf Image Wide.imageset/topshelf.png")
