package me.asu.aidev.goal.application;

import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection.Assessment;
import me.asu.aidev.goal.jdbc.GoalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.*;

class DiscussionBoardTest {
    @TempDir Path temp;

    @Test void wishAdviceHistoryBackfillsDiscussionPostsAndPersistsAcrossWishRevisions() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("history.db"));
        var jdbc=new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE goal_draft(id TEXT PRIMARY KEY,actor TEXT,title TEXT,revision BIGINT,epoch BIGINT,
                    deleted BOOLEAN,payload TEXT,updated_at BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE authority_audit(id TEXT PRIMARY KEY,target_key TEXT,grant_id TEXT,request_id TEXT,
                    actor TEXT,event TEXT,detail TEXT,created_ms BIGINT)
                """);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V6__discussion_board.sql"),
                new ClassPathResource("db/migration/V7__discussion_clarifications.sql")).execute(source);
        var goals=new GoalRepository(jdbc);
        var repository=new AuthorityRepository(jdbc);
        var board=new DiscussionBoard(repository,new AuthorityBoundary(repository));
        var wish=goals.create("web:alice");
        var topic=board.create(wish.actor(),"Refunds","Clarify the refund policy");
        jdbc.update("UPDATE discussion_thread SET wish_id=? WHERE id=?",wish.id(),topic.id());
        jdbc.update("INSERT INTO discussion_post VALUES(?, 'manager-12','MANAGER','Which orders qualify?',10)",topic.id());
        jdbc.update("INSERT INTO discussion_post VALUES(?, 'manager-13-0123456789abcdef','MANAGER','What is the deadline?',20)",topic.id());
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V8__goal_manager_advice_history.sql")).execute(source);

        var history=new GoalManagerAdvice(goals,board);
        var target="GOAL:"+wish.id();
        jdbc.update("INSERT INTO authority_audit VALUES('audit-1',?,NULL,'request-1',?,'MANAGER_ADVICE_RECORDED','wish NEEDS_CLARIFICATION',9)",target,wish.actor());
        jdbc.update("INSERT INTO authority_audit VALUES('audit-2',?,NULL,'request-2',?,'MANAGER_ADVICE_RECORDED','wish NEEDS_CLARIFICATION',19)",target,wish.actor());
        assertThat(history.history(wish.actor(),wish.id(),0).items())
                .extracting(GoalManagerAdvice.Entry::sourceRevision).containsExactly(13L,12L);
        jdbc.update("INSERT INTO authority_audit VALUES('audit-3',?,NULL,'request-3',?,'MANAGER_ADVICE_RECORDED','wish WORKFLOW',30)",target,wish.actor());
        jdbc.update("INSERT INTO authority_audit VALUES('audit-4',?,NULL,'request-4',?,'MANAGER_ADVICE_FAILED','No response',31)",target,wish.actor());
        var updated=goals.save(wish,"Refunds",wish.content(),false,false);
        String liveRequest=UUID.randomUUID().toString();
        repository.audit(target,null,liveRequest,wish.actor(),"MANAGER_ADVICE_RECORDED","wish WORKFLOW");
        history.record(updated,new Assessment(liveRequest,"WORKFLOW","Draft a refund workflow",null),"");
        board.delete(wish.actor(),topic.id());
        var entries=history.history(wish.actor(),wish.id(),0).items();
        assertThat(entries).extracting(GoalManagerAdvice.Entry::advice)
                .containsExactly("Draft a refund workflow",null,"What is the deadline?","Which orders qualify?");
        assertThat(entries.getFirst().sourceRevision()).isEqualTo(updated.revision());
        assertThat(entries.get(1).kind()).isEqualTo("WORKFLOW");
        assertThat(entries.get(1).sourceRevision()).isNull();
        assertThatThrownBy(()->history.history("web:bob",wish.id(),0)).isInstanceOf(SecurityException.class);
    }

    @Test void secretaryReadsOwnerTopicsAndCanAnswerOnlyAnActiveClarificationDelegation() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("discussion.db"));
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V6__discussion_board.sql"),
                new ClassPathResource("db/migration/V7__discussion_clarifications.sql")).execute(source);
        var jdbc=new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE authority_owner(id TEXT,actor TEXT)");
        jdbc.execute("CREATE TABLE authority_identity(owner_id TEXT,worker_id TEXT,identity_kind TEXT,approval_state TEXT,enabled_boot TEXT)");
        jdbc.update("INSERT INTO authority_owner VALUES('alice','web:alice'),('bob','web:bob')");
        var repository=new AuthorityRepository(jdbc);
        var boundary=new AuthorityBoundary(repository);
        jdbc.update("INSERT INTO authority_identity VALUES('alice','assistant','AGENT','APPROVED',?),('bob','other','AGENT','APPROVED',?)",
                boundary.boot(),boundary.boot());
        var board=new DiscussionBoard(repository,boundary);
        var secretary=new AuthorityBoundary.Principal("alice","assistant",1,true);
        var outsider=new AuthorityBoundary.Principal("bob","other",1,true);
        var topic=board.create("web:alice","Documents","Check the refund policy");
        assertThat(board.search("web:alice","refund","",0)).extracting(DiscussionBoard.Topic::id).containsExactly(topic.id());
        assertThat(board.search("web:bob","refund","",0)).isEmpty();
        assertThat(board.secretaryBrowse(secretary,"refund",0)).extracting(DiscussionBoard.Topic::id).containsExactly(topic.id());
        assertThat(board.secretaryDetail(secretary,topic.id()).topic().title()).isEqualTo("Documents");
        assertThat(board.secretaryTopics(secretary)).isEmpty();
        assertThatThrownBy(()->board.secretaryDetail(outsider,topic.id())).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(()->board.delegate("web:alice",topic.id(),"manager-2")).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE discussion_thread SET wish_id='wish' WHERE id=?",topic.id());
        jdbc.update("INSERT INTO discussion_post VALUES(?, 'manager-2','MANAGER','What is the refund period?',?)",
                topic.id(),System.currentTimeMillis());
        jdbc.update("INSERT INTO discussion_clarification(thread_id,question_id) VALUES(?,'manager-2')",topic.id());
        board.delegate("web:alice",topic.id(),"manager-2");
        var withdrawn=UUID.fromString(board.secretaryTopics(secretary).getFirst().delegationId());
        board.withdraw("web:alice",topic.id(),"manager-2");
        assertThat(board.secretaryTopics(secretary)).isEmpty();
        board.delegate("web:alice",topic.id(),"manager-2");
        var pending=board.secretaryTopics(secretary).getFirst();
        assertThat(pending.question()).isEqualTo("What is the refund period?");
        var delegation=UUID.fromString(pending.delegationId());
        var request=UUID.randomUUID();
        assertThatThrownBy(()->board.secretaryReply(secretary,topic.id(),withdrawn,request,"Stale answer"))
                .isInstanceOf(NoSuchElementException.class);
        board.secretaryReply(secretary,topic.id(),delegation,request,"Thirty days");
        board.secretaryReply(secretary,topic.id(),delegation,request,"Thirty days");
        assertThatThrownBy(()->board.secretaryReply(secretary,topic.id(),delegation,request,"Sixty days"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(board.detail("web:alice",topic.id()).posts()).extracting(DiscussionBoard.Post::role)
                .containsExactlyInAnyOrder("USER","MANAGER","SECRETARY");
        assertThat(board.answers("web:alice","wish")).contains("What is the refund period?","Thirty days");
        assertThat(board.secretaryTopics(secretary)).isEmpty();
        board.close("web:alice",topic.id());
        assertThatThrownBy(()->board.reply("web:alice",topic.id(),"Late reply")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->board.delete("web:bob",topic.id())).isInstanceOf(NoSuchElementException.class);
        assertThat(board.detail("web:alice",topic.id()).posts()).hasSize(3);

        board.delete("web:alice",topic.id());
        assertThat(board.search("web:alice","refund","wish",0)).isEmpty();
        assertThatThrownBy(()->board.secretaryDetail(secretary,topic.id())).isInstanceOf(NoSuchElementException.class);
        assertThat(board.answers("web:alice","wish")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM discussion_post",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM discussion_clarification",Long.class)).isZero();
    }
}
