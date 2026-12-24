package me.asu.aidev.webconsole.application;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.fleet.application.FleetDashboardService;
import me.asu.aidev.fleet.domain.FleetDashboard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerWorkViewTest {
    @TempDir Path temp;

    @Test void retainedExpiredLeaseShowsInterruptedWithoutChangingExecutionRecords() {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("fleet.db"));
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        var db=new JdbcTemplate(source);
        long now=System.currentTimeMillis();
        db.update("INSERT INTO worker(id,runtime_type,capabilities,max_concurrency,active_leases,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms) VALUES('worker','python','',2,2,'ACTIVE',0,?,?)",now,now);
        task(db,"expired",now-60_000);
        task(db,"current",now+600_000);
        var worker=new FleetDashboard.WorkerSummary("worker","python","ACTIVE",Set.of(),2,2,0,Instant.ofEpochMilli(now));
        var fleet=mock(FleetDashboardService.class);
        var dashboard=new FleetDashboard(Instant.now(),
                new FleetDashboard.WorkerFleet(1,1,0,0,2,2,2,0,Map.of(),List.of(worker)),null,
                new FleetDashboard.Backlog(2,0,0,0,2,0,0,0,0,0,0,Map.of(),Map.of(),List.of()),null);
        when(fleet.dashboard(100)).thenReturn(dashboard);
        var work=new WorkerWorkView(new AuthorityRepository(db),fleet).read("operator").members().getFirst().work();

        assertThat(work).hasSize(2);
        assertThat(work.stream().filter(row->"expired".equals(row.get("task_id"))).findFirst().orElseThrow())
                .containsEntry("display_state","INTERRUPTED").containsEntry("attempt_state","RUNNING");
        assertThat(work.stream().filter(row->"current".equals(row.get("task_id"))).findFirst().orElseThrow())
                .doesNotContainKey("display_state");
        assertThat(db.queryForObject("SELECT state FROM work_task WHERE id='expired'",String.class)).isEqualTo("RUNNING");
        assertThat(db.queryForObject("SELECT active_leases FROM worker WHERE id='worker'",Integer.class)).isEqualTo(2);
    }

    private void task(JdbcTemplate db,String task,long expiry) {
        db.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,attempt_no,current_worker_id,
                  lease_token,lease_acquired_at_epoch_ms,lease_expires_at_epoch_ms,lease_heartbeat_at_epoch_ms,
                  created_at_epoch_ms,updated_at_epoch_ms)
                VALUES (?,'task','RUNNING','user-task','operator',1,1,'worker',?,0,?,0,0,0)
                """,task,"lease-"+task,expiry);
        db.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES (?,?,1,'worker',?,'RUNNING',0)
                ""","attempt-"+task,task,"lease-"+task);
    }
}
