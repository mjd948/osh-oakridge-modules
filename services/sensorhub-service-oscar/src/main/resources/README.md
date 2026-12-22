# OSCAR Service Module

## Administrator and operator manual

The detailed OSCAR 4.5.24 manual (`OSCAR 4.5.24 (Gelato)`) is maintained beside `OSCARServiceConfig`, where the administration UI can select it using the active language:

- [English](com/botts/impl/service/oscar/i18n/README.md)
- [Español](com/botts/impl/service/oscar/i18n/README_es.md)
- [Français](com/botts/impl/service/oscar/i18n/README_fr.md)
- [Ελληνικά](com/botts/impl/service/oscar/i18n/README_el.md)
- [中文](com/botts/impl/service/oscar/i18n/README_zh.md)
- [हिन्दी](com/botts/impl/service/oscar/i18n/README_hi.md)
- [العربية](com/botts/impl/service/oscar/i18n/README_ar.md)
- [বাংলা](com/botts/impl/service/oscar/i18n/README_bn.md)
- [Português](com/botts/impl/service/oscar/i18n/README_pt.md)
- [Русский](com/botts/impl/service/oscar/i18n/README_ru.md)
- [اردو](com/botts/impl/service/oscar/i18n/README_ur.md)

Keep all eleven localized manuals synchronized whenever configuration or operator workflows change. All 44 bundled offline `1080p` `30 fps` workflow video guides with localized subtitle tracks that switch automatically with the active UI language are maintained in [`ORNL/oscar-video-guides`](https://github.com/ORNL/oscar-video-guides).

## Purpose
This module provides core OSCAR 4.5.24 (Gelato) site configuration, multi-year reporting, retained media, Cargo UFF indexing, predictive subsystem health, operator assessment, operational analytics, fleet reliability benchmarking, runtime extensions, zero-SSH host administration, ephemeral Training Sandbox / Multi-Tenant OSCAR Academy support, and diagnostics services.

### Configuration/UI
- Spreadsheet (CSV) for lanes config
- Site diagram (png/jpg)
- Site bounding box (lower-left and upper-right LLA coords)
- Video data retention parameters
  - Age at which occupancy video is processed
  - Query period
  - Delete the clip or retain a configurable number of frames
- Storage-pressure video cleanup parameters
  - Early secondary-frame prune usage (`75%`, preserving primary `frame-03.jpg`), trigger (`85%`), and target (`80%`) filesystem usage
  - Check period, minimum object age, and monitored storage path (paired with cold-archive `RAW_TELEMETRY`/`DAILY_TELEMETRY` pressure protection that preserves `100%` of events, adjudications, and legal holds)
- Predictive subsystem health parameters (`subsystemDiagnosticsConfig`)
  - Bounded `O(1)` hourly rollup ring (`hotRingDays = 90`), evaluation/flush intervals, and cross-lane peer normalization (`peerNormalizationMinLanes = 4`)
  - Newest-first Parquet historical backfill (`backfillMaxMonths = 120`), disabled rule IDs (`disabledRuleIds`), and clamped per-rule parameter overrides (`ruleParameterOverridesJson`)

OSCAR 4.5.24 retains exactly five verified JPEG frames per eligible aging camera clip and keeps
legacy video playback for events without the retained-media representation. High-volume
detector observations are owned by the tiered PostgreSQL/Parquet (`PARQUET_PRIMARY`) lifecycle,
while the required direct daily-file journal publishes immutable legacy CSVs independently of
database retention. Use the release's `documentation/STORAGE_OPERATIONS.md` for archive
verification, holds, portable export, coordinated backup/restore, and tokenized deletion; do not
delete cataloged files or rows manually.

Retained-media housekeeping keeps memory and inode bounds fixed via compact, checksummed internal
indexes under `videos/retained-media/v1` (processed-observation hour buckets reclaimed strictly
behind the durable late-arrival cutoff, and a file-locked compact pressure-deletion index). Back up
and restore the complete `videos/retained-media/v1` prefix together with the database as one unit
so reconciliation never reconstructs intentionally deleted media; never run an older binary against
a 4.5.20 storage prefix.

### Multi-Year Reporting, Predictive Subsystem Health, Analytics, Oversight & Zero-SSH Host Admin
- **Streaming Reports (`CSV`, `JSON`, `XLSX`) & Bounded `PDF`:** All nine report types (`RDS_SITE`, `LANE`, `EVENT`, `ADJUDICATION`, `ADJUDICATION_DETAILS`, `VEHICLE_INCIDENT`, `SUBSYSTEM_HEALTH`, `OPERATOR_ASSESSMENT`, and `OPERATIONAL_ANALYTICS`) stream full matching rows across multi-year spans in `CSV`, `JSON`, and `Excel (.xlsx)` with zero truncation. `PDF` detail tables cap at `10,000` rows with a clear warning callout directing operators to `CSV`/`JSON`/`Excel` for the full set, and multi-year `EVENT` PDFs automatically roll up to monthly summaries.
- **Predictive Subsystem Health ("Long-Term Status of Health") & Runtime Extension Domain #8:** Aggregates bounded `O(1)` hourly telemetry into compressed monthly shards (`<stateDir>/subsystem-health/`) plus an `O(1)` closed-month seasonal summary cache (up to `120` months / `10` years). Evaluates 20 built-in calibrated `SubsystemAssessmentRule` indicators—continuously verified by a multi-seed Monte Carlo Poisson ground-truth benchmark (`100%` planted-fault recall, `0` clean-lane false positives)—with structured scalar `metrics` for 4-language client localization, atomic bulk multi-select triage (up to `100` issues), and pluggable `EquipmentDiagnosticAdvisor` guidance. Administrators can tune all 20 rules visually in the browser **Visual 20-Rule Threshold Editor** or hot-swap upgrade-safe `.json` rule packs (`org.oscar.diagnostics-pack` v1), `.jar` SPI plugins, or hybrid `.zip` bundles under **Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`, persisted in `/var/lib/oscar/extensions/diagnostics/`) with 1-click reset to shipped defaults. See [`SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md`](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md).
- **Automated Post-Maintenance Before/After Verification:** Pairs every technician `ServiceAnnotation` with trailing 7-day pre-service vs. 7-day post-service rollups across `LANE`, `MOBILE`, `HOST`, and `NETWORK` scopes (`GET /sensorhub/oscar/diagnostics/service-annotations/verifications` and embedded in `/subsystems`), surfacing verified outcome chips (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) and escalation guidance on `/health` and inside `SUBSYSTEM_HEALTH` reports.
- **Operator Assessment & Oversight:** Tracks per-operator initial triage latency, bulk-adjudication guardrails and provenance, multi-actor initial triage vs. re-adjudication/supervisor review, and attention flags from compact monthly operator rollups (`GET /sensorhub/oscar/diagnostics/operator-assessment`, `0` SQL index growth, `0` DuckDB opens). Powers Local + National View Oversight Panels and streaming 4-format `OPERATOR_ASSESSMENT` reports.
- **Instant Multi-Year Operational Analytics:** Reads cached closed-month operational summaries (`operational-analytics-cache.v1.json.gz`, `0` SQL index growth, `0` DuckDB opens) at `GET /sensorhub/oscar/diagnostics/operational-analytics` to deliver 1–3,650 day throughput, exclusive alarm decomposition, 3-decimal `99.x%` RPM/camera uptime SLAs, a `24×7` shift-staffing heatmap, `> 8 kph` speed compliance (strictly excluding `> 100 kph` photo-beam artifacts), and streaming 4-format `OPERATIONAL_ANALYTICS` reports.
- **Cross-Site Equipment & Firmware Reliability Benchmarking:** Enriches voluntary de-identified site exports and adds an offline, privacy-gated multi-site aggregator (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, up to `50` exports, `5 MiB` limit, zero PII/IP/GPS/media/free-text leaks, HTTP `422` on privacy rejection) alongside normalized fleet reliability trends on `GET /sensorhub/oscar/diagnostics/national-summary`.
- **Zero-SSH Detached Host-Admin Bridge (`HostAdminServlet`):** Mounts an Administrator-only, zero-`docker.sock` file-queue servlet at `/sensorhub/oscar/host-admin/*` (`GET /status`, `POST /action`, `GET /results/{requestId}`) bridging 19 allowlisted day-to-day host operations directly to the browser (UPS policy & dry-run, TLS Root CA download & SAN refresh, archive verify & Legal Retention Holds, host readiness, host health, redacted container logs, read-only Sensor-LAN discovery, Zero-Trust Hub enrollment, and CAS RPM Proxy management).
- **Cargo NII (WCO UFF 2.0 & 3.0.0):** Disabled by default (`enabled = false`). When enabled in Runtime Extensions, background newest-first sharded indexing scans tens of thousands of `.uff` archives without blocking HTTP requests and surfaces an operator truncation banner whenever the configured file limit is reached.
- **Native UPS Monitoring:** Reads host-published status snapshots over a read-only mount (`GET /sensorhub/oscar/diagnostics/ups-status`) to power `/health` telemetry, active power-loss alert banners, and redacted support-bundle diagnostics.
- **Hands-On Training Sandbox Presence & Multi-Tenant OSCAR Academy:** Provides zero-SQL, zero-disk in-memory sandbox session presence (`POST /sensorhub/oscar/sandbox/presence` via `TrainingSandboxManager` / `TrainingSandboxServlet`, strictly gated on sandbox mode) plus `SandboxAuthConfigSeeder configure-academy` for isolated per-user ephemeral Academy containers without weakening `OscarIdentityStore` local-account SSO collision checks.

### Systems/DataStreams/ControlStreams
- OSCAR client config (urn:ornl:oscar:client:config)
- Adjudication records (urn:ornl:oscar:adjudication:xxx) under each lane and normalized vehicle-pass correlation (`GET /buckets/adjudication/vehicle-search`)
- Report generation retrieval command (urn:ornl:oscar:reports)
  - POST (api/controlstreams/{id}/commands) `{"parameters": {"startTime": "xxx", "endTime": "xxx", "reportType": "RDS_SITE|LANE|EVENT|ADJUDICATION|ADJUDICATION_DETAILS|VEHICLE_INCIDENT|SUBSYSTEM_HEALTH|OPERATOR_ASSESSMENT|OPERATIONAL_ANALYTICS", "reportFormat": "PDF|CSV|JSON|XLSX", "eventType": "ALL", "laneUids": "...", "viewKey": "..."}}`
- DataStream/Observation for site diagram image path and bounding box

**System diagram**
- urn:ornl:oscar:node:{id}
    - "clientConfig" (list of nodes; keep current data structure)
    - "requestReport" CMD (params: startTime, endTime, reportType, reportFormat, eventType, laneUids, viewKey)
    - "siteInfo" DS
        - "siteDiagramPath" (string)
        - "siteBoundingBox" ([lat, lon], [lat, lon])

### Background Operations/Services
- Exact-five JPEG publication for eligible aging occupancy video, followed by source rollback grace
- Manifest- and hold-aware video cleanup when filesystem usage exceeds the configured threshold
- Connection-status maintenance and manifest-gated legacy daily-file observation cleanup
- Direct journal publication of immutable per-lane daily CSVs and SHA-256 manifests
- Delegation of eligible detector-observation retention to the tiered PostgreSQL/Parquet database
