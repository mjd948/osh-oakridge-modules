## Summary
<!-- Concise explanation of the problem solved or capability introduced, and why this approach was chosen. -->

## Related Issues / Coordinated PRs
<!-- Link tracking issues or coordinated same-branch PRs in ORNL/oscar, ORNL/oscar-viewer, ORNL/osh-core, ORNL/osh-addons, or ORNL/oscar-regression. -->
- Roadmap / Tracking Issue:
- Matching `ORNL/oscar` branch (if cross-repo):

## Architectural & 50-Lane Scale Checklist
Please verify against [`AGENTS.md`](../AGENTS.md) before marking Ready for Review:
- [ ] **Storage, Indexing & DuckDB Concurrency:** Preserves `PARQUET_PRIMARY` routing (`OscarTieredObsStore` / `dist/config/standard/config.json` / `DatabasePurger` updated in lockstep if adding datastreams), zero growing SQL indexes, `<= 2` concurrent DuckDB sessions, and deterministic `try-with-resources` stream/permit closure.
- [ ] **10-Year Rollups & Bounded Cold Scans:** Rollup shard reads stream via `JsonReader` (never full-list heap materialization), `OperatorAssessmentManager` keeps `processedMonths <= totalMonthsDiscovered`, `VehicleIncidentAggregator` preserves hot-first short-circuit + field-scoped normalized JSON pushdown + DuckDB-bounded profile loading (`<= 2` workers), and backfill never bypasses `DuckDbResourcePolicy`.
- [ ] **1 Hz+ Driver Allocation & Concurrency:** No per-tick SWE `DataComponent.copy()` tree cloning on `>= 1 Hz` outputs; no blocking TCP/serial connect held across `doStop()` locks; all EventBus subscriptions closed on `doStop()`.
- [ ] **Sandbox Presence & Academy Auth Seeder:** `TrainingSandboxManager` presence stays strictly in-memory (`ConcurrentHashMap`, `128` cap, `45 s` TTL, server-derived username, HTTP `403` when `sandboxMode=false`); `OscarIdentityStore` local-account SSO collision protection stays intact (`SandboxAuthConfigSeeder configure-academy` renames `admin` -> `academy-system` strictly inside ephemeral Academy containers).
- [ ] **Host-Admin Security Boundary:** Zero `docker.sock` and zero `Runtime.exec`/`ProcessBuilder` inside runtime containers; all host actions route through allowlisted detached host agents (`HostAdminBridge` / `oscar-host-admin.{sh,ps1}`, read-only UPS/host-health mounts, `NOFOLLOW_LINKS`, `0600` atomic writes).
- [ ] **11-Locale Manual & Built-In Rule Parity:** Any new `ModuleConfig` `@DisplayInfo` fields, module `README*.md` edits, or new/changed `oscar.builtin.*` rules preserve `en`/`es`/`fr`/`el` and 11-language parity (including coordinated `DiagnosticsRuleTranslations.ts` updates in `ORNL/oscar-viewer`, verified by `:sensorhub-service-oscar:test` `ModuleI18nParityTest` + `node tools/validate-release-metadata.js`).
- [ ] **Sanitization:** Zero private RFC1918 lab IPs, internal hostnames, credentials, or secrets in code, tests, docs, or comments.

## Verification
<!-- Paste Gradle test commands and results executed locally. -->
- [ ] Self-contained Gradle module tests pass (`.github/workflows/ci.yml`)
