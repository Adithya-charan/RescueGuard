# Third-party notices

## Architectural reference

**BitChat** (github.com/permissionlesstech/bitchat) is named in the project specification as a
reference for Bluetooth mesh messaging. No BitChat code is included. RescueLink uses its own service
identifiers and wire format and does not interoperate with it.

## Main libraries

Check each project for its full licence text. This list covers direct dependencies only; generate a
complete report before distribution.

| Library | Use | Licence |
|---|---|---|
| AndroidX, Jetpack Compose, Room, WorkManager | App | Apache-2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | App and mesh | Apache-2.0 |
| OkHttp | HTTP client | Apache-2.0 |
| MapLibre Native for Android | Map | BSD-2-Clause |
| JUnit 4 | Tests | EPL-1.0 |
| FastAPI | API | MIT |
| Uvicorn, HTTPX, Starlette | API | BSD-3-Clause |
| Pydantic, SQLAlchemy, Alembic | API and database | MIT |
| psycopg | Database driver | LGPL-3.0 |
| cryptography | Signatures and encryption | Apache-2.0 or BSD-3-Clause |
| PostGIS (server side, hosted) | Database | GPL-2.0-or-later |

The icons and the app logo are drawn for this project as Android vector files; `material-icons-core`
(Apache-2.0) supplies the few standard ones.

Data licences are listed in `DATA_MANIFEST.md`.
