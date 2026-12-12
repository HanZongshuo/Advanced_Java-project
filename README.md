# MIA Parking

Airport parking management and event-driven simulation project using Java 21, JavaFX and MySQL. The default airport, Meridian International Airport (MIA), contains four terminals and 10,000 parking spaces.

See [Parking decoupling](DECOUPLING.md) for the application/simulator boundaries, replaceable runtime configuration and regression test commands.

### 1. Setup

Requirements: JDK 21, Maven 3.x (or IntelliJ IDEA's bundled Maven), MySQL 8.4 and a graphical desktop environment.

```bash
git clone https://github.com/HanZongshuo/Advanced_Java-project.git
cd Advanced_Java-project
mysql -u root -p
```

Run the following commands at the `mysql>` prompt from the project directory. Replace the password placeholder before creating the account. If the account already exists, use its existing password.

```sql
CREATE DATABASE IF NOT EXISTS mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER IF NOT EXISTS 'mia_app'@'127.0.0.1' IDENTIFIED BY 'REPLACE_WITH_YOUR_PASSWORD';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON mia_parking.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON parking_simulation.* TO 'mia_app'@'127.0.0.1';
SOURCE src/main/resources/parking-users.sql
SOURCE src/main/resources/parking-flights.sql
GRANT SELECT ON parking_users.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT ON parking_flights.* TO 'mia_app'@'127.0.0.1';
```

Keep all four databases on the same MySQL instance. The seed scripts populate shared users, vehicles, subscriptions and flight templates. The application initializes the airport layout and simulation tables as needed.

Open `pom.xml` in IntelliJ IDEA, select JDK 21 and run `org.example.Main`. Leave **Program arguments** empty. In **Run → Edit Configurations**, set the environment variables:

| Variable | Value |
| --- | --- |
| `MIA_DB_USER` | `mia_app` |
| `MIA_DB_PASSWORD` | Your MySQL application password |
| `MIA_DB_URL` | Optional JDBC URL override |

If JavaFX has rendering problems, add `-Dprism.order=sw` to **VM options**. Do not commit your password.

Alternatively, in Bash or Zsh:

```bash
export MIA_DB_USER=mia_app
printf 'MySQL password: '
read -rs MIA_DB_PASSWORD
printf '\n'
export MIA_DB_PASSWORD
mvn clean javafx:run
```

For an existing database, if creating a new run fails because of the old unique `layout_run` index, check it as administrator:

```sql
SHOW INDEX FROM parking_simulation.sim_run WHERE Key_name='layout_run';
-- Run only if Non_unique = 0:
ALTER TABLE parking_simulation.sim_run
  DROP INDEX layout_run,
  ADD INDEX layout_run (layout_database, airport_id, run_id);
```

Airport connection settings are in [airports.properties](src/main/resources/airports.properties).

### 2. Using the dashboard

#### Overview

The top navigation has **Overview**, **Gate**, **Replay** and **Operations**. Use **Overview** to see the airport map, occupancy, departure counts and security alerts. Hover over a zone for vehicle and space counts. Hover over an alert for details or click it to open the reported bay or security case. Expand **Occupancy by category** or **Device and zone notices** for more information. Regional load includes parked, assigned and reserved spaces. At 80% load, the system records a warning for both the control center and mobile security. Open **Operations → Security → Zone alerts** and switch roles with **Act as** to see each inbox. An alert is recorded again after load drops below the threshold and crosses it again. At 90%, the allocator stops making new assignments in the region.

#### User settings

Open **Operations → User settings** to set arrival intervals, maximum concurrent vehicles, zone preferences, stay weights and anomaly probabilities. **Start new run** saves the settings and starts playback on **Overview**. Use **More → Save settings** to save a draft for later. Previous runs remain available in **Replay**.

#### Live / Replay

Use **Play**, **Pause** and **Speed** to control virtual time. **Step** appears when playback is paused. All event times use UTC. In **Replay**, select a previous run to inspect its history and use **Back 1 min** to rewind. Select **Overview** to return to the live view. Restarting the application can restore the latest persisted run.

#### Zone detail

Click a zone on the map, then choose a lane group to inspect its spaces. Hover over a space for vehicle and violation information, or click it to open the bay details.

| Colour | Meaning |
| --- | --- |
| Grey | Available |
| Flashing green | Assigned / approaching |
| Green | Correctly parked |
| Light blue | Reserved |
| Red | Unauthorized parking |
| Orange | Overstay |
| Black | Unavailable |

To close a lane temporarily, select an individual lane, expand **Lane access**, enter its reopening time, then click **Close lane**. Existing vehicles may continue their journeys.

#### Gate

Inspect planned arrivals for the next 5, 15 or 30 minutes. Select a plate to view the user, vehicle dimensions, flight and assigned or suggested bay. Before entry, the ETA uses the simulator’s travel model and the forecast bay and occupancy. After entry, it follows the scheduled parking event. The orange route represents driving and the green dashed route represents walking. The simulator supplies an originating or arriving flight number, a terminal, or an airline. Gate shows the input used to resolve the destination. Admitted vehicles record their entrance and crossing time. The exit records the observed gate and its passage time as well as the first arrival at the gate.

Switch to **Departures** to inspect exit activity. To collect payment, select a waiting vehicle and click **Open settlement**.

#### Bills

Invoices are generated when vehicles leave their spaces. In **Operations → Bills**, search by plate or invoice ID, select an invoice and click **Open payment / exit**.

In **Payment & gate**, select a digital method and `APPROVE`, then click **Pay digital balance**. Close the payment window and use **Play** or **Step** to process exit events. Paid invoices may leave the pending list; use **Settlement history** to inspect receipts. **Monthly ledger** and **Automatic collection** show staff accounts and collection tasks.

Subscription debits, staff monthly collection and digital payments are simulated. Unpaid required fees or fines prevent exit. Rates are configured in [billing-rates.properties](src/main/resources/billing-rates.properties). See [Automatic settlement](AUTOMATIC-SETTLEMENT.md).

#### Statistics

Select a run and zone, set the UTC date range (or use **Use run dates**), choose the occupancy and visit aggregation intervals, then generate the report. The tabs show occupancy history, daily/monthly terminal visits (including all-terminal totals) and average travel times. Visits count vehicles rather than passengers. Empty ranges may show zero or N/A. See [Statistics](STATISTICS.md).

#### Maintenance

Select a bay and camera or sensor, then use **Simulate fault** to create a fault. Use **Repair & self-test** to simulate repair; a failed test keeps the bay unavailable. After a successful test, use **Reopen bay** to restore allocation. See [Maintenance](MAINTENANCE.md).

#### Security and accessibility

In **Security**, choose the control centre or patrol identity using **Act as**. The control centre assigns cases; the assigned patrol starts handling and submits field feedback. The control centre reviews, closes or returns the case. Manual case handling is separate from simulated driver behaviour.

The accessibility section supports demo permits, field inspections and control-centre review. Confirmed unauthorized use produces a fine. See [Security operations](SECURITY-OPERATIONS.md) and [Accessibility](ACCESSIBILITY.md).

### 3. Simulation rules

| Violation | Fine (CNY) |
| --- | ---: |
| Wrong parking | 1,000 |
| Entry travel timeout | 30 |
| Exit travel timeout | 30 |
| Parking overstay | 500 |
| Confirmed unauthorized accessible parking | 2,000 |

Wrong parking requires an available alternative bay. The simulator records the violation and sends simulated security notifications. After 120 virtual seconds, approximately 80% of offending drivers cooperate and move to their assigned bay, waiving the wrong-parking fine. The remaining approximately 20% leave for the exit with the fine still payable. Their physical departure clears the bay and records sensor clearance in the case history. Patrol feedback and control-center review still complete the case. These are deterministic simulated behaviours, not fixed counts per run. Red bays show a potential fine; a cooperating vehicle should show `Wrong-parking fine: CNY 0.00 (Waived)` after relocation. Other fines are separate.

For a demonstration, set **Wrong parking** to 100%, other anomalies to 0%, set **Speed** to 5×, then click **Start new run**. A wrong-parking event takes about 24 real seconds to reach its scheduled response (120 virtual seconds). At 300× it takes only 0.4 seconds, so red bays may be difficult to observe. Pause to inspect them.

Entry and exit travel times use an estimated distance, congestion and seeded random variation. The baseline is `(30 + d / (15 / 3.6)) * (1 + 0.8 * r)` seconds, where `d` is the available walking distance in metres used as a driving-distance approximation, and `r` is overall occupancy from 0 to 1. Normal travel varies by ±10%; the timeout threshold is `1.5 * baseline + 60` seconds, rounded up. Configured delay anomalies are extended beyond the threshold.

Allocation considers user eligibility, vehicle size, facilities, distance and congestion. The updated allocator is intended to stop new allocations to a region at its admission limit, including reservation requests, and try eligible alternatives. Existing reservations remain recorded.

### 4. Other commands and notes

Use `--simulate=1000` in Program arguments to process up to 1,000 events without the dashboard; `--simulate` defaults to 200 events. Add airports through XML and [airports.properties](src/main/resources/airports.properties), using a separate layout database with the same permissions.

For `Access denied`, check the password and the account host `127.0.0.1`. For missing users or flights, rerun the seed scripts and check SELECT grants. On Windows, the repository includes `settlement-test.cmd`, `local-integration-test.cmd`, `automatic-settlement-test.cmd`, `maintenance-test.cmd`, `security-operations-test.cmd`, `accessibility-test.cmd` and `statistics-test.cmd`. Set `SETTLEMENT_MYSQL_HOME` to the MySQL 8.4 directory; `SETTLEMENT_JDBC_JAR` and `SETTLEMENT_JAVAFX_LIB` can override dependency locations.

The JDBC repository can be supplied with a runner that uses different entrance, exit and bay devices. The simulator still drives event timing. A live deployment would need asynchronous device messages and passage confirmation, real gate-to-bay driving distances, and replacement payment drivers. The prototype still needs high-load testing.
