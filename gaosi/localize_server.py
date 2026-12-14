"""休息区视觉定位。

高斯 ply 只负责把房间显示出来，不算“你站在哪”。
坐标来自已经建好的 hloc 地图：output/sfm + SuperPoint 特征。
手机后置 1 倍主摄拍一张，这个页面把坐标画在画面上，相当于眼镜里要显示的那一屏。

在 4090 上运行（gaussian 环境里才有 hloc）：
  python localize_server.py --map D:\\facefusion\\museum\\office_kit2
"""
import argparse
import io
import json
import math
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

MIN_INLIERS = 30
FEATURE_H5 = "feats-superpoint-n4096-r1024.h5"
MAX_BYTES = 20 * 1024 * 1024
HERE = Path(__file__).resolve().parent
PAGE = HERE / "web" / "index.html"
# 先跟最近的几张对照，不够再加。不要每帧跟整张地图全比。
REF_STAGES = (8, 16, 24)
RESIZE_MAX = 1024

LOCK = threading.Lock()
STATE = {
    "ready": False,
    "message": "还没检查地图",
    "registered": 0,
    "points": 0,
    "width": 0,
    "height": 0,
}
MAP = {}


def kit_from(path: Path):
    path = path.resolve()
    if (path / "output" / "sfm").is_dir():
        return path, path / "output"
    if (path / "sfm").is_dir() and (path / FEATURE_H5).is_file():
        return path.parent, path
    return None


def image_center(image):
    import numpy as np

    if hasattr(image, "projection_center"):
        try:
            return np.asarray(image.projection_center(), dtype=np.float64)
        except Exception:
            pass
    pose = image.cam_from_world()
    rotation = pose.rotation.matrix()
    translation = np.asarray(pose.translation, dtype=np.float64)
    return -rotation.T @ translation


def load_engine(model, features):
    import h5py
    import numpy as np
    import torch
    from hloc import extractors, matchers
    from hloc.utils.base_model import dynamic_load

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    extractor = dynamic_load(extractors, "superpoint")(
        {"name": "superpoint", "nms_radius": 3, "max_keypoints": 4096}
    ).eval().to(device)
    matcher = dynamic_load(matchers, "lightglue")(
        {
            "name": "lightglue",
            "features": "superpoint",
            "depth_confidence": 0.95,
            "width_confidence": 0.99,
        }
    ).eval().to(device)

    db = {}
    centers = {}
    with h5py.File(features, "r") as handle:
        for image in model.images.values():
            name = image.name
            if name not in handle:
                continue
            group = handle[name]
            keypoints = np.asarray(group["keypoints"], dtype=np.float32)
            descriptors = np.asarray(group["descriptors"], dtype=np.float32)
            size = np.asarray(group["image_size"])
            p3d = np.array(
                [p.point3D_id if p.has_point3D() else -1 for p in image.points2D],
                dtype=np.int64,
            )
            if len(p3d) != len(keypoints):
                continue
            db[name] = {
                "keypoints": torch.from_numpy(keypoints).to(device),
                "descriptors": torch.from_numpy(descriptors).to(device),
                "width": int(size[0]),
                "height": int(size[1]),
                "p3d": p3d,
            }
            centers[name] = image_center(image)
    if not db:
        raise RuntimeError("特征文件里没有能用的建图照片")
    return {
        "device": device,
        "extractor": extractor,
        "matcher": matcher,
        "db": db,
        "centers": centers,
    }


def load_map(map_dir: Path):
    found = kit_from(map_dir)
    if found is None:
        STATE["message"] = f"没找到地图。确认这个目录还在：{map_dir}\\output\\sfm"
        return
    kit, output = found
    sfm = output / "sfm"
    features = output / FEATURE_H5
    if not features.is_file():
        STATE["message"] = f"地图目录在，但没有特征文件 {FEATURE_H5}"
        return
    try:
        import pycolmap
    except Exception as error:
        STATE["message"] = f"这台电脑没有 pycolmap，请在 4090 的 gaussian 环境里启动。{error}"
        return
    model = pycolmap.Reconstruction(str(sfm))
    if len(model.images) == 0:
        STATE["message"] = "地图里没有配准成功的照片"
        return
    image = next(iter(model.images.values()))
    camera = model.cameras[image.camera_id]
    model_name = camera.model.name if hasattr(camera.model, "name") else str(camera.model)
    params = " ".join(str(float(x)) for x in camera.params)
    try:
        engine = load_engine(model, features)
    except Exception as error:
        STATE["message"] = f"特征模型没装上。请在 4090 的 gaussian 环境里启动。{error}"
        return
    MAP.update(
        kit=kit,
        output=output,
        sfm=sfm,
        features=features,
        model=model,
        db_names=sorted(engine["db"]),
        camera=camera,
        camera_spec=f"{model_name} {camera.width} {camera.height} {params}",
        width=int(camera.width),
        height=int(camera.height),
        last_center=None,
        **engine,
    )
    STATE.update(
        ready=True,
        message="休息区地图已载入。用手机 1 倍主摄，竖着拍建过图的位置。",
        registered=len(engine["db"]),
        points=int(model.num_points3D()),
        width=int(camera.width),
        height=int(camera.height),
    )


def fit_query(raw: bytes, width: int, height: int):
    from PIL import Image, ImageOps

    image = Image.open(io.BytesIO(raw))
    image = ImageOps.exif_transpose(image).convert("RGB")
    target = width / height
    w, h = image.size
    if w / h > target:
        new_w = int(round(h * target))
        left = (w - new_w) // 2
        image = image.crop((left, 0, left + new_w, h))
    else:
        new_h = int(round(w / target))
        top = (h - new_h) // 2
        image = image.crop((0, top, w, top + new_h))
    resample = getattr(getattr(Image, "Resampling", Image), "BILINEAR")
    return image.resize((width, height), resample)


def extract_query(image):
    import cv2
    import numpy as np
    import torch

    gray = np.asarray(image.convert("L"), dtype=np.float32)
    original = np.array([gray.shape[1], gray.shape[0]], dtype=np.float32)
    if max(original) > RESIZE_MAX:
        scale = RESIZE_MAX / max(original)
        size = (int(round(original[0] * scale)), int(round(original[1] * scale)))
        gray = cv2.resize(gray, size, interpolation=cv2.INTER_AREA)
    tensor = torch.from_numpy(gray / 255.0)[None, None].to(MAP["device"])
    with torch.inference_mode():
        pred = MAP["extractor"]({"image": tensor})
    keypoints = pred["keypoints"][0]
    descriptors = pred["descriptors"][0]
    size = np.array([gray.shape[1], gray.shape[0]], dtype=np.float32)
    scales = torch.as_tensor(original / size, device=keypoints.device, dtype=keypoints.dtype)
    keypoints = (keypoints + 0.5) * scales - 0.5
    return keypoints, descriptors, original.astype(int)


def pick_refs(count):
    import numpy as np

    names = MAP["db_names"]
    if count >= len(names):
        return list(names)
    center = MAP.get("last_center")
    if center is None:
        index = np.linspace(0, len(names) - 1, count, dtype=int)
        return [names[i] for i in index]
    order = sorted(names, key=lambda name: float(np.linalg.norm(MAP["centers"][name] - center)))
    return order[:count]


def match_refs(keypoints, descriptors, size, names, seen):
    import torch

    extra = []
    matcher = MAP["matcher"]
    device = MAP["device"]
    qk = keypoints[None]
    qd = descriptors[None]
    image0 = torch.empty((1, 1, int(size[1]), int(size[0])), device=device)
    with torch.inference_mode():
        for name in names:
            if name in seen:
                continue
            db = MAP["db"][name]
            pred = matcher(
                {
                    "image0": image0,
                    "keypoints0": qk,
                    "descriptors0": qd,
                    "image1": torch.empty((1, 1, db["height"], db["width"]), device=device),
                    "keypoints1": db["keypoints"][None],
                    "descriptors1": db["descriptors"][None],
                }
            )
            matches0 = pred["matches0"][0].detach().cpu().numpy()
            extra.append((name, matches0))
            seen.add(name)
    return extra


def pose_from_matches(keypoints, pairs):
    import numpy as np
    import pycolmap

    points2d = []
    points3d = []
    num_matches = 0
    kpts = keypoints.detach().cpu().numpy()
    model = MAP["model"]
    for name, matches0 in pairs:
        p3d = MAP["db"][name]["p3d"]
        for index, mapped in enumerate(matches0):
            if mapped < 0:
                continue
            mapped = int(mapped)
            if mapped >= len(p3d):
                continue
            point_id = int(p3d[mapped])
            if point_id < 0:
                continue
            num_matches += 1
            points2d.append(kpts[index] + 0.5)
            points3d.append(model.points3D[point_id].xyz)
    if len(points2d) < MIN_INLIERS:
        return None, num_matches
    ret = pycolmap.estimate_and_refine_absolute_pose(
        np.asarray(points2d, dtype=np.float64),
        np.asarray(points3d, dtype=np.float64),
        MAP["camera"],
        estimation_options={"ransac": {"max_error": 12}},
    )
    return ret, num_matches


def pose_center(ret):
    import numpy as np

    pose = ret["cam_from_world"]
    rotation = pose.rotation.matrix()
    translation = np.asarray(pose.translation, dtype=np.float64)
    center = -rotation.T @ translation
    forward = rotation.T @ np.array([0.0, 0.0, 1.0])
    yaw = math.degrees(math.atan2(float(forward[0]), float(forward[2])))
    return [float(v) for v in center], yaw


def localize(raw: bytes):
    if not STATE["ready"]:
        return {"ok": False, "message": STATE["message"]}
    started = time.perf_counter()
    try:
        image = fit_query(raw, MAP["width"], MAP["height"])
    except Exception as error:
        return {"ok": False, "message": f"这张图打不开，请用页面上的拍照。{error}"}

    keypoints, descriptors, size = extract_query(image)
    seen = set()
    pairs = []
    ret = None
    matched = 0
    inliers = 0
    for count in REF_STAGES:
        names = pick_refs(count)
        pairs.extend(match_refs(keypoints, descriptors, size, names, seen))
        ret, matched = pose_from_matches(keypoints, pairs)
        inliers = 0 if not ret else int(ret.get("num_inliers", 0) or 0)
        if inliers >= MIN_INLIERS:
            break

    elapsed = time.perf_counter() - started
    result = {
        "ok": inliers >= MIN_INLIERS,
        "inliers": inliers,
        "matches": matched,
        "min_inliers": MIN_INLIERS,
        "seconds": round(elapsed, 2),
        "x": None,
        "y": None,
        "z": None,
        "yaw": None,
    }
    if not result["ok"]:
        result["message"] = (
            f"没定上。内点 {inliers}，要达到 {MIN_INLIERS}。"
            "站在休息区里已经拍过的位置，用 1 倍主摄再拍一张。"
        )
        return result
    center, yaw = pose_center(ret)
    MAP["last_center"] = center
    result["yaw"] = round(yaw, 1)
    result["x"], result["y"], result["z"] = [round(v, 3) for v in center]
    result["message"] = (
        f"定位成功。对照 {len(seen)} 张建图照片，耗时 {elapsed:.1f} 秒。"
        "这是休息区地图的重建坐标，不是米。"
    )
    return result


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        print("[%s] %s" % (self.log_date_time_string(), fmt % args))

    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")

    def _send(self, code, body, content_type):
        data = body if isinstance(body, bytes) else body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self._cors()
        self.end_headers()
        self.wfile.write(data)

    def do_OPTIONS(self):
        self.send_response(204)
        self._cors()
        self.end_headers()

    def do_GET(self):
        path = urlparse(self.path).path
        if path in ("/", "/index.html"):
            if not PAGE.is_file():
                self._send(500, "缺少 web/index.html", "text/plain; charset=utf-8")
                return
            self._send(200, PAGE.read_bytes(), "text/html; charset=utf-8")
            return
        if path == "/api/status":
            self._send(200, json.dumps(STATE, ensure_ascii=False), "application/json; charset=utf-8")
            return
        self._send(404, "not found", "text/plain; charset=utf-8")

    def do_POST(self):
        path = urlparse(self.path).path
        if path != "/api/localize":
            self._send(404, "not found", "text/plain; charset=utf-8")
            return
        length = int(self.headers.get("Content-Length", "0") or 0)
        if length <= 0 or length > MAX_BYTES:
            self._send(400, json.dumps({"ok": False, "message": "照片为空或超过 20MB"}, ensure_ascii=False), "application/json; charset=utf-8")
            return
        raw = self.rfile.read(length)
        with LOCK:
            try:
                result = localize(raw)
            except Exception as error:
                result = {"ok": False, "message": f"定位出错：{error}"}
        print(result.get("message", result))
        self._send(200, json.dumps(result, ensure_ascii=False), "application/json; charset=utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--map", type=Path, default=Path(r"D:\facefusion\museum\office_kit2"))
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    load_map(args.map)
    print(STATE["message"])
    if STATE["ready"]:
        print(f"配准照片 {STATE['registered']} 张，三维点 {STATE['points']} 个")
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(f"本机打开  http://127.0.0.1:{args.port}")
    print("手机和这台电脑连同一个网络，浏览器打开 http://这台电脑的IP:%s" % args.port)
    print("用手机 1 倍主摄。笔记本摄像头不是这支镜头，定不上。")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止")


if __name__ == "__main__":
    main()
