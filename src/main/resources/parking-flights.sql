CREATE DATABASE IF NOT EXISTS parking_flights CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
USE parking_flights;

CREATE TABLE IF NOT EXISTS airline (
    airline_code VARCHAR(8) PRIMARY KEY,
    name VARCHAR(100) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS flight_template (
    flight_number VARCHAR(16) NOT NULL,
    direction ENUM('ARRIVAL', 'DEPARTURE') NOT NULL,
    scheduled_at_utc DATETIME(6) NOT NULL,
    airline_code VARCHAR(8) NOT NULL,
    terminal_slot INT UNSIGNED NOT NULL,
    remote_airport_code VARCHAR(191) NOT NULL,
    PRIMARY KEY (flight_number, direction, scheduled_at_utc),
    INDEX flights_by_time (scheduled_at_utc),
    FOREIGN KEY (airline_code) REFERENCES airline(airline_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

START TRANSACTION;

INSERT INTO airline (airline_code, name) VALUES
    ('SIMN', 'Sim Nimbus Air'),
    ('SIMA', 'Sim Aurora Express'),
    ('SIMR', 'Sim Riverline Airways')
ON DUPLICATE KEY UPDATE airline_code = airline.airline_code;

INSERT INTO flight_template (flight_number, direction, scheduled_at_utc, airline_code,
    terminal_slot, remote_airport_code) VALUES
    ('SIMN101', 'DEPARTURE', '2026-12-01 08:15:00', 'SIMN', 0, 'SFO-SIM'),
    ('SIMN102', 'ARRIVAL', '2026-12-01 09:00:00', 'SIMN', 1, 'SFO-SIM'),
    ('SIMA201', 'DEPARTURE', '2026-12-01 10:30:00', 'SIMA', 2, 'NRD-SIM'),
    ('SIMA202', 'ARRIVAL', '2026-12-01 11:10:00', 'SIMA', 3, 'NRD-SIM'),
    ('SIMR301', 'DEPARTURE', '2026-12-01 14:00:00', 'SIMR', 3, 'VAL-SIM'),
    ('SIMR302', 'ARRIVAL', '2026-12-01 16:20:00', 'SIMR', 0, 'VAL-SIM'),
    ('SIMN101', 'DEPARTURE', '2026-12-02 08:15:00', 'SIMN', 1, 'SFO-SIM'),
    ('SIMA202', 'ARRIVAL', '2026-12-02 11:10:00', 'SIMA', 2, 'NRD-SIM'),
    ('SIMN111', 'DEPARTURE', '2026-12-01 07:30:00', 'SIMN', 0, 'SFO-SIM'),
    ('SIMN112', 'ARRIVAL', '2026-12-01 09:20:00', 'SIMN', 1, 'SFO-SIM'),
    ('SIMA211', 'DEPARTURE', '2026-12-01 12:45:00', 'SIMA', 2, 'NRD-SIM'),
    ('SIMA212', 'ARRIVAL', '2026-12-01 14:15:00', 'SIMA', 0, 'NRD-SIM'),
    ('SIMR311', 'DEPARTURE', '2026-12-01 16:40:00', 'SIMR', 1, 'VAL-SIM'),
    ('SIMR312', 'ARRIVAL', '2026-12-01 19:10:00', 'SIMR', 2, 'VAL-SIM'),
    ('SIMN111', 'DEPARTURE', '2026-12-02 07:30:00', 'SIMN', 2, 'SFO-SIM'),
    ('SIMR312', 'ARRIVAL', '2026-12-02 19:10:00', 'SIMR', 1, 'VAL-SIM')
ON DUPLICATE KEY UPDATE flight_number = flight_template.flight_number;

-- The schedule is shared and reused by every airport profile.
INSERT INTO flight_template (flight_number, direction, scheduled_at_utc, airline_code,
    terminal_slot, remote_airport_code)
WITH RECURSIVE numbers (n) AS (
    SELECT 0
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 639
),
daily_service AS (
    SELECT d.n AS day_index, s.n AS service,
           ELT(MOD(s.n, 3) + 1, 'SIMN', 'SIMA', 'SIMR') AS carrier,
           CONCAT('SIM-', LPAD(MOD(s.n DIV 2, 24) + 1, 2, '0')) AS remote_airport,
           CASE
               WHEN MOD(s.n, 100) < 25 THEN 360 + MOD(s.n * 37 + d.n * 3, 180)
               WHEN MOD(s.n, 100) < 50 THEN 960 + MOD(s.n * 37 + d.n * 3, 180)
               ELSE MOD(s.n * 53 + d.n * 7, 1440)
           END AS minute_of_day
    FROM numbers s
    CROSS JOIN numbers d
    WHERE d.n < 30
)
SELECT CONCAT(carrier, service + 1000),
       IF(MOD(service, 2) = 0, 'DEPARTURE', 'ARRIVAL'),
       TIMESTAMPADD(SECOND, day_index * 86400 + minute_of_day * 60 + MOD(service * 7, 60),
           CAST('2026-12-01 00:00:00' AS DATETIME)),
       carrier, service DIV 2 + day_index, remote_airport
FROM daily_service
ON DUPLICATE KEY UPDATE flight_number = flight_template.flight_number;

COMMIT;
