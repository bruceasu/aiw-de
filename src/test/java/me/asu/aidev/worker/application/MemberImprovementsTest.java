package me.asu.aidev.worker.application;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.config.ManagerProfileSelection.CheckCase;
import me.asu.aidev.execution.config.ManagerProfileSelection.Comparison;
import me.asu.aidev.execution.config.ManagerProfileSelection.Grade;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.worker.application.MemberImprovements.Decide;
import me.asu.aidev.worker.application.MemberImprovements.Detail;
import me.asu.aidev.worker.application.MemberImprovements.Evaluate;
import me.asu.aidev.worker.application.MemberImprovements.Save;
import me.asu.aidev.worker.protocol.http.TeamMemberController;
import me.asu.aidev.workflow.jdbc.JdbcWorkflowTaskReadRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MemberImprovementsTest {
    static final String MEMBER="member-00000000-0000-0000-0000-000000000001";
    static final String OWNER="owner", SKILL="aiw-project-read", PASS="PASS", REPAIR="REPAIR_REQUIRED";
    final SingleConnectionDataSource data=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
    final JdbcTemplate jdbc=new JdbcTemplate(data);
    final AuthorityRepository db=new AuthorityRepository(jdbc);
    final AuthorityBoundary boundary=new AuthorityBoundary(db);
    final SkillFiles skills=new SkillFiles(db);
    final TeamMembers members=new TeamMembers(db,boundary,skills);
    final MemberReviews reviews=new MemberReviews(db,boundary,members,new JdbcWorkflowTaskReadRepository(jdbc));
    final ManagerPatrol patrol=new ManagerPatrol(db);
    final ManagerProfileSelection manager=mock(ManagerProfileSelection.class);
    final DataSourceTransactionManager transactions=new DataSourceTransactionManager(data);
    final MemberImprovements service=new MemberImprovements(db,boundary,members,
            new ImprovementCases(db,skills,members,reviews,patrol),manager,transactions);
    TeamMembers.Profile employee;

    @BeforeEach void setup() {
        for(String name:List.of("V1__initial_schema","V2__worker_team_review","V3__member_skill_improvements"))
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/"+name+".sql")).execute(data);
        jdbc.execute("PRAGMA foreign_keys=ON");
        jdbc.update("INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms) VALUES('worker','python',1,'ACTIVE',1,1,1)");
        employee=members.save(OWNER,new TeamMembers.Save(MEMBER,0,"Checker","Review",List.of(SKILL),"Private profile notes",null));
    }
    @AfterEach void close(){data.destroy();}

    void task(String id,String definition,String node,String instruction) {
        String runId="run-"+id;
        var spec=Map.of("goal","Review", "nodes",List.of(Map.of("key",node,"acceptance","Cite a receipt","instruction",instruction)));
        jdbc.update("INSERT INTO workflow_execution VALUES(?,?,?,1,'COMPLETED',?,1,?,'digest')",
                runId,definition,OWNER,db.encode(Map.of("spec",spec)),id);
        members.freeze(runId,node,employee);
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,instruction,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES(?,'EXTERNAL_WORK','COMPLETED','workflow',?,?,1,1,1)
                """,id,runId,instruction);
        members.bind(runId,node,id,employee);
    }
    void attempt(String task,String id,int n,String verdict,String failure) {
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,
                    finished_at_epoch_ms,completion_verdict,completion_summary,termination_reason)
                VALUES(?,?,?,'worker',?,?,1,?,?,?,?)
                """,id,task,n,"secret-"+id,failure==null?"COMPLETED":"FAILED",n+10,verdict,
                verdict==null?null:"Report "+id,failure);
    }
    void rate(String id,String label,int revision) {
        var row=reviews.find(OWNER,MEMBER,id);
        reviews.decide(OWNER,MEMBER,new MemberReviews.Decision(id,row.evidenceDigest(),revision,label,
                "Human-only rationale","Private lesson"));
    }
    void report(String id,String verdict,String label) {
        task(id,"weekly","step","Review the report");
        attempt(id,id,1,verdict,null);
        rate(id,label,0);
    }
    Detail open() {
        report("one",PASS,REPAIR);
        report("two",PASS,REPAIR);
        report("control",PASS,PASS);
        assertThat(patrol.scan(OWNER)).isOne();
        var page=service.page(OWNER,0);
        assertThat(page.pending()).isOne();
        return service.detail(OWNER,page.items().getFirst().id(),null);
    }
    Save input(Detail detail,String content) {
        var d=detail.draft();
        return new Save(detail.item().revision(),d.memberRevision(),d.ref(),d.baseVersion(),d.baseDigest(),content);
    }
    Detail save(Detail detail) {
        return service.save(OWNER,detail.item().id(),input(detail,detail.draft().candidate()));
    }
    Evaluate evaluation(Detail detail) {
        return new Evaluate(detail.item().revision(),detail.digest(),"zh");
    }
    Decide approve(Detail detail) {
        return new Decide(detail.item().revision(),detail.digest(),"APPROVE","Reviewed this revision");
    }
    Comparison ratings(List<CheckCase> inputs) {
        var before=inputs.stream().map(c->new Grade(c.id(),PASS,"Evidence found")).toList();
        var after=inputs.stream().map(c->new Grade(c.id(),REPAIR,"Missing receipt")).toList();
        return new Comparison("test-only",7,"offline",before,after);
    }
    Detail compare(Detail detail) {
        String id=detail.item().id();
        when(manager.compareSkill(eq(OWNER),eq(id),eq(detail.draft().original()),eq(detail.draft().candidate()),
                anyList(),eq("zh"))).thenAnswer(call->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(service.detail(OWNER,id,null).item().state()).isEqualTo("EVALUATING");
            assertThatThrownBy(()->service.evaluate(OWNER,id,evaluation(detail))).isInstanceOf(IllegalStateException.class);
            List<CheckCase> inputs=call.getArgument(4);
            assertThat(db.encode(inputs)).doesNotContain("Human-only","Private","secret-","expected","trigger","run-one",MEMBER);
            assertThat(inputs).extracting(CheckCase::requirements).containsOnly("Cite a receipt\nReview the report");
            return ratings(inputs);
        });
        return service.evaluate(OWNER,id,evaluation(detail));
    }

    @Test void recurrenceNeedsSeparateTasksAndTheSameContext() {
        task("a","weekly","step","one");
        attempt("a","a1",1,PASS,null);rate("a1",REPAIR,0);
        attempt("a","a2",2,PASS,null);rate("a2",REPAIR,0);
        task("b","other","step","one");
        attempt("b","b",1,PASS,null);rate("b",REPAIR,0);
        task("c","weekly","other","one");
        attempt("c","c",1,PASS,null);rate("c",REPAIR,0);
        assertThat(patrol.scan(OWNER)).isZero();
        report("next",PASS,REPAIR);
        patrol.tick();
        assertThat(patrol.scan(OWNER)).isZero();
        var item=service.page(OWNER,0).items().getFirst();
        assertThat(item.issue().sources()).extracting(ManagerPatrol.Source::taskId).containsExactlyInAnyOrder("a","next");
        assertThat(service.page("other",0).items()).isEmpty();
        assertThatThrownBy(()->service.detail("other",item.id(),null)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(()->service.decide("other",item.id(),new Decide(1,null,"DISMISS",""))).isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(manager);
    }

    @Test void unrelatedOneOffJobsAndDifferentFailureCodesAreNotGrouped() {
        for(String id:List.of("a","b","c","d")){
            task(id,null,"task",id.equals("a")?"Other":"Draft weekly report");
            attempt(id,id,1,null,id.equals("d")?"MISSING_INPUT":"TIMEOUT");
            if(id.equals("b"))assertThat(patrol.scan(OWNER)).isZero();
        }
        assertThat(patrol.scan(OWNER)).isOne();
        var item=service.page(OWNER,0).items().getFirst();
        assertThat(item.issue().problem().code()).isEqualTo("TIMEOUT");
        assertThat(item.issue().sources()).extracting(ManagerPatrol.Source::taskId).containsExactlyInAnyOrder("b","c");
        var detail=service.detail(OWNER,item.id(),null);
        assertThat(detail.skills()).isEmpty();
        assertThat(detail.draft()).isNull();
        assertThatThrownBy(()->service.save(OWNER,item.id(),new Save(1,1,SKILL,0,"","x"))).isInstanceOf(IllegalArgumentException.class);
        service.decide(OWNER,item.id(),new Decide(1,null,"DISMISS","Diagnosed separately"));
        rate("b","FAILED",0);
        assertThat(patrol.scan(OWNER)).isZero();
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).version()).isZero();
        verifyNoInteractions(manager);
    }

    @Test void bothVersionsUseOneFrozenSetAndOnlyApprovalAffectsFutureBindings(){
        var preview=open();
        assertThat(preview.skills()).containsExactly(SKILL);
        assertThat(preview.digest()).isNull();
        assertThat(preview.draft().candidate()).contains("Check evidence before reporting");
        assertThat(preview.draft().samples()).hasSize(3).filteredOn(s->!s.trigger()).hasSize(1);
        var saved=save(preview);
        String id=saved.item().id();
        verifyNoInteractions(manager);
        assertThatThrownBy(()->service.decide(OWNER,id,approve(saved))).isInstanceOf(IllegalStateException.class);
        var checked=compare(saved);
        assertThat(checked.evaluation().digest()).isEqualTo(saved.digest());
        assertThat(checked.evaluation().improved()).isEqualTo(2);
        assertThat(checked.evaluation().regressed()).isOne();
        assertThat(checked.evaluation().baseline().falsePasses()).isEqualTo(2);
        assertThat(checked.evaluation().proposed().falseRepairs()).isOne();
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).version()).isZero();
        assertThatThrownBy(()->service.decide(OWNER,id,new Decide(checked.item().revision(),"different","APPROVE","")))
                .isInstanceOf(IllegalStateException.class);
        var approval=approve(checked);
        var applied=new TransactionTemplate(transactions).execute(tx->service.decide(OWNER,id,approval));
        assertThat(applied.appliedVersion()).isOne();
        assertThat(applied.decidedBy()).isEqualTo(OWNER);
        assertThat(applied.item().state()).isEqualTo("APPROVED");
        assertThatThrownBy(()->service.decide(OWNER,id,approval)).isInstanceOf(IllegalStateException.class);
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).content()).isEqualTo(saved.draft().candidate());
        assertThat(patrol.scan(OWNER)).isZero();
        assertThat(service.page(OWNER,0).pending()).isZero();
        task("future","weekly","step","New inputs");
        assertThat(skills.payload("future",null).references().getFirst().assetVersion()).isEqualTo("1");
        assertThat(skills.payload("one",null).references().getFirst().assetVersion()).isEqualTo("0");
        members.restoreSkill(OWNER,MEMBER,SKILL,1,0);
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).content()).isEqualTo(saved.draft().original());
        assertThat(service.detail(OWNER,id,null).appliedVersion()).isOne();
    }

    @Test void changedTriggerInvalidatesAPendingDecisionAndTheNextScanRetiresTheIssue(){
        var checked=compare(save(open()));
        String id=checked.item().id();
        rate("one",PASS,1);
        assertThatThrownBy(()->service.decide(OWNER,id,approve(checked))).isInstanceOf(IllegalStateException.class);
        assertThat(service.detail(OWNER,id,null).notice()).isEqualTo("CHANGED");
        assertThat(patrol.scan(OWNER)).isZero();
        assertThat(service.detail(OWNER,id,null).item().state()).isEqualTo("STALE");
        assertThat(service.page(OWNER,0).pending()).isZero();
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).version()).isZero();
    }

    @Test void archivedMembersAndChangedControlsCannotBeApproved(){
        var checked=compare(save(open()));
        String id=checked.item().id();
        rate("control",REPAIR,1);
        assertThatThrownBy(()->service.decide(OWNER,id,approve(checked))).isInstanceOf(IllegalStateException.class);
        members.state(OWNER,MEMBER,employee.revision(),"archive");
        assertThat(service.page(OWNER,0).pending()).isZero();
        assertThat(service.detail(OWNER,id,null).item().archived()).isTrue();
        assertThatThrownBy(()->service.decide(OWNER,id,approve(checked))).isInstanceOf(IllegalStateException.class);
        assertThat(patrol.scan(OWNER)).isZero();
    }

    @Test void editingInvalidatesComparisonAndChangedBaseRequiresFreshPreview(){
        var checked=compare(save(open()));
        String id=checked.item().id();
        var edited=service.save(OWNER,id,input(checked,"A different checklist."));
        assertThat(edited.evaluation()).isNull();
        assertThat(edited.digest()).isNotEqualTo(checked.digest());
        assertThatThrownBy(()->service.decide(OWNER,id,approve(checked))).isInstanceOf(IllegalStateException.class);
        members.restoreSkill(OWNER,MEMBER,SKILL,0,0);
        assertThatThrownBy(()->service.evaluate(OWNER,id,evaluation(edited))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->save(edited)).isInstanceOf(IllegalStateException.class);
        var fresh=service.detail(OWNER,id,SKILL);
        assertThat(fresh.digest()).isNull();
        assertThat(fresh.draft().baseVersion()).isOne();
        assertThat(save(fresh).item().state()).isEqualTo("DRAFT");
    }

    @Test void missingGradesAndLostRequestsRemainUnapprovedAndNeverAutoRetry(){
        var saved=save(open());
        String id=saved.item().id();
        when(manager.compareSkill(anyString(),anyString(),anyString(),anyString(),anyList(),anyString()))
                .thenReturn(ratings(List.of()));
        assertThatThrownBy(()->service.evaluate(OWNER,id,evaluation(saved))).isInstanceOf(IllegalStateException.class);
        var failed=service.detail(OWNER,id,null);
        assertThat(failed.item().state()).isEqualTo("FAILED");
        assertThat(failed.evaluation()).isNull();
        assertThatThrownBy(()->service.decide(OWNER,id,approve(failed))).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE worker_team_improvement SET state='EVALUATING',updated_ms=1 WHERE id=?",id);
        patrol.tick();
        assertThat(service.detail(OWNER,id,null).item().state()).isEqualTo("FAILED");
        verify(manager,times(1)).compareSkill(anyString(),anyString(),anyString(),anyString(),anyList(),anyString());
    }

    @Test void sourceChangedDuringComparisonRejectsTheLateResult(){
        var saved=save(open());
        String id=saved.item().id();
        when(manager.compareSkill(anyString(),anyString(),anyString(),anyString(),anyList(),anyString())).thenAnswer(call->{
            rate("control",REPAIR,1);
            return ratings(call.getArgument(4));
        });
        assertThatThrownBy(()->service.evaluate(OWNER,id,evaluation(saved))).isInstanceOf(IllegalStateException.class);
        assertThat(service.detail(OWNER,id,null).evaluation()).isNull();
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).version()).isZero();
    }

    @Test void draftsRespectActualBindingsAndSkillLimits(){
        report("a",REPAIR,PASS);report("b",REPAIR,PASS);
        patrol.tick();
        var item=service.page(OWNER,0).items().getFirst();
        var preview=service.detail(OWNER,item.id(),null);
        assertThat(preview.draft().candidate()).contains("Separate required repairs");
        for(String text:List.of("",preview.draft().original(),"大".repeat(6000),"a\n".repeat(201)))
            assertThatThrownBy(()->service.save(OWNER,item.id(),input(preview,text))).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("DELETE FROM execution_task_skills WHERE task_id='a'");
        assertThat(service.detail(OWNER,item.id(),null).draft()).isNull();
        assertThatThrownBy(()->save(preview)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->service.detail(OWNER,item.id(),"handoff")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(manager);
    }

    @Test void approverRequiredAndFailureAfterAppendRollsBackBothWrites(){
        var checked=compare(save(open()));
        var security=mock(WebConsoleSecurityService.class);
        var session=new MockHttpSession();
        when(security.actor(session)).thenReturn(OWNER);
        doThrow(new SecurityException("No approval")).when(security).requireApprover(session);
        var controller=new TeamMemberController(members,security,db,reviews,patrol,service);
        String id=checked.item().id();
        assertThatThrownBy(()->controller.decideImprovement(session,id,db.encode(approve(checked)))).isInstanceOf(SecurityException.class);
        verify(security).requireOperator(session);
        jdbc.execute("CREATE TRIGGER reject_decision BEFORE UPDATE OF decided_by ON worker_team_improvement BEGIN SELECT RAISE(ABORT,'stop'); END");
        assertThatThrownBy(()->new TransactionTemplate(transactions).execute(tx->service.decide(OWNER,id,approve(checked))))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).version()).isZero();
        assertThat(service.detail(OWNER,id,null).item().state()).isEqualTo("EVALUATED");
    }
}
