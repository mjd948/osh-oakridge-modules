# OSCAR 4.6.7 (Empanada) administrator and operator manual

This manual covers the complete first-use and operations workflow including certificate trust, sign-in, site-diagram georeferencing, lane import/manual creation, alarm adjudication and evidence, event review, national statistics, reports, and node federation.

The screenshots show the English interface. OSCAR supplies localized versions of this manual in 11 languages, selected automatically by the administration interface:

- [Español](README_es.md)
- [Français](README_fr.md)
- [Ελληνικά](README_el.md)
- [中文](README_zh.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Português](README_pt.md)
- [Русский](README_ru.md)
- [اردو](README_ur.md)

> **Scope and safety.** The values visible in the screenshots are examples. Use the hostname, coordinates, device addresses, ports, usernames, passwords, retention policy, and database selected for the actual site. Configuration changes require an OSCAR administrator. Verify a certificate fingerprint with the deployment administrator before trusting it. Never import an unverified certificate or reuse the example credentials.

## Contents

1. [Before you begin](#1-before-you-begin)
2. [Trust the OSCAR certificate](#2-trust-the-oscar-certificate)
3. [Sign in and understand saving](#3-sign-in-and-understand-saving)
4. [Configure the OSCAR Service Module](#4-configure-the-oscar-service-module)
5. [Create and upload a georeferenced site diagram](#5-create-and-upload-a-georeferenced-site-diagram)
6. [Import or export lanes with `config.csv`](#6-import-or-export-lanes-with-configcsv)
7. [Create a Lane System manually](#7-create-a-lane-system-manually)
8. [Operate the OSCAR Viewer](#8-operate-the-oscar-viewer)
9. [National statistics](#9-national-statistics)
10. [Report generation](#10-report-generation)
11. [Node federation](#11-node-federation)
12. [Data retention and storage behavior](#12-data-retention-and-storage-behavior)
13. [Validation checklist](#13-validation-checklist)
14. [Troubleshooting](#14-troubleshooting)
15. [Related documentation](#15-related-documentation)

## 1. Before you begin

You need:

- an installed and running OSCAR 4.6.7 deployment;
- the OSCAR URL, normally `https://oscar.local/` unless deployment selected another hostname;
- an administrator account for `/admin/`;
- the approved site image and the latitude/longitude of its lower-left and upper-right corners;
- the IP address or DNS name and port of every RPM;
- the IP address or DNS name, credentials, manufacturer, and stream details of every camera; and
- a supported browser on a workstation that can resolve and reach the OSCAR hostname.

Use the release [Quick Start](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md) for installation. The [Deployment Guide](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md) covers initialization, DNS, certificates, lifecycle commands, security checks, and upgrades. OSCAR has no shipped default administrator password; the password is supplied during `oscar init`.

For new production sites, **Ubuntu Server Bare-Metal Autoinstall USB** (Ubuntu Server 24.04 or 26.04 LTS) is the **preferred and recommended deployment method**. Manual Ubuntu Server Docker installation (`oscar.sh`) and Windows 11 + WSL 2 (`oscar.bat`) remain supported alternatives.

### Coordinate and network conventions

- Latitude and longitude are decimal degrees in WGS 84. Latitude is positive north and negative south; longitude is positive east and negative west.
- A valid site rectangle must satisfy `lower-left latitude < upper-right latitude` and `lower-left longitude < upper-right longitude`. Latitude must be between -90 and 90, and longitude between -180 and 180.
- Enter a host in the form expected by the field. RPM configuration has separate host and port fields. Camera configuration has no separate port field, so include a non-default port with the camera host when necessary, for example `192.0.2.25:8554`.
- Do not add `rtsp://` to a lane camera host. The Lane System generates the RTSP URL.

### Key terms explained

| Term | Plain-language meaning |
| --- | --- |
| **Occupancy** | One complete passage of a vehicle, container, or pedestrian through a radiation portal lane between the entry (`GS`) and exit (`GX`) triggers. |
| **CPS (Counts Per Second)** | Raw radiation detector count rate measured each sampling interval during background or occupancy. |
| **NSIGMA (`N-Sigma`)** | How many standard deviations (`σ`) the current gamma count rate rises above the recent background average; used to trigger gamma alarms consistently as background fluctuates. |
| **NORM (Naturally Occurring Radioactive Material)** | Benign cargo containing natural radioisotopes (such as potassium-40 in fertilizer, kitty litter, ceramics, or bananas, or thorium/uranium series in granite and tile). |
| **EML (Enhanced Machine Learning) & Code `9999`** | Algorithm for Rapiscan portals that compares low-, mid-, and high-energy gamma windows to distinguish benign **NORM** cargo from concentrated threat sources. When EML classifies an alarm as non-threat, OSCAR logs an automated adjudication (`Code 9999: EML Non-Threat`). |
| **Extended Occupancy (`Fault - Extended Occupancy`) & Code `9998`** | When a vehicle occupies a lane for at least its configured **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`, `1`–`1440` min, default `1` min), OSCAR publishes a `Fault - Extended Occupancy` status observation and counts the fault in reports/statistics until the lane clears. If that extended occupancy completes with a **gamma-only alarm** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR suppresses it from the live Dashboard queue and logs an automated adjudication (`Code 9998: Extended Occupancy Gamma Alarm`). Any extended occupancy that includes a neutron alarm is never auto-adjudicated. |
| **WebID & DRF (Detector Response Function)** | **WebID** is the Sandia Full Spectrum isotope identification service used to analyze uploaded handheld RIID and portal spectra (`.n42`, Ortec ASCII `.spe`, Ortec/Canberra binary `.spc`, and `.xml`), with automatic local photopeak nuclide identification fallback when Full Spectrum is offline or air-gapped; gamma energy spectrograms default to logarithmic `Counts (Log)` scale with a 1-click `Linear` toggle. A **DRF** tells WebID the physical detector model and geometry used to capture the spectrum. |
| **Daily File & Record Codes (`GB`, `GS`, `GA`, `NS`, `GX`, `SG1`–`SG3`, `SN1`–`SN2`)** | The per-lane daily CSV log of raw RPM messages recorded synchronously in OSCAR's crash-recoverable daily journal (streaming live without duplicating rows into PostgreSQL or Parquet) and served seamlessly across both today's active journal and completed-day CSVs. Key codes: `GB`/`NB` = gamma/neutron background, `GS` = occupancy start, `GC`/`NC` = gamma/neutron count profile, `GA`/`NA`/`NS` = gamma/neutron alarm, `GX` = occupancy end, `TT`/`TC` = tamper fault/clear, and `SG1`–`SG3`/`SN1`–`SN2` = daily gamma/neutron hardware setup parameters (applied automatically to the Rapiscan driver). |
| **Event UUID** | Globally unique identifier (`UUID`) assigned to each occupancy event so operators can search, export QR summaries, and trace the exact event across reports and federated nodes. |
| **Operational View** | A named filter selectable from the top-bar **Scoped View** dropdown (or via `?view=<key>` / `/view/<key>` URLs) that scopes a workstation's Dashboard, Events, Status of Health, Map, and Report Generator to a specific group of lanes while honoring each user's assigned view permissions. |
| **Parquet Cold Tier (`PARQUET_PRIMARY`)** | OSCAR 4.6.7's sole storage mode on PostgreSQL and PostGIS. PostgreSQL holds a 30-minute active staging window before background archival automatically exports completed partitions into compressed Apache Parquet archives—separating write-once high-rate telemetry from compacted, searchable event archives—while daily files stream live to the journal without triple-storage. |
| **Retained 5-Frame Media** | For every alarm occupancy, OSCAR extracts 5 evenly spaced JPEG snapshots (`frame-01.jpg` to `frame-05.jpg`). When both the original video clip and snapshots are available on Event Details, operators toggle between **Video** (default) and **Pictures** without scrolling; once the clip ages out, OSCAR automatically shows **Pictures**. After 30 days, secondary frames (`01`, `02`, `04`, `05`) are pruned while the midpoint keyframe (`frame-03.jpg`) is preserved. |
| **Container & License Plate OCR (`Vehicle OCR`)** | Optional per-lane background OCR (disabled by default) that asynchronously reads ISO 6346 shipping container codes (with check-digit verification) and license plates as server CPU and memory allow. It saves date-organized JPEG evidence crops alongside `frame-03.jpg` (365-day default retention) and auto-fills **Vehicle ID** for verified containers or high-confidence (`>= 85%`) plates; when **Alarms Only** is cleared, non-alarm clips are scanned and discarded immediately. |
| **Cargo NII (`WCO UFF 2.0` & `3.0.0`)** | Optional integration (disabled by default) for commercial cargo X-ray inspection archives (`.uff`). Operators can upload local `.uff` files in **Secondary Inspection** at any time, or administrators can connect a read-only network share for asynchronous newest-first sharded indexing, 16-bit radiograph viewing, and exact or 1-character fuzzy container/plate correlation. |
| **SAN (Subject Alternative Name)** | The list of hostnames and IP addresses (such as `oscar.local` and `192.0.2.10`) embedded inside an HTTPS certificate that a browser checks before trusting the connection. |
| **Passkeys (WebAuthn / FIDO2) & Persistent Sessions** | Phishing-resistant sign-in using Windows Hello, Touch ID, Face ID, or USB/NFC hardware security keys (such as YubiKey), verified locally on the OSCAR server without internet access. Dedicated workstations stay signed in across browser restarts, host reboots, and upgrades until explicit **Log Out** or administrator revocation; phone-free facilities can use strong individual local passwords (independent of any remote Zero-Trust hub or corporate SSO credentials). |
| **Federation Service Tokens (`oscar_fed_...`)** | Scoped, revocable credentials (`Viewer` read-only or `Operator`) created on a monitored node in **Users & Access (`/users`) -> Federation Tokens** and pasted into **Servers (`/servers?auth=bearer`)** on the monitoring/HQ node so remote sites federate data and alerts without sharing human passwords. |
| **USB Backups (`/usb-backups`)** | Optional zero-downtime incremental backup onto an external USB 3.x NVMe SSD (`NTFS` default) managed from **OSCAR Viewer -> USB Backups** or `oscar usb-backup`, supporting `continual` background sync, `occasional` visit sync, safe `eject` (`SAFE_TO_UNPLUG`), laptop delta copy, and `usb-backup restore`. |
| **Pluggable Extensions (`/extensions`)** | Administrator workspace (**OSCAR Viewer -> Runtime Extensions**) for uploading upgrade-safe regional OCR packs, offline Leaflet `.pmtiles` basemaps, custom spectroscopy libraries, enterprise CA certificates (`.pem`/`.crt`), adjudication policy packs, Enhanced Machine Learning (EML) plugins, Cargo NII SMB shares, and **Predictive Maintenance** rule packs/SPI plugins—plus the browser **Visual 20-Rule Threshold Editor** (`/extensions?tab=diagnostics`, stored under `/var/lib/oscar/extensions/diagnostics/`) with 1-click reset to shipped defaults. |
| **Hands-On Training Sandbox (`oscar-sandbox`, `:8444`)** | Isolated temporary practice environment (`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`) running on HTTPS port `:8444` (`PARQUET_PRIMARY` mode with cold archival disabled) using built-in simulated Rapiscan RPM, RS-350 backpack, RTSP camera, and `WebRelay-Quad` devices. It includes 23 guided 4-language labs across Operator, Supervisor, and Administrator tracks (including Predictive Subsystem Health & Bulk Maintenance Triage), stamps every export with `TRAINING SANDBOX — NON-OPERATIONAL`, and wipes all practice data on stop without touching live operational records. |
| **RPM Lights & Sound (`WebRelay-Quad`)** | Optional per-lane network relay integration (disabled by default) for ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) pillar and ancillary dry-contact units. Supports **Automatic (`AUTO`)** alarm gatekeeping (suppressing physical lights and sound on `Code 9999: EML Non-Threat` and optionally `Code 9998`, pulsing gamma/neutron indicators on actionable alarms, and failing safe when stopped), **Pass-Through (`PASS_THROUGH`)**, **Muted (`MUTED`)**, and live manual administrator controls. |
| **Side-by-Side CAS RPM Edge Proxy (`oscar-rpm-proxy`)** | Optional isolated container service (`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`) for portals running OSCAR alongside an existing Central Alarm Station (CAS). It fans out `1–50` Rapiscan RPM TCP feeds at `< 1 ms` latency via Port-Mapped (`11601..11650`) or Transparent Virtual-IP `:1600` mode, replays cached setup frames, keeps CAS connected across OSCAR restarts/upgrades, and propagates physical RPM disconnects in `<= 4.0 s`. |
| **Custom Dashboards (`/dashboards`)** | Opt-in multi-widget workspace in the left navigation drawer that leaves all standard OSCAR pages unchanged. Offers starter templates (**Multi-Lane Wallboard**, **Alarm & Map Overview**, **Statistics Overview**, **Dashboard**, and **Blank dashboard**), per-operator/view isolation, validated JSON import/export (`<= 512 KiB`), global audible alarm monitoring, and 50-lane performance guardrails (`<= 4` live video widgets, `<= 6` live charts, and `>= 60 s` automatic statistics refresh). |
| **Mobile Detector System** | Dedicated Admin Console (`/admin/`) module for wearable **RS-350** backpacks (1,024-channel spectra + `WebID`) and **OSCAR-MIKE** Android phones, keeping mobile units cleanly separated from fixed vehicle portals. It records GPS patrol trails and alarm hotspots on **Map (`/map`)**, maintains indoor/no-GPS online heartbeats on **Status of Health (`/health`)**, and renders live spectra on **Lane View (`/lane-view`)**. |
| **UPS & Controlled Graceful Shutdown** | Optional native host power-protection monitoring (`oscar.sh ups` on Linux; `oscar.bat ups` on Windows 11), hidden when unconfigured. When enabled, **Status of Health (`/health`)** shows live battery charge, runtime, and load, every OSCAR Viewer page displays a top-bar **UPS Power Alert** banner on utility power loss or fault, and reaching low-battery thresholds triggers an ordered, database-safe graceful shutdown (draining OSCAR and flushing PostgreSQL before powering off). |
| **Long-Term Status of Health (Predictive Subsystem Health)** | Bounded `O(1)` hourly health rollup and multi-month trend engine tracking portal detectors, cameras, OCR, mobile units, site networking, host storage/thermals, UPS power, background storage maintenance (Parquet compaction, retained-media scanner, and storage-pressure cleanup), and controllers in compressed monthly shards (`<stateDir>/subsystem-health/`) with zero SQL indexes and zero DuckDB queries on UI requests. |
| **Maintenance Indicator (`DTC`)** | A diagnostic trouble code (`DIAG-...`) raised at `ADVISORY`, `MAINTENANCE`, or `CRITICAL` severity when sustained telemetry breaches calibrated rules. Each card lists observed evidence, operator impact, probable causes, field checks, and rule provenance (`Diagnosed by:` / `ruleId@version`), and supports Smart Re-Arming (`Snooze`, `Dismiss at Baseline`, `Resolve`). |
| **Historical Rollup Backfill** | Automatic, resumable, newest-first background indexing that populates up to `120` months (`10` years) of historical hourly health rollups from sealed Parquet archives on a single memory-capped (`256 MB`) thread while yielding to live monitoring and interactive queries. |
| **Assessment Rules & Advisors** | Two-layer pluggable diagnostic architecture inspected on `/health`. Layer 1 **Assessment Rules** (`SubsystemAssessmentRule`: 20 built-in calibrated rules plus optional plugins) detect anomalies with clamped thresholds; Layer 2 **Diagnostic Advisors** (`EquipmentDiagnosticAdvisor`) attach hardware-specific field checks and reachback notes. |
| **Fleet Reliability Export** | Voluntary, air-gap-safe JSON export of de-identified equipment reliability metrics (`30`, `90`, or `365` days) with ephemeral or stable site pseudonyms, coarse climate/throughput tags, and anonymous rule provenance. A built-in Privacy Verification Gate validates and previews the exact read-only JSON before download so zero IPs, hostnames, coordinates, or operational records leave the site. |
| **Host Health Agent (`oscar host-health`)** | Read-only host telemetry collector (`sudo bash oscar.sh host-health` on Linux; `.\oscar.bat host-health` on Windows 11) publishing an atomic JSON snapshot (`/run/oscar-host-health/status.json`) of NVMe/USB SSD SMART wear, disk usage, CPU thermals, NIC link/errors, and NTP clock offset without giving containers privileged host access. |
| **Operator Assessment &amp; Oversight (`OPERATOR_ASSESSMENT`)** | Compact monthly operator rollups tracking initial triage latency, disposition mix, bulk-adjudication guardrails, and multi-actor re-adjudication or supervisor review (`0` DuckDB opens). Powers Local + National View Oversight Panels and streaming 4-format `OPERATOR_ASSESSMENT` reports. |
| **Multi-Year Operational Analytics (`OPERATIONAL_ANALYTICS`)** | Instant multi-year site analytics (`GET /sensorhub/oscar/diagnostics/operational-analytics`) backed by cached closed-month operational summaries (`0` SQL index growth, `0` DuckDB opens). Reports `24×7` shift-staffing heatmaps, 3-decimal `99.x%` RPM/camera uptime SLAs, `> 8 kph` speed compliance (excluding `> 100 kph` artifacts), and streaming `OPERATIONAL_ANALYTICS` reports. |
| **Post-Maintenance Before/After Verification** | Automatic trailing 7-day pre-service vs. 7-day post-service rollup comparison attached to every logged service annotation across Lane, Mobile, Host, and Network scopes. Displays verified outcome chips (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) and escalation guidance on `/health` and in `SUBSYSTEM_HEALTH` reports. |
| **Cross-Site Equipment &amp; Firmware Benchmarking** | Offline, privacy-gated multi-site reliability aggregator (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, zero PII, IPs, GPS coordinates, media, or free text) paired with normalized fleet reliability trends in `/national-summary`. |
| **Zero-SSH Host Administration (`/sensorhub/oscar/host-admin/*`)** | Detached, zero-`docker.sock` Administrator bridge (`HostAdminServlet`) allowing browser execution of platform-scoped allowlisted day-to-day host operations (`22` Linux actions including Ubuntu OS &amp; Docker security patching; `20` Windows actions including WSL 2 VHDX compaction) (UPS policy &amp; dry-run, TLS Root CA download &amp; SAN refresh, archive verify &amp; Legal Retention Holds, host readiness, host health, redacted container logs, read-only Sensor-LAN discovery, Zero-Trust Hub enrollment, and CAS RPM Proxy). |

## 2. Trust the OSCAR certificate

OSCAR uses HTTPS. A deployment using its generated, self-signed certificate produces a browser privacy warning until the workstation trusts that certificate. A deployment using a certificate from an already trusted organizational or public certificate authority does not require this workflow.

![Chrome certificate warning](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 Verify before trusting

1. Confirm that the address bar contains the exact OSCAR hostname supplied by the administrator.
2. Ask the deployment administrator for the SHA-256 fingerprint of the OSCAR certificate or issuing certificate authority.
3. Open the browser's certificate details and compare the fingerprint. Stop if it does not match.

The screenshots use Chrome on Windows. Browser wording varies by version.

### 2.2 Export the certificate from Chrome on Windows

1. Open `https://<oscar-host>/admin/`.
2. At the privacy warning, use **Advanced** only after verifying that this is the expected OSCAR server.
3. Open the site-information control beside the address and select **Certificate details**.

![Open certificate details](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. In the certificate viewer, select the certificate to trust, open **Details**, and choose **Export**.

![Export the certificate](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. Save it as a Base-64-encoded X.509 certificate. Prefer a `.cer` or `.crt` extension. The `.download` extension visible in the example can still be imported if Windows recognizes it as a certificate, but `.cer` is clearer.

![Save the exported certificate](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

If the deployment uses a private certificate authority, import the administrator-provided **CA certificate**, not an arbitrary server certificate downloaded from an unverified page.

### 2.3 Import it into the Windows trust store

1. Open the exported certificate and select **Install Certificate**, or run `certmgr.msc`, open **Trusted Root Certification Authorities > Certificates**, and select **Import**.
2. Choose **Current User** when trust is needed only for the signed-in user. Choose **Local Machine** only when organizational policy requires machine-wide trust and you have administrator authorization.
3. Select **Place all certificates in the following store** and choose **Trusted Root Certification Authorities**.
4. Select the exported file and finish the wizard.

![Select the certificate to import](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. Close all browser windows, reopen the browser, and reload OSCAR. The warning should be gone and the certificate should be reported as valid for the selected hostname.

For managed workstations, distribute trust through the organization's normal certificate-management process. On macOS, import the verified certificate or CA into Keychain Access and set the approved trust policy. On Linux, use the browser or operating system trust-store process required by the distribution. The deployment guide remains authoritative for how the server certificate itself is created or replaced.

### 2.4 Trust the certificate on Android (11–17 / Pixel & Samsung) and mobile devices

Browsers on Android and iOS require a trusted Root CA (`CA:TRUE`) certificate chain (or a publicly trusted Zero-Trust remote tunnel with Let's Encrypt HTTPS) before allowing Passkeys. On private LANs, sign in to OSCAR once with your password, open **Users & Access** (`/users`) or **Help (`?`) → Manual & Video Guides**, and tap **Download HTTPS Root CA Certificate (`.crt`)**:

1. Open **Settings → Security & privacy → Other settings** (on Android 17 / Pixel) **→ More security & privacy → Security → Encryption & credentials**.
2. Tap **Install a certificate → CA certificate → Install anyway**, unlock your device, and select `oscar-ca-certificate.crt` from **Downloads** (on Samsung: **Settings → Security and privacy → More security settings → Install from device storage → CA certificate**).
3. **Mandatory Chrome cache refresh:** Open **Settings → Apps → Chrome → Force stop**, reopen OSCAR in a new tab, and verify the warning icon (`⚠️`) in the address bar is gone before tapping **Add a Passkey or Security Key**. (If Chrome still holds a cached bypassed warning, Passkey creation is rejected immediately.)

![Android 11–17 (Pixel) Root CA certificate installation and Chrome Force stop steps](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. Sign in and understand saving

Open `https://<oscar-host>/admin/` and enter the administrator credentials created during deployment.

![OSCAR administrator login](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 Language

Use the language selector (or **Settings**, marked by the **gear icon**) at the top of the administration interface or OSCAR Viewer. On narrow phone screens (`< 900 px`), the OSCAR Viewer top bar renders a compact globe and language-code button (for example, `EN`) that opens the full language menu, while keeping the selector available in the navigation drawer and **Settings**. English, Spanish, French, and Greek are supported. The choice is shared between the two interfaces and takes effect when the destination interface loads or reloads. This README tab automatically opens the matching localized manual, and all 44 bundled offline `1080p` `30 fps` video guides include native English (`en`), Spanish (`es`), French (`fr`), and Greek (`el`) subtitle tracks that switch automatically with the operator's selected language. After any OSCAR upgrade, open **Help (`?`) → What's New** to review user-impacting control updates and jump directly to updated Help tabs and video guides.

### 3.2 Unified Admin Console (`/admin/`), Caution Notices, Danger Zone &amp; Settings Audit Log

OSCAR `4.5.0+` replaces the legacy Vaadin `/sensorhub/admin` interface (which redirects `302 -> /admin/`) with the native 11-language Next.js **Admin Console** (`/admin/`). Every save persists atomically to `config.json` in one **Save &amp; Apply** step:

- **Tabbed Configuration:** Manage **Lanes &amp; CSV**, **OSCAR Service**, **Mobile Detectors** (`RS-350` and `OSCAR-MIKE Phone`), **Site Diagram**, **All Modules** (with child **Subsystems** accordions and localized **Docs** drawers), **Site Reference**, and **Audit Log** through RBAC- and CSRF-protected `/sensorhub/oscar/admin/...` endpoints.
- **Secret Masking (`hasSecret`):** Saved camera, WebRelay, and remote passwords are never returned to the browser; leaving a masked secret field blank preserves the stored secret.
- **User &amp; Session Security Lock:** Account and session security modules are read-only in `/admin/` and managed exclusively in **Users &amp; Access** (`/users`).
- **Caution Notices, Danger Zone &amp; Server-Locked Infrastructure Fields (`4.5.5+`):** Global service settings, the **All Modules** catalog, CSV imports, **Host Admin** (`/health?tab=infrastructure`), and destructive lane/module/admin-user actions display clear **Caution Notices** and red-bordered **Danger Zone** guardrails. Host filesystem paths and network port bindings on core infrastructure modules (`HttpServerConfig`, `FileServerConfig`, `BucketServiceConfig`, `DailyFileJournalServiceConfig`, `SystemDriverDatabaseConfig`) are locked read-only on the server and badged with a lock icon in `/admin/`.
- **Bounded Append-Only Settings Audit Log (`/admin?tab=auditLog`):** Every administrative configuration, lane, mobile detector, user/role/token, WebRelay, extension, sandbox, system update, and host-admin change is written to an append-only, redacted local JSONL audit file (`<= 10 MiB` rotated disk budget; secrets and passwords are never recorded). Administrators can filter entries, expand before/after field diffs, export CSV/JSON, and inspect recent audit entries inside downloaded **Support Bundles** (`backend/admin-settings-audit.jsonl`).

![Unified Admin Console Danger Zone, Caution Notices, and Server-Locked Infrastructure Fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Unified Admin Console Append-Only Settings Audit Log with Redacted Field Diffs](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>Video guide (#44): Admin Caution Notices, Danger Zone, Locked Fields &amp; Settings Audit Log</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو">
  </video>

</details>

### 3.3 Non-IT Users & Access (`/users`), Offline Passkeys, Persistent Sessions & Bulk QR Enrollment

Open **Users & Access** (`/users`, marked by the **person-and-gear icon**) from the OSCAR Viewer navigation drawer (or select your signed-in username in the top bar) to manage accounts without editing files or using the command line:

![OSCAR Users, Passkeys & Access Control](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **Stay Signed In Until Log Out:** By default, selecting **Keep me signed in until I log out** on `/login` keeps dedicated gatehouse workstations signed in across browser restarts, host reboots, and upgrades until explicit **Log Out** or administrator revocation. Shared kiosks can switch to the `30m` idle / `8h` max preset under **Sign-In & SSO Policy**.
- **Offline Passkeys & Local Passwords (`My Account & Passkeys`):** Any signed-in user can register Windows Hello, Touch ID, Face ID, or a USB/NFC YubiKey for 1-tap offline sign-in, or update their local password (`>= 14` characters) for phone-free facilities.
  - **Independent from remote SSO:** Changing your local OSCAR password never affects Authentik / Zero-Trust Hub credentials or an active remote-access tunnel, and local offline Passkeys continue working on the LAN if WAN connectivity drops.
  - **One-time LAN Passkey prerequisites:** Password sign-in works on both domain names and LAN IP addresses, whereas browser Passkeys require **(1)** opening OSCAR by hostname (for example `https://oscar.local` or per-node names mapped in Local DNS / `hosts`) and **(2)** trusting the server or site Root CA certificate on the client workstation (see Section 2 and `DEPLOYMENT.md`). Because Passkeys are tied to a hostname, register an additional Passkey once if you also connect through a remote Zero-Trust URL.
- **Individual & Bulk Roster Enrollment (`Users & Roles`):** Administrators assign `Administrator`, `Operator`, or read-only `Viewer` roles and optionally scope accounts to specific **Operational Views** (such as `north-gate`). Selecting **Bulk Enroll (CSV / Paste)** imports a CSV or Excel list (`username, role, display_name, views`) and generates the **Startup Messages & 1-Tap Setup QR Codes** pack—including a ready-to-send message, printable handout cards, single-use `/login/enroll?token=oscar_inv_...` QR codes, and readable fallback codes for phone-free workstations.
- **Scoped Federation Service Tokens (`Federation Tokens` -> `Servers`):** In **Users & Access -> Federation Tokens**, mint a revocable `Viewer` or `Operator` token (`oscar_fed_...`) on the monitored site. On the monitoring/HQ Viewer, open **Servers** (`/servers?auth=bearer`, marked by the **cloud icon**) or click **Open Servers Page (Federation Token Mode)**, enter the remote hostname over HTTPS (`443`), and paste the token into **Federation Service Token**.
- **Self-Hosted Multi-Site Federation Hub & Centralized SSO (`Sign-In & SSO Policy`):** Multi-site deployments that need outbound-only HTTPS remote access and one central user roster can deploy [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (`./oscar-hub.sh init --domain hub.example.org` and `./oscar-hub.sh add-site <slug>`). Connect each field node via `oscar.sh remote-access enable` (or `oscar.bat remote-access enable`) and enter the printed OIDC or trusted-tunnel settings (plus optional **External SSO Admin Console URL** for a 1-click shortcut on `/users`), while keeping local LAN Passkeys and passwords completely independent.

![Bulk User Enrollment & 1-Tap QR Startup Invites](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![1-Tap Passkey & Password Account Activation Page](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![Federation Service Tokens & 1-Click Servers Setup](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>Video guide (#19, 24.4s): Manage Users, Bulk QR Invites, Offline Passkeys &amp; Federation Tokens</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 Built-In 4-Level Zero-Secret Site Architecture & Network Reference (`/admin?tab=siteReference`)

OSCAR `4.5.0+` generates a live, self-contained **Site Architecture & Network Reference** packet (`HTML` for printing/PDF or structured `JSON`, localized across all 11 languages including RTL Arabic and Urdu) from `/admin/?tab=siteReference`, `/health`, **Help (`?`)**, and the offline/online host CLI (`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`). Every credential, password, token, and RTSP `user:pass@` string is scrubbed automatically before output:

- **Level 1 — Site & Executive Overview:** Deployment identity, OSCAR version, deployment mode, auto-generated **SVG Site Topology Diagram**, asset counts, and overall host/storage/backup/UPS health.
- **Level 2 — Operational Views / Gates & Lanes:** Every configured gate or operational view mapped to its assigned RPMs, cameras, WebRelays, OCR posture, and live status.
- **Level 3 — Complete Network, Sensor & Peripheral Inventory:** Every attached RPM, camera (sanitized stream URL + `authConfigured` flag), WebRelay, mobile detector (`RS-350` / `OSCAR-MIKE Phone`), Cargo UFF SMB share, and generic `ModuleRegistry` catch-all sensor discovery.
- **Level 4 — Infrastructure, Storage, Port Boundary Matrix & Operator Quick-Reference:** Host OS/CPU/RAM/`/dev/shm`, `PARQUET_PRIMARY` + PostgreSQL geometry, backup & UPS posture, port boundary matrix, accounts-by-role (usernames and roles only), and a 1-page localized operator quick-reference.

![Unified Admin Console 4-Level Zero-Secret Site Architecture and Network Reference](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. Configure the OSCAR Service Module

Open **`/admin/`** (or **Admin** in the left navigation rail) and select the **OSCAR Service** tab.

![OSCAR Service Module general configuration](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 General tab

| Field | Meaning and guidance |
| --- | --- |
| Module Class | Java implementation selected for the module. Treat it as system-managed. |
| Module Name | Human-readable name shown in the administration tree. |
| Module ID | Unique local registry ID. Keep the generated value unless performing a controlled migration. |
| Description | Optional administrator description. |
| Spreadsheet Config Path | Uploads a CSV lane configuration immediately. **Download** exports the currently loaded lanes as `config.csv`; it is unavailable when no lanes are loaded. |
| EML Plugin Path | Uploads an external LLNL EML plugin archive or a custom alarm assessment algorithm plugin (`.jar`, `.tar.gz`, `.tgz`, or `.zip`) into private OSCAR state (`/var/lib/oscar/eml-plugin/`) and hot-activates it on Rapiscan lanes where **EML Analysis** (`EMLEnabled=true`) is enabled. OSCAR does not distribute EML; package a site-authorized `EML-VM250-*.tar.gz` into a single uploadable JAR with `tools/package-eml-jar.sh` (or `tools/package-eml-jar.ps1`), upload the archive directly, or upload a custom algorithm JAR (see `docs/EML_INTEGRATION.md`). |
| Node ID | Required unique identifier for this OSCAR node. Use the site's naming convention and do not reuse it on another node. |
| Database ID | Observation-system database used by OSCAR. If blank, statistics use the federated database, but database-specific purge/export jobs start only when a database is explicitly selected. |
| WebID API Root | Base URL of the Sandia Full Spectrum Web ID API. The default is `https://full-spectrum.sandia.gov/api/v1`. Use an approved local endpoint for an isolated deployment, or leave it blank to disable creation of the Web ID client. |
| Stats Frequency (min) | Interval, in minutes, at which statistics are published. The default is 60. |
| Delegate Observation Lifecycle to Database | Enable when the configured tiered database owns hot/cold observation retention. OSCAR still performs connection-status and manifest-gated daily-file maintenance. |
| Daily File Purge Work Limit | Maximum lane/day compatibility-observation windows processed in each scheduled catch-up invocation, including an hourly retry. Default: 50. |
| Auto Start | Starts the OSCAR Service Module when the node loads. This should normally be enabled in an operational deployment. |

The service requires a started Bucket Storage Service. If the module reports that it cannot find the bucket service, start and verify **Services > Bucket Storage Service**, then reinitialize or restart the OSCAR Service Module.

### 4.2 Site Diagram Config tab

This tab selects a PNG/JPG/JPEG and assigns its lower-left and upper-right geographic bounds. Section 5 gives the complete procedure.

### 4.3 Video Retention Config tab

| Field | Default | Behavior |
| --- | ---: | --- |
| Age Before Five-Frame Retention (days) | 0 | Minimum age before an occupancy source video becomes eligible for conversion to exactly five retained JPEGs. Zero makes completed clips immediately eligible for asynchronous conversion. |
| Video Query Period (minutes) | 5 | Interval between searches for newly eligible occupancy videos; it is also the maximum event-time width of each database query. |
| Maximum Retention Catch-up (hours) | 6 | Maximum historical event-time span processed in one cycle. Remaining backlog resumes from a durable cursor. |
| Late-arrival Allowance (hours) | 24 | Delay before the contiguous late-arrival cursor finalizes an event timestamp. Commits inside this allowance cannot be skipped. |
| Late-arrival Sweep Period (minutes) | 360 | Minimum delay between checks for a newer delayed safe boundary. An interrupted frozen sweep resumes on the next five-minute cycle. |
| Late-arrival Catch-up per Cycle (hours) | 2 | Maximum portion of an active delayed sweep processed in one cycle; work is divided into five-minute database windows. |
| Historical Reconciliation per Cycle (hours) | 24 | Maximum portion of an active frozen full-history sweep processed in one cycle. Active progress and the frozen end survive restart. |
| Historical Reconciliation Period (hours) | 24 | Delay after a complete full-history sweep before restarting at the earliest eligible occupancy. This recovers commits later than the allowance. |
| Occupancy Stream Refresh Period (minutes) | 15 | Frequency for resolving occupancy output names to cached datastream IDs used directly by observation queries. |
| Media Maintenance Work Limit | 200 | Maximum catalog-reconciliation, sharded retry, and source-lifecycle entries inspected in one cycle. |
| Media Metadata Reclamation Work Limit | 200 | Maximum direct-addressed UTC processed-observation hour buckets reclaimed in one cycle, including missing hours. Reclamation never passes the durable delayed cursor or current cutoff. Each hour is twelve fixed five-minute probes; it is not an occupancy count. |
| Enable Frame Retention | enabled | When enabled, old clips are converted to the exact-five retained JPEG set. When disabled, eligible clips use legacy deletion behavior. |
| Retained Frame Count | 5 | Schema v1 requires exactly five when frame retention is enabled. |
| Retained JPEG Quality | 85 | Baseline sRGB JPEG encoding quality from 1 through 100. |
| Source Rollback Grace (hours) | 24 | Minimum time the original clip remains available after all five JPEGs and their manifest are committed. |

These settings affect historical occupancy video, not the live stream configuration. The scanner
uses a durable forward cursor and never rescans all history on every interval. Failed media jobs and
source cleanup after rollback grace use separate bounded, durable indexes. The delayed cursor and
repeating frozen full-history reconciliation make late or previously uncatalogued occupancies
eventually visible without an unbounded restart scan or a moving boundary that can outrun repair.
After a backwards clock correction, active frozen sweeps pause at the current eligibility cutoff
without losing their durable end. A stream without a usable result-time range is probed directly;
initial discovery falls back safely to the epoch only when that stream has an eligible occupancy,
instead of trusting another stream's newer range. An empty range-less stream does not force fallback.
With the defaults, a completed clip is immediately eligible and the scheduled retention worker
converts it asynchronously. The source MP4 is retained for at least 24 hours after successful
publication, so normal source deletion cannot occur before that publication-relative deadline. The
five JPEGs remain as the retained evidence representation. Select values that satisfy site
evidence-retention policy before enabling cleanup.

Disposable regression fixtures may deliberately reduce the query period to 1 minute to accelerate
deterministic tests. That is a test-only override; the production query-period default remains 5
minutes.

### 4.4 Storage Pressure Retention Config tab

| Field | Default | Behavior |
| --- | ---: | --- |
| Early secondary-frame prune usage (%) | 75 | At this threshold (before full media deletion starts at 85%), OSCAR prunes non-primary frames (`frame-01`, `frame-02`, `frame-04`, `frame-05`) while preserving each event's primary center frame (`frame-03.jpg`) and OCR evidence crops (`0` disables early pruning). |
| Trigger usage (%) | 85 | Cleanup starts when the filesystem containing **Storage path** reaches this percentage. Must be greater than the target and no more than 100. |
| Target usage (%) | 80 | Cleanup continues until usage reaches this percentage, or no eligible files remain. |
| Check period (minutes) | 1 | Frequency of filesystem checks; must be greater than zero. |
| Minimum object age (minutes) | 10 | Files newer than this are protected from pressure cleanup; cannot be negative. |
| Maximum media sets per cycle | 200 | Bounds direct-index entries inspected in one cycle. The durable queue resumes remaining work after restart or on the next cycle. |
| Storage path | `files` | Filesystem path whose usage controls cleanup. It must be nonempty and should identify the actual OSCAR file volume. |

Pressure cleanup removes eligible objects only from the `videos` bucket in publication order without scanning the full directory tree. Alongside media cleanup, the Parquet cold archive protects disk headroom automatically when archive disk usage reaches `85%` (target `80%`). It reclaims raw telemetry archives older than `365 days` (or `30 days` at `>= 92%` critical usage) while protecting **100% of events, adjudications, legal holds, daily CSV exports, and latest-state records**. Automatic timestamped `config.json.bak.*` backups rotate to a cap of `25` files while preserving manually named backups. Configure operating-system storage monitoring as well—this feature is an emergency pressure control, not a backup policy.

OSCAR tracks processed observations and pressure-deleted media using compact, checksummed internal indexes stored under `videos/retained-media/v1` so historical reconciliation never recreates intentionally deleted media. Always back up and restore the complete `videos/retained-media/v1` directory together with the database as one unit, and never run an older OSCAR binary against a 4.4.5 storage tree.

### 4.5 Subsystem Diagnostics Config tab

Under **Services > OSCAR Service Module > Subsystem Diagnostics Config** (`subsystemDiagnosticsConfig`), administrators control Long-Term Status of Health (`enabled = true`), hot RAM rollup retention (`hotRingDays = 90`, clamped `7..365`), evaluation cadence (`evaluationIntervalMinutes = 15`), disk flush cadence (`flushIntervalMinutes = 5`), peer-normalization floor (`peerNormalizationMinLanes = 4`), and newest-first Parquet backfill (`backfillEnabled = true`, `backfillMaxMonths = 120`, `backfillInitialDelaySeconds = 45`, `backfillInterBatchPauseMs = 750`).

To tune or suppress Layer 1 indicators visually without editing JSON, use the browser **Visual 20-Rule Threshold Editor** under **OSCAR Viewer -> Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`). Administrators can also enter comma-separated rule IDs in **Disabled Assessment Rule IDs** (`disabledRuleIds`) or a validated JSON override map in **Assessment Rule Parameter Overrides (JSON)** (`ruleParameterOverridesJson`); out-of-range numeric overrides clamp automatically to safe bounds. See Section 8.7 for all 20 built-in indicators and the [Predictive Subsystem Health Developer Guide](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for exact bounds and custom `ServiceLoader` SPIs.

### Custom disposition codes

In the OSCAR Service Module configuration, add entries to **Custom Disposition Codes** (`customAdjudicationCodes`). Each entry needs a unique integer `code` greater than 11 (excluding `9998`, which is reserved for automated **Extended Occupancy Gamma Alarm** adjudications, and `9999`, which is reserved for automated **EML Non-Threat** adjudications) and a nonblank `label`. Codes 0–11 remain built in and cannot be replaced. For example:

```json
"customAdjudicationCodes": [{"code": 12, "label": "Local review completed"}]
```

Apply the service configuration before submitting `adjudicationCode: 12`. Lanes use the current service configuration when verifying each submission; unconfigured codes are rejected. Removing a custom code prevents new submissions with that code and leaves existing adjudications unchanged. The service publishes these choices only after system and database registration completes, including after configuration changes. The Viewer reads the `adjudicationCodes` datastream and offers the choices alongside built-in codes in detail, dashboard preview, and bulk adjudication forms. The Viewer subscribes to the disposition output through the shared MQTT client and reads the latest observation once for initial state. Published additions, edits, and removals update open selectors immediately, without polling or a page reload. Subscriptions are disconnected when the component is removed or its target nodes change. Reopening the list retries failed subscriptions or missing streams. Bulk selections spanning multiple nodes offer only custom codes whose numbers and labels agree on every target node.

<details class="oscar-video-guide">
  <summary>Video guide (#04, 12.3s): Configure OSCAR Service Retention &amp; Custom Disposition Codes</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Video guide (#07, 11.8s): Upload External EML VM-250 Plugin &amp; Enable Per-Lane EML</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 5. Create and upload a georeferenced site diagram

The site diagram is a north-up rectangular image mapped linearly between two geographic corners. OSCAR displays OSM by default when it is reachable and no diagram is configured. When a valid diagram is configured, the Viewer fits the map to its bounds and renders the diagram as the top raster layer; lane markers render above it.

### 5.1 Open the form

1. Open **Services > OSCAR Service Module > Site Diagram Config**.
2. If the optional configuration is absent, select **Add**.

![Empty site diagram configuration](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

The form contains the image upload and two coordinate pairs.

![Site diagram fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 Prepare the image

1. Open an approved mapping or site-plan source. If using Google Maps, follow its terms and the organization's policy for captured imagery.
2. Use a north-up, untilted view. Do not rotate or perspective-tilt the map; the OSCAR georeferencing model is an axis-aligned rectangle.
3. Frame the smallest rectangle that includes the operational area and all planned lanes. A tight rectangle gives the best default zoom.
4. Capture only the desired map rectangle and save it as `.png`, `.jpg`, or `.jpeg`.

![Source map framed for capture](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![Cropped site diagram](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

Avoid browser chrome, menus, cursors, and large margins in the crop. Labels and a marker already present in the image are pixels, not OSCAR lane markers.

### 5.3 Obtain the bounds

Record the coordinates of the exact image corners:

- **Site Lower Left Bound**: south-west corner (`latitude`, `longitude`).
- **Site Upper Right Bound**: north-east corner (`latitude`, `longitude`).

In Google Maps, right-click a point to display and copy its decimal-degree coordinate. Repeat at the two opposing corners that match the crop.

![Copy a corner coordinate](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

Sanity-check the values before upload:

- the upper-right latitude is larger (farther north) than the lower-left latitude;
- the upper-right longitude is larger (farther east) than the lower-left longitude—at the example US site, it is the less-negative number;
- neither pair is `0, 0`; and
- the rectangle is not so large that the facility occupies only a small portion of it.

### 5.4 Upload and persist

1. Select the image with **Choose File**.
2. Enter all four bound values before selecting **Upload**.

![Entered site diagram bounds](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. Select **Upload**. Wait for the green success message.

![Successful site diagram upload](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. Click **Save & Apply** (persists immediately to `config.json`).
5. Open or reload the OSCAR Viewer and verify that the image aligns with the map and fills the initial map extent.

Uploading another valid image replaces the active diagram reference; it does not change lane coordinates. If the upload reports invalid or missing bounds, correct the coordinate ordering and range before retrying.

<details class="oscar-video-guide">
  <summary>Video guide (#06, 14.9s): Configure a Lane System &amp; Georeferenced Site Diagram</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 6. Import or export lanes with `config.csv`

Bulk import is the preferred way to create many lanes. For an existing site, first use **Download** to obtain an exact template generated from the loaded lanes. Treat the file as sensitive because exported camera usernames and passwords are plain text.

### 6.1 Upload workflow

1. Open **`/admin/`** and select the **Lanes & CSV** tab.
2. Under **Bulk CSV Sync**, select a `.csv` file.

![Select a lane CSV](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. Select **Upload** and wait for the success message.

![Successful CSV upload](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. Review the imported lanes in the **Lanes & CSV** table and expand or edit any lane to inspect its generated RPM/camera submodules.
5. Correct any per-lane values and click **Save & Apply** so every change is written atomically to `config.json`.
6. During the planned verification window, restart OSCAR with the supported deployment command, sign in again, and confirm that every expected lane and its RPM/camera children come back online in `/admin/` and `/health`.

![Imported lanes in Sensors](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

An uploaded row is skipped when its `UniqueID` already belongs to a loaded Lane System. Existing lanes are not overwritten. Ensure `UniqueID` is also unique within the upload file; duplicate rows in the same file are not a supported update mechanism. Parsing happens before module loading, but child-module initialization is asynchronous, so a device failure can affect one imported lane without rolling back lanes already accepted.

<details class="oscar-video-guide">
  <summary>Video guide (#05, 10.6s): Sync Multi-Lane Spreadsheet Configuration (config.csv)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 Exact schema

The current schema has 14 required, case-sensitive main headers in this exact order. `OperationalViews` is the sixth column:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

Imports remain backward-compatible with the legacy 13-header schema that omits `OperationalViews`; those lanes receive no operational-view assignments. New exports always use the 14-header schema. With the current header, every row must include the `OperationalViews` cell, although its value may be empty.

Then include at least one six-column camera group. Use an empty `CameraType0` group when the lane has no camera; additional camera numbers must remain sequential:

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

Each camera group may also include an optional 7th column, `LowBitrateStreamPath0` (or alias `SubstreamPath0`, incrementing sequentially per camera), to enable dual-stream adaptive bitrate (ABR) HLS. CSV exports include this column only when at least one lane camera configures a substream.

The CSV parser imposes no fixed limit on sequential camera groups, but the host must be sized for the total site stream count. The five-frame retained-media gallery caps each event at `8` cameras, `120` megapixels, and `64 MiB` across all five frames per camera (up to `8` cameras per lane at `1080p`, `4` at `5 MP` `3072×1728`, or `2` at `4K` `3840×2160`). Each data row must have exactly the same number of cells as the header. The importer uses a simple comma delimiter: do not put commas or line breaks inside values, even inside quotes. Use unquoted empty cells.

### 6.3 Lane and RPM columns

| Column | Required | Accepted value and effect |
| --- | --- | --- |
| `Name` | yes | Display name. Lane initialization rejects names longer than 12 characters. |
| `UniqueID` | yes | Stable lane identifier. Do not reuse it. A plain suffix becomes an OSCAR lane URN. |
| `AutoStart` | yes | `true` or `false`. Java boolean parsing treats only case-insensitive `true` as true. |
| `Latitude` / `Longitude` | together | Decimal WGS 84 degrees. Leave both empty to omit fixed location. |
| `OperationalViews` | no | Semicolon-separated workstation view keys, for example `north-gate;secondary`. Each key must be 1–63 lowercase ASCII letters (`a`–`z`), numbers, or hyphens and cannot begin or end with a hyphen. Leave empty for no scoped-view assignment. |
| `RPMConfigType` | no | Empty for no initial RPM, or `Aspect`, `Rapiscan`, or `RS350` (case-insensitive). |
| `RPMHost` | with RPM | RPM IP address or DNS name. |
| `RPMPort` | with RPM | Integer TCP port. |
| `AspectAddressStart` / `AspectAddressEnd` | Aspect only | Inclusive Modbus address scan range; both integers. Defaults in the manual form are 1 through 32. |
| `EMLEnabled` | Rapiscan only | `true` only for a VM250/EML lane; otherwise `false`. |
| `EMLCollimated` | Rapiscan only | `true` or `false` for collimation status. |
| `LaneWidth` | Rapiscan only | Lane width in meters. Supply a valid number even when EML is disabled; the manual-form default is 4.82. |

### 6.4 Camera columns

| Column | Accepted value and effect |
| --- | --- |
| `CameraTypeN` | Empty for no camera at this index, or `Sony`, `Axis`, or `Custom` (case-insensitive). |
| `CameraHostN` | Required nonempty camera IP/DNS name. Include `:port` when a non-default RTSP port is needed. Do not include `rtsp://`. |
| `CameraPathN` | Used only by Custom. Start with `/`, for example `/stream1`. Sony and Axis generate their paths. |
| `CodecN` | Used only by Axis. `H264`/`H.264` selects H.264; `MJPEG`/`JPEG` selects Motion JPEG. |
| `UsernameN` / `PasswordN` | Camera credentials when required. Protect the CSV and delete unsecured copies after import. |
| `LowBitrateStreamPathN` (optional; alias `SubstreamPathN`) | Optional 7th column for a camera's native low-bitrate H.264 RTSP substream path (for example, `/cam_01_low` or `/Streaming/Channels/102`) or full `rtsp://` URL. Enables on-demand dual-stream ABR HLS with zero idle sockets and zero server-side software transcoding; leave empty or omit for single-stream cameras. |

The CSV schema does not expose **Camera Video Buffer Length**; cameras imported through CSV use its default value of `0`. Adjust that value later in the camera child configuration if the site requires a buffer.

### 6.5 Minimal examples

One Rapiscan lane with one Axis camera:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

One Aspect lane with two cameras:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

Replace all example addresses and credentials. Avoid spreadsheet software features that silently reformat identifiers, booleans, or decimal coordinates.

### 6.6 Optional side-by-side CAS Rapiscan RPM Edge Proxy (`oscar-rpm-proxy`)

Portals operating OSCAR alongside an existing Central Alarm Station (CAS) can fan out `1–50` Rapiscan RPM TCP feeds in real time (`< 1 ms` latency) inside an isolated `oscar-rpm-proxy` container (`sudo bash oscar.sh rpm-proxy` on Ubuntu Server 24.04 / 26.04 LTS or `.\oscar.bat rpm-proxy` on Windows 11 + WSL 2). OSCAR restarts or upgrades never interrupt the CAS. The proxy supports **Port-Mapped mode** (`11601..11650`) and **Ubuntu Transparent Virtual-IP `:1600` mode**, automatic `SG1..SG3` / `SN1..SN2` setup replay, line-aligned framing, and `<= 4 s` disconnect detection:

- **Ubuntu Server 24.04:** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2:** `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv` followed by `.\oscar.bat rpm-proxy start`

Upload the generated `oscar-proxied-lanes.csv` into OSCAR (**/admin/ → Lanes & CSV → Import CSV → Confirm & Import**) so OSCAR connects to the local `oscar-rpm-proxy` listeners while the existing CAS remains uninterrupted.

## 7. Create a Lane System manually

Manual creation is useful for one lane, unusual hardware, or troubleshooting. Bulk sites should normally use the CSV workflow and then review each lane.

### 7.1 Add, configure, or retire a lane in `/admin/`

In the unified **Admin Console** (`/admin/`), open **Lanes &amp; CSV** and click **Add Lane** (or open **All Modules** → **Add Module** for any registered OpenSensorHub module type):

- **Add Lane / Add Module** creates a top-level module and persists it atomically to `config.json`.
- **Start / Stop / Restart** controls each module's live runtime state directly from the row action buttons.
- **Edit** opens the localized schema-driven configuration dialog (with secret masking, Caution Notices, Danger Zone, and a built-in **Docs** drawer).
- **Retire / Delete Lane (`4.5.5+`):** Deleting a lane stops live ingestion and immediately hides the retired lane from the live **Map** (`/map`), **Dashboard** (`/`), and **Status of Health** (`/health`). Unless **Delete Data on Lane Removal** is explicitly enabled, 100% of the retired lane's historical records (occupancies, alarms, N42 spectra, daily files, and reports) remain preserved and searchable in **Event Log** (`/event-log`), **Event Details**, and **Reports** (`/report`).

![Sensor context menu](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

Select **Lane System** in the module picker.

![Module type picker](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

The picker shows every installed compatible type. The pictured build includes:

| Type | Use |
| --- | --- |
| Lane System | Parent for one RPM and one or more lane cameras; use for normal OSCAR lanes. |
| Mobile Detector System | Trackable RS-350 backpack or OSCAR-MIKE phone with live GPS map trails, alarm popups, and spectroscopy (hides fixed-portal camera, OCR, Extended Occupancy, and WebRelay options). |
| Aspect Sensor Driver | Direct Aspect RPM driver, normally generated inside a lane. |
| Rapiscan Sensor Driver | Direct Rapiscan RPM driver, normally generated inside a lane. |
| RS-350 Radiation Sensor Driver | Direct RS-350 driver; a lane also creates the supporting occupancy process. |
| FFmpeg Video Driver | Direct FFmpeg-compatible camera driver, normally generated inside a lane. |
| RTSP/RTP Camera Driver | Generic RTSP/RTP camera integration; not the Lane System's manufacturer template. |
| OSCAR-MIKE Phone Driver | Direct HTTPS ingest driver for Android OSCAR-MIKE phone units (normally generated inside a Mobile Detector System). |
| SWE Virtual Sensor | Generic sensor built from existing SWE/OSH data. |
| Sensor System | Generic parent system without OSCAR Lane System behavior. |

The available list can change with installed bundles. For ordinary lane setup, select **Lane System**, then use its initial configuration to generate supported children.

### 7.2 General tab

![New Lane System general fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| Field | Guidance |
| --- | --- |
| Module Class | System-managed Lane System implementation. |
| Module Name | Required display name, maximum 12 characters. Use a stable site convention such as `Lane01`. |
| Module ID | Generated local registry ID. Do not copy another module's value. |
| Description | Optional operator description. |
| SensorML URL | Optional URL to a base SensorML description. Leave blank unless the site maintains one. |
| Unique ID | Required stable ID. A suffix such as `lane01` becomes `urn:osh:system:lane:lane01`; a full URN is accepted. Avoid spaces and never reuse a retired lane's ID without a migration plan. |
| Last Updated | Timestamp of the last SensorML-description update; normally left system-managed/empty unless external SensorML is used. |
| Auto Start | Starts the lane automatically when configuration loads. Enable for operational lanes after configuration is verified. |
| Operational View Keys | Optional list of workstation view keys allowed to display this lane. Add each key separately; use 1–63 lowercase ASCII letters (`a`–`z`), numbers, or hyphens, with no leading or trailing hyphen. Leave empty when the lane should have no scoped-view assignment. |
| Extended Occupancy Threshold (min) | Duration in minutes (`1`–`1440`, default `1`) before an active occupancy publishes a `Fault - Extended Occupancy` status observation and increments the lane's `Ext-Occ` fault count. When an extended occupancy completes with a gamma-only alarm (no neutron alarm), OSCAR suppresses it from the live Dashboard queue and automatically adjudicates it as **Code 9998: Extended Occupancy Gamma Alarm**. |
| Vehicle OCR | Optional per-lane container and license-plate recognition (disabled by default, with zero runtime overhead when off). See section 7.5 for per-lane OCR tuning options. |
| RPM Lights & Sound (`WebRelay-Quad`) | Optional per-lane ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) settings (disabled by default): `Operating Mode` (`AUTO`, `PASS_THROUGH`, `MUTED`), `Suppress Extended Occupancy Gamma (Code 9998)`, primary/ancillary relay host and timing parameters, live **Lights & Sound** manual controls (**megaphone speaker icon**) in Admin Console (`/admin/`) and Viewer, and round-trip preservation in `config.csv`. |
| Delete Data on Lane Removal | Defaults disabled so retiring a lane preserves all historical Event Log, alarm, N42, and report records. Enable only if you intentionally want historical records deleted when the lane is removed. |
| Data Source Info | Optional inherited metadata shown by some builds; use only when the site's SensorML/data-source model requires it. |

![Per-Lane Physical RPM Lights & Sound Control (WebRelay-Quad)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>Video guide (#29): Configure &amp; Control Per-Lane Physical RPM Lights &amp; Sound (WebRelay-Quad)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 Fixed Location tab

Enter the lane's latitude, longitude, and optional altitude (height above the WGS 84 ellipsoid, in meters).

If a valid site diagram has already been uploaded, the form displays it. Click the precise lane location and OSCAR calculates latitude and longitude from the diagram bounds. Review the calculated values before saving. You may instead type the coordinates directly.

![Select lane location on the georeferenced diagram](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 Fixed Orientation tab

Orientation uses the local North-East-Down reference frame:

- **Heading** (yaw): rotation about the Z axis, in degrees;
- **Pitch**: rotation about the Y axis, in degrees; and
- **Roll**: rotation about the X axis, in degrees.

Leave the optional orientation unset unless the site uses it. Orientation does not replace the fixed location and does not georeference the diagram.

### 7.5 Lane Options tab

Select **Add** under **Initial RPM Configuration** and the plus/**Add** control under **Initial Camera Configuration**.

![Empty initial lane options](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

The initial options generate child modules when the Lane System initializes. They are not a second live copy of every child setting. After creation, inspect and maintain the generated RPM and camera modules under the lane in the Sensors tree.

#### RPM types

Every RPM type requires:

- **Remote Host**: device IP address or DNS name; and
- **Remote Port**: integer TCP port supplied by the device/site configuration.

Additional options:

| RPM type | Additional fields |
| --- | --- |
| Aspect | **Find Device Within Address Range — From/To**. Required inclusive Modbus scan range; defaults are 1 and 32. |
| Rapiscan | **Enable EML Analysis** only for a VM250/EML lane; **Is Collimated** records collimation status; **Lane Width (m)** defaults to 4.82. When a Rapiscan RPM publishes its daily setup messages (`SG1`–`SG3` and `SN1`–`SN2`) in the daily-file stream, the driver automatically updates its gamma and neutron setup parameters in memory and coalesces any changes into an asynchronous `config.json` update without impacting stream performance or latency. |
| RS350 | No additional initial fields. The lane creates the RS-350 driver and an occupancy process when it starts. |

Do not guess a port or Aspect address range. Confirm it with the device administrator. A failed RPM connection should not prevent independent lanes from operating, but this lane will lack normal occupancy data until its device configuration is corrected.

#### Camera types

Every camera type exposes:

- **Remote Host**: IP/DNS name and, when needed, `:port`;
- **Username** and **Password**: credentials required by the camera; and
- **Camera Video Buffer Length**: FFmpeg input-buffer setting; default `0`. Leave the default unless testing shows the site needs buffering, because a larger buffer can increase memory use and latency.
- **Low-Bandwidth Substream Path (Optional)**: Optional relative RTSP path (for example, `/cam_01_low` or `/Streaming/Channels/102`) or full `rtsp://` URL for the camera's native low-bitrate H.264 substream. Enables on-demand dual-stream ABR HLS on constrained cellular or WAN links with zero idle connections, zero server-side software transcoding, and automatic fallback to the primary stream if unreachable; leave blank for single-stream cameras.

Manufacturer-specific behavior:

| Camera type | Stream behavior |
| --- | --- |
| Sony | Generates `rtsp://[credentials@]<host>:554/media/video1`. Enter the host without a scheme or duplicate port. |
| Axis | Select **H264** (default, generated 640×480 H.264 endpoint with keyframe interval 15) or **MJPEG** (generated 640×480 JPEG endpoint). |
| Custom | Enter **Stream Path**, starting with `/`. OSCAR generates `rtsp://[credentials@]<host><path>`. Include a custom port in the host. An empty path falls back to the default Axis H.264 path and should not be relied on for a custom camera. |

The generated FFmpeg children use TCP, request 24 frames per second, enable HLS output, disable individual video-frame output, use a 5-second connection timeout, and attempt reconnects. Camera capability and network capacity still determine the actual result.

![Configured RPM and camera options](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**Optional per-lane Vehicle OCR:** Open the **Vehicle OCR** tab on a lane only when asynchronous container or license-plate recognition is required (**Enable Vehicle OCR** is off by default, incurring zero runtime overhead on disabled lanes). Configure **Alarms Only** (recommended `true`; when cleared, non-alarm occupancy clips are scanned transiently and deleted immediately after OCR), **Frames Per Clip** (default `6`), **Container Min Confidence** (`0.5`), and **Plate Min Confidence** (`0.6`). Published OCR results archive to `PARQUET_PRIMARY`, and date-organized JPEG crop thumbnails are retained alongside `frame-03.jpg` (`365`-day default, preserving held and operator-adjudicated events).

![Optional per-lane Vehicle OCR configuration](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 Finish and verify

1. Review every tab.
2. Click **Save & Apply** to create or update the lane atomically in `config.json`.
3. Wait for the lane and generated children to initialize.
4. Inspect the lane in **Lanes & CSV** or **All Modules**. Confirm one intended RPM, all intended cameras, and—for RS350—the occupancy process.
5. Correct child configuration if necessary and confirm that each required module reaches **Running / Started**.

For driver-specific details, see the [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan), [Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect), [RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350), and [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg) module documentation.

<details class="oscar-video-guide">
  <summary>Video guide (#17, 32.4s): Configure Vehicle OCR, Compare Multi-Pass Transits &amp; Adjudicate</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.7 Create a Mobile Detector System (`RS-350` Backpack &amp; `OSCAR-MIKE` Phone)

To monitor a wearable **RS-350** backpack or **OSCAR-MIKE** Android phone without fixed-portal vehicle gates, open **`/admin/` → Mobile Detectors** and click **Add Mobile Detector**:

1. Enter **Module Name** (`12` characters or fewer, for example `Walker01`), **Unique ID** (for example `backpack-01`, mapped to `urn:osh:system:lane:backpack-01`), and optional **Operational View Keys**.
2. Under **Detector Connection**, choose **RS-350 Backpack** (ANSI N42.42 XML stream, e.g., `198.51.100.40` port `10110`) or **OSCAR-MIKE Phone** (paired via `oscar_mob_*` QR code; standalone handheld RIIDs such as Kromek D5, RadComm Syclone, or IdentiFINDER upload `.n42`/`.xml` files directly into Secondary Inspection), then click **Save & Apply** and **Start**.
3. The **Mobile Detector System** automatically enables GPS location tracking while keeping fixed RS-350 portals separated and hiding fixed-portal camera, Vehicle OCR, Extended Occupancy (`Code 9998`), and WebRelay options. All mobile location, alarm, and radiometric streams archive automatically into `PARQUET_PRIMARY`.
4. In OSCAR Viewer, **Map** (`/map`) plots live `1 Hz` GPS breadcrumb trails and hotspot alarm popups, **Status of Health** (`/health`) maintains `Online` liveness indoors without GPS (`Indoor / GPS unavailable`), and **Lane View** (`/lane-view`) renders real-time **1,024-channel** RS-350 (`WebID`) and phone-uploaded N42 energy spectra alongside alarm adjudication.

![Mobile Detector System live GPS map trail, alarm hotspots, and spectroscopy view](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>Video guide (#33): Configure &amp; Monitor Mobile Radiation Detectors (RS-350 &amp; OSCAR-MIKE Phone)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### OSCAR-MIKE Android Phone Detectors (`4.5.5+`) &amp; Dedicated `mobile-ingest` Role

Alongside `RS-350` backpacks, `/admin/` → **Mobile Detectors** → **Add Mobile Detector** supports **OSCAR-MIKE Phone** (`PhoneRPMConfig`):

1. Select **OSCAR-MIKE Phone** — no detector host or port is needed because the phone pushes readings over HTTPS to `/sensorhub/buckets/mobile/<laneKey>`.
2. Pair the phone immediately (phone lanes **fail closed** until paired — unpaired lanes show an **Unpaired — uploads blocked** badge and return HTTP `403` to all uploads):
   - **Recommended (`4.5.20+`):** Click **Pair Phone** on the lane row (or in **Users &amp; Access** → **OSCAR-MIKE Mobile Upload Tokens**) to mint a stateless, lane-bound **`oscar_mob_*`** Bearer token and scan the one-time **Pairing QR Code** in OSCAR-MIKE. Direct LAN/air-gapped portals automatically embed the gateway's self-signed SHA-256 SPKI certificate pin; Mode 3 Federation Hub portals omit the local pin so the phone verifies the Hub's public CA certificate.
   - **Legacy Basic Fallback:** In **Users &amp; Access** (`/users`), create a dedicated upload account with the **`OSCAR-MIKE Phone Upload` (`mobile-ingest`)** role (upload-only; cannot sign in to the web UI) and add that username explicitly to the phone lane's **Allowed Users** list.
3. On Mode 3 **Zero-Trust Federation Hub** sites, optionally allow phones to upload through the Hub without joining the WireGuard mesh by running `sudo ./oscar-hub.sh mobile-ingest on <site-slug>` (strict L7 allowlist limited solely to `/sensorhub/buckets/mobile/<lane>`, `18 MB` request-body cap, and stripped SSO/Cookie headers). All mobile ingest paths enforce multi-layer `429` rate limits, `1 GiB`/lane and `8 GiB` mobile quotas (`507` with automatic 90-day linked `.n42` spool cleanup), and strict pre-persist XXE N42 XML validation.

![OSCAR-MIKE Phone Detector Provisioning in /admin and Live Telemetry Popup on /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![Pair OSCAR-MIKE Phone QR Code and Lane-Bound oscar_mob_* Bearer Token Lifecycle](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>Video guide (#43): Configure OSCAR-MIKE Phone Detectors, mobile-ingest Role &amp; Hub Ingest</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو">
  </video>

</details>

## 8. Operate the OSCAR Viewer

Open `https://<oscar-host>/`. The **Dashboard** (`/`, marked by the **four-tile grid icon**) shows lane status, the event table, and the **Map** (`/map` or embedded card, marked by the **map-pin icon**). When a site diagram is configured, it is the top map image and the initial extent matches its uploaded bounds. OSCAR-generated lane markers remain interactive above the diagram; a pin drawn into the source screenshot is only part of the image.

Every OSCAR Viewer console page and top-bar/lane control is paired with a distinct visual icon symbol (and both **Guided Walkthrough**, marked by the **graduation-cap icon**, and **Operator Help (`?`)**, marked by the **circled question-mark (`?`) icon**, include 1-click **Highlight Icon** buttons for **Status of Health** and every other page/tool):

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
| **Lights & Sound (`WebRelay-Quad`)** | `/health` & `/lane-view` | Megaphone speaker icon |

![OSCAR Viewer dashboard](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 Dashboard checks and alarm queue

1. Confirm that every expected lane appears in **Lane Status**. Use **Customize Dashboard** in the Dashboard header when a workstation or Operational View needs to show, hide, or reorder Dashboard cards (**Lane Status**, **Map**, **Event Table**); hidden cards reclaim layout space and preferences persist per workstation/view. When **Lane Status** is collapsed on multi-lane sites, the compact **Collapsed Dashboard Exception Strip** stays visible—showing clickable exception pills (`RPMs offline`, `Cameras down`, `Tampers active`, and `Maintenance`) or `All subsystems nominal` when clear—so operators can inspect affected lanes in a popover and jump directly to **Lane View** (`/lane-view`) or **Status of Health** (`/health`).
2. Confirm that the lane marker is near the expected point on the diagram. The map automatically zooms tightly to the bounding extent of the active lane markers.
3. Use the layer control to compare the site diagram with OSM or Esri when alignment needs verification.
4. Confirm that new occupancies reach the event table and that start/end time, gamma, neutron, and status values are plausible.
5. The dashboard alarm table contains alarming occupancies that have not yet been adjudicated. Two categories of automated dispositions are suppressed from the active dashboard alarm queue and browser notifications at publication (`t = 0`):
   - **Extended Occupancy Gamma Alarm (`Code 9998`)**: When a vehicle occupies a lane for at least its configured `extendedOccupancyThresholdMinutes` (`1`–`1440` min, default `1` min), OSCAR publishes `Fault - Extended Occupancy` on `occupancyStatus`. If that extended occupancy completes with a **gamma-only alarm** (`gammaAlarm = true` and `neutronAlarm = false`), OSCAR suppresses it from the live dashboard queue and automatically adjudicates it as **Extended Occupancy Gamma Alarm** (code `9998`, `username = "AUTO"`). Any extended occupancy that includes a **neutron alarm** (`Gamma-Neutron` or `Neutron`) is **never** auto-adjudicated and remains in the active dashboard queue.
   - **EML Non-Threat (`Code 9999`)**: On Rapiscan VM250 lanes with **EML Analysis** enabled and an EML plugin active, alarms classified by EML as non-threat (`RELEASE`) are suppressed from the dashboard queue and browser notifications, and automatically adjudicated as **EML Non-Threat** (code `9999`) with queryable EML metadata. Alarms classified as `INVESTIGATE` (or occurring without an EML plugin) appear in the dashboard queue as usual.
   - **Preview & Read/Unread Tracking**: Select a row once to open its preview and again to close it; the status cell is color-coded for Gamma, Neutron, or Gamma & Neutron. Unread alarms appear in bold with an indicator dot, and read state is shared per lane across workstations (without affecting **Events**). Use **Unread only** or the time-window presets (`15m`, `1h`, `24h`, `15d` default) to focus the queue.
   - **Acknowledgement & Audio**: Opening an alarm preview or details, adjudicating, or clicking **Acknowledge Selected** / **Acknowledge All** (scoped to the active Operational View, time window, and filters) marks alarms as read. In **Settings** (**gear icon**), operators can also enable **Unread alarm banner** (full unread count across pages) and **Latching alarm audio** (loops until unread alarms in scope are acknowledged).
   - **Global Active Alarm Banner**: Whenever a lane in scope completes a Gamma or Neutron alarm that was not downgraded by EML (`Code 9999`) or extended occupancy (`Code 9998`), a temporary high-visibility banner appears across every OSCAR Viewer page (and triggers fixed-lane alarm audio). Simultaneous alarms render as separate clickable `<Lane> · <Type>` pills sorted Neutron-first—clicking a pill opens `/event-details` directly and clears that pill, hovering or focusing pauses the 30-second timer, overflow above five pills links to `/event-log`, and operators can dismiss individual pills, dismiss all, or toggle **Alarm banner** off in **Settings** (**gear icon**) right beside Desktop Notifications and Alarm Volume.
6. In the preview, review the CPS/NSIGMA chart tabs, the interactive 5-frame retained-media JPEG filmstrip (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`), and each available recorded-camera item. Arrow controls move between media items.
7. Use the expand action to open the full Event Details page. A double-click on a table row also opens Event Details.

<details class="oscar-video-guide">
  <summary>Video guide (#09, 12.9s): Monitor Live 50-Lane Dashboard &amp; Inspect Alarm Rows</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 Quick adjudication on the dashboard

![Dashboard alarm preview and adjudication](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

Use the dashboard form when the chart/video is sufficient and no evidence upload or WebID analysis is needed:

1. Enter **Vehicle ID** when it is known (on lanes with **Container / Plate OCR** enabled, OSCAR automatically fills ISO 6346 checksum-valid container codes or `>= 85%`-confidence license plates unless you have edited the field, and displays clickable suggestion chips with crop previews).
2. Choose one **Adjudicate** code from the grouped list in section 8.5.
3. Set **Secondary Inspection** to **None**, **Requested**, or **Completed**.
4. Add **Notes** that support the decision.
5. Select **Submit**. A success notification identifies the occupancy, and the adjudicated alarm leaves the dashboard alarm queue. Select **Reset** to clear the local form without submitting.

Submitting creates an adjudication record; it does not alter the original detector observation. Do not submit a placeholder code. If evidence, isotope selection, QR capture, WebID processing, or a review of prior decisions is required, expand to Event Details instead.

### 8.3 Events page

![Events list](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

The **Events** page (`/event-log`, marked by the **warning-triangle (`!`) icon** in the Viewer navigation) is the historical list across configured local and federated nodes. It includes all occupancies, not only active unadjudicated alarms. Each row shows the lane and parent node, occupancy ID, start/end time, maximum gamma and neutron count rates, alarm status, and whether an adjudication exists.

- Use the **Vehicle ID** search bar (`Equals`, `Contains`, or `Starts With`) to query normalized ISO 6346 container codes and license plates across both operator adjudications and OCR reads on local and federated nodes (ignoring case, spaces, and hyphens), then select **Compare Passes (`N`)** to open **Vehicle Pass Comparison** for side-by-side analysis, linked adjudication, and 1-click `VEHICLE_INCIDENT` export.
- Expand **Alarm Category Co-Occurrence (UpSet)** (`Show`) to inspect and filter occupancies by category or exact co-occurrence across the active time window (`15m`, `1h`, `24h`, or `15d`). Populated main categories (`Unknown`, `SNM`, `NORM`, `Medical`, `Industrial`, `Gamma`, `Neutron`) appear **first** (`count > 0`) ahead of zero-count categories; click any populated category chip or **Combinations** bar to filter. Rare `SNM` intersections beyond the top 18 columns roll into a clickable crimson **`Other SNM`** column so vertical SNM bars always equal the exact `SNM` total on the left.
- Use **Find event by UUID** to paste the durable event identifier from Event Details, a PDF, or an alarm transfer. OSCAR performs an exact observation lookup rather than requiring a filter chain, then opens that event directly. The identifier is OSCAR's public encoded observation ID; it is labeled Event UUID for operators but is not required to have RFC-4122 UUID punctuation.
- **Columns** shows/hides optional columns; **Filters** opens server-side filters; **Saved Queries** bookmarks reusable filter or Vehicle ID queries in the browser; **Reset Query** clears the active query; **Density** changes row spacing. Filters, counts, pages, and bulk selection apply to the complete matching server-side result set, not only the currently visible page.
- Build filter groups with **All conditions (AND)** or **Any condition (OR)**, and nest groups when a workflow needs both. Up to 20 rules and three group levels are supported. Node and lane conditions choose the streams to query; occupancy ID, time, gamma/neutron maxima, alarm status, adjudication state, and adjudication code conditions are sent to the server for each applicable lane. Applying a filter returns to page 1.
- Use the operators offered for each field: times support before, after, and between; numeric values support inclusive limits, between, and exact match; status supports None, Gamma, Neutron, or Gamma & Neutron; and adjudication supports Yes, No, **EML Non-Threat**, and empty/not empty. **Adjudication Code** supports equals, does not equal, is any of, is empty, and is not empty across built-in codes `1–11`, automated **Code 9998: Extended Occupancy Gamma Alarm**, automated **Code 9999: EML Non-Threat**, and configured **Custom Disposition Codes**.
- Check individual unadjudicated alarms, or select **Select all filtered alarms** to freeze the complete eligible result set at the current load time, including other pages. You may then clear individual rows. Bulk adjudication applies one code, secondary-inspection state, optional vehicle ID, and notes to the selection; it processes at most six events concurrently. It does not attach evidence or isotope selections; use Event Details when those are required.
- Review the count and warning before submitting. Successful events leave the alarm queue or show as adjudicated. Failed events remain visible and selected, and **Retry failed** retries only those failures. If OSCAR cannot enumerate the full filtered result, it selects nothing rather than silently adjudicating a partial set.
- **Bulk-adjudication guardrails &amp; multi-actor provenance:** Every adjudication records submission mode (`EVENT_DETAILS`, `QUICK_VIEW`, or `BULK_UI`), batch identifier and size, and operator dwell time without modifying the detector record schema. OSCAR tracks initial triage separately from later re-adjudications and supervisor reviews, and flags high bulk ratios, rapid timestamp bursts, or bulk neutron clearances inside Operator Assessment.
- Results are newest first and paged 15 at a time. The footer advances between pages. Counts cover the occupancy streams currently reachable from every configured node.
- Select a row for the preview. Double-click it, or choose the row's **Details** action, to open Event Details.
- If a federated node or lane is unavailable, its rows/count may be incomplete; correct node connectivity and refresh rather than assuming that zero means no events.

![UpSet Alarm Category Co-Occurrence with Populated-First Category Filters and Other SNM Rollup](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>Video guide (#12, 27.0s): Filter Event Log by UpSet Categories, Vehicle ID, Adjudication Code &amp; Event UUID</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 Event Details

![Event Details summary, charts, and video](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

The page can include:

- Event UUID plus lane, occupancy, time, alarm status, speed, and other captured fields;
- gamma, threshold, neutron, and supported RS-350 charts, including **Show Individual Detectors** (which combines non-summed gamma detectors `G1`–`G4+` onto one multi-line chart and non-summed neutron detectors `N1`–`N4+` onto a second chart, with a persisted **Separate Plots (Accessibility)** toggle that splits each detector into its own chart for color-blind accessibility);
- the 5-frame retained-media JPEG filmstrip (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) and recorded video for the event window;
- **Daily File Output** messages for the occupancy window (served seamlessly across both today's active journal and completed-day published CSVs, including midnight-straddling windows), **EML Automated Analysis** metadata (when evaluated by EML), **WebID Analysis Results**, and the complete append-only **Logged Adjudications** history;
- uploaded evidence and spectroscopic QR evidence;
- optional WebID analysis and manual isotope selection;
- vehicle ID, notes, secondary-inspection status, and adjudication code; and
- **Export as PDF** for the rendered event report.

Use **Copy UUID** when another operator needs to search for the same event. **Copy direct link** creates a node-qualified URL that opens the event without replaying the Events filters; the active operational-view key is retained. A direct link succeeds only while the source observation is retained, the configured node remains reachable, and the current operational view authorizes that lane. OSCAR fails closed when the identifier belongs to a non-occupancy stream or a lane outside the active view.

Use **Back** (or **Back to Filtered Events** / **All Events** when opened from a filtered Events query) to return to the originating list without rebuilding your query. **CPS** and **NSIGMA** select the gamma chart presentation when both are supported. The video arrows move through camera recordings. **Export as PDF** invokes the browser print dialog for the currently rendered Event Details page; choose the browser's PDF destination to save it. The visible Event UUID is included in that PDF. For a just-arrived live event, PDF and QR export remain unavailable while OSCAR resolves the stored Event UUID; if automatic resolution fails, select **Retry** or reopen the event from **Events**. This is separate from the server-generated reports in section 10.

Available data depends on detector type, camera health, retention, event age, user permissions, and WebID connectivity. A missing panel is not proof that the event had no data; verify the lane, stream, camera, and retention status.

<details class="oscar-video-guide">
  <summary>Video guide (#13, 40.5s): Review Retained 5-Frame Media, Daily File Output &amp; Adjudicate</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 Complete adjudication and evidence workflow

![Event Details evidence and adjudication](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

The lower half of Event Details contains three related areas:

- **WebID Analysis Results** lists timestamp, isotope name/type, confidence and confidence text, count rate, isotope text/count, warning count/text, chi square, detector response function (DRF), error message, and estimated dose. Long text has **Read more**.
- **Logged Adjudications** lists occupancy, timestamp, user, code, feedback, isotopes, evidence paths, secondary-inspection state, and vehicle ID. Evidence paths open the stored object when the node is reachable.
- **Evidence Collection** and **Adjudication Form** create a new decision. A later submission adds another logged record; it does not silently rewrite the earlier one.

#### Evidence Collection

1. Select **Upload Files** to add one or more files. OSCAR does not impose a browser file-type filter here; follow site policy and never upload unrelated or untrusted material.
2. For a spectrum that should be analyzed, enable **WebID**, select a DRF supplied by the Sandia Full Spectrum service, choose **Foreground** or **Background**, and—only for a foreground—optionally enable **Synthesize Background**. A foreground/background pair is submitted together when both are supplied.
3. Select **QR Scanner** to capture spectroscopic text with the device camera. Grant camera permission, scan one or more codes, review/delete captures, configure the same WebID/DRF/spectrum options, then select **Done**. QR captures become text evidence files when submitted.
4. Select **Upload to WebID** to process configured, not-yet-uploaded WebID evidence (`.n42`, `.spe`, `.spc`, or `.xml`) before the final adjudication. The button stays disabled when nothing eligible is selected. Network access to the configured bucket endpoint is required; if the remote Sandia Full Spectrum service is unreachable or offline, OSCAR automatically falls back to local photopeak nuclide identification.
5. Review returned rows. In the form, **WebID Evidence** can select one or more results; **Use Selected Result** applies their isotope findings. The operator remains responsible for the final decision.

Deleting an item before submission removes it only from the pending form. After upload, use the recorded evidence path and the site's evidence-retention procedure; do not assume browser removal deletes server evidence.

#### Adjudication Form

1. Enter **Vehicle ID** if known.
2. Select exactly one adjudication code. Select zero or more **Isotopes**; **Unknown** is mutually exclusive with named isotopes. Available named choices are Neptunium, Plutonium, Uranium-233/235/238, Americium, Barium, Bismuth, Californium, Cesium-134/137, Cobalt-57/60, Europium-152, Iridium, Manganese, Selenium, Sodium, Strontium, Fluorine, Gallium, Iodine-123/131, Indium, Palladium, Technetium, Xenon, Potassium, Radium, and Thorium.
3. Add **Notes** and select secondary inspection: **None**, **Requested**, or **Completed** (automatically pre-selected to **Completed** when a spectroscopic `.n42`, `.spe`, `.spc`, or `.xml` file or QR capture is attached, unless you manually override it; completed spectroscopic submissions count toward spectroscopic secondaries).
4. Select **Submit**. Review the confirmation dialog, including code/group, vehicle, isotopes, notes, inspection state, uploaded files, and QR records. Select **Confirm and Submit** to send, or return to correct the form.
5. Confirm the success message and the new **Logged Adjudications** row. If submission fails, preserve the form, verify that the lane's adjudication control stream and node are reachable, and retry only after resolving the cause.

**Multi-pass Vehicle ID search, comparison, and linked adjudication:** When a vehicle re-transits a gross-counting RPM or proceeds from a primary Rapiscan/Aspect lane to a secondary spectroscopic RS-350 lane—on the same node or across federated nodes—use **Vehicle Pass Comparison**. Open it from the **Vehicle ID** search bar on **Events** (matching operator entries and OCR reads regardless of case, spaces, or hyphens) or from the **Related Vehicle Passes** banner in **Event Details**:

- **Multi-Pass Co-Occurrence (UpSet) Chart:** Summarizes alarm and source-category intersections across all alarming passes; click any subset to filter the pass list.
- **Chronological Pass Alignment:** Compares elapsed time deltas, peak gamma/neutron counts, EML and RS-350/WebID isotope findings, retained keyframes and OCR crops, and on-demand overlaid radiation profile traces.
- **Linked Adjudication & Incident Export:** Adjudicate multiple open alarms together (with 1-click application of spectroscopically confirmed isotopes) and export a consolidated **Vehicle Incident Report (`VEHICLE_INCIDENT`)**.

![Multi-pass vehicle comparison, radiation profile overlay, and linked adjudication](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### Adjudication codes

| Group | Codes |
| --- | --- |
| Real Alarm | 1 Contraband Found; 2 Other |
| Innocent Alarm | 3 Medical Isotope Found; 4 NORM Found; 5 Declared Shipment of Radioactive Material |
| False Alarm | 6 Physical Inspection Negative; 7 RIID/ASP Indicates Background Only; 8 Other |
| Test/Maintenance | 9 Authorized Test, Maintenance, or Training Activity |
| Tamper/Fault | 10 Unauthorized Activity |
| Other | 11 Other |
| Automated | 9998 Extended Occupancy Gamma Alarm (system-generated when an occupancy reaches or exceeds the lane's extended-occupancy threshold and completes with a gamma-only alarm and no neutron alarm); 9999 EML Non-Threat (system-generated when EML classifies an alarm as non-threat; includes release/investigate probabilities, model/collimation metadata, and source breakdown in **Event Details**) |

Use site procedure—not convenience—to choose a code.

### 8.6 Transfer an alarm by QR code in an air-gapped environment

OSCAR can package a compact alarm summary in one QR code without contacting an Internet service. The export includes source node and lane, the Event UUID and human-readable occupancy ID, event times, status and maxima, compact adjudication metadata when present, and downsampled gamma, neutron, and threshold chart data. It does **not** include video, evidence files, spectra, or every original chart sample. New exports require a resolved Event UUID; imported legacy version-1 packages without one remain readable and are labeled accordingly.

To export:

1. Open an alarm preview on the dashboard or open **Event Details** and select **Export alarm QR**.
2. Wait while OSCAR reads the event-window observations. The dialog reports exported/original gamma and neutron point counts.
3. Let the receiving device scan the displayed code, select **Download QR image** to move a printable PNG, select **Download alarm file** to save the same package as `.oscar-alarm.json`, or select **Share alarm**. If the browser cannot share files, OSCAR downloads the file instead.

The sampler keeps both endpoints, global minima/maxima, gamma points on both sides of threshold crossings, and local bucket minima/maxima before reducing the remaining points. Values are rounded to three decimal places. The package records a SHA-256 digest of the complete source series so a later system with those full data can compare them, but the omitted samples cannot be reconstructed from the QR code.

To receive:

1. Open **Alarm Transfer** (`/alarm-transfer`, marked by the **QR-scanner icon**) from the Viewer navigation.
2. Use **Start camera scan**, **Scan QR image**, **Import alarm file**, or paste the `OSCAR-ALARM:1:` transport text. Camera scanning requires browser permission and a secure HTTPS context; image/file import remains available when camera access is prohibited.
3. OSCAR decompresses the package, enforces size and chart-data limits, verifies its SHA-256 transfer digest, and redraws the downsampled charts.
4. Confirm the node, lane, Event UUID, occupancy, times, status, and charts, then download or share the received alarm file if authorized. The UUID can locate the original only on an OSCAR system that still retains and authorizes that source observation; importing the package does not create a new server event.

> **Security boundary.** The package is compressed and integrity-checked, but it is neither encrypted nor digitally signed. The digest detects corruption; it does not identify the sender because a person who changes the content can compute a new digest. Treat imported data as a portable preview, independently confirm its source before operational use, and transfer it only through media and devices approved by site policy.

<details class="oscar-video-guide">
  <summary>Video guide (#14, 25.2s): Export Signed Alarm QR &amp; Verify Offline on Air-Gapped Transfer</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 Monitor Status of Health

Open **Status of Health** (`/health`) with the **heart-pulse monitor icon** in the Viewer navigation (or use **Highlight Icon** inside **Guided Walkthrough** or **Operator Help (`?`)** to spotlight it on screen). The page displays one row for every lane visible in the current scope; `/health?view=<key>` limits it to the assigned operational view, and lanes with WebRelay enabled also expose the **Lights & Sound** action (**megaphone speaker icon**).

- **Connections** reports the RPM and each configured camera as **Online**, **Offline**, or **Waiting**. Waiting means no usable current connection value has arrived and is not counted as healthy.
- **Fault status** reports gamma high, gamma low, neutron high, tamper, and extended occupancy as **Fault**, **Clear**, or **Unknown**. Missing or failed telemetry stays Unknown and is never counted as healthy or shown as clear.
- **Current occupancy** uses the Lane System's canonical `occupancyStatus` stream to show a stable elapsed time across Rapiscan, Aspect, and RS350 RPMs.
- **Last update** is the browser-local time of the latest connection or fault update for that row.
- **Gateway TLS certificate banner** appears automatically at the top of `/health` (via `GET /sensorhub/oscar/diagnostics/tls-status`) only when the active HTTPS gateway certificate is within `30 days` of expiry (warning), within `7 days` (critical), or expired, prompting administrators to renew it with `sudo bash oscar.sh refresh-tls` (Ubuntu) or `.\oscar.bat refresh-tls` (Windows 11).

Each lane configures a server-side **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`, `1` through `1440` minutes, default `1` minute) in Admin Console (`/admin/`) (**Lane Sensor System > General > Extended Occupancy Threshold (min)**). When a vehicle occupies a lane for at least that threshold, the lane publishes `Fault - Extended Occupancy` on `occupancyStatus`, activates the **Extended occupancy** indicator, and increments the lane's `Ext-Occ` fault count in National Statistics and Lane Reports until the lane clears. If that extended occupancy completes with a **gamma-only alarm** (`gammaAlarm = true` and `neutronAlarm = false`), OSCAR suppresses it from the live Dashboard queue and automatically adjudicates it as **Code 9998: Extended Occupancy Gamma Alarm** (`username = "AUTO"`), whereas any extended occupancy with a neutron alarm remains an active alarm requiring operator adjudication. On `/health`, operators can also enter a browser-local value from 1 through 1440 minutes in **Extended occupancy threshold** to immediately re-evaluate elapsed occupancy display in that browser without altering server observations, adjudications, or reports.

Rapiscan tamper messages report transitions rather than a periodically repeated snapshot. The [DOE/PNNL Rapiscan maintenance guide](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf) specifies that the RPM sends `TT` once when a monitored door or power condition enters tamper and `TC` once when the condition clears. By OSCAR policy, every newly established Rapiscan connection publishes a **Clear** tamper baseline before processing device messages. A later `TT` immediately changes it to **Fault**, and a later `TC` restores **Clear**. A missing or unreadable tamper datastream remains **Unknown**.

After upgrading, confirm that each Lane System publishes `occupancyStatus` and each RPM and FFmpeg camera publishes connection status. Stop and restart an approved test camera and verify Offline then Online. Confirm unavailable fault telemetry remains Unknown, then exercise gamma, neutron, tamper, and long-occupancy tests only under the site's approved hardware procedures.

<details class="oscar-video-guide">
  <summary>Video guide (#15, 10.2s): Monitor RPM/Camera Status of Health &amp; Georeferenced Site Map</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Predictive Subsystem Health ("Long-Term Status of Health")

Alongside real-time connections and active faults, **Status of Health** (`/health`) embeds the **Subsystem Health** console to detect multi-day and multi-month degradation across portal detectors, cameras, OCR, mobile units, networking, host storage/thermals, UPS power, and portal controllers. All UI panels and `SUBSYSTEM_HEALTH` reports read strictly from bounded monthly shards under `<stateDir>/subsystem-health/` (`0` DuckDB queries on HTTP requests, `0` growing SQL indexes).

- **Subsystem KPI cards &amp; domain tabs:** Summary KPI cards and chips track healthy, faulted, disconnected, and awaiting-telemetry lanes across the active Operational View. Filter the **Subsystem Health** console across **All**, **Detectors &amp; Lanes**, **Network &amp; Integrations**, and **Host &amp; Storage** (you can also place the **Subsystem Maintenance** widget on a Custom Dashboard). When benign rainfall washout occurred within the trailing `6` hours, an informational weather notice appears while reminding operators that secondary inspection still applies during active faults.
- **Historical Rollup Backfill banner:** On multi-year or upgraded sites, OSCAR automatically indexes up to `120` months (`10` years) of sealed Parquet archives newest-first on a single memory-capped (`256 MB`) background thread. Recent 90-day diagnostics appear first while older years continue filling; administrators can **Pause**, **Resume**, **Retry**, or **Rebuild Historical Rollups** without disrupting live monitoring.
- **50-Lane Fleet Health Matrix:** Displays daily health across `30` or `90` days for every lane in scope using both color and accessible symbols (`·` OK, `i` Advisory, `!` Maintenance, `×` Critical, `–` Offline) so degrading lanes stand out immediately at 50-lane scale.
- **Plain-Language 4-Language Diagnostics:** Every built-in maintenance issue presents a translated plain-language title, observed telemetry readout, operator impact, possible causes, and recommended checks in the chosen language (`en`, `es`, `fr`, `el`). The technical code (`DIAG-*`) stays tucked in a compact footer chip for engineering reachback.
- **Active Maintenance Indicators &amp; `Diagnosed by:` provenance:** Each card shows severity (`ADVISORY`, `MAINTENANCE`, or `CRITICAL`), target lane or host, equipment family, Layer 2 advisor badge, and exact rule provenance (`Diagnosed by:` / `ruleId@version`, e.g., `oscar.builtin.gamma.baseline-drift@4.1.0`). Cards include a 72-hour sparkline against the site median and drill-down buttons (**Inspect Lane Trends** and **Open Event Log** for fixed lanes; host, network, and mobile cards remain on `/health`). Simultaneous multi-lane network drops group into a dedicated **Correlated Multi-Lane Outages** card.
- **Bulk Multi-Select Maintenance Triage:** Check individual issue rows or a group-header **Select All** checkbox (up to `100` issues at once) to open the sticky bulk action bar. Apply **Defer to Maintenance**, **Snooze** (`24h`, `7d`, `30d`), **Dismiss at Baseline**, **Resolve**, or **Reopen** in one batch with a shared note and optional per-target service annotations.
- **Single-Issue Triage &amp; Smart Re-Arming:** Select **Acknowledge / Resolve** on any card to apply the same states and optionally log a service marker (`Calibration`, `Hardware Replace`, `Cleaning &amp; Alignment`, `Network Fix`, `Firmware Update`, `Other`). **Defer to Maintenance** hides an ongoing issue from the main Dashboard exception strip indefinitely while keeping it open on `/health` until repaired (`RESOLVED`). **Mark Resolved** applies a post-resolution telemetry cutoff so pre-repair history never immediately re-triggers the alert, while new post-repair recurrences re-arm it to `ACTIVE`. Enable **Include snoozed / dismissed / resolved** to review history (`RESOLVED` items stay visible `90` days); deferred, snoozed, and dismissed issues immediately re-arm to `ACTIVE` if severity escalates or the fault rate doubles (`>= 2.0x` baseline).
- **Lane Trend Drawer (`Long-Term Baseline &amp; Diagnostics` on `/lane-view`):** Select **Inspect Lane Trends** to open a lane's `7d / 30d / 90d` diagnostic view featuring three synchronized charts—gamma baseline vs. site peer envelope (`p25–p75`) overlaid with Before/After maintenance annotations, a 24-hour diurnal clock heatmap, and an event burst barcode—plus **Log Maintenance Action**. Below the short-term trends, the **Seasonal &amp; Year-over-Year Analysis** panel plots up to `120` months (`10` years) of clean monthly quiet pre-dawn (`02:00–05:00` local) vs. peak afternoon (`12:00–16:00` local) baselines, stationary within-hour 1 Hz Fano ratios, and same-calendar-month year-over-year comparisons supporting Rule #20 (`DIAG-GAMMA-SEASONAL`).
- **Mobile Detectors &amp; Host Health panels:** **Mobile Spectroscopic Units** tracks battery runtime decay, K-40 stabilization/drift, FWHM resolution, RTC clock skew, and GPS fix health for `RS-350` and `Kromek D5` units (omitting fixed-lane drill-downs). **Host Hardware &amp; Storage Health** reads `/run/oscar-host-health/status.json`—published by the read-only Host Health Agent (`sudo bash oscar.sh host-health install|snapshot|status` on Linux; `.\oscar.bat host-health install|snapshot|status` on Windows 11)—to surface NVMe/USB SSD SMART wear, disk burn forecast to `85%`, CPU thermal throttling, NIC link speed/errors, NTP offset, verified backup age, and TLS expiry.
- **Assessment Rules &amp; Advisors &amp; Visual 20-Rule Threshold Editor (Runtime Extension Domain #8):** Expand **Assessment Rules &amp; Advisors** on `/health` to inspect all registered Layer 1 rules (`Built-In` vs. `Plugin`), priority, enabled state, and clamped parameter ranges alongside Layer 2 advisors. Administrators can toggle rules and tune all 20 built-in thresholds visually in the browser **Visual 20-Rule Threshold Editor**, or hot-swap upgrade-safe `.json` rule packs (`org.oscar.diagnostics-pack` v1), custom `.jar` SPI rule/advisor plugins, or hybrid `.zip` bundles under **Runtime Extensions** (`/extensions?tab=diagnostics`, **puzzle-piece icon**) **-> Predictive Maintenance**. Every upload enforces strict pre-activation validation with zero downtime, persists in `/var/lib/oscar/extensions/diagnostics/`, and offers 1-click **Reset to Shipped Default**.
- **Automated Post-Maintenance Before/After Verification:** Every logged service annotation automatically compares trailing `7`-day pre-service against `7`-day post-service rollups across Lane, Mobile, Host, and Network scopes. OSCAR displays verified outcome chips (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, or `INSUFFICIENT_DATA`) and actionable escalation guidance on `/health` and inside `SUBSYSTEM_HEALTH` reports.
- **Instant Multi-Year Operational Analytics:** Backed by immutable cached closed-month operational summaries (`0` SQL index growth, `0` DuckDB opens), `GET /sensorhub/oscar/diagnostics/operational-analytics` delivers multi-year throughput, exclusive alarm breakdowns, 3-decimal `99.x%` RPM and camera uptime SLAs, a `24×7` shift-staffing heatmap, and `> 8 kph` speed compliance (strictly excluding `> 100 kph` photo-beam artifacts). Export complete workbooks and PDFs using the streaming `OPERATIONAL_ANALYTICS` report (Section 10).
- **Operator Assessment &amp; Oversight:** Compact monthly operator rollups (`0` DuckDB opens) power Local and National View Oversight Panels showing per-operator initial triage latency, disposition distributions, bulk-adjudication guardrails, multi-actor initial triage vs. re-adjudication/supervisor review, and attention flags, alongside streaming 4-format `OPERATOR_ASSESSMENT` reports.
- **`SUBSYSTEM_HEALTH` reports, Fleet Reliability Export &amp; Cross-Site Benchmarking:** Generate formal **Subsystem Health &amp; Maintenance History (`SUBSYSTEM_HEALTH`)** reports (`PDF`, `CSV`, `JSON`, `Excel (.xlsx)`) in **Report Generator (`/report`)** (Section 10). Administrators can also open **Fleet Reliability Export** from `/health` or `/report` to download a voluntary, de-identified JSON package (`30`, `90`, or `365` days) after reviewing the live Privacy Verification Gate and exact read-only JSON preview—confirming zero IPs, hostnames, coordinates, or operational records leave the site. To compare equipment models and mobile firmware across multiple sites offline, administrators aggregate up to `50` voluntary exports through `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` (enforcing the mandatory Privacy Verification Gate with zero PII, IP, GPS, media, or free-text leakage) and inspect normalized fleet reliability trends in `/national-summary`.
- **Maintenance Handoff (NMT / Air-Gapped QR &amp; Closed-Loop Service Receipts):** Export Ed25519-signed maintenance handoff packages (`org.oscar.maintenance-handoff` v1) as JSON, formula-safe CSV, or multi-frame Alphanumeric QR (`OSCAR-MH:1:`) via `/sensorhub/oscar/diagnostics/handoff/package`, alongside this site's verifiable public key (`/handoff/public-key`, JSON or PEM), for handoff to external maintenance systems such as NMT. Once field technicians complete service, operators or administrators can preview (`dryRun`) and idempotently import signed/structured Closed-Loop Service Receipts (`org.oscar.service-receipt` v1 JSON or `OSCAR-SR:1:` QR) via `/handoff/import-receipt` to record service annotations and resolve or defer matched indicators without duplicate entries.

##### Built-in Maintenance Indicators (All 20 Rules)

OSCAR cross-normalizes lanes against the site hourly median whenever at least `4` portal lanes report gamma telemetry (`SELF_BASELINE` fallback on smaller sites) and automatically suppresses rainfall washout hours from gamma hardware alerts and site AC outages from per-lane tamper chatter:

| DTC Code &amp; Severity | What It Detects (Plain Language) | Key Default Thresholds &amp; Windows |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | Cohesive all-channel `Rn-222 -> Pb-214` rainout gamma rise while neutrons stay flat, decaying back within hours; suppresses false gamma alerts during rain. | Gamma `>= 1.15x` prior `6h` median; neutron within `10%`; decays `<= 8h` (`24h` window). |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | Repeated 24-hour thermal/PMT diurnal gamma swing on clean non-rainfall days exceeding limit or `>= 3x` site peer median. | Peak-to-mean swing `> 20%`; `>= 3` consecutive or `>= 5` total days in `7d`. |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Dual-horizon clean-hour gamma baseline drift: 14-day sustained step shift (peer-suppressed for site-wide shifts, with 6h post-tamper check) or 45–180d peer-normalized monotonic quartile aging ramp. | `14d` step `>= 15%` (`25%` Maintenance); `45–180d` ramp `>= 8%` (`15%` Maintenance), `>= 45` clean days. |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | Single gamma channel (`g1..g4`) diverging from its 3 siblings, or Master (`g1+g2`) vs. Slave (`g3+g4`) pillar imbalance on clean hours. | Divergence `> 20%` sustained for `>= 12h` in `24h`. |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | Poisson-aware (`5.5σ`/`4.5σ`) bidirectional HV swings paired with Fano noise gating, excess Fano ratio, peer-gated stuck/dead scaler (`Fano < 0.05` vs. Poisson peers), or repeated Gamma Low (`GL`) faults. | `highFano > 6.0` (or `> 3.0` with swings), `>= 6` bad hours in `24h`; `GL >= 3` (`24h`) or `>= 5` (`7d`). |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | Repeated `>= 10%` background dips paired with sub-threshold gamma alarms from parked vehicles shielding detectors during background updates. | `>= 3` dip events AND `>= 3` sub-threshold gamma alarms in `7d`. |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | Recurring non-rainfall quick-recovery Gamma High (`GH`) faults clustered by 8-hour UTC shift (e.g., adjacent X-ray/NII interference). | `GH >= 3` (`24h`) or `>= 5` (`7d`) returning within `+-5%` in `<= 5 min`. |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | Single-channel He-3 HV corona spike bursts (`>= 8` count floor and `>= 5x` siblings) or early-morning (`04:00–08:00 UTC`) moisture elevation vs. midday baseline. | `>= 5` spikes across `>= 2h` (or `>= 8` in `1h`); morning/midday `>= 1.35x` across `>= 2d` in `7d`. |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Sustained 14-day neutron rate shift (peer-suppressed for site-wide shifts on `>= 4`-lane sites, with absolute `nps` floor) or prolonged abnormal neutron Fano ratio (`> 3.0` or `< 0.15`). | Shift `>= 25%` (`40%` Maintenance) AND `>= 0.30 nps`; or `>= 24` abnormal-Fano hours in `14d`. |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | Simultaneous (`<= 5 s`) gamma + neutron alarms where Master-pillar neutrons dominate Slave (`(n1+n2) >= 4 * (n3+n4)`), indicating RF/relay crosstalk. | `>= 3` Master-only simultaneous events in `7d`. |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | Single-lane high-frequency cabinet tamper switch chatter with short active dwell; suppressed automatically during site AC outages. | `>= 5` transitions with median dwell `< 30 s` in `24h`. |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | Site AC power outage (`>= 2` lanes tampering within `30 s`), 5–9h backup depletion before RPM disconnect, or short backup battery survival. | `>= 2` simultaneous lanes; short battery survival `< 120 min` (`7d` window). |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | Dead occupancy sensor (`0` occs/48h vs. active peers), stuck alarming (`MAINTENANCE`), `< 1 s` ghost triggers, missing speed, high modal speed (`> 100 kph` excluded), or peer-normalized gamma alarm rate. | Stuck `>= 85%` (`24h`), ghosts `>= 20` (`24h`), missing speed `>= 40%` (`7d`), modal speed `> 16 kph`, alarm rate `>= 3%` (`7d`). |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | Camera RTSP disconnect churn/outage (filtering simultaneous multi-lane restart floors), nighttime IR low luminance (`>= 80%` across `>= 2` nights), OCR P50 confidence drop, or WebRelay error bursts. | `>= 6` drops or `>= 900 s` offline (`24h`), OCR ratio `<= 0.75` vs. `6d`, WebRelay errors `>= 5` (`24h`). |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | Mobile `RS-350`/`Kromek D5` battery runtime decay, slow K-40 stabilization or lock losses, K-40/FWHM spectroscopic drift, RTC skew, or `>= 50%` GPS fix loss. | Runtime `< 480 min` or `>= 30%` 30d decay; `stabP95 > 300 s`; `|K-40| >= 2%`; `|RTC| > 30 s`. |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | Correlated `>= 3`-lane drops within `<= 3 s` (`CRITICAL` at `>= 5` lanes or with NIC trouble), NIC speed downgrade or hardware RX/TX errors (separated from benign RX drops), NTP drift, Cargo UFF SMB stalls, or tunnel churn. | Hardware NIC errors `>= 100` (`24h`), `|NTP| > 500 ms`, UFF latency `> 5000 ms`, tunnel drops `>= 6` (`24h`). |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | NVMe/USB SSD SMART wear or media errors, CPU thermal throttling, disk usage or burn projection to `85%`, stale backup (`> 48h`), or gateway TLS expiry. | SMART wear `>= 80%`, disk `>= 85%`, projection `<= 30d`, throttling `>= 3h` (`24h`), TLS `<= 30d`. |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | Host UPS `replaceBattery` fault (`CRITICAL`), utility brownouts (`< 105 V`), repeated on-battery transfers, or 30d full-charge runtime decay (`CRITICAL` at `>= 50%`). | `>= 5` brownouts (`30d`), `>= 3` transfers (`7d`) or `>= 5` (`30d`), runtime decay `>= 30%` (`30d`). |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | Controller `SG2` detector mask drop (`MAINTENANCE`), setup edits, isolated mid-day power cycles, or midnight clock skew; filters out `>= 3`-lane site rollovers. | Site rollover `>= 3` lanes, clock skew `15–120 min`, `>= 3` isolated reboots (`7d`) escalates to `MAINTENANCE`. |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | Multi-year (up to `120` months) seasonal &amp; Year-over-Year detector stability: same-calendar-month quiet pre-dawn (`02:00–05:00` local) baseline drift, excessive/widening annual seasonal amplitude, or YoY stationary within-hour 1 Hz peak-window (`12:00–16:00` local) Fano noise degradation with peer normalization. | YoY drift `>= 10%` (`18%` Maintenance); annual amplitude `> 25%` (`35%` or `>= 3x` peers Maintenance) or YoY widening `>= 8 pp`; YoY peak Fano delta `>= +0.40` &amp; `>= 1.60` (`>= 9` clean months / `>= 2` matched YoY months). |

For full rule formulas, false-positive suppression guards, tunable `[min, max]` bounds, and custom Layer 1/Layer 2 `ServiceLoader` SPI templates, see the [Predictive Subsystem Health Developer Guide](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md). OSCAR continuously validates these built-in rules in CI with a multi-seed **Monte Carlo Poisson Ground-Truth Verifier** across 24 simulated lanes and 9 fault archetypes (`100%` planted-fault recall and `0` clean-lane false positives).

![Maintenance Issues tab on Status of Health showing bulk triage controls, an expanded Sustained Gamma Background Drift card with the Verified Improved chip, and the Post-Maintenance Verification Before vs. After Telemetry Comparison table](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![Fleet Matrix & Mobile tab displaying the 14-day 50-lane Fleet Health Matrix](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![Host, Power & Rules tab displaying read-only Host Hardware & Storage Health telemetry with live Windows 11 WSL 2 VHDX active ext4 and reclaimable slack breakdown, the Windows Maintenance Guidance banner, HTTPS Gateway Certificate status, and the Zero-SSH Host Administration Console](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>Video guide (#37, 70s): Triage Predictive Subsystem Health, Post-Maintenance Verification &amp; Fleet Matrix</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Native UPS Monitoring &amp; Active Power-Loss Alerts

When host UPS monitoring is configured, **Status of Health** (`/health`) displays a live **UPS Power** status card reading host-published power snapshots over a secure read-only mount (with zero container privilege escalation). Deployments without UPS monitoring configured remain in `UNCONFIGURED` state and display **nothing** on `/health` or in the top navigation bar.

- **`ONLINE` (`Online (AC Power)`):** Shows a calm summary card on `/health` with battery charge percentage, estimated runtime, load percentage, and an expandable **UPS telemetry &amp; shutdown policy details** section (model, UPS name, driver, input voltage, auto-shutdown status, battery/runtime thresholds, host power-off setting, and last heartbeat).
- **Active alert states (`ON_BATTERY`, `LOW_BATTERY`, `SHUTTING_DOWN`, `COMMS_LOST`, `STALE`):** Display a compact, single-row global **UPS Power Alert** banner across the top of every OSCAR Viewer page and highlight the `/health` **UPS Power** card (alongside **Overload** or **Replace Battery** warnings when reported by the UPS). If host telemetry stops updating for more than `90 s`, OSCAR elevates the status to `STALE` (`Telemetry Stale`) while always preserving an active `SHUTTING_DOWN` warning.
- **Host CLI &amp; database-safe controlled shutdown:** Configure and verify UPS monitoring from the deployment folder with `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate` (Ubuntu/Linux) or `.\oscar.bat ups configure|status|shutdown -DryRun|simulate` (Windows 11). Both `shutdown --dry-run` / `-DryRun` and `simulate` are safe verification commands that never stop containers or power off the host. During a real low-battery shutdown, the host agent publishes `SHUTTING_DOWN`, stops ancillary services and the gateway, drains OSCAR cleanly while PostgreSQL remains online, runs a PostgreSQL `CHECKPOINT;`, stops PostgreSQL, syncs disks, and optionally powers off the host. Redacted UPS status is also included automatically in support bundles.

![UPS Power status panel and expanded telemetry details on Status of Health](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![Global UPS Power Alert banner during On Battery power loss](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>Video guide (#36): Configure Native UPS Monitoring, Power-Loss Alerts &amp; Controlled Shutdown</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 Use an operational-view workstation

Open `https://<oscar-host>/?view=<key>` or `https://<oscar-host>/view/<key>`. OSCAR preserves the key while navigating and limits lane discovery, events, maps, notifications, reports, alarm transfer, and Status of Health to assigned lanes. The unscoped root URL loads all lanes. Invalid keys and valid keys with no assigned lanes fail closed and load no lane data.

Operational views separate workstation presentation; they are not an authorization boundary. Use OSCAR authentication and network controls when access itself must be restricted.

<details class="oscar-video-guide">
  <summary>Video guide (#10, 11.4s): Scope Workstation Lanes with Fail-Closed Operational Views</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 View live lane video

Open **Lane Details** for a lane with a configured camera. The panel initially shows **Preparing live video… waiting for a keyframe.** while OSCAR creates a decodable HLS playlist (seeded immediately from a bounded keyframe-aligned GOP cache when an upstream stream is already warm). With a compliant camera, playback normally begins within the camera's keyframe interval—one to two seconds—plus ordinary network and browser latency. Beside the live video, you can toggle **Show Individual Detectors** to view all non-summed gamma detectors (`G1`–`G4+`) on one combined chart and all non-summed neutron detectors (`N1`–`N4+`) on a second chart, or enable **Separate Plots (Accessibility)** to split each detector into its own chart for color-blind accessibility.

The camera must provide H.264 with a closed GOP and an IDR/keyframe every one to two seconds. A longer or open GOP can delay startup or prevent the first segment from decoding independently.

When a camera exposes a configured low-bandwidth substream, the live player displays a **Video quality** selector (**Auto** / **High** / **Low**). **Auto** adapts seamlessly between the primary stream and low-bitrate substream on weak cellular or WAN links with zero server-side software transcoding, and falls back automatically to the primary stream if the substream is unreachable. During transient cellular or WAN stalls, OSCAR keeps the last video frame visible beneath a non-blocking **Buffering live video…** badge rather than blanking the player.

Alarm recording uses the same keyframe requirement. An `OPEN` command remains pending for no more than five seconds, until the current recording generation has successfully muxed its first keyframe; packets from the middle of a GOP are discarded. A `CLOSE` for a very short occupancy waits behind that `OPEN` and, when needed, for OSCAR's bounded alarm/save decision. The per-camera command watchdog starts only after both waits finish and the camera operation is actually submitted; neither waiting period is treated as a camera failure. If the keyframe does not arrive, or the recorder stops or fails, OSCAR cancels that generation and removes its hidden partial file instead of attaching an empty or undecodable MP4 to the event. Check for an H.264 keyframe interval of five seconds or less when an alarm has no video.

If bounded automatic recovery is exhausted, the panel shows **Live video could not be played.** Check that the camera and network are reachable, then select **Retry**. Retry stops the previous stream attempt and starts a fresh one; it does not require resetting or restarting OSCAR, re-importing lanes, or deleting application state or Docker volumes.

<details class="oscar-video-guide">
  <summary>Video guide (#11, 12.0s): Inspect Live Lane Camera Stream &amp; Gamma/Neutron Waveforms</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 Opt-in Custom Widget Dashboards (`/dashboards`)

Select **Custom Dashboards** (`/dashboards`, marked by the **dashboard-customize mosaic (`+` tile-grid) icon** in the left navigation drawer) to build optional multi-widget workspaces while keeping all canonical OSCAR routes (`/`, `/event-log`, `/event-details`, `/lane-view`, `/health`, `/map`, `/national-view`, `/report`) untouched:

1. **Starter templates &amp; layout editing:** Launch a custom page from **Multi-Lane Wallboard**, **Alarm &amp; Map Overview**, **Statistics Overview**, **Dashboard**, or **Blank dashboard** (or click **Add Dashboard**), then use **Edit Layout** to drag, resize, configure, and lock widgets across `12`/`8`/`4`-column responsive grids.
2. **Scope isolation &amp; JSON portability:** Layouts are saved separately per signed-in operator and active **Operational View**. Use **Import / Export** to export single or multi-page JSON definitions or import validated `<= 512 KiB` JSON layouts (**Merge** or **Replace all**).
3. **50-lane performance &amp; safety guardrails:** Each page enforces `<= 4` live video widgets and `<= 6` live count-chart widgets. **Alarm Statistics** widgets use manual (`0 s`) or `>= 60 s` automatic refresh (`300 s` default), custom **Alarm/Event Table** widgets isolate read/selection state from the main Dashboard, and global audible alarm alerts stay active across `/dashboards` and every route.

![Opt-in Custom Widget Dashboards workspace and starter templates](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>Video guide (#32): Build, Scope &amp; Export Opt-In Custom Widget Dashboards (/dashboards)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. National statistics

![National statistics](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

The **National** page (`/national-view`, marked by the **connected-nodes network icon** in the Viewer navigation) summarizes every configured node in one row per node. Columns are **Node ID**, **Gamma Alarms**, **Neutron Alarms**, **Gamma-Neutron Alarms**, **Occupancies**, **Tamper**, **Gamma Faults**, **Neutron Faults**, and total **Faults**. Use **Columns**, **Filters**, and **Density** to adjust the grid.

1. Select **All Time**, **Last 30 Days**, **Last 7 Days**, **Last 24 Hours**, or **Custom Range**.
2. For a custom range, choose both start and end date/time. The end must not precede the start.
3. Select **Refresh Statistics**. OSCAR sends a statistics-generation command to each node's OSCAR Service control stream. Custom dates are sent only for Custom Range; preset ranges use the server's corresponding stored/statistical window.
4. Wait for completion and review every row. A zero is a returned/missing numeric value, not independent proof that the node was reachable. Investigate any node-specific refresh or control-stream error.

The Viewer caches the preset ranges for quick switching and refetches them after a successful preset refresh. Results depend on each node's configured statistics schedule, retained source data, clock/timezone correctness, and network availability.

- **Operational Analytics tab (`/national-view?tab=analytics`):** Inspect up to `120` months (`10` years) of traffic volume, exclusive alarm rates, 3-decimal `99.x%` RPM and camera uptime SLAs, `24×7` shift-staffing heatmaps, and `> 8 kph` speed compliance from cached closed-month summaries (export full workbooks via Section 10).
- **Operator Oversight tab (`/national-view?tab=oversight`):** Administrators and authorized federation service accounts review port-by-port oversight summaries, six KPI cards (including **Neutron Bulk Clearances**), per-operator triage latency, active and historical accounts, bulk-adjudication guardrails, and attention flags via `GET /sensorhub/oscar/diagnostics/operator-assessment`.
- **Fleet Benchmark tab (`/national-view?tab=benchmark`):** Each site's `/sensorhub/oscar/diagnostics/national-summary` payload includes normalized equipment and mobile firmware reliability trends alongside offline voluntary peer JSON benchmarking (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, enforced by the zero-PII Privacy Redaction Gate).

![Operator Oversight tab on National View showing Port-by-Port Oversight Summary, six KPI cards including Neutron Bulk Clearances, and the Per-Operator Scorecard with active and historical accounts and attention flags](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>Video guide (#38, 44s): Audit Operator Assessment, Bulk Adjudication Guardrails &amp; Oversight Reports</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Operational Analytics tab on National View showing the 10-year 120-month view with Total Occupancies & Alarm Rate, RPM and Camera Uptime SLAs, and the 2017-01 through 2026-12 Traffic & Alarm-Rate Trend chart](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![Fleet Benchmark tab on National View showing offline voluntary peer JSON upload passing the zero-PII Privacy Redaction Gate and comparing Portal Equipment Models and Mobile Model & Firmware per-1,000-hour reliability](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>Video guide (#39, 51.5s): Analyze Multi-Year Operational Analytics, Uptime SLAs &amp; Cross-Site Fleet Benchmarks</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. Report generation

![Report Generator with generated RDS site report](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

The **Report Generator** (`/report`, marked by the **bar-chart icon** in the Viewer navigation) generates fresh reports in the selected node's `reports` bucket (`PDF`, `CSV`, `JSON`, or `Excel (.xlsx)`). The **Generated Report** pane displays either the embedded PDF or an interactive tabular preview with direct download. Administrators can also launch the privacy-verified **Fleet Reliability Export** shortcut from this page.

1. Select a **Node**.
2. Select **Report Scope**:
   - **Entire Node**: Aggregates across all lanes on the selected node.
   - **Operational View**: Scopes the report to all lanes assigned to the chosen Operational View key.
   - **Specific Lanes**: Lets you pick one or more individual lanes (**Select All** toggles the full lane list).
3. Select **Report Type**:
   - **RDS Site Report (`RDS_SITE`)**: Site-wide executive KPI summary, occupancy and alarm rates, automated disposition breakdown (`EML Suppressed (9999)`, `Extended Occupancy Gamma Alarm (9998)`, and `Operator Review Required`), fault breakdown, storage capacity, and per-lane summary table (with no duplicate data tables).
   - **Lane Report (`LANE`)**: Per-lane operational KPIs, alarm and automated disposition (`9998`/`9999`) rates, fault breakdown, and daily time-series activity for the selected scope.
   - **Event Report (`EVENT`)**: Choose **Alarms and Occupancies**, **Alarms**, or **State of Health** (`Gamma High`, `Gamma Low`, `Neutron High`, `Tamper`) to generate time-series charts, tables, and **UpSet** co-occurrence matrices. Populated categories appear first, and rare `SNM Present` intersections beyond column 18 roll into a crimson **`Other SNM`** column so vertical SNM bars always equal the exact `SNM` set total.
   - **Adjudication Report (`ADJUDICATION`)**: Starts with the summed **All Selected Lanes (`ALL_LANES`)** **Disposition** and **Isotope Results** summary tables across all lanes in scope, followed by individual **Disposition** and **Isotope Results** sections for each selected lane.
   - **Adjudication Details Extract (`ADJUDICATION_DETAILS`)**: Full line-by-line audit extract of individual adjudication submissions (`Submission Time`, `Lane`, `Username`, `Occupancy Count`, `Adjudication Code`, `Feedback`, `Secondary Inspection Status`, `Isotopes`, `Vehicle ID`, `File Paths`, and `Occupancy ID`).
   - **Vehicle Incident Report (`VEHICLE_INCIDENT`)**: Consolidated multi-pass dossier for a normalized Vehicle ID (ISO 6346 container or license plate across operator adjudications and OCR reads, including optional federated node passes). Combines incident KPIs, chronological pass comparison (primary to RS-350 secondary transits), overlaid gamma/neutron profiles, EML and WebID findings, retained keyframes and OCR crops, and complete adjudication history.
   - **Subsystem Health &amp; Maintenance History (`SUBSYSTEM_HEALTH`)**: Long-term reliability report summarizing active and historical maintenance indicators (`DIAG-...`), per-lane uptime and baseline KPIs, mobile spectroscopic unit health, host/UPS summaries, logged maintenance service annotations, and **Automated Post-Maintenance Before/After Verification** deltas and escalation outcomes. Reads directly from bounded monthly shards with zero DuckDB queries across `PDF`, `CSV`, `JSON`, and `Excel (.xlsx)`.
   - **Operator Assessment Report (`OPERATOR_ASSESSMENT`)**: Streaming 4-format oversight report (`Summary`, `Operators`, and `Bulk Batches` sheets in `.xlsx`) summarizing per-operator initial triage latency, disposition distributions, bulk-adjudication guardrails, attention flags, and multi-actor initial triage vs. re-adjudication and supervisor review. Reads from compact monthly operator rollups with zero DuckDB opens.
   - **Operational Analytics Report (`OPERATIONAL_ANALYTICS`)**: Streaming 4-format multi-year analytics report (`Site Summary`, `Trend Series`, `Lane SLA &amp; Speed`, `24x7 Shift Heatmap`, and `Speed Distribution` sheets in `.xlsx`) covering throughput, exclusive alarm decomposition, 3-decimal `99.x%` RPM and camera uptime SLAs, a `24×7` shift-staffing heatmap, and `> 8 kph` speed compliance (strictly excluding `> 100 kph` photo-beam artifacts). Reads from cached closed-month operational summaries with zero SQL index growth and zero DuckDB opens.
4. Select **Export Format**: **PDF**, **CSV**, **JSON**, or **Excel (`.xlsx`)**.
5. Select **Last 24 Hours**, **Last 7 Days**, **Last 30 Days**, **This Month**, or **Custom Range**. Custom requires both start and end date/times, and the end cannot precede the start.
6. Select **Generate Report**. Leave the page open until generation finishes.
7. Review the generated report in the right-hand pane:
   - **PDF** reports render directly in the embedded PDF viewer with browser zoom, print, and download controls.
   - **CSV**, **JSON**, and **Excel (`.xlsx`)** reports render an inline tabular preview alongside a **Download** button (very large multi-year exports display a preview size notice while **Download** always retrieves the complete file).

### Multi-year export limits and format behavior

- **Complete multi-year exports (`CSV`, `JSON`, and `Excel (.xlsx)`):** Stream every matching row directly to disk across multi-year spans (including 10-year `ADJUDICATION` and `ADJUDICATION_DETAILS` extracts) with **zero row truncation**.
- **Printable `PDF` detail row cap (`10,000` rows):** To keep PDF files printable and responsive, detailed PDF tables cap at **`10,000` rows**. When matching rows exceed `10,000`, the PDF displays a clear warning callout directing operators to export **`CSV`**, **`JSON`**, or **`Excel (.xlsx)`** for the complete record set.
- **Automatic monthly rollup for multi-year `Event` (`EVENT`) PDFs:** When an `EVENT` PDF spans multiple years, OSCAR automatically rolls up daily series into **monthly summaries** so trend charts and tables stay concise and readable.

Every report request generates a fresh file and overwrites any earlier file with the same node, type, format, and time window so newly logged occupancies or adjudications are always included immediately. Reports reflect retained data only; missing or expired source data cannot be reconstructed by the report generator.

<details class="oscar-video-guide">
  <summary>Video guide (#16, 19.6s): Analyze National View Statistics &amp; Generate Multi-Format Reports</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. Node federation

![Node federation](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

The **Servers / Nodes** page (`/servers`, marked by the **cloud icon** in the Viewer navigation) lets one Viewer query multiple OSCAR/OpenSensorHub nodes. The local browser-derived node is the default and cannot be deleted. Remote nodes can be added, edited, or deleted.

### 11.1 Add or edit a node

1. Enter a unique **Name** and the node **Address** (hostname or IP, without `http://` or `https://`).
2. Enter **Port** (`443` when connecting over the standard HTTPS gateway or in Federation Token mode; `8282` when connecting directly to an unproxied SensorHub HTTP listener).
3. Enter the **Connected Systems API Endpoint**; the default is `/api`. This is appended to the fixed SensorHub root `/sensorhub`.
4. Enable **Use a secure connection** for HTTPS/WSS/MQTTS. Use it whenever the remote endpoint supports TLS; the address/certificate name must match.
5. Select **Authentication Method** (or click **Use Federation Token (`oscar_fed_...`)** at the top of the form, or open `/servers?auth=bearer` directly from **Users & Access -> Federation Tokens**):
   - **Interactive Browser Session (Cookie / Passkey / SSO)** (default): enter **Username** and **Password** once to establish an opaque `HttpOnly` session cookie; the Viewer discards any entered password immediately after authentication.
   - **Federation Service Token (`oscar_fed_...`)** (recommended for unattended National View & Multi-Pass Vehicle Search federation): mint a revocable `Viewer` or `Operator` token on the remote node under **Users & Access -> Federation Tokens** and paste it into **Federation Service Token**. Pasting an `oscar_fed_...` token switches the form into Federation Token + HTTPS `443` mode automatically and authenticates both HTTP API requests and live MQTT streams without sharing human passwords.
   - **Basic-only node**: use only when connecting to a legacy OpenSensorHub server without session or token endpoints; credentials remain in memory until reload.
6. Select **Add Node** or **Save**. OSCAR first tests the complete Connected Systems endpoint and displays an authentication mode badge (`Browser Session`, `Federation Token`, or `HTTP Basic`) on each configured node card. An unreachable or unauthorized node is not saved. **Cancel** abandons edits.

Saved node configuration includes the name, network endpoints, TLS/authentication mode, and map metadata. Usernames and passwords are deliberately excluded from browser storage, including when older saved entries are reloaded. A session cookie is managed by the remote server; Basic-only credentials must be re-entered after reload.

Duplicate names and duplicate address/port pairs are rejected. **Edit** changes a node; **Delete** removes a remote node from this browser's federation list but does not delete the remote server or its data. A remote node must permit the Viewer's origin, credentials, API/bucket paths, WebSocket/MQTT traffic, and certificate trust as applicable.

### 11.2 Verify federation

1. Confirm the node appears in **Nodes** without an error.
2. Open Dashboard/Events and verify its lanes and occupancies show the remote node name.
3. Open National and refresh statistics; each reachable configured node should have a row.
4. Generate a node-specific report and open an event from that node to validate Connected Systems, control, bucket, and media access—not merely login.
5. After a reload, confirm session-capable nodes reconnect. Re-enter credentials for any Basic-only node.

<details class="oscar-video-guide">
  <summary>Video guide (#08, 16.9s): Sign In to OSCAR Viewer, Switch Language &amp; Manage Nodes</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 Multi-node vehicle search, consolidated incident reports &amp; centralized user revocation

- **Cross-site vehicle search and reports:** Once remote portals are connected via `oscar_fed_...` Federation Service Tokens, **Events -> Compare Passes** correlates normalized ISO 6346 container IDs and license plates across all reachable nodes simultaneously. In **Report Generator**, checking **Include correlated passes from federated nodes** on a **Vehicle Incident Report (`VEHICLE_INCIDENT`)** produces a single `PDF`, `CSV`, `JSON`, or `Excel (.xlsx)` dossier stamping each crossing with its originating node and lane.
- **Immediate centralized user revocation:** On deployments using [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub), disable or delete an offboarded user in Authentik (**Directory -> Users**). Remote access stops immediately at the gateway with no polling delay, and administrators can remove any cached user row in **Users &amp; Access -> Users &amp; Roles** (local offline Passkeys remain independent on the LAN).

![Multi-Node Vehicle Search & Comparison](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![Consolidated Multi-Node Vehicle Incident Report](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![Centralized SSO User Offboarding & Revocation](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>Video guide (#20, 28.4s): Federate Multi-Site Nodes, Search Vehicles Across Portals &amp; Generate Reports</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Video guide (#21, 24.0s): Onboard Authentik SSO Passkey Users &amp; Revoke Access Across All Layers</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. Data retention and storage behavior

OSCAR 4.6.7 (Empanada) uses a tiered PostgreSQL 19.0 + PostGIS 3.7.0 and Apache Parquet V2 storage architecture designed for 10-year, 50-lane operation:

- **Tiered PostgreSQL &amp; Parquet storage (`PARQUET_PRIMARY`):** `PARQUET_PRIMARY` is OSCAR 4.6.7's sole storage mode (the ephemeral Training Sandbox also runs in `PARQUET_PRIMARY` with cold archival disabled). Operational, evidentiary, and mobile detector outputs land in 30-minute PostgreSQL staging windows and are archived automatically into compressed Apache Parquet V2 files five minutes after each window closes—separating write-once high-rate telemetry from compacted, searchable event archives (`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`). After exact row and integrity verification, completed staging partitions drop automatically so PostgreSQL stays small. Adjudications and re-adjudications of archived events apply cleanly without rewriting historical Parquet files, and every deletion checks archive ownership, integrity, and active legal holds fail-closed.
- **Direct daily-file journal:** Every RPM driver writes raw portal messages synchronously to a crash-recoverable binary journal and publishes each completed calendar day as an immutable CSV plus SHA-256 manifest. Daily files stream live to the journal without triple-storage in PostgreSQL or Parquet, and **Event Details** and **Lane View** serve both today's active journal and completed-day CSVs seamlessly (including midnight-straddling windows). Sealed journal segments are retained for 30 days after verified publication, with an optional backup-confirmation gate (`requireBackupBeforeSealedJournalDeletion`). Database retention must never substitute for this journal.
- **Retained alarm video &amp; 5-frame media:** Each occupancy recording is bound to its exact lane, camera, timestamp, and recording generation; failed, non-alarm, or partial recordings are removed cleanly rather than attached to another event. Eligible alarm clips convert asynchronously into five verified JPEGs (see Sections 4.3 and 4.4 for timing and pressure defaults), retain the source MP4 for a 24-hour rollback grace period, and prune secondary frames after 30 days while keeping the center keyframe (`frame-03.jpg`). Storage-pressure cleanup removes only complete eligible media sets and never deletes daily files, reports, adjudications, legal holds, or Parquet archives.
- **Predictive Subsystem Health, Operator &amp; Operational Rollups (`<stateDir>/subsystem-health/`):** Bounded `O(1)` hourly rollups, cached closed-month operational analytics summaries (`operational-analytics-cache.v1.json.gz`), compact monthly operator assessment rollups, service annotations, and indicator acknowledgement state persist as atomic JSON files and compressed monthly NDJSON shards (`YYYY-MM.ndjson.gz`), adding zero growing SQL indexes, zero database schema migrations, and zero DuckDB opens on interactive UI or report requests.
- **Backups, upgrades &amp; controlled shutdown:** OSCAR-managed backups are disabled by default; sites requiring an OSCAR-managed recovery snapshot can opt into `single` mode on a dedicated absolute backup path (protecting the encryption key separately). Use only the release launcher (`archive status`, `archive verify`, holds, portable export, tokenized purge, and `single`-mode `backup`/`backup-verify`)—never delete cataloged files manually. Pre-4.0 pilot sites perform a fresh `oscar init`, while all `4.0.x -> 4.x -> 5.x` releases upgrade cleanly in place with automatic rollback safety. Always use the release launcher for `stop` and `restart` (never unscoped `docker compose stop`/`restart`) so the gateway stops first, OSCAR drains while PostgreSQL stays online, and PostgreSQL stops last; native UPS controlled shutdown follows the same ordered drain plus an explicit PostgreSQL `CHECKPOINT;`.
- **Scale-safe bucket listings:** Bucket Storage enforces bounded cursor pagination and exposes size and truncation headers (`X-OSCAR-Truncated`, `X-OSCAR-Object-Size`), rejecting unscoped full-bucket listings on high-cardinality buckets (`videos`, `dailyfiles`, `ocr`) with HTTP `400` so multi-year archives never exhaust server memory.

Before changing retention, database selection, storage paths, backup mode, or **Delete Data on Lane Removal**, confirm the site's evidence, privacy, legal-hold, recovery, and records-destruction requirements. The packaged `documentation/` storage guides are the authoritative runbooks.

<details class="oscar-video-guide">
  <summary>Video guide (#01, 11.2s): Initialize OSCAR Deployment, Admin Credentials &amp; TLS</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Video guide (#02, 12.8s): Upgrade OSCAR in a Clean Release Directory</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Video guide (#03, 11.4s): Verify Parquet Cold-Tier Archives &amp; Single-Snapshot Backup</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Open **USB Backups** (`/usb-backups`, marked by the **USB-trident icon**) to inspect Continual and Occasional USB NVMe backup drives and trigger safe field eject. Open **Runtime Extensions** (`/extensions`, marked by the **puzzle-piece icon**) to hot-swap OCR packs, offline regional `.pmtiles` basemaps on **Map** (`/map`, **map-pin icon**), Cargo NII shares, and upgrade-safe **Predictive Maintenance** `.json` packs or `.jar`/`.zip` SPI plugins. Administrators can also tune all 20 built-in rules directly in the browser **Visual 20-Rule Threshold Editor** (`/extensions?tab=diagnostics`, persisted in `/var/lib/oscar/extensions/diagnostics/` with 1-click **Reset to Shipped Default**).

**Zero-SSH Host Administration (`/health?tab=infrastructure` &amp; `/sensorhub/oscar/host-admin/*`):** When the detached host agent (`oscar-host-admin.sh` on Ubuntu 24.04/26.04 LTS or `oscar-host-admin.ps1` on Windows 11 + WSL 2) is enabled, administrators run **19 strictly allowlisted host operations** (plus Windows-only `wsl-vhdx-compact`) directly from **Status of Health -> Host, Power &amp; Rules** without SSH and with **zero `docker.sock` access**. Supported actions cover UPS policy and dry-run (`ups-status`, `ups-configure`, `ups-disable`, `ups-dry-run`), TLS Root CA download and SAN refresh (`tls-refresh`), and archive verification plus Legal Retention Holds (`archive-status`, `archive-verify`, `archive-hold-list`, `archive-hold-create`, `archive-hold-release`). They also include host readiness (`host-check`), host health refresh (`host-health-refresh`), redacted container logs (`container-logs`), read-only Sensor-LAN discovery (`discover-devices`), Zero-Trust Hub enrollment (`remote-access-status`, `remote-access-enroll` with ephemeral `0600` key isolation), and CAS RPM Proxy lifecycle (`rpm-proxy-status`, `rpm-proxy-restart`, `rpm-proxy-stop`). On Windows 11 + WSL 2 hosts, `/health?tab=infrastructure` also reports **Active `ext4`** and **Reclaimable slack** under the VHDX metric and offers a guided, cancelable **Compact WSL Virtual Disk...** (`wsl-vhdx-compact`) maintenance control that waits safely for active USB backups or maintenance locks to finish before compacting on AC power. On Ubuntu Linux hosts, `/health?tab=infrastructure` also surfaces `/boot` free space, pending Ubuntu OS and Docker CE security updates, reboot-required state, APT cache age, and Ubuntu LTS EOL countdowns, and adds Linux-only `os-patch-check`, cancelable wait-for-idle `os-patch-apply` (with typed `PATCH` and LUKS2/TPM2 guards), and `os-patch-export-manifest` actions backed by `sudo bash oscar.sh os-patch` (with zero-`[trusted=yes]` GPG-verified offline bundles for air-gapped sites). Destructive and bootstrap operations remain strictly host-CLI-only.

![Continual &amp; Occasional USB NVMe Backups Manager](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>Video guide (#24, 16.7s): Manage Continual &amp; Occasional USB NVMe Backups &amp; Safe Field Eject</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Pluggable Runtime Extensions &amp; Regional Packs Hub](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![Air-Gapped Offline PMTiles Regional Basemap on Map View](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>Video guide (#25, 20.7s): Swap Pluggable OCR Packs &amp; Air-Gapped Regional .pmtiles Basemaps</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Visual Predictive Maintenance Rule & Threshold Editor under Runtime Extensions showing all 20 built-in rules, per-rule enable toggles, and bounded min/max parameter inputs](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![Zero-SSH Host Administration Console on Status of Health showing the Connected bridge badge, zero docker.sock inside containers indicator, all six allowlisted host administration sections including the Windows Compact WSL Virtual Disk control, and Recent Host-Admin Tasks](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![Ubuntu Host OS & Docker Security Patching inside the Zero-SSH Host Administration Console showing /boot free space, pending security updates, Docker package holds, LTS EOL, Check OS Updates, Export Air-Gapped Manifest, Apply OS Updates, and Redacted Container Logs](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>Video guide (#40, 69s): Tune Predictive Maintenance Rules Visually &amp; Run Zero-SSH Host Administration</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Dedicated-admin Windows 11 OSCAR Maintenance Utility GUI showing Multi-Admin S4U Broker delegation with zero shared password, live OSCAR-Linux guest posture and non-sparse VHDX slack summary, the WAITING_FOR_BACKUP banner with Cancel Wait, all eight guided maintenance buttons, and live console output](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>Video guide (#23, 53s): Prepare Windows 11 WSL 2 Hosts, Run GUI Maintenance &amp; Right-Size 100% OCR</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Video guide (#26, 15.6s): Stage Ubuntu 24.04 Off-Site &amp; Cut Over to Air-Gapped Portal Subnets</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Cargo Non-Intrusive Inspection (WCO UFF 2.0 &amp; 3.0) Share &amp; 16-Bit Radiograph Inspection

Cargo UFF share integration ships **disabled by default** (`enabled = false`) so standalone RPM portals see zero extra UI controls, background jobs, or network polls. Even with share integration off, operators can inspect local `.uff` files (`up to 200 MB`) on demand via **Upload Files** in **Secondary Inspection** (automatically extracting any embedded `.n42` spectrum for WebID and filling untouched **Vehicle ID** fields).

For portals operating alongside cargo X-ray NII scanners (`UFF 2.0` or `UFF 3.0.0`):

- **Read-only SMB share setup:** Open **Runtime Extensions** (`/extensions`, **puzzle-piece icon**) **-> Cargo NII (WCO UFF)**, enter a read-only SMBv2/SMBv3 share (such as `\\nas.port.local\oscar-uff`; credentials are encrypted at rest and redacted in support bundles), click **Test Connection**, and click **Save &amp; Apply**.
- **Asynchronous newest-first sharded indexing:** Share discovery and refresh run asynchronously in the background without blocking the UI, traversing folders **newest-first** across large port NAS shares (default `500,000`-file cap via `OSCAR_UFF_MAX_INDEXED_FILES`, configurable `1`–`2,000,000`, with up to `50,000` newest summaries kept hot in memory). OSCAR persists monthly sharded index files with container-ID filtering so searches stay fast across multi-year shares.
- **Operator truncation warning banner:** If the share holds more `.uff` archives than the configured file limit, OSCAR displays a clear warning banner in both **Runtime Extensions -> Cargo NII (WCO UFF)** and the **Cargo UFF Share Browser** showing indexed vs. discovered totals so operators know older scans beyond the limit are excluded.
- **Correlation, 16-bit X-ray review &amp; zero-download linking:** Operators can correlate scans automatically by container or plate (including **1-character fuzzy OCR matching** `OCR ±1`), browse by scanner lane and alarm window (**Browse Cargo UFF**), or look up unlabelled **Tier-1** scans by pasting a UFF UUID or `.uff` path into **Events** (`/event-log`). The built-in viewer displays 16-bit TIFF radiographs with **HEMD** material bands (`Z_eff`) aligned to the RPM gamma/neutron profile and links scans to adjudications without downloading large archives from the NAS.

![Cargo NII Read-Only SMB Share Configuration in Runtime Extensions](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![Cargo UFF Share Browser and 1-Character Fuzzy OCR Correlation](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![16-Bit Cargo X-Ray Radiograph, HEMD Material Overlay, and RPM Strip Alignment](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>Video guide (#27, 24.5s): Connect Cargo UFF SMB Shares, Search by UUID &amp; Inspect 16-Bit Radiographs</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. Validation checklist

### Certificate and access

- [ ] The browser opens the correct OSCAR hostname without a certificate warning.
- [ ] The trusted certificate fingerprint matches the administrator-provided fingerprint.
- [ ] Administrator sign-in works; there is no shared/default production password.
- [ ] Language selection opens the matching translated controls and help.

### OSCAR Service Module

- [ ] Node ID is unique and stable.
- [ ] Database ID, Web ID root, statistics interval, and Auto Start match site policy.
- [ ] Video and pressure-retention settings were reviewed before enabling cleanup.
- [ ] A fresh OSCAR 4.6.7 database/configuration or an approved in-place 4.x upgrade was used; archive status and integrity verification pass.
- [ ] Backup mode is recorded. Disabled mode creates no OSCAR-managed backup; if `single` is enabled, its current snapshot verifies, its external key is escrowed separately, and an isolated restore drill has passed.
- [ ] A sample lane publishes a journal-backed daily CSV/manifest; retained events show five JPEGs while legacy events still play.
- [ ] Bucket Storage Service and OSCAR Service Module are started.

### Site diagram

- [ ] Image is north-up, tightly cropped, and uses PNG/JPG/JPEG.
- [ ] Lower-left and upper-right values are valid, correctly ordered, and not zero.
- [ ] Upload reports success and **Save & Apply** persisted the configuration cleanly to `config.json`.
- [ ] Viewer starts at the diagram extent; image alignment and lane-marker positions are correct.

### Lanes and devices

- [ ] Every lane name is 12 characters or fewer and every Unique ID is unique.
- [ ] RPM type, host, port, and type-specific options match the device.
- [ ] Every camera type, host/port, credentials, path/codec, and buffer value is correct.
- [ ] Expected child modules exist and reach Started; failed hardware in one lane does not block validation of other lanes.
- [ ] Global Save was selected and confirmed with Yes after import/manual setup; the saved notification appeared.

### Viewer

- [ ] Lane status and map markers update.
- [ ] A test occupancy appears with plausible values.
- [ ] Live and recorded camera video load, including after a browser refresh.
- [ ] Event Details opens without a client-side exception.
- [ ] A controlled test adjudication can be reviewed and submitted under site procedure.
- [ ] Nested AND/OR Events filters, all-filtered-result selection, a controlled bulk adjudication, National refresh, and each required report type were tested.
- [ ] A controlled alarm QR exports, scans/imports on the receiving device, passes integrity verification, and redraws plausible gamma/neutron curves.
- [ ] **Status of Health** lists every expected lane; RPM and cameras show Online/Offline/Waiting correctly, faults show Fault/Clear/Unknown correctly, and approved gamma, neutron, tamper, and one-minute extended-occupancy tests produce the expected state.
- [ ] **Status of Health** renders the **Subsystem Health** console, **Fleet Health Matrix**, Post-Maintenance Before/After Verification chips, and **Assessment Rules & Advisors**; if configured, **Host Hardware & Storage Health** (`oscar host-health status`) reports fresh telemetry, and `SUBSYSTEM_HEALTH`, `OPERATOR_ASSESSMENT`, and `OPERATIONAL_ANALYTICS` exports succeed.
- [ ] In **Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`), the Visual 20-Rule Threshold Editor displays all 20 rules, and—when enabled—the Zero-SSH Host Administration bridge reports a fresh heartbeat.
- [ ] The unscoped URL shows all lanes, and each approved `?view=<key>` or `/view/<key>` URL shows only its assigned lanes across Dashboard, Events, reports, alarm transfer, and Status of Health.
- [ ] Every federated node was rechecked after a browser reload; no credential was found in browser storage.

### Guided walkthrough refresher (`:443`) and ephemeral hands-on training sandbox (`:8444`)

- **Read-Only Refresher Mode (`:443`):** Any signed-in user can click **Guided Walkthrough** (**graduation-cap icon** in the top bar, or inside **Help (`?`)**, **circled question-mark (`?`) icon**) on the live console without creating fake alarms or modifying operational data. It provides all **23 role-based labs** in `en`, `es`, `fr`, and `el` (with plain-language key terms, common pitfalls, role guides, and progress bars), all **44 bundled offline `1080p` `30 fps` video guides** with auto-switching subtitles, annotated screenshots, and 1-click **Highlight Icon** buttons to spotlight **Status of Health** or any console tool on screen.
- **Launch the Hands-On Training Sandbox (`oscar-sandbox`, `:8444`):** Practice injecting alarms, uploading sample files, or editing lanes safely before touching live sensors. Launch in 1 click from **Guided Walkthrough** / **Help (`?`)** (when `sudo bash oscar.sh sandbox enable-ui-bridge` is enabled on Ubuntu) or via CLI (any signed-in user can start; early `stop`/`reset` requires **Administrator**):
  - **Ubuntu Server 24.04 / 26.04 LTS:** `sudo bash oscar.sh sandbox start` (stop and wipe with `sudo bash oscar.sh sandbox stop`).
  - **Windows 11 + WSL 2:** `.\oscar.bat sandbox start` (stop and wipe with `.\oscar.bat sandbox stop`).
- **Isolation &amp; built-in simulated devices:** The sandbox reuses installed OSCAR images on `https://<host>:8444` with disposable volumes, one-way read-only credential/Passkey copying (edits never write back to `:443`), `>= 3.5 GiB` free-RAM preflight, `PARQUET_PRIMARY` mode with cold archival disabled, automatic `120 min` (2-hour) auto-shutdown and complete wipe on expiry, and `TRAINING SANDBOX — NON-OPERATIONAL` watermarks on every export.
- **23 guided labs &amp; completion certificate:** Built-in simulated Rapiscan RPM, RS-350 backpack, RTSP container camera, and `WebRelay-Quad` devices power **23 guided labs** (`8` Operator/Viewer, `6` Supervisor/Analyst including Predictive Subsystem Health &amp; Bulk Maintenance Triage, and `9` Administrator—covering alarms, `Code 9999`/`9998`, Custom Dashboards, EML/OCR/Proxy, WebRelay, Mobile Detectors, USB Backups, System Update Release Channels, and Split-Pane `/admin/`). Download the 1-page PDF Completion Record before the auto-shutdown timer expires.
- **Shared `:8444` session presence &amp; Multi-Tenant OSCAR Academy:** When multiple users open the shared `:8444` Training Sandbox simultaneously, an in-memory session presence indicator (`POST /sensorhub/oscar/sandbox/presence`, zero database/disk writes) warns trainees before injecting alarms or resetting shared state. For dedicated multi-user classrooms or remote instruction, administrators can optionally deploy **Multi-Tenant OSCAR Academy** (`sudo bash oscar-academy.sh`) to provision isolated per-user ephemeral sandboxes on demand.

![Hands-On Training Sandbox Coach and Operator Lab](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![Split-Pane Admin Console (`/admin/`) and Training Coach](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>Video guide (#28): Practice Safely in the Ephemeral Hands-On Training Sandbox &amp; Guided Academy (:8444)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Zero-login GitHub &amp; air-gapped system update and bare-metal Autoinstall USB Creator

Administrators can update OSCAR directly from **OSCAR Viewer -> Users &amp; Access (`/users?tab=update`) -> System Update** (or via `sudo bash oscar.sh update check|apply` on Ubuntu 24.04 / 26.04 LTS and `.\oscar.bat update check|apply` on Windows 11) **without any GitHub login or token**:

- **Release Channels:** OSCAR tracks **`Production (Stable — Latest)`** by default. Evaluation or staging sites can opt into **`Development (Pre-release — Opt-in)`** in the same panel (or via `--channel dev` / `update channel dev`) and switch back to Production cleanly once a stable release ships.
- **Verified unpack &amp; automatic rollback:** OSCAR verifies the download signature and SHA-256 checksum before unpacking into a clean sibling directory, preserves `.env`, `secrets/`, `tls/`, and data volumes, and automatically rolls back if startup health checks fail.
- **Air-gapped offline updates:** Portals without internet access can upload `oscar-<version>.zip` directly in the same **System Update** panel.

![Zero-Login GitHub & Offline System Update](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>Video guide (#30): Update OSCAR From the GUI Without a GitHub Login (GitHub &amp; Offline .zip)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

For new production deployments, the **Native 11-Language OSCAR Installer & Imager** and **Ubuntu 26.04 / 24.04 LTS Bare-Metal Autoinstall USB** is the **preferred and recommended deployment method** (with existing Ubuntu Docker installation via `oscar.sh`, Windows 11 + WSL 2 via `oscar.bat`, and macOS Apple `vz`/Lima VM as supported alternatives). Download the native **OSCAR Installer & Imager** desktop app (`.exe` for Windows 11, `.dmg` for macOS, or `.deb` / `.AppImage` for Ubuntu Linux) or invoke the embedded static Go CLI (`oscar-ctl image` / `oscar.sh create-autoinstall-usb`):

- **Native 11-Language Least-Privilege Guided Setup (`server`, `desktop`, or `local`):** Runs unprivileged in **Least-Privilege Mode** across all 11 OSCAR languages (including Arabic and Urdu RTL) and lets you choose **Dedicated Server USB** (`server`, default), **Standalone Desktop Workstation USB** (`desktop`, with non-privileged `oscarop` and auto-trusted Firefox TLS), or **Install OSCAR on This Computer** (`local`). On connected machines, the app tracks live OSCAR releases and Ubuntu LTS ISOs through an **Ed25519-signed `imager-manifest.json`** and verifies `SHA-256` checksums before a single OS elevation prompt invokes the signed `oscar-ctl` helper (or expand *"Use local files instead"* for strictly offline media, or run `oscar-ctl image` / `oscar.sh create-autoinstall-usb`). Internal OS and `OSCAR_BACKUP` drives stay hidden and protected.
- **Zero-Touch First Boot, Headless Appliance Console & Self-Healing Diagnostics:** Pre-stage salted SHA-512 Linux credentials, optional LUKS2 full-disk encryption, `--require-sudo-password`, `--ssh-keys-only`, a PBKDF2-hashed OSCAR web `admin` password (`14+` characters, zero plain text on USB), `lanes.csv`, and `-AutoInitOscar` / `--auto-init-oscar`. Dedicated servers show a live `tty1` **Headless Appliance Console** with provisioning progress, `https://<IP>/`, a scannable QR code, live `[L]` language/keyboard switching (no login required), and PAM-authenticated admin tools; hardware/BIOS errors (such as Intel VMD hiding the SSD) automatically write a redacted zero-secret `oscar-install-failure-<timestamp>.zip` onto USB `OSCAR_MEDIA`.
- **11-Language Interactive Handover Guide HTML & 2-Page Technician One-Sheet PDF:** A zero-secret offline `OSCAR-Handover-Guide.html` is staged onto USB `OSCAR_MEDIA` so technicians in any country can switch to their own language offline, while a confidential local HTML copy and a printable 2-page duplex **Technician Handover One-Sheet PDF** (credentials on Page 1; safe vs. Do-Not-Change BIOS checklist and troubleshooting on Page 2) are saved strictly on the local staging workstation with owner-only permissions (never written with secrets to USB).

- **Optional Wi-Fi for Bench & Headless Staging (`oscar.sh configure-wifi`):** Expand the optional Wi-Fi fields in Step 3 of the Guided Installer (default `wpa2-psk` writes only a PBKDF2-hashed `WIFI_PSK` to `OSCAR_MEDIA/seed/wifi.env`, never a cleartext password) or press `[W]` on the Appliance Console when Wi-Fi hardware is present. Wired Ethernet (metric `100`) always takes priority over Wi-Fi (metric `600`), offline installs never block (`optional: true`), and `sudo bash oscar.sh configure-wifi --disable` cleanly removes Wi-Fi before site handoff.

![OSCAR Native 11-Language Installer and Imager (Least-Privilege Local Install & Bare-Metal Autoinstall USB)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>Video guide (#31): Deploy OSCAR Locally or Build a Bare-Metal Autoinstall USB (Native 11-Language OSCAR Installer &amp; Imager)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. Troubleshooting

| Symptom | Checks and corrective action |
| --- | --- |
| Bare-metal Ubuntu Autoinstall USB reports `No disk found` or will not boot USB | Keep **UEFI Secure Boot Enabled** and use the vendor Boot Menu key (`F12` Dell/Lenovo, `F9` HP, `F8`/`Esc` ASUS, `F11` Supermicro). If the internal NVMe/SSD is hidden, switch Storage Controller from `Intel VMD` / `RAID On` to `AHCI / NVMe` (reversible). **Never** switch UEFI to Legacy/CSM or clear Secure Boot Platform Keys (`PK`). See Page 2 of the printed Technician One-Sheet PDF and [TROUBLESHOOTING_GUIDE.md](https://github.com/ORNL/oscar/blob/main/docs/TROUBLESHOOTING_GUIDE.md). |
| Server LAN IP changed (DHCP lease or site move) | When the browser UI is reachable on the new IP, open `/health?tab=infrastructure` -> **TLS Certificate**, enter the new IP/DNS SANs, and select **Refresh TLS** (~3 s reload; preserves `tls/local-ca.crt`). Changing the host's physical OS NIC IP (`apply-site-network` / `rollback-network`) stays on host CLI to avoid remote lockout. |
| Browser still warns after import | Confirm hostname/SAN match, certificate validity dates, correct trust store and user/machine scope, then fully restart the browser. On Ubuntu Desktop, open **OSCAR Console** in inbox **Firefox** (auto-trusts `tls/local-ca.crt` on `:443` and `:8444`); on Chrome/Edge or other LAN PCs, download `tls/local-ca.crt` from `/health?tab=infrastructure` -> **Download Local Root CA**. Never bypass a fingerprint mismatch. |
| Site upload says bounds are invalid | Add both bound objects; enter all four finite coordinates; confirm latitude/longitude ranges and that lower-left values are less than upper-right values. |
| Upload succeeds but diagram is absent | Click **Save & Apply** on `/admin/?tab=siteDiagram`, ensure OSCAR Service and Bucket Storage are Running, reload Viewer, and verify the uploaded object still exists. |
| Diagram appears too small | Recapture a tighter rectangle and enter the exact image-corner bounds. The default map extent follows those bounds. |
| Lane marker is absent | Confirm the lane has a Fixed Location, latitude/longitude were saved, and the location lies inside the diagram bounds. A marker visible only inside the source image is not an OSCAR marker. |
| OSM tiles show 403/blocked | Do not point production traffic directly at volunteer OSM tiles in violation of tile policy. Use the deployment's approved OSM provider/proxy or select Esri while the tile-service configuration is corrected. |
| CSV rejected | Compare the exact header/order, camera groups of six with sequential indexes, cell count on every row, numeric fields, and plain unquoted empty cells. Remove commas from values. |
| CSV says success but a lane is missing | Check for an existing loaded lane with the same UniqueID, a name longer than 12 characters, device-child initialization errors, and whether asynchronous loading has finished. |
| **Sensors** is empty after restart following CSV upload | The upload created in-memory modules, but the complete configuration was not persisted. Upload again if necessary, wait for every lane and child to appear, select the global **Save**, restart OSCAR, and verify **Sensors** again. If an OSCAR 4.6.7 node still loses the lanes, check OSCAR logs and verify that `/var/lib/oscar/config.json` is owner-writable. |
| Scoped operational view is empty or rejects its key | Confirm the lane's **Operational View Keys** contains the exact lowercase key, apply and globally save the configuration, restart the lane if required, and use `?view=<key>` or `/view/<key>`. A blank assignment never matches a scoped view. |
| RPM does not start | Verify host reachability, exact TCP port, firewall, Aspect range, and device availability. Review the child driver status/error, not only the parent lane. |
| Camera does not start or live video stays blank (`H.265 / HEVC`) | Verify RTSP reachability and credentials, omit `rtsp://` from host, include a needed port once, and check the stream codec with `ffprobe` (`codec_name=h264`). OSCAR requires **H.264** for zero-transcode 50-lane HLS and universal browser playback (including Linux Snap Firefox): if the camera defaults to **H.265 / HEVC**, switch Primary Stream (and any optional low-bitrate Substream) to **H.264**, 15 fps, 1–2 s closed GOP in the camera's web UI. |
| Windows 11 WSL 2 virtual disk space or macOS disk maintenance | On Windows 11, open `/health?tab=infrastructure` -> **System & Logs** -> **Compact WSL 2 VHDX** and type `COMPACT` (runs via the Windows S4U task with Wait-for-Idle and Cancel; no external desktop app required). On macOS, weekly zero-downtime online `fstrim` (`oscar-macos-maintenance.timer`) runs automatically alongside `<= 1` prior-release pruning. |
| Video appears initially but not after refresh | Verify the camera child and HLS output remain Started and inspect server/browser logs. Refresh should not require re-creating the lane. |
| Event Details has no media | Confirm the event belongs to an available lane, required datastreams exist for its time range, retained video has not been deleted/decimated beyond need, and the user has permission. |
| Status of Health lane/device is missing, or its connection is Waiting or Offline | Confirm the lane is in the current view, the lane and device child are running, and the RPM or FFmpeg camera publishes connection status. Waiting applies to connection telemetry and means no usable connection value has arrived; test reachability and inspect child logs before treating it as healthy. |
| UPS Power Alert shows Telemetry Stale or Comms Lost | On the OSCAR host, run `sudo bash oscar.sh ups status` (Ubuntu/Linux) or `.\oscar.bat ups status` (Windows 11) to verify the UPS cable/driver (NUT, `apcupsd`, sysfs, or Windows battery agent) and confirm host telemetry updates within `90 s`. Use `ups shutdown --dry-run` / `-DryRun` or `ups simulate` to test alerts safely without powering off the host. |
| Host Hardware & Storage Health panel shows no data or stale telemetry | On the OSCAR host, run `sudo bash oscar.sh host-health status` (Ubuntu/Linux) or `.\oscar.bat host-health status` (Windows 11). Run `host-health install` (or `host-health snapshot`) and verify the read-only mount exposes `/run/oscar-host-health/status.json` to the OSCAR container. |
| Zero-SSH Host Administration reports unavailable or stale heartbeat | Confirm the detached host agent (`oscar-host-admin.sh` on Ubuntu or `oscar-host-admin.ps1` on Windows 11) is running and updating `/var/lib/oscar/.moduledata/host-admin-control/status.json` within `90 s`. Destructive or bootstrap commands remain host-CLI-only by design. |
| Offline fleet benchmark rejects an export with HTTP `422` | The mandatory Privacy Verification Gate blocked an export containing an IP address, hostname, GPS coordinate, media path, or unredacted free text. Regenerate the file using OSCAR's built-in **Fleet Reliability Export** and retry. |
| A snoozed or dismissed maintenance indicator reappeared, or backfill is still indexing | Smart Re-Arming intentionally reactivates indicators when severity escalates or the fault rate doubles (`>= 2.0x` acknowledged baseline). During multi-year backfill, recent 90-day diagnostics load first while older Parquet months index newest-first in the background; administrators can **Pause**, **Resume**, or **Rebuild Historical Rollups** on `/health`. |
| A fault or tamper status is Unknown | Confirm its datastream exists and has a readable latest observation. A current Rapiscan driver publishes a Clear tamper baseline whenever it establishes the RPM connection; confirm the child driver reconnected and that the baseline observation is readable. A later hardware `TT` must still change the state to Fault. |
| Extended occupancy does not appear | Confirm the Lane System publishes `occupancyStatus`, verify the RPM's daily-file/status input reports entry and exit, check the lane's **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`, 1–1440 min) in Admin Console (`/admin/`) and the 1–1440 minute threshold in this browser, and wait until the stable elapsed time exceeds it. |
| Bulk adjudication partly fails | Keep the failed rows selected, review lane/node connectivity and the adjudication control stream, then use **Retry failed**. Successful rows are not resubmitted. |
| Adjudication fails | Confirm a code was selected, the lane/node is reachable, the adjudication control stream exists, and any evidence upload completed. Do not repeatedly submit until the original result is known. |
| WebID controls have no DRF/results | Verify internet access to the configured Sandia Full Spectrum service, select a DRF and foreground/background type, and inspect the returned warning/error columns. Manual adjudication remains the operator's responsibility. |
| National row is zero/missing | Refresh the intended range, verify that node's OSCAR statistics control stream and retained data, and correct node authentication/connectivity. |
| Report does not generate or PDF caps detail rows | Select node, scope, report type, export format (`PDF`, `CSV`, `JSON`, or `XLSX`), time range, and required lane/view/event type, verify start precedes end, then check the node report control stream and `reports` bucket. If a `PDF` detail table shows the `10,000`-row cap warning, re-export in `CSV`, `JSON`, or `Excel (.xlsx)` to retrieve every matching row with zero truncation. |
| Cargo UFF displays an index truncation banner | The connected share contains more `.uff` archives than the configured file limit (default `500,000`, newest-first). Narrow the configured subfolder, archive older scans off the active share, or raise `OSCAR_UFF_MAX_INDEXED_FILES` (`1`–`2,000,000`) and refresh. |
| Federated node disappears or rejects requests after reload | Session nodes need a valid remote cookie; Basic-only secrets are intentionally memory-only and must be re-entered. Verify TLS, CORS, paths, port, and remote authorization. |
| Alarm QR cannot be generated | Confirm the event's lane is available and its gamma or neutron datastream has retained observations for the event interval. Very large optional metadata may exceed one-code capacity; use the downloadable alarm file when QR transfer is not possible. |
| Alarm QR will not scan/import | Increase display brightness or use the downloaded PNG at original size. Otherwise import the `.oscar-alarm.json` file. An integrity failure means the package is incomplete or changed; obtain a new export rather than bypassing validation. |
| Changes disappear after restart | Apply the module form, use the administration header's global Save, confirm Yes, and wait for the saved notification before restarting. |

When collecting support data, export a redacted troubleshooting support bundle (`.zip`):
- **From the OSCAR Viewer (when the UI is reachable):** Select **Help (`?`)** (marked by the **circled question-mark (`?`) icon** in the top navigation bar, which also provides 1-click **Highlight Icon** buttons for **Status of Health** and every console page/tool) and select **Export Support Bundle** (also available under **Troubleshooting & FAQ**). OSCAR packages recent browser warnings/errors, failed or slow API requests, module/lane states, JVM and storage summaries, redacted configuration, and rolling server logs (`oscar-support-<UTC>.zip`), or downloads a client-only bundle (`oscar-client-support-<UTC>.zip`) if the server cannot be reached.
- **From the host server CLI (when OSCAR is degraded or not booting):** Run `sudo bash oscar.sh support-bundle` on Ubuntu or `.\oscar.bat support-bundle` on Windows (optional `--tail`/`-Tail` and `--output`/`-Destination`) to collect host/Docker state, container logs, TLS certificate metadata, and read-only `oscar_oscar_state` logs/configuration into `oscar-host-support-<UTC>.zip`. Passwords, tokens, session cookies, email addresses, `secrets/*`, and TLS private keys (`tls/server.key`) are automatically redacted or excluded; review site policy before sharing any bundle externally.

![Operator Quick Guide and redacted support bundle export](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>Video guide (#18, 45.5s): Use Operator Quick Guide (?) &amp; Export Redacted Support Bundle</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. Related documentation

- [OSCAR how-to video guides](https://github.com/ORNL/oscar-video-guides)
- [OSCAR video-guides index](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [OSCAR release Quick Start](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [OSCAR Deployment Guide](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Ubuntu Off-Site Staging & Air-Gapped Setup Guide](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [Field Installation, BIOS & Troubleshooting Guide](https://github.com/ORNL/oscar/blob/main/docs/TROUBLESHOOTING_GUIDE.md)
- [Continual & Occasional USB NVMe Backup Guide](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [Pluggable Runtime Extensions & Offline Maps Guide](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [Cargo Non-Intrusive Inspection (WCO UFF 2.0 & 3.0) Guide](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [Hands-On Training Sandbox & Guided Academy Guide](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [Multi-Tenant OSCAR Academy Guide](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [Operational Views & Opt-In Custom Widget Dashboards (`/dashboards`)](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [Radiation Detector & Mobile Detector System Guide](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [Per-Lane Physical RPM Lights & Sound (`WebRelay-Quad`) Guide](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [Native UPS Monitoring &amp; Controlled Shutdown Guide](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [Status of Health &amp; Predictive Subsystem Health Guide](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [Predictive Subsystem Health Developer Guide](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [Predictive Subsystem Health Architecture Specification](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [Side-by-Side CAS Rapiscan RPM Edge Proxy (`oscar-rpm-proxy`) Guide](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [OSCAR translation-system guide](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Lane System module](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [OSCAR Service module](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

Document baseline: OSCAR 4.6.7 (Empanada) source behavior, reviewed 2026-12-22. If a later release changes fields or workflows, update the English canonical manual and all three translations together.
