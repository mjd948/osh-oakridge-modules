# OSCAR Vehicle & Container OCR Processor (`sensorhub-process-ocr`)

Asynchronous, resource-governed background OCR processor (`VehicleOcrProcessor` + `OcrResourceGovernor`) extracting ISO 6346 shipping container codes and vehicle license plates from retained lane camera frames without blocking EventBus or telemetry threads.

## Long-Term Status of Health Telemetry Contract

Per-lane OCR results published by `LaneSystem` on the `vehicleOcr` SWE output feed OSCAR's Predictive Subsystem Health optics and OCR monitoring (`DIAG-CAM-OPTICS-OCR`):

- **Consumed output & fields:** `vehicleOcr` (`sampleTime`, `value` / `normalizedValue`, `confidence` in `0.0–1.0`, and `checksumValid`), aggregated into bounded hourly attempt counts, success counts, and `P²` median confidence (`ocrConfidenceP50`) by both live ingestion (`SubsystemHealthManager`) and historical Parquet backfill (`SubsystemHealthBackfillWorker`).
- **Default Layer 2 advisor:** `camera-ocr-advisor` (`CAMERA_RTSP` family).
- **Extending rules or hardware guidance:** See [SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md](../../docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for the complete SWE field contract, built-in Layer 1 `SubsystemAssessmentRule` catalog, and `ServiceLoader` templates for custom rules and `EquipmentDiagnosticAdvisor` plugins.
