CREATE TABLE IF NOT EXISTS parking_simulation.settlement_lock (
    lock_key VARCHAR(160) PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_operation (
    operation_id VARCHAR(80) PRIMARY KEY,
    payload_hash CHAR(64) NOT NULL,
    operation_kind VARCHAR(24) NOT NULL,
    session_id BIGINT NULL,
    subject VARCHAR(80) NOT NULL,
    virtual_at BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    amount DECIMAL(30,2) NULL,
    currency CHAR(3) NULL,
    message VARCHAR(240) NOT NULL,
    provider_reference VARCHAR(100) NULL,
    expires_at BIGINT NULL,
    INDEX settlement_session (session_id, operation_kind, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_monthly_account (
    user_id VARCHAR(32) NOT NULL,
    billing_month CHAR(7) NOT NULL,
    currency CHAR(3) NOT NULL,
    PRIMARY KEY (user_id, billing_month, currency)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_monthly_entry (
    session_id BIGINT PRIMARY KEY,
    user_id VARCHAR(32) NOT NULL,
    billing_month CHAR(7) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount DECIMAL(30,2) NOT NULL,
    posted_at BIGINT NOT NULL,
    paid_operation VARCHAR(80) NULL,
    INDEX monthly_unpaid (user_id, billing_month, currency, paid_operation),
    FOREIGN KEY (session_id) REFERENCES parking_simulation.billing_invoice(session_id),
    FOREIGN KEY (paid_operation) REFERENCES parking_simulation.settlement_operation(operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_gate_permit (
    permit_id VARCHAR(80) PRIMARY KEY,
    session_id BIGINT NOT NULL,
    plate VARCHAR(24) NOT NULL,
    gate_id VARCHAR(40) NOT NULL,
    issued_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (session_id) REFERENCES parking_simulation.billing_invoice(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_exit (
    session_id BIGINT PRIMARY KEY,
    permit_id VARCHAR(80) NOT NULL UNIQUE,
    plate VARCHAR(24) NOT NULL,
    gate_id VARCHAR(40) NOT NULL,
    passed_at BIGINT NOT NULL,
    FOREIGN KEY (permit_id) REFERENCES parking_simulation.settlement_gate_permit(permit_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_operation_context (
    operation_id VARCHAR(80) PRIMARY KEY,
    sequence_no BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    layout_database VARCHAR(64) NOT NULL,
    airport_id VARCHAR(191) NOT NULL,
    run_id BIGINT NOT NULL,
    session_id BIGINT NULL,
    user_id VARCHAR(32) NULL,
    plate VARCHAR(24) NULL,
    observed_plate VARCHAR(24) NULL,
    billing_month CHAR(7) NULL,
    payment_method VARCHAR(32) NULL,
    gate_id VARCHAR(40) NULL,
    virtual_at BIGINT NOT NULL,
    INDEX history_scope (layout_database, airport_id, run_id, virtual_at),
    FOREIGN KEY (operation_id) REFERENCES parking_simulation.settlement_operation(operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_monthly_attempt_item (
    operation_id VARCHAR(80) NOT NULL,
    session_id BIGINT NOT NULL,
    amount DECIMAL(30,2) NOT NULL,
    currency CHAR(3) NOT NULL,
    PRIMARY KEY (operation_id, session_id),
    FOREIGN KEY (operation_id) REFERENCES parking_simulation.settlement_operation(operation_id),
    FOREIGN KEY (session_id) REFERENCES parking_simulation.billing_invoice(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_airport_gate (
    session_id BIGINT PRIMARY KEY,
    gate_id VARCHAR(40) NOT NULL,
    arrived_at BIGINT NOT NULL,
    checked_at BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    message VARCHAR(240) NOT NULL,
    FOREIGN KEY (session_id) REFERENCES parking_simulation.billing_invoice(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_auto_policy (
    run_id BIGINT PRIMARY KEY,
    subscription_scenario VARCHAR(24) NOT NULL,
    monthly_scenario VARCHAR(24) NOT NULL,
    subscription_retry_seconds BIGINT NOT NULL,
    monthly_retry_seconds BIGINT NOT NULL,
    maximum_failures INT NOT NULL,
    updated_at BIGINT NOT NULL,
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.settlement_auto_job (
    job_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    job_key VARCHAR(80) NOT NULL UNIQUE,
    run_id BIGINT NOT NULL,
    job_kind VARCHAR(16) NOT NULL,
    session_id BIGINT NULL,
    user_id VARCHAR(32) NOT NULL,
    billing_month CHAR(7) NOT NULL,
    currency CHAR(3) NOT NULL,
    state VARCHAR(16) NOT NULL,
    due_at BIGINT NOT NULL,
    attempt_no INT NOT NULL DEFAULT 0,
    failures INT NOT NULL DEFAULT 0,
    retry_seconds BIGINT NOT NULL,
    maximum_failures INT NOT NULL,
    last_operation VARCHAR(80) NULL,
    last_status VARCHAR(24) NULL,
    message VARCHAR(240) NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    INDEX automatic_pending(run_id,state,due_at,job_id),
    FOREIGN KEY (run_id) REFERENCES parking_simulation.sim_run(run_id),
    FOREIGN KEY (session_id) REFERENCES parking_simulation.billing_invoice(session_id),
    FOREIGN KEY (last_operation) REFERENCES parking_simulation.settlement_operation(operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
