# 通道传感器系统

**通道传感器系统**用于创建单个父通道容器，统一管理一台辐射门式监测仪（RPM）、其占用数据处理模块以及最多四台通道摄像头。

## 核心术语说明

| 术语 | 含义 |
| --- | --- |
| **运行视图键（Operational View Key）** | 可选标签（例如 `north-gate` 或 `cargo-inbound`），用于在 OSCAR Viewer 中将该通道归类到指定的操作员工作区。 |
| **超长占用阈值（分钟）** | 活动占用被记录为 `Fault - Extended Occupancy` 故障事件前的持续分钟数（`1`–`1440`，默认 `1`）。在超长占用期间发生的仅伽马报警（无中子报警）会自动研判为 `代码 9998：超长占用伽马报警`（`Code 9998: Extended Occupancy Gamma Alarm`）。 |
| **增强机器学习（EML）** | 可选的 Rapiscan 算法，通过比较低、中、高能段伽马计数，将天然放射性货物（**NORM**，自动研判为 `代码 9999：EML 非威胁`）与浓缩威胁源区分开来。 |
| **车辆 OCR（`ocrConfig`）** | 可选的按通道后台 OCR 功能（默认 `启用车辆 OCR = false`），在 CPU 与堆内存资源允许时异步识别占用摄像头录像中的 ISO 6346 海运集装箱箱号（带校验位验证）及车牌号，发布 `vehicleOcr`（`PARQUET_PRIMARY`）识别建议、按日期分区的裁剪缩略图（`files/ocr/crops/<YYYY-MM-DD>/`，与保留的 `frame-03.jpg` 媒体及 `ocrCropRetentionDays = 365` 对齐），并在研判时自动填充 **Vehicle ID**。取消勾选**仅扫描报警事件**时，非报警片段会在 OCR 扫描完成后立即删除，同时保持 `occupancy.videoPaths` 为空（`[]`）。 |
| **RPM 声光报警控制（`webRelayConfig`）** | 可选的按通道网络继电器控制（默认关闭），适配 ControlByWeb WebRelay-Quad（`X-WR-4R3-E` / `X-410`）HTTP/XML 设备（`stateFull.xml` / `state.xml`）。支持**自动（`AUTO`）**占用/EML 门控（占用期间布防 `R1=1, R2=1`，对 `代码 9999：EML 非威胁` 及可选的 `代码 9998：超长占用伽马报警` 屏蔽物理声光报警，仅在需处置报警时脉冲触发 `R3` 伽马红灯 + 警报器及/或 `R4` 中子蓝灯）、**硬件直通（`PASS_THROUGH`）**、**静音（`MUTED`）**，以及针对主立柱设备和可选辅助干接点设备的管理员手动覆盖控制。 |
| **Modbus 地址范围** | Aspect RPM 控制器通过 TCP/IP 使用的寄存器扫描地址范围（**起始地址**与**结束地址**）。 |

## 常规配置

- **模块名称**与**通道 UID**：为通道指定唯一的显示名称和唯一 ID（作为后缀附加至 `urn:osh:system:lane:`）。
- **运行视图键**：可选的视图键，用于在 OSCAR 服务中将该通道分配至指定运行视图。
- **超长占用阈值（分钟）**：活动占用触发超长占用故障并启用仅伽马超长占用自动研判前的持续分钟数（默认 `1` 分钟）。
- **车辆 OCR**：可选的按通道 OCR 设置（**启用车辆 OCR**、**仅扫描报警事件**、**模型目录**、**识别集装箱箱号**、**识别车牌号码**、**摄像头 UID 列表**、**单片段采样帧数**、**集装箱号最低置信度**、**车牌最低置信度**、**忽略顶部区域比例**、**忽略底部区域比例**）。默认关闭，关闭时零运行时开销。
- **RPM 声光报警控制（WebRelay-Quad）**：可选的按通道 WebRelay-Quad 设置（**启用 WebRelay 声光报警控制**、**运行模式**、**代码 9998 时屏蔽声光**、**主 WebRelay 主机**、**主 WebRelay 端口**、可选的**HTTP 控制用户名** / **HTTP 控制密码**、**报警脉冲时长（秒）**、**仅中子报警时鸣响警报器**、**健康轮询间隔（秒）**及可选的**辅助 WebRelay** 设备）。在 SensorHub Admin 和 OSCAR Viewer（**健康状态**与**通道视图**）中均提供管理员实时控制按钮。
- **位置**：输入通道的固定经纬度坐标（或在 OSCAR 服务的站点平面图上标注通道位置）。
- **移除通道时删除数据**：**仅当**希望在删除该通道的同时永久清除其全部历史存储记录时才启用此项。

## 通道选项

- **初始 RPM 配置**：
  - 选择 **Rapiscan**、**Aspect** 或 **RS-350**，并输入设备 IP/主机地址与 TCP 端口（Rapiscan 通常为 `10001`，Aspect Modbus 通常为 `502`，RS-350 通常为 `1627`）。
  - 选择 **Aspect** 时，需输入 Modbus 地址范围（**起始地址**与**结束地址**）。
  - 选择 **Rapiscan** 且节点已上传 `.jar` EML 插件时，可按需配置 **EML 配置**（**启用 EML 分析**、单立柱模式、自定义参数及自动累计时间等）。
- **初始摄像头配置**：
  - 每条通道最多可添加 **4** 台 **Sony**、**Axis** 或**自定义**摄像头。
  - 对于 **Axis** 摄像头，请选择视频流编码（`H.264`）；对于**自定义**摄像头，请填写位于主机和端口之后的 RTSP/HTTP 视频流路径。
  - **低带宽子码流路径（可选）**（`lowBitrateStreamPath`）：可填写相对 RTSP 路径（如 `/cam_01_low` 或 `/Streaming/Channels/102`）、完整 `rtsp://` URL，或通过可选第 7 列 CSV（`LowBitrateStreamPath0` / `SubstreamPath0`）配置。使用摄像头原生低码率 H.264 子码流为移动/蜂窝网络启用自适应实时 HLS（Viewer 中显示**视频画质**：`自动 / 高 / 低`），零空闲套接字且零服务端软件转码。
- 点击顶部工具栏中的**应用（Apply）**和**保存（Save）**，由 SensorHub 自动创建并启动子 RPM、占用处理及摄像头模块。

<details class="oscar-video-guide">
  <summary>视频指南（#06，14.9 秒）：配置通道系统与地理配准站点平面图</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/06-admin-manual-lane-and-site-diagram.vtt" srclang="zh" label="中文" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>视频指南（#07，11.8 秒）：上传外部 EML VM-250 插件并启用按通道 EML</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/07-admin-eml-plugin-setup.vtt" srclang="zh" label="中文" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>视频指南（#17，32.4 秒）：配置车辆 OCR、比对多次通行记录并完成研判</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/17-vehicle-ocr-and-adjudication.vtt" srclang="zh" label="中文" default>
  </video>
</details>

## 车辆 OCR 旋转重试

在车辆 OCR 中，`uprightContainerConfidence`（旋转重试前的正向置信度阈值）默认值为 `0.85`，允许取值范围为 `0.0` 至 `1.0`。数值越高，越多不确定的正向集装箱识别结果会进行 180 度旋转重试。该设置独立作用于每条通道的内置 DBNet 双分辨率识别路径，不会更改候选接受阈值、快速模型阈值或多帧早停阈值。自定义引擎插件可能会忽略此项设置。已有配置中缺少该字段时将沿用默认值。请按照常规管理后台流程保存并应用通道配置。
