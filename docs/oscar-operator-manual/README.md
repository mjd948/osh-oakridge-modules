# OSCAR operator-manual assets

The localized OSCAR 4.6.1 administrator and operator manuals (`OSCAR 4.6.1 (Empanada)`) are loaded directly by the unified Next.js Admin Console (`/admin/`) from the OSCAR Service configuration package:

- [English](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README.md)
- [Español](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_es.md)
- [Français](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_fr.md)
- [Ελληνικά](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_el.md)
- [中文](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_zh.md)
- [हिन्दी](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_hi.md)
- [العربية](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_ar.md)
- [বাংলা](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_bn.md)
- [Português](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_pt.md)
- [Русский](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_ru.md)
- [اردو](../../services/sensorhub-service-oscar/src/main/resources/com/botts/impl/service/oscar/i18n/README_ur.md)

The `images` directory contains all **76** shared, ordered training screenshots (`images/01-certificate-warning.png` through `images/76-phone-qr-pairing-and-token-lifecycle.png`). They cover the unified Next.js Admin Console (`/admin/`), Danger Zone caution notices, server-locked infrastructure fields, the append-only Settings Audit Log, 4-Level Zero-Secret Site Architecture & Network Reference, Custom Widget Dashboards (`/dashboards`), Mobile Detectors (including OSCAR-MIKE Phone and lane-bound `oscar_mob_*` QR pairing & token lifecycle), and Android Root CA import. They also cover Native UPS Monitoring, Predictive Subsystem Health with Post-Maintenance Verification, Operator Oversight, Multi-Year Operational Analytics, Cross-Site Fleet Benchmarking, the Visual 20-Rule Threshold Editor, the Zero-SSH Host Administration Console (including Ubuntu Host OS & Docker Security Patching), and the Windows 11 Dedicated-Admin OSCAR Maintenance Utility GUI. Keep image filenames stable because all eleven localized manuals reference their upstream raw GitHub URLs so screenshots also render inside the unified Admin Console Manual drawer.

Companion bite-sized `1080p` `30 fps` workflow screen recordings are maintained in [`ORNL/oscar-video-guides`](https://github.com/ORNL/oscar-video-guides). All **44** bundled offline video guides ship with native subtitle tracks (`968` WebVTT/SRT tracks across all 11 languages) that switch automatically with the operator's selected UI language.

All eleven localized manuals cover the full **OSCAR 4.6.1 (Empanada)** operator and administrator suite. Administrative coverage includes the unified Admin Console Caution Notices, Danger Zones, server-locked infrastructure fields, append-only Settings Audit Log (`/admin?tab=auditLog`), OSCAR-MIKE Phone detector onboarding (`mobile-ingest` role and optional Federation Hub phone routing), and retired-lane live-map hiding with 100% historical record preservation. Operational coverage includes Operator Assessment & Oversight (`OPERATOR_ASSESSMENT`), Instant Multi-Year Operational Analytics (`OPERATIONAL_ANALYTICS`), Automated Post-Maintenance Verification, Cross-Site Fleet Benchmarking, the Visual 20-Rule Threshold Editor (`/extensions?tab=diagnostics`), Zero-SSH Host Administration (`/sensorhub/oscar/host-admin/*`), shared `:8444` Training Sandbox presence awareness, and Multi-Tenant OSCAR Academy classrooms. They also cover optional dual-stream Adaptive Bitrate (ABR) camera substreams (`LowBitrateStreamPath0` / **Low-Bandwidth Substream Path (Optional)**), the live **Video quality** (`Auto / High / Low`) selector, non-blocking **Buffering live video…** cellular recovery, and the compact mobile top-bar language selector.

## Deployment methods

- **Ubuntu Server Bare-Metal Autoinstall USB (preferred / recommended for production):** Dedicated Ubuntu Server 24.04 or 26.04 LTS appliance provisioned from a UEFI Secure-Boot installer USB created with the native cross-platform **OSCAR Installer & Imager** desktop app (`.exe` / `.dmg` / `.deb` / `.AppImage`) or embedded `oscar-ctl image` (`oscar.sh create-autoinstall-usb`; see Section 13 of the localized manuals).
- **Ubuntu Server manual Docker install (supported alternative):** Existing Ubuntu Server 24.04 or 26.04 LTS host deployed and managed with `sudo bash oscar.sh`.
- **Windows 11 + WSL 2 (supported alternative):** Windows 11 host deployed and managed with `.\oscar.bat`.

## Console navigation and toolbar icon symbols

When introducing an OSCAR Viewer page or toolbar/lane action in the manuals, always pair the page or control name with its on-screen icon symbol (both **Guided Walkthrough** and **Operator Help (`?`)** also provide 1-click **Highlight Icon** buttons for **Status of Health** and every other page/tool):

| Page or control | Route / location | Visual icon symbol |
| --- | --- | --- |
| **Dashboard** | `/` | Four-tile grid icon |
| **Custom Dashboards** | `/dashboards` | Dashboard-customize mosaic (`+` tile-grid) icon |
| **Events** | `/event-log` | Warning-triangle (`!`) icon |
| **Status of Health** | `/health` | Heart-pulse monitor icon |
| **Map** | `/map` | Map-pin icon |
| **National** | `/national-view` | Connected-nodes network icon |
| **Report Generator** | `/report` | Bar-chart icon |
| **Alarm Transfer** | `/alarm-transfer` | QR-scanner icon |
| **Users & Access** | `/users` | Person-and-gear icon |
| **USB Backups** | `/usb-backups` | USB-trident icon |
| **Runtime Extensions** | `/extensions` | Puzzle-piece icon |
| **Servers** | `/servers` | Cloud icon |
| **Guided Walkthrough / Training Coach** | Top bar & Help (`?`) | Graduation-cap icon |
| **Operator Help (`?`)** | Top bar | Circled question-mark (`?`) icon |
| **Settings** | Top bar / navigation | Gear icon |
| **Language selector** | Top bar (dropdown on desktop; compact globe + language code on phones) & **Settings** | Globe icon |
| **Lights & Sound (`WebRelay-Quad`)** | `/health` & `/lane-view` | Megaphone speaker icon |

## Optional side-by-side CAS Rapiscan RPM Edge Proxy (`oscar-rpm-proxy`)

Portals running OSCAR 4.6.1 (Empanada) alongside an existing Central Alarm Station (CAS) can fan out `1–50` Rapiscan RPM TCP feeds in real time (`< 1 ms` latency) inside an isolated `oscar-rpm-proxy` container (`sudo bash oscar.sh rpm-proxy` on Ubuntu Server 24.04 / 26.04 LTS or `.\oscar.bat rpm-proxy` on Windows 11 + WSL 2). This keeps the CAS online across OSCAR restarts and upgrades. The proxy supports Port-Mapped (`11601..11650`) and Ubuntu Transparent Virtual-IP `:1600` modes, automatic `SG1..SG3` / `SN1..SN2` setup replay, line-aligned framing, and `<= 4 s` disconnect detection:

```sh
sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start
```
