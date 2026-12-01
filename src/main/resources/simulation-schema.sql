CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_run (
    run_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    layout_database VARCHAR(64) NOT NULL,
    airport_id VARCHAR(191) NOT NULL,
    seed BIGINT NOT NULL,
    virtual_at BIGINT NOT NULL,
    arrival_end_at BIGINT NOT NULL,
    UNIQUE KEY layout_run (layout_database, airport_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_driver (
    run_id BIGINT NOT NULL,
    license_plate VARCHAR(24) NOT NULL,
    user_id VARCHAR(32) NOT NULL,
    identity_ref VARCHAR(40) NOT NULL,
    category VARCHAR(40) NOT NULL,
    identity_active BOOLEAN NOT NULL,
    vehicle_type VARCHAR(16) NOT NULL,
    subscription_number VARCHAR(32) NULL,
    valid_from_utc DATETIME(6) NULL,
    valid_until_utc DATETIME(6) NULL,
    subscription_active BOOLEAN NOT NULL,
    PRIMARY KEY (run_id, license_plate),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_flight (
    flight_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    flight_number VARCHAR(16) NOT NULL,
    direction ENUM('ARRIVAL', 'DEPARTURE') NOT NULL,
    scheduled_at BIGINT NOT NULL,
    airline_code VARCHAR(8) NOT NULL,
    terminal_id VARCHAR(191) NOT NULL,
    remote_airport_code VARCHAR(191) NOT NULL,
    UNIQUE KEY flight_occurrence (run_id, flight_number, direction, scheduled_at),
    INDEX flight_timeline (run_id, scheduled_at, flight_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_session (
    session_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    arrival_number BIGINT NOT NULL,
    arrived_at BIGINT NOT NULL,
    user_id VARCHAR(32) NOT NULL,
    identity_ref VARCHAR(40) NOT NULL,
    identity_verified BOOLEAN NOT NULL,
    user_category VARCHAR(40) NOT NULL,
    subscription_number VARCHAR(32) NULL,
    subscription_valid BOOLEAN NOT NULL,
    plate VARCHAR(24) NOT NULL,
    vehicle_type VARCHAR(16) NOT NULL,
    width_cm INT NOT NULL,
    length_cm INT NOT NULL,
    height_cm INT NOT NULL,
    electric BOOLEAN NOT NULL,
    charging_required BOOLEAN NOT NULL,
    accessible_required BOOLEAN NOT NULL,
    expected_seconds BIGINT NOT NULL,
    flight_id BIGINT NOT NULL,
    terminal_id VARCHAR(191) NOT NULL,
    spot_id VARCHAR(191) NULL,
    actual_spot_id VARCHAR(191) NULL,
    wrong_parking BOOLEAN NOT NULL DEFAULT FALSE,
    recommendation_score DOUBLE NULL,
    state ENUM('REJECTED', 'PENDING', 'PARKED', 'LEFT_SPOT', 'EXITED') NOT NULL,
    rejection_reason VARCHAR(80) NULL,
    parked_at BIGINT NULL,
    left_spot_at BIGINT NULL,
    exited_at BIGINT NULL,
    billable_seconds BIGINT NULL,
    UNIQUE KEY arrival_in_run (run_id, arrival_number),
    INDEX active_plate (run_id, plate, state),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id),
    FOREIGN KEY (flight_id) REFERENCES parking_simulation.sim_flight(flight_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_event (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    executes_at BIGINT NOT NULL,
    event_type ENUM('ARRIVAL', 'PARK', 'LEAVE_SPOT', 'EXIT') NOT NULL,
    reference_number BIGINT NOT NULL,
    processed BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY logical_event (run_id, event_type, reference_number),
    INDEX pending_events (run_id, processed, executes_at, event_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_spot_baseline (
    run_id BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    status VARCHAR(16) NOT NULL,
    PRIMARY KEY (run_id, spot_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
