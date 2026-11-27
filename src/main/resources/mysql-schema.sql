CREATE TABLE IF NOT EXISTS mia_bootstrap (
    singleton_id TINYINT NOT NULL PRIMARY KEY,
    initialized BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS mia_airport (
    singleton_id TINYINT NOT NULL PRIMARY KEY,
    airport_id VARCHAR(191) NOT NULL,
    name VARCHAR(255) NOT NULL,
    occupancy_warning_percent TINYINT UNSIGNED NOT NULL,
    allocation_stop_percent TINYINT UNSIGNED NOT NULL,
    FOREIGN KEY (singleton_id) REFERENCES mia_bootstrap(singleton_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_terminal (
    terminal_id VARCHAR(191) NOT NULL PRIMARY KEY,
    name VARCHAR(255) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_parking_zone (
    zone_id VARCHAR(191) NOT NULL PRIMARY KEY,
    name VARCHAR(255) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_zone_terminal (
    zone_id VARCHAR(191) NOT NULL,
    terminal_id VARCHAR(191) NOT NULL,
    PRIMARY KEY (zone_id, terminal_id),
    FOREIGN KEY (zone_id) REFERENCES mia_parking_zone(zone_id),
    FOREIGN KEY (terminal_id) REFERENCES mia_terminal(terminal_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_parking_lane (
    lane_id VARCHAR(191) NOT NULL PRIMARY KEY,
    zone_id VARCHAR(191) NOT NULL,
    FOREIGN KEY (zone_id) REFERENCES mia_parking_zone(zone_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_parking_spot (
    spot_id VARCHAR(191) NOT NULL PRIMARY KEY,
    lane_id VARCHAR(191) NOT NULL,
    position_in_zone INT UNSIGNED NOT NULL,
    spot_type VARCHAR(32) NOT NULL,
    vehicle_type VARCHAR(16) NOT NULL,
    is_accessible BOOLEAN NOT NULL,
    charging_available BOOLEAN NOT NULL,
    status VARCHAR(16) NOT NULL,
    width_cm INT NULL,
    length_cm INT NULL,
    max_height_cm INT NULL,
    x_cm INT NULL,
    y_cm INT NULL,
    FOREIGN KEY (lane_id) REFERENCES mia_parking_lane(lane_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mia_spot_distance (
    spot_id VARCHAR(191) NOT NULL,
    terminal_id VARCHAR(191) NOT NULL,
    meters INT UNSIGNED NOT NULL,
    PRIMARY KEY (spot_id, terminal_id),
    FOREIGN KEY (spot_id) REFERENCES mia_parking_spot(spot_id),
    FOREIGN KEY (terminal_id) REFERENCES mia_terminal(terminal_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
