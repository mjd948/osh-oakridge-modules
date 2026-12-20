# OSCAR-MIKE contract fixtures

Example messages between the OSCAR-MIKE phone app and an OSCAR node, one folder per payload
version (`v` in every phone body). They are the source of truth for the contract that
`docs/PHONE_DETECTORS.md` (oscar repo) describes.

| File | What it is | Checked by |
|---|---|---|
| `v1/live-batch.json` | `POST /sensorhub/buckets/mobile/<lane>/live` body | `PhoneContractFixturesTest`; OSCAR-MIKE `OscarContractTest` |
| `v1/live-reply.json` | its answer | both |
| `v1/lane-reply.json` | `GET /sensorhub/buckets/mobile/<lane>` answer | both |
| `v1/event.json` | the `event` field of `POST …/event` | both |
| `v1/event-reply.json`, `v1/event-conflict-reply.json` | its answers (201/200, 409) | both |
| `v1/pairing-payload.json` | QR / JSON pairing payload (`oscar_mob_*` lane-bound Bearer token + optional SPKI pin) | both |
| `v1/adjudication-command.json` | a secondary-inspection adjudication, stock ORNL API | OSCAR-MIKE; nightly `contract-check.sh` |
| `v1/stock-api.json` | the stock ORNL routes, definitions, adjudication fields and codes the phone uses | nightly `contract-check.sh` |

OSCAR-MIKE keeps a byte-for-byte copy in `core/src/test/resources/oscar-contract/` and runs
`tools/check-oscar-contract.sh <this modules checkout>` to diff the two. Change both in the same
piece of work. A breaking change means a new `v2/` folder and a node that reads v1 and v2 for a
release.

Units: rates in counts per second, dose in µSv/h, times as ISO-8601 UTC with milliseconds,
`nuclides[].confidence` in percent (0-100; the app maps the identifier's H/M/F/L to 90/60/45/30
when the detector gives no number).
