/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security;

import static org.example.security.SecurityOperations.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import org.example.settlement.SettlementService.Connections;

public final class SecurityService {
    private final Connections connections;
    private final String airport;
    private record Clock(long run, long at) { }
    private static final String COLUMNS = "case_id,run_id,source_violation_id,session_id,origin,category,spot_id,observed_plate,summary,created_by,observed_at,created_at,source_resolved_at,state,assigned_agent,feedback_result,feedback_text,revision,updated_at";
    public SecurityService(Connections connections, String airport) { this.connections = Objects.requireNonNull(connections); this.airport = id(airport,191); }

    public Result report(String operation, long expectedRun, Actor actor, String category, String spot, String plate, String description) throws SQLException {
        actor(actor); id(operation,80); id(spot,191);
        if (!CATEGORIES.contains(category)) throw new IllegalArgumentException("Choose a report category");
        String observed = optionalPlate(plate), note = note(description);
        String payload = hash(expectedRun,actor.role(),actor.id(),"REPORT",category,spot,observed,note);
        return write(expectedRun, (c, clock) -> {
            Result replay = replay(c,operation,payload); if (replay != null) return replay;
            try (var q = c.prepareStatement("SELECT 1 FROM mia_parking_spot WHERE spot_id=?")) {
                q.setString(1,spot); try (var r=q.executeQuery()) { if (!r.next()) throw new SQLException("Unknown bay in this airport layout"); }
            }
            Long session = matchingSession(c,clock.run(),spot,observed);
            long caseId = insert(c,clock.run(),null,session,actor.role().name(),category,spot,observed,note,actor.id(),clock.at(),clock.at(),null);
            Case incident = load(c,clock.run(),caseId);
            return event(c,operation,payload,incident,clock.at(),"REPORT","CREATED",actor,"CONTROL_CENTER","NONE",note);
        });
    }

    public Result act(String operation, long expectedRun, long caseId, long revision, Actor actor, Action action,
                      String assignee, Outcome outcome, String description) throws SQLException {
        actor(actor); id(operation,80); Objects.requireNonNull(action); String note = note(description);
        String target = assignee == null ? "" : assignee;
        String payload = hash(expectedRun,caseId,revision,actor.role(),actor.id(),action,target,outcome,note);
        return write(expectedRun, (c, clock) -> {
            Result replay = replay(c,operation,payload); if (replay != null) return replay;
            Case old = load(c,clock.run(),caseId); State next = old.state(); String assigned=old.assigned();
            Outcome result=old.outcome(); String feedback=old.feedback(); String denied=null;
            boolean center=actor.role()==Role.CONTROL_CENTER, owner=actor.role()==Role.MOBILE_SECURITY && actor.id().equals(assigned);
            if (old.revision()!=revision) denied="Case changed; refresh before acting";
            else switch(action) {
                case ASSIGN -> {
                    if (!center || (old.state()!=State.NEW && old.state()!=State.ASSIGNED && old.state()!=State.IN_PROGRESS)) denied="Only control center can assign or reassign an active case";
                    else if (ACTORS.stream().noneMatch(a -> a.role()==Role.MOBILE_SECURITY && a.id().equals(target))) denied="Choose a known mobile security agent";
                    else { next=State.ASSIGNED; assigned=target; result=null; feedback=null; }
                }
                case START -> { if (!owner || old.state()!=State.ASSIGNED) denied="Only the assigned patrol can start this case"; else next=State.IN_PROGRESS; }
                case FEEDBACK -> {
                    if (old.category().equals(AccessibilityService.CATEGORY)) denied="Use the Accessibility tab to record credential evidence for this case";
                    else if (!owner || old.state()!=State.IN_PROGRESS) denied="Only the assigned patrol can submit feedback for an in-progress case";
                    else if (outcome==null) denied="Choose the field outcome";
                    else { next=State.AWAITING_REVIEW; result=outcome; feedback=note; }
                }
                case RETURN -> {
                    if (!center || old.state()!=State.AWAITING_REVIEW) denied="Only control center can return feedback awaiting review";
                    else { next=State.ASSIGNED; result=null; feedback=null; }
                }
                case CLOSE -> {
                    if (!center || old.state()!=State.AWAITING_REVIEW) denied="Only control center can close a case after field feedback";
                    else if (old.outcome()!=Outcome.RESOLVED && old.outcome()!=Outcome.NOT_FOUND) denied="The patrol requested support; return the case for further handling";
                    else if (old.category().equals(AccessibilityService.CATEGORY) && !AccessibilityService.reviewed(c,clock.run(),caseId)) denied="Review the accessibility finding before closing the case";
                    else if (old.violation()!=null && !sourceResolved(c,clock.run(),old.violation(),clock.at())) denied="The sensor still reports this incident as active; confirm the parking condition before closing";
                    else next=State.CLOSED;
                }
                case REOPEN -> {
                    if (!center || old.state()!=State.CLOSED) denied="Only control center can reopen a closed case";
                    else { next=State.NEW; assigned=null; result=null; feedback=null; }
                }
                case NOTE -> { if (old.state()==State.CLOSED) denied="Reopen the case before adding another note"; }
            }
            if (denied!=null) return event(c,operation,payload,old,clock.at(),action.name(),"DENIED",actor,"NONE",old.state().name(),denied);
            try (var q=c.prepareStatement("UPDATE parking_simulation.security_case SET state=?,assigned_agent=?,feedback_result=?,feedback_text=?,revision=revision+1,updated_at=? WHERE case_id=? AND run_id=? AND revision=?")) {
                q.setString(1,next.name()); q.setString(2,assigned); q.setString(3,result==null?null:result.name()); q.setString(4,feedback); q.setLong(5,clock.at());
                q.setLong(6,caseId); q.setLong(7,clock.run()); q.setLong(8,revision); if(q.executeUpdate()!=1) throw new SQLException("Case changed during update");
            }
            String recipient = action==Action.CLOSE || action==Action.REOPEN ? "BOTH" : center ? "MOBILE_SECURITY" : "CONTROL_CENTER";
            String message = action==Action.ASSIGN ? "Assigned to "+assigned+". "+note : action==Action.FEEDBACK ? outcome+". "+note : note;
            return event(c,operation,payload,load(c,clock.run(),caseId),clock.at(),action.name(),"UPDATED",actor,recipient,old.state().name(),message);
        });
    }

    static long accessibilityReport(Connection c,long run,long at,Actor actor,Accessibility.Vehicle v,String note)throws SQLException{
        requireRun(c,run,at);
        long caseId=insert(c,run,null,v.session(),actor.role().name(),AccessibilityService.CATEGORY,v.spot(),v.plate(),note,actor.id(),at,at,null);
        event(c,"ACCESS-REPORT-"+caseId,hash(run,caseId,note),load(c,run,caseId),at,"ACCESS_REPORT","CREATED",actor,"CONTROL_CENTER","NONE",note);
        return caseId;
    }
    static Case accessibilityCase(Connection c,long run,long caseId)throws SQLException{
        Case k=load(c,run,caseId);if(!k.category().equals(AccessibilityService.CATEGORY)||k.session()==null)throw new SQLException("Not an accessibility inspection case");return k;
    }
    static void accessibilityEvent(Connection c,Case old,long at,Actor actor,String operation,String type,State state,Outcome outcome,String message,String recipient)throws SQLException{
        requireRun(c,old.run(),at);
        try(var q=c.prepareStatement("UPDATE parking_simulation.security_case SET state=?,feedback_result=?,feedback_text=?,revision=revision+1,updated_at=? WHERE case_id=? AND run_id=? AND revision=?")){
            q.setString(1,state.name());q.setString(2,outcome==null?null:outcome.name());q.setString(3,message.substring(0,Math.min(500,message.length())));q.setLong(4,at);q.setLong(5,old.id());q.setLong(6,old.run());q.setLong(7,old.revision());
            if(q.executeUpdate()!=1)throw new SQLException("Accessibility case changed concurrently");
        }
        event(c,operation,hash(old.run(),old.id(),type,message),load(c,old.run(),old.id()),at,type,"UPDATED",actor,recipient,old.state().name(),message);
    }

    /** Import current sensor incidents once, and separately acknowledge a later sensor resolution. */
    public static void sync(Connection c,long run,long at) throws SQLException {
        requireRun(c,run,at);
        record Source(long id,Long session,String kind,String spot,String plate,long detected,Long resolved) { }
        var sources=new ArrayList<Source>();
        try(var q=c.prepareStatement("""
                SELECT v.violation_id,s.session_id,v.violation_type,COALESCE(v.observed_spot_id,v.assigned_spot_id),
                       v.observed_plate,v.detected_at,v.resolved_at FROM parking_simulation.sim_violation v
                JOIN parking_simulation.sim_session s ON s.run_id=v.run_id AND s.arrival_number=v.arrival_number
                LEFT JOIN parking_simulation.security_case k ON k.run_id=v.run_id AND k.source_violation_id=v.violation_id
                WHERE v.run_id=? AND v.detected_at<=? AND (v.resolved_at IS NULL OR v.resolved_at>?) AND k.case_id IS NULL
                ORDER BY v.violation_id
                """)) {
            q.setLong(1,run);q.setLong(2,at);q.setLong(3,at);
            try(var r=q.executeQuery()){while(r.next())sources.add(new Source(r.getLong(1),r.getObject(2,Long.class),r.getString(3),r.getString(4),r.getString(5),r.getLong(6),null));}
        }
        Actor sensor=new Actor(Role.SYSTEM,"SENSOR");
        for(Source s:sources){
            String summary="Sensor incident: "+s.kind().replace('_',' ')+" · "+s.plate();
            long id=insert(c,run,s.id(),s.session(),"SENSOR",s.kind(),s.spot(),s.plate(),summary,"SENSOR",s.detected(),at,s.resolved());
            event(c,"SENSOR-CASE-"+run+"-"+s.id(),hash(run,s.id()),load(c,run,id),at,"SENSOR_REPORT","CREATED",sensor,"BOTH","NONE",summary);
        }
        record Resolved(long id,long at) { }
        var resolved=new ArrayList<Resolved>();
        try(var q=c.prepareStatement("""
                SELECT k.case_id,COALESCE(v.resolved_at,CASE WHEN v.violation_type='UNAUTHORIZED_PARKING' THEN s.left_spot_at END) FROM parking_simulation.security_case k
                JOIN parking_simulation.sim_violation v ON v.violation_id=k.source_violation_id AND v.run_id=k.run_id
                JOIN parking_simulation.sim_session s ON s.session_id=k.session_id
                WHERE k.run_id=? AND k.source_resolved_at IS NULL AND COALESCE(v.resolved_at,CASE WHEN v.violation_type='UNAUTHORIZED_PARKING' THEN s.left_spot_at END)<=?
                ORDER BY k.case_id
                """)) {
            q.setLong(1,run);q.setLong(2,at);try(var r=q.executeQuery()){while(r.next())resolved.add(new Resolved(r.getLong(1),r.getLong(2)));}
        }
        for(Resolved r:resolved){
            Case old=load(c,run,r.id());
            try(var q=c.prepareStatement("UPDATE parking_simulation.security_case SET source_resolved_at=?,revision=revision+1,updated_at=? WHERE case_id=? AND run_id=?")){
                q.setLong(1,r.at());q.setLong(2,at);q.setLong(3,r.id());q.setLong(4,run);q.executeUpdate();
            }
            event(c,"SENSOR-CLEAR-"+r.id()+"-"+r.at(),hash(run,r.id(),r.at()),load(c,run,r.id()),at,"SOURCE_RESOLVED","UPDATED",sensor,"BOTH",old.state().name(),
                    "Sensor condition cleared. Field feedback and control-center review are still required; existing fines are unchanged.");
        }
    }

    public Page page(Actor actor,Filter filter) throws SQLException {
        actor(actor);
        try(var c=connections.open()) {
            read(c);Clock clock=clock(c,false);
            String where=" WHERE run_id=?"; var values=new ArrayList<Object>();values.add(clock.run());
            if(!filter.state().equals("ALL")){where+=" AND state=?";values.add(filter.state());}
            if(filter.mine()){where+=" AND (assigned_agent=? OR created_by=?)";values.add(actor.id());values.add(actor.id());}
            if(filter.search().matches("#[1-9][0-9]*")){
                where+=" AND CAST(case_id AS CHAR)=?";values.add(filter.search().substring(1));
            }else if(!filter.search().isEmpty()){
                where+=" AND (UPPER(spot_id) LIKE ? ESCAPE '!' OR UPPER(observed_plate) LIKE ? ESCAPE '!' OR CAST(case_id AS CHAR)=?)";
                String term="%"+filter.search().toUpperCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
                values.add(term);values.add(term);values.add(filter.search());
            }
            long total;
            try(var q=c.prepareStatement("SELECT COUNT(*) FROM parking_simulation.security_case"+where)){bind(q,values);try(var r=q.executeQuery()){r.next();total=r.getLong(1);}}
            var rows=new ArrayList<Case>();
            try(var q=c.prepareStatement("SELECT "+COLUMNS+" FROM parking_simulation.security_case"+where+" ORDER BY updated_at DESC,case_id DESC LIMIT ? OFFSET ?")){
                bind(q,values);q.setInt(values.size()+1,filter.size());q.setLong(values.size()+2,(long)filter.page()*filter.size());
                try(var r=q.executeQuery()){while(r.next())rows.add(incident(r));}
            }
            long open=0,review=0,closed=0;
            try(var q=c.prepareStatement("SELECT state,COUNT(*) FROM parking_simulation.security_case WHERE run_id=? GROUP BY state")){
                q.setLong(1,clock.run());try(var r=q.executeQuery()){while(r.next()){if(r.getString(1).equals("CLOSED"))closed+=r.getLong(2);else{open+=r.getLong(2);if(r.getString(1).equals("AWAITING_REVIEW"))review=r.getLong(2);}}}
            }
            c.commit();return new Page(clock.run(),clock.at(),List.copyOf(rows),total,open,review,closed);
        }
    }
    public Detail detail(long expectedRun,long id) throws SQLException {
        try(var c=connections.open()){
            read(c);Clock clock=clock(c,false);if(clock.run()!=expectedRun)throw new SQLException("Run changed; refresh cases");
            Case incident=load(c,clock.run(),id);var rows=new ArrayList<Event>();
            try(var q=c.prepareStatement("SELECT operation_id,virtual_at,event_type,result,actor_role,actor_id,old_state,new_state,revision,message FROM parking_simulation.security_case_event WHERE run_id=? AND case_id=? ORDER BY virtual_at DESC,sequence_no DESC LIMIT 100")){
                q.setLong(1,clock.run());q.setLong(2,id);
                try(var r=q.executeQuery()){while(r.next())rows.add(new Event(r.getString(1),r.getLong(2),r.getString(3),r.getString(4),Role.valueOf(r.getString(5)),r.getString(6),r.getString(7),r.getString(8),r.getLong(9),r.getString(10)));}
            }
            c.commit();return new Detail(incident,List.copyOf(rows));
        }
    }
    public List<Notice> notices() throws SQLException {
        try(var c=connections.open()){
            read(c);Clock clock=clock(c,false);var rows=new ArrayList<Notice>();
            for(String recipient:List.of("CONTROL_CENTER","MOBILE_SECURITY")){
                try(var q=c.prepareStatement("""
                        SELECT e.case_id,e.virtual_at,e.event_type,e.recipient,e.actor_id,k.spot_id,k.observed_plate,e.new_state,e.message
                        FROM parking_simulation.security_case_event e JOIN parking_simulation.security_case k ON k.case_id=e.case_id AND k.run_id=e.run_id
                        WHERE e.run_id=? AND e.result<>'DENIED' AND e.recipient IN (?, 'BOTH') ORDER BY e.virtual_at DESC,e.sequence_no DESC LIMIT 8
                        """)) {
                    q.setLong(1,clock.run());q.setString(2,recipient);
                    try(var r=q.executeQuery()){while(r.next())rows.add(new Notice(r.getLong(1),r.getLong(2),r.getString(3),recipient,r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9)));}
                }
            }
            try(var q=c.prepareStatement("""
                    SELECT zone_id,detected_at,recipient,occupied_or_committed,capacity
                    FROM parking_simulation.sim_zone_notice WHERE run_id=? ORDER BY notice_id DESC LIMIT 16
                    """)) {
                q.setLong(1,clock.run());
                try(var r=q.executeQuery()){
                    while(r.next()){
                        String zone=r.getString(1);
                        String message=String.format(Locale.ROOT,"Zone %s reached %.1f%% load (%d of %d spaces parked or committed).",
                                zone,100.0*r.getInt(4)/r.getInt(5),r.getInt(4),r.getInt(5));
                        rows.add(new Notice(0,r.getLong(2),ZONE_OCCUPANCY_WARNING,r.getString(3),"SYSTEM",zone,"","",message));
                    }
                }
            }
            c.commit();return List.copyOf(rows);
        }
    }

    @FunctionalInterface private interface Work { Result run(Connection c,Clock clock) throws SQLException; }
    private Result write(long expectedRun,Work work) throws SQLException {
        try(var c=connections.open()){
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);
            try {Clock clock=clock(c,true);if(clock.run()!=expectedRun)throw new SQLException("Run changed; refresh before reporting or acting");Result r=work.run(c,clock);c.commit();return r;}
            catch(SQLException|RuntimeException error){try{c.rollback();}catch(SQLException e){error.addSuppressed(e);}throw error;}
        }
    }
    private Clock clock(Connection c,boolean lock) throws SQLException {
        try(var q=c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC LIMIT 1"+(lock?" FOR UPDATE":""))){
            q.setString(1,airport);try(var r=q.executeQuery()){if(!r.next())throw new SQLException("No simulation for this airport/layout");return new Clock(r.getLong(1),r.getLong(2));}
        }
    }
    private static void requireRun(Connection c,long run,long at) throws SQLException {
        if(c.getAutoCommit())throw new SQLException("Security synchronization requires an airport transaction");
        try(var q=c.prepareStatement("""
                SELECT r.virtual_at FROM parking_simulation.sim_run r WHERE r.run_id=? AND r.layout_database=DATABASE()
                  AND r.run_id=(SELECT MAX(x.run_id) FROM parking_simulation.sim_run x WHERE x.layout_database=DATABASE() AND x.airport_id=r.airport_id) FOR UPDATE
                """)){
            q.setLong(1,run);try(var r=q.executeQuery()){if(!r.next()||r.getLong(1)>at)throw new SQLException("Security run/clock mismatch");}
        }
    }
    private Result replay(Connection c,String operation,String payload) throws SQLException {
        try(var q=c.prepareStatement("""
                SELECT e.payload_hash,e.result,e.case_id,e.run_id,e.virtual_at,e.message,r.layout_database,r.airport_id
                FROM parking_simulation.security_case_event e JOIN parking_simulation.sim_run r ON r.run_id=e.run_id WHERE e.operation_id=?
                """)){
            q.setString(1,operation);try(var r=q.executeQuery()){
                if(!r.next())return null;
                if(!r.getString(1).equals(payload)||!r.getString(7).equals(c.getCatalog())||!r.getString(8).equals(airport))throw new SQLException("Operation ID reused for a different security request");
                return new Result(operation,r.getString(2),r.getLong(3),r.getLong(4),r.getLong(5),r.getString(6));
            }
        }
    }
    private static Result event(Connection c,String operation,String hash,Case b,long at,String type,String status,Actor actor,String recipient,String old,String message) throws SQLException {
        try(var q=c.prepareStatement("""
                INSERT INTO parking_simulation.security_case_event(operation_id,payload_hash,case_id,run_id,virtual_at,event_type,result,actor_role,actor_id,recipient,old_state,new_state,revision,message)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """)){
            q.setString(1,operation);q.setString(2,hash);q.setLong(3,b.id());q.setLong(4,b.run());q.setLong(5,at);q.setString(6,type);q.setString(7,status);q.setString(8,actor.role().name());q.setString(9,actor.id());
            q.setString(10,recipient);q.setString(11,old);q.setString(12,b.state().name());q.setLong(13,b.revision());q.setString(14,message);q.executeUpdate();
        }
        return new Result(operation,status,b.id(),b.run(),at,message);
    }
    private static Case load(Connection c,long run,long id) throws SQLException {
        try(var q=c.prepareStatement("SELECT "+COLUMNS+" FROM parking_simulation.security_case WHERE run_id=? AND case_id=?")){
            q.setLong(1,run);q.setLong(2,id);try(var r=q.executeQuery()){if(!r.next())throw new SQLException("Case not found in this airport/run");return incident(r);}
        }
    }
    private static Case incident(ResultSet r) throws SQLException {
        String outcome=r.getString(16);
        return new Case(r.getLong(1),r.getLong(2),r.getObject(3,Long.class),r.getObject(4,Long.class),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getString(10),r.getLong(11),r.getLong(12),r.getObject(13,Long.class),State.valueOf(r.getString(14)),r.getString(15),outcome==null?null:Outcome.valueOf(outcome),r.getString(17),r.getLong(18),r.getLong(19));
    }
    private static long insert(Connection c,long run,Long violation,Long session,String origin,String category,String spot,String plate,String summary,String reporter,long observed,long at,Long resolved) throws SQLException {
        try(var q=c.prepareStatement("""
                INSERT INTO parking_simulation.security_case(run_id,source_violation_id,session_id,origin,category,spot_id,observed_plate,summary,created_by,observed_at,created_at,source_resolved_at,state,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'NEW',?)
                """,Statement.RETURN_GENERATED_KEYS)){
            q.setLong(1,run);q.setObject(2,violation);q.setObject(3,session);q.setString(4,origin);q.setString(5,category);q.setString(6,spot);q.setString(7,plate);q.setString(8,summary);q.setString(9,reporter);q.setLong(10,observed);q.setLong(11,at);q.setObject(12,resolved);q.setLong(13,at);q.executeUpdate();
            try(var r=q.getGeneratedKeys()){if(!r.next())throw new SQLException("Missing security case ID");return r.getLong(1);}
        }
    }
    private static Long matchingSession(Connection c,long run,String spot,String plate) throws SQLException {
        if(plate.isEmpty())return null;
        try(var q=c.prepareStatement("""
                SELECT s.session_id FROM parking_simulation.sim_session s WHERE s.run_id=? AND UPPER(s.plate)=?
                  AND s.state IN ('PENDING','PARKED','LEFT_SPOT') AND (s.spot_id=? OR EXISTS
                  (SELECT 1 FROM parking_simulation.sim_violation v WHERE v.run_id=s.run_id AND v.arrival_number=s.arrival_number AND v.observed_spot_id=? AND v.resolved_at IS NULL)) LIMIT 2
                """)){
            q.setLong(1,run);q.setString(2,plate);q.setString(3,spot);q.setString(4,spot);
            try(var r=q.executeQuery()){if(!r.next())return null;long id=r.getLong(1);return r.next()?null:id;}
        }
    }
    private static boolean sourceResolved(Connection c,long run,long violation,long at) throws SQLException {
        try(var q=c.prepareStatement("""
                SELECT COALESCE(v.resolved_at,CASE WHEN v.violation_type='UNAUTHORIZED_PARKING' THEN s.left_spot_at END)
                FROM parking_simulation.sim_violation v JOIN parking_simulation.sim_session s USING (run_id,arrival_number)
                WHERE v.run_id=? AND v.violation_id=?
                """)){
            q.setLong(1,run);q.setLong(2,violation);try(var r=q.executeQuery()){if(!r.next())return false;Long resolved=r.getObject(1,Long.class);return resolved!=null&&resolved<=at;}
        }
    }
    private static void read(Connection c) throws SQLException {c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);}
    private static void bind(PreparedStatement q,List<Object> values)throws SQLException{for(int i=0;i<values.size();i++)q.setObject(i+1,values.get(i));}
    private static void actor(Actor actor){if(!ACTORS.contains(actor))throw new IllegalArgumentException("Choose a local demonstration identity");}
    private static String id(String value,int max){if(value==null||value.isBlank()||!value.equals(value.strip())||value.length()>max)throw new IllegalArgumentException("Invalid identifier");return value;}
    private static String optionalPlate(String text){text=text==null?"":text.strip().toUpperCase(Locale.ROOT);if(text.length()>24)throw new IllegalArgumentException("Plate must contain at most 24 characters");return text;}
    private static String note(String text){text=text==null?"":text.strip();if(text.isEmpty()||text.length()>500)throw new IllegalArgumentException("Enter a report/action note of 1–500 characters");return text;}
    private static String hash(Object...parts){
        StringBuilder text=new StringBuilder();for(Object part:parts){String s=String.valueOf(part);text.append(s.length()).append(':').append(s);}
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
