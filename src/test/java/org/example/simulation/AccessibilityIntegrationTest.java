/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.simulation;

import org.example.simulation.demo.PaymentOutcome;

import org.example.simulation.demo.DemoSettlementService;

import org.example.application.SpotAllocator;

import org.example.model.AllocationRequest;

import static org.example.security.SecurityOperations.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.example.integration.MiaIntegrationFixture;
import org.example.security.*;
import org.example.security.Accessibility.*;
import org.example.settlement.*;
import org.example.integration.SettlementTestData;
import org.example.model.User.UserType;
import org.example.model.Vehicle.VehicleType;
import org.example.model.ParkingSpot.*;

/** Isolated real MySQL, patrol commands, original allocation and original airport EXIT events. */
public final class AccessibilityIntegrationTest {
    private static final BigDecimal DEFAULT_ACCESSIBILITY_FINE = new BigDecimal("2000.00");
    private static MiaIntegrationFixture.Prepared prepared;
    private static AccessibilityService access;
    private static SecurityService security;
    private static DemoSettlementService settlement;
    private static int scenarios,assertions,sequence;
    private static final String PREFIX=UUID.randomUUID().toString().substring(0,6);
    private record Fixture(long id,long arrival,String user,String plate,String spot) { }
    public static void main(String[] args)throws Exception{
        String directory=System.getenv("SETTLEMENT_TEST_DATADIR");
        if(directory==null||!Path.of(directory).endsWith(Path.of("target","integration-it","data")))throw new IllegalStateException("Use the isolated integration-it server");
        prepared=MiaIntegrationFixture.prepare(System.getenv("SETTLEMENT_TEST_URL"),directory);
        access=new AccessibilityService(prepared.repository()::openConnection,"MIA");security=new SecurityService(prepared.repository()::openConnection,"MIA");
        settlement=new DemoSettlementService(prepared.repository()::openConnection,"MIA",new org.example.simulation.demo.SimulatedPaymentGateway());
        test("demo permits bind user and plate, expire at the boundary and revoke durably",AccessibilityIntegrationTest::permits);
        test("registered vehicles can obtain a permit before their first parking session",AccessibilityIntegrationTest::preregister);
        test("expired and revoked presented permits can produce reviewed unauthorized findings",AccessibilityIntegrationTest::expired);
        test("roles, identity and unknown session guards reject unauthorized commands",AccessibilityIntegrationTest::roles);
        test("valid eligibility follows patrol assignment and review without a fine",AccessibilityIntegrationTest::eligible);
        test("confirmed fine blocks the actual airport EXIT until digital payment succeeds",AccessibilityIntegrationTest::fineAndExit);
        test("unreviewed inspection holds payment and exit without inventing a fine",AccessibilityIntegrationTest::pending);
        test("unknown presented reference requires investigation and cannot be fined",AccessibilityIntegrationTest::unknown);
        test("credential registry changes require another check before review",AccessibilityIntegrationTest::changedRegistry);
        test("actual accessible bay, observed plate and assigned patrol are checked",AccessibilityIntegrationTest::observation);
        test("operation replay, changed payload and duplicate report preserve one result",AccessibilityIntegrationTest::idempotency);
        test("concurrent reviewers confirm one penalty and one case revision",AccessibilityIntegrationTest::concurrent);
        test("journal failure rolls back the penalty and review; same operation can retry",AccessibilityIntegrationTest::rollback);
        test("later credential, case closure and reopening do not waive an existing fine",AccessibilityIntegrationTest::latePermit);
        test("patrol and eligibility management preserve original parking and financial facts",AccessibilityIntegrationTest::unchanged);
        test("airport, layout, run, schema and read-only boundaries are preserved",AccessibilityIntegrationTest::scope);
        test("departed uninspected vehicle has a reviewed inconclusive release path",AccessibilityIntegrationTest::departed);
        test("conclusive unauthorized evidence cannot be dismissed to bypass review",AccessibilityIntegrationTest::noDismissal);
        test("allocation strictly reserves accessible bays for registry-authorized vehicles",AccessibilityIntegrationTest::allocation);
        test("staff parking may accrue monthly but accessibility fine remains digital",AccessibilityIntegrationTest::staff);
        System.out.println("PASS accessibility: "+scenarios+" scenarios / "+assertions+" assertions");
    }
    @FunctionalInterface private interface Test{void run()throws Exception;}
    private static void test(String name,Test work)throws Exception{try(var p=prepared.repository().openPlayback(prepared.airport(),true)){}work.run();scenarios++;System.out.println("PASS "+name);}
    private static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    private static String key(){return UUID.randomUUID().toString();}
    private static Connection connect()throws SQLException{return prepared.repository().openConnection();}
    private static long run()throws Exception{try(var c=connect()){return SettlementTestData.run(c);}}
    private static long now()throws Exception{try(var c=connect()){return SettlementTestData.now(c);}}
    private static long number(String sql,Object...args)throws Exception{try(var c=connect();var q=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)q.setObject(i+1,args[i]);try(var r=q.executeQuery()){r.next();return r.getLong(1);}}}
    private static String text(String sql,Object...args)throws Exception{try(var c=connect();var q=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)q.setObject(i+1,args[i]);try(var r=q.executeQuery()){if(!r.next())throw new AssertionError("Missing fixture");return r.getString(1);}}}
    private static void sql(String sql,Object...args)throws Exception{try(var c=connect();var q=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)q.setObject(i+1,args[i]);q.executeUpdate();}}
    private static Fixture fixture()throws Exception{return fixture(UserType.OCCASIONAL);}
    private static Fixture fixture(UserType type)throws Exception{
        long run=run(),at=now(),arrival=-4_000_000L-(++sequence);String user="AU-"+PREFIX+"-"+sequence,plate="AP-"+PREFIX+"-"+sequence;
        String bay=text("SELECT spot_id FROM mia_parking_spot WHERE is_accessible AND status='AVAILABLE' AND vehicle_type='CAR' AND spot_type='GENERAL' ORDER BY spot_id LIMIT 1");
        long flight=number("SELECT MIN(flight_id) FROM parking_simulation.sim_flight WHERE run_id=?",run),id;
        try(var c=connect();var q=c.prepareStatement("""
                INSERT INTO parking_simulation.sim_session(run_id,arrival_number,arrived_at,user_id,identity_ref,identity_verified,user_category,subscription_valid,plate,
                  vehicle_type,width_cm,length_cm,height_cm,electric,charging_required,accessible_required,expected_seconds,flight_id,terminal_id,spot_id,state,parked_at)
                VALUES (?,?,?,?,'FICTIONAL',TRUE,?,TRUE,?,'CAR',180,450,160,FALSE,FALSE,TRUE,3600,?,(SELECT terminal_id FROM parking_simulation.sim_flight WHERE flight_id=?),?,'PARKED',?)
                """,Statement.RETURN_GENERATED_KEYS)){
            q.setLong(1,run);q.setLong(2,arrival);q.setLong(3,at-660);q.setString(4,user);q.setString(5,type.name());q.setString(6,plate);q.setLong(7,flight);q.setLong(8,flight);q.setString(9,bay);q.setLong(10,at-600);q.executeUpdate();try(var r=q.getGeneratedKeys()){r.next();id=r.getLong(1);}
        }
        sql("UPDATE mia_parking_spot SET status='OCCUPIED' WHERE spot_id=?",bay);return new Fixture(id,arrival,user,plate,bay);
    }
    private static Case get(long id)throws Exception{return security.detail(run(),id).incident();}
    private static Case dispatch(Fixture v)throws Exception{
        var report=access.report(key(),run(),PATROL_ONE,v.id(),v.spot(),v.plate(),"Patrol observed this vehicle in an accessible bay");Case k=get(report.caseId());
        security.act(key(),run(),k.id(),k.revision(),CENTER,Action.ASSIGN,PATROL_ONE.id(),null,"Inspect the reported vehicle");k=get(k.id());
        security.act(key(),run(),k.id(),k.revision(),PATROL_ONE,Action.START,null,null,"Patrol arrived at the observed bay");return get(k.id());
    }
    private static Check inspect(Case k,String ref)throws Exception{var r=access.inspect(key(),run(),PATROL_ONE,k.id(),k.revision(),ref,"Observed vehicle and reviewed the presented credential");check(r.status().equals("CHECKED"),"field check succeeded");return access.checks(run(),k.id()).getFirst();}
    private static Accessibility.Result review(Case k,Check check)throws Exception{k=get(k.id());return access.review(key(),run(),CENTER,k.id(),k.revision(),check.id(),"Control center reviewed the evidence and registry");}
    private static void advance(long seconds)throws Exception{try(var p=prepared.repository().openPlayback(prepared.airport())){p.advance(seconds);}}
    private static void leave(Fixture v)throws Exception{try(var c=connect()){SimulationRunner.enqueue(c,run(),now()+1,SimulationRunner.EventType.LEAVE_SPOT,v.arrival());}advance(1);}
    private static void advanceToExit(Fixture vehicle) throws Exception {
        long at = Long.parseLong(text("""
                SELECT executes_at FROM parking_simulation.sim_event
                WHERE run_id=? AND reference_number=? AND event_type='EXIT' AND NOT processed
                """, run(), vehicle.arrival()));
        advance(at - now());
    }
    private static long penalties(Fixture v)throws Exception{return number("SELECT COUNT(*) FROM parking_simulation.accessibility_penalty WHERE session_id=?",v.id());}
    private static boolean authorized(Fixture v,long at)throws Exception{try(var c=connect()){return AccessibilityService.authorized(c,run(),v.user(),v.plate(),at);}}
    private static void permits()throws Exception{
        Fixture v=fixture();long at=now();check(!authorized(v,at),"request alone is not authorization");
        check(access.grant(key(),run(),CENTER,v.id(),"VALID-"+PREFIX,60,"Fictional document checked").status().equals("GRANTED"),"permit granted");
        check(authorized(v,at)&&!authorized(v,at+60),"half-open validity boundary");
        try(var c=connect()){check(!AccessibilityService.authorized(c,run(),"OTHER",v.plate(),at),"user must match permit");}
        var permit=access.snapshot().permits().getFirst();check(access.revoke(key(),run(),CENTER,permit.reference(),permit.revision(),"Fictional credential withdrawn").status().equals("REVOKED"),"revoke persisted");
        check(!authorized(v,at),"revoked credential is not eligible");
    }
    private static void roles()throws Exception{
        Fixture v=fixture();check(access.grant(key(),run(),PATROL_ONE,v.id(),"NO",60,"Attempt grant").status().equals("DENIED"),"patrol cannot issue permits");
        check(access.report(key(),run(),CENTER,v.id(),v.spot(),v.plate(),"Attempt field report").status().equals("DENIED"),"center cannot impersonate patrol");
        sql("UPDATE parking_simulation.sim_session SET identity_verified=FALSE WHERE session_id=?",v.id());
        check(access.grant(key(),run(),CENTER,v.id(),"NO",60,"Unverified identity").status().equals("DENIED"),"identity needed for grant");
        check(access.grant(key(),run(),CENTER,Long.MAX_VALUE,"NO",60,"Foreign session").status().equals("DENIED"),"foreign session denied");
    }
    private static void preregister()throws Exception{
        String plate=text("SELECT license_plate FROM parking_simulation.sim_driver WHERE run_id=? AND identity_active ORDER BY license_plate LIMIT 1",run());
        String user=text("SELECT user_id FROM parking_simulation.sim_driver WHERE run_id=? AND license_plate=?",run(),plate);
        check(access.grantRegistered(key(),run(),CENTER,plate,"BEFORE-ENTRY",86400,"Fictional registration checked before arrival").status().equals("GRANTED"),"pre-entry permit issued");
        try(var c=connect()){check(AccessibilityService.authorized(c,run(),user,plate,now()),"entry lookup sees pre-registered authorization");}
        check(access.grantRegistered(key(),run(),CENTER,"UNREGISTERED","INVALID",60,"Unknown plate").status().equals("DENIED"),"unknown registered plate rejected");
    }
    private static void expired()throws Exception{
        Fixture v=fixture();access.grant(key(),run(),CENTER,v.id(),"EXPIRED",1,"Temporary fictional permit");advance(1);
        Case k=dispatch(v);Check check=inspect(k,"EXPIRED");check(check.finding()==Finding.UNAUTHORIZED&&review(k,check).status().equals("FINE_CONFIRMED"),"expired presented permit is reviewed");
        Fixture other=fixture();access.grant(key(),run(),CENTER,other.id(),"REVOKED",86400,"Fictional permit");access.revoke(key(),run(),CENTER,"REVOKED",0,"Credential withdrawn");
        k=dispatch(other);check=inspect(k,"REVOKED");check(check.finding()==Finding.UNAUTHORIZED&&review(k,check).status().equals("FINE_CONFIRMED"),"revoked presented permit is reviewed");
    }
    private static void eligible()throws Exception{
        Fixture v=fixture();access.grant(key(),run(),CENTER,v.id(),"ELIGIBLE",86400,"Fictional document checked");Case k=dispatch(v);Check check=inspect(k,"ELIGIBLE");
        check(check.finding()==Finding.ELIGIBLE,"registry confirms eligibility");check(review(k,check).status().equals("VERIFIED")&&penalties(v)==0,"eligible check has no fine");
        k=get(k.id());check(security.act(key(),run(),k.id(),k.revision(),CENTER,Action.CLOSE,null,null,"Eligibility verified and case complete").status().equals("UPDATED"),"normal case closes after review");
        check(security.detail(run(),k.id()).history().stream().anyMatch(e->e.type().equals("ELIGIBILITY_REVIEW")),"review is in security history");
    }
    private static void fineAndExit()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"");check(check.finding()==Finding.UNAUTHORIZED,"no credential findings recorded");
        check(penalties(v)==0,"patrol does not impose a fine without center review");check(review(k,check).status().equals("FINE_CONFIRMED"),"fine confirmed");
        leave(v);var quote=settlement.quote(v.id());check(quote.fines().compareTo(DEFAULT_ACCESSIBILITY_FINE)==0&&quote.items().stream().anyMatch(f->f.type().equals("ACCESSIBILITY_UNAUTHORIZED")&&!f.waived()),"fine is in the digital quote");
        advanceToExit(v);check(text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?",v.id()).equals("LEFT_SPOT"),"actual airport holds unpaid vehicle");
        check(settlement.payDigital(key(),v.id(),quote.digitalDue(),Settlement.Method.BANK_CARD,PaymentOutcome.DECLINE).status()==Settlement.Status.DECLINED,"decline does not clear balance");
        check(settlement.payDigital(key(),v.id(),quote.digitalDue(),Settlement.Method.MOBILE_PAYMENT,PaymentOutcome.APPROVE).status()==Settlement.Status.SUCCESS,"parking and fine paid");
        advanceToExit(v);check(text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?",v.id()).equals("EXITED")&&number("SELECT COUNT(*) FROM parking_simulation.settlement_exit WHERE session_id=?",v.id())==1,"actual EXIT and unique passage committed");
    }
    private static void pending()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);inspect(k,"");leave(v);
        check(settlement.quote(v.id()).blocked().contains("pending"),"unreviewed check holds exit");check(penalties(v)==0,"no assumed fine while pending");
        k=get(k.id());check(security.act(key(),run(),k.id(),k.revision(),CENTER,Action.CLOSE,null,null,"Try bypass review").status().equals("DENIED"),"generic closure cannot bypass review");
    }
    private static void unknown()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"UNLISTED");check(check.finding()==Finding.NEEDS_REVIEW,"unknown reference is inconclusive");
        check(review(k,check).status().equals("DENIED")&&penalties(v)==0,"unknown credential cannot be fined");
        leave(v);k=get(k.id());check(access.dismiss(key(),run(),CENTER,k.id(),k.revision(),"Vehicle departed; evidence remains inconclusive").status().equals("DISMISSED"),"inconclusive departed case has resolution");
        check(settlement.quote(v.id()).blocked()==null,"resolved hold releases ordinary payment");
    }
    private static void changedRegistry()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check first=inspect(k,"");access.grant(key(),run(),CENTER,v.id(),"LATER",86400,"Document has now been provided");
        check(review(k,first).status().equals("DENIED")&&penalties(v)==0,"changed registry invalidates pending fine");k=get(k.id());
        security.act(key(),run(),k.id(),k.revision(),CENTER,Action.RETURN,null,null,"Recheck the newly supplied permit");k=get(k.id());
        security.act(key(),run(),k.id(),k.revision(),PATROL_ONE,Action.START,null,null,"Returned to inspect supplied document");k=get(k.id());
        Check second=inspect(k,"LATER");check(review(k,second).status().equals("VERIFIED")&&access.checks(run(),k.id()).size()==2,"recheck keeps both evidence records");
    }
    private static void observation()throws Exception{
        Fixture v=fixture();check(access.report(key(),run(),PATROL_ONE,v.id(),v.spot(),"OTHER-PLATE","Wrong observed plate").status().equals("DENIED"),"plate mismatch rejected");
        String other=text("SELECT spot_id FROM mia_parking_spot WHERE NOT is_accessible LIMIT 1");check(access.report(key(),run(),PATROL_ONE,v.id(),other,v.plate(),"Wrong bay").status().equals("DENIED"),"wrong bay rejected");
        Case k=dispatch(v);check(access.inspect(key(),run(),PATROL_TWO,k.id(),k.revision(),"","Different patrol").status().equals("DENIED"),"only assigned patrol can inspect");
        check(security.act(key(),run(),k.id(),k.revision(),PATROL_ONE,Action.FEEDBACK,null,Outcome.RESOLVED,"Try skip registry check").status().equals("DENIED"),"generic field feedback cannot bypass credential check");
    }
    private static void idempotency()throws Exception{
        Fixture v=fixture();String key=key();var first=access.report(key,run(),PATROL_ONE,v.id(),v.spot(),v.plate(),"Inspect this bay");
        check(access.report(key,run(),PATROL_ONE,v.id(),v.spot(),v.plate(),"Inspect this bay").equals(first),"same request returns original result");
        check(access.report(key(),run(),PATROL_TWO,v.id(),v.spot(),v.plate(),"Another report").caseId().equals(first.caseId()),"open case is reused");
        boolean rejected=false;try{access.report(key,run(),PATROL_ONE,v.id(),v.spot(),v.plate(),"Changed request");}catch(SQLException expected){rejected=true;}check(rejected,"changed payload rejects reused operation");
    }
    private static void concurrent()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"");Case ready=get(k.id());
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->access.review(key(),ready.run(),CENTER,ready.id(),ready.revision(),check.id(),"First review"));
            var b=pool.submit(()->access.review(key(),ready.run(),CENTER,ready.id(),ready.revision(),check.id(),"Second review"));
            var results=List.of(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
            check(results.stream().filter(r->r.status().equals("FINE_CONFIRMED")).count()==1&&results.stream().filter(r->r.status().equals("DENIED")).count()==1,"one reviewer wins");
        }
        check(penalties(v)==1&&get(k.id()).revision()==ready.revision()+1,"one penalty and one workflow update");
    }
    private static void rollback()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"");Case ready=get(k.id());String operation=key();
        try(var c=connect();var q=c.createStatement()){
            q.execute("DROP TRIGGER IF EXISTS parking_simulation.access_reject_review");
            q.execute("CREATE TRIGGER parking_simulation.access_reject_review BEFORE INSERT ON parking_simulation.security_case_event FOR EACH ROW BEGIN IF NEW.event_type='ELIGIBILITY_REVIEW' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Injected review journal failure'; END IF; END");
        }
        boolean failed=false;try{access.review(operation,run(),CENTER,k.id(),ready.revision(),check.id(),"Review evidence");}catch(SQLException expected){failed=true;}
        finally{try(var c=connect();var q=c.createStatement()){q.execute("DROP TRIGGER parking_simulation.access_reject_review");}}
        check(failed&&penalties(v)==0,"failed audit rolls back penalty");
        check(get(k.id()).revision()==ready.revision()&&access.checks(run(),k.id()).getFirst().reviewedAt()==null,"case and check also roll back");
        check(access.review(operation,run(),CENTER,k.id(),ready.revision(),check.id(),"Review evidence").status().equals("FINE_CONFIRMED"),"same operation can retry after rollback");
    }
    private static void latePermit()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"");review(k,check);access.grant(key(),run(),CENTER,v.id(),"AFTER-FINE",86400,"Credential supplied after confirmed violation");
        k=get(k.id());security.act(key(),run(),k.id(),k.revision(),CENTER,Action.CLOSE,null,null,"Reviewed case complete");k=get(k.id());security.act(key(),run(),k.id(),k.revision(),CENTER,Action.REOPEN,null,null,"Follow-up visit");
        check(penalties(v)==1,"late permit and reopening preserve fine");
        k=dispatch(v);Check later=inspect(k,"AFTER-FINE");review(k,later);k=get(k.id());
        security.act(key(),run(),k.id(),k.revision(),CENTER,Action.CLOSE,null,null,"Follow-up eligibility accepted; earlier fine remains");leave(v);
        check(settlement.quote(v.id()).fines().compareTo(DEFAULT_ACCESSIBILITY_FINE)==0,"fine remains due after case closure");
    }
    private static void unchanged()throws Exception{
        Fixture v=fixture();String before=sourceHash();Case k=dispatch(v);Check check=inspect(k,"");review(k,check);access.snapshot();
        check(sourceHash().equals(before),"source parking, timing, invoices and original violations remain unchanged");
    }
    private static void scope()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);inspect(k,"");long before=number("SELECT COUNT(*) FROM parking_simulation.accessibility_operation");
        check(new AccessibilityService(prepared.repository()::openConnection,"MIA").checks(run(),k.id()).size()==1,"service recreation restores evidence");
        access.snapshot();access.checks(run(),k.id());check(number("SELECT COUNT(*) FROM parking_simulation.accessibility_operation")==before,"queries are read-only");
        boolean failed=false;try{new AccessibilityService(prepared.repository()::openConnection,"FOREIGN").snapshot();}catch(SQLException expected){failed=true;}check(failed,"foreign airport denied");
        try(var c=connect()){c.setAutoCommit(false);failed=false;try{AccessibilitySchema.initialize(c);}catch(SQLException expected){failed=true;}c.rollback();}check(failed,"schema cannot commit active transaction");
        long old=run();try(var p=prepared.repository().openPlayback(prepared.airport(),true)){}
        failed=false;try{access.inspect(key(),old,PATROL_ONE,k.id(),k.revision(),"","Stale run");}catch(SQLException expected){failed=true;}check(failed&&access.snapshot().checks().isEmpty(),"new run isolates old inspection");
    }
    private static void departed()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);leave(v);k=get(k.id());
        check(access.inspect(key(),run(),PATROL_ONE,k.id(),k.revision(),"","Vehicle already left").status().equals("DENIED"),"no retroactive field evidence");
        check(access.dismiss(key(),run(),CENTER,k.id(),k.revision(),"No vehicle at bay; no conclusive evidence").status().equals("DISMISSED"),"center resolves inconclusive hold");
        check(settlement.quote(v.id()).blocked()==null&&penalties(v)==0,"hold removed without inventing fine");
    }
    private static void noDismissal()throws Exception{
        Fixture v=fixture();Case k=dispatch(v);Check check=inspect(k,"");leave(v);k=get(k.id());
        check(access.dismiss(key(),run(),CENTER,k.id(),k.revision(),"Try avoid review").status().equals("DENIED"),"conclusive finding cannot be dismissed");
        check(review(k,check).status().equals("FINE_CONFIRMED"),"evidence recorded while parked can be reviewed after leaving bay");
    }
    private static void allocation()throws Exception{
        Fixture v=fixture();var spot=prepared.airport().spots().get(v.spot());long flight=number("SELECT MIN(flight_id) FROM parking_simulation.sim_flight WHERE run_id=?",run());
        String terminal=text("SELECT terminal_id FROM parking_simulation.sim_flight WHERE flight_id=?",flight);
        var driver=new AllocationRequest.Driver(v.user(),"FICTIONAL",UserType.OCCASIONAL,true,v.plate(),VehicleType.CAR,null,0,Long.MAX_VALUE,false);
        var request=new AllocationRequest(driver,new Dimensions(180,450,160),new AllocationRequest.FlightChoice(flight,terminal,true,now()+3600,"FIXTURE","TEST","JFK"),false,false,false,true,3600);
        var states=new HashMap<String,SpotStatus>();prepared.airport().spots().keySet().forEach(id->states.put(id,SpotStatus.UNAVAILABLE));states.put(v.spot(),SpotStatus.AVAILABLE);
        var allocator=new SpotAllocator(prepared.airport());
        check(allocator.recommend(request,now(),states,null,Set.of(),authorized(v,now()))==null,"request without credential cannot reserve accessible bay");
        access.grant(key(),run(),CENTER,v.id(),"ALLOCATE",86400,"Fictional credential checked");
        check(allocator.recommend(request,now(),states,null,Set.of(),authorized(v,now()))!=null,"valid registry credential allows matching bay");
        var ordinary=new AllocationRequest(driver,request.size(),request.flight(),false,false,false,false,3600);
        check(allocator.recommend(ordinary,now(),states,null,Set.of(),false)==null,"ordinary fallback cannot consume a reserved accessible bay");
        access.revoke(key(),run(),CENTER,"ALLOCATE",0,"Credential revoked");check(!authorized(v,now()),"revocation affects later allocation checks");
    }
    private static void staff()throws Exception{
        Fixture v=fixture(UserType.AIRPORT_EMPLOYEE);Case k=dispatch(v);Check check=inspect(k,"");review(k,check);leave(v);advanceToExit(v);
        var quote=settlement.quote(v.id());check(quote.route()==org.example.billing.FeeQuote.SettlementRoute.MONTHLY_ACCOUNT&&quote.digitalDue().compareTo(DEFAULT_ACCESSIBILITY_FINE)==0,"staff fine is digital and separate from monthly parking");
        settlement.payDigital(key(),v.id(),quote.digitalDue(),Settlement.Method.BANK_CARD,PaymentOutcome.APPROVE);advanceToExit(v);
        check(text("SELECT state FROM parking_simulation.sim_session WHERE session_id=?",v.id()).equals("EXITED"),"staff exits after fine payment and monthly accrual");
    }
    private static String sourceHash()throws Exception{
        var digest=MessageDigest.getInstance("SHA-256");
        for(String table:List.of("mia_parking_spot","parking_simulation.sim_session","parking_simulation.sim_violation","parking_simulation.billing_invoice","parking_simulation.settlement_operation"))
            try(var c=connect();var q=c.createStatement();var r=q.executeQuery("SELECT * FROM "+table+" ORDER BY 1")){int columns=r.getMetaData().getColumnCount();while(r.next())for(int i=1;i<=columns;i++){String s=String.valueOf(r.getString(i));digest.update((s.length()+":"+s).getBytes(StandardCharsets.UTF_8));}}
        return HexFormat.of().formatHex(digest.digest());
    }
}
