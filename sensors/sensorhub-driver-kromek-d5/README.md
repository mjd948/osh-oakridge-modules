# Kromek D5 RIID Driver

OpenSensorHub sensor driver for the Kromek D5 handheld radioisotope identification device (RIID), publishing serial status, radiometric, dose, isotope confirmation, and optional GPS location outputs.

## Long-Term Status of Health Telemetry Contract

When deployed inside a `MobileDetectorSystem`, this driver feeds OSCAR's Predictive Subsystem Health pipeline (`DIAG-MOBILE-STAB-BATT`):

- **Consumed outputs:** `KromekSerialStatusReport` (`batteryLevel`, `temperature`, `power`, detector status codes), `KromekSerialRadiometricStatusReport` / `location` (GPS fix availability counters only; coordinates are never persisted to rollups or fleet exports), `KromekSerialUTCReport` (RTC clock skew), and `connectionStatus`.
- **Default Layer 2 advisor:** `mobile-spectroscopic-advisor` (`MOBILE_SPECTROSCOPIC` / `KROMEK_D5` family).
- **Extending rules or hardware guidance:** See [SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for the complete SWE field/unit contract, built-in Layer 1 `SubsystemAssessmentRule` catalog, and `ServiceLoader` templates for custom rules and `EquipmentDiagnosticAdvisor` plugins.
