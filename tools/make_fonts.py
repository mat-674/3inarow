"""
Сборка шрифтов игры: два ПЕРЕМЕННЫХ файла вместо семи статических.

Было: inter_400/500/600/700/800 + mono_400/700 — семь начертаний, 105 КБ
в сжатом APK. Стало: inter.ttf (ось wght 400…800) и mono.ttf (wght 400…700),
36 КБ. Начертание теперь не отдельный файл, а настройка вариации
(`Paint.setFontVariationSettings`, API 26 = minSdk игры).

Что ещё сделано по дороге:
  * `opsz` пришпилен к 16 (в игре один кегль шрифтового дизайна), поэтому
    в файле нет дельт для оптического размера — минус половина `gvar`;
  * `wght` обрезан до реально используемых 400…800 / 400…700 — остальные
    дельты не нужны и не хранятся;
  * GSUB (calt/locl) выброшен, GPOS оставлен только с `kern`: локальные
    формы и контекстные альтернативы в игре не запрашиваются, а кернинг
    нужен — заголовок набирается крупно и с отрицательным трекингом;
  * добавлен U+2212 «−» — им рисуется разрыв в счёте на карточке
    проигрыша, и раньше он подхватывался системным шрифтом, то есть
    выпадал из гарнитуры;
  * name-таблица обрезана до Windows/Unicode/en-US и до нужных nameID.

Запуск: python tools/make_fonts.py
Нужны fontTools и исходники в %TEMP%\ryad-fonts (InterVariable.ttf,
JetBrainsMono.ttf); скрипт их не скачивает.
"""
import os
import tempfile
import zlib

from fontTools import subset
from fontTools.varLib.instancer import instantiateVariableFont

TMP = os.environ.get("RYAD_FONTS", os.path.join(tempfile.gettempdir(), "ryad-fonts"))
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "res", "font")
OUT = os.path.normpath(OUT)

CHARS = (
    "0123456789"
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
    "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
    " .,:;!?-'\"()[]{}/\\+×=%@#*·…→←↑↓–—«»"
    "−"
)
UNICODES = sorted({ord(c) for c in CHARS})


def make(src, out_name, axes, layout):
    """Субсет + фиксация/обрезка осей + сохранение в res/font."""
    opts = subset.Options()
    opts.layout_features = list(layout)
    opts.name_IDs = ["*"]
    opts.notdef_outline = True
    opts.recalc_bounds = True
    opts.hinting = False
    opts.drop_tables += ["DSIG"]
    font = subset.load_font(src, opts)
    sub = subset.Subsetter(options=opts)
    sub.populate(unicodes=UNICODES)
    sub.subset(font)
    instantiateVariableFont(font, axes, inplace=True, updateFontNames=False)
    name = font["name"]
    name.names = [
        n for n in name.names
        if n.nameID in {1, 2, 4, 6, 16, 17}
        and n.platformID == 3 and n.platEncID == 1 and n.langID == 0x409
    ]
    font.flavor = None
    path = os.path.join(OUT, out_name)
    font.save(path)
    data = open(path, "rb").read()
    axes_txt = ",".join("%s[%g..%g]" % (a.axisTag, a.minValue, a.maxValue) for a in font["fvar"].axes)
    print(
        "%-14s %6.1f KB raw %6.1f KB in apk  axes=%s"
        % (out_name, len(data) / 1024, len(zlib.compress(data, 9)) / 1024, axes_txt)
    )
    return len(data), len(zlib.compress(data, 9))


total = 0
n, c = make(
    os.path.join(TMP, "InterVariable.ttf"),
    "inter.ttf",
    {"opsz": 16, "wght": (400, 800)},
    ("kern",),
)
total += c
n, c = make(
    os.path.join(TMP, "JetBrainsMono.ttf"),
    "mono.ttf",
    {"wght": (400, 700)},
    (),
)
total += c
print("total in apk: %.1f KB" % (total / 1024))
