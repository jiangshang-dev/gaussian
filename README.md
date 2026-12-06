<p align="center">
  <a href="https://github.com/jiangshang-dev/gaussian">
    <img alt="馆内眼镜" src="https://img.shields.io/badge/馆内眼镜-Gaussian%20Museum-1f1a14?style=for-the-badge">
  </a>
</p>

<p align="center">
  博物馆视觉定位与讲解。<br>
  只靠相机判断展厅和朝向，位置确定之后再说话。
</p>

<p align="center">
  <a href="https://github.com/jiangshang-dev/gaussian/stargazers">
    <img alt="Star" src="https://img.shields.io/github/stars/jiangshang-dev/gaussian?style=social">
  </a>
  <a href="https://github.com/jiangshang-dev/gaussian/fork">
    <img alt="Fork" src="https://img.shields.io/github/forks/jiangshang-dev/gaussian?style=social">
  </a>
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-b07219?logo=openjdk&logoColor=white">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-4-6db33f?logo=springboot&logoColor=white">
  <img alt="Vue 3" src="https://img.shields.io/badge/Vue-3-42b883?logo=vuedotjs&logoColor=white">
</p>

<p align="center">
  <a href="https://github.com/jiangshang-dev/gaussian">
    <img alt="Star this repository" src="https://img.shields.io/badge/先%20Star-再%20Clone-black?style=for-the-badge&logo=github">
  </a>
</p>

博物馆里的 AI 眼镜只靠相机，判断自己在哪个展厅、朝向哪一件文物，再说一句能直接播放的讲解。不部署蓝牙信标。定位是几何问题，语言模型不参与算位置。

当前仓库是这条链路的可运行演示：展厅平面、位姿打分、光照和人流降权、失定位，以及一份已经训出来的高斯地图文件。摄像头画面会做光照和人流估计，但不会据此输出坐标。

## 先 Star，再克隆

使用本仓库前，请先在 GitHub 上点 Star，再克隆到本地。Star 会把后续提交和发行说明送到你的动态里，也让我们能按真实关注度安排问题的优先级。

1. 打开 [jiangshang-dev/gaussian](https://github.com/jiangshang-dev/gaussian)，点击页面右上角的 **Star**。
2. 再执行：

```bash
git clone https://github.com/jiangshang-dev/gaussian.git
cd gaussian
```

克隆完成后，按下一节启动。问题用 [Issue](https://github.com/jiangshang-dev/gaussian/issues) 提交，改动用 Pull Request 送回。

## 当前状态

| 能力 | 状态 |
| --- | --- |
| 28 m × 21 m 演示馆平面，三厅两廊、九件文物 | 已实现，数据在 `MuseumMap` |
| 按位姿回放定位，含光照、人流、遮挡和失定位 | 已实现，`POST /api/localize/simulate` |
| 摄像头画面的光照与人流估计 | 已实现 |
| 摄像头画面输出 x、y、朝向 | 未实现。真实照片一律返回失定位 |
| 读取训练得到的 `hall.ply`、`features.bin`、`map.json` | 已实现，只校验并返回摘要 |
| 用高斯地图做 2D-3D 匹配和 PnP | 未实现 |
| 位置确定后的口语讲解 | 已实现，走 AgentScope |

正式在线链路计划是：YOLO 去掉人，SuperPoint 与 LightGlue 对上该厅特征，PnP / RANSAC 求位姿，再用高斯渲染收紧。这些模型不放进本仓库，也不写进 `pom.xml`。

## 架构

```text
眼镜相机
  → 人员与光照估计
  → 展厅粗检索
  → 2D-3D 匹配，PnP / RANSAC
  → 高斯渲染收紧位姿
  → 前方视锥查找文物
  → AgentScope 按馆方词条讲解
```

演示把中间三步换成了采样位姿上的特征打分。模拟器知道真实位姿，定位器只收到特征和掩码。

三条数据分开：

| 数据 | 作用 | 观众能否改写 |
| --- | --- | --- |
| 几何高斯地图 `hall.ply` | 新视角渲染、位姿对齐 | 否 |
| 特征文件 `features.bin` | 每个点一条描述子，供画面匹配 | 否 |
| 静态区域 | 地面、墙、展柜、文物的权重 | 否。人、海报标成动态 |

融合分低于 0.46，或最高展厅与次高展厅的分差小于 0.035，本帧丢弃，不编造位置。人流、偏色、反光或模糊超过阈值时，结果标为降级。

## 仓库结构

```text
gaussian/
├── src/main/java/com/heima/          Spring Boot 服务，端口 8090
│   ├── museum/catalog/               展厅、文物、高斯地图读取
│   ├── museum/localize/              观测、融合、定位、文物视锥
│   ├── museum/service/               定位与讲解
│   └── museum/web/                   /api 接口
├── gaussian-views/                   Vue 3 + Ant Design Vue，端口 5173
├── maps/result/                      服务读取的地图目录
├── docs/                             方案、安装步骤、排错记录
└── pom.xml
```

演示馆是一座虚构联展：青铜厅、书画厅、陶瓷厅，以及东、南两条连廊。文物词条使用公开常识，正式部署时换成馆方审定文本。平面单位是米，朝向 0 面向 +x，逆时针为正。

## 本地运行

需要 JDK 21、Maven、Node.js 18 或更高版本。数据源自动配置已关闭，启动演示不需要 MySQL。

启动后端：

```bash
mvn spring-boot:run
```

启动前端：

```bash
cd gaussian-views
npm install
npm run dev
```

浏览器打开 http://localhost:5173 。Vite 把 `/api` 代理到 `127.0.0.1:8090`。

页面上的正常用法是打开摄像头，再点「看一眼」。办公室或未建图的画面会得到「失定位」，坐标为空。这是拒识，不是服务故障。

没有摄像头时，展开「算法演练」。那里用演示馆的采样位姿回放策略，可以前进、转向、切换灯光和人流。自检接口：

```bash
curl -s http://127.0.0.1:8090/api/health
curl -s http://127.0.0.1:8090/api/localize/self-check
curl -s http://127.0.0.1:8090/api/museum/gaussian-map
```

讲解使用 `src/main/resources/application-ai.yml` 里的模型配置。未配置可用的对话模型时，定位接口仍然可用，讲解接口会失败。不要把密钥写进仓库。

## HTTP 接口

基址 `http://127.0.0.1:8090/api`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/health` | 存活检查 |
| `GET` | `/museum/map` | 演示馆平面、展厅和文物 |
| `GET` | `/museum/gaussian-map` | 已加载高斯地图的摘要 |
| `GET` | `/localize/self-check` | 定位策略自检 |
| `POST` | `/localize/simulate` | 按给定位姿、光照和人流做一次定位 |
| `POST` | `/localize/frame` | 上传一帧画面。当前返回失定位 |
| `POST` | `/glasses/look` | 上传画面和可选问题，返回坐标、定位和讲解 |
| `POST` | `/guide/speak` | 在已有位姿上生成讲解 |

`/localize/simulate` 的请求体示例：

```json
{
  "x": 6.2,
  "y": 4.5,
  "yaw": 0,
  "brightness": 0.55,
  "colorCast": 0,
  "glare": 0,
  "blur": 0,
  "personRatio": 0
}
```

坐标在 `coordinates` 里。`known` 为 `false` 时，`x`、`y`、`yaw` 均为 `null`。`status` 取 `OK`、`DEGRADED`、`LOST` 之一。

## 地图文件

`application.yml` 中 `museum.gaussian-map-dir` 指向地图目录，默认是 `maps/result`。目录内有三份文件：

| 文件 | 内容 |
| --- | --- |
| `hall.ply` | 二进制小端高斯地图 |
| `features.bin` | 魔数 `GFEAT1`，随后是点数、维度和每点 16 维浮点特征 |
| `map.json` | 厅名、点数、坐标系，以及上面两个文件的文件名 |

服务启动时核对 ply 顶点数、特征条数和 `map.json` 里的 `gaussians`。三者不一致则摘要里 `present` 为 `false`。

现在的 `features.bin` 由点的坐标生成，还不是 SuperPoint 描述子。`map.json` 中的坐标是 COLMAP / 3DGS 重建坐标，不会自动对齐演示馆的东-上-北米制平面。

查看 ply 可以打开 [SuperSplat](https://superspl.at/editor)，把 `hall.ply` 拖进去。右下角点数应与 `map.json` 的 `gaussians` 相同。

## 训练

高斯地图在带 NVIDIA GPU 的 Windows 机器上训练，不在本服务的进程里训练。Mac 无法编译官方 3D Gaussian Splatting 的 CUDA 扩展。

本仓库采用的可用路径是 COLMAP 4.2 做稀疏重建，再用 gsplat 1.5.3 的预编译 Windows 包训练，最后导出上述三个文件。安装、环境版本和命令见 [docs/安装步骤.md](docs/安装步骤.md)。排错记录见 [docs/解决方案.md](docs/解决方案.md)。技术路线见 [docs/高斯泼溅视觉定位技术实现方案.md](docs/高斯泼溅视觉定位技术实现方案.md)。

照片必须是同一间厅、连续走动、画面有重叠的序列。不同厅的宣传图放在一起，COLMAP 建不出模型。

## 参与

欢迎把复现结果、采集方式和定位误差记成 Issue。合入代码前请先在本地跑通 `GET /api/health` 和 `GET /api/localize/self-check`。

如果这份实现帮你省过时间，回到 [仓库主页](https://github.com/jiangshang-dev/gaussian) 点一次 Star。

## 许可

本仓库尚未附带 `LICENSE`。使用或再分发前请与作者确认。文物词条仅作演示，不构成馆方说明。
