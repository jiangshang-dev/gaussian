#!/usr/bin/env python3
"""用现成的 gsplat 1.5.3 Windows 轮子训练，不在本机编译 CUDA。

依赖：Python 3.10、torch 2.4.1+cu124、gsplat 1.5.3+pt24cu124。
COLMAP 已经跑完，直接读 work/undistorted。
"""

import argparse
import math
import struct
import sys
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F
from PIL import Image

try:
    from gsplat.rendering import rasterization
except ModuleNotFoundError:
    sys.exit(
        "没有可用的 gsplat。请先安装现成轮子：\n"
        "pip install gsplat==1.5.3+pt24cu124 "
        "--index-url https://docs.gsplat.studio/whl/pt24cu124 "
        "--extra-index-url https://pypi.org/simple --no-deps"
    )

SH_C0 = 0.28209479177387814
MODEL_PARAMS = {
    0: 3,
    1: 4,
    2: 4,
    3: 5,
    4: 8,
    5: 8,
    6: 12,
}


def read_cameras(path):
    cameras = {}
    with path.open("rb") as handle:
        count = struct.unpack("<Q", handle.read(8))[0]
        for _ in range(count):
            camera_id, model_id = struct.unpack("<ii", handle.read(8))
            width, height = struct.unpack("<QQ", handle.read(16))
            nparams = MODEL_PARAMS.get(model_id)
            if nparams is None:
                raise SystemExit(f"不认识的 COLMAP 相机模型编号 {model_id}")
            params = struct.unpack("<" + "d" * nparams, handle.read(8 * nparams))
            cameras[camera_id] = (model_id, int(width), int(height), params)
    return cameras


def intrinsics(model_id, params):
    if model_id in (0, 2):
        focal, cx, cy = params[:3]
        return focal, focal, cx, cy
    fx, fy, cx, cy = params[:4]
    return fx, fy, cx, cy


def read_images(path):
    images = []
    with path.open("rb") as handle:
        count = struct.unpack("<Q", handle.read(8))[0]
        for _ in range(count):
            struct.unpack("<i", handle.read(4))
            quat = struct.unpack("<dddd", handle.read(32))
            translation = struct.unpack("<ddd", handle.read(24))
            camera_id = struct.unpack("<i", handle.read(4))[0]
            name = bytearray()
            while True:
                char = handle.read(1)
                if char == b"\x00":
                    break
                name.extend(char)
            npoints = struct.unpack("<Q", handle.read(8))[0]
            handle.seek(npoints * 24, 1)
            images.append((name.decode("utf-8"), camera_id, quat, translation))
    return images


def read_points(path):
    xyz = []
    rgb = []
    with path.open("rb") as handle:
        count = struct.unpack("<Q", handle.read(8))[0]
        for _ in range(count):
            handle.read(8)
            xyz.append(struct.unpack("<ddd", handle.read(24)))
            rgb.append(struct.unpack("<BBB", handle.read(3)))
            handle.read(8)
            track = struct.unpack("<Q", handle.read(8))[0]
            handle.seek(track * 8, 1)
    return np.asarray(xyz, np.float32), np.asarray(rgb, np.float32)


def qvec_to_rotmat(quat):
    w, x, y, z = quat
    return np.array(
        [
            [1 - 2 * y * y - 2 * z * z, 2 * x * y - 2 * z * w, 2 * x * z + 2 * y * w],
            [2 * x * y + 2 * z * w, 1 - 2 * x * x - 2 * z * z, 2 * y * z - 2 * x * w],
            [2 * x * z - 2 * y * w, 2 * y * z + 2 * x * w, 1 - 2 * x * x - 2 * y * y],
        ],
        np.float32,
    )


def find_sparse(data_dir):
    for relative in ("sparse/0", "sparse"):
        folder = data_dir / relative
        if (folder / "cameras.bin").is_file() and (folder / "images.bin").is_file():
            return folder
    raise SystemExit(f"{data_dir} 下面没有 cameras.bin / images.bin")


def load_scene(data_dir, factor):
    sparse = find_sparse(data_dir)
    image_dir = data_dir / "images"
    if not image_dir.is_dir():
        raise SystemExit(f"没有图像目录 {image_dir}")
    cameras = read_cameras(sparse / "cameras.bin")
    records = read_images(sparse / "images.bin")
    points_path = sparse / "points3D.bin"
    if not points_path.is_file():
        raise SystemExit(f"没有 {points_path}")
    xyz, rgb = read_points(points_path)
    if len(xyz) < 10:
        raise SystemExit(f"COLMAP 点太少：{len(xyz)}")

    views = []
    for name, camera_id, quat, translation in records:
        image_path = image_dir / name.replace("\\", "/")
        if not image_path.is_file():
            raise SystemExit(f"找不到图像 {image_path}")
        model_id, width, height, params = cameras[camera_id]
        fx, fy, cx, cy = intrinsics(model_id, params)
        image = Image.open(image_path).convert("RGB")
        if factor > 1:
            image = image.resize(
                (max(1, image.width // factor), max(1, image.height // factor)),
                Image.Resampling.BICUBIC,
            )
        scale_x = image.width / width
        scale_y = image.height / height
        intrinsic = np.array(
            [[fx * scale_x, 0, cx * scale_x], [0, fy * scale_y, cy * scale_y], [0, 0, 1]],
            np.float32,
        )
        world_to_cam = np.eye(4, dtype=np.float32)
        world_to_cam[:3, :3] = qvec_to_rotmat(quat)
        world_to_cam[:3, 3] = np.asarray(translation, np.float32)
        views.append(
            (
                torch.from_numpy(np.asarray(image)),
                torch.from_numpy(intrinsic),
                torch.from_numpy(world_to_cam),
            )
        )
    print(f"读到 {len(views)} 张图，{len(xyz)} 个 COLMAP 点，缩小倍数 {factor}")
    return views, xyz, rgb


def nearest_scales(xyz):
    count = xyz.shape[0]
    sample = xyz[np.random.permutation(count)[: min(count, 4096)]]
    nearest = []
    for start in range(0, count, 1024):
        batch = xyz[start : start + 1024]
        distance = np.linalg.norm(batch[:, None, :] - sample[None, :, :], axis=2)
        distance[distance == 0] = 1e9
        nearest.append(distance.min(axis=1))
    return np.clip(np.concatenate(nearest), 1e-4, None)


def gaussian_window(window, channel, device):
    coords = torch.arange(window, device=device, dtype=torch.float32) - window // 2
    kernel = torch.exp(-(coords ** 2) / (2 * 1.5 ** 2))
    kernel = kernel / kernel.sum()
    kernel2d = kernel[:, None] @ kernel[None, :]
    return kernel2d.expand(channel, 1, window, window).contiguous()


def ssim_loss(left, right):
    # left, right: [1, H, W, 3]
    x = left.permute(0, 3, 1, 2)
    y = right.permute(0, 3, 1, 2)
    channel = x.shape[1]
    weight = gaussian_window(11, channel, x.device)
    mu_x = F.conv2d(x, weight, padding=5, groups=channel)
    mu_y = F.conv2d(y, weight, padding=5, groups=channel)
    sigma_x = F.conv2d(x * x, weight, padding=5, groups=channel) - mu_x * mu_x
    sigma_y = F.conv2d(y * y, weight, padding=5, groups=channel) - mu_y * mu_y
    sigma_xy = F.conv2d(x * y, weight, padding=5, groups=channel) - mu_x * mu_y
    c1 = 0.01 ** 2
    c2 = 0.03 ** 2
    value = ((2 * mu_x * mu_y + c1) * (2 * sigma_xy + c2)) / (
        (mu_x * mu_x + mu_y * mu_y + c1) * (sigma_x + sigma_y + c2)
    )
    return 1.0 - value.mean()


def quat_to_mat(quat):
    quat = quat / quat.norm(dim=-1, keepdim=True).clamp(min=1e-8)
    w, x, y, z = quat.unbind(-1)
    return torch.stack(
        (
            1 - 2 * y * y - 2 * z * z,
            2 * x * y - 2 * z * w,
            2 * x * z + 2 * y * w,
            2 * x * y + 2 * z * w,
            1 - 2 * x * x - 2 * z * z,
            2 * y * z - 2 * x * w,
            2 * x * z - 2 * y * w,
            2 * y * z + 2 * x * w,
            1 - 2 * x * x - 2 * y * y,
        ),
        dim=-1,
    ).reshape(quat.shape[0], 3, 3)


class Splats:
    def __init__(self, xyz, rgb, extent, device):
        scales = np.log(nearest_scales(xyz) * 0.8).astype(np.float32)
        sh0 = ((rgb / 255.0) - 0.5) / SH_C0
        count = xyz.shape[0]
        self.device = device
        self.extent = float(extent)
        self.means = torch.nn.Parameter(torch.from_numpy(xyz).to(device))
        self.log_scales = torch.nn.Parameter(
            torch.from_numpy(scales).to(device).unsqueeze(1).repeat(1, 3)
        )
        self.quats = torch.nn.Parameter(torch.zeros(count, 4, device=device))
        with torch.no_grad():
            self.quats[:, 0] = 1
        self.opacities = torch.nn.Parameter(
            torch.full((count,), math.log(0.1 / 0.9), device=device)
        )
        self.sh = torch.nn.Parameter(torch.zeros(count, 16, 3, device=device))
        with torch.no_grad():
            self.sh[:, 0, :] = torch.from_numpy(sh0).to(device)
        self.means_lr = 1.6e-4 * max(self.extent, 1e-3)
        self.opt = self._optimizer()
        self.grad_sum = torch.zeros(count, device=device)
        self.grad_count = torch.zeros(count, device=device)

    def _optimizer(self):
        return torch.optim.Adam(
            [
                {"params": [self.means], "lr": self.means_lr, "name": "means"},
                {"params": [self.log_scales], "lr": 5e-3, "name": "scales"},
                {"params": [self.quats], "lr": 1e-3, "name": "quats"},
                {"params": [self.opacities], "lr": 5e-2, "name": "opacities"},
                {"params": [self.sh], "lr": 2.5e-3, "name": "sh"},
            ],
            eps=1e-15,
        )

    def replace(self, means, log_scales, quats, opacities, sh, grad_sum, grad_count):
        self.means = torch.nn.Parameter(means.detach())
        self.log_scales = torch.nn.Parameter(log_scales.detach())
        self.quats = torch.nn.Parameter(quats.detach())
        self.opacities = torch.nn.Parameter(opacities.detach())
        self.sh = torch.nn.Parameter(sh.detach())
        self.opt = self._optimizer()
        self.grad_sum = grad_sum.detach()
        self.grad_count = grad_count.detach()

    @property
    def count(self):
        return self.means.shape[0]


def densify(model, cap):
    if model.grad_count.sum() == 0 or model.count >= cap:
        return
    average = model.grad_sum / model.grad_count.clamp(min=1)
    scales = torch.exp(model.log_scales.detach())
    grow = (average > 0.0002) & (model.grad_count > 0)
    big = scales.max(dim=1).values > 0.01 * model.extent
    split = grow & big
    clone = grow & ~big
    if int(split.sum()) + int(clone.sum()) == 0:
        model.grad_sum.zero_()
        model.grad_count.zero_()
        return
    room = cap - model.count
    if room <= 0:
        return
    if int(split.sum()) * 2 + int(clone.sum()) > room:
        order = torch.argsort(average, descending=True)
        chosen = torch.zeros_like(grow)
        used = 0
        for index in order.tolist():
            if not bool(grow[index]):
                continue
            cost = 2 if bool(big[index]) else 1
            if used + cost > room:
                continue
            chosen[index] = True
            used += cost
        split = chosen & big
        clone = chosen & ~big

    parts = [model.means.detach()]
    scale_parts = [model.log_scales.detach()]
    quat_parts = [model.quats.detach()]
    opacity_parts = [model.opacities.detach()]
    sh_parts = [model.sh.detach()]
    grad_parts = [torch.zeros(model.count, device=model.device)]
    count_parts = [torch.zeros(model.count, device=model.device)]

    if int(clone.sum()):
        parts.append(model.means.detach()[clone])
        scale_parts.append(model.log_scales.detach()[clone])
        quat_parts.append(model.quats.detach()[clone])
        opacity_parts.append(model.opacities.detach()[clone])
        sh_parts.append(model.sh.detach()[clone])
        extra = int(clone.sum())
        grad_parts.append(torch.zeros(extra, device=model.device))
        count_parts.append(torch.zeros(extra, device=model.device))

    if int(split.sum()):
        selected_scales = scales[split]
        samples = torch.randn_like(selected_scales) * selected_scales
        rotation = quat_to_mat(model.quats.detach()[split])
        offset = torch.bmm(rotation, samples.unsqueeze(-1)).squeeze(-1)
        selected_means = model.means.detach()[split]
        parts.append(torch.cat([selected_means + offset, selected_means - offset], 0))
        scale_parts.append(torch.log(selected_scales / 1.6).repeat(2, 1))
        quat_parts.append(model.quats.detach()[split].repeat(2, 1))
        opacity_parts.append(model.opacities.detach()[split].repeat(2))
        sh_parts.append(model.sh.detach()[split].repeat(2, 1, 1))
        extra = int(split.sum()) * 2
        grad_parts.append(torch.zeros(extra, device=model.device))
        count_parts.append(torch.zeros(extra, device=model.device))
        keep = ~split
        parts[0] = parts[0][keep]
        scale_parts[0] = scale_parts[0][keep]
        quat_parts[0] = quat_parts[0][keep]
        opacity_parts[0] = opacity_parts[0][keep]
        sh_parts[0] = sh_parts[0][keep]
        grad_parts[0] = grad_parts[0][keep]
        count_parts[0] = count_parts[0][keep]

    model.replace(
        torch.cat(parts, 0),
        torch.cat(scale_parts, 0),
        torch.cat(quat_parts, 0),
        torch.cat(opacity_parts, 0),
        torch.cat(sh_parts, 0),
        torch.cat(grad_parts, 0),
        torch.cat(count_parts, 0),
    )


def prune(model, minimum=1000):
    keep = torch.sigmoid(model.opacities.detach()) > 0.01
    if int(keep.sum()) < minimum or int(keep.sum()) == model.count:
        return
    model.replace(
        model.means.detach()[keep],
        model.log_scales.detach()[keep],
        model.quats.detach()[keep],
        model.opacities.detach()[keep],
        model.sh.detach()[keep],
        model.grad_sum[keep],
        model.grad_count[keep],
    )


def save_ply(path, model):
    means = model.means.detach()
    sh0 = model.sh.detach()[:, 0, :]
    rest = model.sh.detach()[:, 1:, :].permute(0, 2, 1).reshape(model.count, -1)
    values = torch.cat(
        [
            means,
            sh0,
            rest,
            model.opacities.detach()[:, None],
            model.log_scales.detach(),
            model.quats.detach(),
        ],
        dim=1,
    ).float()
    finite = torch.isfinite(values).all(dim=1)
    values = values[finite].cpu().numpy().astype("<f4")
    names = (
        ["x", "y", "z", "f_dc_0", "f_dc_1", "f_dc_2"]
        + [f"f_rest_{i}" for i in range(rest.shape[1])]
        + ["opacity", "scale_0", "scale_1", "scale_2", "rot_0", "rot_1", "rot_2", "rot_3"]
    )
    header = ["ply", "format binary_little_endian 1.0", f"element vertex {len(values)}"]
    header.extend(f"property float {name}" for name in names)
    header.append("end_header")
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("wb") as handle:
        handle.write(("\n".join(header) + "\n").encode("ascii"))
        handle.write(values.tobytes())
    print(f"已写出 {len(values)} 个高斯 -> {path}")


def train(args):
    if not torch.cuda.is_available():
        raise SystemExit("torch.cuda.is_available() 是 False。先装 CUDA 12.4 的 torch 2.4.1。")
    device = torch.device("cuda")
    views, xyz, rgb = load_scene(Path(args.data_dir), args.data_factor)
    centers = np.stack([np.linalg.inv(view[2].numpy())[:3, 3] for view in views])
    extent = float(np.linalg.norm(centers - centers.mean(0), axis=1).max())
    model = Splats(xyz, rgb, max(extent, 1e-3), device)
    print(f"场景尺度 {extent:.4f}，初始高斯 {model.count}，开始 {args.max_steps} 步")
    started = time.time()
    for step in range(args.max_steps):
        image, intrinsic, viewmat = views[int(torch.randint(len(views), (1,)))]
        image = image.to(device).unsqueeze(0).float() / 255.0
        for group in model.opt.param_groups:
            if group["name"] == "means":
                group["lr"] = model.means_lr * (0.01 ** (step / args.max_steps))
        renders, _alphas, info = rasterization(
            means=model.means,
            quats=model.quats,
            scales=torch.exp(model.log_scales),
            opacities=torch.sigmoid(model.opacities),
            colors=model.sh,
            viewmats=viewmat.to(device).unsqueeze(0),
            Ks=intrinsic.to(device).unsqueeze(0),
            width=image.shape[2],
            height=image.shape[1],
            packed=False,
            sh_degree=min(step // 1000, 3),
            near_plane=0.01,
            far_plane=1e10,
            rasterize_mode="classic",
            camera_model="pinhole",
        )
        if "means2d" in info and info["means2d"] is not None:
            info["means2d"].retain_grad()
        loss = 0.8 * F.l1_loss(renders, image) + 0.2 * ssim_loss(renders, image)
        if not torch.isfinite(loss):
            raise SystemExit(f"第 {step} 步 loss 变成了 {loss.item()}，训练停住")
        model.opt.zero_grad(set_to_none=True)
        loss.backward()
        screen = info.get("means2d")
        if screen is not None and screen.grad is not None and screen.grad.shape[-2] == model.count:
            grad = screen.grad.detach()
            if grad.ndim == 3:
                grad = grad[0]
            half = grad.new_tensor([image.shape[2] / 2, image.shape[1] / 2])
            flat = (grad * half).norm(dim=-1)
            model.grad_sum += flat
            model.grad_count += (flat > 0).float()
        model.opt.step()
        with torch.no_grad():
            densify_until = args.max_steps // 2
            if 0 < step < densify_until and step % 3000 == 0:
                model.opacities.data.clamp_(max=math.log(0.01 / 0.99))
            if 500 <= step <= densify_until and step % 100 == 0:
                prune(model)
                densify(model, args.max_points)
        if step % 100 == 0 or step + 1 == args.max_steps:
            print(
                f"step {step:5d}/{args.max_steps}  loss {loss.item():.5f}  "
                f"gaussians {model.count}  {time.time() - started:.0f}s",
                flush=True,
            )
    save_ply(Path(args.result_dir) / "point_cloud.ply", model)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data_dir", default=r"D:\facefusion\museum\work\undistorted")
    parser.add_argument("--result_dir", default=r"D:\facefusion\museum\output\gsplat")
    parser.add_argument("--max_steps", type=int, default=7000)
    parser.add_argument("--data_factor", type=int, default=2)
    parser.add_argument("--max_points", type=int, default=300000)
    train(parser.parse_args())


if __name__ == "__main__":
    main()
