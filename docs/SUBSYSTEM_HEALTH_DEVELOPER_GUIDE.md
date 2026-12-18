# OSCAR Predictive Subsystem Health Developer Guide ("Long-Term Status of Health")

This guide is the canonical developer reference for extending, tuning, and integrating detectors with OSCAR's **Predictive Subsystem Health ("Long-Term Status of Health")** architecture.

## Architecture Overview

Predictive Subsystem Health runs as a three-layer pipeline inside `com.botts.impl.service.oscar.diagnostics.health`:

1. **Layer 0 — Passive `O(1)` Ingestion & Bounded Historical Backfill:**
   - [`SubsystemHealthManager`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SubsystemHealthManager.java) passively subscribes to live OpenSensorHub `DataEvent` topics on each `LaneSystem` and `MobileDetectorSystem` in bounded `O(1)` RAM using streaming Welford variance (`OnlineWelfordAccumulator`) and `P²` quantile estimators (`P2QuantileEstimator`).
   - Hourly rollups are flushed atomically to compressed monthly NDJSON shards (`<stateDir>/subsystem-health/rollups/{lanes,mobile,host}/YYYY-MM.ndjson.gz`) with a bounded hot RAM ring (`hotRingDays`, default `90` days; evaluation queries up to `180` days of lane rollups for multi-month aging drift).
   - [`SubsystemHealthBackfillWorker`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SubsystemHealthBackfillWorker.java) backfills historical months newest-first from sealed Parquet archives on a single dedicated background thread using a single read-only DuckDB connection (`SET threads = 1; SET memory_limit = '256MB';`), yielding to interactive DuckDB queries and honoring the 2-session concurrency cap.
2. **Layer 1 — Pluggable Statistical & Physics Assessment Rules (`SubsystemAssessmentRule` SPI):**
   - All 20 built-in calibrated OSCAR rules (`priority = 100`) live as standalone [`SubsystemAssessmentRule`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rule/SubsystemAssessmentRule.java) classes under [`com.botts.impl.service.oscar.diagnostics.health.rules`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/) (sharing pure-math, channel-validation, and sparkline utilities in [`BuiltInRuleHelpers`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/BuiltInRuleHelpers.java)) and are registered in canonical order by [`BuiltinSubsystemAssessmentRules.createAll()`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rule/BuiltinSubsystemAssessmentRules.java).
   - [`SubsystemAssessmentRegistry`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rule/SubsystemAssessmentRegistry.java) loads those 20 built-in rules plus any external `SubsystemAssessmentRule` implementations discovered via `java.util.ServiceLoader`, while [`SubsystemHealthEvaluator`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SubsystemHealthEvaluator.java) serves as the lean evaluation coordinator.
   - External rules with `priority() < 100` override built-in rules for matching `(targetDtc, EquipmentProfile)` combinations while allowing distinct rules for non-overlapping equipment families to coexist.
   - Operators can inspect active rules, defaults, bounds, and effective values via `GET /sensorhub/oscar/diagnostics/rules` and adjust them at runtime via `SubsystemDiagnosticsConfig.disabledRuleIds` and `SubsystemDiagnosticsConfig.ruleParameterOverridesJson`.
3. **Layer 2 — Pluggable Hardware-Aware Diagnostic Advisors (`EquipmentDiagnosticAdvisor` SPI):**
   - [`EquipmentDiagnosticAdvisorRegistry`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/advisor/EquipmentDiagnosticAdvisorRegistry.java) enriches every Layer 1 `TriggeredAssessment` with equipment-specific operator impact, possible causes, step-by-step field checks, and reachback notes via `ServiceLoader`.
   - Operators can inspect loaded advisors via `GET /sensorhub/oscar/diagnostics/advisors`.

---

## Non-Negotiable Operational Invariants

All custom drivers, Layer 1 rules, and Layer 2 advisors must honor OSCAR's 10-year 50-lane operational constraints:

- **Zero growing SQL indexes & zero PostgreSQL DDL/schema changes:** Predictive Subsystem Health persists exclusively to atomic JSON state and monthly gzipped NDJSON rollup shards under `<stateDir>/subsystem-health/`.
- **Zero DuckDB queries on HTTP request threads:** All `/sensorhub/oscar/diagnostics/*` endpoints, `SUBSYSTEM_HEALTH` reports (PDF/CSV/JSON/XLSX), and support bundles read exclusively from in-memory snapshots and compressed NDJSON rollup shards.
- **Strict DuckDB 2-session cap:** Only `SubsystemHealthBackfillWorker` opens read-only DuckDB sessions, strictly capped to 1 background permit (`summary-backfill`) so an interactive slot remains reserved.
- **Non-blocking EventBus ingestion:** Live ingestion handlers must never block, perform disk I/O, or throw onto OpenSensorHub publisher threads.
- **Privacy Redaction Gate compliance:** Custom `ruleId()` identifiers should use lowercase ASCII reverse-identifier tokens without hostnames, URLs, IP addresses, URNs, or `.com`/`.org`/`.local`/`.internal` suffixes (for example `acme.spectral.gamma.fft-diurnal`) so anonymous provenance passes [`FleetReliabilityExporter.verifyPrivacyGate`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/FleetReliabilityExporter.java) unmodified.

---

## SWE Output, Field, Unit & Cadence Telemetry Contract

`SubsystemHealthManager` (live EventBus) and `SubsystemHealthBackfillWorker` (Parquet V2 archives) recognize the following OpenSensorHub SWE output names and fields automatically on every registered `LaneSystem` and `MobileDetectorSystem`:

### Fixed Portal & Lane Subsystem Streams (`LaneSystem`)

| SWE Output Name | Primary Producer(s) | Required / Consumed Fields (Live DataBlock Index / Archive JSON Key) | Units / Semantics | Nominal Cadence | Feeds DTCs |
| --- | --- | --- | --- | --- | --- |
| `gammaCounts` | `sensorhub-driver-rapiscan`, `sensorhub-driver-aspect` | `samplingTime` (`0`), `alarmState` (`1`: `Background`, `Alarm`, `Fault - Gamma High`, `Fault - Gamma Low`), `gammaGrossCount` (`2`), optional 4-channel `gammaCount1..4` or `gammaCountPerInterval1..4` (`3..6`) | `counts/interval` (`cps` at 1 Hz) | 1 Hz (typical) or 0.2–5 Hz | `DIAG-WEATHER-RAINFALL`, `DIAG-GAMMA-DIURNAL`, `DIAG-GAMMA-DRIFT`, `DIAG-GAMMA-ALIGNMENT`, `DIAG-GAMMA-HV-SHORT`, `DIAG-GAMMA-SUPPRESSION`, `DIAG-GAMMA-HIGH-REPEAT`, `DIAG-GAMMA-SEASONAL` |
| `gammaThreshold` | `sensorhub-driver-rapiscan` | `samplingTime`, `threshold` (nominal alarm threshold in cps) | `counts/interval` | On background update (~1–60 s) | `DIAG-GAMMA-SUPPRESSION` (sub-threshold gamma alarm detection) |
| `neutronCounts` | `sensorhub-driver-rapiscan`, `sensorhub-driver-aspect` | `samplingTime` (`0`), `alarmState` (`1`: `Background`, `Alarm`, `Fault - Neutron High`), `neutronGrossCount` (`2`), optional 4-channel `neutronCount1..4` (`3..6`) | `counts/interval` (`nps` at 1 Hz) | 1 Hz (typical) | `DIAG-WEATHER-RAINFALL` (flat-neutron confirmation), `DIAG-NEUTRON-CORONA`, `DIAG-NEUTRON-DRIFT`, `DIAG-RF-GAMMA-NEUTRON` |
| `occupancy` | `sensorhub-driver-rapiscan` / `sensorhub-driver-aspect` / `sensorhub-system-lane` | `samplingTime` (`0`), `occupancyCount` daily counter (`1`), `startTime` (`2`), `endTime` (`3`), `gammaAlarm` (`5`), `neutronAlarm` (`6`), `maxGamma` (`7`) | `epoch s`, `boolean`, `cps`, daily int counter | Event-driven (per vehicle transit) | `DIAG-OCC-SPEED-ANOMALY`, `DIAG-GAMMA-SUPPRESSION`, `DIAG-RF-GAMMA-NEUTRON`, `DIAG-CONFIG-OR-REBOOT` (daily counter reset) |
| `speed` | `sensorhub-driver-rapiscan`, `sensorhub-driver-aspect` | `samplingTime` (`0`), `speedKph` (`3` live / `speedKph` or `speed` JSON) | `km/h` (`>100 kph` automatically filtered as photo-beam window artifacts) | Event-driven (per vehicle transit) | `DIAG-OCC-SPEED-ANOMALY` |
| `tamper` | `sensorhub-driver-rapiscan` | `samplingTime` (`0`), `tamperStatus` (`1`, `boolean`: `true` = active tamper) | `boolean` | Event-driven (`TT`/`TC` transitions) | `DIAG-TAMPER-FLAP`, `DIAG-POWER-LOSS-TAMPER`, `DIAG-GAMMA-DRIFT` (6h post-tamper onset correlation) |
| `connectionStatus` (RPM) | `sensorhub-driver-rapiscan`, `sensorhub-driver-aspect` | `samplingTime` (`0`), `isConnected` (`1`, `boolean`) | `boolean` | Event-driven + heartbeat | `DIAG-NET-CORRELATED-DROP`, `DIAG-POWER-LOSS-TAMPER` (backup battery survival duration), `DIAG-OCC-SPEED-ANOMALY` (online gate) |
| `setupGamma` | `sensorhub-driver-rapiscan` | `samplingTime` (`0`), `highBackgroundFault` (`1`), `lowBackgroundFault` (`2`), `occupancyHoldin` (`4`), `nsigma` (`5`), `detectors` SG2 bitmask (`6`), `controlLowLevelDiscriminator` (`7`), `controlUpperLevelDiscriminator` (`8`), `slaveLowLevelDiscriminator` (`12`), `slaveUpperLevelDiscriminator` (`13`), `backgroundTime` (`14`), `backgroundSigma` (`15`) | Controller units / bitmask string | Daily midnight rollover & program-mode exit | `DIAG-CONFIG-OR-REBOOT` |
| `setupNeutron` | `sensorhub-driver-rapiscan` | `samplingTime` (`0`), `highBackgroundFault` (`1`), `alphaValue` (`3`), `zMaxValue` (`4`), `backgroundTime` (`6`), `controlLowLevelDiscriminator` (`7`), `controlUpperLevelDiscriminator` (`8`), `slaveLowLevelDiscriminator` (`9`), `slaveUpperLevelDiscriminator` (`10`) | Controller units | Daily midnight rollover & program-mode exit | `DIAG-CONFIG-OR-REBOOT` |
| `dailyFile` | `sensorhub-driver-rapiscan`, `sensorhub-driver-aspect` | Raw legacy CSV lines (`SG1`, `SG2`, `SG3`, `SN1`, `SN2`, `GX`) when typed setup streams are absent | CSV text | Daily / event-driven | `DIAG-CONFIG-OR-REBOOT` |
| `connectionStatus` (Camera) | `sensorhub-driver-ffmpeg` (`FFMPEGSensorBase`) | `samplingTime` (`0`), `isConnected` (`1`, `boolean`); optional nighttime low-luminance % (`nightLowLumaPct`) | `boolean`, `%` | Event-driven + reconnect cycle | `DIAG-CAM-OPTICS-OCR` |
| `vehicleOcr` | `sensorhub-process-ocr` (published via `LaneSystem`) | `sampleTime` (`0`), `value` / `normalizedValue`, `confidence` (`4`, `0.0..1.0`), `checksumValid` | `0.0–1.0` confidence | Event-driven (async per alarm/occupancy) | `DIAG-CAM-OPTICS-OCR` |

### Mobile Spectroscopic Subsystem Streams (`MobileDetectorSystem`)

| SWE Output Name | Primary Producer(s) | Consumed Fields | Units / Semantics | Nominal Cadence | Feeds DTCs |
| --- | --- | --- | --- | --- | --- |
| `status` (or Kromek `KromekSerialStatusReport`) | `sensorhub-driver-rs350`, `sensorhub-driver-kromek-d5` | `batteryCharge` / `batteryLevel` (`%`), optional `estimatedFullRuntimeMin`, `coldStartStabSec`, `stabilizationLockLoss`, `k40PeakDriftPct`, `energyResolutionFwhmPct`, `rtcClockSkewSec` | `%`, `min`, `s`, `%` | 0.1–1 Hz while connected | `DIAG-MOBILE-STAB-BATT` |
| `location` (or `KromekSerialRadiometricStatusReport`) | `sensorhub-driver-rs350`, `sensorhub-driver-kromek-d5` | GPS fix validity (`latitude`/`longitude` presence; coordinates are never persisted into rollups or fleet exports) | Fix-present / fix-lost counts only | 1 Hz | `DIAG-MOBILE-STAB-BATT` |
| `connectionStatus` | `sensorhub-driver-rs350`, `sensorhub-driver-kromek-d5` | `samplingTime`, `isConnected` (`boolean`) | `boolean` | Event-driven | `DIAG-MOBILE-STAB-BATT` |

### Host, UPS & Gateway TLS Snapshots

- **Host SMART / Thermal / NIC / NTP:** Read-only JSON file at `/run/oscar-host-health/status.json` (configurable via `SubsystemDiagnosticsConfig.hostHealthStatusPath`), polled by `HostHealthStatusInspector`. Feeds `DIAG-HOST-STORAGE-THERMAL` and `DIAG-NET-CORRELATED-DROP`.
- **Host UPS Telemetry:** Read-only JSON file at `/run/oscar-ups/status.json`, polled by `UpsStatusInspector`. Feeds `DIAG-UPS-POWER-QUALITY`.
- **Gateway HTTPS TLS Certificate:** Inspected read-only by `GatewayTlsCertInspector`. Feeds `DIAG-HOST-STORAGE-THERMAL`.

---

## Complete Built-in Layer 1 `SubsystemAssessmentRule` Catalog

All 20 built-in rules ship at `priority = 100` (rules #1–19 at version `4.1.0`; rule #20 `oscar.builtin.gamma.seasonal-and-yoy` at version `4.1.3`). Every parameter below can be inspected via `GET /sensorhub/oscar/diagnostics/rules` and tuned via `SubsystemDiagnosticsConfig.ruleParameterOverridesJson` (strictly validated and clamped to `[min, max]`).

| Rule ID | Target DTC | Families | Tunable Parameters (`type`, `default`, `min..max`, `unit`) | Physics / Statistical Basis |
| --- | --- | --- | --- | --- |
| `oscar.builtin.weather.rainfall-washout` | `DIAG-WEATHER-RAINFALL` | `*` | `gammaRiseFactor` (`DOUBLE`, `1.15`, `1.05..2.0`, `ratio`); `neutronFlatTolerancePct` (`DOUBLE`, `10.0`, `2.0..50.0`, `%`) | Concerted all-channel `Rn-222 -> Pb-214` rainout gamma rise (`>=15%`) with flat neutron counts and 2–4h decay tail; suppresses false drift and repeat Gamma High alerts during rain. |
| `oscar.builtin.gamma.diurnal-oscillation` | `DIAG-GAMMA-DIURNAL` | `*` | `diurnalAmplitudeThresholdPct` (`DOUBLE`, `20.0`, `5.0..80.0`, `%`); `minConsecutiveDays` (`INT`, `3`, `1..7`, `days`); `minFlaggedDays` (`INT`, `5`, `1..7`, `days`) | Detects repeated 24h thermal/PMT diurnal gamma oscillation exceeding threshold or `>=3x` site peer diurnal median. |
| `oscar.builtin.gamma.baseline-drift` | `DIAG-GAMMA-DRIFT` | `*` | `shortTermShiftThresholdPct` (`DOUBLE`, `15.0`, `5.0..60.0`, `%`); `maintenanceShiftThresholdPct` (`DOUBLE`, `25.0`, `10.0..80.0`, `%`); `longTermRampThresholdPct` (`DOUBLE`, `8.0`, `3.0..40.0`, `%`); `longTermMinCleanDays` (`INT`, `45`, `30..150`, `days`) | Dual-horizon detector: (1) 14-day two-sided Page-Hinkley step-shift with 6h post-tamper correlation and multi-lane site-median suppression; (2) 45–180d peer-normalized slow-ramp PMT/HV aging check requiring monotonic progression across 4 contiguous quartile intervals on clean non-rainfall days. |
| `oscar.builtin.gamma.channel-alignment` | `DIAG-GAMMA-ALIGNMENT` | `*` | `gammaAlignmentDivergencePct` (`DOUBLE`, `20.0`, `5.0..75.0`, `%`); `minDivergentHours24h` (`INT`, `12`, `3..24`, `hours`) | Single gamma detector (`g1..g4`) or Master/Slave pillar divergence from sibling channels sustained across `>=12h` in 24h. |
| `oscar.builtin.gamma.hv-short-and-gl` | `DIAG-GAMMA-HV-SHORT` | `*` | `highFanoThreshold` (`DOUBLE`, `6.0`, `2.0..25.0`, `ratio`); `pairedFanoThreshold` (`DOUBLE`, `3.0`, `1.5..15.0`, `ratio`); `minBadHours24h` (`INT`, `6`, `1..24`, `hours`); `gammaLow7dThreshold` (`INT`, `5`, `1..50`, `faults`); `gammaLow24hThreshold` (`INT`, `3`, `1..30`, `faults`) | Poisson-aware (`5.5σ`/`4.5σ`) bidirectional HV swings paired with Fano variance/mean gating, standalone excess Fano noise, peer-gated stuck/dead scaler detection (`Fano < 0.05` vs Poisson peers), and repeated Gamma Low (`GL`) faults. |
| `oscar.builtin.gamma.background-suppression` | `DIAG-GAMMA-SUPPRESSION` | `*` | `minDipEvents7d` (`INT`, `3`, `1..50`, `events`); `minSubThresholdAlarms7d` (`INT`, `3`, `1..50`, `alarms`) | Repeated `>=10%` background suppression dips paired with sub-threshold gamma alarms (e.g., parked vehicles shielding detectors during background update). |
| `oscar.builtin.gamma.high-fault-repeat` | `DIAG-GAMMA-HIGH-REPEAT` | `*` | `gammaHigh7dThreshold` (`INT`, `5`, `1..50`, `faults`); `gammaHigh24hThreshold` (`INT`, `3`, `1..30`, `faults`) | Recurring non-rainfall quick-recovery Gamma High (`GH`) faults with 8-hour UTC shift-window clustering (e.g., adjacent NII X-ray interference). |
| `oscar.builtin.neutron.corona-and-spikes` | `DIAG-NEUTRON-CORONA` | `*` | `minChannelSpikes7d` (`INT`, `5`, `2..50`, `spikes`); `singleHourSpikeThreshold` (`INT`, `8`, `3..50`, `spikes`); `morningCoronaRatio` (`DOUBLE`, `1.35`, `1.1..5.0`, `ratio`); `minMorningCoronaDays` (`INT`, `2`, `1..7`, `days`) | Single-channel He-3 HV corona spike bursts (`>= max(8, 5x sib, sib + 7σ)`) or anti-phase early-morning (`04:00–08:00 UTC`) moisture-cycle elevation vs midday baseline. |
| `oscar.builtin.neutron.baseline-drift` | `DIAG-NEUTRON-DRIFT` | `*` | `shiftThresholdPct` (`DOUBLE`, `25.0`, `10.0..100.0`, `%`); `minAbsoluteDeltaNps` (`DOUBLE`, `0.30`, `0.05..5.0`, `nps`); `abnormalFanoHoursThreshold` (`INT`, `24`, `6..168`, `hours`) | Sustained 14-day neutron rate shift (peer-suppressed for site-wide environmental shifts on `>=4`-lane sites, with absolute `nps` floor) or prolonged abnormal neutron Fano ratio (`>3.0` or `<0.15`). |
| `oscar.builtin.neutron.rf-gamma-crosstalk` | `DIAG-RF-GAMMA-NEUTRON` | `*` | `minEvents7d` (`INT`, `3`, `1..30`, `events`) | Simultaneous Gamma + Neutron alarms where neutron counts occur exclusively in the Master pillar (`(n1+n2) >= 4 * (n3+n4)`), indicating RF/HV crosstalk. |
| `oscar.builtin.tamper.switch-chatter` | `DIAG-TAMPER-FLAP` | `*` | `minTransitions24h` (`INT`, `5`, `2..100`, `transitions`); `maxMedianDwellSec` (`DOUBLE`, `30.0`, `1.0..300.0`, `s`) | Single-lane high-frequency cabinet tamper chatter with short dwell (`<30s`); suppressed automatically on lanes experiencing site AC power loss. |
| `oscar.builtin.power.tamper-and-battery-survival` | `DIAG-POWER-LOSS-TAMPER` | `*` | `minSimultaneousLanes` (`INT`, `2`, `2..20`, `lanes`); `shortBatterySurvivalThresholdMin` (`DOUBLE`, `120.0`, `15.0..360.0`, `min`) | Correlates simultaneous multi-lane tamper onset (`<=30s`), 5–9h backup depletion signatures, and `<120m` early battery collapse during AC outages. |
| `oscar.builtin.occupancy.speed-and-alarm-anomaly` | `DIAG-OCC-SPEED-ANOMALY` | `*` | `modalSpeedThresholdKph` (`DOUBLE`, `16.0`, `5.0..60.0`, `kph`); `gammaAlarmRateThresholdPct` (`DOUBLE`, `3.0`, `0.5..25.0`, `%`); `ghostOccupancy24hThreshold` (`INT`, `20`, `5..200`, `occupancies`); `missingSpeedRatioThreshold` (`DOUBLE`, `0.40`, `0.10..0.95`, `ratio`); `stuckAlarmRatio24h` (`DOUBLE`, `0.85`, `0.50..1.00`, `ratio`) | Dead occupancy sensor (`0` occ over 48h vs active peers), stuck every-occupancy alarming, `<1s` ghost triggers, peer-gated missing speed, modal transit speed (`>100 kph` excluded), and peer NORM-normalized gamma alarm rate. |
| `oscar.builtin.camera.optics-rtsp-and-ocr` | `DIAG-CAM-OPTICS-OCR` | `CAMERA_RTSP`, `*` | `cameraDrops24hThreshold` (`INT`, `6`, `2..100`, `drops`); `cameraOfflineSec24hThreshold` (`INT`, `900`, `60..43200`, `s`); `ocrConfidenceDropRatio` (`DOUBLE`, `0.75`, `0.30..0.95`, `ratio`); `webrelayErrors24hThreshold` (`INT`, `5`, `1..100`, `errors`) | RTSP disconnect churn (subtracting simultaneous multi-lane restart floors on `>=4`-lane sites), nighttime IR low-luminance failure, `>=25%` OCR P50 confidence drop, and WebRelay control error bursts. |
| `oscar.builtin.mobile.stabilization-and-battery` | `DIAG-MOBILE-STAB-BATT` | `MOBILE_SPECTROSCOPIC`, `RS350`, `KROMEK_D5`, `*` | `minEstimatedRuntimeMin` (`DOUBLE`, `480.0`, `60.0..1440.0`, `min`); `runtimeDecay30dThresholdPct` (`DOUBLE`, `30.0`, `10.0..80.0`, `%`); `maxStabilizationP95Sec` (`DOUBLE`, `300.0`, `30.0..1800.0`, `s`); `maxK40DriftPct` (`DOUBLE`, `2.0`, `0.5..10.0`, `%`); `maxRtcSkewSec` (`DOUBLE`, `30.0`, `5.0..600.0`, `s`) | Handheld/backpack battery runtime decay, K-40 stabilization latency and lock losses, FWHM resolution degradation, RTC clock skew, and GPS fix loss. |
| `oscar.builtin.network.correlated-outage-and-uplink` | `DIAG-NET-CORRELATED-DROP` | `NETWORK_SWITCH`, `HOST_SERVER`, `*` | `nicErrors24hThreshold` (`INT`, `100`, `10..100000`, `packets`); `ntpOffsetMsThreshold` (`DOUBLE`, `500.0`, `50.0..10000.0`, `ms`); `uffSmbLatencyMsThreshold` (`DOUBLE`, `5000.0`, `500.0..60000.0`, `ms`); `tunnelDrops24hThreshold` (`INT`, `6`, `2..100`, `drops`) | Correlated `>=3`-lane disconnect bursts within `<=3s`, host NIC speed downgrade, hardware RX/TX errors, carrier flaps, sustained RX drops, NTP drift, Cargo UFF SMB stalls, and Zero-Trust tunnel churn. |
| `oscar.builtin.host.storage-thermal-and-tls` | `DIAG-HOST-STORAGE-THERMAL` | `HOST_SERVER`, `*` | `nvmeWearThresholdPct` (`DOUBLE`, `80.0`, `50.0..99.0`, `%`); `diskUsedThresholdPct` (`DOUBLE`, `85.0`, `60.0..98.0`, `%`); `diskProjectionDaysThreshold` (`DOUBLE`, `30.0`, `3.0..180.0`, `days`); `thermalThrottleHours24h` (`INT`, `3`, `1..24`, `hours`); `tlsExpiryDaysThreshold` (`INT`, `30`, `3..90`, `days`) | NVMe/USB SSD SMART wear & media errors, CPU thermal throttling, least-squares disk burn projection to 85%, stale backups (`>48h`), and gateway TLS certificate expiration. |
| `oscar.builtin.ups.power-quality-and-runtime` | `DIAG-UPS-POWER-QUALITY` | `UPS_POWER`, `HOST_SERVER`, `*` | `brownouts30dThreshold` (`INT`, `5`, `1..100`, `events`); `outages7dThreshold` (`INT`, `3`, `1..50`, `events`); `runtimeDecay30dThresholdPct` (`DOUBLE`, `30.0`, `10.0..80.0`, `%`) | UPS replace-battery faults, brownout bursts (`<105V`), repeated on-battery transfers, and 30-day full-charge runtime decay. |
| `oscar.builtin.controller.config-and-reboot` | `DIAG-CONFIG-OR-REBOOT` | `*` | `siteRolloverMinLanes` (`INT`, `3`, `2..50`, `lanes`); `clockSkewMinutesThreshold` (`DOUBLE`, `15.0`, `5.0..120.0`, `min`); `maintenanceReboots7dThreshold` (`INT`, `3`, `2..20`, `reboots`) | Controller setup edits, `SG2` detector mask reductions, midnight clock skew, and isolated mid-day power cycles; filters out simultaneous `>=3`-lane site rollovers or planned site restarts. |
| `oscar.builtin.gamma.seasonal-and-yoy` | `DIAG-GAMMA-SEASONAL` | `*` | `yoyBaselineDriftThresholdPct` (`DOUBLE`, `10.0`, `4.0..40.0`, `%`); `seasonalAmplitudeThresholdPct` (`DOUBLE`, `25.0`, `8.0..80.0`, `%`); `seasonalGrowthThresholdPct` (`DOUBLE`, `8.0`, `3.0..30.0`, `%`); `yoyFanoDeltaThreshold` (`DOUBLE`, `0.40`, `0.15..2.0`, `ratio`); `yoyFanoAbsoluteFloor` (`DOUBLE`, `1.60`, `1.20..5.0`, `ratio`); `minMonthsForSeasonal` (`INT`, `9`, `6..12`, `months`) | Multi-year (up to `120` months in `O(1)` closed-month cache) detector stability: same-calendar-month YoY quiet pre-dawn (`02:00–05:00` local) baseline drift, excessive/widening annual seasonal amplitude, and YoY stationary within-hour 1 Hz peak-window (`12:00–16:00` local) Fano degradation with peer normalization. |

---

## How Each Long-Term Maintenance Indicator Works (Logic, Gating & Parameters)

This section explains in plain language how OSCAR evaluates each of the 20 built-in long-term maintenance indicators, what false-positive suppressions are applied before an alert is raised, how severity escalates (`ADVISORY` -> `MAINTENANCE` -> `CRITICAL`), and how every global and per-rule parameter modifies detector behavior.

### Shared Engine Concepts & Global Settings

All 20 built-in calibrated rules live as individual standalone `SubsystemAssessmentRule` classes under [`com.botts.impl.service.oscar.diagnostics.health.rules.*`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/) (sharing pure-math utilities in [`BuiltInRuleHelpers`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/BuiltInRuleHelpers.java)) and are registered in canonical evaluation order by [`BuiltinSubsystemAssessmentRules.createAll()`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rule/BuiltinSubsystemAssessmentRules.java). [`SubsystemHealthEvaluator`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SubsystemHealthEvaluator.java) serves as the lean evaluation coordinator—scheduling registered rules on the periodic interval configured under `OSCARServiceConfig -> subsystemDiagnosticsConfig`, computing peer baselines and cross-rule suppressions, applying post-`resolvedAt` cutoffs and Smart Re-Arming transitions, and enriching findings through Layer 2 advisors (see [Adding Built-in Rule #21+](#adding-built-in-rule-21-3-step-core-recipe) when extending the shipped catalog):

| Global Setting (`SubsystemDiagnosticsConfig`) | Default | Clamped Range | What It Controls |
| --- | --- | --- | --- |
| `enabled` | `true` | `boolean` | Turns passive `O(1)` rollup accumulation and periodic diagnostic evaluation on or off. |
| `hotRingDays` | `90` | `7..365` days | Trailing days of hourly rollups kept in RAM; older history remains on disk in compressed monthly shards (`YYYY-MM.ndjson.gz`). Multi-month drift checks read up to `180` days. |
| `evaluationIntervalMinutes` | `15` | `1..180` min | Cadence of periodic rule evaluations and host/UPS/TLS snapshot checks. |
| `flushIntervalMinutes` | `5` | `1..60` min | Cadence of atomic flushes of updated monthly NDJSON rollup shards to disk. |
| `peerNormalizationMinLanes` | `4` | `2..20` lanes | Minimum active portal lanes with gamma telemetry required to enable cross-lane `SITE_MEDIAN` normalization; smaller sites fall back automatically to a rolling 7-day `SELF_BASELINE`. |
| `diurnalAmplitudeThresholdPct` | `20.0` | `> 1.0` (`%`) | Legacy/shortcut default inherited by `oscar.builtin.gamma.diurnal-oscillation` (`diurnalAmplitudeThresholdPct`). |
| `gammaAlignmentDivergencePct` | `20.0` | `> 1.0` (`%`) | Legacy/shortcut default inherited by `oscar.builtin.gamma.channel-alignment` (`gammaAlignmentDivergencePct`). |
| `modalSpeedThresholdKph` | `16.0` | `> 1.0` (`kph`) | Legacy/shortcut default inherited by `oscar.builtin.occupancy.speed-and-alarm-anomaly` (`modalSpeedThresholdKph`). |
| `gammaAlarmRateThresholdPct` | `3.0` | `> 0.1` (`%`) | Legacy/shortcut default inherited by `oscar.builtin.occupancy.speed-and-alarm-anomaly` (`gammaAlarmRateThresholdPct`). |
| `backfillEnabled` | `true` | `boolean` | Enables automatic newest-first historical backfill from sealed Parquet archives. |
| `backfillMaxMonths` | `120` | `1..240` months | Maximum UTC calendar months scanned newest-first (`120` = 10 years). |
| `backfillInitialDelaySeconds` | `45` | `0..3600` s | Startup warmup delay before background backfill starts (`OSCAR_SUBSYSTEM_BACKFILL_DELAY_SEC` override). |
| `backfillInterBatchPauseMs` | `750` | `0..10000` ms | Sleep pause between `<= 16 MiB` / `<= 64`-file Parquet batches so background backfill leaves ample CPU headroom on 4-core hosts and yields to interactive queries. |
| `disabledRuleIds` | `""` | CSV rule IDs | Comma/whitespace-separated Layer 1 `ruleId` values to skip during evaluation. |
| `ruleParameterOverridesJson` | `""` | JSON object | Per-rule numeric parameter overrides; out-of-range values are safely clamped to each parameter's `[min, max]` bounds. |

**Cross-Rule Suppressions & Shared Guards:**
- **Peer Normalization (`PeerBaselineNormalizer`):** Whenever at least `peerNormalizationMinLanes` (default `4`) portal lanes report gamma data, OSCAR computes the site-wide hourly median (`p50`) and interquartile band (`p25–p75`) plus each date's site-median diurnal amplitude. Sites with fewer active lanes fall back automatically to `SELF_BASELINE` (trailing 7-day self-median).
- **Rainfall Suppression:** Hours classified as benign rainfall washout (`DIAG-WEATHER-RAINFALL`) are excluded automatically from `DIAG-GAMMA-DIURNAL`, `DIAG-GAMMA-DRIFT`, `DIAG-GAMMA-ALIGNMENT`, and `DIAG-GAMMA-HIGH-REPEAT` so rainstorms never generate false hardware maintenance tickets.
- **Site Power-Loss Suppression:** Lanes implicated in `DIAG-POWER-LOSS-TAMPER` are excluded automatically from single-lane `DIAG-TAMPER-FLAP` alerts so utility outages are reported once at the site level.
- **Smart Re-Arming State Machine & Post-Resolution Cutoff:** Every indicator transitions through `ACTIVE`, `DEFERRED_MAINTENANCE`, `SNOOZED`, `DISMISSED_AT_BASELINE`, and `RESOLVED` (sorted in that exact order, with `RESOLVED` retained `90` days after clearing).
  - **Snooze (`SNOOZE_24H` / `SNOOZE_7D` / `SNOOZE_30D` -> `SNOOZED`):** Mutes the indicator until its timer expires, when it returns to `ACTIVE`.
  - **Defer to Maintenance (`DEFER_FOR_MAINTENANCE` -> `DEFERRED_MAINTENANCE`):** Indefinitely mutes an ongoing issue from the main Dashboard (`/`) exception strip (`exceptionStrip.activeMaintenanceCount`, `criticalMaintenanceCount`, and `affectedSummary` strictly count `ACTIVE` indicators, while `exceptionStrip.deferredMaintenanceCount` tracks deferred items) without accepting it as normal (`DISMISSED_AT_BASELINE`), while keeping the card visibly open by default on `/health` (`includeDismissed=false`). It persists indefinitely across restarts until maintenance clears the fault (auto-transitioning to `RESOLVED`) or Smart Re-Arming wakes it back up.
  - **Smart Re-Arming:** `DEFERRED_MAINTENANCE`, `SNOOZED`, and `DISMISSED_AT_BASELINE` indicators immediately re-arm to `ACTIVE` (incrementing `ack.rearmCount`) if severity escalates (e.g., `ADVISORY -> MAINTENANCE` or `MAINTENANCE -> CRITICAL`) or if `currentRateMetric >= 2.0 * baselineRate` (or `>= 2.0` when acknowledged from a zero baseline).
  - **Post-`resolvedAt` Cutoff (`RESOLVE` -> `RESOLVED`):** When an operator marks an indicator `RESOLVED`, subsequent evaluations re-evaluate ONLY the matching rule against a post-`resolvedAt` context (skipping pre-repair hourly rollups including the partial pre-repair hour bucket, pre-repair disconnect/tamper events, host/UPS snapshots whose `updatedAt <= resolvedAt`, and TLS status within `1` hour of `resolvedAt`, while keeping peer-lane baselines intact). Pre-resolution history never snaps a resolved indicator back to `ACTIVE`; if new post-`resolvedAt` telemetry crosses the threshold again, the indicator cleanly re-arms `RESOLVED -> ACTIVE` (`ack.rearmCount++`) with fresh post-resolution metrics.

---

### Gamma Detector & Weather Indicators

#### 1. `DIAG-WEATHER-RAINFALL` — Rainfall Radon Washout Classifier (`oscar.builtin.weather.rainfall-washout`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · Always `ADVISORY` (informational weather notice).
- **Inputs & Window:** Hourly `gammaBgMean`, 4-channel `gammaChannelMeans` (`g1..g4`), and `neutronBgMean` over the trailing 24 hours (evaluated per lane across the full active window to tag rainfall hours).
- **How the Logic Works:**
  1. For each hour with valid gamma samples, OSCAR computes the pre-event gamma and neutron medians from up to `6` preceding clean (non-rainfall) hours (requiring at least `2` prior valid hours).
  2. An onset hour qualifies when total gamma rises to at least `gammaRiseFactor` (`1.15x`) of the pre-event baseline **while** neutron background stays flat (`|delta| / baseN < neutronFlatTolerancePct / 100`, or `|delta| <= 0.4 nps` when `baseN <= 0.5 nps`). When 4-channel gamma means are present, all four channels must rise cohesively (`minChannelRatio >= 1.10` and `maxChannelRatio / minChannelRatio <= 1.35`).
  3. OSCAR then walks forward up to `8` contiguous hours while gamma stays `>= 1.05x` baseline, neutrons remain flat, and channels stay cohesive (`>= 1.02x`, spread `<= 1.35`).
  4. To separate genuine rainout (`Rn-222 -> Pb-214`, ~2–4 h decay) from a permanent hardware step shift, the event is tagged as rainfall **only** if gamma returns below `1.05x` baseline within `<= 8` hours, **or** if it is still active at the end of the series within `<= 4` hours (with decay `< 0.96 * peak` or `<= 3` hours elapsed).
  5. If at least `2` lanes are affected in 24 hours, OSCAR emits one site-wide indicator (`Site Weather (Rainfall Washout)`); otherwise it targets the single lane. If the latest rain hour is within the trailing `6` hours, `/health` displays the informational weather banner while noting that secondary inspection still applies for alarms or faults.
- **Tunable Parameters:**
  - `gammaRiseFactor` (default `1.15`, range `1.05..2.0`, `ratio`): Minimum concerted gamma multiplier above pre-event baseline. Raise if light humidity swings falsely tag rain; lower to catch subtle showers.
  - `neutronFlatTolerancePct` (default `10.0`, range `2.0..50.0`, `%`): Maximum allowed neutron percentage change during the gamma rise. Raise on low-count sites with noisy neutron averages.

#### 2. `DIAG-GAMMA-DIURNAL` — Gamma Diurnal Oscillation (`oscar.builtin.gamma.diurnal-oscillation`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `MAINTENANCE`.
- **Inputs & Window:** Clean (non-rainfall) hourly `gammaBgMean` and `gammaChannelMeans` (`g1..g4`) over the trailing `7` UTC days.
- **How the Logic Works:**
  1. Groups clean hours by UTC date and requires at least `12` valid hours on a day (and at least `min(3, minConsecutiveDays)` qualifying days in the week).
  2. For each day, calculates peak-to-mean amplitude `((dayMax - dayMean) / dayMean) * 100` for gross gamma and (when `>= 12` 4-channel hours exist) for each individual detector `g1..g4`, taking the worst (`effectiveSwing = max(laneSwing, worstChannelSwing)`).
  3. On sites in `SITE_MEDIAN` mode, divides `effectiveSwing` by that date's site-median diurnal amplitude (`siteMedAmp >= 1.0%`) to obtain `peerRatio`.
  4. A day is flagged when `effectiveSwing > diurnalAmplitudeThresholdPct` **OR** (`peerRatio >= 3.0` **AND** `effectiveSwing >= 10.0%`).
  5. Triggers when flagged days reach `minConsecutiveDays` in a row **OR** `minFlaggedDays` total within the 7-day window, reporting the UTC peak-hour span and any individual channels exceeding threshold.
- **Tunable Parameters:**
  - `diurnalAmplitudeThresholdPct` (default `20.0`, range `5.0..80.0`, `%`): Daily peak-to-mean swing threshold (inherits `SubsystemDiagnosticsConfig.diurnalAmplitudeThresholdPct`). Lower for stricter thermal stability monitoring; raise on unshaded outdoor portals with wide ambient swings.
  - `minConsecutiveDays` (default `3`, range `1..7`, `days`): Consecutive flagged days needed to fire.
  - `minFlaggedDays` (default `5`, range `1..7`, `days`): Total non-consecutive flagged days within 7 days needed to fire.

#### 3. `DIAG-GAMMA-DRIFT` — Gamma Baseline Drift & Multi-Month Aging Ramp (`oscar.builtin.gamma.baseline-drift`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `ADVISORY` or `MAINTENANCE`.
- **Inputs & Window:** Clean (non-rainfall) hourly `gammaBgMean`, site peer hourly median `p50`, and lane tamper history across two horizons: `14` days (step shift) and `45..180` days (slow PMT/HV aging ramp).
- **How the Logic Works (Dual-Horizon):**
  - **Path A — 14-Day Sustained Step Shift (checked first):**
    1. Requires at least `36` clean hours in the trailing 14 days (`>= 12` baseline hours before the last 24h and `>= 20` hours in the recent 24h).
    2. Computes percentage change between the recent 24h median (`recentMed`) and prior baseline median (`baseMed`). Must satisfy `|shiftPct| >= shortTermShiftThresholdPct`.
    3. Multi-lane peer suppression: in `SITE_MEDIAN` mode with `>= 12` baseline and `>= 20` recent peer-matched hours (`laneCount >= 2`), computes `peerRatioShiftPct` on `gammaBgMean / p50` and suppresses the alert when `|peerRatioShiftPct| < 0.60 * shortTermShiftThresholdPct` (site-wide environmental or baseline shift).
    4. Consistency guard: at least `75%` of the recent 24h hours must remain shifted in the same direction by at least `min(10.0%, shortTermShiftThresholdPct * 0.67)` (rejects brief spikes).
    5. Runs a two-sided **Page-Hinkley** cumulative-sum detector (`delta = 0.05 * baseMed`) to pinpoint the onset hour and checks whether any cabinet tamper occurred from `6` hours before to `1` hour after onset (`postTamper = true`).
    6. Escalates to `MAINTENANCE` when `|shiftPct| >= maintenanceShiftThresholdPct`; otherwise `ADVISORY`.
  - **Path B — 45–180-Day Peer-Normalized Slow Aging Ramp (checked when Path A did not trigger):**
    1. Divides each clean hour in the trailing `180` days by the concurrent site peer median (`gammaBgMean / p50`) whenever `SITE_MEDIAN` mode has `>= 2` lanes (removes seasonal/atmospheric swings; uses raw gamma on small sites).
    2. Requires at least `longTermMinCleanDays` (`45`) clean days and calendar span `>= longTermMinCleanDays`.
    3. Compares the earliest 7-day median vs. latest 7-day median (`>= 3` samples each); requires `|shiftPct| >= longTermRampThresholdPct`.
    4. Divides the active `45..180`-day span into **4 contiguous quartile buckets** (`bucketDays = max(10, spanDays / 4)`) and computes quartile medians `q0..q3`. To reject one-time step changes and seasonal waves, requires: at least `2` of `3` quartile steps moving in the drift direction, maximum backward reversal `<= max(2.0%, 0.20 * |shiftPct|)`, `q2` already shifted `>= 0.35 * threshold`, `q3` shifted `>= 0.65 * threshold`, and total `q3 - q0` progress `>= 0.35 * threshold`.
    5. Escalates to `MAINTENANCE` at `|shiftPct| >= 15.0%`; otherwise `ADVISORY`.
- **Tunable Parameters:**
  - `shortTermShiftThresholdPct` (default `15.0`, range `5.0..60.0`, `%`): 14-day step-shift `ADVISORY` threshold.
  - `maintenanceShiftThresholdPct` (default `25.0`, range `10.0..80.0`, `%`): 14-day step-shift `MAINTENANCE` escalation threshold.
  - `longTermRampThresholdPct` (default `8.0`, range `3.0..40.0`, `%`): 45–180-day peer-normalized slow-ramp threshold.
  - `longTermMinCleanDays` (default `45`, range `30..150`, `days`): Minimum clean non-rainfall days required before evaluating the multi-month slow ramp.

#### 4. `DIAG-GAMMA-ALIGNMENT` — Gamma Channel & Pillar Alignment (`oscar.builtin.gamma.channel-alignment`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `MAINTENANCE`.
- **Inputs & Window:** Clean (non-rainfall) 4-channel `gammaChannelMeans` (`g1..g4`) over the trailing `24` hours.
- **How the Logic Works:**
  1. For each clean hour with all 4 channels positive, compares each channel `g_c` against the median of its 3 siblings (`sibMed > 1.0 cps`). If `|g_c - sibMed| / sibMed > gammaAlignmentDivergencePct / 100`, increments that channel's divergent-hour count.
  2. Independently sums Master (`g1 + g2`) and Slave (`g3 + g4`) pillars and checks `|master - slave| / ((master + slave) / 2) > gammaAlignmentDivergencePct / 100` (when average pillar `> 2.0 cps`).
  3. Fires `MAINTENANCE` if any single channel OR the Master/Slave pillar pair diverges for at least `minDivergentHours24h` hours in 24 hours, reporting whichever exhibits the larger divergence.
- **Tunable Parameters:**
  - `gammaAlignmentDivergencePct` (default `20.0`, range `5.0..75.0`, `%`): Divergence percentage from sibling median or opposite pillar (inherits `SubsystemDiagnosticsConfig.gammaAlignmentDivergencePct`).
  - `minDivergentHours24h` (default `12`, range `3..24`, `hours`): Sustained hours in 24h required to confirm misalignment rather than transient vehicle shielding.

#### 5. `DIAG-GAMMA-HV-SHORT` — Gamma HV Arcing, Ground Short & Repeated Gamma Low (`oscar.builtin.gamma.hv-short-and-gl`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `MAINTENANCE` or `CRITICAL`.
- **Inputs & Window:** Hourly gamma Fano ratios (`variance / mean`), channel min/max/mean/Fano, bidirectional spike counts (`24h`), and Gamma Low (`GL`) fault counts (`24h` and `7d`).
- **How the Logic Works:**
  1. For every trailing-24h bucket with `gammaSampleCount >= 5`, marks the hour abnormal (`badHours++`) if ANY of three electrical signatures occurs:
     - **Poisson-aware bidirectional HV swings paired with Fano gating:** Tracks high/low excursions beyond `mean + max(0.5 * mean, 5.5 * sqrt(mean))` and `max(0, mean - max(0.5 * mean, 4.5 * sqrt(mean)))` when `mean > 5 cps`. When Fano variance telemetry is available, bidirectional swings trigger **only** when channel (or gross) Fano also exceeds `pairedFanoThreshold` (`3.0`), preventing natural Poisson tail swings on healthy channels from false-firing; bare Poisson-exceeding bidirectional excursions trigger only when both channel and gross Fano telemetry are absent.
     - **Standalone excess Fano noise:** Channel or gross Fano ratio exceeds `highFanoThreshold` (`6.0`) on its own.
     - **Peer-gated stuck/dead scaler (`stuckOrDeadHours++`):** A channel mean drops below `10%` of its 3 siblings' median (`sibMed > 10 cps`), **or** a channel/gross Fano drops abnormally flat (`< 0.05` on `>= 4`-lane sites where a sibling channel or site peer median shows healthy Poisson variance `>= 0.35`; `< 0.15` with a Poisson sibling on small sites). Peer gating prevents constant-rate test generators from false-firing.
  2. Separately sums Gamma Low (`GL`) faults over `7d` and `24h`.
  3. Fires when `badHours >= minBadHours24h` **OR** `gammaLow7d >= gammaLow7dThreshold` **OR** `gammaLow24h >= gammaLow24hThreshold`.
  4. **Severity Escalation:** Escalates to `CRITICAL` if `stuckOrDeadHours >= 3`, `badHours >= 12`, `maxFano > highFanoThreshold`, or `gammaLow24h >= 6`; otherwise `MAINTENANCE`.
- **Tunable Parameters:**
  - `highFanoThreshold` (default `6.0`, range `2.0..25.0`, `ratio`): Standalone Fano ratio (`variance / mean`) triggering noise/arcing alert (ideal Poisson background is `~1.0`).
  - `pairedFanoThreshold` (default `3.0`, range `1.5..15.0`, `ratio`): Lower Fano threshold used when bidirectional spikes are simultaneously observed.
  - `minBadHours24h` (default `6`, range `1..24`, `hours`): Abnormal hours in 24h required to trigger.
  - `gammaLow7dThreshold` (default `5`, range `1..50`, `faults`): 7-day Gamma Low fault count triggering review.
  - `gammaLow24hThreshold` (default `3`, range `1..30`, `faults`): 24-hour Gamma Low fault count triggering review.

#### 6. `DIAG-GAMMA-SUPPRESSION` — Gamma Background Suppression (`oscar.builtin.gamma.background-suppression`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `ADVISORY`.
- **Inputs & Window:** Live/backfilled `bgSuppressionDipCount` (or hourly `gammaBgMin` vs. 7-day rolling median) and `subThresholdGammaAlarmCount` over the trailing `7` days.
- **How the Logic Works:**
  1. During ingestion, OSCAR maintains a running nominal gamma EMA (`emaGammaBg`) and increments `bgSuppressionDipCount` whenever a background sample drops `>= 10%` below EMA (`grossCount <= 0.90 * emaGammaBg` for `emaGammaBg > 10 cps`). If a rollup lacks live dip counts, evaluation falls back to counting hours where `gammaBgMin <= 0.90 * rolling7dMedian`.
  2. On every gamma-alarming occupancy, OSCAR increments `subThresholdGammaAlarmCount` when `maxGammaCount` is below the lane's nominal alarm threshold (`gammaThreshold` stream if published, otherwise `emaGammaBg + 4 * sqrt(emaGammaBg)`).
  3. Fires `ADVISORY` only when **both** `dipEvents >= minDipEvents7d` **AND** `subThresholdAlarms >= minSubThresholdAlarms7d` within 7 days — distinguishing true vehicle-shielding background depression from normal traffic variance.
- **Tunable Parameters:**
  - `minDipEvents7d` (default `3`, range `1..50`, `events`): Minimum `>= 10%` background suppression dips in 7 days.
  - `minSubThresholdAlarms7d` (default `3`, range `1..50`, `alarms`): Minimum sub-threshold gamma alarms in 7 days required alongside dips.

#### 7. `DIAG-GAMMA-HIGH-REPEAT` — Repeated Non-Rainfall Gamma High Faults (`oscar.builtin.gamma.high-fault-repeat`)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `ADVISORY`.
- **Inputs & Window:** Clean (non-rainfall) `gammaHighQuickRecoveryCount` (fallback `gammaHighCount`) over the trailing `7` days and `24` hours.
- **How the Logic Works:**
  1. During ingestion, a Gamma High fault increments `gammaHighQuickRecoveryCount` when background returns within `+-5%` of nominal EMA within `5 minutes` (`300 s`).
  2. Evaluation skips all rainfall washout hours and sums quick-recovery faults (or total `gammaHighCount` if quick-recovery tracking is zero) over 7 days and 24 hours.
  3. Fires `ADVISORY` when `gh7d >= gammaHigh7dThreshold` **OR** `gh24h >= gammaHigh24hThreshold`, and reports which 8-hour UTC shift window (`00:00-08:00`, `08:00-16:00`, or `16:00-24:00 UTC`) accounts for the highest share of faults to highlight external X-ray/NII operating schedules.
- **Tunable Parameters:**
  - `gammaHigh7dThreshold` (default `5`, range `1..50`, `faults`): 7-day non-rainfall Gamma High count threshold.
  - `gammaHigh24hThreshold` (default `3`, range `1..30`, `faults`): 24-hour non-rainfall Gamma High count threshold.

---

### Neutron Detector Indicators

#### 8. `DIAG-NEUTRON-CORONA` — Neutron HV Corona & Moisture Discharge (`oscar.builtin.neutron.corona-and-spikes`)
- **Domain / Severity:** `SENSORS` (`NEUTRON`) · `MAINTENANCE`.
- **Inputs & Window:** 4-channel `neutronChannelSpikes` / `neutronChannelMax` and hourly `neutronBgMean` over the trailing `7` days.
- **How the Logic Works (Two Pathways):**
  - **Path A — Single-Channel Corona Spike Bursts:** During ingestion and backfill, a channel sample counts as a spike when `v >= max(8.0, 5.0 * siblingAvg, siblingAvg + 7.0 * sqrt(max(siblingAvg, 1.0)))` (and evaluation applies the same Poisson-calibrated floor to hourly `neutronChannelMax[c]` while ignoring legacy `< 8.0` peak rollups on upgrade). Triggers on channel `n1..n4` if (`totalSpikes >= minChannelSpikes7d` across `>= 2` distinct hours) **OR** (`totalSpikes >= singleHourSpikeThreshold` even inside a single hour).
  - **Path B — Early-Morning Humidity/Condensation Oscillation:** For each UTC day with both early-morning (`04:00–08:00 UTC`) and midday (`12:00–18:00 UTC`) neutron samples, flags the day when `morningMax >= max(middayMean * morningCoronaRatio, middayMean + 0.8 nps)`. Triggers when flagged days reach `minMorningCoronaDays`.
- **Tunable Parameters:**
  - `minChannelSpikes7d` (default `5`, range `2..50`, `spikes`): Multi-hour single-channel spike count in 7 days.
  - `singleHourSpikeThreshold` (default `8`, range `3..50`, `spikes`): Single-hour burst count that triggers immediately without waiting for a second hour.
  - `morningCoronaRatio` (default `1.35`, range `1.1..5.0`, `ratio`): Minimum early-morning-to-midday neutron ratio (paired with a `+0.8 nps` floor for low-count tubes).
  - `minMorningCoronaDays` (default `2`, range `1..7`, `days`): Days in 7d showing early-morning moisture elevation.

#### 9. `DIAG-NEUTRON-DRIFT` — Neutron Baseline & Fano Drift (`oscar.builtin.neutron.baseline-drift`)
- **Domain / Severity:** `SENSORS` (`NEUTRON`) · `ADVISORY` or `MAINTENANCE`.
- **Inputs & Window:** Hourly `neutronBgMean` and `neutronFanoRatio` over the trailing `14` days.
- **How the Logic Works (Two Pathways):**
  - **Path A — Sustained Rate Shift:** Requires at least `36` valid neutron hours (`>= 12` baseline prior to last 24h, `>= 20` in recent 24h, and `baseMed > 0.1 nps`). Triggers when **both** `|recentMed - baseMed| >= minAbsoluteDeltaNps` (prevents tiny integer noise on low-count tubes from firing) **AND** `(|delta| / baseMed) * 100 >= shiftThresholdPct`. On multi-lane sites (`>= 4` lanes), computes hourly site-median neutron ratios (`neutronBgMean / siteMed`) and suppresses the shift when `|peerRatioShiftPct| < 0.60 * shiftThresholdPct` (site-wide barometric, snow, or baseline cutover shift).
  - **Path B — Prolonged Abnormal Fano Ratio:** Counts hours with `neutronSampleCount >= 10` and `neutronBgMean >= 0.5 nps` where `neutronFanoRatio > 3.0` (excess noise) or `0 < neutronFanoRatio < 0.15` (flat/stuck scaler), tracking high and low extremes separately so operator messages always cite the true peak or minimum ratio. Triggers when count reaches `abnormalFanoHoursThreshold`.
  - **Severity Escalation:** `MAINTENANCE` when `|shiftPct| >= 40.0%` or `worstFano > 5.0`; otherwise `ADVISORY`.
- **Tunable Parameters:**
  - `shiftThresholdPct` (default `25.0`, range `10.0..100.0`, `%`): 14-day percentage neutron shift threshold.
  - `minAbsoluteDeltaNps` (default `0.30`, range `0.05..5.0`, `nps`): Absolute count-rate change floor required alongside percentage shift.
  - `abnormalFanoHoursThreshold` (default `24`, range `6..168`, `hours`): Cumulative abnormal-Fano hours in 14 days required to fire.

#### 10. `DIAG-RF-GAMMA-NEUTRON` — Master-Pillar RF Gamma-to-Neutron Crosstalk (`oscar.builtin.neutron.rf-gamma-crosstalk`)
- **Domain / Severity:** `SENSORS` (`NEUTRON`) · `MAINTENANCE`.
- **Inputs & Window:** Live/backfilled `masterOnlyGammaInducedNeutronAlarms` over the trailing `7` days.
- **How the Logic Works:**
  1. Whenever a neutron alarm arrives within `<= 5 seconds` of a gamma alarm on the same lane and 4-channel neutron counts are available, OSCAR compares Master pillar (`n1 + n2`) against Slave pillar (`n3 + n4`).
  2. If `n1 + n2 >= 4.0 * max(1.0, n3 + n4)`, the event is counted as probable RF/relay crosstalk (characteristic of red-strobe or relay switching noise coupling into Master-pillar neutron electronics).
  3. Fires `MAINTENANCE` when the trailing 7-day count reaches `minEvents7d`.
- **Tunable Parameters:**
  - `minEvents7d` (default `3`, range `1..30`, `events`): Minimum Master-only simultaneous gamma+neutron events in 7 days.

---

### Tamper, Power, Occupancy, Camera & Mobile Indicators

#### 11. `DIAG-TAMPER-FLAP` — Cabinet Tamper Switch Chatter (`oscar.builtin.tamper.switch-chatter`)
- **Domain / Severity:** `SENSORS` (`TAMPER`) · `ADVISORY`.
- **Inputs & Window:** Per-lane tamper events and hourly `tamperTransitionCount` / `tamperMedianDwellSec` over the trailing `24` hours.
- **How the Logic Works:**
  1. Immediately skips any lane currently implicated in `DIAG-POWER-LOSS-TAMPER` (prevents site AC outages from spawning per-lane chatter alerts).
  2. Counts tamper transitions over the last 24h and calculates the median active dwell duration (`TamperEvent` dwells when available, otherwise `tamperMedianDwellSec` or `tamperActiveSeconds / tamperTransitionCount`).
  3. Fires `ADVISORY` when `transitions >= minTransitions24h` **AND** `medianDwellSec < maxMedianDwellSec` (distinguishing loose switch chatter from genuine cabinet maintenance visits where doors stay open for minutes).
- **Tunable Parameters:**
  - `minTransitions24h` (default `5`, range `2..100`, `transitions`): Minimum single-lane transitions in 24 hours.
  - `maxMedianDwellSec` (default `30.0`, range `1.0..300.0`, `s`): Maximum median active dwell still classified as chatter.

#### 12. `DIAG-POWER-LOSS-TAMPER` — Site AC Power Loss & Portal Backup Battery Survival (`oscar.builtin.power.tamper-and-battery-survival`)
- **Domain / Severity:** `HOST` (`UPS`, target `site:power`) · Always `CRITICAL`.
- **Inputs & Window:** Site-wide `TamperEvent` timestamps, `DisconnectEvent` timestamps, and hourly `tamperActiveSeconds` / `tamperToOfflineMinutes` / `rpmOfflineSeconds` over the trailing `7` days.
- **How the Logic Works (Three Signatures):**
  1. **Simultaneous multi-lane tamper onset:** Slides a `30-second` window across site tamper events and triggers if at least `minSimultaneousLanes` distinct lanes enter tamper together (utility power loss).
  2. **Backup battery exhaustion signature:** Triggers if any lane experiences sustained tamper (`>= 3600 s` = 1h) followed `5 to 9 hours` later by RPM disconnect or `>= 300 s` offline (consistent with nominal ~8h `LD-260` backup battery depletion).
  3. **Aging backup battery (short survival):** Measures minutes from simultaneous AC-loss tamper onset (or rollup `tamperToOfflineMinutes` when paired with `>= 600 s` tamper or a simultaneous site event) until RPM communications loss; flags degraded battery capacity whenever survival `< shortBatterySurvivalThresholdMin`.
  4. All implicated lanes are suppressed from `DIAG-TAMPER-FLAP`.
- **Tunable Parameters:**
  - `minSimultaneousLanes` (default `2`, range `2..20`, `lanes`): Minimum lanes tampering within `30 s` to classify a site AC outage.
  - `shortBatterySurvivalThresholdMin` (default `120.0`, range `15.0..360.0`, `min`): Minimum expected backup runtime before flagging aging portal batteries.

#### 13. `DIAG-OCC-SPEED-ANOMALY` — Occupancy, Speed Sensor & Alarm Rate Anomaly (`oscar.builtin.occupancy.speed-and-alarm-anomaly`)
- **Domain / Severity:** `SENSORS` (`OCCUPANCY`) · `ADVISORY` (or `MAINTENANCE` for stuck alarming).
- **Inputs & Window:** Hourly occupancy counts, ghost `< 1 s` occupancies, 1–100 kph speed histograms (`> 100 kph` photo-beam window artifacts excluded automatically), missing-speed counts, gamma/neutron alarm counts, and online hours over `24h` / `48h` / `7d`.
- **How the Logic Works (Six Independent Checks):**
  1. **Dead occupancy sensor:** Lane has `>= 40` online hours spanning `>= 44 h` of the last `48h`, `< 5%` offline time, and `0` occupancies while at least `1` sibling lane averaged `>= 10` occupancies/day.
  2. **Stuck every-occupancy alarming (escalates to `MAINTENANCE`):** At least `5` occupancies in 24h AND `alarmedOccupancies / totalOccupancies >= stuckAlarmRatio24h` (`85%`).
  3. **Ghost `< 1 s` occupancies:** `ghost24h >= ghostOccupancy24hThreshold` (`20`) AND either prior daily ghost average `< 5/day` OR `ghost24h >= 3x` the lane's prior daily ghost average.
  4. **Missing speed readings:** Automatically gated off on sites without speed sensors (runs only if `totalLanes < 4`, this lane has ever reported valid speed, or `>= 50%` of site lanes report valid speed). Fires when `occ7d >= 20` AND `speedMissing7d / occ7d >= missingSpeedRatioThreshold`.
  5. **Excessive modal transit speed:** Aggregates valid `1..100 kph` readings over 7d (`speedSamples7d >= 20`) and fires when the most frequent (modal) integer speed exceeds `modalSpeedThresholdKph` (`16 kph`, vs. `8 kph` MDQ target).
  6. **Peer NORM-normalized gamma alarm rate:** When `>= 4` peer lanes have `>= 50` occupancies in 7d, dynamically scales threshold to `min(25%, max(gammaAlarmRateThresholdPct, 2.2 * sitePeerMedianGammaAlarmRatePct))` so NORM-heavy cargo sites do not false-fire every lane. Fires when `occ7d >= 50` AND lane alarm rate exceeds the effective threshold.
- **Tunable Parameters:**
  - `modalSpeedThresholdKph` (default `16.0`, range `5.0..60.0`, `kph`): Modal speed limit (inherits config).
  - `gammaAlarmRateThresholdPct` (default `3.0`, range `0.5..25.0`, `%`): Base 7-day gamma alarm rate floor before peer NORM scaling (inherits config).
  - `ghostOccupancy24hThreshold` (default `20`, range `5..200`, `occupancies`): `< 1 s` ghost count in 24h.
  - `missingSpeedRatioThreshold` (default `0.40`, range `0.10..0.95`, `ratio`): Fraction of 7d occupancies missing valid speed.
  - `stuckAlarmRatio24h` (default `0.85`, range `0.50..1.00`, `ratio`): 24h alarming-occupancy fraction triggering `MAINTENANCE`.

#### 14. `DIAG-CAM-OPTICS-OCR` — Camera RTSP Churn, Nighttime Optics & OCR Confidence (`oscar.builtin.camera.optics-rtsp-and-ocr`)
- **Domain / Severity:** `SENSORS` (`CAMERA`) · `MAINTENANCE`.
- **Inputs & Window:** Hourly camera disconnects, offline seconds, nighttime low-luminance percentage, OCR P50 confidence & attempts, and WebRelay errors over `24h` / `7d`.
- **How the Logic Works (Four Triggers):** Fires `MAINTENANCE` if ANY of the following occurs on a lane:
  1. **RTSP churn / outage:** `cameraDisconnectCount >= cameraDrops24hThreshold` **OR** `cameraOfflineSeconds >= cameraOfflineSec24hThreshold` in 24 hours. On multi-lane sites (`>= 4` lanes), whenever at least `max(4, ceil(50% of lanes))` lanes simultaneously disconnect in the same hour (for example during a container upgrade or restart), OSCAR subtracts that hour's site median disconnect count and offline duration from every lane so only isolated camera hardware failures trigger.
  2. **Nighttime optics/IR degradation:** `nightLowLumaPct >= 80%` recorded across at least `2` distinct UTC dates in 7 days.
  3. **OCR confidence drop:** At least `20` OCR attempts in 24h, prior 6-day median P50 `> 0.10`, and recent 24h median P50 `<= baselineMedian * ocrConfidenceDropRatio` (`0.75` = `>= 25%` relative drop).
  4. **WebRelay error burst:** `webrelayErrorCount >= webrelayErrors24hThreshold` in 24 hours.
- **Tunable Parameters:**
  - `cameraDrops24hThreshold` (default `6`, range `2..100`, `drops`): RTSP disconnects in 24h.
  - `cameraOfflineSec24hThreshold` (default `900`, range `60..43200`, `s`): Cumulative camera offline seconds in 24h (`900 s` = 15 min).
  - `ocrConfidenceDropRatio` (default `0.75`, range `0.30..0.95`, `ratio`): Recent-to-baseline OCR P50 ratio floor.
  - `webrelayErrors24hThreshold` (default `5`, range `1..100`, `errors`): WebRelay control/poll errors in 24h.

#### 15. `DIAG-MOBILE-STAB-BATT` — Mobile Spectroscopic Battery, Stabilization & Calibration (`oscar.builtin.mobile.stabilization-and-battery`)
- **Domain / Severity:** `SENSORS` (`MOBILE`) · `ADVISORY` or `MAINTENANCE`.
- **Inputs & Window:** Per-device `MobileHourRollup` series (`RS-350`, `Kromek D5`, etc.) over trailing `30` days (`7` days for lock losses, RTC skew, and GPS fix loss).
- **How the Logic Works (Four Triggers):**
  1. **Battery aging:** Latest `estimatedFullRuntimeMin < minEstimatedRuntimeMin` (`480 min` = 8h) **OR** 30-day decline `((firstRuntime - latestRuntime) / firstRuntime) * 100 >= runtimeDecay30dThresholdPct`.
  2. **Stabilization degradation:** Latest `coldStartStabP95Sec > maxStabilizationP95Sec` (`300 s`) **OR** `> 2.0 * priorBaselineMedian` (when prior baseline `> 10 s`), **OR** `stabilizationLockLossCount >= 3` in 7 days.
  3. **Spectroscopic drift:** `|k40PeakDriftPct| >= maxK40DriftPct` (`2.0%`) **OR** `energyResolutionFwhmPct` widened by `>= 1.5` percentage points above prior 30-day baseline median.
  4. **Clock / GPS integrity:** `|rtcClockSkewMaxSec| > maxRtcSkewSec` (`30 s`) in 7d **OR** GPS fix loss `>= 50%` across `>= 20` samples in 7d.
  - **Severity Escalation:** `MAINTENANCE` if `latestRuntime < 360 min`, `runtimeDecayPct >= 35%`, `lockLosses7d >= 5`, or `|k40DriftPct| >= 3.0%`; otherwise `ADVISORY`.
- **Tunable Parameters:**
  - `minEstimatedRuntimeMin` (default `480.0`, range `60.0..1440.0`, `min`): Full-charge runtime advisory floor.
  - `runtimeDecay30dThresholdPct` (default `30.0`, range `10.0..80.0`, `%`): 30-day runtime decline threshold.
  - `maxStabilizationP95Sec` (default `300.0`, range `30.0..1800.0`, `s`): Cold-start P95 stabilization ceiling.
  - `maxK40DriftPct` (default `2.0`, range `0.5..10.0`, `%`): Maximum absolute `K-40` calibration peak drift.
  - `maxRtcSkewSec` (default `30.0`, range `5.0..600.0`, `s`): Maximum mobile clock skew before alert.

---

### Network, Host Server, UPS & Controller Indicators

#### 16. `DIAG-NET-CORRELATED-DROP` — Correlated Multi-Lane Network Outage & Uplink Health (`oscar.builtin.network.correlated-outage-and-uplink`)
- **Domain / Severity:** `NETWORK` (target `site:network`) · `MAINTENANCE` or `CRITICAL`.
- **Inputs & Window:** Site-wide `DisconnectEvent` bursts (`7d`) plus host snapshot and `HostHourRollup` NIC/NTP/UFF/tunnel metrics (`24h`).
- **How the Logic Works (Five Triggers):**
  1. **Correlated multi-lane drop burst:** Slides a `3-second` window over trailing 7d disconnects; any burst impacting `>= 3` distinct lanes creates a `CorrelatedOutageGroup` so technicians inspect shared switches/uplinks first.
  2. **Host NIC degradation:** Separates hardware RX/TX errors (`nicRxTxErrorsDelta`) from benign multicast/broadcast RX packet drops (`nicRxDroppedDelta`). Triggers when link speed drops from a prior `>= 1000 Mbps` down to `<= 100 Mbps`, **OR** hardware `nicRxTxErrorsDelta >= nicErrors24hThreshold` in 24h, **OR** `>= 3` NIC carrier changes in 24h, **OR** sustained RX drops reach `>= max(50,000, 500 * nicErrors24hThreshold)` (or `>= nicErrors24hThreshold` when paired with a correlated multi-lane outage burst).
  3. **NTP drift:** `|ntpOffsetMs| > ntpOffsetMsThreshold` in live snapshot or trailing 24h rollups.
  4. **Cargo UFF SMB stalls:** `>= 5` SMB errors in 24h **OR** `uffSmbLatencyP95Ms > uffSmbLatencyMsThreshold`.
  5. **Zero-Trust tunnel churn:** `tunnelDisconnectCount >= tunnelDrops24hThreshold` in 24h.
  - **Severity Escalation:** `CRITICAL` if any correlated burst hit `>= 5` lanes **OR** a correlated burst coincides with host NIC degradation; otherwise `MAINTENANCE`.
- **Tunable Parameters:**
  - `nicErrors24hThreshold` (default `100`, range `10..100000`, `packets`): 24h host NIC hardware RX/TX error threshold (also paired with RX drops during correlated bursts).
  - `ntpOffsetMsThreshold` (default `500.0`, range `50.0..10000.0`, `ms`): Maximum allowed NTP clock offset.
  - `uffSmbLatencyMsThreshold` (default `5000.0`, range `500.0..60000.0`, `ms`): Cargo UFF SMB P95 latency ceiling.
  - `tunnelDrops24hThreshold` (default `6`, range `2..100`, `drops`): 24h Zero-Trust tunnel disconnect ceiling.

#### 17. `DIAG-HOST-STORAGE-THERMAL` — Host SMART Wear, Thermal Throttling, Disk Burn & TLS Expiry (`oscar.builtin.host.storage-thermal-and-tls`)
- **Domain / Severity:** `HOST` (`STORAGE`, target `host:server`) · `MAINTENANCE` or `CRITICAL`.
- **Inputs & Window:** Live `/run/oscar-host-health/status.json` snapshot (with 24h rollup fallback), `GatewayTlsCertInspector`, and trailing 30-day host disk utilization history evaluated by [`HostStorageThermalRule.computeProjectedDaysTo85PctDisk`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/HostStorageThermalRule.java) (delegated by `SubsystemHealthEvaluator.computeProjectedDaysTo85PctDisk`). Linear least-squares forecasting (`slope > 0.01%/day` projected to `85%`) enforces a `3.0-day` (`72 h`) trailing history span floor (`MIN_DISK_PROJECTION_SPAN_DAYS = 3.0`) so short post-install uptime bursts do not trigger spurious burn-rate alerts; disks already at `>= 85%` return `0.0` and alert immediately on Hour 1.
- **How the Logic Works (Five Triggers):**
  1. **SMART wear / media errors:** `nvmeWearPctUsed >= nvmeWearThresholdPct`, `usbBackupWearPctUsed >= nvmeWearThresholdPct`, `nvmeAvailableSparePct <= 15%`, or `nvmeMediaErrors > 0`.
  2. **CPU thermal throttling:** `>= thermalThrottleHours24h` distinct hours in 24h with `cpuThermalThrottleDelta > 0`.
  3. **Disk capacity & burn projection:** `diskUsedPct >= diskUsedThresholdPct` **OR** least-squares `projectedDaysTo85PctDisk <= diskProjectionDaysThreshold`.
  4. **Stale verified backup:** `backupEnabled == true` AND `hoursSinceVerifiedBackup > 48.0`.
  5. **TLS certificate expiry:** Gateway HTTPS certificate `daysRemaining <= tlsExpiryDaysThreshold`.
  - **Severity Escalation:** `CRITICAL` if `nvmeMediaErrors > 0`, `nvmeWear >= 90%`, `nvmeSpare <= 10%`, `projectedDaysTo85 <= 7 d`, `diskUsedPct >= 90%`, or `tlsDaysRemaining <= 7 d`; otherwise `MAINTENANCE`.
- **Tunable Parameters:**
  - `nvmeWearThresholdPct` (default `80.0`, range `50.0..99.0`, `%`): NVMe/USB SSD SMART percentage-used threshold.
  - `diskUsedThresholdPct` (default `85.0`, range `60.0..98.0`, `%`): Immediate disk-full threshold.
  - `diskProjectionDaysThreshold` (default `30.0`, range `3.0..180.0`, `days`): Days-to-85% burn-rate warning horizon.
  - `thermalThrottleHours24h` (default `3`, range `1..24`, `hours`): Throttled hours in 24h required to alert.
  - `tlsExpiryDaysThreshold` (default `30`, range `3..90`, `days`): Gateway TLS certificate renewal warning horizon.

#### 18. `DIAG-UPS-POWER-QUALITY` — Host UPS Power Quality & Battery Runtime Decay (`oscar.builtin.ups.power-quality-and-runtime`)
- **Domain / Severity:** `HOST` (`UPS`, target `host:ups`) · `MAINTENANCE` or `CRITICAL`.
- **Inputs & Window:** Live `/run/oscar-ups/status.json` snapshot and trailing `30`-day `HostHourRollup` series (`7d` for rapid outage bursts; full-charge runtime sampled only while `batteryChargePct >= 95%`).
- **How the Logic Works (Four Triggers):**
  1. **Replace-battery fault:** UPS controller reports `replaceBattery = true`.
  2. **Utility brownout bursts:** 30-day brownout events (`< 105 V`) reach `brownouts30dThreshold`.
  3. **Repeated on-battery transfers:** On-battery transfers reach `outages7dThreshold` in 7 days **OR** `5` in 30 days.
  4. **30-day runtime decay:** Decline from earliest to latest full-charge runtime reaches `runtimeDecay30dThresholdPct`.
  - **Severity Escalation:** `CRITICAL` if `replaceBattery == true` OR `runtimeDecayPct >= 50.0%`; otherwise `MAINTENANCE`.
- **Tunable Parameters:**
  - `brownouts30dThreshold` (default `5`, range `1..100`, `events`): 30-day utility brownout count.
  - `outages7dThreshold` (default `3`, range `1..50`, `events`): 7-day on-battery transfer count.
  - `runtimeDecay30dThresholdPct` (default `30.0`, range `10.0..80.0`, `%`): 30-day full-charge runtime decline threshold.

#### 19. `DIAG-CONFIG-OR-REBOOT` — Controller Configuration Drift, Mask Drop & Isolated Reboot (`oscar.builtin.controller.config-and-reboot`)
- **Domain / Severity:** `SENSORS` (`CONTROLLER`) · `ADVISORY` or `MAINTENANCE`.
- **Inputs & Window:** Typed `setupGamma` / `setupNeutron` streams, legacy `SG1..SN2` / `GX` daily-file lines, and daily `occupancyCount` sequences over the trailing `7` days.
- **How the Logic Works (Four Triggers + False-Positive Filters):**
  1. **Detector channel mask reduction:** `SG2` bitmask loses enabled channel(s) (for example `1111 -> 1101`).
  2. **Setup parameter edit:** Change to `nSigma`, high/low background fault thresholds, occupancy hold-in, discriminator levels, alpha/zMax, or background time/sigma.
  3. **Isolated mid-day power cycle / counter reset:** Fires when a monotonic daily occupancy counter drops backward more than `120 min` away from UTC midnight. Both live tracking and DuckDB backfill explicitly filter out (a) scrambled/out-of-order streams (`day_inversions <= 2`), (b) normal first-vehicle arrivals on a brand-new UTC day (`!sameDay && counter <= 1`), and (c) any UTC hour where at least `siteRolloverMinLanes` lanes reset together (site-wide midnight rollover or planned restart).
  4. **Controller midnight clock skew:** Same-day occupancy counter reset occurring between `clockSkewMinutesThreshold` (`15 min`) and `120 min` from UTC midnight.
  - **Severity Escalation:** `MAINTENANCE` if any detector channel mask reduction occurred **OR** isolated reboots in 7d reach `maintenanceReboots7dThreshold`; otherwise `ADVISORY`.
- **Tunable Parameters:**
  - `siteRolloverMinLanes` (default `3`, range `2..50`, `lanes`): Simultaneous lanes resetting in one UTC hour classified as site-wide rollover rather than isolated controller faults.
  - `clockSkewMinutesThreshold` (default `15.0`, range `5.0..120.0`, `min`): Minimum offset from UTC midnight before flagging controller clock skew.
  - `maintenanceReboots7dThreshold` (default `3`, range `2..20`, `reboots`): Isolated 7-day reboots required to escalate from `ADVISORY` to `MAINTENANCE`.

#### 20. `DIAG-GAMMA-SEASONAL` — Seasonal & Year-over-Year Gamma Detector Stability (`oscar.builtin.gamma.seasonal-and-yoy`, v4.1.3)
- **Domain / Severity:** `SENSORS` (`GAMMA`) · `ADVISORY` or `MAINTENANCE`.
- **Inputs & Window (`O(1)` Closed-Month Summary Cache):** Up to `120` calendar months (`10` years) of compact immutable `LaneMonthSeasonalSummary` records (~200 bytes/entry per lane-month) produced by streaming each closed `YYYY-MM.ndjson.gz` shard one month at a time via [`SubsystemHealthStore.queryLaneMonthlySeasonalSummaries`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SubsystemHealthStore.java) and [`SeasonalAnalysisEngine`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/SeasonalAnalysisEngine.java). Rainfall washout hours (`identifyRainfallHours`) are removed per lane within each month before computing local **Quiet Pre-Dawn (`02:00–05:00` local, hours `2..5`)**, **Midday/Afternoon Thermal-Peak (`12:00–16:00` local, hours `12..16`)**, all-clean gamma medians, and **stationary within-hour 1 Hz Fano** medians. Closed months cache keyed by `(monthKey, zoneId, fileMtimeMs, fileSizeBytes)` and only recompute if a shard file changes (such as backfill); the current open UTC month is always evaluated live.
- **How the Logic Works (Three Physics Pathways — Never Cross-Year Raw `Var/Mean`):**
  1. **Pathway 1 (`YOY_BASELINE_DRIFT`) — Same-Calendar-Month Year-over-Year Quiet Baseline Drift:** Matches the latest 12-month cycle against prior occurrences of the exact same calendar month (`>= 12` months apart; requires `>= 2` matched months with `>= 48` clean hours/month, using quiet pre-dawn median when `quietHourCount >= 15` else all-day clean median). On `SITE_MEDIAN` sites (`>= peerNormalizationMinLanes`) with `>= 2` matched peer months, suppresses site-wide environmental shifts when `|yoyPeerNormalizedDriftPct| < 0.60 * yoyBaselineDriftThresholdPct`. Fires `ADVISORY` at `|drift| >= yoyBaselineDriftThresholdPct` (`10.0%`), escalating to `MAINTENANCE` at `>= 18.0%`.
  2. **Pathway 2 (`SEASONAL_AMPLITUDE` / `SEASONAL_AMPLITUDE_GROWTH`) — Excessive or Widening Annual Seasonal Amplitude:** Requires `>= minMonthsForSeasonal` (`9`) clean months (`>= 48` clean hours/month) within a trailing 12-month window spanning `>= 6` calendar months. Computes `annualAmplitudePct = ((maxMonthMed - minMonthMed) / annualMed) * 100`. Triggers when (`latestAnnualAmplitudePct > seasonalAmplitudeThresholdPct` AND (`SELF_BASELINE` OR `peerAmplitudeRatio >= 2.0`)) **OR** (`yearsSpanned >= 2`, `yoyAmplitudeDeltaPct >= seasonalGrowthThresholdPct`, and on `SITE_MEDIAN` sites peers widened `< 0.5x` as much). Escalates to `MAINTENANCE` at `latestAnnualAmplitudePct >= 35.0%` or `peerAmplitudeRatio >= 3.0`.
  3. **Pathway 3 (`YOY_FANO_DEGRADATION`) — Stationary Within-Hour 1 Hz Peak-Window Fano Degradation:** Compares monthly medians of stationary within-hour 1 Hz Fano (`peakGammaFanoMedian`, fallback `gammaFanoMedian`) across matched same-calendar months `>= 12` months apart (catching both year-round and summer-afternoon-only thermal HV/PMT noise degradation without mixing seasonal rate shifts into cross-year variance). Triggers when `>= 2` matched calendar months satisfy `latestPeakFano >= yoyFanoAbsoluteFloor` (`1.60`) **AND** `yoyPeakFanoDelta >= yoyFanoDeltaThreshold` (`0.40`) (peer-gated on `SITE_MEDIAN` sites when peers show comparable Fano jumps). Escalates to `MAINTENANCE` at `latestPeakFano >= 2.50` or `yoyPeakFanoDelta >= 0.80`.
- **REST Surface:** `GET /sensorhub/oscar/diagnostics/lanes/{laneUid}/trends` embeds a complete `"seasonalAnalysis"` object (`timeZoneId`, `quietWindowLocal`, `peakWindowLocal`, `monthsAvailable`, `yearsSpanned`, `sufficientForSeasonal`, `sufficientForYoy`, `peerMode`, annual amplitude/YoY KPIs, `monthlySeries`, and `yoyMonthComparisons`).
- **Tunable Parameters:**
  - `yoyBaselineDriftThresholdPct` (default `10.0`, range `4.0..40.0`, `%`): Same-calendar-month YoY quiet pre-dawn baseline drift threshold.
  - `seasonalAmplitudeThresholdPct` (default `25.0`, range `8.0..80.0`, `%`): Annual seasonal peak-to-trough amplitude threshold.
  - `seasonalGrowthThresholdPct` (default `8.0`, range `3.0..30.0`, `%`): YoY seasonal amplitude widening threshold (percentage points).
  - `yoyFanoDeltaThreshold` (default `0.40`, range `0.15..2.0`, `ratio`): YoY within-hour 1 Hz peak Fano increase threshold.
  - `yoyFanoAbsoluteFloor` (default `1.60`, range `1.20..5.0`, `ratio`): Absolute latest within-hour 1 Hz peak Fano floor required alongside YoY delta.
  - `minMonthsForSeasonal` (default `9`, range `6..12`, `months`): Minimum qualifying clean calendar months in a 12-month window before evaluating seasonal amplitude.

---

## Runtime Configuration & REST Introspection

### Disabling Rules & Overriding Parameters

In `OSCARServiceConfig -> subsystemDiagnosticsConfig`:

- `disabledRuleIds`: comma-separated rule IDs to skip during evaluation, e.g.:
  ```text
  oscar.builtin.gamma.diurnal-oscillation, custom.experimental.rule
  ```
- `ruleParameterOverridesJson`: JSON object mapping `ruleId -> { paramName: value }`:
  ```json
  {
    "oscar.builtin.gamma.baseline-drift": {
      "longTermRampThresholdPct": 10.0,
      "longTermMinCleanDays": 60
    },
    "oscar.builtin.controller.config-and-reboot": {
      "siteRolloverMinLanes": 4
    }
  }
  ```
  Malformed JSON is ignored safely without disrupting evaluation. Numeric overrides outside `[minValue, maxValue]` are clamped automatically.

### Runtime Extension Domain #8: Visual 20-Rule Threshold Editor & Hot-Swappable Predictive Maintenance Packs (`/extensions?tab=diagnostics`)

In **OSCAR 4.2.0 (Ramen)**, administrators can tune all 20 built-in rules visually in the browser **Visual 20-Rule Threshold Editor** or deploy, export, and reset custom Layer 1 rule overrides, Layer 1 `SubsystemAssessmentRule` JAR plugins, and Layer 2 `EquipmentDiagnosticAdvisor` JAR plugins directly from **OSCAR Viewer -> Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`, puzzle-piece icon) with **zero downtime** and **1-click Reset to Shipped Default**.

The Visual 20-Rule Threshold Editor reads live rule metadata, descriptions, defaults, units, and clamped `[minValue, maxValue]` bounds from `GET /sensorhub/oscar/diagnostics/rules` and `activeRuleCatalog` inside diagnostics pack exports (`GET /sensorhub/oscar/extensions/diagnostics/export`), letting administrators toggle rules and adjust thresholds without editing raw JSON.

Uploaded packages persist outside the container image in `/var/lib/oscar/extensions/diagnostics/` (`extensions/diagnostics/` with an atomic `.active-file` marker and private `0700` staging copies so Windows file locks never block hot-swaps or resets) and survive every future `oscar upgrade` automatically.

#### Supported Package Formats

| Format | `packageKind` | Size Cap | Contents & Validation |
| --- | --- | --- | --- |
| **`.json`** | `json-pack` | `1 MiB` | Schema `"org.oscar.diagnostics-pack"`, `version: 1` declaring optional `packId`, `packVersion`, `displayName`, `description`, `disabledRuleIds` (non-empty string array), and `ruleParameterOverrides` (`ruleId -> { paramKey: number }`). Strictly validated before activation: wrong schema/version, unknown `ruleId`, unknown `paramKey`, non-numeric/non-finite value, fractional `INT` value, or any value outside the rule's declared `[minValue, maxValue]` bounds returns HTTP `400` without mutating active state. |
| **`.jar`** | `spi-jar` | `32 MiB` | Isolated `URLClassLoader` discovering `META-INF/services/...SubsystemAssessmentRule` and/or `...EquipmentDiagnosticAdvisor` via `ServiceLoader`, plus an optional root `diagnostics-rules.json` (which can also tune parameters on custom rules bundled in the same JAR). Requires at least 1 custom rule, 1 custom advisor, or a valid bundled `diagnostics-rules.json`; otherwise closes the classloader cleanly and returns HTTP `400`. |
| **`.zip`** | `hybrid-zip` | `32 MiB` | Hybrid bundle combining `diagnostics-rules.json` and/or SPI plugin `.jar` archive(s) with zip-slip (`..`, absolute, drive paths) and zip-bomb (`<= 2048` entries, `<= 64 MiB` unpacked) protection. |

All `.jar` and `.zip` uploads containing JVM bytecode honor OSCAR's extension jar security controls (`OSCAR_DISABLE_UNSIGNED_JAR_EXTENSIONS=true` and `OSCAR_ALLOWED_EXTENSION_SHA256`), while data-only `.json` rule packs remain allowed even when unsigned JAR execution is disabled. Every swap, reset, or service shutdown closes any retired `URLClassLoader` cleanly and deletes its runtime staging copy.

#### `org.oscar.diagnostics-pack` v1 Schema Example

```json
{
  "schema": "org.oscar.diagnostics-pack",
  "version": 1,
  "packId": "site-predictive-diagnostics-v1",
  "packVersion": "1.0.0",
  "displayName": "Site Predictive Maintenance Rule Pack",
  "description": "Upgrade-safe threshold overrides and disabled rules.",
  "disabledRuleIds": [
    "oscar.builtin.tamper.switch-chatter"
  ],
  "ruleParameterOverrides": {
    "oscar.builtin.gamma.diurnal-oscillation": {
      "diurnalAmplitudeThresholdPct": 15.0,
      "minConsecutiveDays": 3
    },
    "oscar.builtin.gamma.baseline-drift": {
      "longTermRampThresholdPct": 10.0
    }
  }
}
```

#### Runtime Extensions REST Endpoints (Administrator Role + CSRF on `POST`)

- `GET /sensorhub/oscar/extensions/status` — includes the `diagnostics` status object (`activeSource`, `customActive`, `packageKind`, `fileName`, `sha256`, `packId`, `packVersion`, `displayName`, `description`, `builtinRuleCount`, `customRuleCount`, `totalRuleCount`, `disabledRuleCount`, `disabledRuleIds`, `parameterOverrideCount`, `overriddenRuleIds`, `customRuleIds`, `builtinAdvisorCount`, `customAdvisorCount`, `totalAdvisorCount`, `customAdvisorIds`, `loadedAt`, `lastError`).
- `GET /sensorhub/oscar/extensions/templates/diagnostics-pack.json` — downloads a ready-to-edit `oscar-diagnostics-pack-template.json` starter pack with sample delta overrides plus a read-only `activeRuleCatalog` covering all 20 built-in rules, parameter defaults, valid `[minValue, maxValue]` bounds, units, and descriptions.
- `GET /sensorhub/oscar/extensions/diagnostics/export` — downloads `oscar-diagnostics-pack.json` reflecting the site's currently active delta overrides (`ruleParameterOverrides` and `disabledRuleIds`) paired with a read-only `activeRuleCatalog` covering every active rule (built-in and custom SPI) and its live `enabled` state and `effectiveValue`s (safely ignored on re-upload).
- `POST /sensorhub/oscar/extensions/diagnostics/upload?fileName=<name>` — validates, persists atomically, and hot-activates a `.json`, `.jar`, or `.zip` package (accepts `fileName`, `filename`, or `X-File-Name`), immediately updating `SubsystemHealthManager` and scheduling a non-blocking evaluation refresh.
- `POST /sensorhub/oscar/extensions/diagnostics/action` with `{"action":"reset"}` — deletes persisted diagnostics extension files, closes any active plugin `URLClassLoader`, and restores shipped defaults (`20` rules, `6` advisors) immediately.

### Introspection & Triage Endpoints

- `GET /sensorhub/oscar/diagnostics/rules` — authenticated read-only endpoint (`Cache-Control: no-store`, `X-Content-Type-Options: nosniff`) returning `generatedAt` and all registered rules with `ruleId`, `version`, `targetDtc`, `priority`, `builtIn`, `source` (`"builtin"` or `"extension"`), `enabled`, `supportedFamilies`, and each parameter's `defaultValue`, `effectiveValue`, `minValue`, `maxValue`, `unit`, and `description`.
- `GET /sensorhub/oscar/diagnostics/advisors` — authenticated read-only list of loaded Layer 2 advisors including `advisorId`, `displayName`, `supportedFamilies`, `priority`, `builtIn`, and `source` (`"builtin"` or `"extension"`).
- `POST /sensorhub/oscar/diagnostics/subsystems/{indicatorId}/acknowledge` — single-indicator triage (`operator`/`admin`) applying `SNOOZE_24H`, `SNOOZE_7D`, `SNOOZE_30D`, `DEFER_FOR_MAINTENANCE`, `DISMISS_AT_BASELINE`, `RESOLVE`, or `REOPEN`, with optional `ServiceAnnotation` creation.
- `POST /sensorhub/oscar/diagnostics/subsystems/acknowledge-batch` — atomic multi-select bulk triage (`operator`/`admin`, bounded `<= 64 KiB` JSON body, up to `100` deduplicated `indicatorIds` per request). Executes all state transitions, smart re-arming baselines, and post-`resolvedAt` cutoffs inside a single `synchronized (evalMutationLock)` section with one atomic indicator flush. When `createServiceAnnotation` is enabled, it writes one grouped `ServiceAnnotation` per affected `(scopeType, targetUid, targetLabel)` carrying all updated `linkedIndicatorIds` in a single atomic annotation flush. Returns `{ requestedCount, updatedCount, notFoundCount, indicators, serviceAnnotations, notFoundIds }`; unknown IDs are returned in `notFoundIds` without failing valid updates.
- `GET /sensorhub/oscar/diagnostics/handoff/public-key` — authenticated interactive endpoint (`Cache-Control: no-store`, `X-Content-Type-Options: nosniff`) returning this site's Ed25519 (RFC 8032) Maintenance Handoff signing public key (`algorithm`, `keyId`, `keyFingerprintSha256`, `publicKeyB64`, `publicKeyPem`, and site metadata) as JSON by default, or as a downloadable SPKI PEM attachment (`oscar-handoff-pubkey-<keyId>.pem`) when `?format=pem`.
- `GET /sensorhub/oscar/diagnostics/handoff/package` — authenticated interactive endpoint exporting an Ed25519-signed Maintenance Handoff package (`org.oscar.maintenance-handoff` v1) for external maintenance trackers (such as NMT) and air-gapped field transfers. Supports `?format=json|csv|qr`, `?statuses=...` (defaults to `ACTIVE,DEFERRED_MAINTENANCE`), `?indicatorIds=...`, `?view=...`, `?includeHistory=true|false` (up to `25` recent `ServiceAnnotation` items), and `?download=true|false`. Private signing keys persist exclusively at `<stateDir>/subsystem-health/handoff-signing-key.pkcs8` (`0600` owner-only POSIX permissions) and are never emitted in API responses, logs, or support bundles.
- `POST /sensorhub/oscar/diagnostics/handoff/import-receipt` — idempotent Closed-Loop Service Receipt import (`operator`/`admin` required; bounded `<= 256 KiB` JSON body) accepting `{ receipt, dryRun }`, `{ qrFrames, dryRun }`, `{ qrTransport, dryRun }`, or a raw `org.oscar.service-receipt` v1 JSON object with `?dryRun=true`. Performs full validation, idempotency checking against `<stateDir>/subsystem-health/imported-receipts.v1.json` (bounded ring `<= 1000` receipts), and target/indicator resolution (`indicatorId`, `(targetUid, dtcCode)`, or case-insensitive `(targetLabel, dtcCode)`). When `dryRun=false`, atomically creates formatted `ServiceAnnotation` records, applies requested indicator transitions (`RESOLVE` anchoring `resolvedAt` to `serviceTimestamp`, `DEFER_FOR_MAINTENANCE`, `SNOOZE_*`, `DISMISS_AT_BASELINE`, or `ANNOTATION_ONLY`) under `evalMutationLock`, and persists the `receiptId` so replays return `alreadyImported: true` with zero duplicate mutations.
- `GET /sensorhub/oscar/diagnostics/operator-assessment` — administrator or authenticated federation service account (`svc-fed-*`) endpoint returning per-operator triage latency histograms, disposition mix, bulk-adjudication guardrails, multi-actor initial triage vs. re-adjudication/supervisor review metrics, and attention flags (`?start=`, `?end=`, `?windowDays=30`, `?laneUID=`, `?includeBatches=true|false`). Reads compact monthly operator rollups with zero SQL queries and zero DuckDB sessions.
- `POST /sensorhub/oscar/diagnostics/operator-assessment/backfill` — administrator + CSRF endpoint controlling bounded historical operator rollup backfill (`{"action":"start"|"rebuild"|"status"}`).
- `GET /sensorhub/oscar/diagnostics/operational-analytics` — interactive OSCAR user and federation (`svc-fed-*`) endpoint returning instant multi-year throughput, exclusive alarm breakdowns, 3-decimal `99.x%` RPM/camera uptime SLAs, `24×7` UTC shift-staffing heatmap, `1..100 kph` speed distribution (strictly excluding `> 100 kph` photo-beam artifacts), and `> 8 kph` speed compliance (`?start=`, `?end=`, `?windowDays=1..3650`, `?granularity=auto|daily|monthly`, `?laneUID=`). Reads from `operational-analytics-cache.v1.json.gz` and hourly rollups with zero DuckDB sessions.
- `GET /sensorhub/oscar/diagnostics/service-annotations/verifications` — authenticated interactive endpoint returning automated 7-day pre vs. 7-day post service annotation verification deltas (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) and escalation guidance across `LANE`, `MOBILE`, `HOST`, and `NETWORK` scopes (also embedded in `/subsystems` and `SUBSYSTEM_HEALTH` reports).
- `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` — administrator + CSRF offline aggregator (`<= 5 MiB` body, up to `50` voluntary site exports) that validates every export through `FleetReliabilityExporter.verifyPrivacyGate()` (returning HTTP `422` on any PII, IP, GPS, media, or free-text violation) before producing cross-site equipment model, mobile firmware, and climate-band reliability benchmarks.
- `GET /sensorhub/oscar/diagnostics/national-summary` — interactive user and federation (`svc-fed-*`) endpoint returning lightweight site health summaries enriched with normalized cross-site fleet reliability trends.
- `GET /sensorhub/oscar/host-admin/status`, `POST /sensorhub/oscar/host-admin/action`, `GET /sensorhub/oscar/host-admin/results/{requestId}` — administrator-only detached zero-`docker.sock` file-queue bridge (`HostAdminServlet` / `HostAdminBridge`) executing platform-scoped allowlisted day-to-day host operations without SSH (`22` Linux actions including `os-patch-check`, `os-patch-apply`, and `os-patch-export-manifest`; `20` Windows actions including `wsl-vhdx-compact`).

### Operator Assessment, Operational Analytics, Verification, Benchmarking & Zero-SSH Host Admin (`OSCAR 4.2.0 (Ramen)`)

All new **OSCAR 4.2.0 (Ramen)** analytics, oversight, and administration subsystems preserve OSCAR's zero-SQL-index and zero-DuckDB-on-HTTP invariants:

- **Operator Assessment & Oversight (`OperatorAssessmentManager` / `OperatorAssessmentStore`):** Maintains compact monthly operator rollups (`O(operators)` RAM) and records submission provenance (`EVENT_DETAILS`, `QUICK_VIEW`, `BULK_UI`, `EML_AUTO`, `EXT_OCC_AUTO`, `batchId`, `batchSize`, `dwellSec`) inside a trailing `OSCAR_ADJ_META:` sentinel without altering the SWE Common `DataBlock` schema. Separates initial operator triage from subsequent re-adjudications and supervisor reviews, evaluates 9-bin latency histograms (`<5s` to `>24h`), flags bulk-adjudication guardrails (`HIGH_BULK_RATIO`, `NEUTRON_BULK_CLEARANCE`, `HIGH_LATENCY`, `SINGLE_CODE_DOMINANCE`, `RAPID_BURST_CLUSTER`), powers the Local + National View Oversight Panel, and streams 4-format `OPERATOR_ASSESSMENT` reports (`PDF`, `CSV`, `JSON`, 3-sheet `.xlsx`).
- **Instant Multi-Year Operational Analytics (`OperationalAnalyticsEngine`):** Caches closed UTC months in `operational-analytics-cache.v1.json.gz` so 1-to-10-year (`1..3650` day) queries complete in milliseconds with zero DuckDB opens and zero SQL queries. Computes exclusive Gamma, Neutron, and Gamma+Neutron alarm rates, 3-decimal `99.x%` RPM and camera uptime SLAs, a `24×7` UTC shift-staffing heatmap, `1..100 kph` speed distributions strictly excluding `> 100 kph` photo-beam artifacts, exact-with-fallback `> 8 kph` speed compliance, and streaming 4-format `OPERATIONAL_ANALYTICS` reports (5-sheet `.xlsx`).
- **Automated Post-Maintenance Before/After Verification (`PostMaintenanceVerificationEngine`):** Pairs every `ServiceAnnotation` with trailing 7-day pre-service `[t - 7d, t)` vs. 7-day post-service `[t, min(t + 7d, now)]` hourly rollups across `LANE`, `MOBILE`, `HOST`, and `NETWORK` scopes. Classifies outcomes (`VERIFIED_IMPROVED` at `>= 20%` improvement, `WORSENED_ESCALATE` at `>= 15%` worsening, `UNCHANGED_ESCALATE`, `PENDING_POST_WINDOW`, or `INSUFFICIENT_DATA`), attaches verified outcome chips and escalation guidance to `/subsystems`, and includes a dedicated verification section in `SUBSYSTEM_HEALTH` reports.
- **Cross-Site Equipment & Firmware Reliability Benchmarking (`FleetBenchmarkAggregator`):** Aggregates up to `50` offline voluntary `OSCAR_VOLUNTARY_FLEET_RELIABILITY` exports across portal detector models, mobile firmware versions, and climate bands after enforcing `FleetReliabilityExporter.verifyPrivacyGate()` on every input (zero PII, IPs, GPS coordinates, media, or free text). Companion normalized reliability trends are exposed additively in `GET /sensorhub/oscar/diagnostics/national-summary`.
- **Monte Carlo Poisson Ground-Truth Verifier (`MonteCarloSubsystemHealthVerifierTest`):** Continuously benchmarks Layer 1 `SubsystemHealthEvaluator` precision and recall in CI across 8 deterministic seeds × 24 lanes × 90 days (plus a 180-day slow PMT aging drift run). Injects 9 fault archetypes alongside diurnal variation, rainfall washout, and synchronized restart confounders, achieving `100%` planted-fault recall (`>= 95%` gate) and `0` false-positive `CRITICAL`/`MAINTENANCE` alerts across all 128 clean Poisson control lane-runs.
- **Zero-SSH Detached Host-Admin Bridge (`HostAdminServlet` & `HostAdminBridge`):** Exposes platform-scoped strictly allowlisted host operations (`19` cross-platform actions: `ups-status`, `ups-configure`, `ups-disable`, `ups-dry-run`, `tls-refresh`, `archive-status`, `archive-verify`, `archive-hold-list`, `archive-hold-create`, `archive-hold-release`, `host-check`, `host-health-refresh`, `container-logs`, `discover-devices`, `remote-access-status`, `remote-access-enroll`, `rpm-proxy-status`, `rpm-proxy-restart`, `rpm-proxy-stop`; plus Windows-only `wsl-vhdx-compact` and Linux-only `os-patch-check`, `os-patch-apply`, `os-patch-export-manifest`) over an atomic `0600` file-queue bridge to the detached host agent (`oscar-host-admin.sh` / `oscar-host-admin.ps1`) with zero `docker.sock` access and zero in-container process execution. Ephemeral enrollment keys (`authKey`) are isolated in `0600` secret files and stripped from requests, responses, and logs; destructive and bootstrap operations remain strictly host-CLI-only. Companion Linux `/boot` free-space and Ubuntu OS/Docker security-patch guidance is surfaced via `HostStorageThermalRule` and `HostAndUpsDiagnosticAdvisor` (`LINUX-BOOT-CAPACITY` and `LINUX-OS-MAINTENANCE`) without adding any built-in rule count drift (`20` rules / `67` parameters / `21` units / `20` DTCs).

### Maintenance Handoff & Closed-Loop Service Receipt Protocol (v1)

[`MaintenanceHandoffService`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/MaintenanceHandoffService.java) implements an air-gap-safe cryptographic handoff protocol using only built-in JDK cryptography (`Ed25519`, `SHA-256`, `Deflater`/`Inflater`) and zero new dependencies:

- **Ed25519 Signing Envelope (`org.oscar.maintenance-handoff`, `version: 1`):** Compact UTF-8 payload JSON is encoded as unpadded RFC 4648 `base64url` (`payloadB64`), hashed (`payloadSha256`), and signed with Ed25519 (`signatureB64`). Key provenance includes the 32-byte raw public key (`publicKeyB64`), `keyFingerprintSha256 = SHA-256(spkiDer)`, and `keyId = keyFingerprintSha256[0..15]`. JSON/REST responses include the parsed `payload` alongside `payloadB64` for human readability while cryptographic receivers verify `payloadB64` (and `verifyHandoffEnvelope` checks both).
- **Multi-Frame Alphanumeric QR Wire Grammar:** Outbound handoffs use prefix `OSCAR-MH:1:` and inbound service receipts use `OSCAR-SR:1:`, formatted as `<PREFIX><PART>/<TOTAL>/<MSG_ID>:<BASE45_CHUNK>` (`1 <= PART <= TOTAL <= 32`, `MSG_ID = first 8 uppercase hex chars of SHA-256(zlib(wireJson))`, RFC 9285 Base45 chunks `<= 900` chars in 100% QR Alphanumeric mode). Decoding supports out-of-order reassembly and exact-duplicate deduplication while enforcing `MAX_QR_COMPRESSED_BYTES = 32 KiB` and mid-inflate zip-bomb termination at `MAX_QR_DECOMPRESSED_BYTES = 256 KiB`. In `qr` mode, packages exceeding `2400` compressed bytes automatically trim `recentServiceHistory` to `5` and cap `possibleCauses`/`recommendedChecks` to `3` per issue before re-signing.
- **CSV Safety:** `format=csv` emits RFC 4180 CSV with 20 columns and spreadsheet formula-injection neutralization (prefixing leading `=`, `+`, `-`, `@`, `\t`, or `\r` with `'`).
- **Closed-Loop Service Receipts (`org.oscar.service-receipt`, `version: 1`):** Accepts `1..100` entries carrying `externalTicketId` (`<= 64` chars), canonical `ServiceCategory` values or NMT aliases (`REPAIR`/`PMT_REPLACEMENT` -> `HARDWARE_REPLACE`, `CLEANING`/`OPTICS` -> `CLEANING_ALIGNMENT`, `NETWORK`/`SWITCH` -> `NETWORK_FIX`, `FIRMWARE`/`CONFIG` -> `FIRMWARE_UPDATE`, `INSPECTION`/`PARTS_ORDERED` -> `OTHER`), `workPerformed` (`<= 1000` chars), `partsReplaced` (`<= 20` items), `resolutionAction`, and ISO-8601 `serviceTimestamp`.

### Payload Localization Metrics & Non-Lane Drilldown Routing

- **Structured Scalar `metrics` for 4-Language Client Localization:** Every serialized `DiagnosticIndicator` includes a language-neutral `metrics` map produced by `SubsystemHealthEvaluator.sanitizeScalarMetrics`. The sanitizer retains finite numbers, booleans, and scalar tokens while omitting internal Layer 1 -> Layer 2 English prose and legacy advisor flags listed in `INTERNAL_ADVISOR_ONLY_METRIC_KEYS`. Top-level `CorrelatedOutageGroup` records also include `affectedLaneCount` and `windowSeconds`, and `WeatherNotice` records include `peakRisePct` and `decayHours`. OSCAR Viewer uses these structured fields to render localized plain-language titles, telemetry readouts, operator impact, possible causes, and recommended checks across `en`, `es`, `fr`, and `el`. The technical `DIAG-*` code appears in a compact footer chip for reachback. Custom Layer 1 rules should populate clean scalar entries in `TriggeredAssessment.metrics()` rather than prose-only strings.
- **Non-Lane Drilldown Routing (`laneView: null`):** Both `DiagnosticIndicator.drilldownLinks` (`buildDrilldownLinks`) and `exceptionStrip.affectedSummary` (`liveIssueItem` / `MAINTENANCE_DTC` items) gate lane URLs through `SubsystemHealthEvaluator.isPerLaneSensorTarget(domain, subsystemType, targetUid, targetLabel)`. Non-lane targets—including `HOST`, `NETWORK`, `MOBILE`, `STORAGE`, `UPS`, `host:*`, `site:*`, `mobile:*`, `"OSCAR Host Server"`, and `"Site *"`—emit `laneView: null` (and `eventLog: null` on `drilldownLinks`). Clients route those items directly to `/health` instead of constructing an invalid `/lane-view?name=...` link.

---

## Step-by-Step Developer Templates

### Adding Built-in Rule #21+ (3-Step Core Recipe)

When adding a new shipped calibrated rule (`oscar.builtin.*`) directly to OSCAR core (rather than an external `ServiceLoader` plugin):

1. **Create one standalone rule class under `diagnostics/health/rules/`:** Add a cohesive `public final class <Name>Rule implements SubsystemAssessmentRule` under [`services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/). Reuse shared pure-math, channel-validation, sparkline, and equipment-matching utilities from [`BuiltInRuleHelpers`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rules/BuiltInRuleHelpers.java), expose strictly bounded `RuleParameterDescriptor` definitions, and populate clean scalar entries in `TriggeredAssessment.metrics()` (never prose-only strings).
2. **Register in `BuiltinSubsystemAssessmentRules.createAll()` and lock parity:** Declare the canonical `RULE_* = "oscar.builtin.<domain>.<slug>"` constant and append `new <Name>Rule()` in canonical evaluation order inside [`BuiltinSubsystemAssessmentRules.createAll()`](../services/sensorhub-service-oscar/src/main/java/com/botts/impl/service/oscar/diagnostics/health/rule/BuiltinSubsystemAssessmentRules.java), then add the rule's contract (ID, target DTC, version, supported families, and parameter descriptors) to [`BuiltinSubsystemAssessmentRulesParityTest`](../services/sensorhub-service-oscar/src/test/java/com/botts/impl/service/oscar/diagnostics/health/BuiltinSubsystemAssessmentRulesParityTest.java).
3. **Sync 4-locale Viewer translations, NMT DTC catalog, and CI verifiers:** Add matching `en`/`es`/`fr`/`el` rule display name, description, parameter, and unit entries in `ORNL/oscar-viewer` (`src/lib/data/oscar/DiagnosticsRuleTranslations.ts`, or per-locale `src/locales/<lang>/rules.json` packs) and matching `DIAG-*` entries in `ORNL/oscar/tools/nmt-handoff-sdk/schemas/dtc-catalog-i18n.v1.json` (plus any new `DtcCode` / Layer 2 advisor guidance if introducing a new DTC). Verify end-to-end with:
   - `node tools/validate-architecture-invariants.js` (from the `ORNL/oscar` root — enforces rule, parameter, unit, and `DIAG-*` 4-locale parity automatically),
   - `./gradlew :sensorhub-service-oscar:test --tests "*BuiltinSubsystemAssessmentRulesParityTest"`, and
   - `./gradlew :sensorhub-service-oscar:test --tests "*MonteCarloSubsystemHealthVerifierTest"` (verifies recall and zero false positives across synthetic multi-lane Poisson fleets).

---

### 1. Creating a Custom Layer 1 `SubsystemAssessmentRule` (ServiceLoader Plugin)

Example: replacing OSCAR's built-in `oscar.builtin.gamma.diurnal-oscillation` rule with a 24-hour fundamental harmonic (DFT/FFT) oscillation detector on `RAPISCAN_RPM` lanes (`priority = 50 < 100`), while letting OSCAR's built-in rule continue handling `ASPECT_RPM` lanes.

```java
package com.example.oscar.rules;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class HarmonicGammaDiurnalRule implements SubsystemAssessmentRule {

    public static final String RULE_ID = "acme.spectral.gamma.harmonic-diurnal";
    public static final String VERSION = "1.0.0";

    @Override public String ruleId() { return RULE_ID; }
    @Override public String version() { return VERSION; }
    @Override public String displayName() { return "24h Harmonic (DFT) Gamma Diurnal Detector"; }
    @Override public String description() {
        return "Measures 24-hour fundamental sinusoidal amplitude of clean gamma background using a 1-bin DFT.";
    }
    @Override public DtcCode targetDtc() { return DtcCode.DIAG_GAMMA_DIURNAL; }
    @Override public int priority() { return 50; } // < 100 overrides built-in on matching families
    @Override public List<String> supportedFamilies() { return List.of("RAPISCAN_RPM"); }

    @Override
    public boolean supports(EquipmentProfile profile) {
        return profile != null && "RAPISCAN_RPM".equalsIgnoreCase(profile.equipmentFamily());
    }

    @Override
    public List<RuleParameterDescriptor> parameterDescriptors() {
        return List.of(
                RuleParameterDescriptor.ofDouble(
                        "harmonicAmplitudePct", 14.0, 4.0, 60.0, "%",
                        "24-hour DFT fundamental amplitude (% of 7-day mean) triggering maintenance review")
        );
    }

    @Override
    public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
        double thresholdPct = ctx.paramDouble(RULE_ID, "harmonicAmplitudePct", 14.0, 4.0, 60.0);
        long window7dStart = ctx.evaluatedAtEpochSec() - (7L * 86_400L);
        List<TriggeredAssessment> findings = new ArrayList<>();

        for (Map.Entry<String, List<LaneHourRollup>> e : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = e.getKey();
            List<LaneHourRollup> series = e.getValue();
            if (series == null || series.isEmpty()) continue;
            LaneHourRollup latest = series.get(series.size() - 1);
            if (!"RAPISCAN_RPM".equalsIgnoreCase(latest.equipmentFamily)) continue;

            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);
            double sum = 0.0, cosSum = 0.0, sinSum = 0.0;
            int n = 0;
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart || r.gammaSampleCount <= 0L
                        || r.gammaBgMean <= 0.0 || rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }
                double angle = (2.0 * Math.PI * (r.bucketHourEpochSec % 86_400L)) / 86_400.0;
                sum += r.gammaBgMean;
                cosSum += r.gammaBgMean * Math.cos(angle);
                sinSum += r.gammaBgMean * Math.sin(angle);
                n++;
            }
            if (n < 72 || sum <= 0.0) continue;

            double mean = sum / n;
            double amplitudePct = ((2.0 * Math.hypot(cosSum, sinSum) / n) / mean) * 100.0;
            if (amplitudePct >= thresholdPct) {
                String observed = String.format(Locale.US,
                        "24-hour DFT fundamental diurnal amplitude is %.1f%% of 7-day mean (>= %.1f%%).",
                        amplitudePct, thresholdPct);
                findings.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_DIURNAL,
                        Severity.MAINTENANCE,
                        laneUid,
                        latest.laneLabel != null ? latest.laneLabel : laneUid,
                        latest.operationalView,
                        latest.equipmentFamily,
                        latest.driverModel,
                        n,
                        7,
                        amplitudePct,
                        observed,
                        Map.of("harmonicAmplitudePct", amplitudePct),
                        ctx.buildGammaSparkline(series, 72),
                        List.of(),
                        RULE_ID,
                        VERSION,
                        null // Use standard Layer 2 advisor matching
                ));
            }
        }
        return findings;
    }
}
```

Register the implementation in your module's JAR resource file:

```text
src/main/resources/META-INF/services/com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule
```

with a single line containing the fully qualified class name:

```text
com.example.oscar.rules.HarmonicGammaDiurnalRule
```

Upload the compiled `.jar` (or a `.zip` bundle pairing the `.jar` with `diagnostics-rules.json`) directly in **OSCAR Viewer -> Runtime Extensions -> Predictive Maintenance** (`/extensions`) for zero-downtime hot-reload (persisted upgrade-safely in `/var/lib/oscar/extensions/diagnostics/` with 1-click Reset to Shipped Default), or drop the JAR on OSCAR's static classpath and restart: `GET /sensorhub/oscar/diagnostics/rules` immediately lists `acme.spectral.gamma.harmonic-diurnal` at `priority = 50` with `builtIn: false` and `source: "extension"`, indicators carry `ruleId` and `ruleVersion`, and `FleetReliabilityExporter` includes anonymous `ruleProvenance`.

---

### 2. Creating a Custom Layer 2 `EquipmentDiagnosticAdvisor` (ServiceLoader Plugin)

To provide hardware-specific field guidance (manual references, board jumpers, spare part checks) for a new detector model without changing Layer 1 detection math:

```java
package com.example.oscar.advisors;

import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;

import java.util.List;
import java.util.Optional;

public final class VendorXPortalAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "vendorx-portal-advisor";

    @Override public String advisorId() { return ADVISOR_ID; }
    @Override public String displayName() { return "VendorX Portal Maintenance Advisor"; }
    @Override public List<String> supportedFamilies() { return List.of("VENDORX_RPM"); }
    @Override public int priority() { return 50; } // < 100 takes precedence over generic fallback

    @Override
    public boolean supports(EquipmentProfile profile) {
        return profile != null && "VENDORX_RPM".equalsIgnoreCase(profile.equipmentFamily());
    }

    @Override
    public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
        if ("DIAG-GAMMA-DIURNAL".equals(ctx.dtcCode())) {
            return Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Thermal gain drift on VendorX scintillation panel may reduce alarm margin during midday heat.",
                    List.of("Aging PMT divider resistor or failed pillar thermostat fan"),
                    List.of("Verify pillar intake filter airflow and inspect HV rail stability in VendorX service console."),
                    "Include 7-day diurnal heatmap and ambient cabinet temperature log in reachback ticket.",
                    List.of("VENDORX-PM-4.2")
            ));
        }
        return Optional.empty(); // Defer unhandled DTCs to lower-priority advisors
    }
}
```

Register in:

```text
src/main/resources/META-INF/services/com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor
```

---

### 3. Wiring a New Detector Driver into Predictive Subsystem Health

To integrate a brand-new fixed portal or mobile spectroscopic driver with **zero modifications** to `sensorhub-service-oscar`:

1. **Publish standard SWE output names:** Reuse the canonical output names (`gammaCounts`, `neutronCounts`, `occupancy`, `speed`, `tamper`, `connectionStatus`, `setupGamma`, `setupNeutron`, or `status`/`location`/`connectionStatus` for mobile units) with the field semantics in the Telemetry Contract table above.
2. **Attach under `LaneSystem` or `MobileDetectorSystem`:** `SubsystemHealthManager` discovers registered lane and mobile members automatically on startup and on `ModuleEvent` lifecycle updates.
3. **Publish clean `alarmState` strings:** Emit `"Background"` during nominal operation, `"Alarm"` during radiation alarms, and `"Fault - Gamma High"` / `"Fault - Gamma Low"` / `"Fault - Neutron High"` during hardware faults so both live ingestion and DuckDB Parquet backfill classify samples identically.
4. **Ship optional equipment plugins:** Bundle a `META-INF/services/...EquipmentDiagnosticAdvisor` (and, if needed, a family-scoped `META-INF/services/...SubsystemAssessmentRule`) directly inside your driver module JAR.
