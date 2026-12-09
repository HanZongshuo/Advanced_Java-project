CREATE TABLE IF NOT EXISTS parking_simulation.maintenance_bay (
    run_id BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    camera_ok BOOLEAN NOT NULL DEFAULT TRUE,
    sensor_ok BOOLEAN NOT NULL DEFAULT TRUE,
    manual_closed BOOLEAN NOT NULL DEFAULT FALSE,
    repair_hold BOOLEAN NOT NULL DEFAULT FALSE,
    revision BIGINT NOT NULL DEFAULT 0,
    updated_at BIGINT NOT NULL,
    message VARCHAR(240) NOT NULL,
    PRIMARY KEY(run_id,spot_id),
    FOREIGN KEY(run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.maintenance_operation (
    operation_id VARCHAR(80) PRIMARY KEY,
    sequence_no BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    payload_hash CHAR(64) NOT NULL,
    run_id BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    component VARCHAR(16) NULL,
    operation_kind VARCHAR(24) NOT NULL,
    result VARCHAR(16) NOT NULL,
    virtual_at BIGINT NOT NULL,
    message VARCHAR(240) NOT NULL,
    camera_ok BOOLEAN NOT NULL,
    sensor_ok BOOLEAN NOT NULL,
    manual_closed BOOLEAN NOT NULL,
    repair_hold BOOLEAN NOT NULL,
    revision BIGINT NOT NULL,
    physical_status VARCHAR(16) NOT NULL,
    session_id BIGINT NULL,
    target_spot VARCHAR(191) NULL,
    INDEX maintenance_history(run_id,spot_id,virtual_at,sequence_no),
    FOREIGN KEY(run_id) REFERENCES parking_simulation.sim_run(run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS parking_simulation.maintenance_fault_event (
    event_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    operation_id VARCHAR(80) NOT NULL UNIQUE,
    run_id BIGINT NOT NULL,
    executes_at BIGINT NOT NULL,
    spot_id VARCHAR(191) NOT NULL,
    component VARCHAR(16) NOT NULL,
    reason VARCHAR(160) NOT NULL,
    processed BOOLEAN NOT NULL DEFAULT FALSE,
    cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX maintenance_pending(run_id,processed,cancelled,executes_at,event_id),
    FOREIGN KEY(run_id) REFERENCES parking_simulation.sim_run(run_id),
    FOREIGN KEY(operation_id) REFERENCES parking_simulation.maintenance_operation(operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
