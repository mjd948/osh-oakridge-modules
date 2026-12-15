# Aspect Radiation Portal Monitor Driver

Sensor adapter for Aspect Radiation Portal Monitor.

## Configuration

Configuring the sensor requires:
Open the unified Admin Console (`/admin/` → **All Modules** → **Add Module**) and select `Aspect Sensor Driver` from the list of available drivers (or add an Aspect RPM directly inside a Lane on **Lanes & CSV** → **Add Lane**).

- General Tab:
  - **Module Name:** A name for the instance of the driver
  - **Serial Number:** The platform's serial number, or a unique identifier
  - **Auto Start:** Check the box to start this module when OSH node is launched

- Communication Provider Tab: Click 'Add' and select `Modbus TCP Comm Driver`
  - **Remote Host:** The host IP address of the sensor
  - **Remote Port:** The port of the sensor
  - **Address Range:** Default is from 1 to 32

  - Connection Options:
    - **Connection Timeout:** The client will wait this amount of time in ms for the remote side to respond.
    - **Reconnect Period:** Time in ms that the client will wait to reconnect when the connection is lost
    - **Max Reconnect Attempts:** The number of attempts the client will take to reconnect when connection is lost or unavailable 
    - **Check Reachability:** Enable to check if remote is reachable before taking further action

- Position Config Tab: Click 'Add' for both the 'Location' and 'Orientation' sections
  - **Location:** The location of the sensor
  - **Orientation:** The orientation of the sensor

## Long-Term Status of Health Telemetry Contract

This driver feeds OSCAR's Predictive Subsystem Health pipeline (`SubsystemHealthManager` live ingestion and `SubsystemHealthBackfillWorker` Parquet backfill) through its standard portal SWE outputs:

- **Consumed outputs:** `gammaCounts`, `neutronCounts`, `occupancy`, `speed` (`>100 kph` window artifacts excluded), `dailyFile`, and `connectionStatus`.
- **Default Layer 2 advisor:** `aspect-rpm-advisor` (`ASPECT_RPM` family).
- **Extending rules or hardware guidance:** See [SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for the complete SWE field/unit contract, built-in Layer 1 `SubsystemAssessmentRule` catalog, and `ServiceLoader` templates for custom rules and `EquipmentDiagnosticAdvisor` plugins.