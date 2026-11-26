# Daybook

Daybook is a double-entry ledger service written in Java 21 with Spring Boot and PostgreSQL. It
holds accounts and their balances, and records every movement of money as a transfer made of two or
more journal lines that sum to zero. The journal is append-only: a posted transfer is corrected by
posting its reversal, never by editing it.

The service is small on purpose. Its value is in the rules it keeps, where it keeps them, and the
tests that try to break them.

## Contents

- [Running it](#running-it)
- [Domain invariants](#domain-invariants)
- [Concurrency](#concurrency)
- [Isolation level](#isolation-level)
- [API](#api)
- [Tests](#tests)
- [Benchmarks](#benchmarks)
- [Build and dependencies](#build-and-dependencies)
- [Choices that differ from the usual setup](#choices-that-differ-from-the-usual-setup)
- [What this does not establish](#what-this-does-not-establish)

## Running it

Requires Java 21 and Docker. The build tool is Maven, through the included wrapper.

```sh
docker compose up -d            # PostgreSQL 18 on localhost:5432
./mvnw spring-boot:run          # service on localhost:8080; Flyway migrates on startup
```

```sh
# Open two accounts
curl -s -XPOST localhost:8080/accounts -H 'Content-Type: application/json' \
  -d '{"currency":"USD","type":"ASSET","name":"cash"}'
curl -s -XPOST localhost:8080/accounts -H 'Content-Type: application/json' \
  -d '{"currency":"USD","type":"LIABILITY","name":"customer deposits"}'

# A customer deposits $25.00: debit cash, credit the deposit liability
curl -s -XPOST localhost:8080/transfers -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 7d1f0c2e-5b7a-4d0c-9a1e-0d4f3b2a9c11' \
  -d '{"currency":"USD","description":"deposit","legs":[
        {"accountId":"<cash id>","side":"DEBIT","amount":2500},
        {"accountId":"<deposits id>","side":"CREDIT","amount":2500}]}'
```

The OpenAPI document is served at `/v3/api-docs` with a UI at `/swagger-ui.html`. A copy is committed
at [`docs/openapi.json`](docs/openapi.json), and a test fails if the copy and the running service
disagree.

## Domain invariants

Each rule is enforced twice: once in Java, before anything is written, and once in PostgreSQL, so it
also holds for a client that writes SQL directly.

| Rule | In the service | In the database |
|---|---|---|
| Every transfer has at least 2 lines and its lines sum to 0 | `Posting.post` rejects with 422 | Deferred constraint trigger checked at `COMMIT` (`V2`) |
| Amounts are integers in minor units | `long` everywhere; JSON parser rejects non-integers | `bigint` columns |
| A line is never zero, and never `Long.MIN_VALUE` | Leg amounts must be positive | `CHECK` on `journal_line.amount` |
| No mixed currencies | Every account must match the transfer's currency | Composite foreign keys on `(id, currency)` |
| The journal is append-only | No update or delete code path; entities are `@Immutable` | App role has `SELECT`, `INSERT` only; triggers reject `UPDATE`, `DELETE`, `TRUNCATE` for the owner too |
| A transfer is reversed at most once | Checked after the account locks are held | `UNIQUE (reverses_id)` |
| Materialized balance equals the sum of the account's lines | Only `Posting` moves a balance, under a row lock | App role may update `account.balance` and no other column; `/health/invariants` re-derives it |

**Double entry.** Lines are inserted one statement at a time, so a per-statement check would fire
between the first and second line. The check is a `CONSTRAINT TRIGGER ... DEFERRABLE INITIALLY
DEFERRED`, which runs at commit. `SET CONSTRAINTS ALL IMMEDIATE` makes it run earlier, which only
makes it stricter. A transfer header with no lines is caught by a second deferred trigger on
`transfer`.

**Signs.** A line's stored amount is signed: debits positive, credits negative. An account's stored
balance is the plain sum of its lines, so the stored balances in one currency always sum to zero. The
API shows the normal-side balance instead: positive when an asset or expense account holds a debit
balance, or a liability, equity or revenue account holds a credit balance.

**Range and overflow.** Amounts and balances are signed 64-bit integers. The largest amount is
9,223,372,036,854,775,807 minor units, which is $92,233,720,368,547,758.07 for USD. Every sum goes
through `Math.addExact`. A transfer whose debit total or credit total overflows is rejected with
`422 amount-overflow`. A transfer that would take any balance outside ±(2⁶³−1) is rejected with
`422 balance-overflow`. In both cases nothing is written and no balance changes: `Posting` computes
every new balance before it changes any of them. `Long.MIN_VALUE` is excluded as a balance so the
normal-side figure, a negation, always fits. In JSON an amount above 2⁵³−1
(9,007,199,254,740,991 minor units) loses precision in JavaScript clients, which parse numbers as
doubles; the service itself is exact over the full range.

**Idempotency.** `POST /transfers` requires an `Idempotency-Key` header. The key is stored with the
transfer id and a SHA-256 fingerprint of the parsed request, in the same transaction as the transfer.
A key therefore exists if and only if its transfer committed.

- Same key, same request: `201` with the original transfer and `Idempotent-Replayed: true`. Nothing new is posted.
- Same key, different request: `409`.
- A request rejected with 4xx or 5xx does not consume its key, so the client can fix the request and retry.

The fingerprint is taken over the parsed request, so whitespace and JSON field order do not make two
requests different. Leg order does.

**Corrections.** `POST /transfers/{id}/reversal` posts a new transfer with every side flipped and
`reversesId` set. The original is never modified.

## Concurrency

**Approach: pessimistic row locks with a fixed lock order.** A transfer locks every account it
touches before reading any balance:

```sql
select ... from account where id in (...) order by id for no key update
```

**Lock ordering rule:** a transaction locks all of its accounts in one statement, in ascending
PostgreSQL `uuid` order. No code path locks an account any other way, so no two transactions can each
hold a lock the other is waiting for. The order is set by `ORDER BY` in SQL, not in Java.
`java.util.UUID.compareTo` compares signed 64-bit halves, while PostgreSQL compares uuids byte by
byte, so sorting in Java would produce a different order from the one the database uses.

`FOR NO KEY UPDATE`, which Hibernate emits for `PESSIMISTIC_WRITE` on PostgreSQL, blocks other writers
of the row. It does not block the `FOR KEY SHARE` lock that the foreign-key check takes when a journal
line referencing the account is inserted.

The idempotency key is claimed before any account is locked. A request that waits on another
request's key holds no account locks, so key waits and row locks cannot form a cycle either.

One transfer is one transaction:

1. `INSERT` the idempotency key `ON CONFLICT DO NOTHING`.
2. Lock the accounts in order.
3. Validate and apply the transfer in memory (`Posting`).
4. `INSERT` the transfer and its lines; `UPDATE` each locked balance.
5. `COMMIT`. The deferred trigger re-checks that the lines balance.

**Why not optimistic locking.** With a version column, each transfer reads its accounts without
locking, then updates `where id = ? and version = ?` and retries the whole transaction if any update
matches no row. That costs nothing when transfers rarely share an account. Ledgers usually have
accounts that almost every transfer shares: a settlement account, a fee revenue account, an
omnibus account. On such an account, only one of N concurrent transactions can win each round. The
others roll back their journal inserts and start again, so the work grows with contention. A bounded
retry limit then turns contention into client-visible failures exactly when load is highest, and
every retry must also re-run the idempotency claim. Row locks queue those transactions instead: each
waits once, and the database does no wasted work. Their cost is that a transaction holds its locks
until commit, so the hot account becomes a serial section. The hot-account benchmark below puts a
number on that: 526.5 transfers/s, or 1.9 ms of lock hold per transfer on this machine. The optimistic
variant was not built or measured; the comparison above is reasoning, not a result.

A transfer waits at most 5 seconds for a lock (`lock_timeout`). It then fails with
`503 Retry-After: 1` and nothing is posted, so retrying with the same key is safe.

## Isolation level

The service runs at **READ COMMITTED**, PostgreSQL's default, set explicitly on the connection pool.
Each statement sees data committed before that statement began.

What READ COMMITTED still allows, and what that means here:

- **Lost update.** Two transactions read the same balance and both write `balance + x`. This is
  prevented on the write path, because balances are read only under the row lock. Any new code that
  reads a balance and writes it without the lock would reintroduce it.
- **Non-repeatable reads and phantoms.** Two statements in one request can see different data. This
  is visible to clients: a `GET /accounts/{id}` and a following `GET /accounts/{id}/entries` can
  disagree if a transfer commits in between. Each response is consistent on its own.
- **Read skew.** A report built from several queries can mix states from before and after a commit.
  `/health/invariants` avoids this by running its queries in one read-only `REPEATABLE READ`
  transaction, so all of them read one snapshot. Without that, a transfer committing between the
  totals query and the per-account query would be reported as a false mismatch.
- **Write skew.** Two transactions each check a condition over rows the other one writes. No rule in
  this ledger spans accounts that a transfer does not lock, so this case does not come up today. An
  overdraft limit shared across several accounts would be such a rule.

The idempotency claim depends on READ COMMITTED. When `INSERT ... ON CONFLICT DO NOTHING` waits for
another transaction holding the same key and that transaction commits, the `SELECT` that follows sees
the committed row, because it takes a new snapshot. Under `REPEATABLE READ` the `INSERT` would instead
fail with a serialization error, and every waiting request would need a retry loop.

`SERIALIZABLE` would remove all of the above without locks. Contended transactions would then fail
at commit and need retrying, which is the optimistic cost described earlier.

## API

| Method and path | Success | Notes |
|---|---|---|
| `POST /accounts` | `201` + `Location` | `currency` (ISO 4217), `type` (ASSET, LIABILITY, EQUITY, REVENUE, EXPENSE), optional `name` |
| `GET /accounts/{id}` | `200` | Includes the normal-side balance |
| `GET /accounts/{id}/entries?after=&limit=` | `200` | Keyset pagination, oldest first; `limit` 1–500, default 50; `next` is the next page's path or `null` |
| `POST /transfers` | `201` + `Location` | Requires `Idempotency-Key`; 2–100 legs |
| `GET /transfers/{id}` | `200` | Transfer with its lines |
| `POST /transfers/{id}/reversal` | `201` + `Location` | Requires `Idempotency-Key` |
| `GET /health` | `200` / `503` | Database answers `select 1` |
| `GET /health/invariants` | `200` / `503` | Full re-derivation; `503` lists the violations |

Errors are RFC 7807 problem details (`application/problem+json`). Stack traces and exception names
never reach the client.

| Status | Meaning |
|---|---|
| `400` | Malformed request: bad JSON, wrong types, a non-integer amount, a failed field constraint, a missing or malformed `Idempotency-Key`, an unknown field |
| `404` | The account or transfer in the path does not exist |
| `409` | Idempotency key reused with a different request |
| `422` | Well-formed but breaks a ledger rule; `type` names the rule, e.g. `urn:daybook:problem:currency-mismatch` |
| `503` | Lock timeout or other transient database failure; nothing was posted |

```json
{
  "type": "urn:daybook:problem:unbalanced",
  "title": "Debits and credits must be equal.",
  "status": 422,
  "detail": "Debits total 100 but credits total 99 (minor units).",
  "instance": "/transfers",
  "rule": "UNBALANCED"
}
```

Amounts must be JSON integers. `12.5`, `1e3`, `"100"` and `9223372036854775808` are all rejected
with `400`. None is rounded, coerced or wrapped.

**Entries pagination.** Line ids come from an identity column, so each is drawn when its row is
inserted. A transfer inserts its lines while holding the locks on their accounts. For any one
account, line ids therefore increase in commit order, and paging with `after=<last lineId>` cannot
skip a line that commits while a client is paging.

## Tests

```sh
./mvnw verify                                   # everything
./mvnw test                                     # unit tests only
./mvnw verify -DskipUTs -Dit.excludedGroups=invariants   # integration tests
./mvnw verify -DskipUTs -Dit.groups=invariants           # invariant and concurrency suite
```

Integration tests run against PostgreSQL 18 in Docker via Testcontainers, never H2. They connect as
the same restricted `daybook_app` role the service uses in production, so a permission error in the
tests is a permission error in the code.

| Suite | What it checks | Size |
|---|---|---|
| `PostingTest`, `ValueTypesTest` | Every ledger rule, overflow at `Long.MAX_VALUE`, atomic rejection, UUIDv7 ids | 21 tests |
| `PostingProperties` (jqwik) | Reversal restores every balance; the order of transfers does not change final balances; money is conserved; a rejected request leaves every balance unchanged, including at the edges of the `long` range | 4 properties, 5,000 generated cases |
| `SchemaIT` | Raw SQL that bypasses the service: unbalanced, one-line and mixed-currency transfers fail at commit; update, delete and truncate are refused for both the app role and the owner | 7 tests |
| `InvariantIT` | 5,000 random operations over 40 accounts in USD and EUR: multi-leg transfers, reversals (about 5%), rule-breaking requests (about 5%). Then global debits = credits, and every balance equals the journal sum and an independent in-memory model | 1 test, about 17 s |
| `ConcurrencyIT` | 16 threads × 250 transfers on 4, 5 or 8 accounts: random pairs, one hot account on every transfer, three-leg transfers with legs in random order. 5 repetitions each, 60,000 transfers in total. Asserts zero failures (no deadlock, no lock timeout); every balance equals the sum of the transfers that reported success; the journal holds exactly those transfers, once each | 15 runs, about 140 s |
| `IdempotencyIT` | Replay and conflict semantics; 16 threads sending the same key at once (20 repetitions), with the same body (all get one transfer, posted once) and with 16 different bodies (one `201`, fifteen `409`, one amount moves) | 43 tests |
| `FailureInjectionIT` | `pg_terminate_backend` on the service's session at two points: after every write with only `COMMIT` left, and while waiting for an account lock with the idempotency key already written. A separate session sees no key, transfer, line or balance change. The pool recovers and the same key posts | 2 tests |
| `AuditDetectsCorruptionIT` | Changes a balance directly as the owner and checks that `/health/invariants` returns `503` naming that account | 1 test |
| `ApiIT`, `OpenApiSpecIT` | Status codes, `Location`, problem bodies, pagination, the committed OpenAPI document | 9 tests |

Totals: 25 unit tests and 78 integration tests.

**Coverage (JaCoCo, unit and integration tests combined): 94.7% of lines (466 of 492), 92.2% of
branches (83 of 90).** There is no threshold. The uncovered lines are the `500` and `503` handlers in
`ProblemHandler`, the database-down branch of `/health`, the unbalanced-transfer branch of the audit
(reaching it means disabling the database triggers), two branches that only fire on impossible states
(SHA-256 missing; an idempotency key with no transfer), and `main`. JaCoCo measures Java only. The
triggers and constraints are exercised by `SchemaIT` but do not show up in these figures.

## Benchmarks

`bench/run.sh` starts a fresh PostgreSQL and service, then runs `bench/LoadGen.java`: a closed-loop
HTTP client with N worker threads, each sending `POST /transfers` with a fresh `Idempotency-Key`,
waiting for the response, and sending the next. Every run is 10 s of warm-up, discarded, then a 60 s
measured window. Latency is client-side, from send to full response, including the loopback HTTP
round trip. Percentiles are exact nearest-rank values over every sample. Each transfer has 2 legs
and a random amount. `/health/invariants` was checked after every run and held each time.

**Measured on an Apple M2 laptop (4 performance + 4 efficiency cores, 8 GB RAM, macOS 27.0.1)
running on battery, with no core isolation and other desktop processes running (load average about 3
before the first run). The service JVM (Oracle JDK 21.0.2, default G1 heap) and the load generator
shared the host's cores. PostgreSQL 18 ran in a Colima Linux VM with 4 vCPUs and 4 GB on the same
machine.** Each scenario was run once. These numbers show how the design behaves; they are not
capacity figures for any server.

| Scenario | Clients | Completed | Transfers/s | p50 ms | p95 ms | p99 ms | p99.9 ms | max ms | Errors |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Random pairs, 1,000 accounts | 1 | 24,720 | 412.0 | 2.31 | 2.93 | 3.89 | 12.34 | 43.01 | 0 |
| Random pairs, 1,000 accounts | 4 | 72,777 | 1,213.0 | 3.12 | 4.31 | 5.76 | 15.67 | 58.19 | 0 |
| Random pairs, 1,000 accounts | 16 | 115,902 | 1,931.7 | 7.68 | 12.29 | 17.37 | 41.98 | 134.46 | 0 |
| Random pairs, 1,000 accounts | 64 | 108,500 | 1,808.3 | 33.21 | 54.45 | 76.05 | 143.35 | 234.14 | 0 |
| One hot account in every transfer, 101 accounts | 16 | 31,590 | 526.5 | 29.18 | 36.37 | 50.35 | 87.81 | 115.93 | 0 |

Raw output is in [`bench/results/`](bench/results).

What the numbers show:

- **One client, 2.31 ms p50.** A transfer is seven statements and a `COMMIT`: claim the key, lock
  the accounts, insert the transfer, insert two lines, update two balances. Each is a round trip into
  the VM. Batching the inserts or moving the posting into one server-side function would cut the
  round trips. Neither was tried.
- **Throughput stops rising at 16 clients.** The connection pool has 16 connections. At 64 clients,
  48 requests at a time wait for a connection: throughput falls slightly, from 1,931.7 to 1,808.3
  transfers/s, and p50 rises from 7.68 to 33.21 ms. Little's law gives 64 / 1,808.3 = 35.4 ms mean
  latency, which agrees with the measured percentiles. The limit at this point is the pool and the
  shared CPU, not lock contention: 1,000 accounts make two transfers sharing an account rare.
- **A hot account caps throughput at the rate one row lock can be passed along.** When every transfer
  touches one account, 526.5 transfers/s means each holds that lock for about 1.9 ms (1 / 526.5 s),
  from lock acquisition to commit. More cores do not raise this ceiling. Shorter lock holds would,
  and so would splitting the hot account into several sub-accounts. Neither is implemented.
- Closed-loop generators understate tail latency. When the server stalls, the workers stop sending,
  so the stall is counted once instead of for every request that would have arrived during it.

## Build and dependencies

Maven, through the wrapper (`./mvnw`). Every dependency, and why it is there:

| Dependency | Why |
|---|---|
| `spring-boot-starter-webmvc` | HTTP server, JSON, RFC 7807 `ProblemDetail` |
| `spring-boot-starter-data-jpa` | Hibernate entities and repositories; `@Lock` for the row locks; `JdbcClient` for the two queries JPA cannot express (`ON CONFLICT`, the audit) |
| `spring-boot-starter-validation` | Bean Validation on request bodies and query parameters |
| `spring-boot-starter-flyway`, `flyway-database-postgresql` | Numbered schema migrations; Flyway 10+ ships PostgreSQL support as a separate module |
| `postgresql` | JDBC driver |
| `springdoc-openapi-starter-webmvc-ui` | Generates the OpenAPI document from the controllers |
| `spring-boot-starter-test` (test) | JUnit Jupiter, AssertJ |
| `testcontainers-postgresql` (test) | A real PostgreSQL 18 per test run |
| `jqwik` (test) | Property-based tests with shrinking to a minimal failing case |

Build plugins: JaCoCo (coverage), Spotless with google-java-format (formatting; fails the build on
any difference), SpotBugs at maximum effort and lowest threshold (fails the build on any finding;
one documented exclusion in [`spotbugs-exclude.xml`](spotbugs-exclude.xml)). No Lombok.

**CI** ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs four separate jobs: build and
unit tests; integration tests; static analysis; and the invariant and concurrency suite, selected by
the JUnit tag `invariants`. SonarCloud is not wired up. It needs a SonarCloud organization bound to
the GitHub account and a `SONAR_TOKEN` repository secret, which only the account owner can create.
SpotBugs and Spotless cover static analysis in the meantime.

### Layout

```
src/main/resources/db/migration/   V1–V5: schema, double-entry trigger, append-only triggers,
                                    idempotency keys, app role grants
src/main/java/.../domain/          Account, Transfer, JournalLine, Posting (all balance changes)
src/main/java/.../persistence/     Repositories, the locking query, IdempotencyKeys, LedgerAudit
src/main/java/.../service/         TransferService (transaction boundary), AccountService
src/main/java/.../web/             Controllers, DTOs, ProblemHandler, strict JSON settings
bench/                             Load generator, run script, results
docker/initdb/                     Creates the daybook_app login role for local runs and tests
```

## Choices that differ from the usual setup

- **Spring Boot 4.1, not 3.x.** Spring Boot 3.5, the last 3.x line, stopped receiving open-source
  support on 2026-06-30. Boot 4.1 is supported until 2027-07. The code differs from a Boot 3 project
  in Jackson 3 package names (`tools.jackson`) and a few starter names. It also brings JUnit Jupiter
  6, which keeps the JUnit 5 programming model.
- **Spring Data JPA where it fits, SQL where it does not.** Entities, the row-locking query and
  paging use JPA. The idempotency claim needs `INSERT ... ON CONFLICT DO NOTHING`, and the audit
  needs aggregates over the whole journal; both are plain SQL through `JdbcClient` on the same
  transaction.
- **No `BigDecimal`.** The API takes and returns integer minor units, as most payment APIs do.
  Parsing a decimal string would add a rounding decision at the boundary. A client sending `12.5`
  gets a `400`, not a rounded amount.
- **Two database roles.** Flyway migrates as the schema owner. The service runs as `daybook_app`,
  which can insert into the journal but not change it, and can update `account.balance` but no other
  column. Hibernate's `UPDATE` names only `balance`, because every other column is mapped
  `updatable = false`.
- **UUIDv7 ids.** They sort by creation time, so new primary keys go to the right edge of the B-tree
  index instead of to random pages. Lock ordering does not depend on this.

## What this does not establish

- **Single node.** One service instance against one PostgreSQL primary. No replicas, failover,
  sharding or partitioning were built or tested. Several service instances could share the
  database, since the service holds no state between requests, but that was not tested either. The
  database is the limit on throughput.
- **The hot-account ceiling is real and unsolved.** Every transfer touching one account is serialized
  on that row. Measured here at 526.5 transfers/s. Production ledgers handle this with sub-account
  splitting or batched posting; Daybook does neither.
- **Synthetic load on a laptop.** Two traffic shapes, one run each, 60 s windows, no repeated runs and
  so no variance, a closed-loop generator, battery power, no core isolation, and client, service and
  database on one machine. Real traffic and real servers would give different numbers.
- **Tests show absence of failures in the runs made, not correctness in general.** 60,000 concurrent
  transfers without a deadlock or lost update is evidence. It is not a proof. The concurrency tests
  were also never run against a version without lock ordering, so there is no negative control
  showing that they would catch the bug they target.
- **Failure injection is limited.** It covers the database ending the session before commit, at two
  points. It does not cover a network partition during `COMMIT`, where the client cannot know whether
  the transfer committed. Retrying with the same idempotency key is the intended recovery for that
  case, and the replay path is tested, but not under a real partition. Disk loss and PostgreSQL crash
  recovery are left to PostgreSQL's write-ahead log and were not tested.
- **Append-only is not tamper-proof.** A superuser or the table owner can disable or drop the
  triggers. The owner can change `account.balance` directly; `/health/invariants` detects that, and a
  test proves it does, but nothing prevents it. There is no hash chain or external anchoring that
  would make edits to history evident.
- **No authentication, authorization or tenancy.** Any client can read any account and post any
  transfer. Idempotency keys share one global namespace and are kept forever.
- **No real money and no regulatory compliance.** No KYC, no audit trail of who did what, no
  retention policy, nothing toward PCI DSS or SOX. Posting is immediate: no holds, pending states or
  authorizations, and no overdraft rule. Any account can go negative.
- **No currency conversion.** Each transfer is in one currency. A cross-currency movement would need
  two transfers and an FX account, which this service does not provide.
- **The audit is a full scan.** `/health/invariants` reads the whole journal. Its cost on a large
  journal was not measured.
- **Timestamps come from the service's clock**, not the database's, so `postedAt` across several
  service instances would depend on their clocks agreeing.

## License

MIT. See [LICENSE](LICENSE).
