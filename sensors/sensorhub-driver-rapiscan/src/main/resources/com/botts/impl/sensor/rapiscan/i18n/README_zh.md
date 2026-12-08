# Rapiscan 辐射门式监测仪

Rapiscan 驱动程序通过 TCP 连接至辐射门式监测仪（RPM），并发布伽马、中子、占用及相关数据。

## 配置说明

- 输入唯一的序列号和通道 ID。
- 在**通信设置**下，添加 TCP 提供程序并填写 RPM 的主机地址和端口。
- 配置连接超时、重试策略和可达性检查。
- 若未从通道系统继承位置，则填写传感器的地理位置。
- 使用 **RPM 伽马硬件参数**与 **RPM 中子硬件参数**查看或配置伽马与中子硬件参数；当 RPM 在日文件数据流中发布每日设定报文（`SG1`–`SG3` 和 `SN1`–`SN2`）时，驱动程序会自动在内存中更新这些参数，并将变更合并为异步 `config.json` 更新，绝不阻塞实时数据流。
- 仅在 **Services > OSCAR Service Module > EML 插件路径**上传外部 EML 插件归档包后，再为 VM250 EML 通道启用 **EML 分析**，并填写其准直状态与通道宽度。非威胁 EML 报警（`RELEASE`）会从仪表盘队列隐藏，并自动研判为 **EML 非威胁**（代码 `9999`），同时保留可检索的 EML 元数据。
- 启用**自动启动（Auto Start）**，使驱动程序随节点一并启动。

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
