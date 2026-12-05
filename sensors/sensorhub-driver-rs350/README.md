# RS-350 Backpack Radiation Detector Driver

Driver for the RS-350 backpack radiation detector.

## Long-Term Status of Health Telemetry Contract

When deployed inside a `MobileDetectorSystem`, this driver feeds OSCAR's Predictive Subsystem Health pipeline (`DIAG-MOBILE-STAB-BATT`) through its standard mobile SWE outputs:

- **Consumed outputs:** `status` (battery charge `%` and calibration state), `location` (GPS fix availability counters only; coordinates are never written to rollups or fleet exports), `foregroundReport` / `backgroundReport`, and `connectionStatus`.
- **Default Layer 2 advisor:** `mobile-spectroscopic-advisor` (`MOBILE_SPECTROSCOPIC` / `RS350` family).
- **Extending rules or hardware guidance:** See [SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for the complete SWE field/unit contract, built-in Layer 1 `SubsystemAssessmentRule` catalog, and `ServiceLoader` templates for custom rules and `EquipmentDiagnosticAdvisor` plugins.