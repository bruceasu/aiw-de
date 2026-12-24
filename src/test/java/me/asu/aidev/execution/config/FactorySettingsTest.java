package me.asu.aidev.execution.config;

import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.work.domain.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FactorySettingsTest {
    @TempDir Path temp;

    @Test void savesOnlyOneManagerConfigurationAndRejectsStaleWrites() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("catalog.db")));
        var dataSource=jdbc.getDataSource();
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V1__initial_schema.sql")).execute(dataSource);
        var repository=new AuthorityRepository(jdbc);
        var factory=new AgentFactorySettings(repository,mock(AuthorityBoundary.class),mock(AuthorityGrantService.class));
        assertThat(factory.managerRuntime().settings()).isNull();
        var settings=new AgentFactorySettings.Settings("codex-app-server","manager-new","medium",false,"python","","");
        var saved=factory.saveManagerRuntime(new AgentFactorySettings.ManagerRuntimeChange("initial",settings));
        assertThat(saved.version()).isEqualTo(1);
        assertThat(factory.managerRuntime()).isEqualTo(saved);
        var next=new AgentFactorySettings.Settings("codex-app-server","manager-next","high",false,"python","","");
        var changed=factory.saveManagerRuntime(new AgentFactorySettings.ManagerRuntimeChange(saved.revision(),next));
        assertThat(changed.version()).isEqualTo(2);
        assertThat(factory.managerRuntime()).isEqualTo(changed);
        assertThatThrownBy(()->factory.saveManagerRuntime(new AgentFactorySettings.ManagerRuntimeChange(saved.revision(),settings)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_config WHERE config_key='manager-runtime'",Integer.class)).isEqualTo(1);
    }

    @Test void anotherTaskMayUseTheSameOrNestedWorkingDirectory() throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("workspaces.db")));
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V1__initial_schema.sql")).execute(jdbc.getDataSource());
        Path root=Files.createDirectory(temp.resolve("root")).toRealPath();
        Path nested=Files.createDirectory(root.resolve("nested")).toRealPath();
        var locations=new me.asu.aidev.execution.application.ExecutionLocations(jdbc,temp.toString());
        var running=writer("running",TaskState.RUNNING);
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('worker','test',2,'ACTIVE',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,skill_ref,priority,created_at_epoch_ms,
                    updated_at_epoch_ms,current_worker_id,lease_token,lease_acquired_at_epoch_ms,
                    lease_expires_at_epoch_ms,lease_heartbeat_at_epoch_ms)
                VALUES(?,'EXTERNAL_WORK','RUNNING','user-task','web:admin','workspace-work',0,1,1,'worker','lease',1,?,1)
                """,running.id().value(),System.currentTimeMillis()+60_000);
        locations.allocate("task:running",root.toString());
        locations.allocate("task:same",root.toString());
        locations.allocate("task:nested",nested.toString());
        locations.allocate("task:missing",root.resolve("missing").toString());

        assertThat(locations.validTaskDirectory(writer("same",TaskState.READY))).isTrue();
        assertThat(locations.validTaskDirectory(writer("nested",TaskState.READY))).isTrue();
        assertThat(locations.validTaskDirectory(writer("missing",TaskState.READY))).isFalse();
    }

    private WorkTask writer(String id,TaskState state) {
        return new WorkTask(new TaskId(id),TaskType.EXTERNAL_WORK,state,"user-task","web:admin",
                Set.of(),"workspace-work","Edit project",null,null,new TaskPriority(0),0,Instant.EPOCH,Instant.EPOCH);
    }
}
