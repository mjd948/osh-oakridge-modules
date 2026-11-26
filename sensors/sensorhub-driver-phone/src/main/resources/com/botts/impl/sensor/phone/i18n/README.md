# OSCAR-MIKE Phone Detector

This driver receives what an OSCAR-MIKE phone pushes to this node: live readings from the
detector the phone reads (D3S, STE or Polimaster pager, RS-350), its GPS position, and each
alarm with its spectrum. The phone dials in over HTTPS, so there is no host or port to set.

Do not add this driver on its own. Add a **Mobile Detector System** and choose
**OSCAR-MIKE Phone** as the detector type; the lane creates and configures this driver.

## Configuration

- **Lane Key**: set by the Mobile Detector System to the lane's unique ID. The phone posts to
  `/sensorhub/buckets/mobile/<lane key>`.
- **Allowed Users**: user IDs that may post to this lane. Leave empty to allow any user who may
  create objects in the `mobile` bucket.
- **Silence Timeout**: seconds without a live upload before the phone is shown offline (30).
- **Automatic Web-ID** and **Web-ID DRF**: send each alarm spectrum to Web-ID. Off by default.

## Outputs

`gammaCounts`, `neutronCounts`, `location`, `connectionStatus`, `status`, `dailyFile` and
`occupancy`, named as the portal and RS-350 drivers name them.
