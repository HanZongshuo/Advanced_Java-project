/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security.ui;

import static org.example.security.SecurityOperations.*;
import org.example.security.*;
import org.example.security.Accessibility.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;

final class AccessibilityPanel extends BorderPane implements AutoCloseable {
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final AccessibilityService service;
    private final SecurityService security;
    private final Supplier<Actor> actor;
    private final Runnable changed;
    private final LongConsumer openCase;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->Thread.ofPlatform().daemon().name("accessibility-ui").unstarted(r));
    private final TableView<Vehicle> vehicles=new TableView<>();
    private final TableView<Permit> permits=new TableView<>();
    private final TextField session=new TextField(),registeredPlate=new TextField(),caseId=new TextField(),presented=new TextField(),reference=new TextField(),days=new TextField("30");
    private final TextArea note=new TextArea(),permitNote=new TextArea(),history=new TextArea();
    private final Label summary=new Label(),feedback=new Label(),vehicleInfo=new Label("Select a parked vehicle"),caseInfo=new Label("Open an accessibility case from Cases & handling");
    private final Button refresh=new Button("Refresh accessibility"),report=new Button("Report for inspection"),inspect=new Button("Record field check"),
            review=new Button("Review finding / confirm fine"),dismiss=new Button("Resolve inconclusive departed case"),load=new Button("Load case"),back=new Button("Open case workflow"),grant=new Button("Issue for session"),preregister=new Button("Issue for registered plate"),revoke=new Button("Revoke selected permit");
    private long run=-1;
    private boolean busy,closed,pending;
    private Case selectedCase;
    private Check latest;
    AccessibilityPanel(AccessibilityService service,SecurityService security,Supplier<Actor> actor,Runnable changed,LongConsumer openCase){
        this.service=service;this.security=security;this.actor=actor;this.changed=changed;this.openCase=openCase;setPadding(new Insets(12));
        var hint=label("Fictional permit registry · Patrol reports → assigned patrol checks credentials → control center reviews. Pending inspections hold exit; confirmed fines require digital payment.");
        feedback.setWrapText(true);setTop(new VBox(8,hint,new HBox(10,refresh,summary),feedback));
        column(vehicles,"Observed bay",140,Vehicle::spot);column(vehicles,"Plate",130,Vehicle::plate);column(vehicles,"User",150,Vehicle::user);
        vehicles.setId("accessibility-vehicles");vehicles.setPlaceholder(label("No currently parked vehicles observed in accessibility bays"));
        vehicles.getSelectionModel().selectedItemProperty().addListener((o,old,v)->{if(v!=null){session.setText(Long.toString(v.session()));vehicleInfo.setText(v.spot()+" · "+v.plate()+"\nUser: "+v.user()+" · Session #"+v.session());}buttons();});
        caseId.setPromptText("Case ID");caseId.setId("accessibility-case-id");presented.setPromptText("Presented permit reference (blank = none reported)");presented.setId("accessibility-presented-permit");
        note.setPromptText("Required field observation or control-center review note (1–500 characters)");note.setWrapText(true);note.setPrefRowCount(3);note.setId("accessibility-field-note");
        history.setEditable(false);history.setWrapText(true);history.setPrefRowCount(7);
        var form=new VBox(9,vehicleInfo,report,new Separator(),new HBox(8,caseId,load,back),caseInfo,new Label("Presented credential"),presented,
                new Label("Observation / review note"),note,new FlowPane(8,8,inspect,review,dismiss),new Label("Recent field checks for this case"),history);
        form.setPadding(new Insets(8));var scroll=new ScrollPane(form);scroll.setFitToWidth(true);scroll.setMinWidth(450);
        var field=new SplitPane(vehicles,scroll);field.setDividerPositions(.46);
        column(permits,"Reference",140,Permit::reference);column(permits,"User / plate",180,p->p.user()+"\n"+p.plate());
        column(permits,"Valid until / revoked",200,p->time(p.until())+(p.revokedAt()==null?"":"\nRevoked "+time(p.revokedAt())));
        permits.getSelectionModel().selectedItemProperty().addListener((o,a,b)->buttons());permits.setId("accessibility-permits");
        session.setPromptText("Current-run session ID");session.setId("accessibility-permit-session");reference.setPromptText("Unique fictional reference, e.g. DEMO-ACCESS-01");reference.setId("accessibility-permit-reference");days.setId("accessibility-permit-days");
        registeredPlate.setPromptText("Registered plate, including vehicles not yet admitted");registeredPlate.setId("accessibility-registered-plate");
        permitNote.setPromptText("Required reason for issuing / revoking this demo permit");permitNote.setWrapText(true);permitNote.setPrefRowCount(3);permitNote.setId("accessibility-permit-note");
        var registryForm=new VBox(9,label("CC-01 manages this local demo registry. Select a vehicle in Field inspections first, or enter a session ID. A request for an accessible bay is not proof of eligibility."),
                new Label("Vehicle session ID"),session,new Label("Or registered plate (before entry)"),registeredPlate,new Label("New permit reference"),reference,new Label("Validity in virtual days (1–366)"),days,permitNote,new FlowPane(8,8,grant,preregister),revoke);
        registryForm.setPadding(new Insets(8));var registryScroll=new ScrollPane(registryForm);registryScroll.setFitToWidth(true);registryScroll.setMinWidth(400);
        var registry=new SplitPane(permits,registryScroll);registry.setDividerPositions(.54);
        var tabs=new TabPane(new Tab("Field inspections",field),new Tab("Demo permits",registry));tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);setCenter(tabs);
        refresh.setOnAction(e->refresh());load.setOnAction(e->refresh());caseId.setOnAction(e->refresh());
        back.setOnAction(e->{if(selectedCase!=null)openCase.accept(selectedCase.id());});
        report.setOnAction(e->{Vehicle v=vehicles.getSelectionModel().getSelectedItem();if(v==null)return;Actor a=actor.get();String text=note.getText();long expected=run;
            act(()->service.report(key(),expected,a,v.session(),v.spot(),v.plate(),text));});
        inspect.setOnAction(e->{Case k=selectedCase;if(k==null)return;Actor a=actor.get();String ref=presented.getText(),text=note.getText();
            act(()->service.inspect(key(),k.run(),a,k.id(),k.revision(),ref,text));});
        review.setOnAction(e->{Case k=selectedCase;Check check=latest;if(k==null||check==null)return;Actor a=actor.get();String text=note.getText();
            act(()->service.review(key(),k.run(),a,k.id(),k.revision(),check.id(),text));});
        dismiss.setOnAction(e->{Case k=selectedCase;if(k==null)return;Actor a=actor.get();String text=note.getText();
            act(()->service.dismiss(key(),k.run(),a,k.id(),k.revision(),text));});
        grant.setOnAction(e->{try{long id=Long.parseLong(session.getText().strip()),duration=Math.multiplyExact(Long.parseLong(days.getText().strip()),86400);Actor a=actor.get();String ref=reference.getText().strip(),text=permitNote.getText();long expected=run;
            act(()->service.grant(key(),expected,a,id,ref,duration,text));}catch(IllegalArgumentException|ArithmeticException ex){feedback.setText("Enter a session ID and 1–366 whole days");}});
        preregister.setOnAction(e->{try{long duration=Math.multiplyExact(Long.parseLong(days.getText().strip()),86400);Actor a=actor.get();String plate=registeredPlate.getText().strip(),ref=reference.getText().strip(),text=permitNote.getText();long expected=run;
            act(()->service.grantRegistered(key(),expected,a,plate,ref,duration,text));}catch(IllegalArgumentException|ArithmeticException ex){feedback.setText("Enter a registered plate and 1–366 whole days");}});
        revoke.setOnAction(e->{Permit p=permits.getSelectionModel().getSelectedItem();if(p==null)return;Actor a=actor.get();String text=permitNote.getText();long expected=run;
            act(()->service.revoke(key(),expected,a,p.reference(),p.revision(),text));});
        buttons();
    }
    void selectCase(Case k){caseId.setText(Long.toString(k.id()));selectedCase=k;refresh();}
    void refresh(){
        if(closed)return;if(busy){pending=true;return;}pending=false;busy=true;buttons();String selected=caseId.getText().strip();
        worker.execute(()->{try{
            Snapshot result=service.snapshot();Case k=null;if(!selected.isEmpty())k=security.detail(result.run(),Long.parseLong(selected.replace("#",""))).incident();Case loaded=k;
            List<Check> caseChecks=k!=null&&AccessibilityService.CATEGORY.equals(k.category())?service.checks(result.run(),k.id()):List.of();
            Platform.runLater(()->{if(closed)return;run=result.run();Vehicle previous=vehicles.getSelectionModel().getSelectedItem();vehicles.getItems().setAll(result.vehicles());
                if(previous!=null)result.vehicles().stream().filter(v->v.session()==previous.session()).findFirst().ifPresent(v->vehicles.getSelectionModel().select(v));
                permits.getItems().setAll(result.permits());selectedCase=loaded;latest=null;var text=new StringBuilder();
                if(loaded!=null){caseInfo.setText("Case #"+loaded.id()+" · "+loaded.state()+" · Patrol: "+loaded.assigned()+"\n"+loaded.spot()+" · "+loaded.plate()+" · Revision "+loaded.revision());
                    for(Check check:caseChecks){if(latest==null)latest=check;text.append("Check #").append(check.id()).append(" · ").append(check.finding()).append(" · ").append(check.actor()).append("\n").append(time(check.at())).append("\n").append(check.explanation()).append("\n").append(check.evidence()).append("\nReview: ").append(check.reviewedAt()==null?"PENDING":check.reviewer()+" · "+time(check.reviewedAt())).append("\n\n");}
                }else caseInfo.setText("Open an accessibility case from Cases & handling");
                history.setText(text.toString());history.positionCaret(0);summary.setText("Run #"+run+" · "+time(result.at())+" · Demo fine "+result.currency()+" "+result.fine()+" · "+result.policy());
                busy=false;buttons();if(pending)refresh();
            });
        }catch(Exception e){fail(e);}});
    }
    private void act(Callable<Accessibility.Result> work){
        if(busy||closed)return;busy=true;buttons();feedback.setText("Saving accessibility operation…");
        worker.execute(()->{try{var result=work.call();Platform.runLater(()->{if(closed)return;feedback.setText(result.status()+" · "+result.message());busy=false;buttons();
            if(result.caseId()!=null)caseId.setText(Long.toString(result.caseId()));changed.run();refresh();
            if(result.caseId()!=null&&(result.status().equals("CREATED")||result.status().equals("EXISTING")))openCase.accept(result.caseId());
        });}catch(Exception e){fail(e);}});
    }
    private void fail(Exception e){Platform.runLater(()->{if(!closed){busy=false;feedback.setText("Accessibility operation unavailable: "+e.getMessage());buttons();}});}
    private void buttons(){
        Actor a=actor.get();boolean center=a!=null&&a.role()==Role.CONTROL_CENTER,patrol=a!=null&&a.role()==Role.MOBILE_SECURITY;
        report.setDisable(busy||run<0||!patrol||vehicles.getSelectionModel().getSelectedItem()==null);
        inspect.setDisable(busy||!patrol||selectedCase==null||!AccessibilityService.CATEGORY.equals(selectedCase.category())||selectedCase.state()!=State.IN_PROGRESS||!a.id().equals(selectedCase.assigned()));
        review.setDisable(busy||!center||selectedCase==null||selectedCase.state()!=State.AWAITING_REVIEW||latest==null||latest.reviewedAt()!=null);
        dismiss.setDisable(busy||!center||selectedCase==null||!AccessibilityService.CATEGORY.equals(selectedCase.category())||selectedCase.state()==State.CLOSED);
        grant.setDisable(busy||!center||run<0);preregister.setDisable(busy||!center||run<0);revoke.setDisable(busy||!center||permits.getSelectionModel().getSelectedItem()==null);refresh.setDisable(busy);load.setDisable(busy);back.setDisable(busy||selectedCase==null);
    }
    private static Label label(String s){var label=new Label(s);label.setWrapText(true);return label;}
    private static <T> void column(TableView<T> table,String title,int width,Function<T,String> value){var c=new TableColumn<T,String>(title);c.setPrefWidth(width);c.setSortable(false);c.setCellValueFactory(v->new ReadOnlyStringWrapper(value.apply(v.getValue())));table.getColumns().add(c);table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);}
    private static String time(long at){return TIME.format(Instant.ofEpochSecond(at));}
    private static String key(){return UUID.randomUUID().toString();}
    @Override public void close(){closed=true;worker.shutdownNow();}
}
