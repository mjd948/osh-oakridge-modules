# FFmpeg 视频驱动

**FFmpeg 视频驱动**用于连接 IP 摄像头视频流（RTSP/HTTP）或视频文件，向 OSCAR Viewer 提供低延迟实时视频，并在发生占用报警时提取保留的 JPEG 证据帧（`frame-01.jpg` 至 `frame-05.jpg`）。

## 核心术语说明

| 术语 | 含义 |
| --- | --- |
| **关键帧 / GOP 间隔（`1–2 s`）** | 完整的参考视频帧（`I-frame`）。建议将摄像头配置为每 `1–2 秒`发送一个关键帧（`30 fps` 下对应 `GOP 30–60`），以确保实时视频流立即起播且报警快照与车辆通行精准对齐。 |
| **保留的 5 帧媒体** | 针对每次报警占用事件，OSCAR 会在占用窗口内均匀提取 5 张 JPEG 帧。30 天后（`retainedSecondaryFramesDays = 30`），辅助帧（`01`、`02`、`04`、`05`）会被裁剪，而中点关键帧（`frame-03.jpg`）会在整个媒体保留期内持续保存。 |
| **本地回环 RTSP 代理（`mediamtx`）** | 当 OSCAR 服务中的**实时视频流模式**设为 `RTSP_PROXY` 或 `HYBRID` 时，OSCAR 会将 H.264 视频帧发布到本地 `mediamtx` 回环服务器（`127.0.0.1:8554`），从而允许多个操作员浏览器同时观看实时视频，而无需向物理通道摄像头建立重复连接。 |

## 连接

- **连接字符串** / **文件路径**：连接实时 RTSP/HTTP 摄像头视频流时设置**连接字符串**，播放录制视频文件时设置**文件路径**。
- **低带宽子码流 URL（可选）**（`lowBitrateConnectionString`）：可选的辅助 H.264 RTSP 子码流（通常为 `480×360` 或 `640×360`、`10–15 fps`、`300–450 kbps`、1 秒封闭 GOP），用于在移动网络或弱蜂窝链路上按需提供自适应码率（ABR）HLS（`master.m3u8` → `live.m3u8` + `low.m3u8`）。空闲时不占用任何子码流套接字，无需服务端软件转码；子码流不可达时自动回退至主码流。
- **使用 TCP**：在易丢包或受防火墙限制的网络环境中，为 RTSP 摄像头启用 TCP 传输；未启用时默认使用 UDP。
- **忽略数据时间戳**：当摄像头内部时钟未同步或不可靠时启用此项，由 OSCAR 使用服务器时钟为视频帧打时间戳。

## 输出

- **视频帧**：发布编码后的 H.264 视频帧，用于实时 MJPEG/WebRTC/HLS 观看及报警 5 帧保留提取。
- **HLS**：在需要基于文件的 HTTP Live Streaming 播放列表时发布 HLS 输出。
- 按需配置视频流 ID、连接超时和自动重连间隔。

<details class="oscar-video-guide">
  <summary>视频指南（#11，12.0 秒）：查看通道实时视频与伽马/中子波形曲线</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/11-live-lane-video-and-charts.vtt" srclang="zh" label="中文" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>视频指南（#13，19.4 秒）：审阅保留的 5 帧媒体、日文件输出并完成研判</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/13-event-details-adjudication-and-daily-file.vtt" srclang="zh" label="中文" default>
  </video>
</details>
