# OSCAR Service Module

## Administrator and operator manual

The detailed OSCAR 4.0.4 manual is maintained beside `OSCARServiceConfig`, where the administration UI can select it using the active language:

- [English](com/botts/impl/service/oscar/i18n/README.md)
- [Español](com/botts/impl/service/oscar/i18n/README_es.md)
- [Français](com/botts/impl/service/oscar/i18n/README_fr.md)
- [Ελληνικά](com/botts/impl/service/oscar/i18n/README_el.md)

Keep those four files synchronized whenever configuration or operator workflows change. All 36 bundled offline `1080p` `30 fps` workflow video guides with native English (`en`), Spanish (`es`), French (`fr`), and Greek (`el`) subtitle tracks that switch automatically with the active UI language are maintained in [`ORNL/oscar-video-guides`](https://github.com/ORNL/oscar-video-guides).

## Purpose
This module provides core OSCAR 4.0.4 site configuration, reporting, retained media, Cargo UFF indexing, and diagnostics services.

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

OSCAR 4.0.4 retains exactly five verified JPEG frames per eligible aging camera clip and keeps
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
a 4.0.4 storage prefix.

### Multi-Year Reporting, Cargo UFF & Native UPS Diagnostics
- **Streaming Reports (`CSV`, `JSON`, `XLSX`) & Bounded `PDF`:** All six report types stream full matching rows across multi-year spans in `CSV`, `JSON`, and `Excel (.xlsx)` with zero truncation. `PDF` detail tables cap at `10,000` rows with a clear warning callout directing operators to `CSV`/`JSON`/`Excel` for the full set, and multi-year `EVENT` PDFs automatically roll up to monthly summaries.
- **Cargo NII (WCO UFF 2.0 & 3.0.0):** Disabled by default (`enabled = false`). When enabled in Runtime Extensions, background newest-first sharded indexing scans tens of thousands of `.uff` archives without blocking HTTP requests and surfaces an operator truncation banner whenever the configured file limit is reached.
- **Native UPS Monitoring:** Reads host-published status snapshots over a read-only mount (`GET /sensorhub/oscar/diagnostics/ups-status`) to power `/health` telemetry, active power-loss alert banners, and redacted support-bundle diagnostics.

### Systems/DataStreams/ControlStreams
- OSCAR client config (urn:ornl:oscar:client:config)
- Adjudication records (urn:ornl:oscar:adjudication:xxx) under each lane and normalized vehicle-pass correlation (`GET /buckets/adjudication/vehicle-search`)
- Report generation retrieval command (urn:ornl:oscar:reports)
  - POST (api/controlstreams/{id}/commands) `{"parameters": {"startTime": "xxx", "endTime": "xxx", "reportType": "RDS_SITE|LANE|EVENT|ADJUDICATION|ADJUDICATION_DETAILS|VEHICLE_INCIDENT", "reportFormat": "PDF|CSV|JSON|XLSX", "eventType": "ALL", "laneUids": "...", "viewKey": "..."}}`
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
