/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

/** Demonstration penalties in CNY, recorded separately from parking fees. */
public enum ParkingViolation {
    UNAUTHORIZED_PARKING("Unauthorized parking", 100),
    ENTRY_TIMEOUT("Timeout on way to bay", 30),
    EXIT_TIMEOUT("Timeout on way to exit", 30),
    PARKING_OVERTIME("Declared parking time exceeded", 50);

    public static final String CURRENCY = "CNY";

    private final String label;
    private final int penalty;

    ParkingViolation(String label, int penalty) {
        this.label = label;
        this.penalty = penalty;
    }

    public String label() {
        return label;
    }

    public int penalty() {
        return penalty;
    }
}
