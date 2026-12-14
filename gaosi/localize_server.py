"""休息区视觉定位服务。

网页只负责拍照并把 JPEG 传过来。这个脚本在 4090 上对照已经建好的地图，算出相机中心。
高斯 ply 只负责把房间画出来，不算人站在哪。

启动（必须在 gaussian 环境，里面才有 hloc、torch、pycolmap）：
  python localize_server.py --map D:\\facefusion\\museum\\office_kit2

更完整的流程说明见同目录 说明.txt。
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

# 内点少于此数就不当作定位成功，页面上不给坐标。
MIN_INLIERS = 30
# 建图时 hloc 写出的特征文件名，和 superpoint_aachen 那套配置对应。
FEATURE_H5 = "feats-superpoint-n4096-r1024.h5"
MAX_BYTES = 20 * 1024 * 1024
HERE = Path(__file__).resolve().parent
PAGE = HERE / "web" / "index.html"
# 先比 8 张建图照片。内点不够再扩大到 16、24，够了就停。
REF_STAGES = (8, 16, 24)
# 和建图时 SuperPoint 的 resize_max 一致，长边超过这个值先缩小再提点。
RESIZE_MAX = 1024

# 显卡同一时间只能算一帧，后来的请求在这里排队。
LOCK = threading.Lock()
# 给网页 GET /api/status 看的状态。ready 为 False 时页面显示「地图未就绪」。
STATE = {
    "ready": False,
    "message": "还没检查地图",
    "registered": 0,
    "points": 0,
    "width": 0,
    "height": 0,
}
# 启动成功后放进这里：重建、相机、模型、每张建图照片的特征。每帧只读，不再重新加载。
MAP = {}


def kit_from(path: Path):
    """判断命令行传来的目录是哪一种。

    套件根目录：里面有 output/sfm，例如 D:\\facefusion\\museum\\office_kit2。
    也可以直接传 output 目录，只要旁边有特征 h5。
    两种都不是就返回 None，调用方会把原因写进 STATE["message"]。
    """
    path = path.resolve()
    if (path / "output" / "sfm").is_dir():
        return path, path / "output"
    if (path / "sfm").is_dir() and (path / FEATURE_H5).is_file():
        return path.parent, path
    return None


def image_center(image):
    """从一张建图照片的位姿算出相机中心，三维坐标。

    COLMAP 存的是「世界点怎么变到这张照片」的位姿，平移 t 不是人站的位置。
    相机中心 C = -R 的转置 × t。新版 pycolmap 可以直接问 projection_center。
    算出来的点用来找「离上一帧最近的建图照片」。
    """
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
    """启动时做一次：把模型和全部建图特征装进显存。

    SuperPoint 负责在新照片上找角点。
    LightGlue 负责判断新角点和旧角点是不是同一个东西。
    db 的每一项是一张建图照片：角点、描述子、这张照片每个角点对应哪个三维点（没有就是 -1）。
    centers 是这些建图相机的中心，给 pick_refs 排序用。
    """
    import h5py
    import numpy as np
    import torch
    from hloc import extractors, matchers
    from hloc.utils.base_model import dynamic_load

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    # eval()：关掉训练状态。to(device)：权重放到显卡。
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
            # points2D 和 keypoints 按同一个下标对齐。对上了三维点就记下点的编号。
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
    """启动时读地图。成功才把 STATE["ready"] 设为 True。

    缺目录、缺特征文件、没有 pycolmap、重建是空的、模型加载失败，都只写 message 并返回。
    进程仍会听端口，网页能连上，但状态是「地图未就绪」，正文就是这里的 message。
    """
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
    # 查询照片沿用建图相机的型号和内参。手机必须是同一支 1 倍镜头，裁成同样的宽高。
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
    """把网页传来的 JPEG 变成和建图相机一样的宽高。

    先按 EXIF 转正，再居中裁成相同宽高比，最后缩放到建图分辨率。
    不裁的话，手机画面和建图照片视野不一致，后面的内参是错的。
    """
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
    """对这一帧跑 SuperPoint，得到角点和描述子。

    返回的角点坐标已经换算回裁切后的原图像素，和建图特征用的是同一套尺度。
    size 是送进网络前的宽高，匹配器需要它占位，并不真的再看一遍图像。
    """
    import cv2
    import numpy as np
    import torch

    gray = np.asarray(image.convert("L"), dtype=np.float32)
    original = np.array([gray.shape[1], gray.shape[0]], dtype=np.float32)
    if max(original) > RESIZE_MAX:
        scale = RESIZE_MAX / max(original)
        size = (int(round(original[0] * scale)), int(round(original[1] * scale)))
        gray = cv2.resize(gray, size, interpolation=cv2.INTER_AREA)
    # 形状是 [1 张图, 1 个灰度通道, 高, 宽]，数值缩到 0~1。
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
    """挑出最多 count 张建图照片来和当前帧比。

    还没有上一帧坐标时，在全部照片里均匀抽，避免只抽到文件名最靠前的一角。
    已经定上过，就按相机中心距离从近到远排，人慢慢走时下一帧只比附近的照片。
    """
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
    """用 LightGlue 把当前帧和 names 里还没比过的建图照片配对。

    seen 里已有的跳过：从 8 张扩大到 16 张时，前 8 张不用再算。
    matches0[i] 是当前帧第 i 个角点对上的旧照片角点下标，-1 表示没对上。
    image0、image1 是空张量，LightGlue 只拿它们的宽高，不看像素。
    """
    import torch

    extra = []
    matcher = MAP["matcher"]
    device = MAP["device"]
    # 前面加一维，变成 batch=1，和模型要求的输入形状一致。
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
    """用对上的角点求这一帧的相机位姿。

    旧照片的角点如果在建图时连着一个三维点，这一对就能写成：
    新照片上的像素  <->  房间里的一个三维点。
    pycolmap 根据一批这样的对应解相机位姿（PnP），并丢掉互相矛盾的点。
    对应太少，或者解失败，返回 None。第二个返回值是参加统计的匹配条数。
    """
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
            # COLMAP 的像素坐标原点在像素中心，所以加 0.5。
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
    """从 PnP 结果取出相机中心和朝向角。

    返回的 center 就是页面上的 X Y Z，单位是这次重建的坐标，不是米。
    yaw 是相机朝向：正对建图坐标系的 +Z 时接近 0 度。页面目前没有显示它。
    """
    import numpy as np

    pose = ret["cam_from_world"]
    rotation = pose.rotation.matrix()
    translation = np.asarray(pose.translation, dtype=np.float64)
    center = -rotation.T @ translation
    forward = rotation.T @ np.array([0.0, 0.0, 1.0])
    yaw = math.degrees(math.atan2(float(forward[0]), float(forward[2])))
    return [float(v) for v in center], yaw


def localize(raw: bytes):
    """处理网页 POST 来的一张 JPEG，返回一份 JSON 用的字典。

    ok 为 True 才填 x y z。内点不到 30，坐标留空，页面显示未定位。
    成功后把相机中心记到 MAP["last_center"]，下一帧优先比附近的建图照片。
    """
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
    """最小 HTTP 接口。网页只使用 /api/status 和 /api/localize。"""

    def log_message(self, fmt, *args):
        # 默认日志写到 stderr，这里改成黑窗口能直接看到的一行。
        print("[%s] %s" % (self.log_date_time_string(), fmt % args))

    def _cors(self):
        # 允许别的端口（例如 Mac 上的 5174）来调这个接口。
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
        # 浏览器正式 POST 之前会先问一次是否允许跨域，这里直接回答允许。
        self.send_response(204)
        self._cors()
        self.end_headers()

    def do_GET(self):
        path = urlparse(self.path).path
        if path in ("/", "/index.html"):
            # 早期的单页。现在手机打开的是 gaosi-vue3，不是这一页。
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
    """读参数、装地图、一直等网页把照片发过来。Ctrl+C 结束。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("--map", type=Path, default=Path(r"D:\facefusion\museum\office_kit2"))
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    load_map(args.map)
    print(STATE["message"])
    if STATE["ready"]:
        print(f"配准照片 {STATE['registered']} 张，三维点 {STATE['points']} 个")
    # 0.0.0.0 表示这台机器的所有网卡都听，手机才能用 IP 访问到。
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
