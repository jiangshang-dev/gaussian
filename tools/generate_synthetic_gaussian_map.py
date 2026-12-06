#!/usr/bin/env python3
"""把演示馆图写成一份模拟 3DGS 地图：hall.ply + features.bin。

不需要照片，也不需要 CUDA。产物不是照片训练的展厅地图。
坐标：ply 的 x = 地图 x（向东），y = 高度，z = 地图 y（向北），单位米。
"""

import json
import math
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "maps" / "demo-hall"
SH_C0 = 0.28209479177387814
FEATURE_DIM = 16
CEIL = 3.85

HALLS = [
    ("bronze", "青铜厅", 0, 0, 12, 9, (0.62, 0.52, 0.38), (0.46, 0.14, 0.15)),
    ("painting", "书画厅", 16, 0, 28, 9, (0.55, 0.56, 0.58), (0.34, 0.40, 0.46)),
    ("ceramic", "陶瓷厅", 0, 12, 12, 21, (0.58, 0.64, 0.60), (0.40, 0.30, 0.28)),
    ("link-east", "东连廊", 12, 3, 16, 6, (0.46, 0.42, 0.36), (0.34, 0.30, 0.26)),
    ("link-south", "南连廊", 4, 9, 8, 12, (0.46, 0.42, 0.36), (0.34, 0.30, 0.26)),
]

points = []


def add(x, y, z, rgb, scale):
    points.append((x, y, z, rgb[0], rgb[1], rgb[2], scale))


def quad(x, y, z, ux, uy, uz, vx, vy, vz, color, step):
    lu = math.sqrt(ux * ux + uy * uy + uz * uz)
    lv = math.sqrt(vx * vx + vy * vy + vz * vz)
    nu = max(1, math.ceil(lu / step))
    nv = max(1, math.ceil(lv / step))
    for i in range(nu):
        for j in range(nv):
            u = (i + 0.5) / nu
            v = (j + 0.5) / nv
            c = color(u, v) if callable(color) else color
            add(
                x + ux * u + math.sin(z * 19.2 + y * 7.4) * step * 0.15,
                y + uy * u + vy * v,
                z + uz * u + vz * v + math.sin(x * 13.1 + y * 3.3) * step * 0.15,
                c,
                step * 0.85,
            )


def wall(x0, z0, x1, z1, y0, y1, color, step):
    if math.hypot(x1 - x0, z1 - z0) < 0.04 or y1 <= y0:
        return
    quad(x0, y0, z0, x1 - x0, 0, z1 - z0, 0, y1 - y0, 0, color, step)


def opening(x0, z0, x1, z1, gap0, gap1, door_h, color, step):
    length = math.hypot(x1 - x0, z1 - z0)
    dx = (x1 - x0) / length
    dz = (z1 - z0) / length

    def at(t):
        return (x0 + dx * t, z0 + dz * t)

    a = at(max(0.0, gap0))
    b = at(min(length, gap1))
    wall(x0, z0, a[0], a[1], 0, CEIL, color, step)
    wall(b[0], b[1], x1, z1, 0, CEIL, color, step)
    wall(a[0], a[1], b[0], b[1], door_h, CEIL, color, step)


def wall_color(base):
    def color(u, v):
        if v < 0.06:
            return (base[0] * 0.55, base[1] * 0.55, base[2] * 0.55)
        if v > 0.84:
            return (min(1, base[0] + 0.18), min(1, base[1] + 0.16), min(1, base[2] + 0.12))
        return base

    return color


def build():
    step = 0.16
    for _id, _name, x0, z0, x1, z1, floor, wall_rgb in HALLS:
        quad(x0, 0.02, z0, x1 - x0, 0, 0, 0, 0, z1 - z0, floor, step)
        quad(x0, CEIL, z0, x1 - x0, 0, 0, 0, 0, z1 - z0, (0.80, 0.76, 0.68), 0.28)
        paint = wall_color(wall_rgb)
        if _id == "bronze":
            wall(0, 0, 12, 0, 0, CEIL, paint, step)
            wall(0, 0, 0, 9, 0, CEIL, paint, step)
            opening(0, 9, 12, 9, 4, 8, 2.65, paint, step)
            opening(12, 0, 12, 9, 3, 6, 2.65, paint, step)
        elif _id == "painting":
            wall(16, 0, 28, 0, 0, CEIL, paint, step)
            wall(28, 0, 28, 9, 0, CEIL, paint, step)
            wall(16, 9, 28, 9, 0, CEIL, paint, step)
            opening(16, 0, 16, 9, 3, 6, 2.65, paint, step)
        elif _id == "ceramic":
            wall(0, 21, 12, 21, 0, CEIL, paint, step)
            wall(0, 12, 0, 21, 0, CEIL, paint, step)
            wall(12, 12, 12, 21, 0, CEIL, paint, step)
            opening(0, 12, 12, 12, 4, 8, 2.65, paint, step)
        elif _id == "link-east":
            wall(12, 6, 16, 6, 0, CEIL, paint, step)
            wall(12, 3, 16, 3, 0, CEIL, paint, step)
        else:
            wall(4, 9, 4, 12, 0, CEIL, paint, step)
            wall(8, 9, 8, 12, 0, CEIL, paint, step)
    marker(9.0, 4.5, (0.62, 0.44, 0.20))
    marker(3.6, 7.2, (0.58, 0.40, 0.18))
    marker(3.2, 2.2, (0.36, 0.50, 0.38))
    marker(24.2, 4.5, (0.66, 0.56, 0.40))
    marker(19.0, 7.0, (0.22, 0.48, 0.42))
    marker(19.2, 2.0, (0.82, 0.76, 0.62))
    marker(8.6, 16.5, (0.20, 0.32, 0.62))
    marker(3.4, 18.2, (0.55, 0.74, 0.70))
    marker(3.6, 13.6, (0.80, 0.58, 0.55))


def marker(x, z, color):
    for i in range(18):
        for j in range(14):
            a = i / 18 * math.tau
            t = j / 13
            r = 0.18 + 0.22 * math.sin(t * math.pi)
            add(x + math.cos(a) * r, 0.75 + t * 0.9, z + math.sin(a) * r, color, 0.05)


def feature(x, y, z):
    values = []
    for i in range(FEATURE_DIM):
        values.append(math.sin(0.37 * x + 0.21 * z + i * 0.65) * math.cos(0.18 * y + i))
    norm = math.sqrt(sum(v * v for v in values)) or 1.0
    return [v / norm for v in values]


def write_ply(path):
    header = [
        "ply",
        "format binary_little_endian 1.0",
        f"element vertex {len(points)}",
        "property float x",
        "property float y",
        "property float z",
        "property float nx",
        "property float ny",
        "property float nz",
    ]
    header += [f"property float f_dc_{i}" for i in range(3)]
    header += [f"property float f_rest_{i}" for i in range(45)]
    header += ["property float opacity"]
    header += [f"property float scale_{i}" for i in range(3)]
    header += [f"property float rot_{i}" for i in range(4)]
    header += ["end_header\n"]
    with path.open("wb") as out:
        out.write(("\n".join(header)).encode("ascii"))
        for x, y, z, r, g, b, scale in points:
            dc = [((channel - 0.5) / SH_C0) for channel in (r, g, b)]
            opacity = math.log(0.82 / 0.18)
            log_scale = math.log(max(scale, 1e-4))
            out.write(struct.pack("<3f", x, y, z))
            out.write(struct.pack("<3f", 0.0, 0.0, 0.0))
            out.write(struct.pack("<3f", *dc))
            out.write(struct.pack("<45f", *([0.0] * 45)))
            out.write(struct.pack("<f", opacity))
            out.write(struct.pack("<3f", log_scale, log_scale, log_scale))
            out.write(struct.pack("<4f", 1.0, 0.0, 0.0, 0.0))


def write_features(path):
    with path.open("wb") as out:
        out.write(b"GFEAT1\n")
        out.write(struct.pack("<II", len(points), FEATURE_DIM))
        for x, y, z, *_rest in points:
            out.write(struct.pack(f"<{FEATURE_DIM}f", *feature(x, y, z)))


def main():
    build()
    OUT.mkdir(parents=True, exist_ok=True)
    write_ply(OUT / "hall.ply")
    write_features(OUT / "features.bin")
    meta = {
        "synthetic": True,
        "photoTrained": False,
        "hallId": "demo-museum",
        "hallName": "联展馆模拟高斯地图",
        "coordinate": "ply x = 地图x向东，ply y = 高度，ply z = 地图y向北，单位米",
        "gaussians": len(points),
        "featureDim": FEATURE_DIM,
        "files": {"ply": "hall.ply", "features": "features.bin"},
        "note": "由演示馆图直接采样的高斯基元，不是 4090 上用照片训练的地图。",
    }
    (OUT / "map.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"{len(points)} gaussians -> {OUT}")


if __name__ == "__main__":
    main()
