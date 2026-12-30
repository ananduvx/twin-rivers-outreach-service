# Twin Rivers ingest-and-merge service

Java 17 / Spring Boot / PostgreSQL. Uses only synthetic assessment data.

## Run locally

Prerequisites: Docker and Docker Compose.

```bash
docker compose up --build
```

The service starts on `http://localhost:8080`. Load the supplied data once:

```bash
curl -X POST http://localhost:8080/api/v1/admin/ingest
```

Health: `GET /actuator/health`; readiness: `GET /ready`; status: `GET /admin/status`.

## APIs

- `GET /api/v1/members/{memberKey}`
- `GET /api/v1/members?careManager=Ito%20M.&riskTier=3`
- `GET /api/v1/worklists/{careManager}`
- `POST /api/v1/members/{memberKey}/outcomes` with `{"outcome":"reached","actor":"care-manager-id"}`
- `POST /api/v1/admin/ingest`

## Assumptions and data issues

- The five distinct pages contain 112 unique `member_key` values (25 + 25 + 25 + 25 + 12). Duplicate uploads of pages 1
  and 2 were byte-identical and are intentionally included once. The export contains 6 care managers, 3 deceased members
  and mixed opt-out representations.
- Snapshot members have no trustworthy `updated_at`; `last_contact_at` is the only timestamp available and is not a
  complete record version. The implementation uses it as a conservative timestamp marker; a production contract should
  add a source version or per-field event timestamps.
- Claims have no claim ID or status. The ingestion fingerprint uses member key, code, service date, received date and
  note. A reversal is inferred only if note contains `reversal`; actual production reversal semantics must be confirmed.
- The claims extract's `closes_gap` note closes matching CBP/COL-E gaps. Other codes are informational. The extract has
  no explicit claim ID or reversal indicator; the deterministic fingerprint is an assumption, and reversal handling
  requires a confirmed production status/code contract. Replayed claims reapply idempotent state transitions so a
  replayed snapshot cannot undo a known closure.
- `outreach_opt_out` values Y/yes/TRUE/1 are normalized to true; blank/N/no/0 are false. Deceased members are
  suppressed.
- Ambiguous identity matching is not performed automatically: source member keys are retained separately. A manual
  review workflow is a production follow-up.
- Tenant ID is included in every persisted entity and uniqueness key.

## Scaling architecture (<=300 words)

At 5M records per tenant, move file/API ingestion behind a durable queue (e.g. Kafka or a managed cloud queue). A poller
fetches pages while enforcing the upstream 3 requests/second limit and publishes validated envelopes with tenant, source
key, event time and payload checksum. Consumers process partitions keyed by tenant plus source member key, preserving
per-member ordering where possible. Use bounded concurrency and queue-depth-based backpressure so consumers slow down
before database saturation. Retry transient failures with exponential backoff and jitter; after a bounded retry count,
send malformed or repeatedly failing messages to a tenant-scoped DLQ with a reason code and replay tooling. Keep
ingestion idempotent with database unique constraints and upserts; persist a claim-event ledger before applying care-gap
transitions. PostgreSQL provides transactions, relational integrity, indexes and JSONB flexibility, but gives up some
horizontal write scalability and schema flexibility compared with a document store. Scale reads with indexes, read
replicas and caching only after measuring bottlenecks; partition large event/audit tables by tenant/time. Preserve event
timestamps in UTC and resolve field conflicts by event time, not arrival time.

## Cut list

No fuzzy identity resolution, manual review UI, external SMS integration, production authentication/authorization,
automated schema-v2 migration, advanced reversal model, or distributed queue in this time-boxed build.

## Tests

```bash
mvn test
```

IngestService.java Support both v1 and v2 records; implement timestamp precedence and merge logic.
2 Member.java Preserve existing golden-record fields and add/update consent and source timestamp fields if missing.
3 MemberRepository.java Normalize member IDs before lookup and prevent duplicate records.
4 MemberMapper.java Map v2 nested JSON fields to your existing member model. Create this class if you don't already have
one.
5 IngestController.java Accept mixed v1/v2 ingestion without changing existing endpoints.
6 WorklistService.java Ensure revoked/opted-out members are excluded from outreach.
7 MemberResponse.java Keep existing API response structure backward compatible.
Test classes to add or modify
Test class What to test
IngestServiceTest.java Timestamp precedence, mixed ingestion, idempotency.
MemberMapperTest.java V2 nested-field mapping.
ConsentOverrideTest.java Opt-out always wins.
ApiControllerTest.java Existing API response compatibility.
WorklistServiceTest.java Do-not-contact members excluded.
