"""休息区一键流程：hloc 建图 -> 出效果图 -> 新照片定位 -> 去畸变 -> 高斯训练。

目录（与本文件同级）：
  mapping/   建图照片
  queries/   用来考定位的新照片，不能和 mapping 重复
  output/    每次运行会清空重建
"""
import argparse
import shutil
import subprocess
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402
import pycolmap  # noqa: E402

from hloc import (  # noqa: E402
    extract_features,
    localize_sfm,
    match_features,
    pairs_from_exhaustive,
    reconstruction,
    visualization,
)
from hloc.utils.viz import save_plot  # noqa: E402

KIT = Path(__file__).resolve().parent
MAPPING = KIT / "mapping"
QUERIES = KIT / "queries"
OUT = KIT / "output"
SFM = OUT / "sfm"
VIS = OUT / "vis"
MIN_INLIERS = 30
# 300 张以内全配对。221 张大约 2.4 万对，4090 上匹配多几分钟，
# 但小步连拍能对上更远的一张，视线夹角才够起步；走回原点也能接上。
EXHAUSTIVE_LIMIT = 300
SEQUENTIAL_WINDOW = 25
SEQUENTIAL_STRIDES = (40, 80)
# 默认起步要大约 16 度、100 个内点。室内小步走达不到，会直接 0 张配准。
MAPPER_OPTIONS = {
    "min_model_size": 3,
    "init_num_trials": 400,
    "mapper": {
        "init_min_num_inliers": 40,
        "init_min_tri_angle": 4.0,
        "init_max_forward_motion": 0.98,
        "init_max_reg_trials": 3,
        "abs_pose_min_num_inliers": 25,
        "filter_min_tri_angle": 1.0,
        "max_reg_trials": 5,
    },
}

FEATURE_CONF = extract_features.confs["superpoint_aachen"]
MATCHER_CONF = match_features.confs["superpoint+lightglue"]


def jpgs(folder):
    return sorted(p.name for p in folder.iterdir() if p.suffix.lower() in {".jpg", ".jpeg", ".png"})


def build_map():
    names = jpgs(MAPPING)
    print(f"\n=== 1. 建图：{len(names)} 张照片 ===")
    pairs = OUT / "pairs-mapping.txt"
    features = extract_features.main(FEATURE_CONF, MAPPING, OUT)
    write_mapping_pairs(names, pairs)
    matches = match_features.main(MATCHER_CONF, pairs, FEATURE_CONF["output"], OUT)
    model = reconstruction.main(
        SFM,
        MAPPING,
        pairs,
        features,
        matches,
        camera_mode=pycolmap.CameraMode.SINGLE,
        image_options={"camera_model": "OPENCV"},
        mapper_options=MAPPER_OPTIONS,
    )
    if model is None:
        raise SystemExit(
            "建图失败：没有一对照片达到起步条件（内点够、视线夹角够）。"
            "日志在 output\\sfm\\colmap.LOG.*"
        )
    registered = sorted(img.name for img in model.images.values())
    missing = sorted(set(names) - set(registered))
    print(f"配准成功 {len(registered)}/{len(names)} 张，三维点 {model.num_points3D()} 个")
    if missing:
        print("没配准上的照片：" + ", ".join(missing))
    export_points(model, OUT / "sparse_points.ply")
    return model, features


def write_mapping_pairs(names, path):
    if len(names) <= EXHAUSTIVE_LIMIT:
        pairs_from_exhaustive.main(path, image_list=names)
        count = len(names) * (len(names) - 1) // 2
        print(f"全配对 {count} 对")
        return
    pairs = set()
    for i, name in enumerate(names):
        for j in range(i + 1, min(i + 1 + SEQUENTIAL_WINDOW, len(names))):
            pairs.add((name, names[j]))
        for step in SEQUENTIAL_STRIDES:
            j = i + step
            if j < len(names):
                pairs.add((name, names[j]))
    for a in names[:15]:
        for b in names[-15:]:
            pairs.add((a, b))
    path.write_text("\n".join(f"{a} {b}" for a, b in sorted(pairs)), encoding="utf-8")
    print(f"顺序配对 {len(pairs)} 对（后 {SEQUENTIAL_WINDOW} 张，再加更远的几张和首尾）")


def export_points(model, path):
    model.export_PLY(str(path))
    data = path.read_bytes()
    end = data.index(b"end_header") + len(b"end_header")
    body = data[end:].removeprefix(b"\r\n").removeprefix(b"\n")
    path.write_bytes(data[:end].replace(b"\r\n", b"\n") + b"\n" + body)


def draw_map(model):
    print("\n=== 2. 出建图效果图 output/vis/map_*.png ===")
    VIS.mkdir(parents=True, exist_ok=True)
    image_ids = sorted(model.reg_image_ids())
    step = max(1, len(image_ids) // 40)
    for image_id in image_ids[::step]:
        name = model.images[image_id].name
        visualization.visualize_sfm_2d(model, MAPPING, color_by="visibility", selected=[image_id], dpi=100)
        save_plot(VIS / f"map_{Path(name).stem}.png")
        plt.close("all")


def localize(model, features):
    names = jpgs(QUERIES)
    if not names:
        print("\nqueries 里没有照片，跳过定位")
        return []
    print(f"\n=== 3. 定位：{len(names)} 张新照片 ===")
    overlap = sorted(set(names) & set(jpgs(MAPPING)))
    if overlap:
        raise SystemExit("queries 和 mapping 里有同名照片，考题不能用建图照片：" + ", ".join(overlap))

    camera = next(iter(model.cameras.values()))
    params = " ".join(str(float(x)) for x in camera.params)
    query_list = OUT / "queries.txt"
    query_list.write_text(
        "".join(f"{n} {camera.model.name} {camera.width} {camera.height} {params}\n" for n in names),
        encoding="utf-8",
    )
    db_names = sorted(img.name for img in model.images.values())
    pairs = OUT / "pairs-query.txt"
    extract_features.main(FEATURE_CONF, QUERIES, feature_path=features)
    pairs_from_exhaustive.main(pairs, image_list=names, ref_list=db_names)
    matches = OUT / "matches-query.h5"
    match_features.main(MATCHER_CONF, pairs, features, matches=matches)
    results = OUT / "poses.txt"
    localize_sfm.main(model, query_list, pairs, features, matches, results)

    import pickle

    with open(f"{results}_logs.pkl", "rb") as handle:
        logs = pickle.load(handle)
    poses = {}
    for line in results.read_text(encoding="utf-8").splitlines():
        name, *values = line.split()
        qw, qx, qy, qz, tx, ty, tz = map(float, values)
        rotation = pycolmap.Rotation3d(np.array([qx, qy, qz, qw])).matrix()
        poses[name] = -rotation.T @ np.array([tx, ty, tz])

    rows = []
    for name in names:
        log = logs["loc"].get(name, {})
        ret = log.get("PnP_ret")
        inliers = 0 if not ret else int(ret.get("num_inliers", 0))
        ok = inliers >= MIN_INLIERS
        center = poses.get(name)
        rows.append((name, int(log.get("num_matches", 0)), inliers, ok, center))
        if ret:
            try:
                visualization.visualize_loc_from_log(QUERIES, name, log, model, MAPPING, top_k_db=1, dpi=100)
                save_plot(VIS / f"loc_{Path(name).stem}.png")
            finally:
                plt.close("all")
    return rows


def write_report(model, rows):
    lines = [
        "休息区 hloc 结果",
        f"建图照片 {len(jpgs(MAPPING))} 张，配准成功 {len(model.reg_image_ids())} 张，三维点 {model.num_points3D()} 个",
        "",
        f"定位判定：内点 >= {MIN_INLIERS} 才算成功。坐标是这次重建的坐标系，不是米。",
    ]
    for name, matches, inliers, ok, center in rows:
        position = "-" if center is None or not ok else "x %.3f  y %.3f  z %.3f" % tuple(center)
        lines.append(f"{name}  匹配 {matches}  内点 {inliers}  {'成功' if ok else '不可用'}  {position}")
    text = "\n".join(lines) + "\n"
    (OUT / "结果.txt").write_text(text, encoding="utf-8")
    print("\n" + text)


def undistort():
    print("\n=== 4. 去畸变，准备高斯训练 ===")
    target = OUT / "undistorted"
    pycolmap.undistort_images(str(target), str(SFM), str(MAPPING))
    return target


def train(data_dir, steps):
    print("\n=== 5. 高斯训练 output/gsplat/point_cloud.ply ===")
    subprocess.run(
        [
            sys.executable,
            str(KIT / "train_gsplat.py"),
            "--data_dir",
            str(data_dir),
            "--result_dir",
            str(OUT / "gsplat"),
            "--max_steps",
            str(steps),
        ],
        check=True,
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--skip_train", action="store_true")
    parser.add_argument("--steps", type=int, default=0, help="0 = 按配准照片数自动定")
    parser.add_argument("--train_only", action="store_true", help="沿用 output 里已建好的地图，只重新训练高斯")
    parser.add_argument("--localize_only", action="store_true", help="沿用已建好的地图，只给 queries 里的新照片算坐标")
    parser.add_argument("--reconstruct_only", action="store_true", help="沿用已算好的特征和匹配，只重新建图")
    args = parser.parse_args()

    if args.localize_only:
        feature_path = OUT / (FEATURE_CONF["output"] + ".h5")
        if not SFM.is_dir() or not feature_path.is_file():
            raise SystemExit("还没有建好的地图，先完整跑一次")
        if not jpgs(QUERIES):
            raise SystemExit("queries 里没有新照片")
        model = pycolmap.Reconstruction(str(SFM))
        rows = localize(model, feature_path)
        write_report(model, rows)
        print(f"定位结果 {OUT}\\结果.txt")
        print(f"对照图   {VIS}\\loc_*.png")
        return

    if args.train_only:
        data_dir = OUT / "undistorted"
        if not (data_dir / "images").is_dir():
            raise SystemExit("output/undistorted 不存在，先完整跑一次")
        model = pycolmap.Reconstruction(str(SFM))
        steps = args.steps or min(30000, max(7000, 100 * len(model.reg_image_ids())))
        shutil.rmtree(OUT / "gsplat", ignore_errors=True)
        train(data_dir, steps)
        print(f"\n高斯模型 {OUT}\\gsplat\\point_cloud.ply   拖进 https://superspl.at/editor")
        return

    feature_path = OUT / (FEATURE_CONF["output"] + ".h5")
    if args.reconstruct_only:
        if not feature_path.is_file() or not (OUT / "pairs-mapping.txt").is_file():
            raise SystemExit("没有已算好的特征和配对。请运行 一键运行.bat")
        print("沿用已有特征和匹配，只重新建图")
    else:
        if OUT.exists():
            shutil.rmtree(OUT)
        OUT.mkdir(parents=True)

    model, features = build_map()
    draw_map(model)
    rows = localize(model, features)
    write_report(model, rows)
    if not args.skip_train:
        steps = args.steps or min(30000, max(7000, 100 * len(model.reg_image_ids())))
        train(undistort(), steps)

    print("\n完成。看效果：")
    print(f"  建图效果图   {VIS}\\map_*.png   蓝点=进了三维地图的特征，红点=没进")
    print(f"  定位效果图   {VIS}\\loc_*.png   新照片和最像的建图照片之间的连线，绿=内点")
    print(f"  定位结果     {OUT}\\结果.txt")
    print(f"  稀疏点云     {OUT}\\sparse_points.ply")
    print(f"  高斯模型     {OUT}\\gsplat\\point_cloud.ply   拖进 https://superspl.at/editor")


if __name__ == "__main__":
    main()
