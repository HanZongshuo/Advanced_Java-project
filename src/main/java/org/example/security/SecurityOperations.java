/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security;

import java.util.List;

public final class SecurityOperations {
    private SecurityOperations() { }
    public static final String ZONE_OCCUPANCY_WARNING = "ZONE_OCCUPANCY_WARNING";
    public enum Role { CONTROL_CENTER, MOBILE_SECURITY, SYSTEM }
    public record Actor(Role role, String id) { @Override public String toString() { return id + " · " + role.name().replace('_',' '); } }
    public static final Actor CENTER = new Actor(Role.CONTROL_CENTER, "CC-01");
    public static final Actor PATROL_ONE = new Actor(Role.MOBILE_SECURITY, "PATROL-01");
    public static final Actor PATROL_TWO = new Actor(Role.MOBILE_SECURITY, "PATROL-02");
    public static final List<Actor> ACTORS = List.of(CENTER, PATROL_ONE, PATROL_TWO);
    public static final List<String> CATEGORIES = List.of("ASSISTANCE", "WRONG_PARKING", "LOST_VEHICLE", "OVERTIME", "EQUIPMENT_CONCERN", "OTHER");
    public enum State { NEW, ASSIGNED, IN_PROGRESS, AWAITING_REVIEW, CLOSED }
    public enum Outcome { RESOLVED, NOT_FOUND, NEEDS_SUPPORT }
    public enum Action { ASSIGN, START, FEEDBACK, RETURN, CLOSE, REOPEN, NOTE }
    public record Case(long id, long run, Long violation, Long session, String origin, String category, String spot,
                       String plate, String summary, String reporter, long observedAt, long createdAt, Long sourceResolvedAt,
                       State state, String assigned, Outcome outcome, String feedback, long revision, long updatedAt) { }
    public record Event(String operation, long at, String type, String result, Role role, String actor,
                        String oldState, String newState, long revision, String message) { }
    public record Notice(long caseId, long at, String type, String recipient, String actor, String spot,
                         String plate, String state, String message) { }
    public record Result(String operation, String status, long caseId, long run, long at, String message) { }
    public record Filter(String search, String state, boolean mine, int page, int size) {
        public Filter {
            search = search == null ? "" : search.strip();
            if (!state.equals("ALL")) State.valueOf(state);
            if (search.length() > 191 || page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid security filter");
        }
    }
    public record Page(long run, long at, List<Case> cases, long total, long open, long review, long closed) { }
    public record Detail(Case incident, List<Event> history) { }
}
