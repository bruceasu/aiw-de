package me.asu.aidev.approval.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.Map;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.application.DependencyResolver;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.jdbc.JdbcTaskDependencyRepository;
import me.asu.aidev.work.jdbc.JdbcWorkTaskRepository;
import me.asu.aidev.work.jdbc.SqliteWorkDatabaseDialect;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import me.asu.aidev.modelauth.CredentialVault;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

class TelegramAccountTest {
    @TempDir Path directory;
    private final ObjectMapper json=new ObjectMapper();

    @Test void privateAccountBindingScopesCommandsAndResultDelivery() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("telegram.db")+"?foreign_keys=on");
        Flyway.configure().dataSource(source).mixed(true).target("1").load().migrate();
        Flyway.configure().dataSource(source).mixed(true).load().migrate();
        var jdbc=new JdbcTemplate(source);
        var repo=new AuthorityRepository(jdbc);
        var boundary=new AuthorityBoundary(repo);
        var security=new WebConsoleSecurityService("operator","test-password");
        var grants=new AuthorityGrantService(repo,boundary,security,null);
        var taskRepo=new JdbcWorkTaskRepository(jdbc,source,new SqliteWorkDatabaseDialect());
        var deps=new JdbcTaskDependencyRepository(jdbc);
        var tasks=new WorkTaskService(taskRepo,deps,new DependencyResolver(taskRepo,deps));
        String token="test-token";
        String botId=AuthorityRepository.hash(token);
        var vault=new CredentialVault(java.util.Base64.getEncoder().encodeToString(new byte[32]));
        var settings=new TelegramSettings(repo,boundary,vault,"https://api.telegram.org","",true,true);
        var telegram=new TelegramAccount(repo,boundary,grants,security,tasks,settings,"https://plane.example");
        var controller=new TelegramAccountController(telegram,security,settings);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        var actor="web:operator";
        var session=new MockHttpSession();
        security.login(session);
        assertThatThrownBy(()->controller.status(session)).isInstanceOf(SecurityException.class);
        security.confirmedLogin(session);
        assertThat(controller.status(session).getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(settings.state().active()).isNull();
        tx.executeWithoutResult(s->settings.save(true,token));
        settings.load();
        assertThat(settings.state().active().id()).isEqualTo(botId);
        assertThat(jdbc.queryForObject("SELECT token_cipher FROM telegram_bot_settings",String.class)).doesNotContain(token);

        assertThatThrownBy(()->tx.execute(s->telegram.issue("web:another","browser"))).isInstanceOf(SecurityException.class);
        String code=tx.execute(s->telegram.issue(actor,session.getId()));
        var group=telegram.project(message("group","123","123","/link "+code),botId);
        assertThat(group).isEmpty();
        var link=telegram.project(message("private","123","123","/start "+code),botId);
        assertThat(link).doesNotContainValue(code);
        String message=tx.execute(s->telegram.receive(botId,1,link)).text();
        var digits=java.util.regex.Pattern.compile("[0-9]{6}").matcher(message);
        assertThat(digits.find()).isTrue();
        String otp=digits.group();
        assertThat(telegram.status(actor).linked()).isFalse();
        assertThat(tx.<Boolean>execute(s->telegram.verify(actor,"another browser",otp))).isFalse();
        assertThat(tx.<Boolean>execute(s->telegram.verify(actor,session.getId(),"wrong"))).isFalse();
        assertThat(tx.<Boolean>execute(s->telegram.verify(actor,session.getId(),otp))).isTrue();
        assertThat(tx.<Boolean>execute(s->telegram.verify(actor,session.getId(),otp))).isFalse();
        assertThat(telegram.status(actor).linked()).isTrue();
        var replay=telegram.project(message("private","456","456","/link "+code),botId);
        assertThat(tx.execute(s->telegram.receive(botId,2,replay)).text()).contains("expired");
        assertThat(telegram.project(message("private","456","456","/task private request"),botId)).isEmpty();

        var draft=telegram.project(message("private","123","123","/task Summarize the release notes."),botId);
        String preview=tx.execute(s->telegram.receive(botId,3,draft)).text();
        String draftId=preview.substring(preview.lastIndexOf("/confirm ")+9);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isZero();
        var latest=telegram.project(message("private","123","123","/confirm"),botId);
        assertThat(tx.execute(s->telegram.receive(botId,2,latest)).text()).contains("No matching active draft");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isZero();
        String receipt=tx.execute(s->telegram.receive(botId,4,latest)).text();
        var confirm=telegram.project(message("private","123","123","/confirm "+draftId),botId);
        assertThat(tx.execute(s->telegram.receive(botId,5,confirm)).text()).isEqualTo(receipt);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isOne();
        String id=jdbc.queryForObject("SELECT id FROM work_task WHERE subject_id=?",String.class,actor);
        assertThat(receipt).contains("https://plane.example/ui/tasks?task="+id);

        jdbc.update("UPDATE work_task SET state='COMPLETED' WHERE id=?",id);
        var completed=taskRepo.find(new TaskId(id)).orElseThrow();
        telegram.enqueue(completed,"attempt-1","Release notes ready");
        telegram.enqueue(completed,"attempt-1","Duplicate event");
        var notice=tx.execute(s->telegram.nextNotice(botId));
        assertThat(notice.chat()).isEqualTo("123");
        assertThat(notice.text()).contains("Task completed","Release notes ready");
        telegram.finishNotice(botId,notice.attemptId(),"DELIVERED");
        assertThat(tx.<TelegramAccount.Notice>execute(s->telegram.nextNotice(botId))).isNull();

        telegram.enqueue(completed,"attempt-2","Will be skipped");
        tx.executeWithoutResult(s->telegram.unlink(actor));
        assertThat(telegram.status(actor).linked()).isFalse();
        assertThat(tx.<TelegramAccount.Reply>execute(s->telegram.receive(botId,6,confirm))).isNull();
        assertThat(tx.<TelegramAccount.Notice>execute(s->telegram.nextNotice(botId))).isNull();
    }

    private JsonNode message(String type,String chat,String user,String text) {
        return json.valueToTree(Map.of("message",Map.of("chat",Map.of("type",type,"id",chat),"from",Map.of("id",user),"text",text)));
    }
}
