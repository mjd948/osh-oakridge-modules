# Mobile Detector System

Deploys a mobile radiation detector — an **RS-350 backpack** or an **OSCAR-MIKE phone** — as a trackable OSCAR system. Use this module type instead of raw RS-350/phone drivers or a fixed-portal **Lane System** (which exposes cameras, WebRelay, and vehicle OCR options that do not apply to a mobile unit). Standalone handheld RIIDs (such as Kromek D5, RadComm Syclone, or IdentiFINDER) collect spectra offline and upload exported `.n42`/`.xml` files directly into Secondary Inspection.

The detector appears in the OSCAR Viewer with live GPS map tracking, real-time alarm markers, spectroscopic isotope identification (`WebID` for RS-350), and alarm episode adjudication in the event table.

## Plain-Language Terms

| Term | Meaning |
| --- | --- |
| **RS-350 Backpack** | Wearable spectroscopic gamma/neutron detector streaming `N42` foreground/background spectra, alarms, and GPS fixes over TCP. |
| **OSCAR-MIKE Phone** | Android phone that reads its own detector (Kromek D3S, STE or Polimaster pager, RS-350) and pushes live readings, GPS fixes and finished alarms (with their `N42` spectra) to this node over HTTPS. OSCAR never dials it. |
| **Detector Connection** | Single authoritative TCP host and port for an RS-350 backpack; automatically synchronized with the underlying child driver. A phone has none. |

## Configuration Reference

- **Module Name**: Display name for the mobile detector (12 characters or fewer).
- **Unique ID**: Unique identifier suffix (for example `backpack-01`), mapped to `urn:osh:system:lane:<uniqueID>`. The admin console's **Mobile Detectors** tab makes it from the name when you add a detector ("Phone 1" becomes `phone-1`), and for a phone shows it as the **lane key** to enter in OSCAR-MIKE.
- **Operational View Keys**: Optional lowercase tags scoping which operators see this mobile unit.
- **Detector Connection**: Select **RS-350 Backpack** and enter **Remote Host** and **Remote Port**; or select **OSCAR-MIKE Phone** (no host or port), pair it with a lane-bound `oscar_mob_*` QR token (or list **Allowed Users**), and set **Silence Timeout** and optional **Automatic Web-ID**.

## OSCAR-MIKE Phone

The phone posts to `/sensorhub/buckets/mobile/<uniqueID>`. Pair each phone lane with a lane-bound **`oscar_mob_*`** Bearer token via **Pair Phone** QR code in `/admin/` -> **Mobile Detectors** (recommended; automatically embeds LAN SPKI TLS pin) — or list a dedicated `mobile-ingest` (**OSCAR-MIKE Phone Upload**) user under **Allowed Users**. Phone lanes fail closed (`403`) until paired. Each phone alarm becomes an event at the place it began, with its spectrum in Event Details when the detector has one, and the lane goes offline after the **Silence Timeout** without a live upload. The phone driver is `urn:osh:sensor:phone:<uniqueID>`; it needs no occupancy process. See `docs/PHONE_DETECTORS.md` and `docs/RADIATION_DETECTOR_DRIVER_GUIDE.md` in the OSCAR repository.
