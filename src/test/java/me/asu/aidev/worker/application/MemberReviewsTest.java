package me.asu.aidev.worker.application;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.workflow.jdbc.JdbcWorkflowTaskReadRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class MemberReviewsTest {
    private static final String MEMBER = "member-00000000-0000-0000-0000-000000000001";
    private static final String OWNER = "owner";
    private final SingleConnectionDataSource data = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(data);
    private final AuthorityRepository db = new AuthorityRepository(jdbc);
    private final AuthorityBoundary boundary = new AuthorityBoundary(db);
    private final TeamMembers members = new TeamMembers(db, boundary, mock(SkillFiles.class));
    private final MemberReviews reviews = new MemberReviews(db, boundary, members, new JdbcWorkflowTaskReadRepository(jdbc));

    @BeforeEach void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(data);
        jdbc.execute("PRAGMA foreign_keys=ON");
        jdbc.update("INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms) VALUES('worker','python',1,'ACTIVE',1,1,1)");
        var profile = members.save(OWNER, new TeamMembers.Save(MEMBER, 0, "Checker", "Review", List.of(), "", null));
        jdbc.update("""
                INSERT INTO workflow_execution(id,actor,version,state,run_json,updated_ms,request_id,request_digest)
                VALUES('run',?,1,'COMPLETED','{"location":"project"}',1,'request','digest')
                """, OWNER);
        members.freeze("run", "step", profile);
        task("original");
        attempt("original", "failed", 1, "FAILED", null);
        attempt("original", "pass", 2, "COMPLETED", "PASS");
        jdbc.update("INSERT INTO worker_team_experience VALUES('original',?,?,'run','Unconfirmed suggestion',1)", OWNER, MEMBER);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__worker_team_review.sql")).execute(data);
    }
    @AfterEach void close() { data.destroy(); }

    private void task(String task) {
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES(?,'EXTERNAL_WORK','COMPLETED','workflow','run',1,1,1)
                """,task);
        jdbc.update("INSERT INTO worker_team_task VALUES(?,'run','step')",task);
    }
    private void attempt(String task, String id, int number, String state, String report) {
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,
                      finished_at_epoch_ms,completion_verdict,completion_summary,failure_category,ai_model)
                VALUES(?,?,?,'worker',?,?,1,?,?,?,?, 'fixture-model')
                """, id, task, number, "private-"+id, state, number+5, report,
                report==null?null:"Report for "+id, "FAILED".equals(state)?"TEMPORARY":null);
    }
    private MemberReviews.Case row(String id) {
        return reviews.page(OWNER,MEMBER,"ALL",0).cases().stream()
                .filter(item->item.evidence().attemptId().equals(id)).findFirst().orElseThrow();
    }
    private MemberReviews.Decision decision(String id, String verdict, int revision) {
        return new MemberReviews.Decision(id,row(id).evidenceDigest(),revision,verdict,"Confirmed by an operator","Check a receipt");
    }
    private MemberReviews.Review rate(String id, String verdict) {
        return reviews.decide(OWNER,MEMBER,decision(id,verdict,0));
    }

    @Test void retriesStaySeparateAndOnlyDecidedBusinessOutcomesCount() {
        attempt("original","expired",3,"EXPIRED",null);
        attempt("original","unrated",4,"COMPLETED",null);
        attempt("original","running",5,"RUNNING",null);
        var page=reviews.page(OWNER,MEMBER,"ALL",0);
        assertThat(page.cases()).extracting(c->c.evidence().attemptId()).containsExactly("pass","failed");
        assertThat(db.encode(page)).doesNotContain("private-pass","private-failed","profile_json");
        assertThat(page.counts()).isEqualTo(new MemberReviews.Counts(0,0,0,0,2));
        assertThatThrownBy(()->rate("failed","PASS")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->rate("pass","FAILED")).isInstanceOf(IllegalArgumentException.class);
        rate("failed","FAILED");
        rate("pass","REPAIR_REQUIRED");
        assertThat(reviews.page(OWNER,MEMBER,"PENDING",0).cases()).isEmpty();
        var results=reviews.page(OWNER,MEMBER,"DISAGREEMENTS",0);
        assertThat(results.cases()).singleElement().satisfies(c->assertThat(c.evidence().attemptId()).isEqualTo("pass"));
        assertThat(results.counts()).isEqualTo(new MemberReviews.Counts(0,1,0,1,0));
        assertThat(jdbc.queryForObject("SELECT completion_verdict FROM execution_attempt WHERE id='pass'",String.class)).isEqualTo("PASS");
    }

    @Test void skillReferenceBelongsToTheSuccessfulReportAndNeverRestoresItself() {
        jdbc.update("""
                INSERT INTO worker_team_skill_revision(member_id,skill_ref,version,content,content_hash,reason,source_task_id,source_run_id,created_ms)
                VALUES(?,'reviewer',1,'private skill','digest','lesson','original','run',1)
                """,MEMBER);
        assertThat(row("failed").changedSkill()).isNull();
        assertThat(row("pass").changedSkill()).isEqualTo("reviewer");
        assertThat(row("pass").skillVersion()).isEqualTo(1);
        rate("pass","REPAIR_REQUIRED");
        assertThat(db.encode(row("pass"))).doesNotContain("private skill");
        assertThat(jdbc.queryForList("SELECT version FROM worker_team_skill_revision",Integer.class)).containsExactly(1);
    }

    @Test void pagesStayBoundedAndRejectUnfinishedOrMalformedDecisions() {
        for(int i=3;i<=15;i++)attempt("original","new"+i,i,"FAILED",null);
        var page=reviews.page(OWNER,MEMBER,"ALL",0);
        assertThat(page.cases()).hasSize(12);
        assertThat(page.more()).isTrue();
        assertThat(reviews.page(OWNER,MEMBER,"ALL",1).cases()).hasSize(3);
        assertThatThrownBy(()->reviews.page(OWNER,MEMBER,"ALL",-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reviews.page(OWNER,MEMBER,"not-a-view",0)).isInstanceOf(IllegalArgumentException.class);
        var item=page.cases().getFirst();
        assertThatThrownBy(()->reviews.decide(OWNER,MEMBER,new MemberReviews.Decision(
                item.evidence().attemptId(),item.evidenceDigest(),0,"FAILED","  ",""))).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE execution_attempt SET finished_at_epoch_ms=NULL WHERE id=?",item.evidence().attemptId());
        assertThatThrownBy(()->reviews.history(OWNER,MEMBER,item.evidence().attemptId())).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(()->reviews.trial(OWNER,MEMBER," ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void ownerEvidenceAndArchivedStateAreCheckedOnTheServer() {
        var decision=decision("pass","REPAIR_REQUIRED",0);
        assertThatThrownBy(()->reviews.page("another",MEMBER,"ALL",0)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(()->reviews.decide("another",MEMBER,decision)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(()->reviews.trial("another",MEMBER,"test")).isInstanceOf(NoSuchElementException.class);
        jdbc.update("UPDATE workflow_execution SET actor='different'");
        assertThat(reviews.page(OWNER,MEMBER,"ALL",0).cases()).isEmpty();
        assertThatThrownBy(()->reviews.decide(OWNER,MEMBER,decision)).isInstanceOf(NoSuchElementException.class);
        jdbc.update("UPDATE workflow_execution SET actor=?",OWNER);
        jdbc.update("UPDATE execution_attempt SET completion_summary='corrected' WHERE id='pass'");
        assertThatThrownBy(()->reviews.decide(OWNER,MEMBER,decision)).hasMessageContaining("evidence changed");
        jdbc.update("UPDATE worker_team_member SET state='ARCHIVED'");
        assertThatThrownBy(()->rate("pass","PASS")).hasMessageContaining("read-only");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM worker_team_review",Integer.class)).isZero();
    }

    @Test void regradingAFalsePassOnlyChangesFutureAutomaticRecall() {
        var member=members.get(OWNER,MEMBER);
        var before=members.relevantLessons(member,"project","issue",List.of());
        assertThat(before).containsExactly("original");
        var original=rate("pass","REPAIR_REQUIRED");
        assertThat(rate("pass","REPAIR_REQUIRED")).isEqualTo(original);
        assertThat(members.relevantLessons(member,"project","issue",List.of())).isEmpty();
        assertThat(members.materials(member,before).getFirst().content()).contains("Unconfirmed suggestion");
        assertThatThrownBy(()->rate("pass","PASS")).hasMessageContaining("Review changed");
        reviews.decide(OWNER,MEMBER,decision("pass","PASS",1));
        assertThat(reviews.history(OWNER,MEMBER,"pass")).extracting(MemberReviews.Review::revision).containsExactly(2,1);
        assertThat(members.relevantLessons(member,"project","issue",List.of())).containsExactly("original");
        assertThat(reviews.page(OWNER,MEMBER,"ALL",0).counts()).isEqualTo(new MemberReviews.Counts(1,0,0,0,1));
        assertThatThrownBy(()->reviews.decide(OWNER,MEMBER,decision("pass","REPAIR_REQUIRED",0))).isInstanceOf(IllegalStateException.class);
    }

    private TeamMembers.Profile adopt(long revision, String lesson, int sourceRevision) {
        var exp=new TeamMembers.Experience("run",lesson,new TeamMembers.ReviewSource("failed",sourceRevision));
        var settings=new TeamMembers.Settings(null,null,null,null,List.of(exp));
        return members.save(OWNER,new TeamMembers.Save(MEMBER,revision,"Checker","Review",List.of(),"",settings));
    }
    @Test void adoptionRequiresAnExactReviewedLessonAndKeepsTheFrozenMemberIntact() {
        assertThatThrownBy(()->adopt(1,"unsourced",1)).hasMessageContaining("lesson changed");
        var label=rate("failed","FAILED");
        assertThat(members.get(OWNER,MEMBER).settings().experience()).isEmpty();
        assertThatThrownBy(()->adopt(1,"different",1)).hasMessageContaining("lesson changed");
        assertThatThrownBy(()->adopt(1,label.lesson(),2)).hasMessageContaining("lesson changed");
        var updated=adopt(1,label.lesson(),1);
        assertThat(updated.revision()).isEqualTo(2);
        assertThat(members.materials(updated,List.of()).getFirst().content()).contains("Attempt: failed","Review revision: 1",label.lesson())
                .doesNotContain(label.rationale(),"private-failed");
        assertThat(members.assigned("run","step").settings().experience()).isEmpty();
        reviews.decide(OWNER,MEMBER,new MemberReviews.Decision("failed",row("failed").evidenceDigest(),1,"FAILED","Revised","Use a different check"));
        assertThat(adopt(2,label.lesson(),1).settings().experience()).isEqualTo(updated.settings().experience());
        assertThat(adopt(3,"Use a different check",2).settings().experience().getFirst().review().revision()).isEqualTo(2);
        assertThat(db.encode(new TeamMembers.Experience("run","legacy"))).doesNotContain("review");
    }

    @Test void receiptTrialUsesTheSameCasesAndRejectsAReceiptFromAnotherAttempt() {
        for(String name:List.of("false-pass","valid-pass","false-repair")){
            task(name);
            attempt(name,name,1,"COMPLETED",name.equals("false-repair")?"REPAIR_REQUIRED":"PASS");
        }
        rate("failed","FAILED");rate("pass","PASS");rate("valid-pass","PASS");
        rate("false-pass","REPAIR_REQUIRED");rate("false-repair","PASS");
        String digest="9".repeat(64);
        jdbc.update("INSERT INTO authority_owner(id,actor) VALUES('owner','owner')");
        jdbc.update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                VALUES('run','owner',1,'abc','{}',1,'owner',1)
                """);
        jdbc.update("""
                INSERT INTO execution_operation(operation_id,task_id,attempt_id,worker_id,lease_token,plan_id,
                  request_digest,tool_id,repository_ref,resource,state,started_ms,result_digest)
                VALUES('op','valid-pass','valid-pass','worker','private-valid-pass','run','request','COMMAND',
                  'repo','unit','SUCCEEDED',1,?)
                """,digest);
        var line=db.encode(Map.of("commandId","unit","checkStatus","passed","exitCode",0,"operationId","op","outputDigest",digest));
        for(String id:List.of("false-pass","valid-pass"))
            jdbc.update("INSERT INTO execution_delivery VALUES(?,?,'digest',?,1)",id,id,db.encode(Map.of("commandsRun",List.of(line))));
        var trial=reviews.trial(OWNER,MEMBER,"unit");
        assertThat(trial.baseline()).isEqualTo(new MemberReviews.Counts(2,1,1,0,0));
        assertThat(trial.proposed()).isEqualTo(new MemberReviews.Counts(2,0,2,0,0));
        assertThat(trial.missingReceipts()).isEqualTo(2);
        assertThat(trial.changes()).extracting(MemberReviews.Change::attemptId).containsExactlyInAnyOrder("pass","false-pass");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_operation",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM worker_team_review",Integer.class)).isEqualTo(5);
    }
}
