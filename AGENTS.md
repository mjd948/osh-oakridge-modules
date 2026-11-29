# AI Agent & Contributor Guide — `ORNL/osh-oakridge-modules`

This repository contains Oak Ridge National Laboratory's OpenSensorHub (OSH) radiation portal monitoring (RPM), camera/HLS/MediaMTX, cargo NII (`uff`), lane orchestration, and storage/lifecycle modules built inside the [`ORNL/oscar`](https://github.com/ORNL/oscar) multi-repository release workspace.

Both human contributors and AI coding agents (`Codex`, `Claude Code`, `Gemini` / `Antigravity`, `Cursor`, `Copilot`) **must** uphold the architectural invariants below before proposing or modifying code. For cross-repository release planning, GitHub Project / Milestone tracking, and OSCAR `4.0.0` architectural blueprints, read [`ORNL/oscar/AGENTS.md`](https://github.com/ORNL/oscar/blob/main/AGENTS.md) and [`ORNL/oscar/docs/ARCHITECTURAL_ROADMAP.md`](https://github.com/ORNL/oscar/blob/main/docs/ARCHITECTURAL_ROADMAP.md).

---

## 1. Non-Negotiable Scale & Storage Invariants (50+ Lane Portals)

1. **`PARQUET_PRIMARY` Storage Routing, 25-Stream Persisted Allowlist & `liveOnlyOutputNames: ["dailyFile"]` Lockstep:**
   - `PARQUET_PRIMARY` is the **sole** supported storage mode in OSCAR 4.0 (`HOT_RETENTION` is retired at runtime; the ephemeral Training Sandbox runs `PARQUET_PRIMARY` with `archive.enabled = false`).
   - High-rate telemetry (`gammaGrossCount`, `neutronGrossCount`, `LiveDriverLocationOutput` / `location`, `alarm`, `ConnectionStatus`, `ThresholdOutput`, `SpeedOutput`, RS-350/D5 `ForegroundOutput` & `BackgroundOutput`, `KromekDetectorRadiometricsV1Report`, `KromekSerialRadiometricStatusReport`, etc.) **must never** persist unbounded rows into PostgreSQL `oscar.obs`.
   - [`OscarTieredObsStore`](https://github.com/ORNL/osh-addons/blob/OSCAR/persistence/sensorhub-datastore-postgis/src/main/java/org/sensorhub/impl/datastore/postgis/store/obs/OscarTieredObsStore.java), [`dist/config/standard/config.json`](https://github.com/ORNL/oscar/blob/main/dist/config/standard/config.json) (`archive.outputNames` and `archive.liveOnlyOutputNames`), and [`DatabasePurger`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/purge/DatabasePurger.java) govern the **25-stream persisted `PARQUET_PRIMARY` allowlist** (`9` `RAW_EVENTS` searchable event/summary streams + `16` write-once `RAW_TELEMETRY` high-rate streams) plus **`liveOnlyOutputNames: ["dailyFile"]`**.
   - Keeping `"dailyFile"` live-only eliminates redundant PostgreSQL/WAL/Parquet triple-storage (`~35%` reduction in 50-lane persisted telemetry rows) while preserving live ConSys MQTT streaming, synchronous CRC32C journal recording, midnight v1 CSV/manifest publication, live-today slicing via [`DailyFileJournalStore.readLiveRecords`](services/sensorhub-service-dailyfile-journal/src/main/java/com/botts/impl/service/dailyfile/DailyFileJournalStore.java) and [`DailyFileSliceHandler`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/dailyfile/DailyFileSliceHandler.java) (`GET /sensorhub/buckets/dailyfiles/dailyfile-slice`), and transparent read compatibility for historical pre-4.0 `dailyFile` Parquet archives.
   - [`DatabasePurger`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/purge/DatabasePurger.java) short-circuits redundant legacy SQL purge passes under `PARQUET_PRIMARY` when observation lifecycle is delegated to the tiered database and no pre-4.0 compatibility rows remain.
   - Whenever a new datastream is introduced, evaluate whether it belongs in `PARQUET_PRIMARY` 30-minute cold archival (`RAW_EVENTS` 9-stream searchable event tier vs write-once `RAW_TELEMETRY` 16-stream high-rate tier), `liveOnlyOutputNames`, or singleton hot configuration storage across **all three locations** in lockstep, with unit tests in `:sensorhub-service-oscar:test`.
   - **CQL <-> Cold Summary Counter Lockstep (`StatisticsOutput` / `ReportDataAggregator` / `Utils`):** Never add or change a CQL filter literal in [`StatisticsOutput`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/stats/StatisticsOutput.java) (which resolves site statistics via a batched 43->1 query snapshot), [`ReportDataAggregator`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/reports/helpers/ReportDataAggregator.java) (which uses exact summary-counter CQL pushdown with single-batched multi-lane `DataStreamStore` resolution on CQL-capable stores and automatic Java streaming fallback on H2/in-memory stores), or [`Utils`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/reports/helpers/Utils.java) without verifying that `ORNL/osh-addons` `JsonCqlEvaluator.summaryCounterSpec(...)` returns an exact `SummaryCounterSpec` backed by `oscar_archive_schema` and tested in `TestArchiveLifecycleInvariants.statisticsAndReportCqlQueriesMapToExactSummaryCountersAndV2Masks`. Even one mismatched literal (for example, `'Fault - Neutron'` vs `'Fault - Neutron High'`) disables summary pushdown for the entire `OR` predicate and causes 5-minute DuckDB full scans of 30-day `RAW_TELEMETRY` archives.
2. **Zero Growing SQL Indexes, Bounded DuckDB Concurrency (`max 2` sessions), & Mandatory `try-with-resources` Stream Closure:**
   - Never add growing B-tree/GIN indexes on archive/cold observation tables, and never introduce background polling loops that open concurrent DuckDB Parquet scan sessions (`DuckDB` is strictly capped at `2` concurrent sessions per JVM to protect heap and file-descriptor budgets on 50-lane deployments).
   - **Every** `IObsStore.select(...)`, `selectKeys(...)`, and `selectEntries(...)` (as well as `ISystemDescStore.select*` and `IDataStreamStore.select*`) stream **must** be wrapped in `try-with-resources`, and single-record lookups (`findFirst()`, `withLatestResult()`, exact-timestamp correlation) **must** pass `.withLimit(1)` on `ObsFilter.Builder` so tiered PostgreSQL/DuckDB cursors close deterministically on both hit and miss.
3. **Zero Per-Tick SWE `DataComponent.copy()` Tree Cloning & Zero-Allocation Parser Hot Paths on 1 Hz+ Streams:**
   - Drivers publishing at `>= 1 Hz` (e.g., [`RS350Sensor`](sensors/sensorhub-driver-rs350/src/main/java/com/botts/impl/sensor/rs350/RS350Sensor.java) [`BackgroundOutput`](sensors/sensorhub-driver-rs350/src/main/java/com/botts/impl/sensor/rs350/output/BackgroundOutput.java) / [`ForegroundOutput`](sensors/sensorhub-driver-rs350/src/main/java/com/botts/impl/sensor/rs350/output/ForegroundOutput.java), Kromek D5, Rapiscan, Aspect) must initialize a reusable `liveDataStruct = dataStruct.copy()` once in `init()`, reuse `liveDataStruct.renewDataBlock()` (when variable-size arrays do not mutate schema dimensions) or update `liveDataStruct` in place without mutating the canonical `dataStruct` returned by `getRecordDescription()`, and assign `latestRecord = dataBlock` before publishing `DataEvent`.
   - High-rate line parsers such as Rapiscan [`MessageHandler`](sensors/sensorhub-driver-rapiscan/src/main/java/com/botts/impl/sensor/rapiscan/MessageHandler.java) must avoid regex `String.split(",")` allocations per tick, using zero-allocation index scanning (`indexOf(',')`) and direct field parsing on the hot path.
4. **Thread Hygiene, JDK 25 Virtual Threads, Startup Hygiene & Absolute Neutron Safety:**
   - Never allocate per-instance platform thread pools inside outputs or per-lane helpers. Use shared JDK 25 virtual-thread executors (`Executors.newVirtualThreadPerTaskExecutor()`) and shared daemon schedulers:
     - [`OccupancyOutput`](sensors/sensorhub-utils-rad/src/main/java/org/sensorhub/impl/utils/rad/output/OccupancyOutput.java) uses a shared virtual-thread publisher and single shared daemon timeout scheduler (`setRemoveOnCancelPolicy(true)`), cancels completed timeout futures in `finally`, and never mutates the shared `dataStruct` schema template with `dataStruct.setData(...)`.
     - [`AdjudicationControl`](sensors/sensorhub-system-lane/src/main/java/com/botts/impl/system/lane/AdjudicationControl.java) dispatches blocking `obsStore.get()`/`put()` updates on a dedicated virtual-thread executor rather than pinning `ForkJoinPool.commonPool()`.
     - [`EmlAutoAdjudicationHelper`](sensors/sensorhub-system-lane/src/main/java/com/botts/impl/system/lane/helpers/eml/EmlAutoAdjudicationHelper.java) serializes per-lane tasks over a shared virtual-thread executor (zero idle platform threads across 50 lanes), fast-rejects non-alarming occupancies from leading scalar `DataBlock` fields before any DB lookup, throttles forced batch commits during retries, and upholds **Absolute Neutron Safety** (neutron and gamma+neutron alarms are never auto-adjudicated and evict any stale pending registry entries).
   - Keep boot paths zero-cost on fresh or idle deployments: [`AdjudicationCodeMarkerBackfill`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/AdjudicationCodeMarkerBackfill.java) fast-exits and writes `.adjudication-code-markers-v1.done` with zero `selectKeys` scans when 0 completed adjudications and 0 adjudicated occupancies exist, and [`VehicleSearchHandler`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/vehicle/VehicleSearchHandler.java) relies on lazy hot-cache warmup in `VehicleIncidentAggregator` rather than spawning an eager boot warmup thread.
5. **Non-Blocking Sensor Reconnect & Clean `doStop()` Teardown:**
   - Never hold a coarse lock shared with `doStop()` across a blocking TCP/serial `tryConnect()` timeout (`3–30 s`). Perform network connection attempts outside the swap lock, close superseded `ICommProvider` instances cleanly, and double-check `isStarted()` before installing a reconnected transport (see [`RS350Sensor.reestablishConnection`](sensors/sensorhub-driver-rs350/src/main/java/com/botts/impl/sensor/rs350/RS350Sensor.java)).
   - Never interrupt a worker thread via `ExecutorService.shutdownNow()` while it is inside durable NIO `FileChannel.lock()` / `FileChannel.force()` media publication (`SlidingOccupancyQuery` defers thread interruption via `stopping.shutdown()` during `inDurableAction` and waits a bounded grace period before escalating in `awaitStop(...)` so clean `OSCARServiceModule` restarts never abort in-flight alarm media sets with `FileLockInterruptionException` or `ClosedByInterruptException`).
6. **EventBus Subscription Hygiene & Submodule Lifecycle (`LaneSystem` / `MobileDetectorSystem`):**
   - Never subscribe to hub-wide wildcard topics (`ModuleRegistry.EVENT_GROUP_ID`) without storing and closing the `Subscription` in `doStop()`, and never spawn unbounded `while` spin-threads inside module event handlers.
   - Sub-processes whose `init()` sets `initAsync = true` (such as [`Rs350OccupancyProcessModule`](processing/sensorhub-process-rs350-occupancy/src/main/java/com/botts/impl/process/rs350/occupancy/Rs350OccupancyProcessModule.java) and `ProcessChainModule`) return from `init()` in `ModuleState.INITIALIZING`. Always coordinate late detector startup through [`OccupancyProcessStarter.startIfStranded`](sensors/sensorhub-system-lane/src/main/java/com/botts/impl/system/lane/helpers/occupancy/OccupancyProcessStarter.java) on the parent system's `ExecutorService` (never blocking the OSH EventBus thread).
7. **4-Locale SensorHub Admin Parity (`en`, `es`, `fr`, `el`):**
   - Any `@DisplayInfo` label/description added to a `ModuleConfig` class or any update to SensorHub Admin `README` documentation must maintain 4-locale parity (`ConfigMessages*.properties` and `README{,_es,_fr,_el}.md`) verified by `:sensorhub-webui-oscar:test` and `node tools/validate-release-metadata.js` in `ORNL/oscar`.
8. **Repository Hygiene:**
   - Never commit private RFC1918 lab IP addresses, internal hostnames, credentials, `.DS_Store`, or IDE scratch files.

---

## 2. `MobileDetectorSystem` Architecture (`sensorhub-system-lane`)

Contributors working on mobile backpack/handheld detector support (`MobileDetectorSystem` for wearable RS-350 and handheld Kromek D5 detectors) must preserve these invariants:

- **Shared Lifecycle Helpers:** Reuse [`OccupancyProcessStarter`](sensors/sensorhub-system-lane/src/main/java/com/botts/impl/system/lane/helpers/occupancy/OccupancyProcessStarter.java) (supporting both synchronous `INITIALIZED` and `initAsync = true` `INITIALIZING -> INITIALIZED` occupancy modules) and [`RpmRecoverySupervisor`](sensors/sensorhub-system-lane/src/main/java/com/botts/impl/system/lane/helpers/RpmRecoverySupervisor.java) patterns rather than duplicating ad-hoc module-start listeners.
- **No Unbounded `ConcurrentHashMap` Caches Across Module Reloads:** Scope camera/HLS capability discovery to the parent `MobileDetectorSystem` instance lifecycle (cleared in `doStop()`), rather than process-global static maps keyed by mutable UIDs.
- **Storage & Hot-Tier Verification:** Verify mobile `occupancy`, `adjudication`, `location`, `alarm`, `KromekDetectorRadiometricsV1Report`, and `KromekSerialRadiometricStatusReport` against the 25-stream persisted `PARQUET_PRIMARY` allowlist in [`OscarTieredObsStore`](https://github.com/ORNL/osh-addons/blob/OSCAR/persistence/sensorhub-datastore-postgis/src/main/java/org/sensorhub/impl/datastore/postgis/store/obs/OscarTieredObsStore.java) and [`DatabasePurger`](services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/purge/DatabasePurger.java) so high-rate mobile GPS (`location`) and 1 Hz spectra archive strictly to Parquet without growing `ONLY oscar.obs`.
- **Self-Contained Unit Tests:** Keep JUnit coverage in `sensors/sensorhub-system-lane/src/test/java` wired into [`.github/workflows/ci.yml`](.github/workflows/ci.yml).

---

## 3. Branch Workflow & Required Local Verification

Review-group developers have **Write (branch-maintainer)** access to collaborate directly on shared feature/fix branches in `ORNL/osh-oakridge-modules` (`feat/*`, `fix/*`), which triggers `.github/workflows/ci.yml` automatically. Merging to `main` and pushing `v*` release tags are restricted to the Repository Admin via GitHub Rulesets.

> **Cross-Repo CI Tip:** `.github/workflows/ci.yml` checks whether `ORNL/oscar` has a branch with the **exact same branch name** as your PR branch; if found, CI checks out that matching `ORNL/oscar` branch as the build root (otherwise `ORNL/oscar@main`).

Run from the `ORNL/oscar` workspace root before opening or updating a PR:

```bash
node tools/validate-release-metadata.js
./gradlew --no-parallel \
  :sensorhub-service-oscar:test \
  :sensorhub-webui-oscar:test \
  :sensorhub-service-bucket:test \
  :sensorhub-service-dailyfile-journal:test \
  :sensorhub-system-lane:test \
  :sensorhub-security-basic-session:test \
  :sensorhub-driver-aspect:test \
  :sensorhub-driver-rs350:test \
  :sensorhub-driver-kromek-d3s:test \
  :sensorhub-driver-kromek-d5:test \
  :sensorhub-driver-rapiscan:test
./gradlew assemble -x osgi
```
