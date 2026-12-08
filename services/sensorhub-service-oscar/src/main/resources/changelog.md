# OSCAR Service Change Log
All notable changes to this project will be documented in this file. 

## [4.3.0] - 2026-12-06 (Ramen)
### Added
- **Multi-Tenant OSCAR Academy Auth Seeder & Environment Metadata (`#187`):** Added atomic `SandboxAuthConfigSeeder configure-academy` CLI mode (renaming the disposable container's local bootstrap `admin` account to `academy-system` and configuring verified tunnel headers without weakening `OscarIdentityStore` SSO collision checks) plus opt-in `TrainingSandboxEnvironment` Academy metadata getters (`OSCAR_ACADEMY_MODE`, `OSCAR_ACADEMY_OWNER`, `OSCAR_ACADEMY_IDLE_TTL_MINUTES`, `OSCAR_ACADEMY_CONTROL_BASE`) strictly inert outside sandbox mode.
- **Shared `:8444` In-Memory Sandbox Session Presence (`#187`):** Added strictly in-memory, zero-disk, zero-SQL `TrainingSandboxManager` presence tracking (`ConcurrentHashMap`, bounded `128`-tab cap, `45 s` default TTL, deterministic participant snapshots) and authenticated, CSRF-protected `POST /sensorhub/oscar/sandbox/presence` in `TrainingSandboxServlet` (server-derived `username`, `Cache-Control: no-store`, fail-closed HTTP `403` when `sandboxMode=false`).
- **Maintainer Architecture Invariant Guides:** Updated repository `AGENTS.md` and `.github/PULL_REQUEST_TEMPLATE.md` to codify `v4.2.0`/`v4.3.0` 10-year rollup, DuckDB-bounded cold scan, zero-`docker.sock` host-admin, in-memory sandbox presence, Academy auth seeder, and 4-locale manual/built-in rule parity invariants.

## [4.2.0] - 2026-12-05 (Ramen)
### Added
- **Operator Assessment & Oversight (`#178`):** Added compact monthly operator rollups (`OperatorAssessmentManager` / `OperatorAssessmentStore`), bulk-adjudication provenance (`OSCAR_ADJ_META:` sentinel without altering SWE Common DataBlocks) and guardrails, multi-actor initial triage vs. re-adjudication/supervisor review tracking, `GET /sensorhub/oscar/diagnostics/operator-assessment`, `POST /sensorhub/oscar/diagnostics/operator-assessment/backfill`, and streaming 4-format `OPERATOR_ASSESSMENT` reports (`PDF`, `CSV`, `JSON`, `XLSX`).
- **Instant Multi-Year Operational Analytics (`#159`):** Added `OperationalAnalyticsEngine`, immutable closed-month operational summary cache (`operational-analytics-cache.v1.json.gz`), `GET /sensorhub/oscar/diagnostics/operational-analytics` (1–3,650d windows, exclusive alarm decomposition, 3-decimal `99.x%` RPM/camera uptime SLA, `24×7` shift-staffing heatmap, `1..100 kph` speed distribution strictly excluding `> 100 kph` photo-beam artifacts, and `> 8 kph` compliance), and streaming 4-format `OPERATIONAL_ANALYTICS` reports (zero SQL index growth, zero DuckDB opens).
- **Automated Post-Maintenance Before/After Verification (`#160`):** Added `PostMaintenanceVerificationEngine` pairing every `ServiceAnnotation` with trailing 7d pre vs. 7d post rollups across `LANE`, `MOBILE`, `HOST`, and `NETWORK` scopes (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`), `GET /sensorhub/oscar/diagnostics/service-annotations/verifications`, embedded verification fields on `/subsystems`, and a dedicated section in `SUBSYSTEM_HEALTH` reports.
- **Cross-Site Equipment & Firmware Reliability Benchmarking (`#161`):** Added offline privacy-gated `FleetBenchmarkAggregator` (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, up to `50` exports, `5 MiB` cap, HTTP `422` on privacy gate rejection) and additive normalized fleet reliability trends in `GET /sensorhub/oscar/diagnostics/national-summary`.
- **Monte Carlo Poisson Ground-Truth Verifier (`#162`):** Added multi-seed CI precision/recall benchmark (`MonteCarloSubsystemHealthVerifierTest`) across 8 deterministic seeds × 24 lanes × 90 days (+ 180-day slow PMT aging drift) verifying `100%` planted-fault recall across 9 archetypes and `0` clean-lane false positives.
- **Zero-SSH Admin GUI Parity & Visual 20-Rule Editor (`#177`):** Added detached zero-`docker.sock` `HostAdminBridge` and Administrator-only `HostAdminServlet` (`/sensorhub/oscar/host-admin/*`) bridging 19 allowlisted host operations, plus full 20-rule `activeRuleCatalog` metadata in diagnostics pack exports and starter templates powering the browser Visual 20-Rule Threshold Editor (`/extensions?tab=diagnostics`).

## [Unreleased]
### Changed
- National Statistics full publications are now serialized and scheduled with fixed delay so an
  operator refresh cannot overlap the periodic archive-backed scan. Refresh commands finish with
  terminal `COMPLETED` status only after their newly persisted observation ID is available.
  Statistics timestamps remain backward compatible with legacy epoch-second records, are emitted
  at the SWE field's exact millisecond precision, and use an open-lower incremental window so an
  upgrade neither double-counts history nor loses boundary observations.
- The English, Spanish, French, and Greek operator manuals now describe the exact 3.11.0 production
  storage policy: two-day archive eligibility plus one-day verified hot-row grace, immediate
  asynchronous five-frame media eligibility plus 24-hour source grace, bounded 30-day
  sealed-journal cleanup with an optional backup gate, managed backup disabled by default with
  opt-in single-snapshot replacement, and PostgreSQL external WAL archiving disabled.
- Video retention now defaults to producing five JPEGs asynchronously as soon as completed clips
  are discovered, while preserving the source MP4 for a further 24-hour rollback grace after
  successful publication. The forward scanner uses
  cached occupancy datastream IDs; a delayed contiguous cursor guarantees coverage inside the
  configured late-arrival allowance, while restart-safe frozen full-history sweeps recover later
  commits and lost catalog state. Both paths are durably bounded instead of replaying a full
  24-hour interval every five minutes. Backwards wall-clock corrections clamp active queries to the
  current cutoff without discarding their frozen ends. A range-less occupancy stream is probed
  directly and forces the safe epoch-discovery fallback only when it contains an eligible row.
- Retained-media processed-observation IDs now use at most twelve compact, checksummed five-minute
  index files per UTC hour instead of one JSON/inode per occupancy. The partition removes the
  100,000-record/hour cache cliff (the single-file threshold now requires more than 1.2 million
  evenly distributed occupancies/hour). Direct-addressed checkpointed reclamation deletes only
  complete hours strictly behind both the current cutoff and durable delayed cursor, runs in legacy
  frame mode, and never scans a shard or the event tree.
- Permanent per-camera `.deleted.json` tombstones are replaced by an exact, checksummed,
  append-only deletion index with a fixed file ceiling. Cross-process locks and stamped bounded
  caches keep concurrent stores coherent; short incomplete append tails recover automatically,
  while complete-record corruption and irregular index objects fail closed.
- Added the `metadataReclamationWorkLimit` operator control (default `200`) and documented that the
  count is UTC-hour buckets per cycle. The complete retained-media internal prefix is one
  backup/restore consistency unit, and pre-release prototype state requires a fresh 3.11.0 start.

## [1.1.0] - 2025-10-29
### Removed
- Removed the client config output from the OSCARServiceModule
