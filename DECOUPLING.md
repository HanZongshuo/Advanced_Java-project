# Parking decoupling

Based on upstream `main` commit `d5f60627863db9862da47ee941a0a6c5fb86c48c`. The refactor uses plain Java, JDBC and the existing JavaFX UI. It introduces no framework, schema migration, tariff change or violation-amount change.

## Application, storage and simulation

| Component | Responsibility |
| --- | --- |
| `model.AllocationRequest` | Neutral driver, dimensions, destination and parking preferences; generated arrival delays are excluded. |
| `application.EntryRequestResolver` | Resolve observed plate/destination through the storage port. |
| `application.SpotAllocator` | Choose eligible capacity using existing size, subscription, accessibility, closure and scoring rules. |
| `application.ParkingEntryService` | Entry validation, bay reservation, gate crossing and reservation completion. |
| `application.ParkingLifecycleService` | Observed arrival/departure, parking state, invoice issuance and exit permission. |
| `application.MaintenanceReroutingService` | Decide whether a failed assignment needs replacement; select/reserve replacement or retain safe waiting. |
| `application.ParkingEnforcementService` | Violation operations through the storage port. |
| `application.ZoneOccupancyAlerts` | Rising-edge warning/rearming decisions. This class was referenced but missing upstream. |
| `application.port.ParkingStore` | Named storage operations and a transaction-bound factory; no SQL statements. |
| `persistence.JdbcParkingStore` | Existing driver/flight queries, sessions, space updates, reservation completion, violations, maintenance audit and warning persistence. |
| `simulation.ArrivalSimulator` / `ArrivalPlan` | Reproducible request generation and simulation-only timing. |
| `simulation.ParkingLifecycleSimulator` | Choose driver scenarios, obtain observations, schedule subsequent events and call business services. |
| `simulation.MaintenanceRerouting` | Event adapter: obtain reservation/closure snapshots, call the rerouting service and defer movement/check events. |
| `simulation.SimulationRunner` | Due-event ordering, transaction/checkpoint control and run clock. |
| `bootstrap` | Device, payment, maintenance and clock selection. |

The `application` classes have no dependency on the simulation Java package, JavaFX or concrete persistence implementations. They contain no SQL statements or table names. `ParkingStore.Factory` is injected at composition points. The factory retains the caller's JDBC `Connection` as the transaction context; this refactor does not replace the existing transaction model.

`ParkingPortTest` runs real admission/allocation and maintenance-rerouting rules against an in-memory port without a JDBC connection. It checks closed lanes, held reservations, retained waiting assignments, replacement reservation and maintenance audit agreement.

A real JDBC caller must serialize the relevant airport run, use an explicit transaction, and commit/roll back the whole operation. The simulator provides that boundary. The JDBC store joins that connection and does not open or commit a second transaction. Parking remains billed from actual bay arrival to actual bay departure, excluding gate travel.

## Outcome-free business APIs

| Core API | Input |
| --- | --- |
| `PaymentGateway.Request` | Idempotency key, amount, currency and payment method |
| `SettlementService.payDigital` | Key, session, expected balance and method |
| `SettlementService.debitSubscription` | Key, session and expected balance |
| `SettlementService.debitMonth` | Key, customer, month and currency |
| `DeviceGateway.Request` | Operation ID, bay and component |
| `MaintenanceService.test` | Key, bay, revision, component and repair flag |
| `AutomaticPolicy` | Subscription retry duration, monthly retry duration and failure limit |

Approve/decline/error and pass/fail are provider results, not core request parameters. `simulation.demo` owns `PaymentOutcome`, `DeviceOutcome`, fixed-outcome simulated gateways, `AutomaticDemoPolicy` and the demo controllers used by the classroom UI/tests.

Demo controllers select an immutable per-operation adapter before invoking the core API. They do not switch shared global settings. `AutomaticPaymentProvider` is an optional transaction-scoped adapter capability: the simulated provider reads its scenario settings, whereas an ordinary external `PaymentGateway` supplies its actual response. The automatic collection service does not import or interpret demo outcome types.

The payment window disables manual demo selectors for a non-simulated provider and hides automatic bank-scenario controls. This preserves the English classroom controls while allowing a different provider implementation.

Previously saved payment/self-test operation hashes included a demonstration selection. `LegacyDemoFingerprints` accepts the corresponding legacy hash for the same business payload, retaining replay compatibility. Changed amount/method/component still fails. Retrying the same request ID returns its original result; an actual new payment attempt uses a new ID.

## Runtime selection and changed callers

`RuntimeProfile` holds one application's entry gate, bay device, exit gate, payment gateway, maintenance gateway and clock factory. Playback and the UI share the selected adapters. Implement `RuntimeProvider` with a public no-argument constructor and return a profile, then select it in JVM options:

```text
-Dparking.runtimeProvider=your.package.CustomRuntimeProvider
```

The fourth `MysqlAirportRepository` constructor parameter accepts a `RuntimeProfile`. `SimulationRunner` also takes the payment gateway. Core parking service constructors require a `ParkingStore.Factory`; MySQL composition points use `JdbcParkingStore::new`. Gate/automatic collection methods receive the selected payment provider explicitly.

For the default classroom profile:

```text
-Dparking.clock=simulation
-Dparking.clock=real
```

`simulation` applies the selected UI speed; `real` advances one second per elapsed second and ignores the speed selector. Both use a monotonic source, retain fractional seconds and reset the sampling baseline on resume. The default profile still supplies simulated devices in either mode.

The old `PaymentGateway.simulated()` and `DeviceGateway.simulated()` factories have moved to concrete classes in `simulation.demo`. UI/tests that intentionally select outcomes use the explicit demo controllers. Existing core consumers are updated to the new signatures.

## Verification and D-drive output

```bat
decoupling-test.cmd
decoupling-test.cmd -Integration -TargetRoot D:\javacode\javahomework\parking-decoupling-checks-20261212\target
```

The first command compiles all production and test Java sources and runs seven non-database suites: fee calculation, statistics calculation, allocation, clock, runtime provider, in-memory parking storage/rerouting, and compiled architecture boundaries. The integration option runs ten additional MySQL suites: airport exit, maintenance, security, accessibility, automatic collection, statistics, direct service calls/custom adapters, settlement commands, settlement records and invoice/crash recovery.

`ArchitectureBoundaryTest` checks compiled class dependencies and core method signatures, including fully qualified implementation references that import-only checks miss. Payment and maintenance integration tests include original receipt replay, changed-payload rejection and actual-provider responses without a simulation input.

Set `SETTLEMENT_JDBC_JAR`, `SETTLEMENT_MYSQL_HOME` and `SETTLEMENT_JAVAFX_LIB` when dependencies are outside the default locations. JDK 21+ with `java` and `javac` on PATH is required. `-TargetRoot` (or `PARKING_TEST_TARGET`) relocates compiled files, logs and all owned test databases together; its final directory must be named `target` for the test ownership guards. The default remains the repository's `target` directory.

Tests use loopback ports 33318–33320 and owned `integration-it`, `settlement-it` and `mysql-billing-it` data directories. Ownership is checked before use/shutdown. Servers are stopped after each suite group, including on failure. Historical test data is retained under the chosen D-drive output root. Maintenance fixture cleanup uses one connection and a batch instead of roughly 10,000 short-lived connections.

## Local verification, 2026-12-12

All 17 suite logs end in PASS after full compilation. Results include 1,020 fee checks, 28 statistics-calculation assertions, 8 in-memory storage/rerouting assertions, 17 compiled architecture classes plus core method signatures, and ten MySQL suites. MySQL results include airport exit (10 scenarios), maintenance (13), security (17), accessibility (20), automatic collection (17), statistics (5), independent core/custom adapters (11 assertions), settlement commands (19), settlement records (9) and billing/crash recovery (10). Billing regression processed 1,000 events and another 200 after reopening the run. Its arrival-1 ETA fixture now starts a new run so retained test databases can be reused.

Logs and retained test data are under `D:\javacode\javahomework\parking-decoupling-checks-20261212\target`. The test databases were shut down after verification; no test database was regenerated on C:.

## Scope

The identified remaining parking-core SQL, maintenance/reservation business logic and outcome-parameter boundaries are now separated. Existing fee rules, statuses, fines, retries and monthly accounting are preserved. The UI still uses the repository facade for simulation queries.

The project remains a JDBC application: existing billing, settlement, security and maintenance modules keep their established transaction/query internals. This change extracts the parking application layer's storage operations; it is not a rewrite of every existing repository or transaction API.

No real bank or physical hardware has been connected. A real adapter must provide external idempotency and reconciliation; SQL rollback cannot reverse a physical barrier movement or an external bank charge.
