# 持久化 OSCAR 日文件日志服务

**持久化 OSCAR 日文件日志服务**将原始辐射门式监测仪（RPM）报文记录到支持崩溃恢复的二进制日志中，并发布经过校验的每日 CSV 文件（`dailyfiles/`）及密码学完整性清单（`SHA-256`）。

## 核心术语说明

| 术语 | 含义 |
| --- | --- |
| **日文件（Daily File）** | 标准 CSV 日志文件，记录单条通道一个自然日内的原始 RPM 状态、本底（`GB`、`NB`）、占用起止（`GS`、`GX`）、伽马/中子计数（`GC`、`NC`）及报警（`GA`、`NA`、`NS`）报文行。 |
| **日志段（Journal Segment）** | 只追加的二进制文件，在发布每日 CSV 前为每条传入的 RPM 报文行附加 `CRC32C` 校验和并落盘。若日间发生断电，OSCAR 会在启动时重放日志，确保零通道报文丢失。 |
| **清单与台账（Manifest & Ledger）** | 在自然日结时写入的校验文件，记录已发布 CSV 的精确行数、字节数与 `SHA-256` 校验和，使操作员和审计员能够核实文件完整且未被篡改。 |
| **Fsync** | 将操作系统缓冲区中的写入强制刷新至物理磁盘，确保已接收的 RPM 报文在宿主机意外重启后依然完好无损。 |

## 配置参考

- **存储根目录**：同时包含私有二进制日志与公开每日 CSV 文件的根文件夹。
- **日志目录**：位于**存储根目录**下的子目录，用于保存活跃与已封存的二进制日志段及每日台账。
- **发布目录**：位于**存储根目录**下的子目录，用于发布已完成的每日 CSV 文件及其 `.manifest.json` 完整性校验文件。
- **日文件时区**：本地 IANA 时区（例如 `UTC` 或 `America/New_York`），用于确定日文件的午夜切分时间。
- **日文件观测模式**：
  - `LATEST`*（配合 `PARQUET_PRIMARY` 与 `liveOnlyOutputNames: ["dailyFile"]` 推荐使用的 OSCAR 4.0 默认模式）*：通过 ConSys MQTT 实时流式推送 `dailyFile` 报文，同时直接写入持久化 CRC32C 日志和午夜 CSV/清单，避免在 PostgreSQL、WAL 或 Parquet 中重复存储；`/buckets/dailyfiles/dailyfile-slice` 同时提供当日未封存实时日志记录与已完成历史日 CSV 的无缝读取。
  - `FULL`：面向传统部署发布兼容性 `dailyFile` 观测记录，并在当日 CSV 与清单校验通过后清理已完成的数据库记录。
  - `NONE`：仅写入持久化二进制日志与每日 CSV 文件，不发布实时 `dailyFile` ConSys 观测记录。
- **Fsync 同步间隔（毫秒）**、**未刷盘最大记录数**与**未刷盘最大字节数**：控制已接收 RPM 报文行刷新至物理磁盘的频率（默认 `1000 ms`、`256 条记录`或 `262144 字节`）。
- **日志段最大字节数**与**日志段最大存留时间（秒）**：控制活跃日志文件轮转切换至新日志段文件的条件。
- **单条记录最大字节数**：单条原始 RPM 报文允许的最大 UTF-8 字节长度。
- **已封存日志保留天数**：日结完成且已发布 CSV 通过校验后，保留已封存二进制日志段的天数（`0` 表示永久保留）。
- **删除已封存日志前要求备份确认**：启用后，在外部备份验证标记确认该日期已异机归档之前，OSCAR 不会删除已过期的封存日志日期。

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

<details class="oscar-video-guide">
  <summary>视频指南（#03，11.4 秒）：验证 Parquet 冷存储归档与单快照备份</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/zh/03-archive-and-snapshot-backup.vtt" srclang="zh" label="中文" default>
  </video>
</details>
