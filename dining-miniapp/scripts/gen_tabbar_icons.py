#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成 tabBar 图标（81x81 PNG）。

为什么要有这个脚本：tabBar 只有纯文字、没有图标时，整体观感像半成品，
容易被审核认定为「界面简陋 / 功能未完成」。图标是几 KB 的成本，收益明显。

不依赖 Pillow：直接用 zlib + struct 手写 PNG，任何 Python 3 环境都能跑。

    python3 scripts/gen_tabbar_icons.py
"""

import os
import struct
import zlib
import math

SIZE = 81
NORMAL = (158, 158, 165, 255)      # #9E9EA5
SELECTED = (255, 107, 53, 255)     # #FF6B35


def write_png(path, pixels):
    raw = bytearray()
    for row in pixels:
        raw.append(0)
        for px in row:
            raw.extend(px)
    comp = zlib.compress(bytes(raw), 9)

    def chunk(tag, data):
        return (struct.pack('>I', len(data)) + tag + data
                + struct.pack('>I', zlib.crc32(tag + data) & 0xFFFFFFFF))

    ihdr = struct.pack('>IIBBBBB', SIZE, SIZE, 8, 6, 0, 0, 0)
    blob = (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', ihdr)
            + chunk(b'IDAT', comp) + chunk(b'IEND', b''))
    with open(path, 'wb') as f:
        f.write(blob)


def blank():
    return [[(0, 0, 0, 0) for _ in range(SIZE)] for _ in range(SIZE)]


def set_px(px, x, y, color):
    if 0 <= x < SIZE and 0 <= y < SIZE:
        px[y][x] = color


def rect(px, x0, y0, x1, y1, color):
    for y in range(int(y0), int(y1) + 1):
        for x in range(int(x0), int(x1) + 1):
            set_px(px, x, y, color)


def disc(px, cx, cy, r, color):
    """实心圆（带 2x2 超采样的轻量抗锯齿）"""
    for y in range(SIZE):
        for x in range(SIZE):
            hit = 0
            for sy in (0.25, 0.75):
                for sx in (0.25, 0.75):
                    dx = x + sx - cx
                    dy = y + sy - cy
                    if dx * dx + dy * dy <= r * r:
                        hit += 1
            if hit:
                a = color[3] * hit // 4
                old = px[y][x]
                # 简单覆盖：命中率越高越接近目标色
                if hit >= 3:
                    set_px(px, x, y, (color[0], color[1], color[2], a))
                else:
                    k = hit / 4
                    set_px(px, x, y, (
                        int(old[0] * (1 - k) + color[0] * k),
                        int(old[1] * (1 - k) + color[1] * k),
                        int(old[2] * (1 - k) + color[2] * k),
                        int(min(255, old[3] + color[3] * k))))


def ring(px, cx, cy, r, w, color, y_range=None):
    """圆环；y_range=(min,max) 可只画一半（画碗口、画肩膀）"""
    for y in range(SIZE):
        if y_range and not (y_range[0] <= y <= y_range[1]):
            continue
        for x in range(SIZE):
            d = math.sqrt((x + 0.5 - cx) ** 2 + (y + 0.5 - cy) ** 2)
            if abs(d - r) <= w / 2:
                set_px(px, x, y, color)


def rrect(px, x0, y0, x1, y1, r, color):
    """圆角矩形"""
    for y in range(int(y0), int(y1) + 1):
        for x in range(int(x0), int(x1) + 1):
            cx = min(max(x, x0 + r), x1 - r)
            cy = min(max(y, y0 + r), y1 - r)
            if (x - cx) ** 2 + (y - cy) ** 2 <= r * r:
                set_px(px, x, y, color)


def icon_home(color):
    """点餐：碗 + 筷子"""
    px = blank()
    # 碗（下半圆环）
    ring(px, 40.5, 40, 24, 6, color, y_range=(40, 66))
    # 碗底
    rect(px, 22, 60, 59, 63, color)
    # 筷子（两条斜线用细矩形近似）
    for i, off in enumerate((-6, 2)):
        for t in range(22):
            set_px(px, 26 + off + int(t * 0.55), 16 + i * 7 + int(t * 0.75), color)
    return px


def icon_menu(color):
    """菜单：三条横线 + 左侧小圆点"""
    px = blank()
    for i, y in enumerate((22, 38, 54)):
        rect(px, 18, y, 62, y + 6, color)
        disc(px, 12, y + 3, 3.2, color)
    return px


def icon_user(color):
    """我的：人形"""
    px = blank()
    disc(px, 40.5, 28, 13, color)          # 头
    ring(px, 40.5, 74, 21, 6, color, y_range=(52, 74))  # 肩
    return px


def icon_order(color):
    """订单：单据轮廓与三行明细，沿用现有 81px 线形图标。"""
    px = blank()
    rect(px, 20, 15, 60, 20, color)
    rect(px, 20, 15, 25, 66, color)
    rect(px, 55, 15, 60, 66, color)
    rect(px, 20, 61, 60, 66, color)
    for y in (29, 40, 51):
        rect(px, 31, y, 49, y + 3, color)
    return px


def main():
    out = os.path.join(os.path.dirname(__file__), '..', 'src', 'static', 'tabbar')
    out = os.path.abspath(out)
    os.makedirs(out, exist_ok=True)

    items = [
        ('home', icon_home),
        ('menu', icon_menu),
        ('user', icon_user),
        ('order', icon_order),
    ]
    for name, fn in items:
        write_png(os.path.join(out, name + '.png'), fn(NORMAL))
        write_png(os.path.join(out, name + '-on.png'), fn(SELECTED))
        print('generated', name)

    print('->', out)


if __name__ == '__main__':
    main()
