package me.asu.aidev.clientwork;

import java.util.Map;
import me.asu.aidev.authority.AuthorityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.*;

class ClientWorkTest {
    @TempDir java.nio.file.Path directory;

    @Test void commissionCanLinkOwnedTaskAndKeepDeliveryPaymentAndSupportTogether() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("client-work.db")+"?foreign_keys=on");
        var flyway=Flyway.configure().dataSource(source).mixed(true).load();
        flyway.migrate();
        var jdbc=new JdbcTemplate(source);
        var client=new ClientWork(new AuthorityRepository(jdbc));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        var terms=new ClientWork.Terms("Customer A","One brief with cited evidence","2027-01-05","UTC");
        var followUp=new ClientWork.FollowUp("Check delivery",null,"UTC");
        var record=tx.execute(s->client.create("web:a",new ClientWork.Create("Weekly brief",terms,followUp)));
        String id=record.id();
        assertThat(client.list("web:a",false,0).items()).extracting(ClientWork.Item::id).containsExactly(id);
        assertThat(client.list("web:b",false,0).items()).isEmpty();
        assertThatThrownBy(()->client.read("web:b",id)).isInstanceOf(ResponseStatusException.class);

        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,attempt_no,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('owned','EXTERNAL_WORK','COMPLETED','user-task','web:a',1,1,1,1),
                      ('private','EXTERNAL_WORK','READY','user-task','web:b',1,0,1,1)
                """);
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('test-worker','local',1,'ACTIVE',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,completion_summary,completion_verdict)
                VALUES('attempt','owned',1,'test-worker','lease','COMPLETED',1,'Three verified items','PASS')
                """);
        assertThatThrownBy(()->tx.execute(s->client.link("web:a",id,new ClientWork.Link("private",null))))
                .isInstanceOf(IllegalArgumentException.class);
        tx.execute(s->client.link("web:a",id,new ClientWork.Link("owned",null)));
        assertThatThrownBy(()->tx.execute(s->client.link("web:a",id,new ClientWork.Link("",null))))
                .isInstanceOf(IllegalStateException.class);
        tx.execute(s->client.decide("web:a",id,new ClientWork.Decision(1L,"CONFIRM",1L,"Customer confirmed")));
        String digest=client.delivery("web:a",id).source().digest();
        tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,0,"REVIEW",null,Map.of("artifact","report.md","result","PASS","reference","Internal check"),digest)));
        tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,1,"SENT",1,Map.of("occurredAt","2026-01-01T01:00:00Z","reference","Sent #1"),digest)));
        tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,2,"REPLY",1,Map.of("occurredAt","2026-01-01T02:00:00Z","reference","Reply #1","result","ACCEPTED"),null)));
        tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,3,"DUE",null,Map.of("amount","100","currency","HKD","reference","Invoice #1"),null)));
        tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,4,"RECEIPT",null,Map.of("amount","40","currency","HKD","reference","Receipt #1",
                        "occurredAt","2026-01-02T01:00:00Z","result","VERIFIED"),null)));
        var delivery=tx.execute(s->client.recordDelivery("web:a",id,
                new ClientDelivery.Add(2L,5,"SUPPORT",1,Map.of("feedback","Clarification","owner","Operator",
                        "nextStep","Reply to customer","scope","AGREED"),null)));
        assertThat(delivery.business().taskId()).isEqualTo("owned");
        assertThat(delivery.quality().getFirst().currentReplyId()).isEqualTo(3);
        assertThat(delivery.balance().remaining()).isEqualTo("60");
        assertThat(delivery.entries().getLast().kind()).isEqualTo("SUPPORT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goal_draft",Integer.class)).isZero();
    }
}
