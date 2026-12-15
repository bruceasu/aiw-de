package me.asu.aidev.goal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.AgentFactorySettings;
import me.asu.aidev.execution.guard.GuardContract;
import me.asu.aidev.execution.pricing.ModelUsageView;
import me.asu.aidev.fleet.jdbc.JdbcFleetAdmissionBudgetRepository;
import me.asu.aidev.goal.application.GoalBusiness.*;
import me.asu.aidev.goal.domain.GoalData.Draft;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.goal.protocol.http.GoalBusinessController;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workflow.application.WorkflowRuns;
import me.asu.aidev.workflow.jdbc.JdbcRecommendationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GoalBusinessTest {
    private static final String OWNER="owner", ZONE="Asia/Tokyo";
    private static final Terms FIRST=new Terms("Client A","Send one weekly brief","2026-12-17",ZONE);
    private static final Terms LATER=new Terms("Client A","Two briefs","2026-12-24",ZONE);
    private static final FollowUp NONE=new FollowUp("",null,ZONE);
    private final SingleConnectionDataSource data=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
    private final JdbcTemplate jdbc=new JdbcTemplate(data);
    private final GoalRepository goals=new GoalRepository(jdbc);
    private final WorkflowRuns workflows=mock(WorkflowRuns.class);
    private final GoalBusiness business=businessWith(workflows);
    private final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(data));
    private Draft goal;
    private String id;

    private GoalBusiness businessWith(WorkflowRuns runs) {
        return new GoalBusiness(goals,runs,new JdbcRecommendationRepository(jdbc),
                new JdbcFleetAdmissionBudgetRepository(jdbc,data,null),new ModelUsageView(new AuthorityRepository(jdbc)));
    }

    @BeforeEach void setup(){
        for(String name:List.of("V1__initial_schema","V2__worker_team_review","V3__member_skill_improvements"))
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/"+name+".sql")).execute(data);
        jdbc.execute("PRAGMA foreign_keys=ON");
        goal=goals.create(OWNER);id=goal.id();
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V4__goal_business_revision.sql")).execute(data);
    }
    @AfterEach void close(){data.destroy();}

    private Detail save(long rev,Terms terms,FollowUp step) {
        return tx.execute(status->business.save(OWNER,id,new Save(rev,goal.revision(),terms,step)));
    }
    private Detail decide(long rev,String action,Long draft,String reference) {
        return tx.execute(status->business.decide(OWNER,id,new Decision(rev,goal.revision(),action,draft,reference)));
    }
    private Snapshot confirmed() {
        save(0,FIRST,NONE);
        return decide(1,"CONFIRM",1L,"Email #100").latest().snapshot();
    }

    @Test void businessUpdatesNeverRewriteModelInputsOrCreateDuplicateItems(){
        assertThat(business.read(OWNER,id).latest()).isNull();
        var first=save(0,FIRST,NONE);
        assertThat(first.goalId()).isEqualTo(id);
        assertThat(first.latest().snapshot().confirmed()).isNull();
        assertThat(first.latest().snapshot().draft().version()).isOne();
        assertThat(save(1,FIRST,NONE)).isEqualTo(first);
        assertThatThrownBy(()->save(0,FIRST,NONE)).isInstanceOf(IllegalStateException.class);
        // Multiple employee assignments for this wish must not multiply its business record.
        for(int i=0;i<2;i++) {
            jdbc.update("INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms) VALUES(?,?,?,'TASK','Do work',1)","reply-"+i,id,i);
            jdbc.update("INSERT INTO goal_manager_turn(goal_id,source_revision,advice_id,message,execution_id) VALUES(?,?,?,'Review',?)",
                    id,i,"reply-"+i,"execution-"+i);
        }
        assertThat(goals.get(id,OWNER)).isEqualTo(goal);
        assertThat(goals.encode(goals.list(OWNER))).doesNotContain("Client A","weekly brief","Tokyo");
        assertThat(business.list(OWNER,false,0).items()).singleElement().satisfies(row->{
            assertThat(row.goalId()).isEqualTo(id);
            assertThat(row.confirmed()).isFalse();
        });
        assertThat(business.history(OWNER,id,0).items()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isZero();
    }

    @Test void followUpChangesNeverCreateNewTermsOrInvalidateConfirmation(){
        var first=confirmed();
        var follow=new FollowUp("Check next dates","2026-12-13","Europe/London");
        var updated=save(2,FIRST,follow).latest();
        assertThat(updated.kind()).isEqualTo("FOLLOW_UP");
        assertThat(updated.snapshot().confirmed()).isEqualTo(first.confirmed());
        assertThat(updated.snapshot().draft()).isNull();
        assertThat(updated.snapshot().lastVersion()).isOne();
        assertThat(business.list(OWNER,false,0).items().getFirst().followUp()).isEqualTo(follow);
        assertThat(goals.encode(business.list(OWNER,false,0))).doesNotContain("Email #100","one weekly brief");
    }

    @Test void rollbackDoesNotLeaveAPartialRecordOrAdvanceTheRevision(){
        tx.executeWithoutResult(status->{
            business.save(OWNER,id,new Save(0L,0L,FIRST,NONE));
            business.decide(OWNER,id,new Decision(1L,0L,"CONFIRM",1L,"Note #1"));
            status.setRollbackOnly();
        });
        assertThat(business.read(OWNER,id).latest()).isNull();
        assertThat(business.list(OWNER,false,0).items()).isEmpty();
        assertThat(save(0,FIRST,NONE).latest().revision()).isOne();
    }

    @Test void confirmedTermsRemainInForceUntilTheExactNewVersionIsRecorded(){
        var first=confirmed();
        var proposed=save(2,LATER,NONE).latest().snapshot();
        assertThat(proposed.confirmed()).isEqualTo(first.confirmed());
        assertThat(proposed.draft().version()).isEqualTo(2);
        assertThatThrownBy(()->decide(3,"CONFIRM",1L,"prior")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->decide(3,"CONFIRM",2L,"  ")).isInstanceOf(IllegalArgumentException.class);
        var item=business.list(OWNER,false,0).items().getFirst();
        assertThat(item.version()).isOne();
        assertThat(item.pendingVersion()).isEqualTo(2L);
        assertThat(item.deliveryDate()).isEqualTo(FIRST.deliveryDate());
        var change=decide(3,"CONFIRM",2L,"Meeting note #2").latest();
        assertThat(change.snapshot().confirmed().offer().terms()).isEqualTo(LATER);
        assertThat(change.snapshot().draft()).isNull();
        assertThatThrownBy(()->decide(3,"CONFIRM",2L,"Meeting note #2")).isInstanceOf(IllegalStateException.class);
        var history=business.history(OWNER,id,0).items();
        assertThat(history).extracting(Change::kind).containsExactly("CONFIRM","DRAFT","CONFIRM","DRAFT");
        assertThat(history.get(2).snapshot()).isEqualTo(first);
        assertThat(business.list(OWNER,false,0).items().getFirst().deliveryDate()).isEqualTo(LATER.deliveryDate());
    }

    @Test void withdrawingAnAmendmentDoesNotReuseItsVersionNumber(){
        var first=confirmed();
        save(2,LATER,NONE);
        assertThatThrownBy(()->save(3,FIRST,NONE)).isInstanceOf(IllegalArgumentException.class);
        var reverted=decide(3,"WITHDRAW",2L,null).latest().snapshot();
        assertThat(reverted.draft()).isNull();
        assertThat(reverted.confirmed()).isEqualTo(first.confirmed());
        assertThat(save(4,LATER,NONE).latest().snapshot().draft().version()).isEqualTo(3);
        assertThatThrownBy(()->decide(5,"CONFIRM",2L,"Withdrawn offer")).isInstanceOf(IllegalStateException.class);
    }

    @Test void competingEditsAndChangesToTheSourceWishAreRejected(){
        var draft=save(0,FIRST,NONE);
        save(1,LATER,NONE);
        assertThatThrownBy(()->save(1,FIRST,NONE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->decide(1,"CONFIRM",1L,"stale")).isInstanceOf(IllegalStateException.class);
        var changed=goals.save(goal,"Updated wish",goal.content(),false,false);
        assertThatThrownBy(()->save(2,FIRST,NONE)).isInstanceOf(IllegalStateException.class);
        goal=changed;
        assertThat(business.read(OWNER,id).goalRevision()).isEqualTo(1);
        assertThat(business.read(OWNER,id).latest().snapshot().draft().sourceRevision()).isEqualTo(draft.goalRevision());
        assertThat(save(2,FIRST,NONE).latest().snapshot().draft().sourceRevision()).isEqualTo(1);
    }

    @Test void ownershipIsVerifiedOnEveryReadAndWrite(){
        confirmed();
        assertThat(business.list("another",false,0).items()).isEmpty();
        assertThatThrownBy(()->business.read("another",id)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->business.history("another",id,0)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->business.save("another",id,new Save(2L,0L,LATER,NONE))).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->business.decide("another",id,new Decision(2L,0L,"PAUSE",null,null))).isInstanceOf(SecurityException.class);
        assertThat(business.read(OWNER,id).latest().revision()).isEqualTo(2);
    }

    @Test void deletionIsReadOnlyAndPauseIsIndependentOfWishAndAgreement(){
        var first=confirmed();
        goal=goals.save(goal,goal.title(),goal.content(),true,true);
        assertThat(business.list(OWNER,false,0).items().getFirst().deleted()).isTrue();
        assertThat(business.read(OWNER,id).latest().snapshot()).isEqualTo(first);
        assertThatThrownBy(()->save(2,LATER,NONE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->decide(2,"PAUSE",null,null)).isInstanceOf(IllegalStateException.class);
        goal=goals.save(goal,goal.title(),goal.content(),false,true);
        assertThatThrownBy(()->decide(2,"RESUME",null,null)).isInstanceOf(IllegalStateException.class);
        decide(2,"PAUSE",null,null);
        assertThat(business.list(OWNER,false,0).items()).isEmpty();
        assertThat(business.list(OWNER,true,0).items()).hasSize(1);
        assertThatThrownBy(()->save(3,LATER,NONE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->decide(3,"PAUSE",null,null)).isInstanceOf(IllegalStateException.class);
        assertThat(decide(3,"RESUME",null,null).latest().snapshot()).isEqualTo(first);
        assertThat(goals.get(id,OWNER)).isEqualTo(goal);
    }

    @Test void queueUsesTheEarliestLocalCalendarBoundaryWithUndatedItemsLast(){
        confirmed();
        save(2,LATER,NONE);
        for(String zone:List.of("UTC","America/New_York","Europe/London")){
            var wish=goals.create(OWNER);
            String date=zone.startsWith("Europe")?null:FIRST.deliveryDate();
            business.save(OWNER,wish.id(),new Save(0L,0L,new Terms(zone,"Scope",date,zone),NONE));
        }
        var next=goals.create(OWNER);
        var follow=new FollowUp("Call","2026-12-16","America/Los_Angeles");
        business.save(OWNER,next.id(),new Save(0L,0L,new Terms("Earlier action","Scope","2027-02-14","UTC"),follow));
        assertThat(business.list(OWNER,false,0).items()).extracting(Item::clientAlias)
                .containsExactly("Earlier action","Client A","UTC","America/New_York","Europe/London");
        long due=LocalDate.parse(FIRST.deliveryDate()).atStartOfDay(ZoneId.of(ZONE)).toInstant().toEpochMilli();
        assertThat(jdbc.queryForObject("SELECT next_date_ms FROM goal_business_revision WHERE goal_id=? AND revision=3",
                Long.class,id)).isEqualTo(due);
    }

    @Test void invalidDatesZonesAndIncompleteInputsLeaveNoHistory(){
        for(var invalid:List.of(new Terms("","Job",null,ZONE),new Terms("A","",null,ZONE),
                new Terms("A","x".repeat(3001),null,ZONE),new Terms("A","Job","2026-02-29",ZONE),
                new Terms("A","Job","2011-12-30","Pacific/Apia"),new Terms("A","Job",null,"not-a-zone"))){
            assertThatThrownBy(()->save(0,invalid,NONE)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->save(0,FIRST,new FollowUp("","2026-12-13",ZONE))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->business.save(OWNER,id,new Save(null,0L,FIRST,NONE))).isInstanceOf(IllegalStateException.class);
        assertThat(business.history(OWNER,id,0).items()).isEmpty();
    }

    @Test void historyAndQueueAreBoundedAndNeverReturnOlderSnapshotsAsActive(){
        for(int i=0;i<21;i++){
            save(i,FIRST,new FollowUp("Step "+i,null,ZONE));
            if(i>0){
                var wish=goals.create(OWNER);
                business.save(OWNER,wish.id(),new Save(0L,0L,new Terms("Other "+i,"Job",null,"UTC"),NONE));
            }
        }
        assertThat(business.list(OWNER,false,0).items()).hasSize(20);
        assertThat(business.list(OWNER,false,0).more()).isTrue();
        assertThat(business.list(OWNER,false,1).items()).hasSize(1);
        assertThat(business.history(OWNER,id,0).items().getFirst().snapshot().followUp().nextStep()).isEqualTo("Step 20");
        assertThat(business.history(OWNER,id,1).items()).singleElement().satisfies(row->assertThat(row.revision()).isOne());
        assertThatThrownBy(()->business.history(OWNER,id,-1)).isInstanceOf(IllegalArgumentException.class);
    }

    // V4 wishes and their original agreement must survive the upgrade to V5 unchanged.
    private GoalDelivery beginDelivery(){
        confirmed();
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V5__goal_delivery.sql")).execute(data);
        return business.delivery(OWNER,id);
    }
    private GoalDelivery withReport(){
        beginDelivery();
        jdbc.update("INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms) VALUES('reply',?,0,'TASK','Write',1)",id);
        jdbc.update("INSERT INTO goal_manager_turn(goal_id,source_revision,advice_id,message,execution_id) VALUES(?,0,'reply','Review','run')",id);
        jdbc.update("INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms) VALUES('w','local',1,'ACTIVE',0,0,0)");
        jdbc.update("""
            INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,attempt_no,created_at_epoch_ms,updated_at_epoch_ms)
            VALUES('task','EXTERNAL_WORK','COMPLETED','flexible-plan','run',0,2,0,1)
            """);
        jdbc.update("""
            INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,finished_at_epoch_ms,completion_verdict,completion_summary)
            VALUES('old','task',1,'w','first','FAILED',0,1,NULL,NULL),('done','task',2,'w','second','COMPLETED',2,3,'PASS',?)
            ""","x".repeat(480)+"original");
        when(workflows.completedTaskForDelivery("run")).thenReturn(Optional.of("task"));
        return business.delivery(OWNER,id);
    }
    private GoalDelivery.Add command(GoalDelivery view,String kind,Integer target,Map<String,String> fields) {
        return new GoalDelivery.Add(view.business().goalRevision(),view.business().latest().revision(),view.entries().size(),
                kind,target,fields,view.source()==null?null:view.source().digest());
    }
    private GoalDelivery add(GoalDelivery view,String kind,Integer target,Map<String,String> fields) {
        return tx.execute(status->business.recordDelivery(OWNER,id,command(view,kind,target,fields)));
    }
    private GoalDelivery review(GoalDelivery view,String artifact,String result) {
        return add(view,"REVIEW",null,Map.of("artifact",artifact,"result",result,"reference","Manual check"));
    }
    private static final String AT="2025-01-05T09:00:00Z";
    private static final Map<String,String> SENT=Map.of("occurredAt",AT,"reference","Outbox #1");
    private static final Map<String,String> DUE=Map.of("amount","100","currency","hkd","reference","Order #1");
    @Test void economicsKeepsReceiptsExpensesAndIncompleteModelEstimatesSeparate(){
        var view=withReport();
        assertThat(business.economics(OWNER,id).recordedMinutes()).isNull();
        view=add(view,"DUE",null,DUE);
        view=add(view,"RECEIPT",null,receipt("40","HKD","Bank #1","VERIFIED"));
        assertThat(view.balance().remaining()).isEqualTo("60");
        view=add(view,"RECEIPT",null,receipt("60","HKD","Bank #2","VERIFIED"));
        view=review(view,"Brief v1","PASS");
        int reviewId=view.entries().size();
        view=add(view,"SENT",reviewId,SENT);
        view=add(view,"REPLY",reviewId,Map.of("occurredAt",AT,"result","REPAIR","reference","Client #1"));
        view=add(view,"EFFORT",null,Map.of("minutes","45","reference","Time log"));
        view=add(view,"EFFORT",null,Map.of("minutes","15","reference","Wrong order"));
        view=add(view,"VOID",view.entries().size(),Map.of("reference","Logged against the wrong order"));
        view=add(view,"EXPENSE",null,Map.of("amount","12.50","currency","HKD","reference","Invoice A"));
        view=add(view,"EXPENSE",null,Map.of("amount","2.10","currency","USD","reference","Invoice B"));
        assertThat(view.balance().verified()).isEqualTo("100");
        assertThat(view.balance().remaining()).isEqualTo("0");
        assertThat(view.balance().receipts()).hasSize(2);
        assertThat(business.economics(OWNER,id).directExpenses())
                .containsExactlyInAnyOrderEntriesOf(Map.of("HKD","12.50","USD","2.10"));

        jdbc.update("""
                INSERT INTO workflow_execution(id,actor,version,state,run_json,updated_ms,request_id,request_digest)
                VALUES ('run',?,1,'COMPLETED','{}',0,'job','digest')
                """,OWNER);
        jdbc.update("""
                INSERT INTO model_usage_request(attempt_id,request_id,task_id,worker_id,provider,model,protocol,purpose,
                    connection_kind,price_scope,service_tier,started_ms,state,request_digest)
                VALUES ('old','priced','task','w','provider','model','test','TASK','API','PUBLIC','standard',1,'COMPLETED','a'),
                       ('done','unpriced','task','w','provider','model','test','TASK','API','PUBLIC','standard',2,'COMPLETED','b')
                """);
        jdbc.update("INSERT INTO model_price_snapshot VALUES ('snapshot','provider','example','content','digest','v1',1,1)");
        jdbc.update("""
                INSERT INTO model_price_rule(snapshot_id,rule_id,provider,model,currency,service_tier,valid_from_ms,
                    zone_id,days_json,only_dates_json,excluded_dates_json,input_per_million,cached_per_million,
                    output_per_million,cache_write_included)
                VALUES ('snapshot','rule','provider','model','USD','standard',0,'UTC','[]','[]','[]',0,0,0,FALSE)
                """);
        jdbc.update("""
                INSERT INTO model_usage_estimate VALUES
                    ('old','priced',1,'snapshot','rule','USD',100000,1),
                    ('old','priced',2,'snapshot','rule','USD',125000,2)
                """);
        when(workflows.secretaryExecutionForWish(OWNER,id)).thenReturn("run");
        var totals=business.economics(OWNER,id);
        assertThat(totals.recordedMinutes()).isEqualTo(45);
        assertThat(totals.clientRepairs()).isOne();
        assertThat(totals.modelEstimates()).containsExactly(new GoalBusiness.ModelEstimate("USD","0.125",1));
        assertThat(totals.callsWithoutEstimate()).isOne();
        assertThatThrownBy(()->business.economics("other",id)).isInstanceOf(SecurityException.class);
        jdbc.update("UPDATE workflow_execution SET actor='other' WHERE id='run'");
        assertThat(business.economics(OWNER,id).modelEstimates()).isEmpty();
        assertThat(business.economics(OWNER,id).callsWithoutEstimate()).isZero();
    }
    private static Map<String,String> receipt(String amount,String currency,String ref,String result){
        return Map.of("amount",amount,"currency",currency,"reference",ref,"result",result,"occurredAt",AT);
    }

    @Test void reportAndReviewBelongToOneFinalAttemptAndOneVersion(){
        var start=withReport();
        assertThat(start.entries()).isEmpty();
        assertThat(start.source().attemptId()).isEqualTo("done");
        assertThat(start.source().attemptNo()).isEqualTo(2);
        assertThat(start.source().verdict()).isEqualTo("PASS");
        assertThat(start.source().excerpt()).doesNotContain("original");
        assertThatThrownBy(()->add(start,"SENT",1,SENT)).isInstanceOf(IllegalArgumentException.class);
        var rejected=review(start,"report.pdf v1","REPAIR");
        assertThatThrownBy(()->add(rejected,"SENT",1,SENT)).isInstanceOf(IllegalStateException.class);
        var approved=review(rejected,"report.pdf v2","PASS");
        assertThat(approved.entries().getLast().source()).isEqualTo(start.source());
        assertThatThrownBy(()->add(approved,"SENT",1,SENT)).isInstanceOf(IllegalStateException.class);
        var sent=add(approved,"SENT",2,SENT);
        assertThatThrownBy(()->add(sent,"SENT",2,SENT)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->add(approved,"SENT",2,SENT)).isInstanceOf(IllegalStateException.class);
        assertThat(goals.get(id,OWNER)).isEqualTo(goal);
        assertThat(business.read(OWNER,id).latest().revision()).isEqualTo(2);
        assertThat(business.delivery(OWNER,id)).isEqualTo(sent);
    }

    @Test void evenAnInvisibleChangeToTheReportOrOutputInvalidatesReview(){
        var start=withReport();
        var checked=review(start,"brief v1","PASS");
        jdbc.update("UPDATE execution_attempt SET completion_summary=? WHERE id='done'","x".repeat(480)+"changed");
        var changed=business.delivery(OWNER,id);
        assertThat(changed.source().excerpt()).isEqualTo(start.source().excerpt());
        assertThat(changed.source().digest()).isNotEqualTo(start.source().digest());
        assertThatThrownBy(()->add(checked,"SENT",1,SENT)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->add(changed,"SENT",1,SENT)).isInstanceOf(IllegalStateException.class);
        var again=review(changed,"brief v2","PASS");
        jdbc.update("INSERT INTO task_output_bundle(attempt_id,task_id,repository_ref,directory,created_at_epoch_ms,manifest_json) VALUES('done','task','test','local',0,'{}')");
        assertThatThrownBy(()->add(again,"SENT",2,SENT)).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE work_task SET attempt_no=3 WHERE id='task'");
        assertThat(business.delivery(OWNER,id).source()).isNull();
        assertThat(business.delivery(OWNER,id).entries()).hasSize(2);
    }

    @Test void secretaryAndManagerUseOnlyTheTaskBelongingToThisExecution(){
        var start=withReport();
        when(workflows.secretaryExecutionForWish(OWNER,id)).thenReturn("secretary-run");
        when(workflows.completedTaskForDelivery("secretary-run")).thenReturn(Optional.of("task"));
        assertThat(business.delivery(OWNER,id).source()).isNull();
        assertThatThrownBy(()->review(start,"brief","PASS")).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE work_task SET subject_id='secretary-run' WHERE id='task'");
        assertThat(business.delivery(OWNER,id).source().executionId()).isEqualTo("secretary-run");
        when(workflows.completedTaskForDelivery("secretary-run")).thenReturn(Optional.empty());
        assertThat(business.delivery(OWNER,id).source()).isNull();
    }

    @Test void lateResponseToFirstVersionCannotAcceptTheReplacement(){
        var first=review(withReport(),"First","PASS");
        var fix=Map.of("result","REPAIR","reference","Reply #1","occurredAt",AT);
        assertThatThrownBy(()->add(first,"REPLY",1,fix)).isInstanceOf(IllegalStateException.class);
        var sent=add(first,"SENT",1,SENT);
        var repair=add(sent,"REPLY",1,fix);
        var second=review(repair,"Second","PASS");
        save(2,LATER,NONE);
        decide(3,"CONFIRM",2L,"New scope");
        assertThatThrownBy(()->add(second,"SENT",4,SENT)).isInstanceOf(IllegalStateException.class);
        var revised=business.delivery(OWNER,id);
        assertThatThrownBy(()->add(revised,"SENT",4,SENT)).isInstanceOf(IllegalStateException.class);
        var finalSent=add(review(revised,"Second revised","PASS"),"SENT",5,SENT);
        assertThatThrownBy(()->add(finalSent,"REPLY",5,Map.of("result","ACCEPTED","reference","Early","occurredAt","2024-01-01T00:00:00Z")))
                .isInstanceOf(IllegalArgumentException.class);
        var late=add(finalSent,"REPLY",1,Map.of("result","ACCEPTED","reference","Late #1","occurredAt",AT));
        assertThat(late.entries().getLast().version()).isOne();
        assertThat(late.entries()).filteredOn(e->e.kind().equals("REPLY")).extracting(GoalDelivery.Entry::target).containsExactly(1,1);
        assertThat(late.entries().get(4).version()).isEqualTo(2);
        assertThat(business.list(OWNER,false,0).items()).hasSize(1);
    }

    @Test void qualityKeepsRepairReasonsAttemptsAndEffectiveRepliesOnTheirOwnVersions(){
        var start=withReport();
        var internal=add(start,"REVIEW",null,Map.of("artifact","Brief v1","result","REPAIR",
                "reference","Check v1","reason","The totals do not match"));
        var passed=Map.of("artifact","Brief v2","result","PASS","reference","Check v2");
        var v2=add(internal,"REVIEW",1,passed);
        var sent=add(v2,"SENT",2,SENT);
        var feedback=Map.of("result","REPAIR","reference","Client mail v2","reason","The comparison is missing","occurredAt",AT);
        var repair=add(sent,"REPLY",2,feedback);
        assertThat(add(sent,"REPLY",2,feedback)).isEqualTo(repair);
        assertThatThrownBy(()->add(repair,"REVIEW",2,passed)).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,
                    created_at_epoch_ms,finished_at_epoch_ms,completion_verdict,completion_summary)
                VALUES ('revised','task',3,'w','third','COMPLETED',4,5,'PASS','Added the comparison')
                """);
        jdbc.update("UPDATE work_task SET attempt_no=3 WHERE id='task'");
        var fresh=business.delivery(OWNER,id);
        assertThatThrownBy(()->add(repair,"REVIEW",4,passed)).isInstanceOf(IllegalStateException.class);
        var v3=add(fresh,"REVIEW",4,Map.of("artifact","Brief v3","result","PASS","reference","Check v3"));
        var sent3=add(v3,"SENT",5,SENT);
        var accepted=add(sent3,"REPLY",5,ACCEPTED);
        assertThat(add(sent3,"REPLY",5,ACCEPTED)).isEqualTo(accepted);
        var late=add(accepted,"REPLY",2,Map.of("result","ACCEPTED","reference","Late reply for v2",
                "occurredAt","2025-01-05T10:00:00Z"));
        assertThat(late.acceptedReplies()).containsExactly(8,7);
        assertThat(late.quality()).containsExactly(
                new GoalDelivery.QualityVersion(1,null,null,List.of()),
                new GoalDelivery.QualityVersion(2,3,8,List.of(4)),
                new GoalDelivery.QualityVersion(5,6,7,List.of()));
        assertThat(late.entries().get(0).fields()).containsEntry("reason","The totals do not match");
        assertThat(late.entries().get(3).fields()).containsEntry("reason","The comparison is missing");
        assertThat(late.entries().get(1).target()).isEqualTo(1);
        assertThat(late.entries().get(1).source().attemptId()).isEqualTo("done");
        assertThat(late.entries().get(4).target()).isEqualTo(4);
        assertThat(late.entries().get(4).source().attemptId()).isEqualTo("revised");
        assertThat(business.economics(OWNER,id).clientRepairs()).isOne();
        assertThat(business.delivery(OWNER,id)).isEqualTo(late);

        save(2,LATER,NONE);
        decide(3,"CONFIRM",2L,"Amended scope");
        var amended=business.delivery(OWNER,id);
        assertThatThrownBy(()->add(amended,"REVIEW",4,passed))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("different agreement version");
    }

    @Test void partialReceiptsUseExactDecimalsAndCannotCountTheSameReferenceTwice(){
        var due=add(beginDelivery(),"DUE",null,DUE);
        var forty=add(due,"RECEIPT",null,receipt("40","HKD","Bank-A","VERIFIED"));
        assertThat(forty.balance().verified()).isEqualTo("40");
        assertThat(forty.balance().remaining()).isEqualTo("60");
        assertThatThrownBy(()->add(due,"RECEIPT",null,receipt("40","HKD","Bank-A","VERIFIED"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->add(forty,"RECEIPT",null,receipt("40","HKD"," bank-a ","VERIFIED"))).isInstanceOf(IllegalStateException.class);
        var paid=add(forty,"RECEIPT",null,receipt("60","hkd","Bank-B","VERIFIED"));
        assertThat(paid.balance().verified()).isEqualTo("100");
        assertThat(paid.balance().remaining()).isEqualTo("0");
        assertThatThrownBy(()->add(paid,"DUE",null,Map.of("amount","100","currency","USD","reference","Other")))
                .isInstanceOf(IllegalStateException.class);
        var corrected=add(paid,"RECEIPT",2,receipt("39.90","HKD","Bank-A","VERIFIED"));
        assertThat(corrected.balance().remaining()).isEqualTo("0.10");
        var done=add(corrected,"RECEIPT",null,receipt("0.10","HKD","Bank-C","VERIFIED"));
        assertThat(done.balance().verified()).isEqualTo("100.00");
        assertThat(done.entries()).hasSize(5);
        assertThat(business.delivery(OWNER,id).balance()).isEqualTo(done.balance());
        assertThat(goals.encode(goals.list(OWNER))).doesNotContain("Bank-A","HKD","Order #1");
    }

    @Test void missingEvidenceCurrencyMismatchAndDisputesStayUnverified(){
        var early=add(beginDelivery(),"RECEIPT",null,receipt("10","HKD","Early","VERIFIED"));
        assertThat(early.balance().remaining()).isNull();
        var due=add(early,"DUE",null,DUE);
        var missing=add(due,"RECEIPT",null,receipt("10","HKD","","VERIFIED"));
        var wrong=add(missing,"RECEIPT",null,receipt("10","USD","Note-B","VERIFIED"));
        var disputed=add(wrong,"RECEIPT",null,receipt("10","HKD","Note-C","DISPUTED"));
        var noTime=add(disputed,"RECEIPT",null,Map.of("amount","10","currency","HKD","reference","Note-D","result","VERIFIED","occurredAt",""));
        assertThat(noTime.balance().pending()).isEqualTo(5);
        assertThat(noTime.balance().verified()).isEqualTo("0");
        assertThat(noTime.balance().remaining()).isEqualTo("100");
        var checked=add(noTime,"RECEIPT",3,receipt("10","HKD","Note-A","VERIFIED"));
        var voided=add(checked,"VOID",7,Map.of("reference","Wrong entry"));
        assertThat(voided.balance().verified()).isEqualTo("0");
        assertThat(voided.balance().pending()).isEqualTo(4);
        assertThatThrownBy(()->add(voided,"VOID",7,Map.of("reference","Repeat"))).isInstanceOf(IllegalStateException.class);
    }

    @Test void updatedTermsRequireCheckingTheTotalAgainWithoutDuplicatingPayments(){
        var due=add(beginDelivery(),"DUE",null,DUE);
        add(due,"RECEIPT",null,receipt("35","HKD","ref","VERIFIED"));
        save(2,LATER,NONE);
        assertThat(business.delivery(OWNER,id).balance().remaining()).isEqualTo("65");
        decide(3,"CONFIRM",2L,"Client update");
        var changed=business.delivery(OWNER,id);
        assertThat(changed.balance().remaining()).isNull();
        assertThat(changed.balance().verified()).isEqualTo("35");
        assertThat(add(changed,"DUE",null,Map.of("amount","110","currency","HKD","reference","Order #2"))
                .balance().remaining()).isEqualTo("75");
    }

    @Test void supportBelongsToAnActualDeliveryAndClosesWithEvidence(){
        var review=review(withReport(),"Brief","PASS");
        var feedback=Map.of("feedback","A chart is missing","scope","AGREED","owner","Me","nextStep","Check input");
        assertThatThrownBy(()->add(review,"SUPPORT",1,feedback)).isInstanceOf(IllegalStateException.class);
        var open=add(add(review,"SENT",1,SENT),"SUPPORT",1,feedback);
        assertThatThrownBy(()->add(open,"CLOSE",3,Map.of("reference"," "))).isInstanceOf(IllegalArgumentException.class);
        var closed=add(open,"CLOSE",3,Map.of("reference","Accepted #1"));
        assertThatThrownBy(()->add(closed,"CLOSE",3,Map.of("reference","Again"))).isInstanceOf(IllegalStateException.class);
        var other=add(closed,"SUPPORT",1,Map.of("feedback","Add report","scope","NEW","owner","Me","nextStep","Quote"));
        assertThat(other.entries().getLast().fields().get("scope")).isEqualTo("NEW");
        assertThat(business.list(OWNER,false,0).items()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isOne();
    }

    @Test void invalidAmountsTimesAndActionsNeverWriteEntries(){
        var start=beginDelivery();
        for(String amount:List.of("-1","0.0","NaN","1e6","0.0000001","1,000","1234567890123456789")) {
            assertThatThrownBy(()->add(start,"RECEIPT",null,receipt(amount,"HKD","a","VERIFIED"))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->add(start,"DUE",null,Map.of("amount","5","currency","xyz","reference","note"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->add(start,"SENT",1,Map.of("occurredAt","2099-01-01T01:00:00Z","reference","s"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->add(start,"RECEIPT",null,receipt("1","HKD","a","PAID"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->add(start,"DUE",1,DUE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->add(start,"PAY",null,DUE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->review(start,"A","PASS")).isInstanceOf(IllegalStateException.class);
        assertThat(business.delivery(OWNER,id).entries()).isEmpty();
    }

    @Test void deliveryWritesCheckOwnershipPauseDeletionAndRollback(){
        var start=beginDelivery();
        var input=command(start,"DUE",null,DUE);
        assertThatThrownBy(()->business.delivery("other",id)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->business.recordDelivery("other",id,input)).isInstanceOf(SecurityException.class);
        tx.executeWithoutResult(status->{
            business.recordDelivery(OWNER,id,input);
            status.setRollbackOnly();
        });
        assertThat(business.delivery(OWNER,id).entries()).isEmpty();
        add(start,"DUE",null,DUE);
        decide(2,"PAUSE",null,null);
        assertThatThrownBy(()->add(business.delivery(OWNER,id),"DUE",null,DUE)).isInstanceOf(IllegalStateException.class);
        decide(3,"RESUME",null,null);
        goal=goals.save(goal,goal.title(),goal.content(),true,true);
        var deleted=business.delivery(OWNER,id);
        assertThat(deleted.entries()).hasSize(1);
        assertThatThrownBy(()->add(deleted,"DUE",null,DUE)).isInstanceOf(IllegalStateException.class);
    }

    private static final Map<String,String> METHOD=Map.of(
            "name","Brief editor","purpose","Summarize progress","inputs","New approved records",
            "steps","Group by project","output","A short report","checks","Verify every source",
            "exceptions","Ask the owner about missing data");
    private static final Map<String,String> ACCEPTED=Map.of("result","ACCEPTED","reference","Client reply #7","occurredAt","2025-01-06T09:00:00Z");

    private GoalDelivery acceptedDelivery(){
        var sent=add(review(withReport(),"Private file #7","PASS"),"SENT",1,SENT);
        return add(sent,"REPLY",1,ACCEPTED);
    }

    @Test void caseAndRenewalRequireSeparatePermissionForTheAcceptedVersion(){
        var first=acceptedDelivery();
        assertThatThrownBy(()->add(first,"REUSE_GRANT",1,Map.of("purpose","CASE","reference","Email case approval")))
                .isInstanceOf(IllegalArgumentException.class);
        var second=add(review(first,"Revised private file","PASS"),"SENT",4,SENT);
        second=add(second,"REPLY",4,ACCEPTED);
        var caseFields=Map.of("name","Weekly reporting","problem","Scattered updates",
                "approach","Group updates by project","outcome","The reviewer verified the summary");
        var caseGrant=add(second,"REUSE_GRANT",3,Map.of("purpose","CASE","reference","Email case approval"));
        assertThatThrownBy(()->add(caseGrant,"CASE_DRAFT",6,caseFields)).isInstanceOf(IllegalArgumentException.class);
        var date=LocalDate.now(ZoneId.of(ZONE)).plusDays(2);
        var renewalFields=Map.of("date",date.toString(),"zone",ZONE,"message","Would you like to review options for next month?");
        assertThatThrownBy(()->add(caseGrant,"RENEWAL_DRAFT",7,renewalFields)).isInstanceOf(IllegalStateException.class);
        var privateDraft=new java.util.HashMap<>(caseFields);
        privateDraft.put("problem","Client A sent scattered updates");
        assertThatThrownBy(()->add(caseGrant,"CASE_DRAFT",7,privateDraft)).isInstanceOf(IllegalArgumentException.class);
        var safe=add(caseGrant,"CASE_DRAFT",7,caseFields);
        assertThat(safe.reuse()).containsExactly(new GoalDelivery.Reuse(3,"CASE",7,8,false));
        assertThat(safe.entries().getLast().source()).isNull();
        var renewalGrant=add(safe,"REUSE_GRANT",6,Map.of("purpose","RENEWAL","reference","Follow-up consent #4"));
        assertThatThrownBy(()->add(renewalGrant,"RENEWAL_DRAFT",9,Map.of("date","2020-01-01","zone",ZONE,"message","Hello")))
                .isInstanceOf(IllegalArgumentException.class);
        var scheduled=add(renewalGrant,"RENEWAL_DRAFT",9,renewalFields);
        var now=date.atStartOfDay(ZoneId.of(ZONE)).toInstant();
        var line=business.briefing(OWNER,"due",0,now).items().getFirst();
        assertThat(line.renewal()).isEqualTo(new BusinessBriefing.Renewal(date.toString(),ZONE,0));
        assertThat(goals.encode(line)).doesNotContain(renewalFields.get("message"),"Follow-up consent #4");
        assertThatThrownBy(()->business.delivery("other",id)).isInstanceOf(SecurityException.class);
        var done=add(scheduled,"RENEWAL_DONE",10,Map.of("reference","Follow-up reviewed"));
        assertThat(business.briefing(OWNER,"all",0,now).items().getFirst().renewal()).isNull();
        assertThatThrownBy(()->add(done,"RENEWAL_DONE",10,Map.of("reference","Duplicate")))
                .isInstanceOf(IllegalStateException.class);
        var rescheduled=add(done,"RENEWAL_DRAFT",9,renewalFields);
        var reopened=add(rescheduled,"REPLY",4,Map.of("occurredAt","2025-01-07T09:00:00Z","result","REPAIR","reference","New reply"));
        assertThat(reopened.reuse()).containsExactly(new GoalDelivery.Reuse(3,"CASE",7,8,false));
        assertThat(business.briefing(OWNER,"all",0,now).items().getFirst().renewal()).isNull();
        var revoked=add(reopened,"REUSE_REVOKE",7,Map.of("reference","Permission withdrawn"));
        assertThat(revoked.reuse()).isEmpty();
        assertThatThrownBy(()->add(revoked,"CASE_DRAFT",7,caseFields)).isInstanceOf(IllegalStateException.class);
        var renewed=add(revoked,"REUSE_GRANT",3,Map.of("purpose","CASE","reference","New consent"));
        assertThat(renewed.reuse()).containsExactly(new GoalDelivery.Reuse(3,"CASE",15,null,false));
    }

    @Test void reuseRequiresActualAcceptanceOfTheExactVersion(){
        var first=review(withReport(),"Old report","PASS");
        assertThat(first.acceptedReplies()).isEmpty();
        assertThatThrownBy(()->add(first,"METHOD",1,METHOD)).isInstanceOf(IllegalArgumentException.class);
        var sent=add(first,"SENT",1,SENT);
        assertThatThrownBy(()->add(sent,"METHOD",2,METHOD)).isInstanceOf(IllegalArgumentException.class);
        var newer=add(review(sent,"New report","PASS"),"SENT",3,SENT);
        var late=add(newer,"REPLY",1,ACCEPTED);
        assertThat(late.acceptedReplies()).containsExactly(5);
        var method=add(late,"METHOD",5,METHOD);
        assertThat(method.entries().getLast().source()).isNull();
        assertThat(method.entries().getLast().target()).isEqualTo(5);
        assertThatThrownBy(()->add(late,"METHOD",5,METHOD)).isInstanceOf(IllegalStateException.class);
        var earlier=add(method,"REPLY",1,Map.of("result","REPAIR","reference","Old mail","occurredAt",AT));
        assertThat(earlier.acceptedReplies()).containsExactly(5);
        assertThat(business.method(OWNER,id,6).role().name()).isEqualTo("Brief editor");
        var repair=add(earlier,"REPLY",1,Map.of("result","REPAIR","reference","Reopened","occurredAt","2025-01-07T00:00:00Z"));
        assertThat(repair.acceptedReplies()).isEmpty();
        assertThatThrownBy(()->business.method(OWNER,id,6)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->add(repair,"METHOD",5,METHOD)).isInstanceOf(IllegalStateException.class);
    }

    @Test void reusableMethodKeepsTheOriginalAgreementPrivateAfterAmendment(){
        acceptedDelivery();
        save(2,new Terms("Other alias","New scope",null,ZONE),NONE);
        decide(3,"CONFIRM",2L,"Updated #1");
        var before=business.delivery(OWNER,id);
        for(String privateText:List.of("client A","USD 100","2026-12-01","C:\\orders\\file.xlsx","/tmp/customer/file",
                "user@example.org","token=abcd","Email #100","Manual check","Private file #7","Client reply #7",FIRST.commitment())){
            var fields=new java.util.HashMap<>(METHOD);fields.put("steps","Check "+privateText);
            assertThatThrownBy(()->add(before,"METHOD",3,fields)).as(privateText).isInstanceOf(IllegalArgumentException.class);
        }
        var extra=new java.util.HashMap<>(METHOD);extra.put("memberId","old");
        assertThatThrownBy(()->add(before,"METHOD",3,extra)).isInstanceOf(IllegalArgumentException.class);
        var method=add(before,"METHOD",3,METHOD);
        assertThat(method.entries().getLast().version()).isOne();
        assertThat(method.entries().getLast().fields()).isEqualTo(METHOD);
        var draft=business.method(OWNER,id,4);
        assertThat(draft.role().purpose()).contains(METHOD.get("steps"),METHOD.get("exceptions"));
        assertThat(draft.role().acceptance()).isEqualTo(METHOD.get("checks"));
        assertThat(goals.encode(draft)).doesNotContain("Client A","Other alias","Private file","Email #100","Client reply",id,"original");
        assertThat(draft.workflow().sources()).isEmpty();
        assertThat(draft.workflow().commands()).isEmpty();
        assertThat(draft.workflow().images()).isEmpty();
        assertThat(draft.workflow().autonomousShell()).isFalse();
        assertThat(draft.workflow().nodes()).allSatisfy(node->{
            assertThat(node.memberId()).isNull();
            assertThat(node.runtimeProfile()).isNull();
            assertThat(node.requiredSkills()).isEmpty();
            assertThat(node.sharedTools()).isEmpty();
            assertThat(node.workspaceTools()).isFalse();
        });
        assertThat(goals.get(id,OWNER)).isEqualTo(goal);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isOne();
        for(String table:List.of("worker_team_member","workflow_execution","workflow_definition"))
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class)).isZero();
    }

    @Test void methodsAreVersionedAndAvailableOnlyToTheOwnerOfAnActiveWish(){
        var base=acceptedDelivery();
        assertThatThrownBy(()->business.recordDelivery("other",id,command(base,"METHOD",3,METHOD))).isInstanceOf(SecurityException.class);
        var saved=add(base,"METHOD",3,METHOD);
        var revised=new java.util.HashMap<>(METHOD);revised.put("checks","Compare all numbers");
        var current=add(saved,"METHOD",3,revised);
        assertThatThrownBy(()->business.method("other",id,5)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->business.method(OWNER,id,4)).isInstanceOf(IllegalStateException.class);
        assertThat(current.entries().get(3).fields()).isEqualTo(METHOD);
        assertThat(business.method(OWNER,id,5).role().acceptance()).isEqualTo("Compare all numbers");
        decide(2,"PAUSE",null,null);
        assertThatThrownBy(()->business.method(OWNER,id,5)).isInstanceOf(IllegalStateException.class);
        decide(3,"RESUME",null,null);
        goal=goals.save(goal,goal.title(),goal.content(),true,true);
        assertThatThrownBy(()->business.method(OWNER,id,5)).isInstanceOf(IllegalStateException.class);
    }

    @Test void methodEndpointOffersOnlyNewEditorContentWithoutCreatingAnything() throws Exception {
        var base=acceptedDelivery();
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        var mvc=MockMvcBuilders.standaloneSetup(new GoalBusinessController(business,security,new AuthorityRepository(jdbc))).build();
        var url="/api/r1/goals/"+id+"/business";
        mvc.perform(post(url+"/delivery").session(session).contentType("application/json").content(goals.encode(command(base,"METHOD",3,METHOD))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedReplies[0]").value(3));
        mvc.perform(get(url+"/methods/4").session(session)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.role.name").value("Brief editor")).andExpect(jsonPath("$.workflow.entry").value("input"))
                .andExpect(jsonPath("$.workflow.nodes[1].acceptance").value("Verify every source"))
                .andExpect(jsonPath("$.business").doesNotExist()).andExpect(jsonPath("$.entries").doesNotExist());
        mvc.perform(get(url+"/methods/3").session(session)).andExpect(status().isBadRequest());
        when(security.actor(session)).thenReturn("other");
        mvc.perform(get(url+"/methods/4").session(session)).andExpect(status().isForbidden());
    }

    @Test void deliveryEndpointTakesActorAndReportOnlyFromTheServer() throws Exception {
        var start=withReport();
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        var mvc=MockMvcBuilders.standaloneSetup(new GoalBusinessController(business,security,new AuthorityRepository(jdbc))).build();
        var url="/api/r1/goals/"+id+"/business/delivery";
        String body=goals.encode(command(start,"REVIEW",null,Map.of("result","PASS","reference","Checked","artifact","File #1")));
        for(String key:List.of("actor","source","attemptId","verified","kind")){
            mvc.perform(post(url).session(session).contentType("application/json").content("{\""+key+"\":\"bad\","+body.substring(1)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post(url).session(session).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.entries[0].source.attemptId").value("done"));
        mvc.perform(post(url).session(session).contentType("application/json").content(body)).andExpect(status().isConflict());
        mvc.perform(get(url).session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.entries.length()").value(1));
        when(security.actor(session)).thenReturn("another");
        mvc.perform(get(url).session(session)).andExpect(status().isForbidden());
        mvc.perform(post(url).session(session).contentType("application/json").content(body)).andExpect(status().isForbidden());
    }

    private static final Instant MORNING=Instant.parse("2026-12-16T16:00:00Z");

    private BusinessBriefing brief(String view) {
        return business.briefing(OWNER,view,0,MORNING);
    }

    private GoalBusiness planner() {
        return businessWith(new WorkflowRuns(new AuthorityRepository(jdbc),null,null,null,null,null,null,null,null));
    }

    private void worker(String name,String skills,int capacity) {
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,capabilities,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES(?,'openai-agents:test',?,?,'ACTIVE',0,?,0)
                """,name,skills,capacity,MORNING.toEpochMilli());
    }

    private void assign(String wish,String run,String member,String capabilities) {
        jdbc.update("INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms) VALUES(?,?,0,'TASK','private advice',1)",run,wish);
        jdbc.update("INSERT INTO goal_manager_turn(goal_id,source_revision,advice_id,message,execution_id) VALUES(?,0,?,'private message',?)",wish,run,run);
        jdbc.update("INSERT INTO workflow_execution VALUES(?,NULL,?,1,'RUNNING','private task',1,?,'digest')",run,OWNER,run);
        jdbc.update("INSERT INTO flexible_workflow_plan VALUES(?,'CONFIRMED',1,'{}',?,?,'approved',1,1)",run,OWNER,OWNER);
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,required_capabilities,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES(?,'EXTERNAL_WORK','READY','flexible-plan',?,?,0,0,1)
                ""","task-"+run,run,capabilities);
        if(member!=null) {
            jdbc.update("""
                    INSERT INTO worker_team_member(id,actor,name,purpose,skills_json,notes,revision,state,created_ms,updated_ms)
                    VALUES(?,?,?,'private purpose','[]','private notes',1,'ACTIVE',1,1) ON CONFLICT(id) DO NOTHING
                    """,member,OWNER,member);
            jdbc.update("INSERT INTO worker_team_assignment VALUES(?,'work',?,'private profile')",run,member);
            jdbc.update("INSERT INTO worker_team_task VALUES(?,?,'work')","task-"+run,run);
        }
    }

    private String anotherClient(String alias,String date,String zone) {
        var wish=goals.create(OWNER);
        business.save(OWNER,wish.id(),new Save(0L,0L,new Terms(alias,"Private order",date,zone),NONE));
        business.decide(OWNER,wish.id(),new Decision(1L,0L,"CONFIRM",1L,"private receipt"));
        return wish.id();
    }

    @Test void repeatCapabilityGapSupportsExplicitSampleTrialAndRevocableRoleDraft(){
        beginDelivery();
        var runs=spy(new WorkflowRuns(new AuthorityRepository(jdbc),null,null,null,null,null,null,null,null));
        doReturn(Optional.empty()).when(runs).completedTaskForDelivery(anyString());
        var service=businessWith(runs);
        var other=anotherClient("Other client","2026-12-18",ZONE);
        assign(id,"first",null,"reporting,analysis");
        worker("reader","read",1);
        Instant now=Instant.now();
        jdbc.update("UPDATE worker SET last_heartbeat_at_epoch_ms=? WHERE id='reader'",now.toEpochMilli());
        assertThat(service.assignments(OWNER,"",0,now).hiringGaps()).isEmpty();
        assign(other,"repeat",null,"analysis,reporting");
        var gaps=service.assignments(OWNER,"",0,now).hiringGaps();
        assertThat(gaps).singleElement().satisfies(gap->{
            assertThat(gap.capabilities()).containsExactly("analysis","reporting");
            assertThat(gap.sources()).extracting(BusinessAssignments.GapSource::taskId)
                    .containsExactlyInAnyOrder("task-first","task-repeat");
        });
        var fields=Map.of("capabilities","analysis,reporting","name","Report reviewer","duties","Check reported totals",
                "sample","Synthetic rows A = 2 and B = 3. Compute the total.","checks","Explain the calculation and give 5",
                "limit","0","currency","HKD");
        java.util.function.BiFunction<GoalDelivery,String,GoalDelivery> decide=(view,action)->
                tx.execute(status->service.recordDelivery(OWNER,id,command(view,action,view.hiringTrials().getLast().proposalId(),
                        Map.of("reference","Owner reviewed the evidence"))));
        var base=service.delivery(OWNER,id);
        assertThatThrownBy(()->tx.execute(s->service.recordDelivery(OWNER,id,command(base,"TRIAL_PROPOSAL",null,
                Map.of("capabilities","invented","name","Role","duties","Check","sample","Synthetic sample","checks","Accurate",
                        "limit","0","currency","HKD"))))).isInstanceOf(IllegalStateException.class);
        var draft=tx.execute(s->service.recordDelivery(OWNER,id,command(base,"TRIAL_PROPOSAL",null,fields)));
        assertThat(draft.hiringTrials()).containsExactly(new GoalDelivery.HiringTrial(1,"DRAFT",null));
        assertThat(draft.entries().getLast().fields().get("evidence")).contains("task-first","task-repeat");
        assertThatThrownBy(()->service.trialRole(OWNER,id,1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->service.trialRole("other",id,1)).isInstanceOf(SecurityException.class);
        var rejected=decide.apply(draft,"TRIAL_REJECT");
        assertThatThrownBy(()->decide.apply(rejected,"TRIAL_START")).isInstanceOf(IllegalStateException.class);
        var second=tx.execute(s->service.recordDelivery(OWNER,id,command(rejected,"TRIAL_PROPOSAL",null,fields)));
        jdbc.update("UPDATE work_task SET required_capabilities='read' WHERE id='task-repeat'");
        assertThatThrownBy(()->decide.apply(second,"TRIAL_START")).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE work_task SET required_capabilities='analysis,reporting' WHERE id='task-repeat'");
        var active=decide.apply(second,"TRIAL_START");
        var result=Map.of("result","PASS","sampleResult","A + B = 5","assessment","Matches the two input rows","cost","0");
        var over=new java.util.HashMap<>(result);over.put("cost","0.01");
        assertThatThrownBy(()->tx.execute(s->service.recordDelivery(OWNER,id,command(active,"TRIAL_REVIEW",3,over))))
                .isInstanceOf(IllegalArgumentException.class);
        var passed=tx.execute(s->service.recordDelivery(OWNER,id,command(active,"TRIAL_REVIEW",3,result)));
        assertThat(service.trialRole(OWNER,id,3)).isEqualTo(new GoalBusiness.TrialRole("Report reviewer","Check reported totals",
                "Explain the calculation and give 5",List.of("analysis","reporting")));
        assertThat(goals.encode(service.trialRole(OWNER,id,3))).doesNotContain("task-first","Other client","A + B");
        var exited=decide.apply(passed,"TRIAL_EXIT");
        assertThat(exited.hiringTrials().getLast().state()).isEqualTo("EXITED");
        assertThatThrownBy(()->service.trialRole(OWNER,id,3)).isInstanceOf(IllegalStateException.class);

        var withTrialInput=new java.util.HashMap<>(fields);
        String trialInput="Synthetic rows C = 4 and D = 1.";
        withTrialInput.put("trialInput",trialInput);
        var next=tx.execute(s->service.recordDelivery(OWNER,id,command(exited,"TRIAL_PROPOSAL",null,withTrialInput)));
        int proposal=next.hiringTrials().getLast().proposalId();
        verify(runs,never()).startSkillTrial(anyString(),anyString(),anyString(),anyString(),anyString());
        var execution=new WorkflowRuns.Run();
        execution.id="FP-skill-trial";
        execution.state="RUNNING";
        doReturn(execution).when(runs).startSkillTrial(fields.get("name"),fields.get("duties"),fields.get("sample"),trialInput,fields.get("checks"));
        var view=mock(WorkflowRuns.View.class);
        when(view.run()).thenReturn(execution);
        doReturn(view).when(runs).view(execution.id);
        var started=decide.apply(next,"TRIAL_START");
        assertThat(started.trialExecution(proposal)).isEqualTo(execution.id);
        assertThatThrownBy(()->tx.execute(s->service.recordDelivery(OWNER,id,command(started,"TRIAL_REVIEW",proposal,result))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("finish");
        execution.state="COMPLETED";
        assertThatThrownBy(()->tx.execute(s->service.recordDelivery(OWNER,id,command(started,"TRIAL_REVIEW",proposal,result))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("work product");
        execution.events.add(new WorkflowRuns.Event(1,"draft","RESULT","Skill draft",List.of()));
        execution.events.add(new WorkflowRuns.Event(2,"trial","RESULT","Trial result",List.of()));
        var approved=tx.execute(s->service.recordDelivery(OWNER,id,command(started,"TRIAL_REVIEW",proposal,result)));
        assertThat(approved.hiringTrials().getLast().state()).isEqualTo("PASSED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM worker_team_member",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isEqualTo(2);
    }

    @Test void twoCustomersShareOneMemberAndTheAlternativeDoesNotChangeEitherTask() {
        beginDelivery();
        save(2,LATER,new FollowUp("private follow-up","2026-12-25",ZONE));
        String other=anotherClient("B","2026-12-17","America/New_York");
        assign(other,"b","Analyst","read");
        assign(id,"a","Analyst","read");
        worker("w","read",2);
        var service=planner();
        var base=service.assignments(OWNER,"",0,MORNING);
        assertThat(base.ready()).isOne();
        assertThat(base.queued()).isOne();
        assertThat(base.items()).extracting(line->line.item().goalId()).containsExactly(id,other);
        assertThat(base.items()).extracting(BusinessAssignments.Line::reason).containsExactly("FIRST","MEMBER_QUEUE");
        assertThat(base.items().getFirst().item().deliveryDate()).isEqualTo(FIRST.deliveryDate());
        assertThat(base.items().getLast().behind()).isEqualTo("Client A");
        var writes=jdbc.queryForObject("SELECT total_changes()",Long.class);
        var alternative=service.assignments(OWNER,other,0,MORNING);
        assertThat(alternative.items().getFirst().item().goalId()).isEqualTo(other);
        assertThat(alternative.items().getFirst().previous()).isEqualTo("MEMBER_QUEUE");
        assertThat(alternative.items().getLast().previous()).isEqualTo("FIRST");
        assertThat(alternative.items().getLast().behind()).isEqualTo("B");
        assertThat(service.assignments(OWNER,"",0,MORNING)).isEqualTo(base);
        assertThat(jdbc.queryForObject("SELECT total_changes()",Long.class)).isEqualTo(writes);
        jdbc.update("UPDATE work_task SET state='RUNNING' WHERE id='task-a'");
        var late=service.assignments(OWNER,other,0,MORNING);
        assertThat(late.stale()).isTrue();
        assertThat(late.first()).isEmpty();
        assertThat(late.working()).isOne();
        assertThat(late.items()).extracting(BusinessAssignments.Line::reason).containsExactly("WORKING","MEMBER_BUSY");
        assertThat(late.items().getLast().behind()).isEqualTo("Client A");
    }

    @Test void scarceWorkerIsFreedWithoutDroppingAnEarlierJobOrTouchingLiveLeases() {
        beginDelivery();
        assign(id,"a",null,"read");
        assign(anotherClient("B","2026-12-18",ZONE),"b",null,"write");
        assign(anotherClient("C","2026-12-19",ZONE),"c",null,"audit");
        worker("01","read,write",1);
        worker("02","read,audit",1);
        worker("03","audit",1);
        var service=planner();
        var all=service.assignments(OWNER,"",0,MORNING);
        assertThat(all.ready()).isEqualTo(3);
        assertThat(all.items()).extracting(BusinessAssignments.Line::worker).containsExactly("02","01","03");
        jdbc.update("UPDATE worker SET active_leases=1 WHERE id='03'");
        var queue=service.assignments(OWNER,"",0,MORNING);
        assertThat(queue.ready()).isEqualTo(2);
        assertThat(queue.items().getLast().item().clientAlias()).isEqualTo("C");
        assertThat(queue.items().getLast().reason()).isEqualTo("WORKER_QUEUE");
        var swap=service.assignments(OWNER,queue.items().getLast().item().goalId(),0,MORNING);
        assertThat(swap.ready()).isEqualTo(2);
        assertThat(swap.items().get(1).item().clientAlias()).isEqualTo("B");
        assertThat(swap.items().get(1).previous()).isEqualTo("FIRST");
        assertThat(jdbc.queryForObject("SELECT active_leases FROM worker WHERE id='03'",Integer.class)).isOne();
    }

    @Test void planRequiresOneLiveCompatibleWorkerAndHonorsProfileAndGlobalCapacity() {
        beginDelivery();
        assign(id,"a",null,"read,write");
        worker("r","read",1);worker("w","write",1);
        var service=planner();
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getFirst().reason()).isEqualTo("NO_MATCH");
        worker("both","read,write",1);
        var settings=new AgentFactorySettings.Settings("openai-agents","model","default",false,"python","","");
        var profile=new AgentFactorySettings.RuntimeProfile("frozen",1,true,settings);
        jdbc.update("INSERT INTO workflow_task_runtime(task_id,profile_json) VALUES('task-a',?)",goals.encode(profile));
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getFirst().reason()).isEqualTo("PROFILE");
        jdbc.update("UPDATE worker SET capabilities='read,write,workflow-runtime-profile-v1' WHERE id='both'");
        assertThat(service.assignments(OWNER,"",0,MORNING.plusSeconds(90)).ready()).isOne();
        assertThat(service.assignments(OWNER,"",0,MORNING.plusSeconds(90).plusMillis(1)).items().getFirst().reason()).isEqualTo("OFFLINE");
        jdbc.update("UPDATE worker SET active_leases=1 WHERE id='both'");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getFirst().reason()).isEqualTo("CAPACITY");
        jdbc.update("UPDATE worker SET active_leases=0 WHERE id='both'");
        String other=anotherClient("B","2026-12-19","UTC");
        assign(other,"b",null,"write");
        var both=service.assignments(OWNER,"",0,MORNING);
        assertThat(both.items()).extracting(BusinessAssignments.Line::worker).containsExactly("both","w");
        jdbc.update("UPDATE fleet_admission_budget SET max_parallelism=1");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getLast().reason()).isEqualTo("FLEET_QUEUE");
        jdbc.update("UPDATE work_task SET state='CLAIMED' WHERE id='task-a'");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getLast().reason()).isEqualTo("FLEET_FULL");
    }

    private void budget(String run,long attempt) {
        jdbc.update("INSERT INTO authority_owner VALUES('o1',?) ON CONFLICT(id) DO NOTHING",OWNER);
        var price=new GuardContract.Price("USD","v1",0,0,0);
        var limits=new GuardContract.Budget(90L,10L,1_000_000L,10L,attempt,price);
        var policy=new GuardContract.Policy(GuardContract.PROTOCOL,"o1",run,1,MORNING.plusSeconds(90).toEpochMilli(),
                List.of(),List.of(),limits);
        jdbc.update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                VALUES(?,'o1',1,'digest',?,?,?,1)
                """,run,goals.encode(policy),policy.expiresAt(),OWNER);
        jdbc.update("INSERT INTO execution_budget VALUES(?,'COST_MICROS','',1000000,600000,100000,0)",run);
    }

    @Test void managerDistinguishesCapabilityBudgetAndCurrentApprovalUsingOwnedRecords() {
        beginDelivery();
        assign(id,"skills",null,"read,write");
        assign(anotherClient("Budget","2026-12-18",ZONE),"funds",null,"read");
        assign(anotherClient("Approval","2026-12-19",ZONE),"approval",null,"read");
        assign(anotherClient("Team","2026-12-20",ZONE),"team",null,"read");
        worker("reader","read",1);
        budget("funds",300001);
        budget("approval",100);
        jdbc.update("UPDATE work_task SET state='WAITING_INPUT',attempt_no=1 WHERE id='task-approval'");
        jdbc.update("DELETE FROM work_task WHERE id='task-team'");
        var waiting=new WorkflowRuns.Run();
        waiting.memberWait=me.asu.aidev.worker.application.TeamMembers.NO_SKILL_MATCH;
        jdbc.update("UPDATE workflow_execution SET state='WAITING_MEMBER',run_json=? WHERE id='team'",goals.encode(waiting));
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES('attempt','task-approval',1,'reader','test-lease','YIELDED',1)
                """);
        jdbc.update("INSERT INTO execution_context VALUES('task-approval','approval',1,0,'d','h','{}','{}','h',1,NULL,NULL)");
        jdbc.update("INSERT INTO execution_yield VALUES('task-approval','tool-approval','attempt','reader','test-lease','{}','h','ACKNOWLEDGED',1)");
        jdbc.update("""
                INSERT INTO execution_tool_approval(id,task_id,plan_id,owner_id,attempt_id,operation_id,binding_json,binding_digest,
                    request_digest,policy_digest,generation,state,expires_ms,created_ms)
                VALUES('tool-approval','task-approval','approval','o1','attempt','operation','private tool request','h','h','digest',
                    0,'PENDING',?,1)
                """,MORNING.plusSeconds(30).toEpochMilli());
        var service=planner();
        var changes=jdbc.queryForObject("SELECT total_changes()",Long.class);
        var rows=service.assignments(OWNER,"",0,MORNING).items();
        assertThat(rows).extracting(BusinessAssignments.Line::reason)
                .containsExactly("NO_MATCH","BUDGET","TOOL_APPROVAL","MEMBER_SKILLS");
        assertThat(rows).extracting(row->row.blockage().category())
                .containsExactly("CAPABILITY","RESOURCE","PERMISSION","CAPABILITY");
        assertThat(rows).extracting(row->row.blockage().responsible())
                .containsExactly("MANAGER","OWNER","OWNER","MANAGER");
        assertThat(rows.getFirst().blockage().requiredCapabilities()).containsExactly("read","write");
        assertThat(rows.get(1).blockage().recordId()).isEqualTo("funds");
        assertThat(rows.get(2).blockage().recordId()).isEqualTo("tool-approval");
        assertThat(rows.get(3).blockage().evidence()).isEqualTo("MEMBER_SELECTION");
        assertThat(goals.encode(rows)).doesNotContain("private tool request","test-lease","private task","private advice");
        assertThat(jdbc.queryForObject("SELECT total_changes()",Long.class)).isEqualTo(changes);
        assertThat(service.assignments(OWNER,"",0,MORNING.plusSeconds(30)).items().get(2).blockage().category()).isEqualTo("CHECK");
        jdbc.update("UPDATE execution_tool_approval SET owner_id='another-owner'");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().get(2).blockage().recordId()).isEqualTo("approval");
        jdbc.update("""
                INSERT INTO formal_question(id,owner_id,plan_id,source_key,source_digest,request_digest,payload_json,state,request_version,created_ms,updated_ms)
                VALUES('question','o1','approval','key','digest','digest','{"kind":"PROFESSIONAL","question":"private question"}','OPEN',1,1,1)
                """);
        jdbc.update("INSERT INTO formal_question_slot VALUES('task-approval','question','{}',NULL)");
        var input=service.assignments(OWNER,"",0,MORNING).items().get(2);
        assertThat(input.blockage().category()).isEqualTo("INPUT");
        assertThat(input.blockage().recordId()).isEqualTo("question");
        assertThat(goals.encode(input)).doesNotContain("private question");
        jdbc.update("UPDATE formal_question SET payload_json=?","{\"kind\":\"AUTHORIZATION\"}");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().get(2).reason()).isEqualTo("AUTHORIZATION_QUESTION");
        jdbc.update("UPDATE execution_policy SET paused=TRUE WHERE plan_id='approval'");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().get(2).blockage().evidence()).isEqualTo("POLICY_PAUSED");
    }

    @Test void dependencyFollowsTheContinuationAndAStoppedMemberCannotBePromoted() {
        beginDelivery();
        assign(id,"a","Analyst","read");
        var other=anotherClient("B","2026-12-19","UTC");
        assign(other,"b","Analyst","read");
        worker("w","read",1);
        budget("a",100);
        jdbc.update("INSERT INTO work_task_dependency VALUES('task-a','task-b')");
        var service=planner();
        var plan=service.assignments(OWNER,"",0,MORNING);
        assertThat(plan.items().getFirst().item().goalId()).isEqualTo(other);
        assertThat(plan.items().getLast().pending()).isOne();
        assertThat(plan.items().getLast().reason()).isEqualTo("DEPENDENCY");
        jdbc.update("UPDATE work_task SET state='CONTINUED' WHERE id='task-b'");
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('next','EXTERNAL_WORK','COMPLETED','flexible-plan','b',0,0,1)
                """);
        jdbc.update("INSERT INTO execution_context VALUES('task-b','a',1,0,'d','h','{}','{}','h',1,NULL,'next')");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getFirst().reason()).isEqualTo("FIRST");
        jdbc.update("UPDATE worker_team_member SET state='DRAINING'");
        var blocked=service.assignments(OWNER,id,0,MORNING);
        assertThat(blocked.stale()).isTrue();
        assertThat(blocked.items().getFirst().reason()).isEqualTo("MEMBER_STOPPED");
    }

    @Test void theEarliestAgreementGivesItsWholeDependencyChainPriorityAndCyclesStayBlocked() {
        beginDelivery();
        assign(id,"a",null,"read");
        assign(anotherClient("B","2026-12-20",ZONE),"b",null,"read");
        assign(anotherClient("C",null,ZONE),"c",null,"read");
        assign(anotherClient("D","2026-12-18",ZONE),"d",null,"read");
        worker("w","read",1);
        jdbc.update("INSERT INTO work_task_dependency VALUES('task-a','task-b'),('task-b','task-c')");
        jdbc.update("UPDATE work_task SET state='BLOCKED' WHERE id IN ('task-a','task-b')");
        var service=planner();
        var plan=service.assignments(OWNER,"",0,MORNING);
        var first=plan.items().getFirst();
        assertThat(first.item().clientAlias()).isEqualTo("C");
        assertThat(first.item().deliveryDate()).isNull();
        assertThat(first.urgentFor().clientAlias()).isEqualTo("Client A");
        assertThat(first.urgentFor().deliveryDate()).isEqualTo(FIRST.deliveryDate());
        assertThat(plan.items().stream().filter(x->x.item().goalId().equals(id)).findFirst().orElseThrow()
                .prerequisite().clientAlias()).isEqualTo("B");
        jdbc.update("INSERT INTO work_task_dependency VALUES('task-c','task-a')");
        var cycle=service.assignments(OWNER,"",0,MORNING);
        assertThat(cycle.items().getFirst().item().clientAlias()).isEqualTo("D");
        assertThat(cycle.items().stream().filter(line->line.reason().equals("DEPENDENCY"))).hasSize(3);
    }

    @Test void budgetUsesOutstandingReservationsAndKeepsPastEstimatesSeparateFromTheNextAttempt() {
        beginDelivery();
        assign(id,"a",null,"read");worker("w","read",1);
        budget("a",300_001);
        var service=planner();
        var plan=service.assignments(OWNER,"",0,MORNING);
        var line=plan.items().getFirst();
        assertThat(line.reason()).isEqualTo("BUDGET");
        assertThat(line.budget()).isEqualTo(new BusinessAssignments.Budget("USD","0.300001","0.3",false));
        assertThat(line.usage()).isNull();
        jdbc.update("UPDATE execution_budget SET reserved_value=99999");
        assertThat(service.assignments(OWNER,"",0,MORNING).ready()).isOne();
        jdbc.update("UPDATE execution_budget SET unknown_count=1");
        assertThat(service.assignments(OWNER,"",0,MORNING).items().getFirst().reason()).isEqualTo("CHECK_COST");
        jdbc.update("UPDATE execution_budget SET unknown_count=0");
        assertThat(service.assignments(OWNER,"",0,MORNING.plusSeconds(90)).items().getFirst().reason()).isEqualTo("POLICY");
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES('prev','task-a',1,'w','token','FAILED',1)
                """);
        jdbc.update("INSERT INTO model_price_snapshot VALUES('s','provider','url','hash','digest','v1',1,1)");
        for(String unit:List.of("USD","HKD","missing")) {
            jdbc.update("""
                    INSERT INTO model_usage_request(attempt_id,request_id,task_id,worker_id,provider,model,protocol,purpose,connection_kind,
                        price_scope,service_tier,started_ms,state,request_digest)
                    VALUES('prev',?,'task-a','w','provider','model','chat','task','API_KEY','plan','normal',1,'COMPLETED','h')
                    """,unit);
            if(unit.equals("missing"))continue;
            jdbc.update("""
                    INSERT INTO model_price_rule VALUES('s',?,'provider','model',?,'normal',1,NULL,'UTC','[]',NULL,NULL,'[]','[]',
                        NULL,NULL,1,1,1,TRUE,NULL,NULL,NULL)
                    """,unit,unit);
            jdbc.update("INSERT INTO model_usage_estimate VALUES('prev',?,1,'s',?,?,321,1)",unit,unit,unit);
        }
        jdbc.update("INSERT INTO model_usage_estimate VALUES('prev','USD',2,'s','USD','USD',220000,2)");
        var result=service.assignments(OWNER,"",0,MORNING).items().getFirst();
        assertThat(result.usage().estimates()).containsExactlyInAnyOrderEntriesOf(Map.of("USD","0.22","HKD","0.000321"));
        assertThat(result.usage().missing()).isOne();
        assertThat(result.reason()).isEqualTo("FIRST");
    }

    @Test void assignmentCompetitionCoversLaterPagesAndExcludesInactiveOrAlreadySentAgreements() {
        var sent=add(review(withReport(),"Private","PASS"),"SENT",1,SENT);
        var service=planner();
        assertThat(service.assignments(OWNER,"",0,MORNING).items()).isEmpty();
        add(sent,"REPLY",1,Map.of("result","REPAIR","occurredAt","2025-01-07T09:00:00Z","reference","R2"));
        var repair=service.assignments(OWNER,"",0,MORNING).items().getFirst();
        assertThat(repair.item().deliveryDate()).isNull();
        decide(2,"PAUSE",null,null);
        var draft=goals.create(OWNER);
        business.save(OWNER,draft.id(),new Save(0L,0L,FIRST,NONE));
        var deleted=anotherClient("deleted","2026-12-16",ZONE);
        var wish=goals.get(deleted,OWNER);
        goals.save(wish,wish.title(),wish.content(),true,true);
        worker("pool","read",1);
        String last=null;
        for(int n=1;n<=7;n++){
            last=anotherClient("C"+n,"2026-12-"+(17+n),ZONE);
            assign(last,"p"+n,null,"read");
        }
        var first=service.assignments(OWNER,"",0,MORNING);
        assertThat(first.total()).isEqualTo(7);
        assertThat(first.ready()).isOne();
        assertThat(first.more()).isTrue();
        var second=service.assignments(OWNER,"",1,MORNING);
        assertThat(second.items()).singleElement().satisfies(row->assertThat(row.reason()).isEqualTo("WORKER_QUEUE"));
        assertThat(second.more()).isFalse();
        var trial=service.assignments(OWNER,last,0,MORNING);
        assertThat(trial.items().getFirst().item().clientAlias()).isEqualTo("C7");
        assertThat(trial.items().get(1).item().clientAlias()).isEqualTo("C1");
    }

    @Test void assignmentHttpIsPrivateAndCannotPromoteAnotherAccountsWork() throws Exception {
        beginDelivery();
        assign(id,"a","Analyst","read");worker("w","read",1);
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        var mvc=MockMvcBuilders.standaloneSetup(new GoalBusinessController(planner(),security,new AuthorityRepository(jdbc))).build();
        String url="/api/r1/goals/business/assignments";
        var reply=mvc.perform(get(url).session(session).param("actor","another")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.ready").value(1))
                .andExpect(jsonPath("$.items[0].item.goalId").value(id)).andReturn().getResponse().getContentAsString();
        assertThat(reply).doesNotContain("private","Send one weekly brief","Email #100","profile_json","lease_token");
        mvc.perform(get(url).session(session).param("page","-1")).andExpect(status().isBadRequest());
        when(security.actor(session)).thenReturn("another");
        mvc.perform(get(url).session(session).param("first",id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stale").value(true)).andExpect(jsonPath("$.items").isEmpty());
        doThrow(new SecurityException()).when(security).requireOperator(session);
        mvc.perform(get(url).session(session)).andExpect(status().isForbidden());
    }

    @Test void briefingRanksWishesOnceUsingTheAgreedDateAndEachLocalCalendar() {
        beginDelivery();
        save(2,LATER,new FollowUp("Check amendment","2026-12-17","America/New_York"));
        var clientB=goals.create(OWNER);
        business.save(OWNER,clientB.id(),new Save(0L,0L,new Terms("B","Proposal","2026-10-02","UTC"),
                new FollowUp("Call","2026-12-15","America/New_York")));
        var other=goals.create("someone");
        business.save("someone",other.id(),new Save(0L,0L,FIRST,NONE));

        var all=brief("all");
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.overdue()).isOne();
        assertThat(all.today()).isOne();
        assertThat(all.soon()).isOne();
        assertThat(all.decisions()).isOne();
        assertThat(all.items()).extracting(row->row.item().clientAlias()).containsExactly("B","Client A");
        assertThat(all.items().getFirst().deliveryDays()).isNull();
        assertThat(all.items().getFirst().followDays()).isEqualTo(-1);
        var agreed=all.items().getLast();
        assertThat(agreed.item().version()).isOne();
        assertThat(agreed.item().pendingVersion()).isEqualTo(2);
        assertThat(agreed.deliveryDays()).isZero();
        assertThat(agreed.followDays()).isOne();
        assertThat(agreed.decisions()).containsExactly("CHANGE");
        assertThat(brief("soon").items()).containsExactly(agreed);
        assertThat(brief("due").items()).hasSize(2);
        assertThat(brief("aftercare").items()).isEmpty();

        decide(3,"PAUSE",null,null);
        assertThat(brief("all").paused()).isOne();
        assertThat(brief("all").total()).isOne();
        assertThat(brief("decisions").items()).isEmpty();
        decide(4,"RESUME",null,null);
        goals.save(goal,goal.title(),goal.content(),true,true);
        assertThat(brief("decisions").items()).singleElement().satisfies(row->assertThat(row.item().deleted()).isTrue());
        assertThat(business.history(OWNER,id,0).items()).hasSize(5);
    }

    @Test void upcomingViewOrdersByTheNextDateEvenWhenTheSameClientIsOverdue() {
        beginDelivery();
        save(2,FIRST,new FollowUp("New deadline","2026-12-24",ZONE));
        var next=goals.create(OWNER);
        business.save(OWNER,next.id(),new Save(0L,0L,new Terms("B","Proposal",null,ZONE),
                new FollowUp("Call","2026-12-19",ZONE)));
        var now=Instant.parse("2026-12-18T00:00:00Z");
        var all=business.briefing(OWNER,"all",0,now);
        assertThat(all.overdue()).isOne();
        assertThat(all.soon()).isEqualTo(2);
        assertThat(all.items().getFirst().item().goalId()).isEqualTo(id);
        assertThat(business.briefing(OWNER,"soon",0,now).items()).extracting(row->row.item().goalId())
                .containsExactly(next.id(),id);
    }

    @Test void briefingFiltersAcrossPagesAndUsesSevenCalendarDaysEvenAtDst() {
        beginDelivery();
        for(int n=0;n<21;n++) {
            var draft=goals.create(OWNER);
            var next=new FollowUp("Follow up",n==20?"2026-03-14":"2026-03-15","America/New_York");
            business.save(OWNER,draft.id(),new Save(0L,0L,new Terms("B"+n,"Scope",null,"UTC"),next));
        }
        Instant now=Instant.parse("2026-03-08T04:30:00Z"); // March 7 local time, before the DST change.
        var soon=business.briefing(OWNER,"soon",0,now);
        assertThat(soon.total()).isEqualTo(22);
        assertThat(soon.soon()).isOne();
        assertThat(soon.items()).singleElement().satisfies(row->{
            assertThat(row.item().clientAlias()).isEqualTo("B20");
            assertThat(row.followDays()).isEqualTo(7);
        });
        var first=business.briefing(OWNER,"all",0,now);
        assertThat(first.items()).hasSize(6).startsWith(soon.items().getFirst());
        assertThat(first.more()).isTrue();
        var ids=new java.util.HashSet<String>();
        for(int page=0;page<4;page++){
            var data=business.briefing(OWNER,"all",page,now);
            assertThat(data.more()).isEqualTo(page<3);
            for(var line:data.items())assertThat(ids.add(line.item().goalId())).isTrue();
        }
        assertThat(ids).hasSize(22);
        assertThatThrownBy(()->brief("invalid")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->business.briefing(OWNER,"all",-1,now)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void briefingSeparatesReviewDeliveryClientReplyAndLateRepliesToAnOldVersion() {
        var checked=review(withReport(),"Private file #7","PASS");
        assertThat(brief("decisions").items().getFirst().decisions()).containsExactly("REVIEWED");
        var sent=add(checked,"SENT",1,SENT);
        assertThat(brief("due").items()).isEmpty();
        assertThat(brief("aftercare").items().getFirst().delivery()).isEqualTo("AWAITING_REPLY");
        var later=add(sent,"REPLY",1,Map.of("result","REPAIR","occurredAt","2025-01-07T09:00:00Z","reference","R2"));
        var late=add(later,"REPLY",1,ACCEPTED);
        assertThat(brief("decisions").items().getFirst().decisions()).containsExactly("CLIENT_REPAIR");
        var next=add(review(late,"Replacement","PASS"),"SENT",5,SENT);
        add(next,"REPLY",1,Map.of("result","ACCEPTED","occurredAt","2025-01-08T09:00:00Z","reference","R3"));
        var row=brief("all").items().getFirst();
        assertThat(row.delivery()).isEqualTo("AWAITING_REPLY");
        assertThat(row.payment()).isEqualTo("UNKNOWN");
        assertThat(row.decisions()).isEmpty();
    }

    @Test void briefingOnlyCountsOpenSupportAndEffectiveReceipts() {
        var due=add(acceptedDelivery(),"DUE",null,DUE);
        var partial=add(due,"RECEIPT",null,receipt("40","HKD","P1","VERIFIED"));
        assertThat(brief("aftercare").items().getFirst().payment()).isEqualTo("OUTSTANDING");
        var disputed=add(partial,"RECEIPT",null,receipt("60","HKD","P2","DISPUTED"));
        var support=add(disputed,"SUPPORT",1,Map.of("feedback","Sensitive","scope","NEW","nextStep","Review","owner","Self"));
        var both=brief("decisions");
        assertThat(both.decisions()).isOne();
        assertThat(both.aftercare()).isOne();
        assertThat(both.items().getFirst().decisions()).containsExactly("NEW_SCOPE","DISPUTED");
        assertThat(both.items().getFirst().openSupport()).isOne();
        var paid=add(support,"RECEIPT",6,receipt("60","HKD","P2","VERIFIED"));
        assertThat(brief("aftercare").items().getFirst().payment()).isEqualTo("SETTLED");
        var closed=add(paid,"CLOSE",7,Map.of("reference","Done"));
        assertThat(brief("aftercare").items()).isEmpty();
        assertThat(brief("decisions").items()).isEmpty();
        add(closed,"VOID",8,Map.of("reference","Correction"));
        assertThat(brief("aftercare").items().getFirst().payment()).isEqualTo("OUTSTANDING");
        save(2,LATER,NONE);
        decide(3,"CONFIRM",2L,"Revised");
        var amended=brief("all").items().getFirst();
        assertThat(amended.payment()).isEqualTo("RECHECK");
        assertThat(amended.delivery()).isEqualTo("NO_REVIEW");
        assertThat(amended.deliveryDays()).isEqualTo(7);
    }

    @Test void briefingShowsTheCurrentAssignmentOnlyAndNeverParsesTaskPayloads() {
        beginDelivery();
        var runs=new WorkflowRuns(new AuthorityRepository(jdbc),null,null,null,null,null,null,null,null);
        var actual=businessWith(runs);
        for(int i=0;i<2;i++){
            jdbc.update("INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms) VALUES(?,?,?,'TASK','Private',1)","a"+i,id,i);
            jdbc.update("INSERT INTO goal_manager_turn(goal_id,source_revision,advice_id,message,execution_id) VALUES(?,?,?,'Private',?)",id,i,"a"+i,"run"+i);
            jdbc.update("INSERT INTO workflow_execution VALUES(?,NULL,?,1,?,'Private execution payload',1,?,'digest')",
                    "run"+i,OWNER,i==0?"FAILED":"WAITING_USER","req"+i);
        }
        assertThat(actual.briefing(OWNER,"decisions",0,MORNING).items()).singleElement()
                .satisfies(row->assertThat(row.decisions()).containsExactly("WAITING_USER"));
        jdbc.update("UPDATE workflow_execution SET actor='another' WHERE id='run1'");
        assertThat(actual.briefing(OWNER,"decisions",0,MORNING).items()).isEmpty();
        jdbc.update("INSERT INTO authority_owner VALUES('o1',?)",OWNER);
        jdbc.update("""
                INSERT INTO selected_goal_proposal(owner_id,request_id,worker_id,projection_json,digest,instance_id,
                    generation,worker_boot,platform_boot,receipt_json,goal_id)
                VALUES('o1','rq','sec','{}','h','i',1,'w','p','{}',?)
                """,id);
        String key="agent-project:"+java.util.UUID.nameUUIDFromBytes("agent-project:sec:rq".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO workflow_execution VALUES('delegated',NULL,?,1,'COMPLETED','private',1,?,'digest')",OWNER,key);
        jdbc.update("UPDATE workflow_execution SET actor=? WHERE id='run1'",OWNER);
        assertThat(runs.secretaryExecutionForWish(OWNER,id)).isEqualTo("delegated");
        var picked=actual.briefing(OWNER,"decisions",0,MORNING).items();
        assertThat(picked).singleElement().satisfies(row->assertThat(row.decisions()).containsExactly("CHECK_RESULT"));
        assertThat(actual.briefing("another","all",0,MORNING).items()).isEmpty();
        jdbc.update("INSERT INTO flexible_workflow_plan VALUES('delegated','COMPLETED',1,'{}',?,?,'done',1,1)",OWNER,OWNER);
        jdbc.update("INSERT INTO web_console_plan_archive VALUES('delegated',?,1,?,2,3)",OWNER,OWNER);
        var expired=actual.briefing(OWNER,"all",0,MORNING);
        assertThat(expired.items().getFirst().execution()).isNull();
        assertThat(expired.decisions()).isZero();
    }

    @Test void onlyOperatorsGetTheBusinessBriefAndTheOriginalFleetOverviewStaysAvailable() {
        var resolver=new org.thymeleaf.templateresolver.ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var templates=new org.thymeleaf.spring6.SpringTemplateEngine();
        templates.setTemplateResolver(resolver);
        var model=new org.thymeleaf.context.Context();
        model.setVariables(Map.of("canOperate",false,"canApprove",false,"consolePrincipal","viewer",
                "consoleAuthEnabled",true,"consoleLocalMode",false,"consoleRole","USER","csrfToken","test",
                "fleet",Map.of("workers",Map.of("active",2,"availableClaimCapacity",1),"backlog",Map.of("ready",1,"blocked",0))));
        assertThat(templates.process("ui/desktop",model)).contains("System overview","Fleet capacity")
                .doesNotContain("data-business-home","data-home-assignments","business-home.js","/ui/goals#business/");
        model.setVariable("canOperate",true);
        assertThat(templates.process("ui/desktop",model)).contains("Business home","data-business-home",
                "data-home-assignments","business-home.js","/ui/goals#business/active","Fleet capacity","Pending work");
    }

    @Test void runningWorkflowCanNeedAnAnswerOrAnInterruptionCheckBeforeItEnds() {
        withReport();
        var runs=new WorkflowRuns(new AuthorityRepository(jdbc),null,null,null,null,null,null,null,null);
        var actual=businessWith(runs);
        jdbc.update("INSERT INTO workflow_execution VALUES('run',NULL,?,1,'RUNNING','private',1,'request','digest')",OWNER);
        jdbc.update("UPDATE work_task SET state='WAITING_INPUT' WHERE id='task'");
        var question=actual.briefing(OWNER,"decisions",0,MORNING);
        assertThat(question.items().getFirst().decisions()).containsExactly("WAITING_USER");
        jdbc.update("UPDATE work_task SET state='CONTINUED' WHERE id='task'");
        assertThat(actual.briefing(OWNER,"decisions",0,MORNING).items()).isEmpty();
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,attempt_no,
                    created_at_epoch_ms,updated_at_epoch_ms,current_worker_id,lease_token,
                    lease_acquired_at_epoch_ms,lease_heartbeat_at_epoch_ms,lease_expires_at_epoch_ms)
                VALUES('next','EXTERNAL_WORK','RUNNING','flexible-plan','run',0,1,0,1,'w','lease',1,2,?)
                """,MORNING.toEpochMilli());
        assertThat(actual.briefing(OWNER,"decisions",0,MORNING.minusMillis(1)).items()).isEmpty();
        var interrupted=actual.briefing(OWNER,"decisions",0,MORNING);
        assertThat(interrupted.items().getFirst().decisions()).containsExactly("INTERRUPTED");
        assertThat(jdbc.queryForObject("SELECT state FROM workflow_execution WHERE id='run'",String.class)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT lease_token FROM work_task WHERE id='next'",String.class)).isEqualTo("lease");
    }

    @Test void briefingHttpIsOperatorOnlyAndOmitsPrivateEvidence() throws Exception {
        add(acceptedDelivery(),"DUE",null,DUE);
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        var mvc=MockMvcBuilders.standaloneSetup(new GoalBusinessController(business,security,new AuthorityRepository(jdbc))).build();
        String url="/api/r1/goals/business/briefing";
        var result=mvc.perform(get(url).param("actor","somebody").session(session))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].item.goalId").value(id))
                .andExpect(jsonPath("$.items[0].delivery").value("ACCEPTED"))
                .andExpect(jsonPath("$.items[0].payment").value("OUTSTANDING")).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Private file","Manual check","Client reply",
                "Order #1","Send one weekly brief","Email #100","digest","excerpt","amount","snapshot");
        mvc.perform(get(url).session(session).param("view","bad")).andExpect(status().isBadRequest());
        when(security.actor(session)).thenReturn("another");
        mvc.perform(get(url).session(session)).andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.items").isEmpty());
        doThrow(new SecurityException()).when(security).requireOperator(session);
        mvc.perform(get(url).session(session)).andExpect(status().isForbidden());
    }

    @Test void consoleRequestsUseSessionOwnershipAndRejectForgedOrTrailingFields() throws Exception {
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        var controller=new GoalBusinessController(business,security,new AuthorityRepository(jdbc));
        var mvc=MockMvcBuilders.standaloneSetup(controller).build();
        var url="/api/r1/goals/"+id+"/business";
        String body=goals.encode(new Save(0L,0L,FIRST,NONE));
        for(String bad:List.of(body+" {}",body.replaceFirst("\\{","{\"actor\":\"someone\","),
                body.replaceFirst("\\{","{\"confirmed\":true,"),body.replaceFirst("\\{","{\"goalRevision\":0,"),
                body.replace("\"expectedRevision\":0","\"expectedRevision\":0.5")))
            mvc.perform(post(url).session(session).contentType("application/json").content(bad)).andExpect(status().isBadRequest());
        mvc.perform(post(url).session(session).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.latest.snapshot.draft.terms.clientAlias").value("Client A"));
        mvc.perform(post(url).session(session).contentType("application/json").content(body)).andExpect(status().isConflict());
        mvc.perform(post(url+"/decision").session(session).contentType("application/json")
                        .content(goals.encode(new Decision(1L,0L,"CONFIRM",1L,"Client email #1"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.latest.snapshot.confirmed.offer.version").value(1));
        mvc.perform(get(url+"/history").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(get("/api/r1/goals/business/items").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].confirmed").value(true));
        doThrow(new SecurityException("Denied")).when(security).requireOperator(session);
        mvc.perform(get(url).session(session)).andExpect(status().isForbidden());
        mvc.perform(post(url).session(session).contentType("application/json").content(body)).andExpect(status().isForbidden());
    }
}
