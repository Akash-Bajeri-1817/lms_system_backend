# LMS Backend

A modular-monolith Learning Management System (LMS) REST API built with **Java 21** and **Spring Boot 3.5**, using 100% free/self-hosted local infrastructure (**PostgreSQL 16**, **RustFS** S3-compatible object storage, **Elasticsearch 8**, **Apache Kafka**, **FFmpeg**, **Mailpit**, **OpenPDF**, **ZXing**, and **Razorpay Test Mode**).

---

## Architecture Overview

```mermaid
flowchart LR
    Client["Web / Postman Client"] --> API["Spring Boot REST API (:8080)"]
    API --> PG["PostgreSQL 16 + Flyway (:5433)"]
    API --> S3["RustFS S3 Storage (:9000)"]
    API --> ES["Elasticsearch 8 (:9200)"]
    API --> Kafka["Apache Kafka (:9092)"]
    API --> Mail["Mailpit SMTP (:1025)"]
    API --> RZP["Razorpay Test API"]
    Kafka --> Worker["VideoTranscodingConsumer + FFmpeg"]
    Worker --> S3
    Worker --> PG
```

### Core Modules
- **`user` & `security`**: JWT access tokens, DB-backed refresh token rotation with token-family reuse detection, password reset tokens, role-based access (`STUDENT`, `INSTRUCTOR`, `ADMIN`), `CurrentUserService`, and fixed-window IP + per-account `AuthRateLimitFilter`.
- **`instructor`**: Instructor application workflow (`PENDING` / `APPROVED` / `REJECTED`), automatic `ROLE_INSTRUCTOR` promotion, and admin audit logging.
- **`course`**: Draft/Published/Archived course lifecycle, modules/lessons ordering, `CourseAccessHelper` ownership/enrollment guards, and post-commit Elasticsearch sync.
- **`media`**: Magic-byte content verification (`FileSignatureValidator`), non-transactional S3 uploads with orphan cleanup (`MediaService` + `MediaMetadataService`), async Kafka HLS transcoding (`720p` / `480p` / `360p` via `FFmpeg`), user- and lesson-bound `StreamingTokenService`, rewritten HLS playlists, public published course thumbnails, and 120-minute `.ts` segment presigned URLs.
- **`enrollment` & `payment`**: Free enrollment & Razorpay paid checkout (pending order reuse, `noRollbackFor` failure tracking, idempotent signature verification, signed `POST /api/payments/webhook`, and `POST /api/payments/orders/{orderId}/reconcile`).
- **`assessment` & `progress`**: Auto-graded MCQ quizzes, lesson progress tracking, course completion detection, and OpenPDF + ZXing QR PDF certificates (`LMS-XXXXXXXX`) stored in RustFS/S3.
- **`review` & `search`**: Enrollment-gated reviews, course rating aggregation, admin moderation delete, and filtered Elasticsearch search + admin reindex.
- **`admin`**: Platform KPI analytics (`/api/admin/analytics`), filtered user directory, enable/disable moderation with self-lockout guard + refresh token revocation, and persistent `admin_audit_logs`.

---

## Local Infrastructure Stack

All supporting services run via [docker-compose.yml](docker-compose.yml) with pinned image versions bound to `127.0.0.1`:

| Service | Image | Port(s) | Purpose |
|---|---|---|---|
| PostgreSQL | `postgres:16` | `5433` | Primary relational database + Flyway (`V1`–`V16`) |
| RustFS | `rustfs/rustfs:1.0.7` | `9000` (API), `9001` (Console) | Free S3-compatible object storage |
| Elasticsearch | `elasticsearch:8.13.0` | `9200` | Full-text course catalog search |
| Apache Kafka | `apache/kafka:3.9.0` | `9092` | Async video transcoding events (KRaft mode) |
| Mailpit | `axllent/mailpit:v1.34.1` | `1025` (SMTP), `8025` (UI) | Local email capture inbox |

---

## Quick Start (Local Development)

### Prerequisites
- **Java 21 (JDK)**
- **Docker Desktop**
- **FFmpeg** on system `PATH` (for live HLS video transcoding when uploading lesson videos)

### 1. Configure Environment Variables
Copy `.env.example` to `.env` and fill in required values:

```bash
cp .env.example .env
```

Generate a Base64-encoded 48-byte `JWT_SECRET_KEY`:
```powershell
# PowerShell
[Convert]::ToBase64String([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
```
```bash
# macOS / Linux / Git Bash
openssl rand -base64 48
```

Set at least these variables in `.env`:
- `DB_PASSWORD`
- `JWT_SECRET_KEY`
- `ADMIN_EMAIL` & `ADMIN_PASSWORD` (at least 12 characters; bootstrapped once on startup)
- `AWS_S3_ACCESS_KEY` & `AWS_S3_SECRET_KEY` (used by both RustFS and Spring S3 client)
- Optional: `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET` (for paid checkout & webhook verification)

### 2. Start Docker Dependencies & Run Application

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

- Swagger UI (`dev` profile): http://localhost:8080/swagger-ui/index.html
- RustFS Console: http://localhost:9001
- Mailpit Inbox: http://localhost:8025
- Health Check: http://localhost:8080/actuator/health

### Container Build (Production Profile Default)
The multi-stage [Dockerfile](Dockerfile) compiles the JAR, bundles JRE 21 + `ffmpeg` + `curl`, runs as non-root user `lms`, sets `SPRING_PROFILES_ACTIVE=prod` (which disables Swagger UI and enables `forward-headers-strategy: framework`, `open-in-view: false`, and strict `/actuator/health`), and defines a container `HEALTHCHECK`:

```bash
docker build -t lms-backend:local .
```

---

## Key Runtime Flows

### Authentication & Rate Limiting
1. `AuthRateLimitFilter` enforces fixed-window limits on `/api/auth/login`, `/api/auth/register`, `/api/auth/forgot-password`, and `/api/auth/reset-password` per IP and per normalized email. `X-Forwarded-For` is ignored unless `AUTH_RATE_LIMIT_TRUST_FORWARDED_HEADERS=true`.
2. `/api/auth/login` issues a short-lived JWT access token (`15m`) and an opaque hashed refresh token (`7d`).
3. Refreshing rotates tokens atomically; presenting an already-revoked refresh token revokes the user's entire active token family.

### Paid Enrollment, Webhooks & Reconciliation
1. `POST /api/payments/create-order` reuses an existing `PENDING` order for the same amount/currency or creates a Razorpay order.
2. `POST /api/payments/verify` checks caller ownership, verifies HMAC-SHA256 in constant time, is idempotent on `SUCCESS`, and uses `noRollbackFor = BusinessValidationException.class` so invalid attempts persist `FAILED` rather than rolling back.
3. `POST /api/payments/webhook` validates `X-Razorpay-Signature` and payment amount for `payment.captured` and `payment.failed` events.
4. `POST /api/payments/orders/{orderId}/reconcile` queries Razorpay Orders API to recover interrupted checkouts.

### HLS Video Upload & Streaming
1. Uploads verify declared MIME + magic bytes (`FileSignatureValidator`), upload to RustFS **outside** any DB transaction, commit lesson status (`PROCESSING`) in a short transaction (cleaning up S3 if DB persistence fails), and publish a post-commit Kafka event.
2. `VideoTranscodingConsumer` guards against duplicate delivery (`READY` + `.m3u8`), transcodes via `FFmpeg` (`15m` process timeout, Kafka `max.poll.interval.ms: 1200000`), uploads HLS master/variant playlists + `.ts` segments, and marks `READY` (or `FAILED` + DLT event).
3. Enrolled learners request `/api/media/lessons/{id}/stream-token` and play `/api/media/lessons/{id}/hls/master.m3u8?token=...`. Master and variant playlists are rewritten on the fly with user-bound tokens and 120-minute presigned `.ts` URLs (`AWS_S3_VIDEO_SEGMENT_EXPIRY_MINUTES`).

---

## Testing & Verification

### Automated Test Suite
```powershell
.\mvnw.cmd test
```
- **Unit & Integration Suite (`test` profile)**: H2 (`MODE=PostgreSQL`) + Flyway migrations + mocked S3/Kafka/Elasticsearch/Razorpay gateway (`MockMvc` end-to-end tests across all modules).
- **PostgreSQL Testcontainers Suite (`PostgresFlywayAndConcurrencyIntegrationTest`)**: Runs Flyway `V1`–`V16` migrations, analytics queries, and multi-threaded enrollment uniqueness concurrency checks against a real `postgres:16` Docker container (automatically skipped if Docker is unavailable).

### Postman Collections
Step-by-step Postman Runner collections live under [postman/](postman/):
- `00-foundation-smoke.postman_collection.json` through `10a-security-media-payment-hardening.postman_collection.json`
- Before running, set collection variable `adminPassword` to your `.env` `ADMIN_PASSWORD` and save.

---

## Known Limitations
1. **Single-instance rate-limit store**: `AuthRateLimitFilter` uses an in-memory `ConcurrentHashMap`. Multi-instance horizontal scaling would require backing counters with Redis.
2. **Kafka transcoding throughput**: `VideoTranscodingConsumer` processes one video per consumer thread (`concurrency: 1`, `max.poll.records: 1`) with an increased poll interval (`20m`). Production-scale media pipelines should decouple transcoding jobs onto a dedicated media worker pool or cloud transcoding service.
3. **Payment refunds & live webhook exposure**: Refund/dispute handling is not implemented, and live Razorpay webhooks require a public HTTPS endpoint mapped to `POST /api/payments/webhook` with `RAZORPAY_WEBHOOK_SECRET` configured.
4. **Live integration dependencies**: While PostgreSQL migrations and constraints are tested against real Postgres 16 via Testcontainers, S3, Kafka, Elasticsearch, and Razorpay external calls are mocked in JUnit and verified live via the Postman suites.
