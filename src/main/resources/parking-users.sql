CREATE DATABASE IF NOT EXISTS parking_users CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
USE parking_users;

CREATE TABLE IF NOT EXISTS user_profile (
    user_id VARCHAR(32) PRIMARY KEY,
    category ENUM('OCCASIONAL', 'SUBSCRIBER', 'AIRPORT_EMPLOYEE', 'AIRLINE_STAFF',
                  'PROFESSIONAL_TRANSPORT_OPERATOR') NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    identity_ref VARCHAR(40) NOT NULL UNIQUE,
    active BOOLEAN NOT NULL DEFAULT TRUE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS registered_vehicle (
    license_plate VARCHAR(24) PRIMARY KEY,
    user_id VARCHAR(32) NOT NULL,
    vehicle_type ENUM('CAR', 'MOTORCYCLE', 'COMMERCIAL') NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user_profile(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS subscription (
    subscription_number VARCHAR(32) PRIMARY KEY,
    user_id VARCHAR(32) NOT NULL UNIQUE,
    valid_from_utc DATETIME(6) NOT NULL,
    valid_until_utc DATETIME(6) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    CHECK (valid_until_utc > valid_from_utc),
    FOREIGN KEY (user_id) REFERENCES user_profile(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

START TRANSACTION;

INSERT INTO user_profile (user_id, category, display_name, identity_ref, active) VALUES
    ('U001', 'OCCASIONAL', 'Sim Occasional 01', 'SIM-ID-001', TRUE),
    ('U002', 'OCCASIONAL', 'Sim Occasional 02', 'SIM-ID-002', TRUE),
    ('U003', 'SUBSCRIBER', 'Sim Subscriber 01', 'SIM-ID-003', TRUE),
    ('U004', 'SUBSCRIBER', 'Sim Subscriber 02', 'SIM-ID-004', TRUE),
    ('U005', 'AIRPORT_EMPLOYEE', 'Sim Airport Employee 01', 'SIM-ID-005', TRUE),
    ('U006', 'AIRPORT_EMPLOYEE', 'Sim Airport Employee 02', 'SIM-ID-006', TRUE),
    ('U007', 'AIRLINE_STAFF', 'Sim Airline Staff 01', 'SIM-ID-007', TRUE),
    ('U008', 'AIRLINE_STAFF', 'Sim Airline Staff 02', 'SIM-ID-008', FALSE),
    ('U009', 'PROFESSIONAL_TRANSPORT_OPERATOR', 'Sim Transport Operator 01', 'SIM-ID-009', TRUE),
    ('U010', 'PROFESSIONAL_TRANSPORT_OPERATOR', 'Sim Transport Operator 02', 'SIM-ID-010', TRUE)
ON DUPLICATE KEY UPDATE user_id = user_profile.user_id;

INSERT INTO registered_vehicle (license_plate, user_id, vehicle_type) VALUES
    ('SIM001', 'U001', 'CAR'),
    ('SIM002', 'U002', 'MOTORCYCLE'),
    ('SIM003', 'U003', 'CAR'),
    ('SIM004', 'U004', 'CAR'),
    ('SIM005', 'U005', 'CAR'),
    ('SIM006', 'U006', 'MOTORCYCLE'),
    ('SIM007', 'U007', 'CAR'),
    ('SIM008', 'U008', 'CAR'),
    ('SIM009', 'U009', 'COMMERCIAL'),
    ('SIM010', 'U010', 'COMMERCIAL'),
    ('SIM011', 'U003', 'MOTORCYCLE')
ON DUPLICATE KEY UPDATE license_plate = registered_vehicle.license_plate;

INSERT INTO subscription (subscription_number, user_id, valid_from_utc, valid_until_utc, active) VALUES
    ('SUB003', 'U003', '2026-01-01', '2028-01-01', TRUE),
    ('SUB004', 'U004', '2026-01-01', '2026-11-01', TRUE),
    ('SUB005', 'U005', '2026-01-01', '2028-01-01', TRUE),
    ('SUB006', 'U006', '2027-01-01', '2028-01-01', TRUE),
    ('SUB007', 'U007', '2026-01-01', '2028-01-01', TRUE),
    ('SUB008', 'U008', '2026-01-01', '2028-01-01', TRUE),
    ('SUB009', 'U009', '2026-01-01', '2028-01-01', TRUE),
    ('SUB010', 'U010', '2026-01-01', '2028-01-01', FALSE)
ON DUPLICATE KEY UPDATE subscription_number = subscription.subscription_number;

-- Stable bulk IDs preserve the smaller acceptance-test fixtures.
INSERT INTO user_profile (user_id, category, display_name, identity_ref, active)
WITH RECURSIVE numbers (n) AS (
    SELECT 0
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 499
),
seed_users AS (
    SELECT block.n * 100 + slot.n + 1 AS seq
    FROM numbers block CROSS JOIN numbers slot
    WHERE slot.n < 100
)
SELECT CONCAT('BULK-U-', LPAD(seq, 6, '0')),
       CASE
           WHEN MOD(seq, 100) < 60 THEN 'OCCASIONAL'
           WHEN MOD(seq, 100) < 80 THEN 'SUBSCRIBER'
           WHEN MOD(seq, 100) < 90 THEN 'AIRPORT_EMPLOYEE'
           WHEN MOD(seq, 100) < 96 THEN 'AIRLINE_STAFF'
           ELSE 'PROFESSIONAL_TRANSPORT_OPERATOR'
       END,
       CONCAT('Sim User ', LPAD(seq, 6, '0')),
       CONCAT('BULK-ID-', LPAD(seq, 6, '0')),
       MOD(seq, 127) <> 0
FROM seed_users
ON DUPLICATE KEY UPDATE user_id = user_profile.user_id;

INSERT INTO registered_vehicle (license_plate, user_id, vehicle_type)
WITH bulk_users AS (
    SELECT user_id, category, CAST(SUBSTRING(user_id, 8) AS UNSIGNED) AS seq
    FROM user_profile
    WHERE user_id BETWEEN 'BULK-U-000001' AND 'BULK-U-050000'
),
vehicle_slot (series) AS (SELECT 'A' UNION ALL SELECT 'B')
SELECT CONCAT('BULK-', series, LPAD(seq, 6, '0')),
       user_id,
       CASE
           WHEN category = 'PROFESSIONAL_TRANSPORT_OPERATOR' THEN 'COMMERCIAL'
           WHEN series = 'B' OR MOD(seq, 17) = 0 THEN 'MOTORCYCLE'
           ELSE 'CAR'
       END
FROM bulk_users CROSS JOIN vehicle_slot
WHERE series = 'A' OR MOD(seq, 10) = 0
ON DUPLICATE KEY UPDATE license_plate = registered_vehicle.license_plate;

INSERT INTO subscription (subscription_number, user_id, valid_from_utc, valid_until_utc, active)
WITH subscription_users AS (
    SELECT user_id, SUBSTRING(user_id, 8) AS suffix,
           MOD(CAST(SUBSTRING(user_id, 8) AS UNSIGNED) DIV 100, 20) AS variant
    FROM user_profile
    WHERE user_id BETWEEN 'BULK-U-000001' AND 'BULK-U-050000'
      AND category <> 'OCCASIONAL'
)
SELECT CONCAT('BULK-SUB-', suffix), user_id,
       CASE WHEN variant = 0 THEN '2027-01-01' ELSE '2026-01-01' END,
       CASE WHEN variant = 1 THEN '2026-11-30' ELSE '2028-01-01' END,
       variant <> 2
FROM subscription_users
ON DUPLICATE KEY UPDATE subscription_number = subscription.subscription_number;

COMMIT;
