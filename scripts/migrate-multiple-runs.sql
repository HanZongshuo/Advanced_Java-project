-- Run once as administrator ONLY if layout_run is UNIQUE.
ALTER TABLE parking_simulation.sim_run DROP INDEX layout_run,
    ADD INDEX layout_run (layout_database, airport_id, run_id);