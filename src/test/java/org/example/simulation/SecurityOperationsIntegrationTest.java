/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import org.example.simulation.demo.DemoSettlementService;

import org.example.application.ZoneOccupancyAlerts;

import static org.example.security.SecurityOperations.*;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.example.integration.MiaIntegrationFixture;
import org.example.model.User.UserType;
import org.example.model.ParkingViolation;
import org.example.security.*;
import org.example.integration.SettlementTestData;

/** Actual MySQL, original parking events and independent patrol/control-center commands. */
public final class SecurityOperationsIntegrationTest {
    private static MiaIntegrationFixture.Prepared prepared;
    private static SecurityService service;
    private static int scenarios,checks,sequence;
    private static long arrivalCounter=3_000_000;
    private static final String PREFIX=UUID.randomUUID().toString().substring(0,7);
    private record Vehicle(long id,long arrival,String spot,String plate) { }
    public static void main(String[] args)throws Exception{
        String url=System.getenv("SETTLEMENT_TEST_URL"),directory=System.getenv("SETTLEMENT_TEST_DATADIR");
        if(directory==null||!Path.of(directory).endsWith(Path.of("target","integration-it","data")))throw new IllegalStateException("An isolated integration-it database is required");
        prepared=MiaIntegrationFixture.prepare(url,directory);service=new SecurityService(prepared.repository()::openConnection,"MIA");
        if(args.length==2&&args[0].startsWith("--halt-")){halt(args[0],Long.parseLong(args[1]));return;}
        try(var p=prepared.repository().openPlayback(prepared.airport(),true)){}
        test("patrol report persists once and sends a control-center notification",SecurityOperationsIntegrationTest::report);
        test("assignment, handling, feedback, review, close and reopening retain history",SecurityOperationsIntegrationTest::workflow);
        test("control-center and assigned-patrol permissions are enforced by the service",SecurityOperationsIntegrationTest::roles);
        test("stale versions and changed operation payloads cannot overwrite a case",SecurityOperationsIntegrationTest::versions);
        test("support request must return to patrol before control-center closure",SecurityOperationsIntegrationTest::support);
        test("original wrong-parking events create a case and sensor clearance permits review",SecurityOperationsIntegrationTest::sensor);
        test("manual report associates a vehicle only when plate and bay context match",SecurityOperationsIntegrationTest::association);
        test("report journal failure rolls back case creation and allows the same request retry",SecurityOperationsIntegrationTest::rollbackReport);
        test("sensor-case journal failure rolls back original parking and violation events",SecurityOperationsIntegrationTest::rollbackSensor);
        test("concurrent assignments give one winner and reject the stale command",SecurityOperationsIntegrationTest::concurrent);
        test("security workflow and queries preserve all parking and financial records",SecurityOperationsIntegrationTest::unchanged);
        test("literal search, stable pagination, identity filters and validation",SecurityOperationsIntegrationTest::filters);
        test("forced JVM halt before commit rolls back source incident and security case",()->crash(false));
        test("forced JVM halt after commit preserves one source incident and security case",()->crash(true));
        test("airport/layout isolation, restart persistence and fresh-run separation",SecurityOperationsIntegrationTest::scope);
        test("evasion clears the bay and case source without waiving the fine",SecurityOperationsIntegrationTest::evadedParking);
        test("zone crossing warns both roles once and rearms below the threshold",SecurityOperationsIntegrationTest::zoneWarning);
        System.out.println("PASS security operations: "+scenarios+" scenarios / "+checks+" assertions");
    }
    @FunctionalInterface private interface Test{void run()throws Exception;}
    private static void test(String name,Test work)throws Exception{work.run();scenarios++;System.out.println("PASS "+name);}
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static String key(){return UUID.randomUUID().toString();}
    private static Connection connect()throws SQLException{return prepared.repository().openConnection();}
    private static long run()throws Exception{try(var c=connect()){return SettlementTestData.run(c);}}
    private static long now()throws Exception{try(var c=connect()){return SettlementTestData.now(c);}}
    private static String bay(){return prepared.airport().spots().keySet().iterator().next();}
    private static Case get(long id)throws Exception{return service.detail(run(),id).incident();}
    private static Case manual(Actor actor)throws Exception{return get(service.report(key(),run(),actor,"ASSISTANCE",bay(),"S-"+PREFIX+"-"+(++sequence),"Driver requests directions").caseId());}
    private static Result action(Case c,Actor actor,Action action,String target,Outcome outcome,String note)throws Exception{return service.act(key(),c.run(),c.id(),c.revision(),actor,action,target,outcome,note);}
    private static Case assign(Case c)throws Exception{check(action(c,CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"Please attend the reported location").status().equals("UPDATED"),"assigned by control center");return get(c.id());}
    private static Case feedback(Case c,Outcome outcome)throws Exception{
        action(c,PATROL_ONE,Action.START,null,null,"Arrived at location");c=get(c.id());
        action(c,PATROL_ONE,Action.FEEDBACK,null,outcome,"Field inspection completed: "+outcome);return get(c.id());
    }
    private static void report()throws Exception{
        String operation=key();long before=number("SELECT COUNT(*) FROM parking_simulation.security_case");
        Result r=service.report(operation,run(),PATROL_ONE,"ASSISTANCE",bay(),"UNKNOWN","Passenger needs directions");
        check(r.status().equals("CREATED")&&get(r.caseId()).state()==State.NEW,"new patrol case created");
        check(service.report(operation,run(),PATROL_ONE,"ASSISTANCE",bay(),"UNKNOWN","Passenger needs directions").equals(r),"same request returns original result");
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case")==before+1&&service.detail(run(),r.caseId()).history().size()==1,"one case and one report journal record");
        check(service.notices().stream().anyMatch(n->n.caseId()==r.caseId()&&n.recipient().equals("CONTROL_CENTER")&&n.actor().equals(PATROL_ONE.id())),"patrol report reaches control-center inbox");
        check(get(r.caseId()).session()==null,"unknown plate does not attach another driver's identity");
    }
    private static void workflow()throws Exception{
        Case c=assign(manual(PATROL_ONE));
        long caseId=c.id();
        check(service.notices().stream().anyMatch(n->n.caseId()==caseId&&n.recipient().equals("MOBILE_SECURITY")&&n.type().equals("ASSIGN")),"assignment reaches mobile inbox");
        c=feedback(c,Outcome.RESOLVED);check(c.state()==State.AWAITING_REVIEW&&c.feedback().contains("RESOLVED"),"field result waits for review");
        action(c,CENTER,Action.CLOSE,null,null,"Reviewed field feedback and confirmed assistance complete");c=get(c.id());
        check(c.state()==State.CLOSED,"center closes after feedback");
        check(service.detail(run(),c.id()).history().stream().map(Event::type).toList().containsAll(List.of("REPORT","ASSIGN","START","FEEDBACK","CLOSE")),"full workflow preserved");
        action(c,CENTER,Action.REOPEN,null,null,"Passenger requested further help");c=get(c.id());
        check(c.state()==State.NEW&&c.assigned()==null&&c.outcome()==null,"reopening starts a fresh assignment without deleting past feedback");
        check(service.detail(run(),c.id()).history().stream().anyMatch(e->e.type().equals("FEEDBACK")),"old feedback survives reopening");
    }
    private static void roles()throws Exception{
        Case c=manual(PATROL_ONE);
        check(action(c,PATROL_ONE,Action.ASSIGN,PATROL_ONE.id(),null,"Attempt patrol assignment").status().equals("DENIED"),"patrol cannot dispatch");
        c=assign(c);long revision=c.revision();
        check(action(c,CENTER,Action.START,null,null,"Attempt center start").status().equals("DENIED"),"center cannot impersonate patrol start");
        check(action(c,PATROL_TWO,Action.START,null,null,"Another patrol attempts start").status().equals("DENIED"),"unassigned patrol cannot start");
        check(action(c,PATROL_TWO,Action.FEEDBACK,null,Outcome.RESOLVED,"Another patrol attempts feedback").status().equals("DENIED"),"unassigned patrol cannot submit feedback");
        check(action(c,PATROL_ONE,Action.CLOSE,null,null,"Attempt patrol closure").status().equals("DENIED"),"patrol cannot approve own closure");
        check(get(c.id()).revision()==revision&&get(c.id()).state()==State.ASSIGNED,"denied commands do not advance workflow or revision");
        boolean denied=false;try{service.report(key(),run(),new Actor(Role.SYSTEM,"SENSOR"),"OTHER",bay(),"","Spoof sensor report");}catch(IllegalArgumentException expected){denied=true;}
        check(denied,"system identity cannot be selected through operator API");
    }
    private static void versions()throws Exception{
        Case c=manual(PATROL_ONE);String operation=key();
        Result assigned=service.act(operation,run(),c.id(),c.revision(),CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"Attend");
        check(service.act(operation,run(),c.id(),c.revision(),CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"Attend").equals(assigned),"duplicate assignment reuses its journal result");
        check(get(c.id()).revision()==1,"duplicate assignment does not increment revision twice");
        check(action(c,CENTER,Action.ASSIGN,PATROL_TWO.id(),null,"Stale assignment").status().equals("DENIED"),"stale command rejected");
        boolean denied=false;try{service.act(operation,run(),c.id(),c.revision(),CENTER,Action.ASSIGN,PATROL_TWO.id(),null,"Changed payload");}catch(SQLException expected){denied=true;}
        check(denied&&get(c.id()).assigned().equals(PATROL_ONE.id()),"reused operation ID with different content rejected");
    }
    private static void support()throws Exception{
        Case c=feedback(assign(manual(PATROL_ONE)),Outcome.NEEDS_SUPPORT);
        check(action(c,CENTER,Action.CLOSE,null,null,"Attempt premature close").status().equals("DENIED"),"unresolved support request cannot close");
        action(c,CENTER,Action.RETURN,null,null,"Additional assistance is now available; continue handling");c=get(c.id());
        check(c.state()==State.ASSIGNED&&c.outcome()==null,"review returns task to the assigned patrol");
        c=feedback(c,Outcome.NOT_FOUND);action(c,CENTER,Action.CLOSE,null,null,"Reviewed unsuccessful location search");
        check(get(c.id()).state()==State.CLOSED&&service.detail(run(),c.id()).history().stream().filter(e->e.type().equals("FEEDBACK")).count()==2,"both support and final feedback retained");
    }
    private static Vehicle wrongVehicle() throws Exception {
        return wrongVehicle(false);
    }

    private static Vehicle wrongVehicle(boolean evade) throws Exception {
        long run=run(),at=now(),arrival;
        try(var c=connect()){
            ScenarioSettings settings=ScenarioStore.frozen(c,prepared.airport(),run);long seed=number("SELECT seed FROM parking_simulation.sim_run WHERE run_id=?",run);
            if(settings.wrongParking()==0)throw new AssertionError("Wrong-parking fixture needs a nonzero scenario probability");
            do { arrival = ++arrivalCounter; }
            while (!settings.occurs(seed, arrival, 23, settings.wrongParking())
                    || (Math.floorMod(seed ^ (arrival * 0x9E3779B97F4A7C15L), 5L) == 0) != evade);
            String spot=text("""
                    SELECT p.spot_id FROM mia_parking_spot p JOIN mia_spot_distance d ON d.spot_id=p.spot_id AND d.terminal_id='T1'
                    WHERE p.status='AVAILABLE' AND p.spot_type='GENERAL' AND p.vehicle_type='CAR' AND NOT p.is_accessible AND NOT p.charging_available
                      AND p.width_cm>=180 AND p.length_cm>=450 AND p.max_height_cm>=160
                      AND NOT EXISTS(SELECT 1 FROM parking_simulation.sim_reservation b WHERE b.run_id=? AND b.spot_id=p.spot_id AND b.state='HELD') ORDER BY p.spot_id DESC LIMIT 1
                    """,run);
            long flight=number("SELECT MIN(flight_id) FROM parking_simulation.sim_flight WHERE run_id=? AND terminal_id='T1'",run);String plate="S-"+PREFIX+"-"+(++sequence);long id;
            try(var q=c.prepareStatement("""
                    INSERT INTO parking_simulation.sim_session(run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,user_category,
                    subscription_valid,plate,vehicle_type,width_cm,length_cm,height_cm,electric,charging_required,accessible_required,expected_seconds,
                    flight_id,terminal_id,spot_id,state) VALUES (?,?,?,'SECURITY-TEST','TEST-ID',TRUE,'OCCASIONAL',FALSE,?,'CAR',180,450,160,FALSE,FALSE,FALSE,600,?,'T1',?,'PENDING')
                    """,Statement.RETURN_GENERATED_KEYS)){
                q.setLong(1,run);q.setLong(2,arrival);q.setLong(3,at);q.setString(4,plate);q.setLong(5,flight);q.setString(6,spot);q.executeUpdate();try(var r=q.getGeneratedKeys()){r.next();id=r.getLong(1);}
            }
            sql("UPDATE mia_parking_spot SET status='PENDING' WHERE spot_id=? AND status='AVAILABLE'",spot);
            SimulationRunner.enqueue(c,run,at+1,SimulationRunner.EventType.PARK,arrival);SimulationRunner.enqueue(c,run,at+181,SimulationRunner.EventType.CHECK_ENTRY,arrival);
            return new Vehicle(id,arrival,spot,plate);
        }
    }
    private static void advance(long seconds)throws Exception{try(var p=prepared.repository().openPlayback(prepared.airport())){p.advance(seconds);}}
    private static void sensor()throws Exception{
        Vehicle v=wrongVehicle();advance(1);
        long violation=number("SELECT violation_id FROM parking_simulation.sim_violation WHERE run_id=? AND arrival_number=? AND violation_type='UNAUTHORIZED_PARKING'",run(),v.arrival());
        long id=number("SELECT case_id FROM parking_simulation.security_case WHERE run_id=? AND source_violation_id=?",run(),violation);
        Case c=get(id);check(c.origin().equals("SENSOR")&&c.session()==v.id()&&c.sourceResolvedAt()==null,"actual wrong-parking event creates linked case");
        check(!c.spot().equals(v.spot()),"case uses observed physical bay");
        c=feedback(assign(c),Outcome.RESOLVED);
        check(action(c,CENTER,Action.CLOSE,null,null,"Patrol reports resolved but sensor still active").status().equals("DENIED"),"active sensor condition prevents premature case closure");
        advance(120);c=get(id);
        check(c.sourceResolvedAt()!=null&&c.state()==State.AWAITING_REVIEW,"sensor clears condition but does not approve field feedback");
        check(text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?",v.id()).equals("PARKED"),"original simulator relocates the vehicle");
        String sourceBefore=sourceHash();action(c,CENTER,Action.CLOSE,null,null,"Reviewed patrol result and sensor clearance");
        check(get(id).state()==State.CLOSED&&sourceHash().equals(sourceBefore),"review closure leaves vehicle, violation and fine unchanged");
        check(service.detail(run(),id).history().stream().anyMatch(e->e.type().equals("SOURCE_RESOLVED")),"sensor clearance separately recorded in case history");
        try(var p=prepared.repository().openPlayback(prepared.airport())){}
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case WHERE source_violation_id=?",violation)==1,"reopening simulator does not duplicate a source case");
    }
    private static void evadedParking() throws Exception {
        Vehicle vehicle = wrongVehicle(true);
        advance(1);
        long caseId = number("""
                SELECT k.case_id FROM parking_simulation.security_case k
                JOIN parking_simulation.sim_violation v ON v.violation_id=k.source_violation_id
                WHERE v.run_id=? AND v.arrival_number=? AND v.violation_type='UNAUTHORIZED_PARKING'
                """, run(), vehicle.arrival());
        String observed = get(caseId).spot();
        advance(ParkingEnforcement.RELOCATION_SECONDS);
        var view = prepared.repository().readSimulationView("MIA", null);
        check(!view.security().activeSpots().containsKey(observed)
                && view.states().get(observed) == org.example.model.ParkingSpot.SpotStatus.AVAILABLE,
                "physical departure clears the red bay");
        check(get(caseId).sourceResolvedAt() != null, "case records physical clearance");
        var settlement = new org.example.simulation.demo.DemoSettlementService(prepared.repository()::openConnection, "MIA",
                new org.example.simulation.demo.SimulatedPaymentGateway());
        check(settlement.quote(vehicle.id()).fines().compareTo(new java.math.BigDecimal("1000.00")) == 0,
                "exit still collects the evasion fine");
    }

    private static void zoneWarning() throws Exception {
        try (var playback = prepared.repository().openPlayback(prepared.airport(), true)) { }
        long run = run(), at = now();
        var zone = prepared.airport().zones().get("A");
        try (var c = connect()) {
            c.setAutoCommit(false);
            var holds = Reservations.active(c, run, at);
            var eligible = zone.spotIds().stream().filter(id -> !holds.containsKey(id)).toList();
            int capacity = zone.spotIds().size();
            int threshold = prepared.airport().settings().occupancyWarningPercent();
            int before = Math.ceilDiv(capacity * threshold, 100) - 1 - (capacity - eligible.size());
            try (var state = c.prepareStatement("UPDATE mia_parking_spot SET status=? WHERE spot_id=?")) {
                for (var spot : zone.spotIds()) {
                    state.setString(1, "AVAILABLE"); state.setString(2, spot); state.addBatch();
                }
                state.executeBatch();
                for (var spot : eligible.subList(0, before)) {
                    state.setString(1, "OCCUPIED"); state.setString(2, spot); state.addBatch();
                }
                state.executeBatch();
                ZoneOccupancyAlerts.update(new org.example.persistence.JdbcParkingStore(c), run, at, threshold);
                check(zoneNoticeCount(c, run) == 0, "below threshold does not notify");
                state.setString(1, "OCCUPIED"); state.setString(2, eligible.get(before)); state.executeUpdate();
                ZoneOccupancyAlerts.update(new org.example.persistence.JdbcParkingStore(c), run, at, threshold);
                ZoneOccupancyAlerts.update(new org.example.persistence.JdbcParkingStore(c), run, at, threshold);
                check(zoneNoticeCount(c, run) == 2, "first crossing notifies both recipients once");
                state.setString(1, "AVAILABLE"); state.executeUpdate();
                ZoneOccupancyAlerts.update(new org.example.persistence.JdbcParkingStore(c), run, at, threshold);
                state.setString(1, "OCCUPIED"); state.executeUpdate();
                ZoneOccupancyAlerts.update(new org.example.persistence.JdbcParkingStore(c), run, at, threshold);
                check(zoneNoticeCount(c, run) == 4, "falling below the threshold rearms the warning");
            } finally {
                c.rollback();
            }
        }
    }

    private static long zoneNoticeCount(Connection c, long run) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT COUNT(*) FROM parking_simulation.sim_zone_notice
                WHERE run_id=? AND zone_id='A' AND recipient IN ('CONTROL_CENTER','MOBILE_SECURITY')
                """)) {
            q.setLong(1, run);
            try (var rows = q.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }

    private static void association()throws Exception{
        String user="S-"+PREFIX+"-"+(++sequence);long id;
        try(var c=connect()){id=MiaIntegrationFixture.sample(c,prepared.airport(),user,user,UserType.OCCASIONAL,600,false,sequence);}
        String spot=text("SELECT spot_id FROM parking_simulation.sim_session WHERE session_id=?",id);
        Case linked=get(service.report(key(),run(),PATROL_ONE,"LOST_VEHICLE",spot,user,"Driver needs help finding exit").caseId());
        check(linked.session()!=null&&linked.session()==id,"matching active plate and bay attach original session");
        String other=prepared.airport().spots().keySet().stream().filter(s->!s.equals(spot)).findFirst().orElseThrow();
        Case mismatch=get(service.report(key(),run(),PATROL_ONE,"OTHER",other,user,"Vehicle observed elsewhere").caseId());
        check(mismatch.session()==null,"plate alone cannot attach an unrelated bay assignment");
    }
    private static void rollbackReport()throws Exception{
        long before=number("SELECT COUNT(*) FROM parking_simulation.security_case");String operation=key();
        try(var c=connect();var q=c.createStatement()){
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.security_reject_journal");
            q.execute("CREATE TRIGGER parking_simulation.security_reject_journal BEFORE INSERT ON parking_simulation.security_case_event FOR EACH ROW BEGIN IF NEW.operation_id='"+operation+"' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected journal failure'; END IF; END");
        }
        boolean failed=false;try{service.report(operation,run(),PATROL_ONE,"OTHER",bay(),"","Rollback fixture");}catch(SQLException expected){failed=true;}
        finally{try(var c=connect();var q=c.createStatement()){q.execute("DROP TRIGGER parking_simulation.security_reject_journal");}}
        check(failed&&number("SELECT COUNT(*) FROM parking_simulation.security_case")==before,"case creation rolled back with failed journal");
        check(service.report(operation,run(),PATROL_ONE,"OTHER",bay(),"","Rollback fixture").status().equals("CREATED"),"same operation retry succeeds after rollback");
    }
    private static void rollbackSensor()throws Exception{
        Vehicle v=wrongVehicle();
        try(var c=connect();var q=c.createStatement()){
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.security_reject_sensor");
            q.execute("CREATE TRIGGER parking_simulation.security_reject_sensor BEFORE INSERT ON parking_simulation.security_case_event FOR EACH ROW BEGIN IF NEW.event_type='SENSOR_REPORT' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected sensor journal failure'; END IF; END");
        }
        boolean failed=false;try{advance(1);}catch(SQLException expected){failed=true;}
        finally{try(var c=connect();var q=c.createStatement()){q.execute("DROP TRIGGER parking_simulation.security_reject_sensor");}}
        check(failed&&text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?",v.id()).equals("PENDING"),"source parking event rolled back");
        check(number("SELECT COUNT(*) FROM parking_simulation.sim_violation WHERE run_id=? AND arrival_number=?",run(),v.arrival())==0,"no orphan source violation after rollback");
        advance(1);
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case WHERE run_id=? AND session_id=?",run(),v.id())==1,"retry creates one source-linked case");
    }
    private static void concurrent()throws Exception{
        Case c=manual(PATROL_ONE);
        try(var workers=Executors.newFixedThreadPool(2)){
            var a=workers.submit(()->service.act(key(),c.run(),c.id(),c.revision(),CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"First dispatch"));
            var b=workers.submit(()->service.act(key(),c.run(),c.id(),c.revision(),CENTER,Action.ASSIGN,PATROL_TWO.id(),null,"Second dispatch"));
            var results=List.of(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
            check(results.stream().filter(r->r.status().equals("UPDATED")).count()==1&&results.stream().filter(r->r.status().equals("DENIED")).count()==1,"one assignment wins and one is stale");
        }
        check(get(c.id()).revision()==1&&get(c.id()).state()==State.ASSIGNED,"one workflow transition committed");
    }
    private static void unchanged()throws Exception{
        String before=sourceHash();Case c=feedback(assign(manual(PATROL_ONE)),Outcome.RESOLVED);action(c,CENTER,Action.CLOSE,null,null,"Complete assistance");
        service.page(CENTER,new Filter("","ALL",false,0,25));service.detail(run(),c.id());service.notices();
        check(sourceHash().equals(before),"all source parking, invoice, payment and violation data preserved");
    }
    private static void filters()throws Exception{
        String token="PAGE-"+PREFIX;
        for(int i=0;i<28;i++)service.report(key(),run(),PATROL_TWO,"OTHER",bay(),token+"-"+i,"Pagination fixture");
        Page a=service.page(CENTER,new Filter(token,"ALL",false,0,25)),b=service.page(CENTER,new Filter(token,"ALL",false,1,25));
        check(a.total()==28&&a.cases().size()==25&&b.cases().size()==3,"pagination returns all matching rows");
        var ids=new HashSet<Long>();a.cases().forEach(c->ids.add(c.id()));b.cases().forEach(c->ids.add(c.id()));check(ids.size()==28,"same-second pages do not overlap");
        Case literal=get(service.report(key(),run(),PATROL_TWO,"OTHER",bay(),"P%_"+PREFIX,"Literal search fixture").caseId());
        check(service.page(CENTER,new Filter("P%_"+PREFIX,"ALL",false,0,25)).total()==1,"wildcard characters are searched literally");
        service.report(key(),run(),PATROL_TWO,"OTHER",bay(),"CASE-"+literal.id(),"A plate containing another case ID");
        Page exact=service.page(CENTER,new Filter("#"+literal.id(),"ALL",false,0,25));
        check(exact.total()==1&&exact.cases().getFirst().id()==literal.id(),"exact case link excludes bay and plate digit matches");
        check(service.page(PATROL_ONE,new Filter(token,"ALL",true,0,25)).total()==0&&service.page(PATROL_TWO,new Filter(token,"ALL",true,0,25)).total()==28,"my reports and assignments respect selected identity");
        boolean failed=false;try{service.report(key(),run(),PATROL_ONE,"OTHER",bay(),""," ");}catch(IllegalArgumentException expected){failed=true;}check(failed,"empty report rejected");
        failed=false;try{service.report(key(),run(),PATROL_ONE,"OTHER","FOREIGN-BAY","","Unknown bay");}catch(SQLException expected){failed=true;}check(failed,"unknown layout bay rejected");
        check(get(literal.id()).state()==State.NEW,"read-only filters leave report unchanged");
    }
    private static void crash(boolean committed)throws Exception{
        String u="S-"+PREFIX+"-"+(++sequence);long id;
        try(var c=connect()){id=MiaIntegrationFixture.sample(c,prepared.airport(),u,u,UserType.OCCASIONAL,600,false,sequence);}
        String launcher=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        String java=Path.of(System.getProperty("java.home"),"bin",launcher).toString();
        Process child=new ProcessBuilder(java,"-cp",System.getProperty("java.class.path"),SecurityOperationsIntegrationTest.class.getName(),committed?"--halt-after":"--halt-before",Long.toString(id)).inheritIO().start();
        if(!child.waitFor(40,TimeUnit.SECONDS)){child.destroyForcibly();throw new AssertionError("Crash child timed out");}
        check(child.exitValue()==(committed?28:27),"child halted without shutdown hooks");
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case WHERE run_id=? AND session_id=?",run(),id)==(committed?1:0),"case survival matches source transaction commit");
        check(number("SELECT COUNT(*) FROM parking_simulation.sim_violation v JOIN parking_simulation.sim_session s ON s.run_id=v.run_id AND s.arrival_number=v.arrival_number WHERE s.session_id=?",id)==(committed?1:0),"source violation and case survive or roll back together");
    }
    private static void halt(String mode,long id)throws Exception{
        try(var c=connect()){
            long run=SettlementTestData.run(c),at=SettlementTestData.now(c);long arrival=number("SELECT arrival_number FROM parking_simulation.sim_session WHERE session_id=? AND run_id=?",id,run);
            String spot=text("SELECT spot_id FROM parking_simulation.sim_session WHERE session_id=?",id),plate=text("SELECT plate FROM parking_simulation.sim_session WHERE session_id=?",id);
            c.setAutoCommit(false);ParkingEnforcement.record(c,run,arrival,ParkingViolation.ENTRY_TIMEOUT,at,plate,spot,null);SecurityService.sync(c,run,at);
            if(mode.equals("--halt-after")){c.commit();Runtime.getRuntime().halt(28);}Runtime.getRuntime().halt(27);
        }
    }
    private static void scope()throws Exception{
        Case c=manual(PATROL_ONE);long count=number("SELECT COUNT(*) FROM parking_simulation.security_case_event");
        check(new SecurityService(prepared.repository()::openConnection,"MIA").detail(run(),c.id()).incident().equals(c),"recreated service restores full case");
        service.page(CENTER,new Filter("","ALL",false,0,25));service.detail(run(),c.id());service.notices();
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case_event")==count,"read-only queries do not write audit records");
        boolean failed=false;try{new SecurityService(prepared.repository()::openConnection,"FOREIGN").detail(run(),c.id());}catch(SQLException expected){failed=true;}check(failed,"foreign airport cannot read case");
        try(var cx=connect();var q=cx.createStatement()){q.execute("CREATE DATABASE IF NOT EXISTS security_other_layout");}
        failed=false;try{new SecurityService(()->{var cx=connect();cx.setCatalog("security_other_layout");return cx;},"MIA").page(CENTER,new Filter("","ALL",false,0,25));}catch(SQLException expected){failed=true;}check(failed,"foreign layout cannot read cases");
        try(var cx=connect()){cx.setAutoCommit(false);failed=false;try{SecuritySchema.initialize(cx);}catch(SQLException expected){failed=true;}cx.rollback();}check(failed,"schema initialization cannot implicitly commit active transaction");
        long old=run();try(var p=prepared.repository().openPlayback(prepared.airport(),true)){}
        check(run()!=old&&service.page(CENTER,new Filter("","ALL",false,0,25)).total()==0,"new run starts a separate case inbox");
        failed=false;try{action(c,CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"Stale run command");}catch(SQLException expected){failed=true;}check(failed,"stale run command cannot target current scenario");
        check(number("SELECT COUNT(*) FROM parking_simulation.security_case WHERE case_id=? AND run_id=?",c.id(),old)==1,"historical case retained");
    }
    private static String sourceHash()throws Exception{
        var hash=MessageDigest.getInstance("SHA-256");
        for(String table:List.of("mia_parking_spot","parking_simulation.sim_session","parking_simulation.sim_violation","parking_simulation.billing_invoice","parking_simulation.settlement_operation","parking_simulation.settlement_monthly_entry","parking_simulation.settlement_exit")){
            try(var c=connect();var q=c.createStatement();var r=q.executeQuery("SELECT * FROM "+table+" ORDER BY 1")){
                int columns=r.getMetaData().getColumnCount();while(r.next())for(int i=1;i<=columns;i++){String value=String.valueOf(r.getString(i));hash.update((value.length()+":"+value).getBytes(StandardCharsets.UTF_8));}
            }
        }return HexFormat.of().formatHex(hash.digest());
    }
    private static String text(String sql,Object...values)throws Exception{try(var c=connect();var q=c.prepareStatement(sql)){for(int i=0;i<values.length;i++)q.setObject(i+1,values[i]);try(var r=q.executeQuery()){if(!r.next())throw new AssertionError("Missing fixture row");return r.getString(1);}}}
    private static long number(String sql,Object...values)throws Exception{return Long.parseLong(text(sql,values));}
    private static void sql(String sql,Object...values)throws Exception{try(var c=connect();var q=c.prepareStatement(sql)){for(int i=0;i<values.length;i++)q.setObject(i+1,values[i]);q.executeUpdate();}}
}
