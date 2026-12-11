"""休息区视觉定位。

高斯 ply 只负责把房间显示出来，不算“你站在哪”。
坐标来自已经建好的 hloc 地图：output/sfm + SuperPoint 特征。
手机后置 1 倍主摄拍一张，这个页面把坐标画在画面上，相当于眼镜里要显示的那一屏。

在 4090 上运行（gaussian 环境里才有 hloc）：
  python localize_server.py --map D:\\facefusion\\museum\\office_kit2
"""
import argparse
import json
import math
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

MIN_INLIERS = 30
QUERY_NAME = "live.jpg"
FEATURE_H5 = "feats-superpoint-n4096-r1024.h5"
MAX_BYTES = 20 * 1024 * 1024
HERE = Path(__file__).resolve().parent
PAGE = HERE / "web" / "index.html"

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
    MAP.update(
        kit=kit,
        output=output,
        sfm=sfm,
        features=features,
        model=model,
        db_names=sorted(img.name for img in model.images.values()),
        camera_spec=f"{model_name} {camera.width} {camera.height} {params}",
        width=int(camera.width),
        height=int(camera.height),
    )
    STATE.update(
        ready=True,
        message="休息区地图已载入。用手机 1 倍主摄，竖着拍建过图的位置。",
        registered=len(model.images),
        points=int(model.num_points3D()),
        width=int(camera.width),
        height=int(camera.height),
    )


def fit_query(raw: bytes, width: int, height: int) -> bytes:
    import io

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
    resample = getattr(getattr(Image, "Resampling", Image), "LANCZOS")
    image = image.resize((width, height), resample)
    out = io.BytesIO()
    image.save(out, "JPEG", quality=92)
    return out.getvalue()


def camera_center(qw, qx, qy, qz, tx, ty, tz):
    import numpy as np
    import pycolmap

    rotation = pycolmap.Rotation3d(np.array([qx, qy, qz, qw])).matrix()
    center = -rotation.T @ np.array([tx, ty, tz])
    forward = rotation.T @ np.array([0.0, 0.0, 1.0])
    yaw = math.degrees(math.atan2(float(forward[0]), float(forward[2])))
    return [float(v) for v in center], yaw


def localize(raw: bytes):
    if not STATE["ready"]:
        return {"ok": False, "message": STATE["message"]}
    try:
        jpeg = fit_query(raw, MAP["width"], MAP["height"])
    except Exception as error:
        return {"ok": False, "message": f"这张图打不开，请用页面上的拍照。{error}"}

    work = MAP["output"] / "live"
    work.mkdir(parents=True, exist_ok=True)
    (work / QUERY_NAME).write_bytes(jpeg)
    (work / "queries.txt").write_text(
        f"{QUERY_NAME} {MAP['camera_spec']}\n", encoding="utf-8"
    )

    import h5py
    from hloc import extract_features, localize_sfm, match_features, pairs_from_exhaustive

    with h5py.File(MAP["features"], "a") as handle:
        if QUERY_NAME in handle:
            del handle[QUERY_NAME]

    conf = extract_features.confs["superpoint_aachen"]
    matcher = match_features.confs["superpoint+lightglue"]
    extract_features.main(conf, work, feature_path=MAP["features"], image_list=[QUERY_NAME])
    pairs = work / "pairs-live.txt"
    pairs_from_exhaustive.main(pairs, image_list=[QUERY_NAME], ref_list=MAP["db_names"])
    matches = work / "matches-live.h5"
    match_features.main(matcher, pairs, MAP["features"], matches=matches, overwrite=True)
    poses = work / "poses-live.txt"
    localize_sfm.main(MAP["model"], work / "queries.txt", pairs, MAP["features"], matches, poses)

    import pickle

    with open(f"{poses}_logs.pkl", "rb") as handle:
        logs = pickle.load(handle)
    log = logs.get("loc", {}).get(QUERY_NAME, {})
    ret = log.get("PnP_ret") or {}
    inliers = int(ret.get("num_inliers", 0) or 0)
    matched = int(log.get("num_matches", 0) or 0)
    result = {
        "ok": inliers >= MIN_INLIERS,
        "inliers": inliers,
        "matches": matched,
        "min_inliers": MIN_INLIERS,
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

    center = None
    for line in poses.read_text(encoding="utf-8").splitlines():
        name, *values = line.split()
        if name != QUERY_NAME or len(values) != 7:
            continue
        qw, qx, qy, qz, tx, ty, tz = map(float, values)
        center, yaw = camera_center(qw, qx, qy, qz, tx, ty, tz)
        result["yaw"] = round(yaw, 1)
    if center is None:
        result["ok"] = False
        result["message"] = "定位没有写出坐标"
        return result
    result["x"], result["y"], result["z"] = [round(v, 3) for v in center]
    result["message"] = "定位成功。这是休息区地图的重建坐标，不是米。"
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
