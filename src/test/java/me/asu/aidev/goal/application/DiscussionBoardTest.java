package me.asu.aidev.goal.application;

import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection.Assessment;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.goal.domain.GoalData.Content;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.software.SecretaryWishWorkspace;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscussionBoardTest {
    @TempDir Path temp;

    @Test void managerChatSavesAgreementAsksThenAssignsOnlyOnce() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("chat.db"));
        var jdbc=new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        var goals=new GoalRepository(jdbc);
        var boundary=mock(AuthorityBoundary.class);
        var board=new DiscussionBoard(new AuthorityRepository(jdbc),boundary);
        var manager=mock(ManagerProfileSelection.class);
        var workflows=mock(WorkflowRuns.class);
        var projects=new SecretaryWishWorkspace(new AuthorityRepository(jdbc),"","","","[]");
        var chat=new GoalManagerChat(goals,board,new GoalManagerAdvice(goals,board),manager,
                projects,workflows,new TransactionTemplate(new DataSourceTransactionManager(source)),boundary,new GoalAttachments(goals));
        var draft=goals.create("alice");
        draft=goals.save(draft,"Report",new Content("Write a report","","openai",java.util.List.of(),java.util.List.of()),false,false);
        String id=draft.id();
        String goal="Write a monthly report for the finance team";
        when(manager.discussWish(eq("alice"),eq(id),eq("en"),anyMap())).thenReturn(
                new Assessment("ask","NEEDS_CLARIFICATION","Who is the audience?","Write a monthly report"),
                new Assessment("ready","TASK","Prepare the report",goal));
        var first=chat.send(id,"alice",new GoalManagerChat.Send(draft.revision(),"Make it monthly","en",null));
        assertThat(first.executionId()).isNull();
        var clarified=goals.get(id,"alice");
        assertThat(clarified.content().body()).isEqualTo("Write a monthly report");
        assertThat(board.wishQuestion(clarified).question()).isEqualTo(first.reply());
        byte[] jpeg={(byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xe0};
        var hash=GoalAttachments.hash(jpeg);
        var image=new GoalImages.Image(hash,"image/jpeg",hash,java.util.Base64.getEncoder().encodeToString(jpeg));
        var images=java.util.List.of(image);
        when(manager.discussWish(eq("alice"),eq(id),eq("en"),anyMap(),eq(images)))
                .thenReturn(new Assessment("ready","TASK","Prepare the report",goal));
        var change=new GoalManagerChat.DirectoryChange(clarified.revision(),null,temp.toString());
        assertThatThrownBy(()->chat.changeDirectory(id,"bob",change)).isInstanceOf(SecurityException.class);
        var authorized=chat.changeDirectory(id,"alice",change);
        var projectId=authorized.project().id();
        assertThat(chat.read(clarified).directoryGrant()).isEqualTo(authorized.directoryGrant());
        var reply=new GoalManagerChat.Send(clarified.revision(),"The finance team","en",projectId,java.util.List.of(),images);
        var run=new WorkflowRuns.Run();
        run.id="employee-run";
        when(workflows.simpleWithImages(eq("ready"),contains(goal),eq(authorized.directoryGrant().directory()),isNull(),eq(WorkflowRuns.Assignment.AUTO),
                anyList(),anyList(),eq(true),eq(java.util.List.of()),eq(false),isNull(),eq(java.util.List.of()),isNull(),anyList(),eq(images)))
                .thenThrow(new IllegalStateException("Dispatch unavailable")).thenReturn(run);
        assertThatThrownBy(()->chat.send(id,"alice",reply)).hasMessage("Dispatch unavailable");
        assertThat(goals.get(id,"alice").revision()).isEqualTo(clarified.revision());
        assertThat(board.wishQuestion(clarified).answer()).isNull();
        var assigned=chat.send(id,"alice",reply);
        assertThat(assigned.executionId()).isEqualTo(run.id);
        assertThat(assigned.imageIds()).hasSize(1);
        assertThat(new GoalAttachments(goals).bytes(id,assigned.imageIds().getFirst(),"alice")).containsExactly(jpeg);
        assertThat(chat.send(id,"alice",reply)).isEqualTo(assigned);
        var saved=goals.get(id,"alice");
        assertThat(saved.content().body()).isEqualTo(goal);
        assertThat(board.wishQuestion(clarified).answer()).isEqualTo(reply.message());
        assertThat(chat.read(saved).turns()).containsExactly(first,assigned);
        assertThatThrownBy(()->chat.send(id,"bob",reply)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->chat.send(id,"alice",new GoalManagerChat.Send(saved.revision(),"Again","en",null)))
                .isInstanceOf(IllegalStateException.class);
        verify(manager,times(1)).discussWish(eq("alice"),eq(id),eq("en"),anyMap());
        verify(manager,times(2)).discussWish(eq("alice"),eq(id),eq("en"),anyMap(),eq(images));
    }

    @Test void wishDirectoryChangesAreScopedAndAnOldRequestCannotRestoreARevokedGrant() throws Exception {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("directories.db"));
        var jdbc=new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        jdbc.update("INSERT INTO goal_draft VALUES('one','alice','First',0,0,FALSE,'{}',0),('two','alice','Second',0,0,FALSE,'{}',0)");
        var projects=new SecretaryWishWorkspace(new AuthorityRepository(jdbc),"alice",temp.toString(),"Default","[\"check\"]");
        var first=java.nio.file.Files.createDirectory(temp.resolve("first"));
        var second=java.nio.file.Files.createDirectory(temp.resolve("second"));
        var unchanged=projects.forOperator("alice",null);
        assertThat(unchanged.commands()).hasSize(1);
        projects.changeDirectory("one","alice",null,first.toString());
        projects.changeDirectory("two","alice",null,second.toString());
        var original=projects.grant("one","alice");
        assertThat(projects.grant("one","bob")).isNull();
        assertThat(projects.forOperator("alice",original).commands()).isEmpty();
        projects.changeDirectory("one","alice",original.id(),second.toString());
        var replacement=projects.grant("one","alice");
        assertThat(replacement.id()).isNotEqualTo(original.id());
        assertThatThrownBy(()->projects.changeDirectory("one","alice",original.id(),null)).isInstanceOf(IllegalStateException.class);
        projects.changeDirectory("one","alice",replacement.id(),null);
        assertThatThrownBy(()->projects.changeDirectory("one","alice",null,first.toString())).isInstanceOf(IllegalStateException.class);
        assertThat(projects.forOperator("alice",projects.grant("one","alice")).project()).isEqualTo(unchanged.project());
        assertThat(projects.grant("two","alice").directory()).isEqualTo(second.toRealPath().toString());
        assertThatThrownBy(()->projects.changeDirectory("one","alice",null,"relative")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->projects.changeDirectory("one","alice",null,temp.getRoot().toString())).isInstanceOf(IllegalStateException.class);
    }

    @Test void wishAdviceHistoryPersistsAcrossWishRevisionsAndDiscussionDeletion() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("history.db"));
        var jdbc=new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        var goals=new GoalRepository(jdbc);
        var repository=new AuthorityRepository(jdbc);
        var board=new DiscussionBoard(repository,new AuthorityBoundary(repository));
        var wish=goals.create("web:alice");
        var topic=board.create(wish.actor(),"Refunds","Clarify the refund policy");
        jdbc.update("UPDATE discussion_thread SET wish_id=? WHERE id=?",wish.id(),topic.id());
        jdbc.update("INSERT INTO discussion_post(thread_id,id,author_role,body,created_ms) VALUES(?, 'manager-12','MANAGER','Which orders qualify?',10)",topic.id());
        jdbc.update("INSERT INTO discussion_post(thread_id,id,author_role,body,created_ms) VALUES(?, 'manager-13-0123456789abcdef','MANAGER','What is the deadline?',20)",topic.id());
        jdbc.update("""
                INSERT INTO goal_manager_advice(id, goal_id, source_revision, kind, advice, created_ms)
                VALUES (?, ?, 12, 'NEEDS_CLARIFICATION', 'Which orders qualify?', 10),
                       (?, ?, 13, 'NEEDS_CLARIFICATION', 'What is the deadline?', 20)
                """, "legacy-"+topic.id()+"-manager-12", wish.id(),
                "legacy-"+topic.id()+"-manager-13-0123456789abcdef", wish.id());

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
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        var jdbc=new JdbcTemplate(source);
        jdbc.update("INSERT INTO authority_owner VALUES('alice','web:alice'),('bob','web:bob')");
        var repository=new AuthorityRepository(jdbc);
        var boundary=new AuthorityBoundary(repository);
        jdbc.update("""
                INSERT INTO authority_identity(owner_id, worker_id, identity_kind, approval_state,
                    enabled_boot, key_hash, generation, changed_by, changed_ms, read_scope)
                VALUES ('alice', 'assistant', 'AGENT', 'APPROVED', ?, 'fixture', 1, 'test', 0, '[]'),
                       ('bob', 'other', 'AGENT', 'APPROVED', ?, 'fixture', 1, 'test', 0, '[]')
                """, boundary.boot(), boundary.boot());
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
        jdbc.update("INSERT INTO discussion_post(thread_id,id,author_role,body,created_ms) VALUES(?, 'manager-2','MANAGER','What is the refund period?',?)",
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
        String png="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=";
        var images=java.util.List.of(new GoalImages.Image("policy","image/png",
                GoalAttachments.hash(java.util.Base64.getDecoder().decode(png)),png));
        board.secretaryReply(secretary,topic.id(),delegation,request,"Thirty days",images);
        board.secretaryReply(secretary,topic.id(),delegation,request,"Thirty days",images);
        assertThatThrownBy(()->board.secretaryReply(secretary,topic.id(),delegation,request,"Thirty days"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->board.secretaryReply(secretary,topic.id(),delegation,request,"Sixty days"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(board.detail("web:alice",topic.id()).posts()).extracting(DiscussionBoard.Post::role)
                .containsExactlyInAnyOrder("USER","MANAGER","SECRETARY");
        var post=board.detail("web:alice",topic.id()).posts().stream().filter(p->p.role().equals("SECRETARY")).findFirst().orElseThrow();
        assertThat(post.imageCount()).isOne();
        assertThat(board.secretaryPostImages(secretary,topic.id(),post.id())).isEqualTo(images);
        assertThatThrownBy(()->board.secretaryPostImages(outsider,topic.id(),post.id())).isInstanceOf(NoSuchElementException.class);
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
