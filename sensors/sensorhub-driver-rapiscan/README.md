# Rapiscan RPM Driver

Sensor adapter for Rapiscan Driver


## Overview


## Configuration

To use the Rapiscan Sensor Module, you have the option to configure three separate items in the OpenSensorHub node: a driver, TCP connection, and EML Ernie configuration.

- The driver connects to the rpm through a tcp connection and parses gamma and neutron data and publishes it to the OpenSensorHub framework.
- Each newly established RPM connection publishes a clear tamper baseline before processing device messages. A later `TT` message marks tamper active and a later `TC` message clears it again.
- Each active connection owns one pooled message reader. Raw receipt time is recorded before journal and message processing, and a stale connection must remain timed out for a real-time confirmation interval before one reconnect is attempted. Reconnect closes the old socket, interrupts a delayed reader after two seconds, and waits for any in-flight durable journal append to finish before closing that journal and restarting; end-of-stream exits cleanly instead of repeatedly reopening the same input.
- TCP connection allows the driver to connect to the RPM. You will need to provide and ip address, port and possibly a username and password.
- The EML service is for the VM250 RPM lanes only. Only configure this item if your lane is VM 250.


In the sensor system that you just created, we are going to add a rapiscan sensor that identifies as each of the lanes, and the other required sensors. 

## Configuring the Rapiscan Sensor Driver

First configure the Rapiscan Sensor. The default values are sufficient in some cases.

### General:** 
Settings common to all OpenSensorHub drivers on the "General" tab
- **Module ID:** *Not editable.* UUID automatically assigned by OpenSensorHub for this driver instance.
- **Module Class:** *Not editable.* The fully qualified name of the Java class implementing the driver.
- **Module Name:** A name for the instance of the driver. Should be set to something short and human-readable that describes the upstream source of data. This does not affect the operation of the driver, but is seen in user interfaces.
- **Description:** Any descriptive text that an administrator may want to enter for the benefit of users (or themselves).
- **SensorML URL:** URL to a SensorML description document for the driver or physical device the driver represents. Typically, this is left blank, and OpenSensorHub will populate the SensorML description with sensible defaults.
- **Serial Number:** A unique identifier 
- **Lane Name:** The name of the RPM lane.
- **Auto Start:** If checked, automatically start this sensor when the OSH node is launched or restarted.
- **Last Updated:** A timestamp that indicates when the settings were last changed. This can be edited if clients are watching the value for changes.
- - **Lane ID:** The lane number for the RPM system.

### Communication Provider: (*Settings to add communication protocol between the driver and the rpm*)
Protocol Options
- **Remote Host:**
- **Local Address:**
- **Username:**
- **Password:**
- **Remote Port:**
- **EnableTLS:**

### Connection Options:
- **Connection Timeout:** The client will wait this amount of time in ms for the remote side to respond.
- **Reconnect Period:** Time in ms that the client will wait to reconnect when the connection is lost 
- **Max Reconnect Attempts:** The number of attempts the client will take to reconnect when connection is lost or unavailable
- **Check Reachability:** Enable to check if remote is reachable before taking further action


### Position Config: 
Settings for the location and orientation of the rapiscan sensor. (Ignore if added in the Lane System)
Location:
- **Latitude:**
- **Longitude:**
- **Altitude:**


### EML Config: 
Settings for VM250 lanes, only configure these settings if the lane requires the EML service.
- **Lane Width:** Width of Lane in meters
- **Collimated:** Check if the lane is collimated.
- **Supplemental Algorithm:** If checked, this will initiate the eml service for the driver. 

### Setup Values from RPM Hardware (`SetupGammaConfig` & `SetupNeutronConfig`)
When the RPM emits its daily setup messages (`SG1`, `SG2`, `SG3` for gamma and `SN1`, `SN2` for neutron) in the daily-file stream:
- All gamma parameters (`highBackgroundFault`, `lowBackgroundFault`, `intervals`, `occupancyHoldin`, `nsigma`, `detectors`, `controlLowLevelDiscriminator`, `controlUpperLevelDiscriminator`, `relayOutput`, `algorithm`, `softwareVersion`, `slaveLowLevelDiscriminator`, `slaveUpperLevelDiscriminator`, `backgroundTime`, `backgroundSigma`, `firmwareVersion`) and neutron parameters (`highBackgroundFault`, `maxIntervals`, `alphaValue`, `zMaxValue`, `sequentialIntervals`, `backgroundTime`, `controlLowLevelDiscriminator`, `controlUpperLevelDiscriminator`, `slaveLowLevelDiscriminator`, `slaveUpperLevelDiscriminator`) overwrite the RPM's configuration in memory immediately and propagate to runtime dependents (`GammaThresholdOutput` and `EMLService`).
- Persistence to `config.json` is change-detected and coalesced asynchronously off the TCP message reader thread via `RapiscanConfigSaver`, so unchanged daily broadcasts perform zero disk I/O and simultaneous midnight updates across 50+ lanes coalesce into a single background commit.

## Long-Term Status of Health Telemetry Contract

This driver automatically feeds OSCAR's Predictive Subsystem Health pipeline (`SubsystemHealthManager` live ingestion and `SubsystemHealthBackfillWorker` Parquet backfill) through its standard SWE outputs:

- **Consumed outputs:** `gammaCounts` (gross + 4-channel `g1..g4` and `alarmState`), `gammaThreshold`, `neutronCounts` (gross + 4-channel `n1..n4`), `speed` (filtering `>100 kph` photo-beam artifacts), `tamper` (`TT`/`TC`), `connectionStatus`, `setupGamma` (`SG1`–`SG3`), `setupNeutron` (`SN1`–`SN2`), and `dailyFile` (`GX` daily occupancy counter).
- **Default Layer 2 advisor:** `rapiscan-rpm-advisor` (`RAPISCAN_RPM` family).
- **Extending rules or hardware guidance:** See [SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) for the complete SWE field contract, built-in Layer 1 `SubsystemAssessmentRule` catalog, and `ServiceLoader` templates for custom rules and `EquipmentDiagnosticAdvisor` plugins.
