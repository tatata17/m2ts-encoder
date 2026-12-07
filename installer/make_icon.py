# -*- coding: utf-8 -*-
"""アプリ本体に埋めこんであるアイコン(PNG)から、インストーラーとショートカット用の .ico を作る(Pillow が要ります)"""
import base64
import io
import re
import sys

from PIL import Image


def main(source, target):
    text = open(source, encoding="utf-8").read()
    found = re.search(r'APP_ICON_PNG_B64\s*=\s*\(?\s*((?:"[^"]*"\s*)+)', text)
    if not found:
        sys.exit("APP_ICON_PNG_B64 が、見つかりません")
    png = base64.b64decode("".join(re.findall(r'"([^"]*)"', found.group(1))))
    image = Image.open(io.BytesIO(png)).convert("RGBA")
    sizes = [(n, n) for n in (16, 20, 24, 32, 40, 48, 64, 128, 256)]
    image.save(target, format="ICO", sizes=sizes, bitmap_format="bmp")
    print(f"{target}: {image.size} から作りました")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
