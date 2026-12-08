# Lane Sensor System

The **Lane Sensor System** creates a parent lane container for one Radiation Portal Monitor (RPM), its occupancy data process, and up to four lane cameras.

## Plain-Language Terms

| Term | Meaning |
| --- | --- |
| **Operational View Key** | An optional tag (for example, `north-gate` or `cargo-inbound`) that groups this lane into a named operator workspace in the OSCAR Viewer. |
| **Extended Occupancy Threshold (min)** | Duration in minutes (`1`–`1440`, default `1`) before an active occupancy is logged as a `Fault - Extended Occupancy` event. Any gamma-only alarm (no neutron alarm) during an extended occupancy is automatically adjudicated as `Code 9998: Extended Occupancy Gamma Alarm`. |
| **Enhanced Machine Learning (EML)** | Optional Rapiscan algorithm that compares low-, mid-, and high-energy gamma counts to distinguish natural cargo radiation (**NORM**, auto-adjudicated as `Code 9999: EML Non-Threat`) from concentrated threat sources. |
| **Vehicle OCR (`ocrConfig`)** | Optional per-lane background OCR (`Enable Vehicle OCR = false` by default) that asynchronously reads ISO 6346 shipping container codes (with check-digit verification) and license plates from occupancy camera clips as CPU and heap resources allow, publishing `vehicleOcr` (`PARQUET_PRIMARY`) suggestions, date-partitioned crop thumbnails (`files/ocr/crops/<YYYY-MM-DD>/`, aligned with retained `frame-03.jpg` media and `ocrCropRetentionDays = 365`), and **Vehicle ID** auto-fill during adjudication. When `Alarms Only` is cleared, non-alarm clips are scanned transiently and deleted immediately after OCR while keeping `occupancy.videoPaths` empty (`[]`). |
| **RPM Lights & Sound (`webRelayConfig`)** | Optional per-lane network relay control (`Enable WebRelay Control = false` by default) for ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) HTTP/XML units (`stateFull.xml` / `state.xml`). Supports **Automatic (`AUTO`)** occupancy/EML gatekeeping (arming `R1=1, R2=1` during occupancies, suppressing physical lights & sound on `Code 9999: EML Non-Threat` and optionally `Code 9998: Extended Occupancy Gamma Alarm`, and pulsing `R3` Gamma Red Light + Siren and/or `R4` Neutron Blue Light on actionable alarms), **Pass-Through (`PASS_THROUGH`)**, **Muted (`MUTED`)**, and manual administrator overrides across a Primary Pillar unit and optional Ancillary Dry-Contact unit. |
| **Modbus Address Range** | Register range (`From` and `To`) used by Aspect RPM controllers over TCP/IP. |

## General Configuration

- **Module Name** and **Lane UID**: Give the lane a unique display name and unique ID (`id` suffix appended to `urn:osh:system:lane:`).
- **Operational View Key**: Optional view key used to assign this lane to an Operational View in OSCAR Service.
- **Extended Occupancy Threshold (min)**: Duration in minutes (default `1` minute) before an active occupancy logs an extended occupancy fault and enables gamma-only extended occupancy auto-adjudication.
- **Vehicle OCR**: Optional per-lane OCR settings (`Enable Vehicle OCR`, `Alarms Only`, `Model Directory`, `Read Container Numbers`, `Read License Plates`, `Camera UIDs`, `Frames Per Clip`, `Container Min Confidence`, `Plate Min Confidence`, `Ignore Top Band Fraction`, `Ignore Bottom Band Fraction`). Disabled by default with zero runtime overhead when off.
- **RPM Lights & Sound (WebRelay-Quad)**: Optional per-lane WebRelay-Quad settings (`Enable WebRelay Control`, `Operating Mode`, `Suppress Extended Occupancy Gamma (Code 9998)`, `Primary Host / IP`, `HTTP Port`, optional `Username` / `Password`, `Gamma Pulse Duration (s)`, `Neutron Pulse Duration (s)`, `Poll Interval (s)`, `HTTP Timeout (ms)`, and optional `Ancillary Dry-Contact Unit`). Includes live administrator control buttons in SensorHub Admin and OSCAR Viewer (`Status of Health` and `Lane View`).
- **Location**: Enter the lane's fixed latitude and longitude (or place the lane pin on the Site Diagram in OSCAR Service).
- **Delete Data on Lane Removal**: Enable **only** when deleting this lane should also permanently purge its historical stored records.

## Lane Options

- **Initial RPM Configuration**:
  - Select **Rapiscan**, **Aspect**, or **RS-350** and enter the device IP/host and TCP port (`10001` typical for Rapiscan, `502` typical for Aspect Modbus, `1627` typical for RS-350).
  - For **Aspect**, enter the Modbus address range (`From` and `To`).
  - For **Rapiscan**, configure **EML Configuration** (`EML Enabled`, `One Panel Mode`, `Custom Parameters`, and `Use Auto Accumulate Time`) if the node has an uploaded `.jar` EML plugin.
- **Initial Camera Configuration**:
  - Add up to **4** **Sony**, **Axis**, or **Custom** cameras per lane.
  - For **Axis** cameras, select the stream codec (`H.264`). For **Custom** cameras, enter the RTSP/HTTP stream path after the host and port.
  - **Low-Bandwidth Substream Path (Optional)** (`lowBitrateStreamPath`): Enter a relative RTSP path (for example, `/cam_01_low` or `/Streaming/Channels/102`), a full `rtsp://` URL, or optional 7th CSV column `LowBitrateStreamPath0` / `SubstreamPath0`. Enables adaptive mobile/cellular live HLS (**Video quality**: `Auto / High / Low` in the Viewer) using the camera's native low-bitrate H.264 substream with zero idle sockets and zero server-side software transcoding.
- Click **Apply** and **Save** in the top toolbar so SensorHub creates and starts the child RPM, occupancy process, and camera modules.

<details class="oscar-video-guide">
  <summary>Video guide (#06, 14.9s): Configure a Lane System &amp; Georeferenced Site Diagram</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Video guide (#07, 11.8s): Upload External EML VM-250 Plugin &amp; Enable Per-Lane EML</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Video guide (#17, 32.4s): Configure Vehicle OCR, Compare Multi-Pass Transits &amp; Adjudicate</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

## Vehicle OCR rotation retry

In Vehicle OCR, `uprightContainerConfidence` (Upright Confidence Before Rotation Retry) defaults to `0.85` and accepts values from `0.0` to `1.0`. A higher value retries more uncertain upright container reads at 180 degrees. This setting applies to the built-in DBNet path at both resolutions, independently for each lane; it does not change candidate acceptance, fast-model, or multi-frame early-stop thresholds. Custom engine plugins may ignore it. Existing saved configurations keep the default when the field is absent. Save and apply the lane configuration using the usual Admin workflow.
