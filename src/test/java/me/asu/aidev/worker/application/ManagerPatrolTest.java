package me.asu.aidev.worker.application;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.skills.SkillFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

class ManagerPatrolTest {
    static final String MEMBER="member-00000000-0000-0000-0000-000000000001";
    static final String OWNER="owner", SKILL="aiw-project-read", PASS="PASS", REPAIR="REPAIR_REQUIRED";
    final SingleConnectionDataSource data=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
    final JdbcTemplate jdbc=new JdbcTemplate(data);
    final AuthorityRepository db=new AuthorityRepository(jdbc);
    final AuthorityBoundary boundary=new AuthorityBoundary(db);
    final SkillFiles skills=new SkillFiles(db);
    final TeamMembers members=new TeamMembers(db,boundary,skills);
    final MemberReviews reviews=new MemberReviews(db,boundary,members);
    final ManagerPatrol patrol=new ManagerPatrol(db,boundary,members,reviews,skills);
    final TransactionTemplate transaction=new TransactionTemplate(new DataSourceTransactionManager(data));
    TeamMembers.Profile employee;

    @BeforeEach void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(data);
        jdbc.execute("PRAGMA foreign_keys=ON");
        jdbc.update("INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms) VALUES('worker','python',1,'ACTIVE',1,1,1)");
        employee=members.save(OWNER,new TeamMembers.Save(MEMBER,0,"Checker","Review",List.of(SKILL),"Private profile notes",null));
    }
    @AfterEach void close(){data.destroy();}

    void task(String id,String definition,String node,String instruction) {
        String content = "weekly".equals(definition) && "step".equals(node)
                ? "Cite a receipt\n" + instruction : definition + "\n" + node + "\n" + instruction;
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,instruction,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES(?,'EXTERNAL_WORK','COMPLETED','user-task',?,?,1,1,1)
                """,id,OWNER,content);
        members.assignDirect(id,OWNER,employee);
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
    @Test void countsDistinctTasksWithTheSameInstructions() {
        report("one",PASS,REPAIR);
        attempt("one","retry",2,PASS,null);
        rate("retry",REPAIR,0);
        task("different","weekly","step","Review something else");
        attempt("different","different",1,PASS,null);
        rate("different",REPAIR,0);
        assertThat(patrol.page(OWNER,0).items()).isEmpty();

        report("two",PASS,REPAIR);
        var issue=patrol.page(OWNER,0).items().getFirst();
        assertThat(issue.kind()).isEqualTo("FALSE_PASS");
        assertThat(issue.taskCount()).isEqualTo(2);
        assertThat(issue.sources()).extracting(ManagerPatrol.Source::taskId).containsExactlyInAnyOrder("one","two");
        assertThat(patrol.page("somebody-else",0).items()).isEmpty();

        rate("two",PASS,1);
        assertThat(patrol.page(OWNER,0).items()).isEmpty();
        assertThatThrownBy(()->patrol.detail(OWNER,MEMBER,issue.id(),null)).isInstanceOf(IllegalStateException.class);
    }

    @Test void adoptionOnlyCreatesAReviewedSkillVersion() {
        report("one",PASS,REPAIR);
        report("two",PASS,REPAIR);
        var issue=patrol.page(OWNER,0).items().getFirst();
        var detail=patrol.detail(OWNER,MEMBER,issue.id(),SKILL);
        var draft=detail.draft();
        assertThat(draft.candidate()).contains("Check evidence before reporting a pass");
        var input=new ManagerPatrol.Adopt(draft.ref(),draft.memberRevision(),draft.baseVersion(),
                draft.baseDigest(),draft.candidate());
        var receipt=transaction.execute(s->patrol.adopt(OWNER,MEMBER,issue.id(),input));
        assertThat(receipt.version()).isEqualTo(draft.baseVersion()+1);
        assertThat(members.currentSkill(OWNER,MEMBER,SKILL).content()).isEqualTo(draft.candidate().strip());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authority_audit WHERE event='MEMBER_IMPROVEMENT_ADOPTED'",Integer.class)).isOne();
        assertThatThrownBy(()->transaction.execute(s->patrol.adopt(OWNER,MEMBER,issue.id(),input)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void recurringRuntimeFailuresDoNotOfferASkillChange() {
        for(String id:List.of("one","two")) {
            task(id,"weekly","step","Review the report");
            attempt(id,id,1,null,"RUNTIME_LOST");
        }
        var issue=patrol.page(OWNER,0).items().getFirst();
        assertThat(issue.kind()).isEqualTo("EXECUTION_FAILURE");
        assertThat(patrol.detail(OWNER,MEMBER,issue.id(),null).draft()).isNull();
    }
}
