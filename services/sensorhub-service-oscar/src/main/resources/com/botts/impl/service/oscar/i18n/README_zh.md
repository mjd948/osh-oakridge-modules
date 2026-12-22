# OSCAR 4.5.24 (Gelato) 管理员与操作员手册

本手册涵盖完整的首次使用与日常运维工作流程，包括证书信任、登录、站点平面图地理配准、通道导入与手动创建、报警研判与证据管理、事件审查、国家级统计、报告生成以及节点联邦。

本文件为 OSCAR 应用内界面与操作手册中文译本。手册中的截图展示的为英文界面。OSCAR 管理界面会根据所选语言自动加载对应译本，其他语言版本请参见：

- [English](README.md)
- [Español](README_es.md)
- [Français](README_fr.md)
- [Ελληνικά](README_el.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Português](README_pt.md)
- [Русский](README_ru.md)
- [اردو](README_ur.md)

> **适用范围与安全提示。** 截图中显示的数值均为示例。请务必使用实际站点所选用的主机名、坐标、设备地址、端口、用户名、密码、数据保留策略和数据库。修改配置需要 OSCAR 管理员权限。信任证书之前，请先向部署管理员核实证书指纹。切勿导入未经验证的证书或直接沿用示例凭据。

## 目录

1. [开始之前](#1-开始之前)
2. [信任 OSCAR 证书](#2-信任-oscar-证书)
3. [登录并理解保存机制](#3-登录并理解保存机制)
4. [配置 OSCAR 服务模块](#4-配置-oscar-服务模块)
5. [创建并上传地理配准的站点平面图](#5-创建并上传地理配准的站点平面图)
6. [使用 `config.csv` 导入或导出通道](#6-使用-configcsv-导入或导出通道)
7. [手动创建通道系统](#7-手动创建通道系统)
8. [操作 OSCAR Viewer](#8-操作-oscar-viewer)
9. [国家级统计](#9-国家级统计)
10. [报告生成](#10-报告生成)
11. [节点联邦](#11-节点联邦)
12. [数据保留与存储行为](#12-数据保留与存储行为)
13. [验证清单](#13-验证清单)
14. [故障排查](#14-故障排查)
15. [相关文档](#15-相关文档)

## 1. 开始之前

开始操作前，您需要准备：

- 一套已安装并处于运行状态的 OSCAR 4.5.24 部署环境；
- OSCAR 访问地址，除非部署时指定了其他主机名，否则通常为 `https://oscar.local/`；
- 用于访问 `/admin/` 的管理员账号；
- 经批准的站点平面图图像，以及其左下角和右上角的经纬度坐标；
- 每台辐射门式监测仪（RPM）的 IP 地址或 DNS 名称及端口号；
- 每台摄像头的 IP 地址或 DNS 名称、访问凭据、厂商类型及视频流详情；以及
- 一台能够解析并访问 OSCAR 主机名的工作站及其受支持的浏览器。

安装步骤请参阅发布版[快速入门（Quick Start）](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)。初始化、DNS、证书、生命周期命令、安全检查和升级流程请参阅[部署指南（Deployment Guide）](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)。OSCAR 不附带默认管理员密码；密码是在执行 `oscar init` 时设置的。

对于新建生产站点，**Ubuntu Server 裸机自动安装 USB（Bare-Metal Autoinstall USB）**（Ubuntu Server 24.04 或 26.04 LTS）是**首选且推荐的部署方式**。手动 Ubuntu Server Docker 安装（`oscar.sh`）以及 Windows 11 + WSL 2（`oscar.bat`）仍作为受支持的备选方案提供。

### 坐标与网络约定

- 经纬度采用 WGS 84 坐标系下的十进制度数表示。北纬为正、南纬为负；东经为正、西经为负。
- 有效的站点矩形范围必须满足 `左下角纬度 < 右上角纬度` 且 `左下角经度 < 右上角经度`。纬度必须在 -90 至 90 之间，经度必须在 -180 至 180 之间。
- 请按字段要求的格式输入主机地址。RPM 配置包含独立的主机与端口字段。摄像头配置没有独立的端口字段，因此在需要使用非默认端口时，请将其直接附加在摄像头主机之后，例如 `192.0.2.25:8554`。
- 请勿在通道摄像头主机前添加 `rtsp://`。通道系统（Lane System）会自动生成 RTSP URL。

### 核心术语说明

| 术语 | 通俗含义 |
| --- | --- |
| **占用 / 通行（Occupancy）** | 车辆、集装箱或行人自触发进入信号（`GS`）至触发离开信号（`GX`）之间，完整通过辐射门式通道的一次过程。 |
| **每秒计数率（CPS，Counts Per Second）** | 辐射探测器在背景监测或占用期间每个采样间隔内测得的原始计数率。 |
| **NSIGMA（`N-Sigma`）** | 当前伽马计数率高于近期背景平均值的标准差（`σ`）倍数；用于在背景自然波动时保持一致的伽马报警触发灵敏度。 |
| **天然放射性物质（NORM）** | 含有天然放射性同位素的无害货物（例如化肥、猫砂、陶瓷或香蕉中的钾-40，或花岗岩与瓷砖中的钍/铀衰变系核素）。 |
| **增强机器学习（EML）与代码 `9999`** | 面向 Rapiscan 门式监测仪的算法，通过比较低、中、高能段伽马能窗，将无害的 **NORM** 货物与浓缩威胁源区分开来。当 EML 将某次报警判定为非威胁时，OSCAR 会记录一条自动研判结果（`代码 9999：EML 非威胁 / Code 9999: EML Non-Threat`）。 |
| **超长占用（`Fault - Extended Occupancy`）与代码 `9998`** | 当车辆在通道内停留时间达到或超过配置的**超长占用阈值（分钟）（Extended Occupancy Threshold (min)）**（`extendedOccupancyThresholdMinutes`，范围 `1`–`1440` 分钟，默认 `1` 分钟）时，OSCAR 会发布一条 `Fault - Extended Occupancy` 状态观测记录，并在通道清空前将该故障计入报告与统计。如果该次超长占用以**仅伽马报警**结束（`gammaAlarm = true`、`neutronAlarm = false`），OSCAR 会将其从实时仪表盘队列中静默隐藏，并记录一条自动研判（`代码 9998：超长占用伽马报警 / Code 9998: Extended Occupancy Gamma Alarm`）。任何包含中子报警的超长占用绝不会被自动研判。 |
| **WebID 与探测器响应函数（DRF）** | **WebID** 是 Sandia Full Spectrum 核素识别服务，用于分析上传的手持式核素识别仪（RIID）及门式监测仪能谱文件（`.n42`、Ortec ASCII `.spe`、Ortec/Canberra 二进制 `.spc` 及 `.xml`），并在 Full Spectrum 离线或处于物理隔离环境时自动回退到本地光电峰核素识别；伽马能谱图默认采用对数 `Counts (Log)` 刻度，并支持一键切换为线性 `Linear` 刻度。**DRF**（Detector Response Function）用于告知 WebID 采集能谱时所用的物理探测器型号与几何结构。 |
| **日日志文件与记录代码（`GB`、`GS`、`GA`、`NS`、`GX`、`SG1`–`SG3`、`SN1`–`SN2`）** | 按通道按日记录的原始 RPM 报文 CSV 日志，同步写入 OSCAR 的崩溃可恢复日日志（Daily Journal），实现实时流式写入且不在 PostgreSQL 或 Parquet 中重复存储，并在当日活跃日志与已归档历史日 CSV 之间无缝提供访问。关键代码：`GB`/`NB` = 伽马/中子本底，`GS` = 占用开始，`GC`/`NC` = 伽马/中子计数曲线，`GA`/`NA`/`NS` = 伽马/中子报警，`GX` = 占用结束，`TT`/`TC` = 防拆故障/恢复，`SG1`–`SG3`/`SN1`–`SN2` = 每日伽马/中子硬件设定参数（自动应用至 Rapiscan 驱动）。 |
| **事件 UUID（Event UUID）** | 分配给每次占用事件的全局唯一标识符（`UUID`），便于操作员检索、导出二维码摘要，并在各类报告及联邦节点之间精确追溯同一事件。 |
| **运行视图（Operational View）** | 可从顶部栏**限定视图（Scoped View）**下拉菜单（或通过 `?view=<key>` / `/view/<key>` URL）选择的命名过滤器，用于将工作站的仪表盘、事件、健康状态、地图与报告生成器限定在特定通道组内，同时严格遵守每位用户获授的视图权限。 |
| **Parquet 冷存储层（`PARQUET_PRIMARY`）** | OSCAR 4.5.24 基于 PostgreSQL 与 PostGIS 的唯一存储模式。PostgreSQL 维护 30 分钟活跃暂存窗口，随后后台归档进程自动将已完成分区导出为压缩的 Apache Parquet 归档文件——将一次写入的高频遥测数据与压缩可检索的事件归档清晰分离，同时日日志文件直接流式写入日志，避免三重存储。 |
| **保留的 5 帧媒体（Retained 5-Frame Media）** | 针对每次报警占用事件，OSCAR 会均匀提取 5 张 JPEG 快照（`frame-01.jpg` 至 `frame-05.jpg`）。30 天后，辅助帧（`01`、`02`、`04`、`05`）会被清理，同时永久保留中点关键帧（`frame-03.jpg`）。 |
| **集装箱与车牌光学字符识别（`Vehicle OCR`）** | 可选的按通道后台 OCR 功能（默认关闭），在服务器 CPU 与内存余量允许时异步识别 ISO 6346 海运集装箱箱号（带校验位验证）及车辆牌照。它会将按日期整理的 JPEG 证据裁剪图与 `frame-03.jpg` 一并保存（默认保留 365 天），并为通过校验的集装箱号或高置信度（`>= 85%`）车牌自动填入 **Vehicle ID**；若取消勾选**仅报警事件（Alarms Only）**，非报警视频片段将在扫描完成后立即丢弃。 |
| **货物非侵入式检查（`WCO UFF 2.0` 与 `3.0.0`）** | 可选集成功能（默认关闭），面向商用货物 X 光检查归档（`.uff`）。操作员可随时在**二次查验（Secondary Inspection）**中上传本地 `.uff` 文件，管理员也可连接只读网络共享以实现异步最新优先分片索引、16 位 X 光射线图像查看以及精确或 1 字符模糊集装箱号/车牌关联。 |
| **主题备用名称（SAN，Subject Alternative Name）** | 嵌入在 HTTPS 证书中的主机名与 IP 地址列表（如 `oscar.local` 和 `192.0.2.10`），浏览器在信任连接前会对其进行校验。 |
| **通行密钥（Passkey，WebAuthn / FIDO2）与持久会话** | 基于 Windows Hello、Touch ID、Face ID 或 USB/NFC 硬件安全密钥（如 YubiKey）的抗钓鱼登录方式，在 OSCAR 服务器本地完成校验，无需互联网连接。专用工作站在浏览器重启、主机重启和系统升级后仍保持登录状态，直至主动点击**退出登录（Log Out）**或被管理员撤销；无手机设施则可使用强独立本地密码（独立于任何远程零信任中心或企业 SSO 凭据）。 |
| **联邦服务令牌（`oscar_fed_...`）** | 在被监控节点的**用户与访问（`/users`）-> 联邦令牌（Federation Tokens）**中创建的限定权限、可撤销凭据（只读 `Viewer` 或 `Operator`），粘贴到监控端/总部节点的**服务器（`/servers?auth=bearer`）**页面，使远程站点无需共享人工账号密码即可联邦数据与报警。 |
| **USB 备份（`/usb-backups`）** | 可选的零停机增量备份方案，备份至外接 USB 3.x NVMe SSD（默认 `NTFS`），可通过 **OSCAR Viewer -> USB 备份（USB Backups）** 或 `oscar usb-backup` 进行管理，支持持续（`continual`）后台同步、按需巡检（`occasional`）同步、安全弹出（`eject`，显示 `SAFE_TO_UNPLUG`）、笔记本增量复制及 `usb-backup restore` 恢复。 |
| **可插拔扩展（`/extensions`）** | 管理员工作区（**OSCAR Viewer -> 运行时扩展 / Runtime Extensions**），用于上传升级安全的区域 OCR 识别包、离线 Leaflet `.pmtiles` 底图、自定义能谱库、企业 CA 证书（`.pem`/`.crt`）、研判策略包、增强机器学习（EML）插件、货物 NII SMB 共享以及**预测性维护（Predictive Maintenance）**规则包/SPI 插件——并内置浏览器端**可视化 20 项规则阈值编辑器**（`/extensions?tab=diagnostics`，存储于 `/var/lib/oscar/extensions/diagnostics/`），支持一键恢复出厂默认值。 |
| **实操培训沙盒（`oscar-sandbox`，`:8444`）** | 隔离的临时演练环境（`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`），运行在 HTTPS `:8444` 端口（`PARQUET_PRIMARY` 模式且关闭冷归档），内置模拟 Rapiscan RPM、RS-350 背包探测器、RTSP 摄像头与 `WebRelay-Quad` 设备。包含面向操作员、主管与管理员三条路线的 23 个四语言引导实验（含预测性子系统健康与批量维护分诊），为每份导出文件加盖 `TRAINING SANDBOX — NON-OPERATIONAL` 水印，并在停止时彻底清除所有演练数据，丝毫不影响真实生产记录。 |
| **RPM 声光报警控制（`WebRelay-Quad`）** | 可选的按通道网络继电器集成（默认关闭），适配 ControlByWeb WebRelay-Quad（`X-WR-4R3-E` / `X-410`）立柱及辅助干接点设备。支持**自动（`AUTO`）**报警门控（对 `代码 9999：EML 非威胁` 及可选的 `代码 9998` 屏蔽物理声光报警，在需要处置的报警时脉冲触发伽马/中子指示灯，停机时进入故障安全状态）、**直通（`PASS_THROUGH`）**、**静音（`MUTED`）**以及管理员实时手动控制。 |
| **并行 CAS RPM 边缘代理（`oscar-rpm-proxy`）** | 可选的独立容器服务（`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`），面向将 OSCAR 与现有中央报警站（CAS）并行运行的门式监测站。通过端口映射模式（`11601..11650`）或透明虚拟 IP `:1600` 模式以 `< 1 ms` 延迟扇出 `1–50` 路 Rapiscan RPM TCP 数据流，自动重放缓存的设定帧，确保 OSCAR 重启或升级期间 CAS 永不断线，并在 `<= 4.0 s` 内传递物理 RPM 断连状态。 |
| **自定义仪表盘（`/dashboards`）** | 左侧导航抽屉中可选的多组件工作区，完全不改变所有标准 OSCAR 页面。提供起始模板（**多通道监控墙 / Multi-Lane Wallboard**、**报警与地图总览 / Alarm & Map Overview**、**统计总览 / Statistics Overview**、**仪表盘 / Dashboard** 以及**空白仪表盘 / Blank dashboard**）、按操作员与视图隔离的布局保存、经校验的 JSON 导入/导出（`<= 512 KiB`）、全局声音报警监听，以及 50 通道性能护栏（最多 `<= 4` 个实时视频组件、`<= 6` 个实时图表组件，统计自动刷新间隔 `>= 60 s`）。 |
| **移动探测器系统（Mobile Detector System）** | 专用的管理控制台（`/admin/`）模块，面向穿戴式 **RS-350** 背包（1,024 道能谱 + `WebID`）和手持式 **Kromek D5** 巡检仪（4,096 道能谱），使移动设备与固定车辆通道保持清晰隔离。可在**地图（`/map`）**记录 GPS 巡检轨迹与报警热点，在**健康状态（`/health`）**维持室内无 GPS 在线心跳，并在**通道视图（`/lane-view`）**实时渲染能谱图。 |
| **UPS 与受控优雅关机** | 可选的宿主机原生不间断电源保护监控（Linux 上执行 `oscar.sh ups`；Windows 11 上执行 `oscar.bat ups`），未配置时自动隐藏。启用后，**健康状态（`/health`）**会展示实时电池电量、预计续航和负载，每个 OSCAR Viewer 页面在市电中断或故障时顶部均显示 **UPS 电源告警（UPS Power Alert）**横幅；当电量降至低阈值时，触发有序且保障数据库安全的优雅关机（先排空 OSCAR 并刷写 PostgreSQL 检查点后再关闭主机）。 |
| **长期健康状态（预测性子系统健康）** | 有界 `O(1)` 逐小时健康汇总与多月趋势引擎，以压缩按月分片（`<stateDir>/subsystem-health/`）追踪门式探测器、摄像头、OCR、移动单元、站点网络、宿主机存储/散热、UPS 电源与控制器，UI 请求零 SQL 索引增长、零 DuckDB 查询。 |
| **维护指标（`DTC`）** | 当持续遥测数据超出校准规则阈值时，以 `ADVISORY`（提示）、`MAINTENANCE`（维护）或 `CRITICAL`（严重）级别触发的诊断故障代码（`DIAG-...`）。每张卡片列出观测证据、操作影响、可能原因、现场排查项及规则溯源（`Diagnosed by:` / `ruleId@version`），并支持智能重触发（**延后提醒 / Snooze**、**按基线忽略 / Dismiss at Baseline**、**已解决 / Resolve**）。 |
| **历史汇总回填（Historical Rollup Backfill）** | 自动、可断点续传、最新优先的后台索引机制，通过单个受内存上限约束（`256 MB`）的线程从已封存的 Parquet 归档中填充长达 `120` 个月（`10` 年）的历史逐小时健康汇总，并始终主动让位于实时监控与交互查询。 |
| **评估规则与诊断顾问（Assessment Rules & Advisors）** | 可在 `/health` 中查看的双层可插拔诊断架构。第 1 层**评估规则**（`SubsystemAssessmentRule`：20 条内置校准规则及可选插件）采用限幅阈值检测异常；第 2 层**诊断顾问**（`EquipmentDiagnosticAdvisor`）附加特定硬件的现场排查步骤与专家支援备注。 |
| **全队可靠性导出（Fleet Reliability Export）** | 自愿、支持物理隔离环境的去标识化设备可靠性指标 JSON 导出（`30`、`90` 或 `365` 天），附带临时或稳定的站点化名、粗粒度气候/吞吐量标签以及匿名规则溯源。内置隐私验证门禁会在下载前校验并预览确切的只读 JSON 内容，确保零 IP、主机名、坐标或业务记录流出站点。 |
| **宿主机健康代理（`oscar host-health`）** | 只读宿主机遥测采集器（Linux 上执行 `sudo bash oscar.sh host-health`；Windows 11 上执行 `.\oscar.bat host-health`），无需赋予容器特权即可原子发布 JSON 快照（`/run/oscar-host-health/status.json`），包含 NVMe/USB SSD SMART 磨损度、磁盘占用、CPU 散热、网卡链路/错误及 NTP 时钟偏差。 |
| **操作员评估与监督（`OPERATOR_ASSESSMENT`）** | 紧凑的按月操作员汇总数据，追踪首次分诊延迟、处置分布、批量研判护栏以及多人复研/主管复核情况（`0` 次 DuckDB 打开）。为本地及国家级视图监督面板和流式 4 格式 `OPERATOR_ASSESSMENT` 报告提供数据支撑。 |
| **多年运行分析（`OPERATIONAL_ANALYTICS`）** | 由缓存的已结月运行摘要驱动的即时多年站点分析（`GET /sensorhub/oscar/diagnostics/operational-analytics`，`0` SQL 索引增长、`0` 次 DuckDB 打开）。输出 `24×7` 班次排班热力图、精确至 3 位小数的 `99.x%` RPM/摄像头在线率 SLA、`> 8 kph` 车速合规率（排除 `> 100 kph` 伪影）以及流式 `OPERATIONAL_ANALYTICS` 报告。 |
| **维护后前后对比验证（Post-Maintenance Before/After Verification）** | 自动为每条记录的服务标注（覆盖通道、移动设备、宿主机与网络范围）附加维护前 7 天与维护后 7 天的汇总对比。在 `/health` 和 `SUBSYSTEM_HEALTH` 报告中展示经验证的结果徽章（`VERIFIED_IMPROVED`、`UNCHANGED_ESCALATE`、`WORSENED_ESCALATE`、`PENDING_POST_WINDOW`、`INSUFFICIENT_DATA`）及升级处理建议。 |
| **跨站点设备与固件基准对比** | 离线、经隐私门禁保护的多站点可靠性聚合接口（`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`，零个人身份信息、IP、GPS 坐标、媒体或自由文本），配合 `/national-summary` 中的归一化全队可靠性趋势使用。 |
| **零 SSH 主机管理（`/sensorhub/oscar/host-admin/*`）** | 独立且零 `docker.sock` 的管理员桥接服务（`HostAdminServlet`），允许通过浏览器执行 19 项白名单日常宿主机操作（UPS 策略与预演、TLS 根 CA 下载与 SAN 刷新、归档校验与法律保留、宿主机就绪检查、宿主机健康采集、脱敏容器日志、只读传感器局域网设备发现、零信任中心注册以及 CAS RPM 代理控制）。 |

## 2. 信任 OSCAR 证书

OSCAR 使用 HTTPS 通信。采用系统自动生成的自签名证书部署时，在工作站信任该证书之前，浏览器会显示隐私安全警告。如果部署使用的是已受组织或公共证书颁发机构（CA）信任的证书，则无需执行本节流程。

![Chrome 浏览器证书隐私警告](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 信任前的核实步骤

1. 确认地址栏中显示的是管理员提供的确切 OSCAR 主机名。
2. 向部署管理员索取 OSCAR 证书或签发根 CA 的 SHA-256 指纹。
3. 打开浏览器的证书详情界面并逐字比对指纹。如不匹配，请立即停止操作。

以下截图基于 Windows 上的 Chrome 浏览器。不同浏览器版本的界面措辞可能略有差异。

### 2.2 在 Windows Chrome 中导出证书

1. 访问 `https://<oscar-host>/admin/`。
2. 出现隐私警告时，仅在确认该地址为预期 OSCAR 服务器后，点击**高级（Advanced）**。
3. 点击地址栏旁的站点信息图标，然后选择**证书详情（Certificate details）**。

![打开证书详情](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. 在证书查看器中选中要信任的证书，切换到**详细信息（Details）**选项卡并点击**导出（Export）**。

![导出证书](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. 将其保存为 Base-64 编码的 X.509 证书，建议采用 `.cer` 或 `.crt` 扩展名。示例中可见的 `.download` 扩展名若能被 Windows 识别为证书同样可以导入，但 `.cer` 更为直观清晰。

![保存导出的证书文件](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

如果部署采用私有证书颁发机构，请导入管理员提供的 **CA 证书**，而不要随意从未经核实的网页下载服务器证书。

### 2.3 导入至 Windows 信任存储区

1. 打开导出的证书文件并点击**安装证书（Install Certificate）**，或运行 `certmgr.msc`，展开**受信任的根证书颁发机构 > 证书（Trusted Root Certification Authorities > Certificates）**，然后选择**导入（Import）**。
2. 仅需为当前登录用户建立信任时，选择**当前用户（Current User）**。仅当组织安全策略要求整机信任且您具备管理员授权时，才选择**本地计算机（Local Machine）**。
3. 选择**将所有的证书都放入下列存储（Place all certificates in the following store）**，并指定为**受信任的根证书颁发机构（Trusted Root Certification Authorities）**。
4. 选择导出的证书文件并完成导入向导。

![选择要导入的证书文件](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. 关闭所有浏览器窗口，重新启动浏览器并再次加载 OSCAR。此时安全警告应当消失，且证书状态应显示为对所选主机名有效。

对于受统一管理的工作站，请通过组织常规的证书管理流程分发信任配置。在 macOS 上，请将核实后的证书或 CA 导入“钥匙串访问（Keychain Access）”并设定经批准的信任策略。在 Linux 上，请遵循发行版规定的浏览器或操作系统证书存储导入流程。服务器证书本身的生成或替换以部署指南为准。

### 2.4 在 Android（11–17 / Pixel 与 Samsung）及移动设备上信任证书

Android 和 iOS 上的浏览器要求具备受信任的根 CA（`CA:TRUE`）证书链（或使用带有 Let's Encrypt HTTPS 的公共可信零信任远程隧道）后方可使用 Passkey。在私有局域网中，先使用密码登录一次 OSCAR，打开**用户与访问（Users & Access）**（`/users`）或**帮助（`?`）→ 手册与视频指南（Manual & Video Guides）**，点击**下载 HTTPS 根 CA 证书（`.crt`）（Download HTTPS Root CA Certificate）**：

1. 打开**设置 → 安全与隐私 → 其他设置**（Android 17 / Pixel）**→ 更多安全与隐私 → 安全 → 加密和凭据（Settings → Security & privacy → Other settings → More security & privacy → Security → Encryption & credentials）**。
2. 点击**安装证书 → CA 证书 → 仍然安装（Install a certificate → CA certificate → Install anyway）**，解锁设备后从**下载（Downloads）**目录选择 `oscar-ca-certificate.crt`（三星设备路径为：**设置 → 安全和隐私 → 更多安全设置 → 从设备存储安装 → CA 证书**）。
3. **必须强制刷新 Chrome 缓存：**打开**设置 → 应用 → Chrome → 强行停止（Settings → Apps → Chrome → Force stop）**，随后在新标签页重新打开 OSCAR，确认地址栏中的警告图标（`⚠️`）已经消失，再点击**添加通行密钥或安全密钥（Add a Passkey or Security Key）**。（如果 Chrome 仍缓存着此前绕过的警告状态，Passkey 创建请求会被立即拒绝。）

![Android 11–17（Pixel）根 CA 证书安装与 Chrome 强行停止步骤](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. 登录并理解保存机制

访问 `https://<oscar-host>/admin/` 并输入部署期间创建的管理员凭据。

![OSCAR 管理员登录界面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 界面语言

在管理界面或 OSCAR Viewer 顶部使用语言选择器（或点击标有**齿轮图标**的**设置 / Settings**）。在窄屏手机（`< 900 px`）上，OSCAR Viewer 顶部栏会显示紧凑的地球图标与语言代码按钮（例如 `ZH`），轻触即可展开完整语言菜单；导航抽屉与**设置**中也保留该选择器。系统支持英语、西班牙语、法语和希腊语（同时提供多语言内置手册译本）。语言选择在两个界面之间共享，并在目标界面加载或重新加载时生效。本 README 选项卡会自动打开对应语言的本地化手册；所有 40 部内置离线 `1080p` `30 fps` 视频指南均包含原生英语（`en`）、西班牙语（`es`）、法语（`fr`）和希腊语（`el`）字幕轨，并随操作员所选语言自动切换。每次 OSCAR 升级完成后，请打开**帮助（`?`）→ 新增功能（What's New）**，查看影响日常操作的界面更新并直接跳转至更新后的帮助页面与视频指南。

### 3.2 统一管理控制台（`/admin/`）、注意提示、危险操作区与设置审计日志

OSCAR `4.5.0+` 以原生 11 语言 Next.js **管理控制台**（`/admin/`）取代旧版 Vaadin `/sensorhub/admin`（自动 `302 -> /admin/`）。点击 **保存并应用（Save & Apply）** 即可一步原子写入 `config.json`，并内置密钥遮罩（`hasSecret`）、**注意提示**、红色 **危险操作区（Danger Zone）**、服务端锁定基础设施字段，以及受容量限制的仅追加 **设置审计日志**（`/admin?tab=auditLog`，`<= 10 MiB`，不含密钥，支持 CSV/JSON 导出并纳入支持包）。

![Admin Caution Notices, Danger Zone and Server-Locked Infrastructure Fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Admin Settings Audit Log](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>视频指南 (#44)：管理注意提示、危险操作区、服务端锁定字段与设置审计日志</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文" default>
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو">
  </video>

</details>

### 3.3 非 IT 人员可用的用户与访问（`/users`）、离线 Passkey、持久会话与批量二维码注册

从 OSCAR Viewer 导航抽屉打开**用户与访问（Users & Access）**（`/users`，图标为**人像加齿轮图标**），或点击顶部栏中当前登录的用户名，即可在不编辑文件、不使用命令行的情况下管理账号：

![OSCAR 用户、Passkey 与访问控制界面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **保持登录直至手动退出（Stay Signed In Until Log Out）：** 默认情况下，在 `/login` 页面勾选 **Keep me signed in until I log out** 可让专用值班室工作站在浏览器重启、主机重启和升级后持续保持登录状态，直至用户主动点击**退出登录（Log Out）**或由管理员撤销会话。多人共用终端可在**登录与 SSO 策略（Sign-In & SSO Policy）**下切换为 `30m` 空闲 / `8h` 最长会话预设。
- **离线 Passkey 与本地密码（`My Account & Passkeys`）：** 任何已登录用户均可注册 Windows Hello、Touch ID、Face ID 或 USB/NFC YubiKey 实现一键离线登录，或在无手机设施中更新本地密码（长度 `>= 14` 位）。
  - **独立于远程 SSO：** 修改本地 OSCAR 密码绝不会影响 Authentik / 零信任中心（Zero-Trust Hub）凭据或正在运行的远程访问隧道；即使广域网断网，局域网内的本地离线 Passkey 仍可正常工作。
  - **局域网 Passkey 一次性前提条件：** 密码登录同时适用于域名和局域网 IP 地址，而浏览器 Passkey 则要求：**（1）** 通过主机名访问 OSCAR（例如 `https://oscar.local` 或在本地 DNS / `hosts` 中映射的各节点主机名）；**（2）** 在客户端工作站上信任服务器证书或站点根 CA 证书（参见第 2 节和 `DEPLOYMENT.md`）。由于 Passkey 绑定到具体主机名，若您同时通过远程零信任 URL 访问，只需在该域名下再额外注册一次 Passkey 即可。
- **单个与批量花名册注册（`Users & Roles`）：** 管理员可分配 `Administrator`（管理员）、`Operator`（操作员）或只读 `Viewer`（观察员）角色，并可选将账号限定到特定**运行视图（Operational Views）**（例如 `north-gate`）。点击**批量注册（CSV / 粘贴）（Bulk Enroll (CSV / Paste)）**可导入 CSV 或 Excel 名单（`username, role, display_name, views`），自动生成**启动通知与一键配置二维码礼包（Startup Messages & 1-Tap Setup QR Codes）**——包含可直接发送的通知文本、可打印分发卡片、一次性 `/login/enroll?token=oscar_inv_...` 二维码，以及面向无手机工作站的可读备用激活码。
- **限定权限联邦服务令牌（`Federation Tokens` -> `Servers`）：** 在被监控站点的**用户与访问 -> 联邦令牌（Users & Access -> Federation Tokens）**中签发可撤销的 `Viewer` 或 `Operator` 令牌（`oscar_fed_...`）。在监控端/总部 Viewer 中打开**服务器（Servers）**（`/servers?auth=bearer`，图标为**云朵图标**）或点击**打开服务器页面（联邦令牌模式）（Open Servers Page (Federation Token Mode)）**，输入远程节点的 HTTPS 主机名（端口 `443`），并将令牌粘贴到**联邦服务令牌（Federation Service Token）**字段。
- **自托管多站点联邦中心与集中式 SSO（`Sign-In & SSO Policy`）：** 需要纯出站 HTTPS 远程访问和统一集中花名册的多站点部署可部署 [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub)（执行 `./oscar-hub.sh init --domain hub.example.org` 与 `./oscar-hub.sh add-site <slug>`）。通过 `oscar.sh remote-access enable`（或 `oscar.bat remote-access enable`）接入各现场节点，并填写输出的 OIDC 或受信任隧道配置（以及可选的**外部 SSO 管理控制台 URL / External SSO Admin Console URL**，以便在 `/users` 上显示一键快捷入口），同时保持本地局域网 Passkey 和本地密码完全独立。

![批量用户注册与一键二维码启动邀请](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![一键 Passkey 与密码账号激活页面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![联邦服务令牌与一键服务器配置](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>视频指南（#19，24.4 秒）：管理用户、批量二维码邀请、离线 Passkey 与联邦令牌</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 内置 4 级零密钥站点架构与网络参考 (`/admin?tab=siteReference`)

OSCAR `4.5.0+` 支持在 `/admin/?tab=siteReference`、`/health`、**帮助（`?`）** 以及 CLI（`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`）实时生成支持全部 11 种语言的**站点架构与网络参考**（可打印 `HTML`/PDF 或结构化 `JSON`），并在输出前自动脱敏所有密码、令牌及 RTSP `user:pass@` 凭据：

- **第 1 级 — 站点与高层概览：** 站点标识、OSCAR 版本、部署模式、自动生成的 SVG 拓扑图、资产汇总及主机/存储/备份/UPS 健康状态。
- **第 2 级 — 业务视图 / 通道口与通道分组：** 各视图下分配的 RPM、摄像头、WebRelay、OCR 策略与实时运行状态。
- **第 3 级 — 完整网络、传感器与外设清单：** 所有已接入的 RPM、摄像头（脱敏流地址）、WebRelay、移动探测器（`RS-350` / `OSCAR-MIKE`）、Cargo UFF 共享目录以及 `ModuleRegistry` 通用模块自动发现。
- **第 4 级 — 基础设施、存储、端口边界矩阵与操作员速查：** 主机硬件与 `/dev/shm`、`PARQUET_PRIMARY` + PostgreSQL 架构、USB 备份与 UPS、端口矩阵、按角色列出的账号列表（仅用户名与角色）及单页操作员速查。

![统一管理控制台中的 4 级零密钥站点架构与网络参考](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. 配置 OSCAR 服务模块

打开 **`/admin/`** 并选择 **OSCAR 服务** 选项卡。

![OSCAR 服务模块常规配置](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 常规（General）选项卡

| 字段 | 含义与配置指导 |
| --- | --- |
| Module Class | 该模块选用的 Java 实现类，请视为系统托管项，勿随意更改。 |
| Module Name | 显示在管理树中的人类可读名称。 |
| Module ID | 唯一的本地注册表 ID。除非执行受控迁移，否则请保留系统生成值。 |
| Description | 可选的管理员备注说明。 |
| Spreadsheet Config Path | 立即上传 CSV 通道配置。**Download** 可将当前已加载的通道导出为 `config.csv`；当未加载任何通道时该按钮不可用。 |
| EML Plugin Path | 将外部 LLNL EML 插件压缩包或自定义报警评估算法插件（`.jar`、`.tar.gz`、`.tgz` 或 `.zip`）上传至 OSCAR 私有状态目录（`/var/lib/oscar/eml-plugin/`），并在已启用**EML 分析（EML Analysis）**（`EMLEnabled=true`）的 Rapiscan 通道上热激活。OSCAR 不自带 EML 算法；可使用 `tools/package-eml-jar.sh`（或 `tools/package-eml-jar.ps1`）将站点获授权的 `EML-VM250-*.tar.gz` 打包为单个可上传 JAR，直接上传该压缩包，或上传自定义算法 JAR（参见 `docs/EML_INTEGRATION.md`）。 |
| Node ID | 必填的当前 OSCAR 节点唯一标识符。请遵循站点命名规范，切勿与其他节点重复。 |
| Database ID | OSCAR 使用的观测系统数据库。如果留空，统计功能将使用联邦数据库，但特定数据库的清理/导出任务仅在明确选定数据库后才会启动。 |
| WebID API Root | Sandia Full Spectrum WebID API 根 URL，默认为 `https://full-spectrum.sandia.gov/api/v1`。隔离部署请填入经批准的本地端点，或留空以禁用 WebID 客户端创建。 |
| Stats Frequency (min) | 发布统计数据的间隔（分钟），默认为 60。 |
| Delegate Observation Lifecycle to Database | 当所配置的分层数据库接管热/冷观测数据保留生命周期时启用此项。OSCAR 仍会继续执行连接状态维护及基于清单门控的日日志文件维护。 |
| Daily File Purge Work Limit | 每次定时追赶执行（含每小时重试）处理的通道/日兼容观测窗口上限，默认为 50。 |
| Auto Start | 节点加载时自动启动 OSCAR 服务模块。生产部署中通常应启用此项。 |

该服务依赖已启动的**对象桶存储服务（Bucket Storage Service）**。如果模块报告找不到对象桶服务，请先启动并验证 **Services > Bucket Storage Service**，随后重新初始化或重启 OSCAR 服务模块。

### 4.2 站点平面图配置（Site Diagram Config）选项卡

此选项卡用于选择 PNG/JPG/JPEG 图像并指定其左下角和右上角地理边界。完整操作步骤请参见第 5 节。

### 4.3 视频保留配置（Video Retention Config）选项卡

| 字段 | 默认值 | 行为说明 |
| --- | ---: | --- |
| 五帧保留前最小存龄（天）（Age Before Five-Frame Retention (days)） | 0 | 占用源视频具备转换为固定 5 张保留 JPEG 图像资格前需满足的最小存龄。设为 0 时，已完成录制的视频片段可立即进入异步转换流程。 |
| 视频查询周期（分钟）（Video Query Period (minutes)） | 5 | 检索新满足条件占用视频的时间间隔；同时也是每次数据库查询的最大事件时间跨度。 |
| 单周期最大保留追赶时长（小时）（Maximum Retention Catch-up (hours)） | 6 | 单个处理周期内处理的历史事件最大时间跨度。剩余积压将从持久化游标处继续恢复。 |
| 延迟到达宽限期（小时）（Late-arrival Allowance (hours)） | 24 | 连续延迟到达游标最终敲定事件时间戳前的等待缓冲时长。处于该宽限期内的提交不会被跳过。 |
| 延迟到达清扫周期（分钟）（Late-arrival Sweep Period (minutes)） | 360 | 检查更新的延迟安全边界的最小时间间隔。被中断的冻结清扫会在下一个 5 分钟周期自动续跑。 |
| 单周期延迟到达追赶上限（小时）（Late-arrival Catch-up per Cycle (hours)） | 2 | 单个周期内处理的活跃延迟清扫最大跨度；任务按 5 分钟数据库窗口切片执行。 |
| 单周期历史核对上限（小时）（Historical Reconciliation per Cycle (hours)） | 24 | 单个周期内处理的活跃冻结全历史清扫最大跨度。当前进度与冻结终点在重启后保持不丢。 |
| 历史核对周期（小时）（Historical Reconciliation Period (hours)） | 24 | 一次完整全历史清扫完成后，重新从最早符合条件占用记录开始的等待间隔，用于兜底恢复晚于宽限期提交的数据。 |
| 占用流刷新周期（分钟）（Occupancy Stream Refresh Period (minutes)） | 15 | 将占用输出名称解析并缓存为观测查询直接使用的 datastream ID 的刷新频率。 |
| 媒体维护工作上限（Media Maintenance Work Limit） | 200 | 单周期内检查的目录核对、分片重试及源文件生命周期条目数量上限。 |
| 媒体元数据回收工作上限（Media Metadata Reclamation Work Limit） | 200 | 单周期内回收的直接寻址 UTC 已处理观测小时桶数量上限（含缺失小时）。回收绝不会越过持久化延迟游标或当前截止时间。每小时对应 12 个固定的 5 分钟探测窗口，而非占用条数。 |
| 启用帧保留（Enable Frame Retention） | 已启用 | 启用时，旧视频片段将转换为固定的 5 张保留 JPEG 图像集合。禁用时，符合条件的片段按传统删除行为处理。 |
| 保留帧数（Retained Frame Count） | 5 | 启用帧保留时，Schema v1 要求精确保留 5 帧。 |
| 保留 JPEG 画质（Retained JPEG Quality） | 85 | 基线 sRGB JPEG 编码质量，取值范围 1 至 100。 |
| 源文件回滚宽限期（小时）（Source Rollback Grace (hours)） | 24 | 在全部 5 张 JPEG 及其清单提交完成后，原始视频片段至少继续保留的小时数。 |

上述设置仅作用于历史占用视频，不影响实时视频流配置。扫描器采用持久化前向游标，绝不会在每个周期重复扫描全部历史。失败的媒体作业以及回滚宽限期后的源文件清理均使用独立的有界持久化索引。借助延迟游标与周期性冻结全历史核对，迟到或此前未编目的占用记录最终都能够被发现并处理，既不会出现无界重启扫描，也不会因边界持续移动而导致修复永远追不上。当系统时钟向后回调时，活跃冻结清扫会在当前资格截止点自动暂停而不会丢失其持久化终点。对于没有可用结果时间范围的数据流，系统会直接进行探测；仅当该流确实包含符合条件的占用记录时，初始发现才会安全回退至纪元起点，而不会盲信其他数据流较新的时间范围；空且无范围的数据流不会触发强制回退。在默认配置下，已完成的视频片段立即可被处理，定时保留工作线程会异步完成转换。源 MP4 在成功发布后至少保留 24 小时，因此正常源文件删除绝不会早于该相对发布时间的截止点。5 张 JPEG 将作为保留证据持续留存。启用清理功能前，请确保所选参数符合站点证据保留策略。

临时回归测试夹具可能会特意将查询周期缩短至 1 分钟以加速确定性测试。这仅是测试专用覆盖项；生产环境的查询周期默认值仍为 5 分钟。

### 4.4 存储压力保留配置（Storage Pressure Retention Config）选项卡

| 字段 | 默认值 | 行为说明 |
| --- | ---: | --- |
| 早期辅助帧裁剪阈值（%）（Early secondary-frame prune usage (%)） | 75 | 达到该使用率阈值时（早于 85% 触发的完整媒体删除），OSCAR 会先裁剪非主帧（`frame-01`、`frame-02`、`frame-04`、`frame-05`），同时完整保留每起事件的核心中点关键帧（`frame-03.jpg`）和 OCR 证据裁剪图（设为 `0` 可禁用早期裁剪）。 |
| 触发使用率（%）（Trigger usage (%)） | 85 | 当包含**存储路径（Storage path）**的文件系统达到该占用百分比时启动清理。必须大于目标使用率且不超过 100。 |
| 目标使用率（%）（Target usage (%)） | 80 | 持续清理直至文件系统占用降至该百分比，或不再存在符合条件的文件。 |
| 检查周期（分钟）（Check period (minutes)） | 1 | 检查文件系统占用率的频率；必须大于 0。 |
| 对象最小存龄（分钟）（Minimum object age (minutes)） | 10 | 新于此时长的文件受保护，不会被压力清理删除；不可为负数。 |
| 单周期最大媒体集数（Maximum media sets per cycle） | 200 | 限制单周期内检查的直接索引条目数量。持久化队列会在重启后或下一周期继续处理剩余任务。 |
| 存储路径（Storage path） | `files` | 决定清理触发的文件系统路径。必须非空，且应指向实际的 OSCAR 文件数据卷。 |

压力清理仅按发布先后顺序从 `videos` 对象桶中移除符合条件的对象，无需遍历整个目录树。与媒体清理相配合，当归档磁盘使用率达到 `85%`（目标 `80%`）时，Parquet 冷归档也会自动守护磁盘余量：回收早于 `365 天`的原始遥测归档（或在 `>= 92%` 危急占用时回收早于 `30 天`的原始遥测），同时 **100% 保护所有事件、研判记录、法律保留、每日 CSV 导出及最新状态记录**。自动带时间戳的 `config.json.bak.*` 备份按最多保留 `25` 份轮转，并保留手动命名的备份文件。请同时配置操作系统级存储监控——此功能属于应急压力保护机制，而非数据备份策略。

OSCAR 在 `videos/retained-media/v1` 下使用紧凑的带校验和内部索引来追踪已处理观测与被压力清理删除的媒体，从而避免历史核对重新生成已主动删除的媒体。请务必将完整的 `videos/retained-media/v1` 目录与数据库作为一个整体同步备份和恢复，且切勿使用旧版 OSCAR 程序运行 4.4.5 的存储目录树。

### 4.5 子系统诊断配置（Subsystem Diagnostics Config）选项卡

在 **Services > OSCAR Service Module > Subsystem Diagnostics Config**（`subsystemDiagnosticsConfig`）下，管理员可以配置长期健康状态开关（`enabled = true`）、内存热环形汇总保留天数（`hotRingDays = 90`，限幅 `7..365`）、评估周期（`evaluationIntervalMinutes = 15`）、落盘周期（`flushIntervalMinutes = 5`）、同站归一化最少通道数（`peerNormalizationMinLanes = 4`）以及最新优先 Parquet 回填参数（`backfillEnabled = true`、`backfillMaxMonths = 120`、`backfillInitialDelaySeconds = 45`、`backfillInterBatchPauseMs = 750`）。

若希望无需编辑 JSON 即可直观微调或屏蔽第 1 层指标，请使用 **OSCAR Viewer -> 运行时扩展（Runtime Extensions）-> 预测性维护（Predictive Maintenance）**（`/extensions?tab=diagnostics`）中的浏览器端**可视化 20 项规则阈值编辑器**。管理员也可在**已禁用的评估规则 ID（Disabled Assessment Rule IDs）**（`disabledRuleIds`）中填入逗号分隔的规则 ID，或在**评估规则参数覆盖（JSON）（Assessment Rule Parameter Overrides (JSON)）**（`ruleParameterOverridesJson`）中填入经校验的 JSON 覆盖映射；超出安全区间的数值会自动钳位至允许边界。全部 20 项内置指标见第 8.7 节，精确阈值边界与自定义 `ServiceLoader` SPI 规范见[预测性子系统健康开发者指南（Predictive Subsystem Health Developer Guide）](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)。

### 自定义处置代码（Custom disposition codes）

在 OSCAR 服务模块配置中，可向**自定义处置代码（Custom Disposition Codes）**（`customAdjudicationCodes`）添加条目。每个条目必须包含唯一的、大于 11 的整数 `code`（不包括保留给自动**超长占用伽马报警**研判的 `9998`，也不包括保留给自动 **EML 非威胁**研判的 `9999`）以及非空 `label`。代码 0–11 为系统内置代码，不可替换。示例如下：

```json
"customAdjudicationCodes": [{"code": 12, "label": "Local review completed"}]
```

在提交 `adjudicationCode: 12` 之前，请先应用该服务配置。各通道在校验每次研判提交时会依据当前生效的服务配置；未配置的代码将被拒绝。移除自定义代码会阻止后续使用该代码提交，但不会修改已存在的历史研判记录。服务仅在系统与数据库注册完成（包括配置变更之后）才发布这些选项。Viewer 会读取 `adjudicationCodes` 数据流，并在事件详情、仪表盘预览和批量研判表单中将其与内置代码一同呈现。Viewer 通过共享 MQTT 客户端订阅处置代码输出，并读取一次最新观测作为初始状态；新增、编辑和删除操作发布后会立即更新已打开的下拉选择器，无需轮询或刷新页面。当组件卸载或目标节点变更时，订阅会自动断开；重新打开下拉列表会自动重试失败的订阅或缺失的数据流。跨多节点执行批量研判时，界面仅提供在所有目标节点上编号与标签完全一致的自定义代码。

<details class="oscar-video-guide">
  <summary>视频指南（#04，12.3 秒）：配置 OSCAR 服务数据保留与自定义处置代码</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>视频指南（#07，11.8 秒）：上传外部 EML VM-250 插件并启用按通道 EML</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 5. 创建并上传地理配准的站点平面图

站点平面图是一张正北朝上的矩形图像，通过两个地理角点进行线性坐标映射。若未配置平面图且网络可访问 OSM，OSCAR 默认显示 OSM 底图。配置有效平面图后，Viewer 会将地图视口自动缩放至该图的地理边界，并将其渲染为最上层栅格图层；通道标记则渲染在平面图之上。

### 5.1 打开配置表单

1. 打开 **Services > OSCAR Service Module > Site Diagram Config**。
2. 如果该可选配置项尚未创建，请点击**添加（Add）**。

![空的站点平面图配置表单](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

表单包含图像上传控件以及两组经纬度坐标字段。

![站点平面图配置字段](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 准备图像

1. 打开经批准的地图或站点规划图源。如使用 Google Maps，请遵守其使用条款及组织的影像采集规范。
2. 请采用正北朝上、无倾斜的俯视图。切勿旋转地图或启用透视倾斜；OSCAR 地理配准模型采用坐标轴对齐的矩形投影。
3. 框选包含整个作业区域及全部规划通道的最小矩形。紧凑的矩形可带来最佳默认缩放视野。
4. 仅截取所需地图矩形区域并保存为 `.png`、`.jpg` 或 `.jpeg` 格式。

![待截取框选的源地图](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![裁剪后的站点平面图](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

裁剪时请避免包含浏览器边框、菜单栏、鼠标光标和过大留白。原图中已绘制的文字标注和图钉仅为静态像素，并非 OSCAR 的可交互通道标记。

### 5.3 获取边界坐标

记录裁剪图像精确角点的坐标：

- **站点左下边界（Site Lower Left Bound）**：西南角坐标（`latitude`、`longitude`）。
- **站点右上边界（Site Upper Right Bound）**：东北角坐标（`latitude`、`longitude`）。

在 Google Maps 中，右键单击某一点即可显示并复制其十进制度数坐标。分别在对应裁剪图像的两个对角点重复此操作。

![复制角点坐标](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

上传前请核对坐标合理性：

- 右上角纬度大于（更靠北）左下角纬度；
- 右上角经度大于（更靠东）左下角经度——在示例美国站点中表现为负值绝对值更小的数；
- 两组坐标均不为 `0, 0`；且
- 矩形范围不要过大，以免整个设施只占据图像极小一角。

### 5.4 上传并持久化保存

1. 通过**选择文件（Choose File）**选中准备好的图像。
2. 在点击**上传（Upload）**之前，填妥全部四个边界坐标值。

![已输入站点平面图边界坐标](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. 点击**上传（Upload）**，等待出现绿色成功提示。

![站点平面图上传成功](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. 点击**保存并应用（Save & Apply）**。
5. 打开或刷新 OSCAR Viewer，核实图像与地图对齐且充满初始地图视口。

重新上传另一张有效图像会替换当前生效的平面图引用，但不会改动已有的通道坐标。如果上传提示边界无效或缺失，请修正坐标顺序和范围后再重试。

<details class="oscar-video-guide">
  <summary>视频指南（#06，14.9 秒）：配置通道系统与地理配准站点平面图</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 6. 使用 `config.csv` 导入或导出通道

批量导入是创建大量通道的首选方式。对于已有站点，建议先点击**下载（Download）**以获取由当前已加载通道生成的精确模板。请将此文件视为敏感资产妥善保管，因为导出的摄像头用户名和密码为明文。

### 6.1 上传工作流

1. 打开 **Services > OSCAR Service Module > General**。
2. 在 **Spreadsheet Config Path** 处选择一个 `.csv` 文件。

![选择通道 CSV 配置文件](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. 点击**上传（Upload）**并等待出现成功提示。

![CSV 上传成功](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. 打开 **Sensors**，逐一检查所有新建通道及其自动生成的 RPM 与摄像头子模块。由于加载是异步执行的，请稍候片刻以便所有条目完全显示。
5. 如有需要，修正各通道参数，点击**保存并应用（Save & Apply）**，在确认弹窗中选择**是（Yes）**并等待出现 **SensorHub Configuration Saved**。仅打开确认弹窗而未点击**是（Yes）**不会执行保存。在全局保存成功之前，导入的通道仅存在于内存中，重启后可能会丢失。
6. 在计划内的验证窗口期间，使用受支持的部署命令重启 OSCAR，重新登录并确认每个预期通道及其 RPM/摄像头子模块都在 **Sensors** 下正常重现。在通过本次重启验证前，切勿将导入视为完成。

![Sensors 列表中已导入的通道](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

若上传行中的 `UniqueID` 已被某个已加载的通道系统占用，该行将被跳过，系统不会覆盖既有通道。同时请确保 `UniqueID` 在上传文件内部也保持唯一；同一文件中的重复行不是受支持的更新方式。CSV 解析发生在模块加载之前，但子模块初始化是异步进行的，因此某台设备故障可能仅影响对应的单个导入通道，而不会回滚其他已成功接收的通道。

<details class="oscar-video-guide">
  <summary>视频指南（#05，10.6 秒）：同步多通道电子表格配置（config.csv）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 精确表头架构

当前架构要求按以下确切顺序包含 14 个必填且区分大小写的主表头列，其中 `OperationalViews` 为第 6 列：

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

导入器向后兼容省略了 `OperationalViews` 的旧版 13 列表头格式；按旧格式导入的通道不会分配任何运行视图。新导出的文件一律使用 14 列表头。采用当前表头时，每一行都必须包含 `OperationalViews` 单元格（其值可留空）。

随后必须紧接至少一组由 6 列构成的摄像头列组。若该通道没有摄像头，保留空的 `CameraType0` 列组即可；新增的摄像头编号必须连续递增：

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

每组摄像头列还支持可选的第 7 列 `LowBitrateStreamPath0`（别名 `SubstreamPath0`，按摄像头序号递增），用于启用双码流自适应码率（ABR）HLS。仅当至少一台通道摄像头配置了子码流时，CSV 导出才会包含该列。

CSV 解析器本身不对连续摄像头组数设硬性上限，但宿主机硬件规格必须足以承载站点总视频流数量。5 帧保留媒体画廊对单起事件的上限为 `8` 台摄像头、`120` 百万像素以及每台摄像头全部 5 帧合计 `64 MiB`（单通道最多支持 `8` 路 `1080p`、`4` 路 `5 MP` `3072×1728` 或 `2` 路 `4K` `3840×2160` 摄像头）。每条数据行的单元格数量必须与表头完全一致。导入器采用简单逗号分隔解析：切勿在字段值中放入逗号或换行符（即使使用引号包裹也不行）。空单元格请直接留空且不加引号。

### 6.3 通道与 RPM 字段列

| 列名 | 是否必填 | 可接受值与作用 |
| --- | --- | --- |
| `Name` | 是 | 显示名称。通道初始化会拒绝超过 12 个字符的名称。 |
| `UniqueID` | 是 | 稳定的通道标识符，切勿重复使用。纯后缀形式会自动拼接为 OSCAR 通道 URN。 |
| `AutoStart` | 是 | `true` 或 `false`。Java 布尔解析仅将不区分大小写的 `true` 视为真。 |
| `Latitude` / `Longitude` | 成对填写 | WGS 84 十进制度数。若省略固定位置，则两列同时留空。 |
| `OperationalViews` | 否 | 以分号分隔的工作站视图键列表，例如 `north-gate;secondary`。每个键须为 1–63 位小写 ASCII 字母（`a`–`z`）、数字或连字符，且不能以连字符开头或结尾。若不分配限定视图则留空。 |
| `RPMConfigType` | 否 | 无初始 RPM 时留空，或填写 `Aspect`、`Rapiscan` 或 `RS350`（不区分大小写）。 |
| `RPMHost` | 配置 RPM 时必填 | RPM 的 IP 地址或 DNS 名称。 |
| `RPMPort` | 配置 RPM 时必填 | 整数 TCP 端口号。 |
| `AspectAddressStart` / `AspectAddressEnd` | 仅 Aspect | 闭区间 Modbus 地址扫描范围，均为整数。手动表单默认值为 1 至 32。 |
| `EMLEnabled` | 仅 Rapiscan | 仅对 VM250/EML 通道填 `true`；其余填 `false`。 |
| `EMLCollimated` | 仅 Rapiscan | 指示准直状态的 `true` 或 `false`。 |
| `LaneWidth` | 仅 Rapiscan | 通道宽度（米）。即使关闭 EML 也应提供有效数值；手动表单默认值为 4.82。 |

### 6.4 摄像头字段列

| 列名 | 可接受值与作用 |
| --- | --- |
| `CameraTypeN` | 此索引位置无摄像头时留空，或填写 `Sony`、`Axis` 或 `Custom`（不区分大小写）。 |
| `CameraHostN` | 必填的非空摄像头 IP/DNS 名称。需要非默认 RTSP 端口时附加 `:port`。切勿包含 `rtsp://`。 |
| `CameraPathN` | 仅由 Custom 使用。须以 `/` 开头，例如 `/stream1`。Sony 与 Axis 会自动生成路径。 |
| `CodecN` | 仅由 Axis 使用。`H264`/`H.264` 选择 H.264；`MJPEG`/`JPEG` 选择 Motion JPEG。 |
| `UsernameN` / `PasswordN` | 摄像头所需凭据。请妥善保护 CSV 文件，导入完成后及时删除未加密副本。 |
| `LowBitrateStreamPathN`（可选；别名 `SubstreamPathN`） | 可选的第 7 列，填写摄像头原生低码率 H.264 RTSP 子码流路径（例如 `/cam_01_low` 或 `/Streaming/Channels/102`）或完整 `rtsp://` URL。按需启用双码流 ABR HLS，零空闲套接字且零服务端软件转码；单码流摄像头可留空或省略。 |

CSV 架构不包含 **Camera Video Buffer Length**（摄像头视频缓冲区长度）；通过 CSV 导入的摄像头默认采用 `0`。如果站点确需缓冲，请于导入后在摄像头子模块配置中调整该值。

### 6.5 最小配置示例

一条配置 1 台 Axis 摄像头的 Rapiscan 通道：

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

一条配置 2 台摄像头的 Aspect 通道：

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

请务必替换所有示例地址与凭据，并注意避免电子表格软件静默改写标识符、布尔值或十进制坐标格式。

### 6.6 可选并行 CAS Rapiscan RPM 边缘代理（`oscar-rpm-proxy`）

需要将 OSCAR 与既有中央报警站（CAS）并行运行的门式站点，可在独立的 `oscar-rpm-proxy` 容器中以实时 `< 1 ms` 延迟扇出 `1–50` 路 Rapiscan RPM TCP 数据流（Ubuntu Server 24.04 / 26.04 LTS 使用 `sudo bash oscar.sh rpm-proxy`，Windows 11 + WSL 2 使用 `.\oscar.bat rpm-proxy`）。OSCAR 重启或升级绝不会中断 CAS 连接。代理支持**端口映射模式**（`11601..11650`）和 **Ubuntu 透明虚拟 IP `:1600` 模式**，提供自动 `SG1..SG3` / `SN1..SN2` 设定帧重放、按行对齐成帧及 `<= 4 s` 断连检测：

- **Ubuntu Server 24.04：** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2：** 先执行 `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv`，再执行 `.\oscar.bat rpm-proxy start`

将生成的 `oscar-proxied-lanes.csv` 上传至 OSCAR（**Upload Lane Configuration Spreadsheet (CSV)** -> **Save & Apply** -> 全局 **Save**），即可让 OSCAR 连接本地 `oscar-rpm-proxy` 监听端口，同时保持现有 CAS 持续在线不中断。

## 7. 手动创建通道系统

手动创建适用于单个通道、特殊硬件配置或排障测试。大规模站点通常应先通过 CSV 工作流批量导入，再逐条复核。

### 7.1 在 `/admin/` 中添加、配置或停用通道

在 **管理控制台**（`/admin/`）中打开 **通道与 CSV** 并点击 **添加通道**（或打开 **全部模块** → **添加模块**）。停用/删除通道（`4.5.5+`）会立即将其从实时 **地图**（`/map`）、**仪表板** 与 **健康状态** 中隐藏，同时完整保留 **事件日志**、报警、N42 谱图与 **报告** 中的全部历史记录。

![Sensors 右键上下文菜单](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

在模块选择器中选择 **Lane System**。

![模块类型选择器](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

选择器会列出所有已安装的兼容模块类型。图示构建版本包含以下类型：

| 类型 | 用途 |
| --- | --- |
| Lane System | 包含 1 台 RPM 及 1 台或多台通道摄像头的父级系统；常规 OSCAR 通道均应选用此项。 |
| Mobile Detector System | 可追踪定位的 RS-350 背包或 Kromek D5 手持巡检仪，支持实时 GPS 地图轨迹、报警弹窗与能谱分析（自动隐藏固定通道专用的摄像头、OCR、超长占用及 WebRelay 选项）。 |
| Aspect Sensor Driver | 直接 Aspect RPM 驱动，通常由通道系统自动生成在通道内部。 |
| Rapiscan Sensor Driver | 直接 Rapiscan RPM 驱动，通常由通道系统自动生成在通道内部。 |
| RS-350 Radiation Sensor Driver | 直接 RS-350 驱动；由通道创建时还会一并生成配套的占用处理进程。 |
| FFmpeg Video Driver | 直接 FFmpeg 兼容摄像头驱动，通常由通道系统自动生成在通道内部。 |
| RTSP/RTP Camera Driver | 通用 RTSP/RTP 摄像头集成，不属于通道系统的厂商预设模板。 |
| OSCAR-MIKE 手机驱动 | 用于 Android OSCAR-MIKE 手机端 HTTPS 上报的驱动（通常由移动探测器系统自动生成）。 |
| SWE Virtual Sensor | 基于现有 SWE/OSH 数据构建的通用虚拟传感器。 |
| Sensor System | 不具备 OSCAR 通道系统行为的通用父级传感器系统。 |

可用列表可能随已安装的软件包不同而变化。普通通道配置请选择 **Lane System**，随后通过其初始配置项自动生成受支持的子模块。

### 7.2 常规（General）选项卡

![新建 Lane System 常规字段](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| 字段 | 配置指导 |
| --- | --- |
| Module Class | 由系统托管的 Lane System 实现类。 |
| Module Name | 必填显示名称，最长 12 个字符。请采用稳定的站点命名规范，如 `Lane01`。 |
| Module ID | 自动生成的本地注册表 ID，切勿复制其他模块的值。 |
| Description | 可选的操作员说明。 |
| SensorML URL | 可选的基础 SensorML 描述 URL；除非站点维护外部描述文件，否则留空。 |
| Unique ID | 必填的稳定标识符。如填写后缀 `lane01`，系统会自动组合为 `urn:osh:system:lane:lane01`；也接受完整 URN。请避免包含空格，且在没有迁移计划的情况下切勿复用已退役通道的 ID。 |
| Last Updated | 最近一次 SensorML 描述更新时间戳；除非使用外部 SensorML，否则通常保持系统托管/留空。 |
| Auto Start | 配置加载时自动启动该通道。验证配置无误后，请对生产通道启用此项。 |
| Operational View Keys | 可选的允许显示本通道的工作站视图键列表。请逐条添加每个键；使用 1–63 位小写 ASCII 字母（`a`–`z`）、数字或连字符，且首尾不得为连字符。不需要限定视图归属时留空。 |
| Extended Occupancy Threshold (min) | 活跃占用触发 `Fault - Extended Occupancy` 状态观测并累加通道 `Ext-Occ` 故障计数前的持续时长（`1`–`1440` 分钟，默认 `1` 分钟）。当超长占用以仅伽马报警（无中子报警）结束时，OSCAR 会将其从实时仪表盘队列隐藏，并自动研判为**代码 9998：超长占用伽马报警（Code 9998: Extended Occupancy Gamma Alarm）**。 |
| Vehicle OCR | 可选的按通道集装箱号与车牌识别（默认关闭，关闭时零运行时开销）。各通道 OCR 微调参数见第 7.5 节。 |
| RPM Lights & Sound (`WebRelay-Quad`) | 可选的按通道 ControlByWeb WebRelay-Quad（`X-WR-4R3-E` / `X-410`）配置（默认关闭）：支持 `Operating Mode`（`AUTO`、`PASS_THROUGH`、`MUTED`）、`Suppress Extended Occupancy Gamma (Code 9998)`、主/辅继电器主机与脉冲时序参数、Admin Console (`/admin/`) 与 Viewer 中的实时**声光控制（Lights & Sound）**手动操作（**扬声器图标**），以及在 `config.csv` 中的往返导出导入保留。 |
| Delete Data on Lane Removal | 默认启用。勾选时，删除通道会连带清除该通道的数据库记录。退役通道需要保留历史数据时请取消勾选。 |
| Data Source Info | 部分构建版本显示的继承元数据字段；仅当站点 SensorML/数据源模型有要求时填写。 |

![按通道物理 RPM 声光控制（WebRelay-Quad）](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>视频指南（#29）：配置与控制按通道物理 RPM 声光报警（WebRelay-Quad）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 固定位置（Fixed Location）选项卡

输入通道的纬度、经度以及可选海拔高度（相对 WGS 84 椭球面的高度，单位：米）。

若已上传有效的站点平面图，表单将直接显示该平面图。在图上点击通道的准确位置，OSCAR 会依据平面图边界自动换算出经纬度。保存前请核查计算出的坐标值，您也可以直接手动输入坐标。

![在地理配准平面图上点选通道位置](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 固定姿态（Fixed Orientation）选项卡

姿态采用本地北-东-地（North-East-Down）参考坐标系：

- **航向角（Heading / yaw）**：绕 Z 轴的旋转角（度）；
- **俯仰角（Pitch）**：绕 Y 轴的旋转角（度）；以及
- **横滚角（Roll）**：绕 X 轴的旋转角（度）。

除非站点业务确实需要使用姿态数据，否则保持该可选字段为空。姿态设置不能替代固定位置，也不参与站点平面图的地理配准。

### 7.5 通道选项（Lane Options）选项卡

分别在 **Initial RPM Configuration** 下点击**添加（Add）**，并在 **Initial Camera Configuration** 下点击加号/**添加（Add）**控件。

![空的初始通道选项](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

这些初始选项仅在 Lane System 初始化时用于生成对应的子模块，并非所有子模块设置的第二份实时同步副本。通道创建完成后，请在 **Sensors** 目录树下展开该通道，直接检查和维护生成的 RPM 与摄像头子模块。

#### RPM 类型

所有 RPM 类型均需填写：

- **Remote Host**：设备 IP 地址或 DNS 名称；以及
- **Remote Port**：由设备或站点配置提供的整数 TCP 端口号。

各类型附加选项如下：

| RPM 类型 | 附加字段 |
| --- | --- |
| Aspect | **Find Device Within Address Range — From/To**：必填的闭区间 Modbus 地址扫描范围，默认为 1 和 32。 |
| Rapiscan | **Enable EML Analysis** 仅针对 VM250/EML 通道勾选；**Is Collimated** 记录准直状态；**Lane Width (m)** 默认为 4.82。当 Rapiscan RPM 在日日志文件流中发布每日设定报文（`SG1`–`SG3` 与 `SN1`–`SN2`）时，驱动会在内存中自动更新伽马和中子设定参数，并将变更合并为异步 `config.json` 更新，对数据流性能和延迟零影响。 |
| RS350 | 无额外初始字段。通道启动时会自动创建 RS-350 驱动及其配套的占用处理进程。 |

切勿凭猜测填写端口号或 Aspect 地址扫描范围，请务必与设备管理员核实。单条通道的 RPM 连接故障不会阻塞其他独立通道运行，但该故障通道在设备配置修正前将无法产生正常占用数据。

#### 摄像头类型

所有摄像头类型均包含：

- **Remote Host**：IP/DNS 名称，必要时附加 `:port`；
- **Username** 与 **Password**：摄像头访问凭据；以及
- **Camera Video Buffer Length**：FFmpeg 输入缓冲设置，默认为 `0`。除非实测表明站点确需缓冲，否则请保持默认值，因为增大缓冲区会提高内存消耗与视频延迟。
- **低带宽子码流路径（可选）**：可选填摄像头原生低码率 H.264 子码流的相对 RTSP 路径（例如 `/cam_01_low` 或 `/Streaming/Channels/102`）或完整 `rtsp://` URL。可在受限蜂窝或广域网链路上按需启用双码流 ABR HLS，空闲零连接、零服务端软件转码，子码流不可达时自动回退至主码流；单码流摄像头留空即可。

按厂商区分的流地址行为：

| 摄像头类型 | 视频流行为 |
| --- | --- |
| Sony | 生成 `rtsp://[credentials@]<host>:554/media/video1`。输入主机时请勿带协议前缀或重复端口。 |
| Axis | 可选 **H264**（默认，生成 640×480、关键帧间隔为 15 的 H.264 端点）或 **MJPEG**（生成 640×480 JPEG 端点）。 |
| Custom | 输入以 `/` 开头的 **Stream Path**。OSCAR 会生成 `rtsp://[credentials@]<host><path>`。如需自定义端口请写在主机中。路径留空会回退到默认 Axis H.264 路径，自定义摄像头切勿依赖此回退行为。 |

生成的 FFmpeg 子模块采用 TCP 传输，请求 24 帧/秒，启用 HLS 输出，关闭单帧图像独立输出，设置 5 秒连接超时并自动尝试重连。实际画质与帧率仍取决于摄像头自身性能及网络带宽。

![已配置的 RPM 与摄像头选项](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**可选的按通道车辆 OCR（Vehicle OCR）：** 仅当需要异步识别集装箱号或车牌时，才打开通道的 **Vehicle OCR** 选项卡（**Enable Vehicle OCR** 默认关闭，未启用通道零运行时开销）。可配置 **Alarms Only**（推荐保持 `true`；取消勾选后，非报警占用视频片段在瞬时扫描后立即删除）、**Frames Per Clip**（默认 `6`）、**Container Min Confidence**（`0.5`）以及 **Plate Min Confidence**（`0.6`）。发布的 OCR 结果会归档到 `PARQUET_PRIMARY`，按日期整理的 JPEG 裁剪缩略图与 `frame-03.jpg` 一并保留（默认 `365` 天，且完整保护被法律保留或操作员已研判的事件）。

![可选的按通道车辆 OCR 配置](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 完成并验证

1. 逐一复核所有选项卡配置。
2. 点击添加模块；若为编辑现有通道，则点击**保存并应用（Save & Apply）**。
3. 等待通道及自动生成的子模块完成初始化。
4. 在 **Sensors** 中展开该通道，确认包含 1 台预期 RPM、全部预期摄像头，以及（针对 RS350）占用处理进程。
5. 如有必要请修正子模块配置，确认每个必需模块均进入 **Started** 状态。
6. 点击全局**保存（Save）**。

各驱动的更多技术细节，请参阅 [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan)、[Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect)、[RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350) 与 [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg) 模块文档。

<details class="oscar-video-guide">
  <summary>视频指南（#17，32.4 秒）：配置车辆 OCR、比对多次通行记录并执行研判</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.7 创建移动探测器系统（`RS-350` 背包与 `Kromek D5` 手持巡检仪）

如需监控穿戴式 **RS-350** 背包或手持式 **Kromek D5** 巡检仪（无需固定车辆门架），请右键单击 **`/admin/` → Mobile Detectors → Add Mobile Detector** 并选择 **Mobile Detector System**：

1. 输入 **Module Name**（不超过 `12` 个字符，例如 `Walker01`）、**Unique ID**（例如 `backpack-01`，映射为 `urn:osh:system:lane:backpack-01`）以及可选的 **Operational View Keys**。
2. 在 **Detector Connection** 下选择 **RS-350 Backpack**（ANSI N42.42 XML 流，例如 `198.51.100.40` 端口 `10110`）或 **Kromek D5**（1 Hz 轮询 SLIP 协议，例如 `198.51.100.41` 端口 `10111`），然后点击**保存并应用（Save & Apply）**，启动该模块，再点击全局**保存（Save）**。
3. **Mobile Detector System** 会自动启用 GPS 位置追踪，同时与固定式 RS-350 门架清晰隔离，并自动隐藏固定通道专用的摄像头、Vehicle OCR、超长占用（`Code 9998`）及 WebRelay 选项。所有移动定位、报警与辐射测量数据流均自动归档至 `PARQUET_PRIMARY`。
4. 在 OSCAR Viewer 中，**地图（Map）**（`/map`）会绘制实时 `1 Hz` GPS 巡检轨迹与报警热点弹窗，**健康状态（Status of Health）**（`/health`）在无 GPS 的室内环境下仍保持 `Online` 在线活性状态（显示 `Indoor / GPS unavailable`），而**通道视图（Lane View）**（`/lane-view`）可实时渲染 **1,024 道** RS-350（`WebID`）或 **4,096 道** Kromek D5 能谱图并同步支持报警研判。

![移动探测器系统实时 GPS 地图轨迹、报警热点与能谱视图](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>视频指南（#33）：配置与追踪移动辐射探测器（RS-350 背包与 Kromek D5）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### OSCAR-MIKE Android 手机探测器（`4.5.5+`）与专用 `mobile-ingest` 角色

在 `/admin/` → **移动探测器** → **添加移动探测器** 中选择 **OSCAR-MIKE 手机**（无需填写主机或端口；手机通过 HTTPS 推送至 `/sensorhub/buckets/mobile/<laneKey>`）。在 `/users` 创建专用 **`mobile-ingest`** 上传账户（禁止登录网页控制台）并加入允许用户列表；在连接 **Federation Hub** 的站点，可选执行 `sudo ./oscar-hub.sh mobile-ingest on <site-slug>` 开启 L7 手机上传路由。

![OSCAR-MIKE Phone Detector in /admin and Live Telemetry on /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![OSCAR-MIKE 手机二维码配对与绑定车道的 oscar_mob_* Bearer 令牌生命周期](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>视频指南 (#43)：OSCAR-MIKE 手机探测器、mobile-ingest 角色与 Hub 接入</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文" default>
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو">
  </video>

</details>

## 8. 操作 OSCAR Viewer

访问 `https://<oscar-host>/`。**仪表盘（Dashboard）**（`/`，图标为**四宫格图标**）显示通道状态、事件表以及**地图（Map）**（`/map` 或嵌入式卡片，图标为**地图图钉图标**）。当已配置站点平面图时，它将作为最上层地图图像显示，初始视口范围与上传边界一致。OSCAR 生成的通道标记仍可交互并叠放在平面图上方；源截图中预先绘制的图钉仅为图像像素。

OSCAR Viewer 的每个控制台页面与顶栏/通道控件都配有独特的视觉图标符号（此外，**引导式演练 / Guided Walkthrough**（**学士帽图标**）与**操作员帮助 / Operator Help (`?`)**（**圆圈问号 `?` 图标**）均提供一键**高亮图标（Highlight Icon）**按钮，可直接在屏幕上聚光定位**健康状态**及其他任意页面或工具）：

| 页面或控件 | 路由 / 位置 | 视觉图标符号 |
| --- | --- | --- |
| **仪表盘（Dashboard）** | `/` | 四宫格图标 |
| **自定义仪表盘（Custom Dashboards）** | `/dashboards` | 自定义拼贴网格（`+` 方格）图标 |
| **事件（Events）** | `/event-log` | 警告三角形（`!`）图标 |
| **健康状态（Status of Health）** | `/health` | 心电脉搏监护仪图标 |
| **地图（Map）** | `/map` | 地图图钉图标 |
| **国家级视图（National）** | `/national-view` | 互联节点网络图标 |
| **报告生成器（Report Generator）** | `/report` | 柱状图图标 |
| **报警传输（Alarm Transfer）** | `/alarm-transfer` | 二维码扫描器图标 |
| **用户与访问（Users & Access）** | `/users` | 人像加齿轮图标 |
| **USB 备份（USB Backups）** | `/usb-backups` | USB 三叉戟图标 |
| **运行时扩展（Runtime Extensions）** | `/extensions` | 拼图块图标 |
| **服务器（Servers）** | `/servers` | 云朵图标 |
| **引导式演练 / 培训教练（Guided Walkthrough / Training Coach）** | 顶栏与帮助（`?`） | 学士帽图标 |
| **操作员帮助（Operator Help (`?`)）** | 顶栏 | 圆圈问号（`?`）图标 |
| **设置（Settings）** | 顶栏 / 导航 | 齿轮图标 |
| **声光控制（Lights & Sound (`WebRelay-Quad`)）** | `/health` 与 `/lane-view` | 扬声器图标 |

![OSCAR Viewer 仪表盘](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 仪表盘检查与报警队列

1. 确认所有预期通道均出现在**通道状态（Lane Status）**中。当某工作站或运行视图需要显示、隐藏或重排仪表盘卡片（**通道状态 / Lane Status**、**地图 / Map**、**事件表 / Event Table**）时，请点击仪表盘标题栏中的**自定义仪表盘（Customize Dashboard）**；隐藏的卡片会自动释放布局空间，且偏好设置按工作站/视图持久保存。在多通道站点中折叠**通道状态**后，紧凑的**折叠仪表盘异常条（Collapsed Dashboard Exception Strip）**仍会保持可见——显示可点击的异常胶囊（`RPMs offline`、`Cameras down`、`Tampers active` 与 `Maintenance`），全部正常时显示 `All subsystems nominal`——操作员可在弹出框中查看受影响通道，并一键跳转至**通道视图（Lane View）**（`/lane-view`）或**健康状态（Status of Health）**（`/health`）。
2. 确认通道标记位于平面图上的预期位置。地图会自动紧凑缩放至活跃通道标记的边界范围。
3. 如需核验图像对齐精度，可使用图层控件在站点平面图与 OSM 或 Esri 底图之间切换比对。
4. 确认新产生的占用记录能及时进入事件表，且起止时间、伽马计数、中子计数及状态值合理。
5. 仪表盘报警表仅列出尚未研判的报警占用事件。以下两类自动处置事件会在发布时刻（`t = 0`）即从活跃仪表盘报警队列及浏览器通知中静默隐藏：
   - **超长占用伽马报警（`Code 9998`）**：当车辆占据通道达到或超过配置的 `extendedOccupancyThresholdMinutes`（`1`–`1440` 分钟，默认 `1` 分钟）时，OSCAR 会在 `occupancyStatus` 上发布 `Fault - Extended Occupancy`。若该次超长占用以**仅伽马报警**结束（`gammaAlarm = true` 且 `neutronAlarm = false`），OSCAR 会将其从实时仪表盘队列中隐藏，并自动研判为**超长占用伽马报警（Extended Occupancy Gamma Alarm）**（代码 `9998`，`username = "AUTO"`）。任何包含**中子报警**的超长占用（`Gamma-Neutron` 或 `Neutron`）**绝不会**被自动研判，而是始终留在活跃仪表盘队列中等待人工处理。
   - **EML 非威胁（`Code 9999`）**：在启用了 **EML Analysis** 且已激活 EML 插件的 Rapiscan VM250 通道上，被 EML 分类为非威胁（`RELEASE`）的报警会自动从仪表盘队列和浏览器通知中隐藏，并自动研判为 **EML 非威胁（EML Non-Threat）**（代码 `9999`），同时附带可检索的 EML 元数据。被分类为 `INVESTIGATE` 的报警（或未启用 EML 插件时的报警）会照常进入仪表盘队列。
   - **预览与已读/未读追踪**：单击表格行一次打开预览，再次单击关闭；状态单元格以不同颜色区分伽马、中子以及伽马+中子报警。未读报警以粗体加圆点标识呈现，且已读状态按通道在各工作站间实时共享（不影响**事件**历史页）。可使用**仅未读（Unread only）**或时间窗口预设（`15m`、`1h`、`24h`、默认 `15d`）聚焦队列。
   - **确认与报警音效**：打开报警预览或详情、提交研判，或点击**确认所选（Acknowledge Selected）** / **全部确认（Acknowledge All）**（作用域限定于当前运行视图、时间窗口与过滤条件）均会将报警标为已读。在**设置（Settings）**（**齿轮图标**）中，操作员还可启用**未读报警横幅（Unread alarm banner）**（跨页面展示完整未读计数）和**持续报警音效（Latching alarm audio）**（循环播报直至当前范围内的未读报警全部确认）。
   - **全局报警横幅（Global Active Alarm Banner）**：当当前范围内的任意通道完成未被 EML（`Code 9999`）或延长占用（`Code 9998`）降级的伽马或中子报警后，每个 OSCAR Viewer 页面顶部都会出现临时高可见度报警横幅（并触发固定通道报警音效）。并发报警以独立可点击的 `<通道> · <类型>` 胶囊按中子优先排序显示：点击胶囊可直接打开 `/event-details` 并仅移除该条，悬停或聚焦时暂停 30 秒自动消失计时，超过 5 条的溢出项链接至 `/event-log`，操作员可逐条关闭、全部关闭，或在**设置（Settings）**（**齿轮图标**）中紧邻桌面通知与报警音量关闭**报警横幅（Alarm banner）**。
6. 在预览面板中，可查看 CPS/NSIGMA 图表选项卡、可交互的 5 帧保留媒体 JPEG 胶片条（`FIRST`、`QUARTER`、`MIDDLE`、`THREE_QUARTERS`、`LAST`）以及各路可用录像。通过左右箭头控件在媒体项之间切换。
7. 点击展开操作可进入完整的“事件详情（Event Details）”页面，双击表格行同样可打开事件详情。

<details class="oscar-video-guide">
  <summary>视频指南（#09，12.9 秒）：监控 50 通道实时仪表盘并检查报警记录行</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 在仪表盘上快速研判

![仪表盘报警预览与快速研判](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

当仅凭曲线图与视频即可作出判断、无需上传证据或执行 WebID 分析时，可直接使用仪表盘研判表单：

1. 若已知车辆编号，输入 **Vehicle ID**（在启用了 **Container / Plate OCR** 的通道上，除非您已手动编辑该字段，否则 OSCAR 会自动填入通过 ISO 6346 校验的集装箱号或置信度 `>= 85%` 的车牌号，并在下方显示附带裁剪预览的可点击建议标签）。
2. 从第 8.5 节所列的分组列表中选择一个**研判（Adjudicate）**代码。
3. 将**二次查验（Secondary Inspection）**设为 **None（无）**、**Requested（已请求）**或 **Completed（已完成）**。
4. 填写支持该研判结论的**备注（Notes）**。
5. 点击**提交（Submit）**。系统会弹出标明该占用记录的成功提示，且已研判报警随即从仪表盘报警队列中移除。点击**重置（Reset）**可清空本地表单而不提交。

提交研判会新建一条研判记录，绝不会篡改原始探测器观测数据。请勿提交占位性质的临时代码。如需上传证据、指定同位素、扫描二维码能谱、调用 WebID 分析或查阅历史研判记录，请展开至“事件详情”页面完成操作。

### 8.3 事件（Events）页面

![事件列表页面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

**事件（Events）**页面（`/event-log`，Viewer 导航中标有**警告三角形（`!`）图标**）汇总显示所有已配置的本地及联邦节点的历史记录。该列表涵盖全部占用记录，而不仅限于当前未研判的活跃报警。每行展示所属通道与父节点、占用 ID、起止时间、最大伽马与中子计数率、报警状态以及是否已有研判记录。

- 使用 **Vehicle ID** 搜索栏（`Equals`、`Contains` 或 `Starts With`）在本地及联邦节点的操作员研判与 OCR 识别结果中检索归一化的 ISO 6346 集装箱号和车牌号（忽略大小写、空格与连字符），随后点击 **Compare Passes (`N`)** 打开**车辆多次通行比对（Vehicle Pass Comparison）**进行并排分析、联动研判以及一键导出 `VEHICLE_INCIDENT` 报告。
- 展开**报警类别共现图（UpSet）（Alarm Category Co-Occurrence (UpSet)）**（点击 **Show**），按类别或精确共现组合筛选当前时间窗口（`15m`、`1h`、`24h` 或 `15d`）内的占用记录。有数据的主类别（`Unknown`、`SNM`、`NORM`、`Medical`、`Industrial`、`Gamma`、`Neutron`）会**优先排在前列**（`count > 0`），零计数类别排在后面；点击任意有数据的类别胶囊或 **Combinations** 柱条即可筛选。排名前 18 列之外的罕见 `SNM` 交集会自动归并至可点击的深红色 **`Other SNM`** 列，从而确保纵向 SNM 柱条之和始终严格等于左侧 `SNM` 总数。
- 使用**按 UUID 查找事件（Find event by UUID）**粘贴来自事件详情、PDF 报告或报警传输的持久化事件标识符。OSCAR 会执行精确观测查找而无需构建筛选条件链，并直接打开对应事件。该标识符为 OSCAR 公开编码的观测 ID；界面上向操作员标注为 Event UUID，但不强制要求采用 RFC-4122 连字符格式。
- **Columns** 控制可选列的显示/隐藏；**Filters** 打开服务端筛选条件；**Saved Queries** 在浏览器中收藏可复用的筛选条件或 Vehicle ID 查询；**Reset Query** 清除当前查询；**Density** 调整行高密度。筛选、总数统计、分页与批量选择均作用于完整的服务端匹配结果集，而非仅限当前页。
- 可通过**满足全部条件（AND）（All conditions (AND)）**或**满足任一条件（OR）（Any condition (OR)）**构建条件组，并在需要混合逻辑时嵌套分组。最多支持 20 条规则与 3 层嵌套。节点和通道条件决定要查询的数据流；占用 ID、时间、伽马/中子最大值、报警状态、研判状态及研判代码条件会下发至各目标通道所在服务器执行。应用筛选后页面自动回到第 1 页。
- 请使用各字段对应的运算符：时间字段支持早于、晚于与区间；数值字段支持闭区间上下限、区间与精确匹配；状态支持 None、Gamma、Neutron 或 Gamma & Neutron；研判状态支持 Yes、No、**EML Non-Threat** 及空/非空。**Adjudication Code（研判代码）**支持等于、不等于、属于集合、为空及非空，覆盖内置代码 `1–11`、自动**代码 9998：超长占用伽马报警**、自动**代码 9999：EML 非威胁**以及已配置的**自定义处置代码**。
- 可逐个勾选未研判报警，或勾选 **Select all filtered alarms** 锁定当前加载时刻的全部符合条件结果集（涵盖其他分页），之后仍可单独取消勾选某些行。批量研判会对所选记录统一应用同一研判代码、二次查验状态、可选车辆编号与备注，并发度上限为 6 条。批量研判不支持附加证据文件或同位素选择；此类场景请进入事件详情逐一办理。
- 提交前请核对选中条数与风险提示。成功处理的事件会离开报警队列或更新为已研判状态；失败条目保持可见且维持勾选，点击 **Retry failed** 仅重试失败项。如果 OSCAR 无法完整枚举筛选结果集，系统会拒绝选中任何记录，绝不静默对部分子集执行批量研判。
- **批量研判护栏与多角色溯源：** 每次研判都会在不改变探测器原始记录结构的前提下，记录提交模式（`EVENT_DETAILS`、`QUICK_VIEW` 或 `BULK_UI`）、批次 ID 与批次大小以及操作员停留审阅时长。OSCAR 会将首次分诊与后续复研或主管复核分开追踪，并在“操作员评估”中标记高批量占比、极速连续提交或中子报警批量放行等异常行为。
- 列表按时间倒序排列，每页 15 条，通过底部分页栏翻页。统计计数覆盖当前所有已配置且可达节点的占用数据流。
- 单击某行打开预览；双击或点击该行的 **Details** 按钮打开事件详情。
- 若某个联邦节点或通道处于不可达状态，其条目或计数可能不完整；请先恢复节点连通并刷新，切勿将零计数直接等同于“无事件”。

![UpSet 报警类别共现图：有数据类别优先筛选与 Other SNM 归并](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>视频指南（#12，27.0 秒）：按 UpSet 类别、车辆编号、研判代码与事件 UUID 筛选事件日志</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 事件详情（Event Details）

![事件详情摘要、辐射曲线图表与视频](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

事件详情页面可包含以下内容：

- Event UUID，以及通道、占用编号、起止时间、报警状态、车速等采集字段；
- 伽马、阈值、中子及受支持的 RS-350 曲线图表，支持勾选 **Show Individual Detectors**（将未求和的各路伽马探测器 `G1`–`G4+` 合并绘制在一张多折线图上，将未求和的各路中子探测器 `N1`–`N4+` 绘制在第二张图上，并提供持久化的 **Separate Plots (Accessibility)** 开关，将每个探测器拆分为独立图表以兼顾色觉无障碍阅读）；
- 5 帧保留媒体 JPEG 胶片条（`FIRST`、`QUARTER`、`MIDDLE`、`THREE_QUARTERS`、`LAST`）以及该事件时间窗口内的录像；
- 占用窗口对应的 **Daily File Output**（日日志报文，无缝跨接当日活跃日志与已完成历史日 CSV，支持跨午夜窗口）、**EML Automated Analysis** 元数据（经 EML 评估时）、**WebID Analysis Results**，以及完整的只追加 **Logged Adjudications** 历史记录；
- 上传的证据文件与二维码能谱证据；
- 可选的 WebID 核素分析与手动同位素选择；
- 车辆编号、备注、二次查验状态及研判代码；以及
- 用于导出当前渲染事件报告的 **Export as PDF** 按钮。

当其他操作员需要定位同一事件时，点击 **Copy UUID**。点击 **Copy direct link** 可生成带节点标识的直达 URL，打开后无需重新配置事件页筛选器，且会保留当前运行视图键。直达链接仅在源观测记录仍处于保留期内、对应节点可达且当前运行视图获授权访问该通道时生效；若标识符属于非占用数据流或当前视图权限之外的通道，OSCAR 会执行默认拒绝（fail closed）。

点击 **Back**（若从已筛选的事件列表进入，则显示为 **Back to Filtered Events** / **All Events**）可返回原列表且无需重建查询。当同时支持两种视图时，可在 **CPS** 与 **NSIGMA** 之间切换伽马图表展示模式。视频区域箭头用于在多路摄像头录像间切换。**Export as PDF** 会唤起浏览器的打印对话框以打印当前渲染的事件详情页面，选择浏览器的“另存为 PDF”即可保存，导出的 PDF 包含可见的 Event UUID。对于刚刚到达的实时事件，在 OSCAR 解析出已入库的 Event UUID 之前，PDF 与二维码导出按钮保持不可用；若自动解析失败，请点击 **Retry** 或从**事件**列表中重新打开。此处的单事件 PDF 打印与第 10 节中的服务端生成报告相互独立。

页面实际可见的数据取决于探测器类型、摄像头健康状态、保留策略、事件存龄、用户权限以及 WebID 连通性。某个面板缺失并不意味着该事件没有数据，请先核实通道、数据流、摄像头及数据保留状态。

<details class="oscar-video-guide">
  <summary>视频指南（#13，19.4 秒）：审阅保留的 5 帧媒体、日日志文件输出并完成研判</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 完整研判与证据工作流

![事件详情中的证据采集与研判表单](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

事件详情页面下半部分包含三个互相关联的区域：

- **WebID Analysis Results** 列出时间戳、同位素名称/类别、置信度数值与描述、计数率、同位素文本/数量、告警数量/文本、卡方值（chi square）、探测器响应函数（DRF）、错误信息以及估算剂量。较长文本提供 **Read more** 展开查看。
- **Logged Adjudications** 列出占用编号、时间戳、提交用户、研判代码、意见备注、同位素、证据路径、二次查验状态与车辆编号。当节点可达时，点击证据路径即可打开存储的证据对象。
- **Evidence Collection（证据采集）** 与 **Adjudication Form（研判表单）** 用于创建一条新研判结论。后续再次提交只会追加新记录，绝不会静默覆盖既有历史记录。

#### 证据采集（Evidence Collection）

1. 点击 **Upload Files** 添加一个或多个文件。OSCAR 在浏览器端不强制限制文件类型；请遵守站点安全规程，切勿上传无关或不可信文件。
2. 对于需要执行能谱分析的文件，启用 **WebID**，选择由 Sandia Full Spectrum 服务提供的 DRF，选择 **Foreground（前景）**或 **Background（本底）**；仅在选择前景谱时，还可选启用 **Synthesize Background（合成本底）**。若同时提供了前景谱与本底谱，系统会将二者配对一并提交。
3. 点击 **QR Scanner** 使用设备摄像头扫描二维码能谱文本。授予摄像头权限，扫描一个或多个二维码，核对或删除采集条目，配置相同的 WebID/DRF/能谱选项，然后点击 **Done**。提交时，扫描得到的二维码内容会保存为文本证据文件。
4. 在最终提交研判前，点击 **Upload to WebID** 处理已配置但尚未上传的 WebID 证据（`.n42`、`.spe`、`.spc` 或 `.xml`）。未选中任何符合条件的文件时该按钮保持禁用。此步骤需要能够访问已配置的对象桶端点；若远程 Sandia Full Spectrum 服务不可达或处于离线状态，OSCAR 会自动回退到本地光电峰核素识别。
5. 审阅返回的分析结果行。在研判表单中，可通过 **WebID Evidence** 勾选一条或多条结果，点击 **Use Selected Result** 自动填入识别到的同位素。最终研判结论仍由操作员承担全部责任。

在提交前删除条目仅会将其从待提交表单中移除。文件上传到服务器后，请依据记录的证据路径及站点证据保留规程进行管理，切勿误以为在浏览器界面移除即可删除服务器端证据。

#### 研判表单（Adjudication Form）

1. 如已知车辆编号，输入 **Vehicle ID**。
2. 必须且仅能选择一个研判代码。可选零个或多个**同位素（Isotopes）**；**Unknown（未知）**与具体命名同位素互斥。可选命名同位素包括：镎（Neptunium）、钚（Plutonium）、铀-233/235/238（Uranium-233/235/238）、镅（Americium）、钡（Barium）、铋（Bismuth）、锎（Californium）、铯-134/137（Cesium-134/137）、钴-57/60（Cobalt-57/60）、铕-152（Europium-152）、铱（Iridium）、锰（Manganese）、硒（Selenium）、钠（Sodium）、锶（Strontium）、氟（Fluorine）、镓（Gallium）、碘-123/131（Iodine-123/131）、铟（Indium）、钯（Palladium）、锝（Technetium）、氙（Xenon）、钾（Potassium）、镭（Radium）以及钍（Thorium）。
3. 填写**备注（Notes）**并选择二次查验状态：**None**、**Requested** 或 **Completed**（只要附加了 `.n42`、`.spe`、`.spc`、`.xml` 能谱文件或二维码能谱，除非您手动更改，否则系统会自动预选为 **Completed**；已完成的能谱提交会计入能谱二次查验统计）。
4. 点击 **Submit**。仔细核对确认对话框中的代码/分组、车辆编号、同位素、备注、查验状态、上传文件与二维码记录，确认无误后点击 **Confirm and Submit** 发送，或返回修改表单。
5. 确认出现成功提示，并在 **Logged Adjudications** 中看到新增行。若提交失败，请保留表单内容，核实该通道的研判控制流与节点连通性，解决根因后再重试。

**多通行车辆编号检索、比对与联动研判：** 当同一车辆重复通过总计数 RPM，或从主查 Rapiscan/Aspect 通道驶入复检能谱 RS-350 通道（无论在同节点还是跨联邦节点）时，请使用**车辆多次通行比对（Vehicle Pass Comparison）**。可从**事件**页的 **Vehicle ID** 搜索栏（忽略大小写、空格和连字符匹配人工录入及 OCR 读数）或**事件详情**中的 **Related Vehicle Passes** 横幅进入：

- **多次通行共现（UpSet）图：** 汇总该车所有报警通行中的报警类型与源类别交集；点击任意子集即可筛选通行列表。
- **按时间轴对齐通行记录：** 对比各次通行的间隔耗时、峰值伽马/中子计数、EML 与 RS-350/WebID 核素识别结果、保留关键帧与 OCR 裁剪图，以及按需叠加的辐射计数曲线。
- **联动研判与事件档案导出：** 一次性对多条未关闭报警提交联动研判（支持一键应用经能谱确认的同位素），并导出汇总的**车辆事件报告（Vehicle Incident Report，`VEHICLE_INCIDENT`）**。

![多通行车辆比对、辐射曲线叠加与联动研判](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### 研判代码（Adjudication codes）

| 分组 | 代码 |
| --- | --- |
| 真实报警（Real Alarm） | 1 发现违禁品（Contraband Found）；2 其他（Other） |
| 无害报警（Innocent Alarm） | 3 发现医用同位素（Medical Isotope Found）；4 发现 NORM（NORM Found）；5 已申报放射性物质货物（Declared Shipment of Radioactive Material） |
| 误报（False Alarm） | 6 人工实物查验阴性（Physical Inspection Negative）；7 RIID/ASP 仅指示本底（RIID/ASP Indicates Background Only）；8 其他（Other） |
| 测试/维护（Test/Maintenance） | 9 经授权的测试、维护或培训活动（Authorized Test, Maintenance, or Training Activity） |
| 防拆/故障（Tamper/Fault） | 10 未经授权的活动（Unauthorized Activity） |
| 其他（Other） | 11 其他（Other） |
| 自动研判（Automated） | 9998 超长占用伽马报警（Extended Occupancy Gamma Alarm，当占用时长达到或超过通道超长占用阈值且以仅伽马报警、无中子报警结束时由系统自动生成）；9999 EML 非威胁（EML Non-Threat，当 EML 将报警分类为非威胁时由系统自动生成；在**事件详情**中包含放行/调查概率、模型与准直元数据以及源分解信息） |

选择研判代码时必须严格遵循站点作业规程，切勿图省事随意选择。

### 8.6 在物理隔离环境中通过二维码传输报警

OSCAR 可在不连接任何互联网服务的前提下，将紧凑的报警摘要打包进单个二维码。导出内容包括源节点与通道、Event UUID 及可读占用 ID、事件起止时间、报警状态与计数最大值、已有研判的紧凑元数据，以及降采样后的伽马、中子和阈值曲线数据。它**不包含**视频、证据文件、原始能谱或全部原始采样点。新导出要求具备已解析的 Event UUID；不含该字段的旧版 v1 数据包仍可正常读取并会作出相应标注。

导出步骤：

1. 在仪表盘打开报警预览或进入**事件详情**，点击 **Export alarm QR**。
2. 等待 OSCAR 读取事件窗口内的观测数据。对话框会报告导出点数与原始伽马/中子点数。
3. 让接收端设备直接扫描屏幕二维码，或点击 **Download QR image** 保存可打印 PNG，点击 **Download alarm file** 将同一数据包保存为 `.oscar-alarm.json`，或点击 **Share alarm**。如果浏览器不支持文件分享，OSCAR 会自动改为下载文件。

降采样算法在缩减剩余数据点前，会强制保留起止端点、全局最小/最大值、阈值穿越点两侧的伽马采样点以及各分桶局部极值，数值四舍五入至小数点后三位。数据包附带完整原始序列的 SHA-256 摘要，便于后续拥有完整数据的系统进行比对核验，但被省略的采样点无法仅从二维码还原。

接收步骤：

1. 在 Viewer 导航中打开**报警传输（Alarm Transfer）**（`/alarm-transfer`，图标为**二维码扫描器图标**）。
2. 选择 **Start camera scan**、**Scan QR image**、**Import alarm file**，或直接粘贴 `OSCAR-ALARM:1:` 传输文本。摄像头扫描需要浏览器授权并运行在安全 HTTPS 上下文中；禁止调用摄像头时，仍可使用图片扫描或文件导入。
3. OSCAR 会解压数据包、执行体积与图表数据上限检查、校验 SHA-256 传输摘要并重新绘制降采样辐射曲线。
4. 核实节点、通道、Event UUID、占用编号、时间、状态与曲线图，在获授权时可下载或转发接收到的报警文件。仅当某套 OSCAR 系统仍保留该源观测记录且当前用户对其具备访问权限时，才可用该 UUID 定位原始记录；导入数据包不会在服务端创建新事件。

> **安全边界提示。** 该传输包经过压缩和完整性校验，但既未加密也未进行数字签名。摘要仅能发现数据损坏，无法鉴别发送方身份——任何篡改内容的人都可以重新计算新摘要。请将导入数据视为便携预览，在用于业务决策前独立核实其来源，并仅通过站点政策批准的介质与设备进行流转。

<details class="oscar-video-guide">
  <summary>视频指南（#14，25.2 秒）：导出报警二维码并在物理隔离环境下离线验证传输</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 监控健康状态（Status of Health）

通过 Viewer 导航中的**心电脉搏监护仪图标**打开**健康状态（Status of Health）**（`/health`），或在**引导式演练**与**操作员帮助（`?`）**中点击 **Highlight Icon** 在屏幕上聚光定位该入口。页面为当前作用域内的每条可见通道展示一行；访问 `/health?view=<key>` 时会限定至对应运行视图；启用了 WebRelay 的通道还会显示**声光控制（Lights & Sound）**操作按钮（**扬声器图标**）。

- **连接状态（Connections）** 将 RPM 与每台已配置摄像头报告为 **Online（在线）**、**Offline（离线）**或 **Waiting（等待中）**。Waiting 表示尚未收到可用的当前连接状态值，不计为健康。
- **故障状态（Fault status）** 将伽马高限、伽马低限、中子高限、防拆与超长占用报告为 **Fault（故障）**、**Clear（正常）**或 **Unknown（未知）**。缺失或读取失败的遥测保持 Unknown，绝不计为健康或显示为正常。
- **当前占用（Current occupancy）** 基于通道系统的标准 `occupancyStatus` 数据流，在 Rapiscan、Aspect 与 RS350 各类 RPM 上统一显示稳定的持续占用计时。
- **最近更新（Last update）** 显示该行最近一次连接或故障状态更新的浏览器本地时间。
- **网关 TLS 证书横幅（Gateway TLS certificate banner）** 通过 `GET /sensorhub/oscar/diagnostics/tls-status` 检测，仅当活跃 HTTPS 网关证书距离过期不足 `30 天`（警告）、不足 `7 天`（严重）或已过期时，自动在 `/health` 顶部出现，提示管理员运行 `sudo bash oscar.sh refresh-tls`（Ubuntu）或 `.\oscar.bat refresh-tls`（Windows 11）进行续期。

每条通道都在 Admin Console (`/admin/`)（**Lane Sensor System > General > Extended Occupancy Threshold (min)**）中配置服务端**超长占用阈值（分钟）**（`extendedOccupancyThresholdMinutes`，`1` 至 `1440` 分钟，默认 `1` 分钟）。当车辆占据通道达到或超过该阈值时，通道会在 `occupancyStatus` 发布 `Fault - Extended Occupancy`，点亮**超长占用（Extended occupancy）**指示器，并在国家级统计与通道报告中累加该通道的 `Ext-Occ` 故障计数直至通道清空。若该次超长占用以**仅伽马报警**（`gammaAlarm = true` 且 `neutronAlarm = false`）结束，OSCAR 会将其从实时仪表盘队列中隐藏并自动研判为**代码 9998：超长占用伽马报警**（`username = "AUTO"`）；包含中子报警的超长占用则保持为活跃报警，必须由操作员研判。在 `/health` 页面上，操作员还可在 **Extended occupancy threshold** 中输入 1 至 1440 分钟的浏览器本地阈值，以立即重新评估本浏览器中的当前占用计时显示，且不会影响服务端观测、研判或报告。

Rapiscan 防拆报文上报的是状态跳变，而非周期性重复快照。[DOE/PNNL Rapiscan 维护指南](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf)规定，当受监测机柜门或电源进入防拆状态时 RPM 发送一次 `TT`，故障恢复时发送一次 `TC`。依据 OSCAR 策略，每条新建立的 Rapiscan 连接在处理设备报文前都会先发布一条 **Clear** 防拆基线；随后的 `TT` 会立即将其置为 **Fault**，随后的 `TC` 会恢复为 **Clear**；缺失或不可读的防拆数据流则保持 **Unknown**。

升级完成后，请确认每个 Lane System 均正常发布 `occupancyStatus`，且每台 RPM 与 FFmpeg 摄像头均发布连接状态。可在经批准的测试摄像头上执行停止与重启，验证其状态由 Offline 恢复为 Online；确认不可用的故障遥测保持 Unknown；随后仅在严格遵循站点批准的硬件测试规程下验证伽马、中子、防拆与 1 分钟超长占用测试。

<details class="oscar-video-guide">
  <summary>视频指南（#15，10.2 秒）：监控 RPM/摄像头健康状态与地理配准站点地图</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### 预测性子系统健康（“长期健康状态”）

除实时连接与活跃故障外，**健康状态（Status of Health）**（`/health`）还内嵌了**子系统健康（Subsystem Health）**控制台，用于识别门式探测器、摄像头、OCR、移动设备、网络、宿主机存储/散热、UPS 电源与门控控制器在数日至数月尺度上的性能退化。所有界面面板与 `SUBSYSTEM_HEALTH` 报告均严格直接读取 `<stateDir>/subsystem-health/` 下的有界按月分片（HTTP 请求 `0` 次 DuckDB 查询、`0` 增长 SQL 索引）。

- **子系统 KPI 卡片与领域选项卡：** 汇总 KPI 卡片与状态胶囊展示当前运行视图中健康、故障、断连及等待遥测的通道数量。可在 **All（全部）**、**Detectors & Lanes（探测器与通道）**、**Network & Integrations（网络与集成）**和 **Host & Storage（宿主机与存储）**之间筛选**子系统健康**控制台（也可在自定义仪表盘中放置 **Subsystem Maintenance** 组件）。当过去 `6` 小时内发生过无害降雨冲刷事件时，页面会呈现天气提示，同时提醒操作员在活跃故障期间仍须执行二次查验。
- **历史汇总回填横幅：** 在运行多年或升级后的站点上，OSCAR 会自动通过单个受内存上限（`256 MB`）约束的后台线程，按最新优先顺序对长达 `120` 个月（`10` 年）的已封存 Parquet 归档建立索引。最近 90 天的诊断结果会最先就绪，更早年份在后台持续补齐；管理员可在不影响实时监控的前提下执行**暂停（Pause）**、**恢复（Resume）**、**重试（Retry）**或**重建历史汇总（Rebuild Historical Rollups）**。
- **50 通道全队健康矩阵（50-Lane Fleet Health Matrix）：** 以颜色与无障碍符号双重编码（`·` 正常、`i` 提示、`!` 维护、`×` 严重、`–` 离线）展示作用域内每条通道在 `30` 天或 `90` 天内的逐日健康状况，使 50 通道规模下正在退化的通道一目了然。
- **通俗易懂的多语言诊断：** 每条内置维护问题均按所选语言（`en`、`es`、`fr`、`el` 等）提供通俗标题、实测遥测读数、运行影响、可能原因与推荐现场检查步骤；技术故障码（`DIAG-*`）收纳在底部紧凑标签中，便于工程专家支援定位。
- **活跃维护指标与 `Diagnosed by:` 溯源：** 每张卡片展示严重等级（`ADVISORY`、`MAINTENANCE` 或 `CRITICAL`）、目标通道或宿主机、设备家族、第 2 层顾问徽章以及精确规则溯源（`Diagnosed by:` / `ruleId@version`，例如 `oscar.builtin.gamma.baseline-drift@4.1.0`）。卡片附带对比站点中位数的 72 小时迷你趋势图及下钻按钮（固定通道提供 **Inspect Lane Trends** 与 **Open Event Log**；宿主机、网络与移动设备卡片保留在 `/health` 内查看）。多通道同时断网事件会自动聚合为专门的**关联多通道中断（Correlated Multi-Lane Outages）**卡片。
- **批量多选维护分诊：** 勾选单条问题行或分组标题栏的 **Select All** 复选框（单次最多 `100` 条）即可唤出底部悬浮批量操作栏，批量执行**转入待维护（Defer to Maintenance）**、**延后提醒（Snooze）**（`24h`、`7d`、`30d`）、**按基线忽略（Dismiss at Baseline）**、**已解决（Resolve）**或**重新打开（Reopen）**，并附带统一备注及可选的逐目标服务标注。
- **单项分诊与智能重触发：** 在任意卡片上点击 **Acknowledge / Resolve** 可应用上述状态并可选登记维护服务标记（`Calibration` 校准、`Hardware Replace` 硬件更换、`Cleaning & Alignment` 清洁与对准、`Network Fix` 网络修复、`Firmware Update` 固件升级、`Other` 其他）。**Defer to Maintenance** 会将持续性问题从主仪表盘异常条无限期隐藏，同时在 `/health` 保持打开状态直至修复（`RESOLVED`）。**Mark Resolved** 会设置解决后遥测截断点，确保修前历史绝不会立即重触发警报，而修后新复发的异常则会将其重触发为 `ACTIVE`。勾选 **Include snoozed / dismissed / resolved** 可回看历史（`RESOLVED` 项保留可见 `90` 天）；若严重等级升级或故障率翻倍（`>= 2.0x` 已确认基线），所有延后、忽略和转入维护的指标均会立即重触发为 `ACTIVE`。
- **通道趋势抽屉（`/lane-view` 中的 `Long-Term Baseline & Diagnostics`）：** 点击 **Inspect Lane Trends** 打开该通道的 `7d / 30d / 90d` 诊断视图，包含三张联动图表——叠加了维护前后标注的伽马本底对比站点同侪包络（`p25–p75`）、24 小时昼夜时钟热力图以及事件突发条形码——外加 **Log Maintenance Action** 按钮。在短期趋势下方，**季节性与同比分析（Seasonal & Year-over-Year Analysis）**面板绘制长达 `120` 个月（`10` 年）的洁净月度静默凌晨（当地时间 `02:00–05:00`）与午后峰值（当地时间 `12:00–16:00`）本底、平稳小时内 1 Hz Fano 比值，以及支撑第 20 号规则（`DIAG-GAMMA-SEASONAL`）的同月同比对比。
- **移动探测器与宿主机健康面板：** **Mobile Spectroscopic Units** 追踪 `RS-350` 与 `Kromek D5` 的电池续航衰减、K-40 稳谱/漂移、FWHM 分辨率、RTC 时钟偏移与 GPS 定位健康度（不显示固定通道下钻按钮）。**Host Hardware & Storage Health** 读取由只读宿主机健康代理（Linux 上执行 `sudo bash oscar.sh host-health install|snapshot|status`；Windows 11 上执行 `.\oscar.bat host-health install|snapshot|status`）发布的 `/run/oscar-host-health/status.json`，呈现 NVMe/USB SSD SMART 磨损度、磁盘触及 `85%` 耗时预测、CPU 热降频、网卡链路速率/错误、NTP 偏差、已验证备份存龄及 TLS 到期时间。
- **评估规则与诊断顾问及可视化 20 项规则阈值编辑器（运行时扩展第 8 域）：** 在 `/health` 展开 **Assessment Rules & Advisors** 可查看所有已注册第 1 层规则（`Built-In` 与 `Plugin`）、优先级、启用状态、限幅参数区间及第 2 层顾问。管理员既可在 **Runtime Extensions**（`/extensions?tab=diagnostics`，**拼图块图标**）**-> Predictive Maintenance** 的浏览器端**可视化 20 项规则阈值编辑器**中直观启停和微调全部 20 项内置阈值，也可热替换升级安全的 `.json` 规则包（`org.oscar.diagnostics-pack` v1）、自定义 `.jar` SPI 规则/顾问插件或混合 `.zip` 扩展包。每次上传均执行严格的激活前校验且零停机，持久存储于 `/var/lib/oscar/extensions/diagnostics/`，并支持一键**恢复出厂默认（Reset to Shipped Default）**。
- **自动化维护前后对比验证：** 每条登记的维护服务标注都会自动对比维护前 `7` 天与维护后 `7` 天的汇总数据（覆盖通道、移动设备、宿主机与网络范围），在 `/health` 及 `SUBSYSTEM_HEALTH` 报告中展示经验证的结果徽章（`VERIFIED_IMPROVED`、`UNCHANGED_ESCALATE`、`WORSENED_ESCALATE`、`PENDING_POST_WINDOW` 或 `INSUFFICIENT_DATA`）和可执行的升级处置建议。
- **即时多年运行分析：** 依托不可变缓存的已结月运行摘要（`0` SQL 索引增长、`0` 次 DuckDB 打开），`GET /sensorhub/oscar/diagnostics/operational-analytics` 提供多年吞吐量、互斥报警分解、精确至 3 位小数的 `99.x%` RPM 与摄像头在线率 SLA、`24×7` 班次排班热力图以及 `> 8 kph` 车速合规率（严格排除 `> 100 kph` 光电束伪影）。可通过流式 `OPERATIONAL_ANALYTICS` 报告导出完整工作簿与 PDF（第 10 节）。
- **操作员评估与监督：** 紧凑的按月操作员汇总（`0` 次 DuckDB 打开）驱动本地和国家级视图监督面板，呈现每位操作员的首次分诊延迟、处置分布、批量研判护栏、多角色首次分诊对比复研/主管复核情况以及关注标记，同时支持流式 4 格式 `OPERATOR_ASSESSMENT` 报告。
- **`SUBSYSTEM_HEALTH` 报告、全队可靠性导出与跨站点基准对比：** 在**报告生成器（`/report`）**中生成正式的**子系统健康与维护历史（`SUBSYSTEM_HEALTH`）**报告（`PDF`、`CSV`、`JSON`、`Excel (.xlsx)`）（第 10 节）。管理员还可从 `/health` 或 `/report` 打开 **Fleet Reliability Export**，在通过实时隐私验证门禁并逐行审阅只读 JSON 预览（确认零 IP、主机名、坐标或业务记录流出站点）后，下载自愿去标识化 JSON 包（`30`、`90` 或 `365` 天）。如需离线对比多站点设备型号和移动固件表现，管理员可通过 `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` 聚合最多 `50` 份自愿导出包（强制执行零 PII、IP、GPS、媒体与自由文本的隐私验证门禁），并在 `/national-summary` 中查看归一化全队可靠性趋势。
- **维护交接（NMT / 物理隔离二维码与闭环服务回执）：** 通过 `/sensorhub/oscar/diagnostics/handoff/package` 导出经 Ed25519 签名的维护交接包（`org.oscar.maintenance-handoff` v1，支持 JSON、防公式注入 CSV 或多帧字母数字二维码 `OSCAR-MH:1:`），并附带本站点可验证公钥（`/handoff/public-key`，JSON 或 PEM），以便移交至 NMT 等外部维护系统。现场技术员完成检修后，操作员或管理员可通过 `/handoff/import-receipt` 预览（`dryRun`）并幂等导入已签名/结构化的闭环服务回执（`org.oscar.service-receipt` v1 JSON 或 `OSCAR-SR:1:` 二维码），自动记录服务标注并将匹配指标标为已解决或待维护，绝不产生重复条目。

##### 内置维护指标（全部 20 条规则）

只要至少有 `4` 条门式通道上报伽马遥测数据，OSCAR 就会以站点逐小时中位数为基准执行跨通道归一化（少于 4 条通道的站点自动回退至 `SELF_BASELINE` 自身基线），并自动将降雨冲刷时段从伽马硬件告警中排除，将全站市电中断从单通道防拆抖动告警中排除：

| DTC 代码与严重等级 | 检测内容（通俗说明） | 关键默认阈值与时间窗口 |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | 全通道一致性的 `Rn-222 -> Pb-214` 降雨冲刷引起的伽马升高（同时中子计数保持平稳）并在数小时内回落；在降雨期间自动抑制伽马误报。 | 伽马 `>= 1.15x` 前 `6h` 中位数；中子变化在 `10%` 以内；`<= 8h` 内衰减恢复（`24h` 窗口）。 |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | 无降雨洁净日内反复出现的 24 小时温度/光电倍增管（PMT）昼夜伽马摆动，超出限值或达到站点同侪中位数的 `>= 3x`。 | 峰均摆幅 `> 20%`；`7d` 内连续 `>= 3` 天或累计 `>= 5` 天。 |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | 双时间尺度洁净时段伽马本底漂移：14 天持续阶跃偏移（全站同步偏移时经同侪抑制，并附 6 小时防拆后核查）或 45–180 天经同侪归一化的单调四分位老化斜坡。 | `14d` 阶跃 `>= 15%`（`25%` 升级为 Maintenance）；`45–180d` 老化斜坡 `>= 8%`（`15%` 为 Maintenance），至少 `>= 45` 个洁净日。 |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | 洁净时段内单路伽马通道（`g1..g4`）偏离其余 3 路同组通道，或主立柱（`g1+g2`）与从立柱（`g3+g4`）不平衡。 | 偏离度 `> 20%` 且在 `24h` 内持续 `>= 12h`。 |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | 结合泊松统计（`5.5σ`/`4.5σ`）的双向高压波动配 Fano 噪声门控、超高 Fano 比值、经同侪门控的卡死/死定标器（对比正常泊松同侪 `Fano < 0.05`）或反复伽马低限（`GL`）故障。 | `highFano > 6.0`（伴随波动时 `> 3.0`），`24h` 内异常小时 `>= 6`；`GL` 故障 `>= 3` 次（`24h`）或 `>= 5` 次（`7d`）。 |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | 反复出现 `>= 10%` 的本底凹陷并伴随次阈值伽马报警，常见于本底更新期间有停靠车辆遮挡探测器。 | `7d` 内 `>= 3` 次本底凹陷事件且 `>= 3` 次次阈值伽马报警。 |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | 非降雨引起的、按 8 小时 UTC 班次聚类的快恢复伽马高限（`GH`）故障反复发作（例如邻近 X 光/NII 串扰）。 | `GH >= 3` 次（`24h`）或 `>= 5` 次（`7d`），且在 `<= 5 min` 内恢复至 `+-5%` 范围内。 |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | 单通道 He-3 高压电晕放电脉冲尖峰（`>= 8` 计数下限且为其余通道 `>= 5x`），或清晨（`04:00–08:00 UTC`）受潮引起相对正午基线的抬升。 | 跨 `>= 2h` 出现 `>= 5` 次尖峰（或 `1h` 内 `>= 8` 次）；`7d` 内 `>= 2d` 早/午比值 `>= 1.35x`。 |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | 持续 14 天中子计数率偏移（在 `>= 4` 通道站点上对全站同步偏移做同侪抑制，并带绝对 `nps` 下限）或长时间异常中子 Fano 比值（`> 3.0` 或 `< 0.15`）。 | 偏移 `>= 25%`（`40%` 为 Maintenance）且 `>= 0.30 nps`；或 `14d` 内 `>= 24` 个异常 Fano 小时。 |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | 同步（`<= 5 s`）伽马+中子报警且主立柱中子显著高于从立柱（`(n1+n2) >= 4 * (n3+n4)`），指示射频/继电器串扰。 | `7d` 内出现 `>= 3` 次仅主立柱主导的同步事件。 |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | 单通道高频机柜防拆微动开关抖动且每次持续时间极短；全站市电中断期间自动抑制。 | `24h` 内状态跳变 `>= 5` 次且中位持续时长 `< 30 s`。 |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | 站点市电中断（`30 s` 内 `>= 2` 条通道同时报防拆）、RPM 断连前 5–9 小时后备电池耗尽，或后备电池续航过短。 | `>= 2` 条通道同步防拆；后备电池续航 `< 120 min`（`7d` 窗口）。 |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | 占用传感器失效（同侪活跃而本通道 48 小时 `0` 占用）、卡死持续报警（`MAINTENANCE`）、`< 1 s` 幽灵触发、车速缺失、众数车速过高（排除 `> 100 kph`）或经同侪归一化的伽马报警率偏高。 | 卡死 `>= 85%`（`24h`），幽灵触发 `>= 20` 次（`24h`），车速缺失 `>= 40%`（`7d`），众数车速 `> 16 kph`，报警率 `>= 3%`（`7d`）。 |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | 摄像头 RTSP 频繁断连/宕机（过滤多通道同步重启本底）、夜间红外低照度（跨 `>= 2` 晚达 `>= 80%`）、OCR P50 置信度骤降或 WebRelay 错误突发。 | `24h` 内断连 `>= 6` 次或离线 `>= 900 s`，OCR 较 `6d` 比值 `<= 0.75`，WebRelay 错误 `>= 5` 次（`24h`）。 |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | 移动式 `RS-350`/`Kromek D5` 电池续航衰减、K-40 稳谱偏慢或失锁、K-40/FWHM 能谱漂移、RTC 时钟偏移或 GPS 失锁率 `>= 50%`。 | 续航 `< 480 min` 或 30 天衰减 `>= 30%`；`stabP95 > 300 s`；`|K-40| >= 2%`；`|RTC| > 30 s`。 |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | `<= 3 s` 内 `>= 3` 条通道关联掉线（`>= 5` 条通道或伴随网卡异常时升至 `CRITICAL`）、网卡降速或硬件收发错误（已与良性 RX 丢包分离）、NTP 漂移、货物 UFF SMB 阻塞或隧道震荡。 | 硬件网卡错误 `>= 100`（`24h`），`|NTP| > 500 ms`，UFF 延迟 `> 5000 ms`，隧道断连 `>= 6` 次（`24h`）。 |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | NVMe/USB SSD SMART 磨损或介质错误、CPU 热降频、磁盘占有率或触及 `85%` 耗尽预测、备份过期（`> 48h`）或网关 TLS 临近过期。 | SMART 磨损 `>= 80%`，磁盘占用 `>= 85%`，满盘预测 `<= 30d`，热降频 `>= 3h`（`24h`），TLS 剩余 `<= 30d`。 |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | 宿主机 UPS `replaceBattery` 故障（`CRITICAL`）、市电欠压（`< 105 V`）、反复切换至电池供电或 30 天满电续航衰减（`>= 50%` 升至 `CRITICAL`）。 | 欠压 `>= 5` 次（`30d`），电池切换 `>= 3` 次（`7d`）或 `>= 5` 次（`30d`），续航衰减 `>= 30%`（`30d`）。 |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | 控制器 `SG2` 探测器掩码减少（`MAINTENANCE`）、参数设定被改写、孤立的日间断电重启或午夜时钟偏移；自动过滤 `>= 3` 条通道的全站零点翻转。 | 全站翻转 `>= 3` 通道，时钟偏移 `15–120 min`，`7d` 内 `>= 3` 次孤立重启升级为 `MAINTENANCE`。 |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | 多年尺度（最长 `120` 个月）季节性与同比探测器稳定性：同日历月静默凌晨（当地时间 `02:00–05:00`）本底漂移、年度季节振幅过大或逐年扩大，或经同侪归一化的同比平稳小时内 1 Hz 峰值时段（当地时间 `12:00–16:00`）Fano 噪声劣化。 | 同比漂移 `>= 10%`（`18%` 为 Maintenance）；年度振幅 `> 25%`（`35%` 或 `>= 3x` 同侪为 Maintenance）或同比扩宽 `>= 8 pp`；同比峰值 Fano 增量 `>= +0.40` 且 `>= 1.60`（至少 `>= 9` 个洁净月 / `>= 2` 个同比匹配月）。 |

完整的规则数学公式、误报抑制保护、可调 `[min, max]` 边界以及自定义第 1/2 层 `ServiceLoader` SPI 模板，请参阅[预测性子系统健康开发者指南（Predictive Subsystem Health Developer Guide）](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)。OSCAR 在持续集成（CI）中通过多随机种子**蒙特卡洛泊松真值校验器（Monte Carlo Poisson Ground-Truth Verifier）**，在 24 条模拟通道与 9 类故障原型上持续验证上述内置规则（植入故障召回率 `100%`，洁净通道误报 `0` 次）。

![健康状态中的“维护问题（Maintenance Issues）”选项卡，展示批量分诊控件、已展开的“持续伽马本底漂移”卡片及其“已验证改善（Verified Improved）”徽章，以及维护前后遥测对比表](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![“全队矩阵与移动设备（Fleet Matrix & Mobile）”选项卡，展示 14 天 50 通道全队健康矩阵](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![主机、电源与规则选项卡，展示只读宿主机硬件与存储健康遥测、Windows 11 WSL 2 VHDX 活跃 ext4 与可回收冗余空间分解、Windows 维护指引横幅、HTTPS 网关证书状态以及零 SSH 主机管理控制台](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>视频指南（#37，71 秒）：预测性子系统健康分诊、维护后对比验证与全队矩阵</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### 原生 UPS 监控与实时断电告警

当宿主机配置了 UPS 监控时，**健康状态（Status of Health）**（`/health`）会通过安全的只读挂载读取宿主机发布的电源快照（零容器提权），显示实时 **UPS Power** 状态卡片。未配置 UPS 监控的部署保持 `UNCONFIGURED` 状态，在 `/health` 和顶部导航栏中**不显示任何内容**。

- **`ONLINE`（`Online (AC Power)`）：** 在 `/health` 显示简洁的摘要卡片，列出电池电量百分比、预计续航时间、负载百分比以及可展开的 **UPS telemetry & shutdown policy details**（型号、UPS 名称、驱动、输入电压、自动关机开关、电量/续航关机阈值、宿主机断电设置及最近心跳时间）。
- **活跃告警状态（`ON_BATTERY`、`LOW_BATTERY`、`SHUTTING_DOWN`、`COMMS_LOST`、`STALE`）：** 在每个 OSCAR Viewer 页面顶部展示紧凑单行的全局 **UPS Power Alert** 横幅，并高亮 `/health` 中的 **UPS Power** 卡片（若 UPS 上报过载或需更换电池，同时显示 **Overload** 或 **Replace Battery** 警告）。当宿主机遥测超过 `90 s` 未更新时，OSCAR 会将状态升级为 `STALE`（`Telemetry Stale`），同时始终保留活跃的 `SHUTTING_DOWN` 告警。
- **宿主机命令行与数据库安全受控关机：** 在部署目录执行 `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate`（Ubuntu/Linux）或 `.\oscar.bat ups configure|status|shutdown -DryRun|simulate`（Windows 11）即可配置并验证 UPS 监控。`shutdown --dry-run` / `-DryRun` 与 `simulate` 均为安全验证命令，绝不会停止容器或关闭宿主机。发生真实低电量关机时，宿主机代理先发布 `SHUTTING_DOWN`，依次停止辅助服务与网关，在 PostgreSQL 保持在线期间优雅排空 OSCAR，执行 PostgreSQL `CHECKPOINT;`，再停止 PostgreSQL、刷新磁盘缓存，并按策略关闭宿主机。脱敏后的 UPS 状态也会自动收入支持诊断包。

![健康状态中的 UPS 电源状态面板与展开的遥测详情](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![电池供电断电期间的全局 UPS 电源告警横幅](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>视频指南（#36）：配置原生 UPS 监控、断电告警与受控优雅关机</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 使用运行视图工作站

打开 `https://<oscar-host>/?view=<key>` 或 `https://<oscar-host>/view/<key>`。OSCAR 在页面跳转期间会自动保留该视图键，并将通道发现、事件列表、地图、通知、报告、报警传输以及健康状态全部限定于已分配给该视图的通道。未带限定参数的根 URL 会加载全部通道。无效的视图键以及尚未分配任何通道的有效视图键均按默认拒绝（fail closed）处理，不加载任何通道数据。

运行视图用于区分工作站呈现范围，但本身不构成安全授权边界。若需实施严格的访问控制，请务必结合 OSCAR 身份认证、角色权限与网络隔离措施。

<details class="oscar-video-guide">
  <summary>视频指南（#10，11.4 秒）：使用默认拒绝的运行视图限定工作站可见通道</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 查看通道实时视频

打开已配置摄像头的通道的**通道详情（Lane Details）**。在 OSCAR 创建可解码的 HLS 播放列表期间，面板最初会提示 **Preparing live video… waiting for a keyframe.**（当上游视频流已处于预热状态时，系统会立即从有界的关键帧对齐 GOP 缓存中起播）。对于合规摄像头，视频通常在一个关键帧间隔（1 至 2 秒）加常规网络与浏览器延迟内即可开始播放。在实时视频旁，可切换 **Show Individual Detectors**，在一张合并图表上查看全部未求和伽马探测器（`G1`–`G4+`），在第二张合并图表上查看全部未求和中子探测器（`N1`–`N4+`）；或开启 **Separate Plots (Accessibility)** 将每个探测器拆分为独立图表以支持色觉无障碍访问。

摄像头必须输出采用封闭 GOP（closed GOP）且每 1 至 2 秒发送一个 IDR/关键帧的 H.264 视频流。过长的关键帧间隔或开放式 GOP 会拖慢起播速度，甚至导致首个分片无法独立解码。

当摄像头配置了低带宽子码流时，实时播放器会显示**视频画质**选择器（**自动** / **高** / **低**）。**自动**模式可在弱蜂窝或广域网链路上于主码流与低码率子码流之间无缝自适应切换（零服务端软件转码），并在子码流不可达时自动回退至主码流。遇到短暂的蜂窝或广域网卡顿时，OSCAR 会保留最后一帧画面，并在画面上方显示非阻塞式**正在缓冲实时视频…**徽标，而非清空播放器。

报警录像遵循相同的关键帧要求。一条 `OPEN` 录像命令最多等待 5 秒，直至当前录像代次成功封装首个关键帧；来自 GOP 中段的视频包会被丢弃。极短占用的 `CLOSE` 命令会排队等待该 `OPEN` 以及必要时 OSCAR 有界的报警/保存判定完成。单摄像头命令看门狗仅在这两段等待结束、摄像头操作实际下发后才开始计时；两段等待期均不会被误判为摄像头故障。如果关键帧迟迟未到，或录像器停止/出错，OSCAR 会取消该代次录像并清除其隐藏的残缺文件，绝不将空白或无法解码的 MP4 挂接到事件上。若报警事件缺失录像，请检查摄像头的 H.264 关键帧间隔是否设为 5 秒以内。

当有界自动恢复次数耗尽时，面板会提示 **Live video could not be played.**。请检查摄像头及网络连通性，随后点击 **Retry**。重试操作会停止上次拉流尝试并发起全新连接，无需重置或重启 OSCAR、重新导入通道或删除应用状态与 Docker 数据卷。

<details class="oscar-video-guide">
  <summary>视频指南（#11，12.0 秒）：查看通道实时摄像头视频流与伽马/中子波形</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 可选自定义组件仪表盘（`/dashboards`）

在左侧导航抽屉中点击**自定义仪表盘（Custom Dashboards）**（`/dashboards`，图标为**自定义拼贴网格 `+` 图标**），即可构建可选的多组件工作区，同时让所有标准 OSCAR 页面（`/`、`/event-log`、`/event-details`、`/lane-view`、`/health`、`/map`、`/national-view`、`/report`）保持原样：

1. **起始模板与布局编辑：** 可从 **Multi-Lane Wallboard**、**Alarm & Map Overview**、**Statistics Overview**、**Dashboard** 或 **Blank dashboard** 启动自定义页面（或点击 **Add Dashboard**），然后使用 **Edit Layout** 在 `12`/`8`/`4` 列响应式网格中拖拽、缩放、配置与锁定组件。
2. **作用域隔离与 JSON 可移植性：** 布局按当前登录操作员及活跃**运行视图**分别保存。使用 **Import / Export** 可导出单页或多页 JSON 定义，或导入经校验的 `<= 512 KiB` JSON 布局（支持 **Merge 合并**或 **Replace all 全部替换**）。
3. **50 通道性能与安全护栏：** 单页强制限制最多 `<= 4` 个实时视频组件与 `<= 6` 个实时计数图表组件。**Alarm Statistics** 组件采用手动（`0 s`）或 `>= 60 s` 自动刷新（默认 `300 s`），自定义 **Alarm/Event Table** 组件的已读与勾选状态独立于主仪表盘，且全局声音报警监测在 `/dashboards` 及全部路由上持续生效。

![可选自定义组件仪表盘工作区与起始模板](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>视频指南（#32）：构建、限定作用域并导出可选自定义组件仪表盘（/dashboards）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. 国家级统计

![国家级统计总览](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

**国家级视图（National）**页面（`/national-view`，Viewer 导航中标有**互联节点网络图标**）以“每节点一行”的形式汇总所有已配置节点的数据。数据列包括：**Node ID**、**Gamma Alarms（伽马报警）**、**Neutron Alarms（中子报警）**、**Gamma-Neutron Alarms（伽马-中子报警）**、**Occupancies（占用次数）**、**Tamper（防拆）**、**Gamma Faults（伽马故障）**、**Neutron Faults（中子故障）**以及总 **Faults（故障数）**。可使用 **Columns**、**Filters** 与 **Density** 调整表格展示。

1. 选择 **All Time（全部时间）**、**Last 30 Days（最近 30 天）**、**Last 7 Days（最近 7 天）**、**Last 24 Hours（最近 24 小时）**或 **Custom Range（自定义区间）**。
2. 选择自定义区间时，需同时指定开始与结束日期时间，且结束时间不得早于开始时间。
3. 点击 **Refresh Statistics（刷新统计）**。OSCAR 会向各节点的 OSCAR 服务控制流发送统计生成指令。仅在选择 Custom Range 时下发自定义起止时间；预设范围直接使用服务端对应的存储/统计时间窗。
4. 等待统计完成并逐行核查。数值为零仅表示返回了零或缺失数值，并不能独立证明该节点可达。请排查任何节点级的刷新错误或控制流报错。

Viewer 会缓存各预设时间范围以实现快速切换，并在预设范围成功刷新后重新拉取。统计结果的准确性取决于各节点配置的统计周期、源数据保留情况、时钟与时区一致性以及网络连通性。

- **运行分析选项卡（`/national-view?tab=analytics`）：** 直接基于缓存的已结月摘要审阅长达 `120` 个月（`10` 年）的通行吞吐量、互斥报警率、精确至 3 位小数的 `99.x%` RPM 与摄像头在线率 SLA、`24×7` 班次排班热力图以及 `> 8 kph` 车速合规率（可通过第 10 节导出完整工作簿）。
- **操作员监督选项卡（`/national-view?tab=oversight`）：** 管理员及获授权的联邦服务账号通过 `GET /sensorhub/oscar/diagnostics/operator-assessment` 查看按口岸汇总的监督摘要、6 张 KPI 卡片（含**中子批量放行 / Neutron Bulk Clearances**）、按操作员统计的分诊延迟、在职与历史账号、批量研判护栏以及关注标记。
- **全队基准选项卡（`/national-view?tab=benchmark`）：** 各站点的 `/sensorhub/oscar/diagnostics/national-summary` 载荷包含归一化设备与移动固件可靠性趋势，并与离线自愿同侪 JSON 基准对比（`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`，受零 PII 隐私脱敏门禁强制保护）联动展示。

![国家级视图中的“操作员监督（Operator Oversight）”选项卡，展示按口岸监督摘要、包含“中子批量放行”在内的 6 张 KPI 卡片，以及列出在职/历史账号与关注标记的操作员评分卡](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>视频指南（#38，44 秒）：审计操作员评估、批量研判护栏与监督报告</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![国家级视图中的“运行分析（Operational Analytics）”选项卡，展示 10 年 120 个月视图、总占用数与报警率、RPM 与摄像头在线率 SLA 以及 2017-01 至 2026-12 通行量与报警率趋势图](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![国家级视图中的“全队基准（Fleet Benchmark）”选项卡，展示离线自愿同侪 JSON 上传通过零 PII 隐私脱敏门禁，并对比门式设备型号与移动设备型号及固件的每千小时可靠性](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>视频指南（#39，51.5 秒）：分析多年运行分析、在线率 SLA 与跨站点全队基准</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. 报告生成

![报告生成器及已生成的 RDS Site 报告](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

**报告生成器（Report Generator）**（`/report`，Viewer 导航中标有**柱状图图标**）在所选节点的 `reports` 对象桶中即时生成全新报告（支持 `PDF`、`CSV`、`JSON` 或 `Excel (.xlsx)`）。右侧**已生成报告（Generated Report）**窗格直接展示嵌入式 PDF 或可交互表格预览及一键下载按钮。管理员也可从此页面直接启动经隐私验证的 **Fleet Reliability Export** 快捷入口。

1. 选择**节点（Node）**。
2. 选择**报告范围（Report Scope）**：
   - **整个节点（Entire Node）**：汇总所选节点下的全部通道。
   - **运行视图（Operational View）**：将报告范围限定至所选运行视图键关联的全部通道。
   - **指定通道（Specific Lanes）**：手动勾选一条或多条具体通道（**Select All** 可一键全选/取消全选通道列表）。
3. 选择**报告类型（Report Type）**：
   - **RDS 站点报告（RDS Site Report，`RDS_SITE`）**：全站管理层 KPI 摘要、占用与报警率、自动处置分解（`EML Suppressed (9999)`、`Extended Occupancy Gamma Alarm (9998)` 与 `Operator Review Required`）、故障分解、存储容量以及各通道汇总表（无重复数据表）。
   - **通道报告（Lane Report，`LANE`）**：所选范围内的按通道运行 KPI、报警与自动处置（`9998`/`9999`）比率、故障分解及按日时间序列活动记录。
   - **事件报告（Event Report，`EVENT`）**：可选**报警与占用（Alarms and Occupancies）**、**仅报警（Alarms）**或**健康状态（State of Health）**（`Gamma High`、`Gamma Low`、`Neutron High`、`Tamper`），生成时间序列图表、数据表及 **UpSet** 共现矩阵。有数据的类别排在前列，第 18 列之后的罕见 `SNM Present` 交集归并至深红色 **`Other SNM`** 列，确保纵向 SNM 柱条之和始终精确等于 `SNM` 集合总数。
   - **研判报告（Adjudication Report，`ADJUDICATION`）**：首先展示涵盖全部所选通道的合计 **All Selected Lanes (`ALL_LANES`)** **处置（Disposition）**与**同位素结果（Isotope Results）**汇总表，随后逐一列出各所选通道的独立**处置**与**同位素结果**分节。
   - **研判明细提取（Adjudication Details Extract，`ADJUDICATION_DETAILS`）**：逐条完整的研判提交审计明细（含 `Submission Time`、`Lane`、`Username`、`Occupancy Count`、`Adjudication Code`、`Feedback`、`Secondary Inspection Status`、`Isotopes`、`Vehicle ID`、`File Paths` 与 `Occupancy ID`）。
   - **车辆事件报告（Vehicle Incident Report，`VEHICLE_INCIDENT`）**：针对归一化车辆编号（覆盖操作员研判与 OCR 识别结果中的 ISO 6346 集装箱号或车牌号，可选纳入联邦节点通行）生成的多次通行综合卷宗。整合事件 KPI、按时间顺序的通行对比（从主查到 RS-350 复检）、叠加伽马/中子曲线、EML 与 WebID 结果、保留关键帧与 OCR 裁剪图以及完整研判历史。
   - **子系统健康与维护历史报告（`SUBSYSTEM_HEALTH`）**：长期可靠性报告，汇总活跃及历史维护指标（`DIAG-...`）、各通道在线率与基线 KPI、移动能谱单元健康、宿主机/UPS 摘要、已登记维护服务标注以及**自动化维护前后对比验证**变化量与升级结论。跨 `PDF`、`CSV`、`JSON` 与 `Excel (.xlsx)` 四种格式均直接读取有界按月分片，零 DuckDB 查询。
   - **操作员评估报告（`OPERATOR_ASSESSMENT`）**：流式 4 格式监督报告（`.xlsx` 包含 `Summary`、`Operators` 与 `Bulk Batches` 工作表），汇总每位操作员的首次分诊延迟、处置分布、批量研判护栏、关注标记以及多角色首次分诊对比复研与主管复核。直接读取紧凑按月操作员汇总，零 DuckDB 打开。
   - **运行分析报告（`OPERATIONAL_ANALYTICS`）**：流式 4 格式多年运行分析报告（`.xlsx` 包含 `Site Summary`、`Trend Series`、`Lane SLA & Speed`、`24x7 Shift Heatmap` 与 `Speed Distribution` 工作表），涵盖吞吐量、互斥报警分解、精确至 3 位小数的 `99.x%` RPM 与摄像头在线率 SLA、`24×7` 班次排班热力图以及 `> 8 kph` 车速合规率（严格排除 `> 100 kph` 光电束伪影）。直接读取缓存的已结月运行摘要，零 SQL 索引增长、零 DuckDB 打开。
4. 选择**导出格式（Export Format）**：**PDF**、**CSV**、**JSON** 或 **Excel (`.xlsx`)**。
5. 选择 **Last 24 Hours**、**Last 7 Days**、**Last 30 Days**、**This Month** 或 **Custom Range**。自定义区间须同时填写开始与结束日期时间，且结束时间不得早于开始时间。
6. 点击 **Generate Report（生成报告）**，在生成完成前请保持页面开启。
7. 在右侧窗格审阅已生成的报告：
   - **PDF** 报告直接在嵌入式 PDF 查看器中渲染，支持浏览器缩放、打印与下载控件。
   - **CSV**、**JSON** 与 **Excel (`.xlsx`)** 报告呈现内联表格预览并附带 **Download** 按钮（超大规模多年导出会显示预览体积提示，而点击 **Download** 始终获取完整文件）。

### 多年导出限制与格式行为

- **完整多年导出（`CSV`、`JSON` 与 `Excel (.xlsx)`）：** 跨多年跨度（包括 10 年期 `ADJUDICATION` 与 `ADJUDICATION_DETAILS` 明细提取）将每条匹配记录直接流式写入磁盘，**零行截断**。
- **可打印 `PDF` 明细行上限（`10,000` 行）：** 为保持 PDF 文件可流畅打印与响应，PDF 明细表上限为 **`10,000` 行**。当匹配行数超过 `10,000` 时，PDF 会显示醒目提示框，引导操作员导出 **`CSV`**、**`JSON`** 或 **`Excel (.xlsx)`** 以获取完整无截断记录集。
- **多年 `Event`（`EVENT`）PDF 自动按月汇总：** 当 `EVENT` PDF 时间跨度超过多年时，OSCAR 会自动将按日序列聚合为**按月汇总**，确保趋势图与数据表简洁易读。

每次报告请求都会生成全新文件，并覆盖同节点、同类型、同格式、同时间窗的旧文件，以确保最新记录的占用与研判立即可见。报告仅反映当前仍保留的数据；已缺失或过期的源数据无法由报告生成器重建。

<details class="oscar-video-guide">
  <summary>视频指南（#16，19.6 秒）：分析国家级视图统计数据并生成多格式报告</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. 节点联邦

![节点联邦配置页面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

**服务器 / 节点（Servers / Nodes）**页面（`/servers`，Viewer 导航中标有**云朵图标**）允许单个 Viewer 同时查询多个 OSCAR/OpenSensorHub 节点。由当前浏览器地址派生的本地节点为默认节点，不可删除；远程节点支持添加、编辑或删除。

### 11.1 添加或编辑节点

1. 输入唯一的 **Name（名称）**与节点 **Address（地址）**（主机名或 IP，不要包含 `http://` 或 `https://`）。
2. 输入 **Port（端口）**（通过标准 HTTPS 网关或联邦令牌模式连接时填 `443`；直连未代理的 SensorHub HTTP 监听器时填 `8282`）。
3. 输入 **Connected Systems API Endpoint**，默认为 `/api`，系统会将其追加在固定的 SensorHub 根路径 `/sensorhub` 之后。
4. 如需使用 HTTPS/WSS/MQTTS，请启用 **Use a secure connection**。只要远程端点支持 TLS 就应启用此项，且地址须与证书名称匹配。
5. 选择 **Authentication Method（认证方式）**（或在表单顶部点击 **Use Federation Token (`oscar_fed_...`)**，或直接从 **Users & Access -> Federation Tokens** 跳转打开 `/servers?auth=bearer`）：
   - **交互式浏览器会话（Cookie / Passkey / SSO）（Interactive Browser Session）**（默认）：输入一次 **Username** 与 **Password** 以建立不透明 `HttpOnly` 会话 Cookie；认证完成后 Viewer 会立即丢弃所输入的密码。
   - **联邦服务令牌（`oscar_fed_...`）**（推荐用于无人值守的国家级视图与跨站车辆搜索联邦）：在远程节点的 **Users & Access -> Federation Tokens** 下签发可撤销的 `Viewer` 或 `Operator` 令牌，并将其粘贴到 **Federation Service Token** 字段。粘贴 `oscar_fed_...` 令牌后，表单会自动切换为“联邦令牌 + HTTPS `443`”模式，并同时认证 HTTP API 请求与实时 MQTT 流，无需共享人工账号密码。
   - **仅 Basic 节点（Basic-only node）**：仅在连接不支持会话或令牌端点的旧版 OpenSensorHub 服务器时使用；凭据仅驻留于浏览器内存中，刷新页面即失效。
6. 点击 **Add Node** 或 **Save**。OSCAR 会先测试完整的 Connected Systems 端点，并在每张已配置节点卡片上展示认证模式徽章（`Browser Session`、`Federation Token` 或 `HTTP Basic`）。不可达或认证未通过的节点不会被保存。点击 **Cancel** 放弃修改。

已保存的节点配置包含名称、网络端点、TLS/认证模式与地图元数据。系统刻意禁止将用户名和密码写入浏览器本地存储（包括重新加载旧版保存条目时）。会话 Cookie 由远程服务器托管；仅 Basic 节点的凭据在刷新后必须重新输入。

系统会拒绝重复的名称以及重复的地址/端口组合。**Edit** 用于修改节点配置；**Delete** 仅将该远程节点从当前浏览器的联邦列表中移除，不会删除远程服务器或其数据。远程节点必须按需放行当前 Viewer 的来源域（Origin）、凭据、API/对象桶路径、WebSocket/MQTT 流量以及证书信任。

### 11.2 验证联邦连通性

1. 确认目标节点已出现在 **Nodes** 列表中且无报错。
2. 打开仪表盘/事件页面，验证该节点的通道与占用记录均带有远程节点名称标识。
3. 打开国家级视图并刷新统计；每个可达的已配置节点都应呈现对应一行。
4. 针对该节点生成一份报告并打开该节点的一条事件，以全面验证 Connected Systems、控制流、对象桶与媒体访问——而不仅仅是登录成功。
5. 刷新浏览器后，确认支持会话/令牌的节点能够自动重连；对于仅 Basic 节点，请重新输入凭据。

<details class="oscar-video-guide">
  <summary>视频指南（#08，16.9 秒）：登录 OSCAR Viewer、切换界面语言与管理联邦节点</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 跨节点车辆检索、合并事件报告与集中式用户撤销

- **跨站点车辆检索与报告：** 通过 `oscar_fed_...` 联邦服务令牌接入远程站点后，**Events -> Compare Passes** 会同时跨全部可达节点关联归一化 ISO 6346 集装箱号与车牌号。在**报告生成器**中生成**车辆事件报告（`VEHICLE_INCIDENT`）**时勾选 **Include correlated passes from federated nodes**，即可导出单份 `PDF`、`CSV`、`JSON` 或 `Excel (.xlsx)` 综合卷宗，并为每次通行标注来源节点与通道。
- **即时集中式用户撤销：** 在采用 [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) 的部署中，在 Authentik（**Directory -> Users**）禁用或删除离职用户后，远程网关访问会零轮询延迟立即中止，管理员还可在 **Users & Access -> Users & Roles** 中清理缓存用户行（局域网内的本地离线 Passkey 仍保持独立）。

![跨节点车辆检索与通行比对](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![跨节点合并车辆事件报告](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![集中式 SSO 用户离职与访问撤销](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>视频指南（#20，28.4 秒）：联邦多站点节点、跨门式站点检索车辆并生成合并报告</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>视频指南（#21，24.0 秒）：引导 Authentik SSO Passkey 用户入驻并跨全层撤销权限</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. 数据保留与存储行为

OSCAR 4.5.24 (Gelato) 采用面向 10 年期、50 通道规模设计的 PostgreSQL 19.0 + PostGIS 3.7.0 与 Apache Parquet V2 分层存储架构：

- **分层 PostgreSQL 与 Parquet 存储（`PARQUET_PRIMARY`）：** `PARQUET_PRIMARY` 是 OSCAR 4.5.24 唯一的存储模式（临时培训沙盒同样运行于 `PARQUET_PRIMARY` 模式并关闭冷归档）。业务、证据及移动探测器输出先落入 30 分钟 PostgreSQL 暂存窗口，窗口关闭 5 分钟后自动归档为压缩的 Apache Parquet V2 文件——将一次写入的高频遥测数据与压缩可检索的事件归档分离（`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`）。经过精确行数与完整性校验后，已完成的暂存分区会自动删除，使 PostgreSQL 体积始终保持紧凑。对已归档事件的研判与复研会干净生效而无需重写历史 Parquet 文件；任何删除操作都会按默认拒绝原则校验归档归属、完整性及活跃法律保留。
- **直写日日志文件（Direct daily-file journal）：** 每台 RPM 驱动均将原始门式报文同步写入崩溃可恢复的二进制日志，并在每个自然日结束后发布为不可变 CSV 与 SHA-256 清单。日日志文件实时流式写入日志，不在 PostgreSQL 或 Parquet 中三重存储，而**事件详情**与**通道视图**可无缝拼接当日活跃日志与已完成历史日 CSV（支持跨午夜窗口）。已封存日志段在校验发布后保留 30 天，并支持可选的备份确认门禁（`requireBackupBeforeSealedJournalDeletion`）。数据库保留策略绝不能替代该日日志。
- **保留报警视频与 5 帧媒体：** 每段占用录像均严格绑定至其精确通道、摄像头、时间戳与录像代次；失败、非报警或残缺录像会被彻底清理，绝不误挂到其他事件。符合条件的报警视频片段异步转换为 5 张经校验的 JPEG（时序与压力默认参数见第 4.3 与 4.4 节），源 MP4 保留 24 小时回滚宽限期，30 天后裁剪辅助帧并继续保留中心关键帧（`frame-03.jpg`）。存储压力清理仅移除完整的符合条件媒体集，绝不删除日日志文件、报告、研判记录、法律保留或 Parquet 归档。
- **预测性子系统健康、操作员与运行汇总（`<stateDir>/subsystem-health/`）：** 有界 `O(1)` 逐小时汇总、缓存的已结月运行分析摘要（`operational-analytics-cache.v1.json.gz`）、紧凑按月操作员评估汇总、维护服务标注及指标确认状态均以原子 JSON 文件和压缩按月 NDJSON 分片（`YYYY-MM.ndjson.gz`）持久化存储，交互式界面与报告请求零 SQL 索引增长、零数据库架构迁移、零 DuckDB 打开。
- **备份、升级与受控关机：** OSCAR 托管备份默认关闭；需要 OSCAR 托管恢复快照的站点可在专用绝对备份路径上启用 `single` 模式（并将加密密钥独立妥善保管）。请仅使用发布版启动脚本执行维护操作（`archive status`、`archive verify`、法律保留、便携导出、令牌化清理及 `single` 模式 `backup`/`backup-verify`），切勿手动删除已编目文件。4.0 之前的试点站点需执行全新 `oscar init`，而所有 `4.0.x -> 4.x -> 5.x` 版本均支持带自动回滚保护的就地平滑升级。执行 `stop` 和 `restart` 时务必使用发布版启动脚本（切勿直接使用无序的 `docker compose stop`/`restart`），以确保网关先停、PostgreSQL 保持在线期间 OSCAR 完成排空、PostgreSQL 最后停止；原生 UPS 受控关机遵循相同的有序排空流程并追加显式 PostgreSQL `CHECKPOINT;`。
- **规模安全的对象桶列表查询：** 对象桶存储强制执行有界游标分页并输出大小与截断响应头（`X-OSCAR-Truncated`、`X-OSCAR-Object-Size`），对高基数对象桶（`videos`、`dailyfiles`、`ocr`）的无限定全桶列举直接返回 HTTP `400`，确保多年归档绝不会耗尽服务器内存。

在更改保留周期、数据库选择、存储路径、备份模式或 **Delete Data on Lane Removal** 之前，请先确认站点的证据保全、隐私合规、法律保留、灾备恢复与记录销毁要求。安装包内 `documentation/` 目录下的存储指南为权威运维手册。

<details class="oscar-video-guide">
  <summary>视频指南（#01，11.2 秒）：初始化 OSCAR 部署、管理员凭据与 TLS 证书</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>视频指南（#02，12.8 秒）：在洁净发布目录中升级 OSCAR</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>视频指南（#03，11.4 秒）：校验 Parquet 冷层归档与单快照备份</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

打开 **USB 备份（USB Backups）**（`/usb-backups`，图标为**USB 三叉戟图标**）可检查持续与按需 USB NVMe 备份盘并触发安全现场弹出。打开**运行时扩展（Runtime Extensions）**（`/extensions`，图标为**拼图块图标**）可热替换 OCR 识别包、**地图**（`/map`，**地图图钉图标**）上的离线区域 `.pmtiles` 底图、货物 NII 共享以及升级安全的**预测性维护** `.json` 规则包或 `.jar`/`.zip` SPI 插件。管理员还可在浏览器端**可视化 20 项规则阈值编辑器**（`/extensions?tab=diagnostics`，持久化保存于 `/var/lib/oscar/extensions/diagnostics/` 并支持一键 **Reset to Shipped Default**）中直接微调全部 20 项内置规则。

**零 SSH 主机管理（`/health?tab=infrastructure` 与 `/sensorhub/oscar/host-admin/*`）：** 启用独立的宿主机代理（Ubuntu 24.04/26.04 LTS 上为 `oscar-host-admin.sh`，Windows 11 + WSL 2 上为 `oscar-host-admin.ps1`）后，管理员可直接从 **Status of Health -> Host, Power & Rules** 执行 **19 项严格白名单宿主机操作**，无需 SSH 且容器内**零 `docker.sock` 权限**。受支持操作涵盖 UPS 策略与预演（`ups-status`、`ups-configure`、`ups-disable`、`ups-dry-run`）、TLS 根 CA 下载与 SAN 刷新（`tls-refresh`）、归档校验与法律保留（`archive-status`、`archive-verify`、`archive-hold-list`、`archive-hold-create`、`archive-hold-release`），以及宿主机就绪检查（`host-check`）、宿主机健康刷新（`host-health-refresh`）、脱敏容器日志（`container-logs`）、只读传感器局域网设备发现（`discover-devices`）、零信任中心注册（`remote-access-status`、`remote-access-enroll`，含临时 `0600` 密钥隔离）和 CAS RPM 代理生命周期控制（`rpm-proxy-status`、`rpm-proxy-restart`、`rpm-proxy-stop`）。在 Ubuntu Linux 宿主机上，`/health?tab=infrastructure` 还会显示 `/boot` 可用空间、待安装的 Ubuntu 与 Docker CE 安全更新、重启需求、APT 缓存时效及 Ubuntu LTS 生命周期截止日期，并提供仅限 Linux 的 `os-patch-check`、可取消等待空闲的 `os-patch-apply`（需输入 `PATCH` 确认并具备 LUKS2/TPM2 保护）和 `os-patch-export-manifest` 操作，由 `sudo bash oscar.sh os-patch` 驱动（支持离线站点的 GPG 签名补丁包）。破坏性与初始引导操作按设计严格仅限宿主机 CLI 执行。

![持续与按需 USB NVMe 备份管理器](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>视频指南（#24，16.7 秒）：管理持续与按需 USB NVMe 备份并执行安全现场弹出</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![可插拔运行时扩展与区域扩展包中心](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![地图视图中的物理隔离离线 PMTiles 区域底图](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>视频指南（#25，20.7 秒）：热替换可插拔 OCR 识别包与物理隔离区域 .pmtiles 底图</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![运行时扩展下的可视化预测性维护规则与阈值编辑器，展示全部 20 条内置规则、单规则启停开关及带上下限约束的参数输入框](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![健康状态中的零 SSH 主机管理控制台，展示已连接桥接徽章、容器内零 docker.sock 指示器、包含 Windows 压缩 WSL 虚拟磁盘控件在内的全部六大白名单宿主机管理分区以及近期主机管理任务列表](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![零 SSH 宿主机管理控制台中的 Ubuntu 宿主系统与 Docker 安全补丁区域，显示 /boot 可用空间、待安装安全更新、Docker 锁定状态、LTS 截止日期、检查更新、导出离线清单、应用更新与脱敏容器日志](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>视频指南（#40，68.5 秒）：可视化微调预测性维护规则并执行零 SSH 主机管理</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Windows 11 专用管理员 OSCAR 维护工具图形界面，展示无共享密码的多管理员 S4U 代理委派、实时 OSCAR-Linux 来宾状态与非稀疏 VHDX 冗余空间汇总、带取消等待按钮的 WAITING_FOR_BACKUP 横幅、全部八项引导式维护按钮及实时控制台输出](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>视频指南（#23，53 秒）：配置 Windows 11 WSL 2 宿主机、运行图形维护工具并合理规划 100% OCR 规模</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>视频指南（#26，15.6 秒）：场外预装 Ubuntu 24.04 并平稳切换至物理隔离门式监测子网</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 货物非侵入式检查（WCO UFF 2.0 与 3.0）共享与 16 位 X 光射线图像审查

货物 UFF 共享集成出厂**默认禁用**（`enabled = false`），因此独立 RPM 门式站点不会出现多余界面控件、后台任务或网络轮询。即使关闭共享集成，操作员仍可随时在**二次查验（Secondary Inspection）**中通过 **Upload Files** 按需审查本地 `.uff` 文件（最大 `200 MB`，自动提取内嵌 `.n42` 能谱供 WebID 分析，并自动填入未手动编辑的 **Vehicle ID** 字段）。

对于与货物 X 光 NII 扫描设备（`UFF 2.0` 或 `UFF 3.0.0`）协同作业的口岸：

- **只读 SMB 共享配置：** 打开**运行时扩展（Runtime Extensions）**（`/extensions`，**拼图块图标**）**-> Cargo NII (WCO UFF)**，输入只读 SMBv2/SMBv3 共享路径（例如 `\\nas.port.local\oscar-uff`；凭据静态加密存储并在支持包中自动脱敏），点击 **Test Connection**，随后点击 **Save & Apply**。
- **异步最新优先分片索引：** 共享目录发现与刷新在后台异步运行且不阻塞界面，在大型口岸 NAS 共享上采用**最新优先**遍历策略（默认上限 `500,000` 个文件，可通过 `OSCAR_UFF_MAX_INDEXED_FILES` 配置为 `1`–`2,000,000`，同时在内存中热缓存最多 `50,000` 条最新摘要）。OSCAR 持久化保存带集装箱号索引的按月分片文件，确保跨越多年历史共享时检索依然迅捷。
- **操作员截断警告横幅：** 若共享目录中的 `.uff` 归档数量超出配置上限，OSCAR 会在 **Runtime Extensions -> Cargo NII (WCO UFF)** 与 **Cargo UFF Share Browser** 中同步展示清晰的警告横幅，显示已索引数与发现总数，提醒操作员超出上限的早期扫描未纳入索引。
- **关联检索、16 位 X 光审阅与零下载关联：** 操作员可按集装箱号或车牌自动关联扫描记录（支持 **1 字符模糊 OCR 匹配** `OCR ±1`）、按扫描通道与报警时间窗浏览（**Browse Cargo UFF**），或将 UFF UUID / `.uff` 路径粘贴到**事件（`/event-log`）**中检索未标注的 **Tier-1** 扫描。内置查看器呈现 16 位 TIFF 射线图像，叠加与 RPM 伽马/中子曲线对齐的 **HEMD** 物质等效原子序数（`Z_eff`）色彩带，并可在不从 NAS 下载大型归档的前提下将扫描直接关联至研判记录。

![运行时扩展中的货物 NII 只读 SMB 共享配置](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![货物 UFF 共享浏览器与 1 字符模糊 OCR 关联](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![16 位货物 X 光射线图像、HEMD 物质叠加层与 RPM 辐射曲线对齐](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>视频指南（#27，24.5 秒）：连接货物 UFF SMB 共享、按 UUID 检索并审查 16 位 X 光射线图像</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. 验证清单

### 证书与访问控制

- [ ] 浏览器打开正确的 OSCAR 主机名且无任何证书安全警告。
- [ ] 受信任的证书指纹与管理员提供的指纹完全一致。
- [ ] 管理员账号可正常登录；生产环境不存在共享或默认密码。
- [ ] 语言切换后，界面控件与内置帮助手册均正确切换至对应译本。

### OSCAR 服务模块

- [ ] Node ID 唯一且长期稳定。
- [ ] Database ID、WebID 根 URL、统计间隔与 Auto Start 符合站点策略。
- [ ] 启用清理前已逐项复核视频保留与存储压力保留参数。
- [ ] 使用了全新的 OSCAR 4.5.24 数据库/配置或经批准的 4.x 就地升级；归档状态与完整性校验全部通过。
- [ ] 已记录备份模式：禁用模式不生成 OSCAR 托管备份；若启用 `single` 模式，其当前快照校验通过、外部加密密钥已独立托管，且隔离恢复演练已通过。
- [ ] 抽检通道正常发布基于日志的每日 CSV 与清单；新保留事件正常显示 5 张 JPEG，历史遗留事件视频仍可播放。
- [ ] Bucket Storage Service 与 OSCAR Service Module 均处于 Started 状态。

### 站点平面图

- [ ] 图像正北朝上、裁剪紧凑且为 PNG/JPG/JPEG 格式。
- [ ] 左下与右上边界坐标有效、顺序正确且均不为零。
- [ ] 上传提示成功；已点击 Save & Apply；全局 Save 已确认 Yes 并出现保存成功通知。
- [ ] Viewer 初始视口与平面图边界一致；底图对齐及通道标记位置准确。

### 通道与设备

- [ ] 每条通道名称不超过 12 个字符，且每个 Unique ID 全局唯一。
- [ ] RPM 类型、主机、端口及厂商专属选项与实际设备完全一致。
- [ ] 每台摄像头的类型、主机/端口、凭据、路径/编码及缓冲区设置正确。
- [ ] 预期子模块均已创建并进入 Started 状态；单条通道的硬件故障不会阻塞其他通道验证。
- [ ] 导入或手动配置后已点击全局 Save 并确认 Yes，且出现了保存成功通知。

### OSCAR Viewer

- [ ] 通道状态与地图标记实时更新。
- [ ] 测试占用事件正常显示且数值合理。
- [ ] 实时视频与录像均可正常加载，刷新浏览器后依然正常。
- [ ] 事件详情打开无客户端脚本异常。
- [ ] 能够依据站点规程完成一次受控测试研判的审核与提交。
- [ ] 已验证嵌套 AND/OR 事件筛选、全结果集批量选择、受控批量研判、国家级统计刷新以及各类必需报告生成。
- [ ] 受控报警二维码可正常导出、在接收设备扫描/导入、通过完整性校验并重绘合理的伽马/中子曲线。
- [ ] **健康状态（Status of Health）**列出全部预期通道；RPM 与摄像头正确显示 Online/Offline/Waiting，故障正确显示 Fault/Clear/Unknown，且经批准的伽马、中子、防拆与 1 分钟超长占用测试均产生预期状态。
- [ ] **健康状态**正常渲染**子系统健康**控制台、**全队健康矩阵**、维护前后对比验证徽章以及**评估规则与诊断顾问**；如已配置，**宿主机硬件与存储健康**（`oscar host-health status`）上报新鲜遥测，且 `SUBSYSTEM_HEALTH`、`OPERATOR_ASSESSMENT` 与 `OPERATIONAL_ANALYTICS` 报告导出成功。
- [ ] 在 **Runtime Extensions -> Predictive Maintenance**（`/extensions?tab=diagnostics`）中，可视化 20 项规则阈值编辑器完整列出全部 20 条规则；若已启用，零 SSH 主机管理桥接上报新鲜心跳。
- [ ] 未限定视图 URL 显示全部通道，每个经批准的 `?view=<key>` 或 `/view/<key>` URL 在仪表盘、事件、报告、报警传输与健康状态中均仅显示其分配通道。
- [ ] 刷新浏览器后已重新核查每个联邦节点，且浏览器本地存储中未留存任何账号密码。

### 引导式演练复习模式（`:443`）与临时实操培训沙盒（`:8444`）

- **只读复习模式（`:443`）：** 任何已登录用户均可点击生产控制台顶栏的**引导式演练（Guided Walkthrough）**（**学士帽图标**，或位于**帮助 `?`** 的**圆圈问号 `?` 图标**内），在不制造虚假报警、不改动生产数据的前提下进行学习复习。内置 `en`、`es`、`fr`、`el` 四语言共 **23 门按角色划分的课程**（含通俗术语表、常见误区、角色指南与进度条）、全部 **40 部内置离线 `1080p` `30 fps` 视频指南**（字幕自动随语言切换）、带标注截图，以及一键 **Highlight Icon** 按钮（可在屏幕上聚光指示**健康状态**或任意控制台工具）。
- **启动实操培训沙盒（`oscar-sandbox`，`:8444`）：** 在接触真实传感器前，可安全演练注入报警、上传样本文件或编辑通道。在 Ubuntu 上启用 `sudo bash oscar.sh sandbox enable-ui-bridge` 后可从**引导式演练** / **帮助（`?`）**一键启动，或通过 CLI 启动（任何已登录用户均可启动；提前执行 `stop`/`reset` 需要**管理员**权限）：
  - **Ubuntu Server 24.04 / 26.04 LTS：** `sudo bash oscar.sh sandbox start`（停止并彻底清除数据：`sudo bash oscar.sh sandbox stop`）。
  - **Windows 11 + WSL 2：** `.\oscar.bat sandbox start`（停止并彻底清除数据：`.\oscar.bat sandbox stop`）。
- **完全隔离与内置模拟设备：** 沙盒复用已安装的 OSCAR 镜像运行于 `https://<host>:8444`，采用一次性数据卷、单向只读凭据/Passkey 复制（沙盒内修改绝不回写 `:443`）、启动前校验 `>= 3.5 GiB` 可用内存、以关闭冷归档的 `PARQUET_PRIMARY` 模式运行、`120 min`（2 小时）到期自动关闭并彻底清空，并为每份导出文件加盖 `TRAINING SANDBOX — NON-OPERATIONAL` 水印。
- **23 门引导实验与结业证书：** 内置模拟 Rapiscan RPM、RS-350 背包、RTSP 集装箱摄像头与 `WebRelay-Quad` 继电器驱动 **23 门引导实验**（`8` 门操作员/观察员课程、`6` 门主管/分析师课程（含预测性子系统健康与批量维护分诊）及 `9` 门管理员课程——覆盖报警处置、`Code 9999`/`9998`、自定义仪表盘、EML/OCR/代理、WebRelay、移动探测器、USB 备份、系统更新发布渠道及分屏 `/admin/`）。在自动关机倒计时结束前，可下载 1 页 PDF 结业记录。
- **共享 `:8444` 会话在线提醒与多租户 OSCAR 学院（Multi-Tenant OSCAR Academy）：** 当多名学员同时打开共享 `:8444` 培训沙盒时，纯内存会话在线指示器（`POST /sensorhub/oscar/sandbox/presence`，零数据库/磁盘写入）会在注入报警或重置共享状态前提醒学员。针对专用多人教室或远程教学，管理员还可选部署 **Multi-Tenant OSCAR Academy**（`sudo bash oscar-academy.sh`），按需为每位学员动态分配相互隔离的临时沙盒。

![实操培训沙盒教练与操作员实验界面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![分屏 Admin Console (`/admin/`) 与培训教练界面](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>视频指南（#28）：在临时实操培训沙盒与引导学院（:8444）中安全演练</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 免登录 GitHub 与离线系统更新及裸机自动安装 USB 制作工具

管理员可直接从 **OSCAR Viewer -> Users & Access (`/users?tab=update`) -> System Update**（或在 Ubuntu 24.04 / 26.04 LTS 上执行 `sudo bash oscar.sh update check|apply`、在 Windows 11 上执行 `.\oscar.bat update check|apply`）更新 OSCAR，**全程无需 GitHub 登录账号或令牌**：

- **发布渠道（Release Channels）：** OSCAR 默认跟踪 **`Production (Stable — Latest)`**。评估或测试站点可在同一面板中（或通过 `--channel dev` / `update channel dev`）选择加入 **`Development (Pre-release — Opt-in)`**，待正式稳定版发布后再平滑切回生产渠道。
- **签名校验解压与自动回滚：** OSCAR 在解压至全新同级目录前会先校验下载签名与 SHA-256 校验和，完整保留 `.env`、`secrets/`、`tls/` 与所有数据卷；若启动健康检查未通过，系统会自动回滚。
- **物理隔离离线更新：** 无互联网连接的站点可在同一 **System Update** 面板中直接上传 `oscar-<version>.zip` 离线包完成升级。

![免登录 GitHub 与离线系统更新面板](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>视频指南（#30）：无需 GitHub 登录在界面中更新 OSCAR（GitHub 与离线 .zip）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

对于新建生产部署，原生跨平台 **11 语言 OSCAR Installer & Imager** 与 **Ubuntu 26.04 / 24.04 LTS 裸机自动安装 USB** 是**首选且推荐的部署方式**（同时支持 `oscar.sh`、Windows 11 + WSL 2 `oscar.bat` 与 macOS Lima 虚拟机）。下载原生桌面应用 **OSCAR Installer & Imager**（Windows 11 为 `.exe`，macOS 为 `.dmg`，Ubuntu Linux 为 `.deb` / `.AppImage`），或使用内置静态 Go CLI（`oscar-ctl image` / `oscar.sh create-autoinstall-usb`）：

- **11 语言最小权限原生引导安装（`server`、`desktop` 或 `local`）：** 界面以**最小权限模式**非特权运行并支持全部 11 种 OSCAR 语言（含阿拉伯语/乌尔都语 RTL），可选择**专用服务器 USB**（`server`，默认）、**独立桌面工作站 USB**（`desktop`，内置非特权 `oscarop` 账户与自动信任 TLS 的 Firefox）或**在本机安装 OSCAR**（`local`）。联网主机通过 **Ed25519 签名的 `imager-manifest.json`** 实时跟踪 OSCAR 版本与官方 Ubuntu LTS ISO，并在单次系统提权调用已签名的 `oscar-ctl` 之前完成 `SHA-256` 校验（也支持离线本地文件或 `oscar-ctl image` / `oscar.sh create-autoinstall-usb`），同时自动隐藏并保护内部系统盘和 `OSCAR_BACKUP` 磁盘。
- **零接触首次启动、无头设备控制台与自愈故障诊断：** 可预先配置 SHA-512 Linux 密码、可选 LUKS2 全盘加密、`--require-sudo-password`、`--ssh-keys-only`、内存 PBKDF2 哈希的 OSCAR `admin` 密码（`14+` 位，U 盘零明文）、`lanes.csv` 与 `-AutoInitOscar` / `--auto-init-oscar`。专用服务器在 `tty1` 显示实时**设备控制台**（部署进度、`https://<IP>/`、二维码、`[L]` 实时切换语言/键盘及 PAM 认证管理菜单）；若遇到 Intel VMD 等 BIOS/硬件故障，将自动在 `OSCAR_MEDIA` 保存脱敏诊断包 `oscar-install-failure-<timestamp>.zip`。
- **11 语言交互式离线交接指南 HTML 与双页技术交接 PDF：** U 盘 `OSCAR_MEDIA` 中附带零敏感信息的 `OSCAR-Handover-Guide.html` 供不同国家的技术人员离线切换语言查阅，而含凭证的本地副本与可打印双页**技术交接单 PDF**（第 1 页凭证，第 2 页安全 BIOS 检查清单与排错表）仅以所有者只读权限保存在制作工作站本地。

- **可选 Wi-Fi（实验台及无显示器预配置，`oscar.sh configure-wifi`）：** 在引导安装程序第 3 步展开可选 Wi-Fi 字段（默认 `wpa2-psk` 仅向 `OSCAR_MEDIA/seed/wifi.env` 写入 PBKDF2 哈希 `WIFI_PSK`，绝不写入明文密码），或在存在无线网卡时在设备控制台按 `[W]`。有线以太网（跃点数 `100`）始终优先于 Wi-Fi（跃点数 `600`），离线启动永不阻塞（`optional: true`），现场交付前可通过 `sudo bash oscar.sh configure-wifi --disable` 彻底移除 Wi-Fi。

![原生 11 语言 OSCAR Installer & Imager（最小权限本机安装与裸机自动安装 USB）](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>视频指南（#31）：本机部署 OSCAR 或制作裸机自动安装 U 盘（11 语言原生 OSCAR Installer &amp; Imager）</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. 故障排查

| 故障现象 | 排查要点与处理措施 |
| --- | --- |
| 导入证书后浏览器依然报安全警告 | 核对主机名/SAN 是否匹配、证书是否在有效期内、信任存储区与当前用户/本地计算机范围是否正确，随后彻底关闭并重启浏览器。绝不可绕过指纹不匹配的警告。 |
| 上传站点平面图提示边界无效 | 确认两组边界对象均已添加并填妥全部四个有限坐标值；确认经纬度在合法区间内，且左下角坐标严格小于右上角坐标。 |
| 平面图上传成功但地图不显示 | 请依次点击 Save & Apply 与全局 Save，确认 OSCAR Service 与 Bucket Storage 均处于 Started 状态，刷新 Viewer，并核实上传的对象仍存在于对象桶中。 |
| 站点平面图显示过小 | 重新截取范围更紧凑的矩形图像并填入精确图像角点坐标。默认地图视口范围完全依据这些边界计算。 |
| 通道标记未出现在地图上 | 确认该通道已填写 Fixed Location、经纬度已保存，且坐标落在平面图边界之内。仅绘制在源图里的图钉并非 OSCAR 可交互标记。 |
| OSM 瓦片返回 403 或被拦截 | 切勿违反瓦片使用政策将生产流量直连志愿维护的 OSM 公共瓦片服务器。请使用部署批准的 OSM 提供商/代理，或在修复瓦片服务配置期间改选 Esri 底图。 |
| CSV 文件被拒绝 | 逐项核对精确表头与列顺序、每组 6 列且编号连续递增的摄像头列、每行单元格数量一致、数值字段合法及纯未加引号空单元格；删除字段值中含有的逗号。 |
| CSV 提示上传成功但某条通道缺失 | 检查是否与已加载通道存在相同 UniqueID、名称是否超过 12 个字符、设备子模块初始化是否报错，以及异步加载是否已经完成。 |
| CSV 上传并重启后 **Sensors** 变空 | 上传仅在内存中创建了模块，尚未持久化写入完整配置。必要时重新上传，等待全部通道及子模块出现，点击全局 **Save**，再重启 OSCAR 并复查 **Sensors**。若 OSCAR 4.5.24 节点仍丢失通道，请检查 OSCAR 日志并确认 `/var/lib/oscar/config.json` 对所有者可写。 |
| 限定运行视图为空或拒绝该视图键 | 确认对应通道的 **Operational View Keys** 包含完全一致的小写键名，执行应用与全局保存，必要时重启通道，并使用 `?view=<key>` 或 `/view/<key>` 访问。留空的通道永不匹配任何限定视图。 |
| RPM 无法启动 | 检查主机网络可达性、精确 TCP 端口、防火墙规则、Aspect 地址扫描范围及设备在线状态。请查看子驱动模块的状态与报错，而非仅看父级通道。 |
| 摄像头无法启动 | 检查 RTSP 连通性与凭据，确认主机未带 `rtsp://`、自定义端口只写了一次、Axis 编码或 Custom 路径正确，并从 OSCAR 宿主机测试生成的 RTSP 端点。 |
| 初始可播放视频，但刷新页面后无法播放 | 确认摄像头子模块及 HLS 输出仍处于 Started 状态，并检查服务端与浏览器日志。刷新页面绝不应需要重建通道。 |
| 事件详情没有媒体内容 | 确认该事件所属通道可用、对应时间段所需数据流存在、保留视频未被过度删除/抽帧，且当前用户具备访问权限。 |
| 健康状态缺失通道/设备，或连接显示 Waiting/Offline | 确认该通道位于当前视图内、通道与设备子模块均已运行，且 RPM 或 FFmpeg 摄像头正在发布连接状态。Waiting 属于连接遥测状态，表示尚未收到可用连接值；在测试连通性并核查子模块日志前切勿视为健康。 |
| UPS 电源告警显示 Telemetry Stale 或 Comms Lost | 在 OSCAR 宿主机运行 `sudo bash oscar.sh ups status`（Ubuntu/Linux）或 `.\oscar.bat ups status`（Windows 11），检查 UPS 连接线/驱动（NUT、`apcupsd`、sysfs 或 Windows 电池代理），确认宿主机遥测在 `90 s` 内刷新。可使用 `ups shutdown --dry-run` / `-DryRun` 或 `ups simulate` 在不关机的前提下安全测试告警。 |
| 宿主机硬件与存储健康面板无数据或遥测陈旧 | 在 OSCAR 宿主机运行 `sudo bash oscar.sh host-health status`（Ubuntu/Linux）或 `.\oscar.bat host-health status`（Windows 11）。执行 `host-health install`（或 `host-health snapshot`），确认只读挂载将 `/run/oscar-host-health/status.json` 正确映射至 OSCAR 容器。 |
| 零 SSH 主机管理报告不可用或心跳过期 | 确认独立宿主机代理（Ubuntu 上的 `oscar-host-admin.sh` 或 Windows 11 上的 `oscar-host-admin.ps1`）正在运行，且在 `90 s` 内持续更新 `/var/lib/oscar/.moduledata/host-admin-control/status.json`。破坏性与引导命令按设计仅限宿主机 CLI。 |
| 离线全队基准对比以 HTTP `422` 拒绝导出包 | 强制隐私验证门禁拦截了包含 IP 地址、主机名、GPS 坐标、媒体路径或未脱敏自由文本的导出文件。请通过 OSCAR 内置的 **Fleet Reliability Export** 重新生成后再试。 |
| 已延后或忽略的维护指标重新出现，或回填仍在索引中 | 当严重等级升级或故障率翻倍（`>= 2.0x` 已确认基线）时，智能重触发会按设计自动重新激活指标。多年回填期间，最近 90 天诊断结果会优先加载，更早的 Parquet 月份按最新优先在后台索引；管理员可在 `/health` 点击 **Pause**、**Resume** 或 **Rebuild Historical Rollups**。 |
| 某项故障或防拆状态显示为 Unknown | 确认其数据流存在且最新观测可读。当前版 Rapiscan 驱动每次建立 RPM 连接时都会发布一条 Clear 防拆基线；请确认子驱动已完成重连且该基线观测可读。之后的硬件 `TT` 仍必须将状态切换为 Fault。 |
| 超长占用未显示 | 确认 Lane System 正常发布 `occupancyStatus`、RPM 日日志/状态输入正常上报进出信号，核对 Admin Console (`/admin/`) 中的 **Extended Occupancy Threshold (min)**（`extendedOccupancyThresholdMinutes`，1–1440 分钟）及当前浏览器中的 1–1440 分钟阈值，并等待稳定持续占用时长超过阈值。 |
| 批量研判部分失败 | 保持失败行处于勾选状态，排查对应通道/节点连通性与研判控制流后点击 **Retry failed**。已成功的行不会被重复提交。 |
| 单条研判提交失败 | 确认已选择研判代码、通道/节点可达、研判控制流存在且所有证据文件均已完成上传。在确认原始请求结果之前，请勿盲目反复重复提交。 |
| WebID 控件没有 DRF 或返回结果 | 确认可访问已配置的 Sandia Full Spectrum 服务，已选择 DRF 及前景/本底类型，并检查返回的告警/错误列。最终人工研判仍由操作员负责。 |
| 国家级统计某节点全零或缺失 | 刷新目标时间区间，确认该节点的 OSCAR 统计控制流与保留数据正常，并修复该节点的认证或网络连通性。 |
| 报告无法生成，或 PDF 明细行数被截断 | 确认已选择节点、范围、报告类型、导出格式（`PDF`、`CSV`、`JSON` 或 `XLSX`）、时间范围以及必需的通道/视图/事件类型，核实开始时间早于结束时间，再排查节点报告控制流与 `reports` 对象桶。若 `PDF` 明细表显示 `10,000` 行上限提示，请改用 `CSV`、`JSON` 或 `Excel (.xlsx)` 导出以获取全部无截断记录。 |
| 货物 UFF 显示索引截断警告横幅 | 所连共享目录中的 `.uff` 归档数量超过了配置上限（默认 `500,000`，最新优先）。请缩小配置的子目录范围、将陈旧扫描移出活跃共享，或调高 `OSCAR_UFF_MAX_INDEXED_FILES`（`1`–`2,000,000`）并刷新。 |
| 刷新页面后联邦节点消失或请求被拒绝 | 会话模式节点需要有效的远程 Cookie；仅 Basic 节点的凭据按安全设计仅驻留内存，刷新后须重新输入。请同时核查 TLS、CORS、路径、端口与远程权限。 |
| 无法生成报警二维码 | 确认事件所属通道可用，且其伽马或中子数据流在该事件时间窗内仍保留观测数据。过大的可选元数据可能超出单张二维码容量，此时请改用可下载的报警文件。 |
| 报警二维码无法扫描或导入 | 调高屏幕亮度或以原始尺寸使用下载的 PNG 图片；也可直接导入 `.oscar-alarm.json` 文件。若提示完整性校验失败，说明数据包不完整或已被篡改，请重新导出而切勿跳过校验。 |
| 重启后配置修改丢失 | 请务必先应用模块表单（Save & Apply），再点击管理界面顶栏的全局 Save、确认 Yes，并等待出现保存成功通知后再重启。 |

收集技术支持排障资料时，请导出已自动脱敏的支持诊断包（`.zip`）：
- **从 OSCAR Viewer 导出（界面可访问时）：** 点击顶部导航栏的**帮助（`?`）**（图标为**圆圈问号 `?` 图标**，内含面向**健康状态**及各控制台页面/工具的一键 **Highlight Icon** 按钮），然后点击 **Export Support Bundle**（亦可在 **Troubleshooting & FAQ** 下找到）。OSCAR 会打包近期浏览器警告/错误、失败或慢 API 请求、模块/通道状态、JVM 与存储摘要、脱敏配置以及滚动服务端日志（`oscar-support-<UTC>.zip`）；若服务端不可达，则自动下载纯客户端支持包（`oscar-client-support-<UTC>.zip`）。
- **从宿主机服务器 CLI 导出（OSCAR 降级或无法启动时）：** 在 Ubuntu 运行 `sudo bash oscar.sh support-bundle`，或在 Windows 运行 `.\oscar.bat support-bundle`（可选 `--tail`/`-Tail` 与 `--output`/`-Destination`），采集宿主机/Docker 状态、容器日志、TLS 证书元数据及只读 `oscar_oscar_state` 日志与配置，生成 `oscar-host-support-<UTC>.zip`。密码、令牌、会话 Cookie、电子邮箱、`secrets/*` 以及 TLS 私钥（`tls/server.key`）均会自动脱敏或排除；对外发送任何诊断包前仍请遵循站点安全审核规程。

![操作员快速指南与脱敏支持诊断包导出](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>视频指南（#18，10.9 秒）：使用操作员快速指南（?）并导出脱敏支持诊断包</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. 相关文档

- [OSCAR 操作视频指南库（OSCAR how-to video guides）](https://github.com/ORNL/oscar-video-guides)
- [OSCAR 视频指南索引（OSCAR video-guides index）](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [OSCAR 发布版快速入门（OSCAR release Quick Start）](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [OSCAR 部署指南（OSCAR Deployment Guide）](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Ubuntu 场外预装与物理隔离配置指南（Ubuntu Off-Site Staging & Air-Gapped Setup Guide）](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [持续与按需 USB NVMe 备份指南（Continual & Occasional USB NVMe Backup Guide）](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [可插拔运行时扩展与离线地图指南（Pluggable Runtime Extensions & Offline Maps Guide）](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [货物非侵入式检查（WCO UFF 2.0 与 3.0）指南（Cargo Non-Intrusive Inspection Guide）](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [实操培训沙盒与引导学院指南（Hands-On Training Sandbox & Guided Academy Guide）](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [多租户 OSCAR 学院指南（Multi-Tenant OSCAR Academy Guide）](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [运行视图与可选自定义组件仪表盘（`/dashboards`）（Operational Views & Opt-In Custom Widget Dashboards）](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [辐射探测器与移动探测器系统指南（Radiation Detector & Mobile Detector System Guide）](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [按通道物理 RPM 声光报警（`WebRelay-Quad`）指南（Per-Lane Physical RPM Lights & Sound Guide）](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [原生 UPS 监控与受控关机指南（Native UPS Monitoring & Controlled Shutdown Guide）](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [健康状态与预测性子系统健康指南（Status of Health & Predictive Subsystem Health Guide）](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [预测性子系统健康开发者指南（Predictive Subsystem Health Developer Guide）](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [预测性子系统健康架构规范（Predictive Subsystem Health Architecture Specification）](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [并行 CAS Rapiscan RPM 边缘代理（`oscar-rpm-proxy`）指南（Side-by-Side CAS Rapiscan RPM Edge Proxy Guide）](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [OSCAR 翻译系统指南（OSCAR translation-system guide）](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Lane System 模块（Lane System module）](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [OSCAR Service 模块（OSCAR Service module）](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

文档基线：OSCAR 4.5.24 (Gelato) 源码行为，审核日期 2026-12-06。若后续版本更改字段或工作流，请同步更新英文规范手册及所有多语言译本。
