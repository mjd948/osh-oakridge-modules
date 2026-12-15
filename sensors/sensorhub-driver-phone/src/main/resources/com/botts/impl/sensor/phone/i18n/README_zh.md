# OSCAR-MIKE 手机探测器

此驱动程序接收 OSCAR-MIKE 手机推送到本节点的数据：手机所读取探测器（D3S、STE 或 Polimaster 寻呼机式探测器、RS-350）的实时读数、GPS 位置，以及每次报警及其能谱。手机通过 HTTPS 主动连接，因此无需设置主机或端口。

请勿单独添加此驱动程序。请添加**移动探测器系统**，并选择 **OSCAR-MIKE 手机**作为探测器类型；通道会自动创建并配置此驱动程序。

## 配置

- **通道密钥**：由移动探测器系统设置为该通道的唯一 ID。手机向 `/sensorhub/buckets/mobile/<通道密钥>` 推送数据。
- **允许的用户**：可以向此通道推送数据的用户 ID。留空则允许任何可以在 `mobile` 存储桶中创建对象的用户。
- **静默超时**：在多少秒内没有实时上传时将手机显示为离线（30）。
- **自动 Web-ID** 和 **Web-ID DRF**：将每个报警能谱发送到 Web-ID。默认关闭。

## 输出

`gammaCounts`、`neutronCounts`、`location`、`connectionStatus`、`status`、`dailyFile` 和 `occupancy`，命名方式与门式及 RS-350 驱动程序一致。
