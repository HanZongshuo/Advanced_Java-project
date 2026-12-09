CREATE TABLE IF NOT EXISTS parking_simulation.accessibility_permit (
    permit_ref VARCHAR(64) NOT NULL,
    run_id BIGINT NOT NULL,
    user_id VARCHAR(32) NOT NULL,
    plate VARCHAR(24) NOT NULL,
    valid_from BIGINT NOT NULL,
    valid_until BIGINT NOT NULL,
    revoked_at BIGINT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    issued_by VARCHAR(32) NOT NULL,
    PRIMARY KEY(run_id,permit_ref),
    INDEX permit_holder(run_id,user_id,plate),
    FOREIGN KEY(run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.accessibility_check (
    check_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    case_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    plate VARCHAR(24) NOT NULL,
    observed_at BIGINT NOT NULL,
    checked_by VARCHAR(32) NOT NULL,
    presented_ref VARCHAR(64) NOT NULL,
    finding VARCHAR(24) NOT NULL,
    explanation VARCHAR(500) NOT NULL,
    registry_hash CHAR(64) NOT NULL,
    evidence VARCHAR(500) NOT NULL,
    reviewed_by VARCHAR(32) NULL,
    reviewed_at BIGINT NULL,
    review_note VARCHAR(500) NULL,
    INDEX case_checks(run_id,case_id,check_id),
    FOREIGN KEY(case_id) REFERENCES parking_simulation.security_case(case_id),
    FOREIGN KEY(session_id) REFERENCES parking_simulation.sim_session(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.accessibility_penalty (
    penalty_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL UNIQUE,
    case_id BIGINT NOT NULL,
    check_id BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    plate VARCHAR(24) NOT NULL,
    amount DECIMAL(30,2) NOT NULL,
    currency CHAR(3) NOT NULL,
    policy_id VARCHAR(64) NOT NULL,
    confirmed_at BIGINT NOT NULL,
    confirmed_by VARCHAR(32) NOT NULL,
    FOREIGN KEY(session_id) REFERENCES parking_simulation.sim_session(session_id),
    FOREIGN KEY(case_id) REFERENCES parking_simulation.security_case(case_id),
    FOREIGN KEY(check_id) REFERENCES parking_simulation.accessibility_check(check_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.accessibility_operation (
    operation_id VARCHAR(80) PRIMARY KEY,
    run_id BIGINT NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    action VARCHAR(24) NOT NULL,
    actor_id VARCHAR(32) NOT NULL,
    virtual_at BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    case_id BIGINT NULL,
    reference_id BIGINT NULL,
    message VARCHAR(700) NOT NULL,
    FOREIGN KEY(run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
