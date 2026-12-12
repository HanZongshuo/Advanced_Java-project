CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_run (
    run_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    layout_database VARCHAR(64) NOT NULL,
    airport_id VARCHAR(191) NOT NULL,
    seed BIGINT NOT NULL,
    virtual_at BIGINT NOT NULL,
    arrival_end_at BIGINT NOT NULL,
    KEY layout_run (layout_database, airport_id, run_id)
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

CREATE TABLE IF NOT EXISTS parking_simulation.sim_reservation (
    run_id BIGINT NOT NULL,
    reservation_id BIGINT NOT NULL,
    plate VARCHAR(24) NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    held_at BIGINT NOT NULL,
    arrival_at BIGINT NOT NULL,
    closed_at BIGINT NULL,
    state ENUM('HELD', 'REDEEMED', 'REJECTED') NOT NULL DEFAULT 'HELD',
    PRIMARY KEY (run_id, reservation_id),
    UNIQUE KEY reservation_spot (run_id, spot_id),
    UNIQUE KEY reservation_vehicle (run_id, plate),
    FOREIGN KEY (run_id, plate) REFERENCES parking_simulation.sim_driver(run_id, license_plate)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_compliance_event (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    executes_at BIGINT NOT NULL,
    event_type ENUM('CHECK_ENTRY', 'CHECK_EXIT', 'CHECK_OVERTIME', 'RELOCATE') NOT NULL,
    reference_number BIGINT NOT NULL,
    processed BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY compliance_event (run_id, event_type, reference_number),
    INDEX pending_checks (run_id, processed, executes_at, event_id),
    FOREIGN KEY (run_id, reference_number) REFERENCES parking_simulation.sim_session(run_id, arrival_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_violation (
    violation_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    arrival_number BIGINT NOT NULL,
    violation_type VARCHAR(32) NOT NULL,
    detected_at BIGINT NOT NULL,
    resolved_at BIGINT NULL,
    observed_plate VARCHAR(24) NOT NULL,
    assigned_spot_id VARCHAR(191) NOT NULL,
    observed_spot_id VARCHAR(191) NULL,
    penalty_amount DECIMAL(10,2) NOT NULL,
    currency CHAR(3) NOT NULL,
    UNIQUE KEY session_violation (run_id, arrival_number, violation_type),
    INDEX violation_timeline (run_id, detected_at, violation_id),
    FOREIGN KEY (run_id, arrival_number) REFERENCES parking_simulation.sim_session(run_id, arrival_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_security_notice (
    violation_id BIGINT NOT NULL,
    recipient ENUM('CONTROL_CENTER', 'MOBILE_SECURITY') NOT NULL,
    notified_at BIGINT NOT NULL,
    PRIMARY KEY (violation_id, recipient),
    FOREIGN KEY (violation_id) REFERENCES parking_simulation.sim_violation(violation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_scenario_draft (
    layout_database VARCHAR(64) NOT NULL,
    airport_id VARCHAR(191) NOT NULL,
    settings TEXT NOT NULL,
    PRIMARY KEY (layout_database, airport_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_scenario (
    run_id BIGINT PRIMARY KEY,
    settings TEXT NOT NULL,
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_arrival_plan (
    run_id BIGINT NOT NULL,
    arrival_number BIGINT NOT NULL,
    planned_at BIGINT NOT NULL,
    plate VARCHAR(24) NOT NULL,
    flight_id BIGINT NOT NULL,
    expected_seconds BIGINT NOT NULL,
    electric BOOLEAN NOT NULL,
    charging_required BOOLEAN NOT NULL,
    accessible_required BOOLEAN NOT NULL,
    next_delay BIGINT NOT NULL,
    park_delay BIGINT NOT NULL,
    PRIMARY KEY (run_id, arrival_number),
    FOREIGN KEY (run_id, plate) REFERENCES parking_simulation.sim_driver(run_id, license_plate),
    FOREIGN KEY (flight_id) REFERENCES parking_simulation.sim_flight(flight_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_lane_closure (
    run_id BIGINT NOT NULL,
    lane_id VARCHAR(191) NOT NULL,
    closed_at BIGINT NOT NULL,
    reopens_at BIGINT NOT NULL,
    PRIMARY KEY (run_id, lane_id, closed_at),
    INDEX lane_reopening (run_id, reopens_at),
    CHECK (reopens_at > closed_at),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_zone_pressure (
    run_id BIGINT NOT NULL,
    zone_id VARCHAR(191) NOT NULL,
    warning_active BOOLEAN NOT NULL,
    PRIMARY KEY (run_id, zone_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_zone_notice (
    notice_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    zone_id VARCHAR(191) NOT NULL,
    detected_at BIGINT NOT NULL,
    recipient VARCHAR(24) NOT NULL,
    occupied_or_committed INT NOT NULL,
    capacity INT NOT NULL,
    INDEX recipient_history (run_id, recipient, notice_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.sim_entry_gate (
    session_id BIGINT PRIMARY KEY,
    gate_id VARCHAR(40) NOT NULL,
    observed_plate VARCHAR(24) NOT NULL,
    crossed_at BIGINT NULL,
    departure_flight VARCHAR(16) NULL,
    arrival_flight VARCHAR(16) NULL,
    destination_terminal VARCHAR(191) NULL,
    airline_code VARCHAR(8) NULL,
    supplied_subscription VARCHAR(32) NULL,
    FOREIGN KEY (session_id) REFERENCES parking_simulation.sim_session(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
