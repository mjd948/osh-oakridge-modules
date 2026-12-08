# Contributing to ORNL/osh-oakridge-modules

`ORNL/osh-oakridge-modules` provides the OpenSensorHub sensor, lane, adjudication, retained-media, and daily-journal modules for the [ORNL/oscar](https://github.com/ORNL/oscar) platform.

## Fork & Pull Request Workflow

1. Fork [`ORNL/osh-oakridge-modules`](https://github.com/ORNL/osh-oakridge-modules) to your GitHub account or organization.
2. Create a focused feature or bugfix branch from `main`.
3. Build and run the self-contained Gradle test suite from a recursive checkout of [`ORNL/oscar`](https://github.com/ORNL/oscar) (see [`README.md`](README.md)).
4. Open a Pull Request targeting `ORNL/osh-oakridge-modules:main`. All changes require code-owner review and passing Continuous Integration checks before merge.
5. Update all eleven localized operator manuals (`README.md`, `README_es.md`, `README_fr.md`, `README_el.md`, `README_zh.md`, `README_hi.md`, `README_ar.md`, `README_bn.md`, `README_pt.md`, `README_ru.md`, `README_ur.md`) together whenever operator-facing behavior or configuration defaults change.
