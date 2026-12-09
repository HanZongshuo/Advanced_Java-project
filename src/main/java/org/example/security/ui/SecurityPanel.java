/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security.ui;

import static org.example.security.SecurityOperations.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.example.security.SecurityService;

public final class SecurityPanel extends BorderPane implements AutoCloseable {
    private static final int SIZE=25;
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private final SecurityService service;
    private final Runnable changed;
    private final AccessibilityPanel accessibility;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->Thread.ofPlatform().daemon().name("security-operations-ui").unstarted(r));
    private final ChoiceBox<Actor> identity=new ChoiceBox<>();
    private final ChoiceBox<String> state=new ChoiceBox<>(),category=new ChoiceBox<>(),assignee=new ChoiceBox<>();
    private final ChoiceBox<Outcome> outcome=new ChoiceBox<>();
    private final CheckBox mine=new CheckBox("My reports / assignments");
    private final TextField search=new TextField(),spot=new TextField(),plate=new TextField();
    private final TextArea report=new TextArea(),note=new TextArea(),history=new TextArea();
    private final Label summary=new Label(),selection=new Label("Select a case"),facts=new Label(),feedback=new Label(),pager=new Label();
    private final TableView<Case> table=new TableView<>();
    private final TabPane tabs=new TabPane();
    private final Button refresh=new Button("Refresh"),reset=new Button("Reset filters"),create=new Button("Submit patrol report"),
            assign=new Button("Assign / reassign"),start=new Button("Start handling"),send=new Button("Submit field feedback"),
            reviewReturn=new Button("Return for follow-up"),close=new Button("Review & close"),reopen=new Button("Reopen case"),
            addNote=new Button("Add note"),previous=new Button("Previous"),next=new Button("Next");
    private long run=-1,total,detailTicket,observedClock=Long.MIN_VALUE;
    private int page;
    private boolean busy,closed,refreshPending;
    public SecurityPanel(SecurityService service,org.example.security.AccessibilityService accessibilityService,Runnable changed){
        this.service=service;this.changed=changed;setPadding(new Insets(18,24,18,24));
        getStylesheets().add(SecurityPanel.class.getResource("/security-operations.css").toExternalForm());
        identity.getItems().setAll(ACTORS);identity.setValue(CENTER);identity.setId("security-identity");
        accessibility=new AccessibilityPanel(accessibilityService,service,identity::getValue,()->{changed.run();refresh();},this::openCase);
        state.getItems().add("ALL");for(State s:State.values())state.getItems().add(s.name());state.setValue("ALL");state.setId("security-state");
        search.setPromptText("Bay, plate or #case ID");search.setPrefWidth(230);search.setId("security-search");
        var title=new Label("Security reports & field feedback");title.getStyleClass().add("section-title");
        var roleHint=new Label("LOCAL DEMO IDENTITIES · Patrol reports → control center assigns → assigned patrol handles → control center reviews");roleHint.setWrapText(true);
        feedback.setWrapText(true);summary.getStyleClass().add("security-summary");
        var head=new VBox(8,title,roleHint,new FlowPane(9,9,new Label("Act as"),identity,mine,search,state,refresh,reset),summary,feedback);
        head.setPadding(new Insets(0,0,12,0));setTop(head);
        table.setId("security-cases");table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        column("Case / category",160,b->"#"+b.id()+"\n"+b.category());column("Bay / plate",145,b->b.spot()+"\n"+b.plate());
        column("State",135,b->b.state().name());column("Assigned patrol",110,b->b.assigned()==null?"—":b.assigned());column("Origin",100,Case::origin);
        table.setPlaceholder(new Label("No matching cases. Submit a patrol report or advance the simulation to detect incidents."));
        table.getSelectionModel().selectedItemProperty().addListener((o,old,b)->inspect(b));
        assignee.getItems().setAll(PATROL_ONE.id(),PATROL_TWO.id());assignee.getSelectionModel().selectFirst();assignee.setId("security-assignee");
        outcome.getItems().setAll(Outcome.values());outcome.getSelectionModel().selectFirst();outcome.setId("security-outcome");
        note.setPromptText("Required action / feedback note (1–500 characters)");note.setPrefRowCount(3);note.setWrapText(true);note.setId("security-action-note");
        history.setEditable(false);history.setPrefRowCount(8);history.setWrapText(true);history.setId("security-case-history");facts.setWrapText(true);
        selection.getStyleClass().add("security-selection");
        assign.setId("assign-security-case");start.setId("start-security-case");send.setId("feedback-security-case");reviewReturn.setId("return-security-case");
        close.setId("close-security-case");reopen.setId("reopen-security-case");addNote.setId("note-security-case");
        var actions=new VBox(9,new FlowPane(8,8,new Label("Assign to"),assignee,assign),new FlowPane(8,8,start,new Label("Field outcome"),outcome,send),
                new FlowPane(8,8,reviewReturn,close,reopen,addNote));
        var access=new Button("Open accessibility check");access.setId("open-accessibility-check");actions.getChildren().add(access);
        access.setOnAction(e->{Case k=selected();if(k!=null&&k.category().equals(org.example.security.AccessibilityService.CATEGORY)){accessibility.selectCase(k);tabs.getSelectionModel().select(2);}});
        var safety=new Label("Closing a case does not waive a fine or move a vehicle. Sensor-linked cases need the original condition to clear before control-center closure.");safety.setWrapText(true);safety.getStyleClass().add("muted");
        var detail=new VBox(10,selection,facts,new Separator(),new Label("Action / field feedback"),note,actions,safety,new Separator(),new Label("Case history · latest 100"),history);
        detail.getStyleClass().add("security-card");detail.setMinWidth(370);detail.setPrefWidth(520);
        var detailScroll=new ScrollPane(detail);detailScroll.setFitToWidth(true);detailScroll.setMinWidth(390);
        var cases=new BorderPane();var split=new SplitPane(table,detailScroll);split.setDividerPositions(.58);cases.setCenter(split);
        var pages=new HBox(12,previous,pager,next);pages.setPadding(new Insets(10,0,0,0));cases.setBottom(pages);
        category.getItems().setAll(CATEGORIES);category.getSelectionModel().selectFirst();category.setId("security-report-category");
        spot.setPromptText("Existing bay ID, e.g. WEST-L08-01");spot.setId("security-report-bay");plate.setPromptText("Observed plate (optional)");plate.setId("security-report-plate");
        report.setPromptText("What was observed, assistance needed and location details (1–500 characters)");report.setWrapText(true);report.setPrefRowCount(5);report.setId("security-report-description");
        create.setId("submit-security-report");
        var reportHint=new Label("Reports are sent to the control-center inbox. Existing sensor incidents already appear in Cases; add notes there to avoid a duplicate report.");reportHint.setWrapText(true);
        var reportBox=new VBox(12,new Label("Report an observation or request assistance"),reportHint,
                new FlowPane(12,10,new Label("Category"),category),new Label("Bay"),spot,new Label("Plate"),plate,new Label("Observation / assistance request"),report,create);
        reportBox.setPadding(new Insets(16));reportBox.setMaxWidth(850);
        var reportScroll=new ScrollPane(reportBox);reportScroll.setFitToWidth(true);
        tabs.getTabs().setAll(new Tab("Cases & handling",cases),new Tab("New patrol report",reportScroll),new Tab("Accessibility",accessibility));tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);setCenter(tabs);
        tabs.getSelectionModel().selectedIndexProperty().addListener((o,old,index)->{if(index.intValue()==2)accessibility.refresh();});
        refresh.setOnAction(e->refresh());search.setOnAction(e->{page=0;refresh();});state.setOnAction(e->{page=0;refresh();});mine.setOnAction(e->{page=0;refresh();});
        identity.setOnAction(e->{mine.setSelected(identity.getValue().role()==Role.MOBILE_SECURITY);page=0;buttons();refresh();accessibility.refresh();});
        reset.setOnAction(e->{search.clear();state.setValue("ALL");mine.setSelected(false);page=0;refresh();});
        previous.setOnAction(e->{if(page>0){page--;refresh();}});next.setOnAction(e->{if(((long)page+1)*SIZE<total){page++;refresh();}});
        create.setOnAction(e->{Actor a=identity.getValue();String type=category.getValue(),bay=spot.getText(),p=plate.getText(),text=report.getText();long expected=run;
            act(()->service.report(key(),expected,a,type,bay.strip(),p,text));});
        assign.setOnAction(e->command(Action.ASSIGN));start.setOnAction(e->command(Action.START));send.setOnAction(e->command(Action.FEEDBACK));
        reviewReturn.setOnAction(e->command(Action.RETURN));close.setOnAction(e->command(Action.CLOSE));reopen.setOnAction(e->command(Action.REOPEN));addNote.setOnAction(e->command(Action.NOTE));
        controls(false);
    }
    public void openCase(long caseId){
        mine.setSelected(false);page=0;search.setText("#"+caseId);state.setValue("ALL");tabs.getSelectionModel().selectFirst();refresh();
    }
    public void refreshAt(long clock){if(!busy&&observedClock!=clock){observedClock=clock;refresh();}}
    public void refresh(){
        if(closed)return;if(busy){refreshPending=true;return;}refreshPending=false;Actor actor=identity.getValue();Filter f;
        try{f=new Filter(search.getText(),state.getValue(),mine.isSelected(),page,SIZE);}catch(IllegalArgumentException error){feedback.setText("Invalid security filter: "+error.getMessage());return;}
        Case selected=selected();controls(true);
        worker.execute(()->{
            try{Page result=service.page(actor,f);Platform.runLater(()->{
                if(closed)return;run=result.run();total=result.total();table.getItems().setAll(result.cases());
                summary.setText("Run #"+run+" · "+time(result.at())+" · Matching: "+total+" · Open: "+result.open()+" · Awaiting review: "+result.review()+" · Closed: "+result.closed());
                pager.setText("Page "+(page+1)+" / "+Math.max(1,(total+SIZE-1)/SIZE)+" · "+SIZE+" per page");controls(false);
                if(refreshPending){refresh();return;}
                if(page>0&&result.cases().isEmpty()){page=(int)Math.max(0,(total-1)/SIZE);refresh();return;}
                Case target=result.cases().stream().filter(b->selected!=null&&selected.id()==b.id()).findFirst().orElse(result.cases().isEmpty()?null:result.cases().getFirst());
                if(target!=null)table.getSelectionModel().select(target);else inspect(null);
            });}catch(Exception error){fail(error);}
        });
    }
    private void inspect(Case b){
        long ticket=++detailTicket;
        if(b==null){selection.setText("Select a case");facts.setText("");history.clear();buttons();return;}
        renderFacts(b);buttons();
        worker.execute(()->{
            try{Detail d=service.detail(b.run(),b.id());var text=new StringBuilder();for(Event e:d.history())text.append(time(e.at())).append(" · ").append(e.type()).append(" · ").append(e.result())
                    .append(" · ").append(e.actor()).append("\n").append(e.oldState()).append(" → ").append(e.newState()).append("\n").append(e.message()).append("\n\n");
                Platform.runLater(()->{if(!closed&&ticket==detailTicket){history.setText(text.toString());history.positionCaret(0);}});
            }catch(Exception error){Platform.runLater(()->{if(!closed&&ticket==detailTicket)history.setText("History unavailable: "+error.getMessage());});}
        });
    }
    private void renderFacts(Case b){
        selection.setText("Case #"+b.id()+" · "+b.state());
        facts.setText(b.category()+" · "+b.spot()+" · "+(b.plate().isEmpty()?"No plate reported":b.plate())+"\nOrigin: "+b.origin()+" · Reported by: "+b.reporter()
                +"\nAssigned: "+(b.assigned()==null?"Unassigned":b.assigned())+"\nObserved: "+time(b.observedAt())+"\n"+b.summary()
                +(b.violation()==null?"":"\nSensor violation #"+b.violation()+" · "+(b.sourceResolvedAt()==null?"ACTIVE":"CLEARED "+time(b.sourceResolvedAt())))
                +(b.outcome()==null?"":"\nField outcome: "+b.outcome()+"\n"+b.feedback())+"\nRevision: "+b.revision());
    }
    private void command(Action action){Case b=selected();if(b==null)return;Actor a=identity.getValue();String agent=assignee.getValue(),text=note.getText();Outcome answer=outcome.getValue();
        act(()->service.act(key(),b.run(),b.id(),b.revision(),a,action,agent,answer,text));}
    private void act(Callable<Result> action){
        if(busy||closed)return;controls(true);feedback.setText("Saving security operation…");
        worker.execute(()->{try{Result r=action.call();Platform.runLater(()->{if(!closed){feedback.setText(r.status()+" · Case #"+r.caseId()+" · "+r.message());controls(false);changed.run();
            if(r.status().equals("CREATED")){spot.clear();plate.clear();report.clear();openCase(r.caseId());}else refresh();
        }});}catch(Exception e){fail(e);}});
    }
    private void fail(Exception error){Platform.runLater(()->{if(!closed){controls(false);feedback.setText("Security operation unavailable: "+error.getMessage());}});}
    private void controls(boolean value){busy=value;table.setDisable(value);identity.setDisable(value);search.setDisable(value);state.setDisable(value);mine.setDisable(value);refresh.setDisable(value);reset.setDisable(value);
        previous.setDisable(value||page==0);next.setDisable(value||((long)page+1)*SIZE>=total);create.setDisable(value||run<0);buttons();}
    private void buttons(){
        Case b=selected();Actor a=identity.getValue();boolean center=a!=null&&a.role()==Role.CONTROL_CENTER,owner=b!=null&&a!=null&&a.role()==Role.MOBILE_SECURITY&&a.id().equals(b.assigned());
        boolean unavailable=busy||b==null;
        assign.setDisable(unavailable||!center||(b.state()!=State.NEW&&b.state()!=State.ASSIGNED&&b.state()!=State.IN_PROGRESS));
        start.setDisable(unavailable||!owner||b.state()!=State.ASSIGNED);send.setDisable(unavailable||!owner||b.state()!=State.IN_PROGRESS||b.category().equals(org.example.security.AccessibilityService.CATEGORY));
        reviewReturn.setDisable(unavailable||!center||b.state()!=State.AWAITING_REVIEW);close.setDisable(unavailable||!center||b.state()!=State.AWAITING_REVIEW);
        reopen.setDisable(unavailable||!center||b.state()!=State.CLOSED);addNote.setDisable(unavailable||b.state()==State.CLOSED);
    }
    private Case selected(){return table.getSelectionModel().getSelectedItem();}
    private void column(String name,int width,Function<Case,String> value){var c=new TableColumn<Case,String>(name);c.setPrefWidth(width);c.setSortable(false);c.setCellValueFactory(v->new ReadOnlyStringWrapper(value.apply(v.getValue())));table.getColumns().add(c);}
    private static String time(long value){return TIME.format(Instant.ofEpochSecond(value));}
    private static String key(){return UUID.randomUUID().toString();}
    @Override public void close(){closed=true;++detailTicket;worker.shutdownNow();accessibility.close();}
}
