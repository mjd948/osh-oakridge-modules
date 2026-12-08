# TSTAR API 驱动

此驱动程序用于从 TSTAR HTTP API 获取传感器数据。

## 配置说明

- 为此驱动程序实例输入唯一的序列号。
- 在 **HTTP** 下，输入远程主机、端口、可选资源路径及 TLS 设置。
- 输入 TSTAR 用户名和密码。
- 输入驱动程序应访问的任务活动 ID（Campaign ID）。
- 当 API 需要更长响应时间时，调整连接和重连超时参数。
- 启用**自动启动（Auto Start）**，使 OpenSensorHub 节点启动时自动建立连接。
