# TopShelf 静态海报：比尔施塔特《落基山风暴》(1866, 公有领域, Wikimedia
# Commons Google Art Project 高清扫描) 作背景 + 电信TV 标识横向排列
# (红播放按钮左、文字右, 如 YouTube)。构建时下载原图裁切合成,
# 避免二进制图进 Git 仓库; 下载失败回退深色底。
from PIL import Image, ImageDraw, ImageFont
import pathlib, os, urllib.request, urllib.parse, io
FONT = next((f for f in ["/System/Library/Fonts/STHeiti Medium.ttc",
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/Supplemental/Songti.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
    "/Library/Fonts/Arial Unicode.ttf"] if os.path.exists(f)), None)
assert FONT, "no CJK font on runner"
FN = "Albert Bierstadt - A Storm in the Rocky Mountains, Mt. Rosalie - Google Art Project.jpg"
URL = ("https://commons.wikimedia.org/wiki/Special:FilePath/"
       + urllib.parse.quote(FN) + "?width=3840")
try:
    req = urllib.request.Request(URL, headers={"User-Agent": "TelecomTV-build/1.0"})
    SRC = Image.open(io.BytesIO(urllib.request.urlopen(req, timeout=60).read())).convert("RGB")
    print("bg", SRC.size)
except Exception as e:
    print("bg download failed, flat fallback", e); SRC = None
def make(w, h, path):
    k = h / 720
    if SRC:
        target = w / h
        if SRC.width / SRC.height > target:
            cw = int(SRC.height * target); x = (SRC.width - cw) // 2
            box = (x, 0, x + cw, SRC.height)
        else:
            ch = int(SRC.width / target); y = int((SRC.height - ch) * 0.45)
            box = (0, y, SRC.width, y + ch)
        img = SRC.crop(box).resize((w, h), Image.LANCZOS)
        ov = Image.new("L", (w, h), 0); od = ImageDraw.Draw(ov)
        for yy in range(h):
            t = abs(yy - h/2) / (h/2); od.line([(0, yy), (w, yy)], fill=int((90*(1-t)+25)//2))
        img = Image.composite(Image.new("RGB", (w, h), (0, 0, 0)), img, ov)
    else:
        img = Image.new("RGB", (w, h), (8, 26, 20))
    d = ImageDraw.Draw(img)
    # 横向排列: 红播放按钮 + 电信TV, 整组居中 (如 YouTube)
    iw, ih, gap = 158*k, 112*k, 34*k  # 2.0.6 用户定：红按钮缩小一点
    f = ImageFont.truetype(FONT, int(118*k)); tw = d.textlength("电信TV", font=f)
    total = iw + gap + tw
    x0 = (w - total) / 2; cy = h / 2
    d.rounded_rectangle([x0, cy-ih/2, x0+iw, cy+ih/2], radius=int(34*k), fill=(230, 41, 36))
    d.polygon([(x0+iw/2-21*k, cy-29*k), (x0+iw/2-21*k, cy+29*k), (x0+iw/2+30*k, cy)],
              fill=(255, 255, 255))
    tx, ty = x0 + iw + gap, cy - 118*k*0.62
    d.text((tx+2*k, ty+2*k), "电信TV", font=f, fill=(0, 0, 0))
    d.text((tx, ty), "电信TV", font=f, fill=(255, 255, 255))
    img.save(path); print("poster", path, img.size)
base = pathlib.Path(__file__).parent / "Sources/TelecomTV/Assets.xcassets/App Icon & Top Shelf Image.brandassets"
make(1920, 720, base / "Top Shelf Image.imageset/topshelf.png")
make(3840, 1440, base / "Top Shelf Image.imageset/topshelf@2x.png")
make(2320, 720, base / "Top Shelf Image Wide.imageset/topshelf.png")
make(4640, 1440, base / "Top Shelf Image Wide.imageset/topshelf@2x.png")
