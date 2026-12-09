package org.example.security;

import static org.example.security.Accessibility.*;
import static org.example.security.SecurityOperations.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import org.example.settlement.SettlementService.Connections;

/** Local, fictional permit register. Patrol evidence and reviewed penalties commit with the security journal. */
public final class AccessibilityService {
    public static final String CATEGORY="ACCESSIBILITY_CHECK";
    private final Connections connections;
    private final String airport;
    private final BigDecimal fine;
    private final String currency,policy;
    private record Clock(long run,long at) { }
    public AccessibilityService(Connections connections,String airport){
        this.connections=Objects.requireNonNull(connections);this.airport=id(airport,191);
        var p=new Properties();try(var input=AccessibilityService.class.getResourceAsStream("/accessibility-policy.properties")){
            if(input==null)throw new IOException("Missing accessibility policy");p.load(input);
            fine=new BigDecimal(p.getProperty("unauthorized.use.fine")).setScale(2,java.math.RoundingMode.UNNECESSARY);
            currency=id(p.getProperty("currency"),3);policy=id(p.getProperty("policy.id"),64);
            if(fine.signum()<=0||fine.precision()>28||!currency.matches("[A-Z]{3}"))throw new IllegalArgumentException("Invalid demonstration fine");
        }catch(IOException e){throw new IllegalStateException(e);}
    }

    public Accessibility.Result grant(String operation,long run,Actor actor,long session,String reference,long seconds,String explanation)throws SQLException{
        String ref=id(reference,64),note=note(explanation);if(seconds<1||seconds>366L*86400)throw new IllegalArgumentException("Permit duration must be 1 second to 366 days");
        return write(operation,run,actor,"GRANT",hash(session,ref,seconds,note),(c,t)->{
            center(actor);Vehicle v=vehicle(c,t.run(),session);if(!v.verified())throw new Denied("Vehicle identity is not verified");
            return issue(c,t,actor,v.user(),v.plate(),ref,seconds,note);
        });
    }
    public Accessibility.Result grantRegistered(String operation,long run,Actor actor,String plate,String reference,long seconds,String explanation)throws SQLException{
        String observed=id(plate,24),ref=id(reference,64),note=note(explanation);
        if(seconds<1||seconds>366L*86400)throw new IllegalArgumentException("Permit duration must be 1 second to 366 days");
        return write(operation,run,actor,"PREREGISTER",hash(observed,ref,seconds,note),(c,t)->{
            center(actor);
            try(var q=c.prepareStatement("SELECT user_id,identity_active FROM parking_simulation.sim_driver WHERE run_id=? AND license_plate=?")){
                q.setLong(1,t.run());q.setString(2,observed);try(var r=q.executeQuery()){
                    if(!r.next()||!r.getBoolean(2))throw new Denied("No active registered vehicle matches this plate in the current run");
                    return issue(c,t,actor,r.getString(1),observed,ref,seconds,note);
                }
            }
        });
    }
    private Accessibility.Result issue(Connection c,Clock t,Actor actor,String user,String plate,String ref,long seconds,String note)throws SQLException{
        try(var q=c.prepareStatement("SELECT 1 FROM parking_simulation.accessibility_permit WHERE run_id=? AND permit_ref=?")){
            q.setLong(1,t.run());q.setString(2,ref);try(var r=q.executeQuery()){if(r.next())throw new Denied("Permit reference already exists; use a new reference");}
        }
        try(var q=c.prepareStatement("INSERT INTO parking_simulation.accessibility_permit(run_id,permit_ref,user_id,plate,valid_from,valid_until,issued_by) VALUES (?,?,?,?,?,?,?)")){
            q.setLong(1,t.run());q.setString(2,ref);q.setString(3,user);q.setString(4,plate);q.setLong(5,t.at());q.setLong(6,Math.addExact(t.at(),seconds));q.setString(7,actor.id());q.executeUpdate();
        }
        return new Accessibility.Result("GRANTED",null,null,"Demo permit "+ref+" issued for "+plate+". "+note);
    }
    public Accessibility.Result revoke(String operation,long run,Actor actor,String reference,long revision,String explanation)throws SQLException{
        String ref=id(reference,64),note=note(explanation);
        return write(operation,run,actor,"REVOKE",hash(ref,revision,note),(c,t)->{
            center(actor);
            try(var q=c.prepareStatement("UPDATE parking_simulation.accessibility_permit SET revoked_at=?,revision=revision+1 WHERE run_id=? AND permit_ref=? AND revision=? AND revoked_at IS NULL")){
                q.setLong(1,t.at());q.setLong(2,t.run());q.setString(3,ref);q.setLong(4,revision);
                if(q.executeUpdate()!=1)throw new Denied("Permit missing, already revoked or changed; refresh first");
            }
            return new Accessibility.Result("REVOKED",null,null,"Demo permit "+ref+" revoked. "+note);
        });
    }
    public Accessibility.Result report(String operation,long run,Actor actor,long session,String spot,String plate,String explanation)throws SQLException{
        String bay=id(spot,191),observed=id(plate,24),note=note(explanation);
        return write(operation,run,actor,"REPORT",hash(session,bay,observed,note),(c,t)->{
            patrol(actor);Vehicle v=present(c,t.run(),session,bay,observed);
            try(var q=c.prepareStatement("SELECT case_id FROM parking_simulation.security_case WHERE run_id=? AND session_id=? AND category=? AND state<>'CLOSED' ORDER BY case_id DESC LIMIT 1")){
                q.setLong(1,t.run());q.setLong(2,session);q.setString(3,CATEGORY);try(var r=q.executeQuery()){if(r.next())return new Accessibility.Result("EXISTING",r.getLong(1),null,"An open accessibility case already exists for this vehicle");}
            }
            long caseId=SecurityService.accessibilityReport(c,t.run(),t.at(),actor,v,note);
            return new Accessibility.Result("CREATED",caseId,null,"Accessibility inspection reported; control center must assign a patrol");
        });
    }
    public Accessibility.Result inspect(String operation,long run,Actor actor,long caseId,long revision,String presented,String evidence)throws SQLException{
        String ref=presented==null?"":presented.strip();if(ref.length()>64)throw new IllegalArgumentException("Permit reference is too long");String note=note(evidence);
        return write(operation,run,actor,"CHECK",hash(caseId,revision,ref,note),(c,t)->{
            patrol(actor);Case k=SecurityService.accessibilityCase(c,t.run(),caseId);
            if(k.revision()!=revision||k.state()!=State.IN_PROGRESS||!actor.id().equals(k.assigned()))throw new Denied("Only the assigned patrol can check the current in-progress case; refresh first");
            Vehicle v=present(c,t.run(),k.session(),k.spot(),k.plate());
            Assessment a=assess(c,t.run(),v.user(),v.plate(),v.verified(),ref,t.at());long checkId;
            try(var q=c.prepareStatement("""
                    INSERT INTO parking_simulation.accessibility_check(run_id,case_id,session_id,spot_id,plate,observed_at,checked_by,presented_ref,finding,explanation,registry_hash,evidence)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                    """,Statement.RETURN_GENERATED_KEYS)){
                q.setLong(1,t.run());q.setLong(2,caseId);q.setLong(3,v.session());q.setString(4,v.spot());q.setString(5,v.plate());q.setLong(6,t.at());q.setString(7,actor.id());q.setString(8,ref);
                q.setString(9,a.finding().name());q.setString(10,a.reason());q.setString(11,a.fingerprint());q.setString(12,note);q.executeUpdate();try(var r=q.getGeneratedKeys()){r.next();checkId=r.getLong(1);}
            }
            SecurityService.accessibilityEvent(c,k,t.at(),actor,operation,"ELIGIBILITY_CHECK",State.AWAITING_REVIEW,
                    a.finding()==Finding.NEEDS_REVIEW?Outcome.NEEDS_SUPPORT:Outcome.RESOLVED,a.finding()+". "+a.reason()+" "+note,"CONTROL_CENTER");
            return new Accessibility.Result("CHECKED",caseId,checkId,a.finding()+" · "+a.reason()+" · Awaiting control-center review");
        });
    }
    public Accessibility.Result review(String operation,long run,Actor actor,long caseId,long revision,long checkId,String explanation)throws SQLException{
        String note=note(explanation);
        return write(operation,run,actor,"REVIEW",hash(caseId,revision,checkId,note),(c,t)->{
            center(actor);Case k=SecurityService.accessibilityCase(c,t.run(),caseId);
            if(k.revision()!=revision||k.state()!=State.AWAITING_REVIEW)throw new Denied("Case changed or is not awaiting review");
            Check check=latest(c,t.run(),caseId);
            if(check==null||check.id()!=checkId||check.reviewedAt()!=null)throw new Denied("Check changed or has already been reviewed");
            Vehicle v=vehicle(c,t.run(),check.session());
            if(v.state().equals("EXITED")||hasPassage(c,v.session()))throw new Denied("Vehicle has already passed the exit; no new fine can be imposed");
            Assessment now=assess(c,t.run(),v.user(),v.plate(),v.verified(),check.presented(),check.at());
            String fingerprint;
            try(var q=c.prepareStatement("SELECT registry_hash FROM parking_simulation.accessibility_check WHERE check_id=?")){q.setLong(1,checkId);try(var r=q.executeQuery()){r.next();fingerprint=r.getString(1);}}
            if(!fingerprint.equals(now.fingerprint()))throw new Denied("Credential registry changed; return this case for another field check");
            if(check.finding()==Finding.NEEDS_REVIEW)throw new Denied("Unknown credential or identity needs investigation; return for follow-up");
            Long penalty=null;
            if(check.finding()==Finding.UNAUTHORIZED){
                try(var q=c.prepareStatement("SELECT penalty_id FROM parking_simulation.accessibility_penalty WHERE session_id=? AND run_id=?")){
                    q.setLong(1,v.session());q.setLong(2,t.run());try(var r=q.executeQuery()){if(r.next())penalty=r.getLong(1);}
                }
                if(penalty==null)try(var q=c.prepareStatement("""
                        INSERT INTO parking_simulation.accessibility_penalty(run_id,session_id,case_id,check_id,spot_id,plate,amount,currency,policy_id,confirmed_at,confirmed_by)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?)
                        """,Statement.RETURN_GENERATED_KEYS)){
                    q.setLong(1,t.run());q.setLong(2,v.session());q.setLong(3,caseId);q.setLong(4,checkId);q.setString(5,check.spot());q.setString(6,v.plate());q.setBigDecimal(7,fine);q.setString(8,currency);q.setString(9,policy);q.setLong(10,t.at());q.setString(11,actor.id());q.executeUpdate();
                    try(var r=q.getGeneratedKeys()){r.next();penalty=r.getLong(1);}
                }
            }
            try(var q=c.prepareStatement("UPDATE parking_simulation.accessibility_check SET reviewed_by=?,reviewed_at=?,review_note=? WHERE check_id=? AND reviewed_at IS NULL")){
                q.setString(1,actor.id());q.setLong(2,t.at());q.setString(3,note);q.setLong(4,checkId);if(q.executeUpdate()!=1)throw new SQLException("Review changed concurrently");
            }
            String message=penalty==null?"Eligibility accepted; no accessibility fine.":"Unauthorized use confirmed. Fine #"+penalty+" is payable digitally at exit (once per parking session).";
            SecurityService.accessibilityEvent(c,k,t.at(),actor,operation,"ELIGIBILITY_REVIEW",State.AWAITING_REVIEW,k.outcome(),message+" "+note,"BOTH");
            return new Accessibility.Result(penalty==null?"VERIFIED":"FINE_CONFIRMED",caseId,penalty,message);
        });
    }

    public Snapshot snapshot()throws SQLException{
        try(var c=connections.open()){
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);Clock t=clock(c,false);
            var vehicles=new ArrayList<Vehicle>();
            try(var q=c.prepareStatement("""
                    SELECT s.session_id,s.user_id,s.plate,p.spot_id,s.state,s.identity_verified
                    FROM parking_simulation.sim_session s JOIN mia_parking_spot p ON p.spot_id=COALESCE(
                      (SELECT v.observed_spot_id FROM parking_simulation.sim_violation v WHERE v.run_id=s.run_id AND v.arrival_number=s.arrival_number
                       AND v.violation_type='UNAUTHORIZED_PARKING' AND v.resolved_at IS NULL LIMIT 1),s.spot_id)
                    WHERE s.run_id=? AND s.state='PARKED' AND p.is_accessible ORDER BY p.spot_id,s.session_id LIMIT 200
                    """)){
                q.setLong(1,t.run());try(var r=q.executeQuery()){while(r.next())vehicles.add(vehicle(r));}
            }
            var permits=new ArrayList<Permit>();try(var q=c.prepareStatement("SELECT permit_ref,user_id,plate,valid_from,valid_until,revoked_at,revision FROM parking_simulation.accessibility_permit WHERE run_id=? ORDER BY valid_until DESC,permit_ref LIMIT 200")){
                q.setLong(1,t.run());try(var r=q.executeQuery()){while(r.next())permits.add(permit(r));}
            }
            var checks=new ArrayList<Check>();try(var q=c.prepareStatement("SELECT * FROM parking_simulation.accessibility_check WHERE run_id=? ORDER BY check_id DESC LIMIT 100")){
                q.setLong(1,t.run());try(var r=q.executeQuery()){while(r.next())checks.add(check(r));}
            }
            c.commit();return new Snapshot(t.run(),t.at(),List.copyOf(vehicles),List.copyOf(permits),List.copyOf(checks),fine,currency,policy);
        }
    }
    /** A departed vehicle cannot be inspected retroactively. Center may resolve a genuinely inconclusive hold. */
    public Accessibility.Result dismiss(String operation,long run,Actor actor,long caseId,long revision,String explanation)throws SQLException{
        String note=note(explanation);
        return write(operation,run,actor,"DISMISS",hash(caseId,revision,note),(c,t)->{
            center(actor);Case k=SecurityService.accessibilityCase(c,t.run(),caseId);
            if(k.revision()!=revision||k.state()==State.CLOSED)throw new Denied("Case changed or is already closed");
            Vehicle v=vehicle(c,t.run(),k.session());
            if(!v.state().equals("LEFT_SPOT"))throw new Denied("This resolution is only for vehicles that have left their bay and have not exited");
            Check check=latest(c,t.run(),caseId);
            if(check!=null&&check.reviewedAt()!=null)throw new Denied("The finding was already reviewed; close through the normal case workflow");
            if(check!=null&&check.finding()!=Finding.NEEDS_REVIEW){
                Assessment current=assess(c,t.run(),v.user(),v.plate(),v.verified(),check.presented(),check.at());
                try(var q=c.prepareStatement("SELECT registry_hash FROM parking_simulation.accessibility_check WHERE check_id=?")){
                    q.setLong(1,check.id());try(var r=q.executeQuery()){r.next();if(current.fingerprint().equals(r.getString(1)))throw new Denied("A conclusive field finding exists; review it instead");}
                }
            }
            SecurityService.accessibilityEvent(c,k,t.at(),actor,operation,"ACCESS_DISMISS",State.CLOSED,Outcome.NOT_FOUND,
                    "Departed-bay inspection closed as inconclusive; no accessibility fine added. "+note,"BOTH");
            return new Accessibility.Result("DISMISSED",caseId,null,"Inconclusive departed-bay hold resolved; existing charges remain unchanged");
        });
    }
    public List<Check> checks(long expectedRun,long caseId)throws SQLException{
        try(var c=connections.open()){
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            Clock t=clock(c,false);if(t.run()!=expectedRun)throw new SQLException("Run changed; refresh accessibility checks");
            SecurityService.accessibilityCase(c,t.run(),caseId);var result=new ArrayList<Check>();
            try(var q=c.prepareStatement("SELECT * FROM parking_simulation.accessibility_check WHERE run_id=? AND case_id=? ORDER BY check_id DESC LIMIT 100")){
                q.setLong(1,t.run());q.setLong(2,caseId);try(var r=q.executeQuery()){while(r.next())result.add(check(r));}
            }
            c.commit();return List.copyOf(result);
        }
    }
    public static boolean authorized(Connection c,long run,String user,String plate,long at)throws SQLException{
        if(!AccessibilitySchema.enabled())return true;
        return assess(c,run,user,plate,true,"",at).finding()==Finding.ELIGIBLE;
    }
    public static boolean reviewed(Connection c,long run,long caseId)throws SQLException{Check check=latest(c,run,caseId);return check!=null&&check.reviewedAt()!=null;}
    public static boolean pendingReview(Connection c,long run,long session)throws SQLException{
        if(!AccessibilitySchema.enabled())return false;
        try(var q=c.prepareStatement("""
                SELECT 1 FROM parking_simulation.security_case k WHERE k.run_id=? AND k.session_id=? AND k.category=? AND k.state<>'CLOSED'
                  AND (k.state<>'AWAITING_REVIEW' OR NOT EXISTS(SELECT 1 FROM parking_simulation.accessibility_check a
                    WHERE a.case_id=k.case_id AND a.check_id=(SELECT MAX(b.check_id) FROM parking_simulation.accessibility_check b WHERE b.case_id=k.case_id)
                      AND a.reviewed_at IS NOT NULL)) LIMIT 1
                """)){
            q.setLong(1,run);q.setLong(2,session);q.setString(3,CATEGORY);try(var r=q.executeQuery()){return r.next();}
        }
    }
    private static Assessment assess(Connection c,long run,String user,String plate,boolean identity,String presented,long at)throws SQLException{
        var candidates=new ArrayList<Permit>();
        try(var q=c.prepareStatement("SELECT permit_ref,user_id,plate,valid_from,valid_until,revoked_at,revision FROM parking_simulation.accessibility_permit WHERE run_id=? AND ((user_id=? AND plate=?) OR permit_ref=?) ORDER BY permit_ref")){
            q.setLong(1,run);q.setString(2,user);q.setString(3,plate);q.setString(4,presented);try(var r=q.executeQuery()){while(r.next())candidates.add(permit(r));}
        }
        String fingerprint=hash(identity,user,plate,candidates);
        if(!identity)return new Assessment(Finding.NEEDS_REVIEW,"Vehicle identity has not been verified",fingerprint);
        List<Permit> offered=presented.isEmpty()?candidates:candidates.stream().filter(p->p.reference().equals(presented)).toList();
        if(!presented.isEmpty()&&offered.isEmpty())return new Assessment(Finding.NEEDS_REVIEW,"Presented reference is not in the demo registry",fingerprint);
        if(offered.stream().anyMatch(p->p.user().equals(user)&&p.plate().equals(plate)&&p.from()<=at&&at<p.until()&&(p.revokedAt()==null||p.revokedAt()>at)))
            return new Assessment(Finding.ELIGIBLE,"Valid registered permit matches the user and vehicle",fingerprint);
        return new Assessment(Finding.UNAUTHORIZED,offered.isEmpty()?"Patrol reported no credential and no registered permit exists":"Permit is expired, revoked, not yet valid or belongs to another user/vehicle",fingerprint);
    }
    private static Vehicle present(Connection c,long run,long session,String spot,String plate)throws SQLException{
        Vehicle v=vehicle(c,run,session);
        if(!v.state().equals("PARKED")||!v.plate().equals(plate))throw new Denied("Observed plate does not match a currently parked vehicle");
        String actual=v.spot();try(var q=c.prepareStatement("SELECT observed_spot_id FROM parking_simulation.sim_violation WHERE run_id=? AND arrival_number=(SELECT arrival_number FROM parking_simulation.sim_session WHERE session_id=?) AND violation_type='UNAUTHORIZED_PARKING' AND resolved_at IS NULL LIMIT 1")){
            q.setLong(1,run);q.setLong(2,session);try(var r=q.executeQuery()){if(r.next())actual=r.getString(1);}
        }
        if(!Objects.equals(actual,spot))throw new Denied("Vehicle is no longer observed in this bay; refresh first");
        try(var q=c.prepareStatement("SELECT is_accessible FROM mia_parking_spot WHERE spot_id=?")){q.setString(1,spot);try(var r=q.executeQuery()){if(!r.next()||!r.getBoolean(1))throw new Denied("The observed bay is not an accessibility bay");}}
        return new Vehicle(session,v.user(),v.plate(),spot,v.state(),v.verified());
    }
    private static Vehicle vehicle(Connection c,long run,long session)throws SQLException{
        try(var q=c.prepareStatement("SELECT session_id,user_id,plate,spot_id,state,identity_verified FROM parking_simulation.sim_session WHERE run_id=? AND session_id=?")){
            q.setLong(1,run);q.setLong(2,session);try(var r=q.executeQuery()){if(!r.next())throw new Denied("Vehicle session is not in this airport/run");return vehicle(r);}
        }
    }
    private static Vehicle vehicle(ResultSet r)throws SQLException{return new Vehicle(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6));}
    private static Permit permit(ResultSet r)throws SQLException{return new Permit(r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getLong(5),r.getObject(6,Long.class),r.getLong(7));}
    private static Check check(ResultSet r)throws SQLException{return new Check(r.getLong("check_id"),r.getLong("case_id"),r.getLong("session_id"),r.getString("spot_id"),r.getString("plate"),r.getLong("observed_at"),r.getString("checked_by"),r.getString("presented_ref"),Finding.valueOf(r.getString("finding")),r.getString("explanation"),r.getString("evidence"),r.getString("reviewed_by"),r.getObject("reviewed_at",Long.class));}
    private static Check latest(Connection c,long run,long caseId)throws SQLException{
        try(var q=c.prepareStatement("SELECT * FROM parking_simulation.accessibility_check WHERE run_id=? AND case_id=? ORDER BY check_id DESC LIMIT 1")){
            q.setLong(1,run);q.setLong(2,caseId);try(var r=q.executeQuery()){return r.next()?check(r):null;}
        }
    }
    private static boolean hasPassage(Connection c,long session)throws SQLException{
        try(var q=c.prepareStatement("SELECT 1 FROM parking_simulation.settlement_exit WHERE session_id=?")){q.setLong(1,session);try(var r=q.executeQuery()){return r.next();}}
    }
    @FunctionalInterface private interface Work{Accessibility.Result run(Connection c,Clock clock)throws SQLException;}
    private Accessibility.Result write(String operation,long run,Actor actor,String action,String data,Work work)throws SQLException{
        id(operation,80);if(!ACTORS.contains(actor))throw new IllegalArgumentException("Choose a demo identity");String fingerprint=hash(run,actor,action,data);
        try(var c=connections.open()){
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);
            try{
                Clock t=clock(c,true);if(t.run()!=run)throw new SQLException("Run changed; refresh before acting");
                try(var q=c.prepareStatement("SELECT payload_hash,status,case_id,reference_id,message FROM parking_simulation.accessibility_operation WHERE operation_id=? AND run_id=?")){
                    q.setString(1,operation);q.setLong(2,run);try(var r=q.executeQuery()){if(r.next()){
                        if(!fingerprint.equals(r.getString(1)))throw new SQLException("Operation ID reused with different accessibility data");
                        var result=new Accessibility.Result(r.getString(2),r.getObject(3,Long.class),r.getObject(4,Long.class),r.getString(5));c.commit();return result;
                    }}
                }
                Accessibility.Result result;try{result=work.run(c,t);}catch(Denied denied){result=new Accessibility.Result("DENIED",null,null,denied.getMessage());}
                try(var q=c.prepareStatement("INSERT INTO parking_simulation.accessibility_operation(operation_id,run_id,payload_hash,action,actor_id,virtual_at,status,case_id,reference_id,message) VALUES (?,?,?,?,?,?,?,?,?,?)")){
                    q.setString(1,operation);q.setLong(2,run);q.setString(3,fingerprint);q.setString(4,action);q.setString(5,actor.id());q.setLong(6,t.at());q.setString(7,result.status());q.setObject(8,result.caseId());q.setObject(9,result.reference());q.setString(10,result.message());q.executeUpdate();
                }
                c.commit();return result;
            }catch(SQLException|RuntimeException e){try{c.rollback();}catch(SQLException r){e.addSuppressed(r);}throw e;}
        }
    }
    private Clock clock(Connection c,boolean lock)throws SQLException{
        try(var q=c.prepareStatement("SELECT run_id,virtual_at FROM parking_simulation.sim_run WHERE layout_database=DATABASE() AND airport_id=? ORDER BY run_id DESC LIMIT 1"+(lock?" FOR UPDATE":""))){
            q.setString(1,airport);try(var r=q.executeQuery()){if(!r.next())throw new SQLException("No simulation in this airport/layout");return new Clock(r.getLong(1),r.getLong(2));}
        }
    }
    private static void center(Actor a){if(a.role()!=Role.CONTROL_CENTER)throw new Denied("Only control center manages credentials and reviews findings");}
    private static void patrol(Actor a){if(a.role()!=Role.MOBILE_SECURITY)throw new Denied("Only mobile security performs field inspections");}
    private static String id(String s,int max){if(s==null||s.isBlank()||!s.equals(s.strip())||s.length()>max)throw new IllegalArgumentException("Invalid identifier");return s;}
    private static String note(String s){s=s==null?"":s.strip();if(s.isEmpty()||s.length()>500)throw new IllegalArgumentException("Enter a note of 1–500 characters");return s;}
    private static String hash(Object... parts){
        var text=new StringBuilder();for(Object part:parts){String s=String.valueOf(part);text.append(s.length()).append(':').append(s);}
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static final class Denied extends RuntimeException{Denied(String text){super(text);}}
}
