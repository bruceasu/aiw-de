package me.asu.aidev.execution.guard;

import java.nio.file.Path;
import java.util.*;
import me.asu.aidev.authority.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static me.asu.aidev.execution.guard.GuardContract.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ToolApprovalsTest {
    @TempDir Path temp;
    JdbcTemplate jdbc;ToolApprovals approvals;ExecutionGuard guard;TransactionTemplate transaction;
    final String hash="a".repeat(64),workspace="b".repeat(64),version="c".repeat(64);
    final Lease lease=new Lease("worker","attempt","lease");
    Begin operation;ToolApprovals.Binding binding;ToolApprovals.Consume consume;
    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("approval.db")+"?foreign_keys=on");
        jdbc=new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(ds);
        jdbc.update("INSERT INTO authority_owner VALUES('owner','web:admin')");
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('worker','fixture',1,'ACTIVE',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('task','EXTERNAL_WORK','RUNNING','user-task','web:admin',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES('attempt','task',1,'worker','lease','RUNNING',1)
                """);
        jdbc.update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                VALUES('plan','owner',1,?,'{}',?,'web:admin',1)
                """,hash,System.currentTimeMillis()+60000);
        jdbc.update("""
                INSERT INTO execution_context(task_id,plan_id,config_digest,input_json,input_digest)
                VALUES('task','plan',?,'{}',?)
                """,hash,hash);
        var repo=new AuthorityRepository(jdbc);var boundary=new AuthorityBoundary(repo);guard=mock(ExecutionGuard.class);
        var yields=mock(ExecutionYieldService.class);
        approvals=new ToolApprovals(repo,boundary,guard,yields,mock(me.asu.aidev.work.port.WorkTaskRepository.class));transaction=new TransactionTemplate(new DataSourceTransactionManager(ds));
        operation=new Begin(PROTOCOL,"instance",lease,"operation",Tool.WRITE,"repo","file.txt",hash,1);
        binding=new ToolApprovals.Binding(ToolApprovals.PROTOCOL,"approval",operation,ToolApprovals.Action.DELETE_FILE,workspace,version,System.currentTimeMillis()+60000,false,
                null,new FrozenRef("tool-approval","approval","a".repeat(40),"d".repeat(64)));
        var policy=new HashMap<String,Object>();policy.put("owner_id","owner");policy.put("digest",hash);policy.put("revoked",false);
        when(guard.policyRow("plan")).thenReturn(policy);when(guard.contextRow("task")).thenReturn(Map.of("plan_id","plan"));
        String json=repo.encode(binding),digest=AuthorityRepository.hash(json);
        jdbc.update("""
            INSERT INTO execution_tool_approval(id,task_id,plan_id,owner_id,attempt_id,operation_id,binding_json,binding_digest,
            request_digest,policy_digest,state,expires_ms,created_ms) VALUES('approval','task','plan','owner','attempt','operation',?,?,?, ?,'APPROVED',?,?)
            """,json,digest,hash,hash,binding.expiresAt(),System.currentTimeMillis());
        consume=new ToolApprovals.Consume("approval",digest,operation,ToolApprovals.Action.DELETE_FILE,workspace,version);
        when(guard.begin("task",operation)).thenReturn(new ExecutionGuard.Receipt(PROTOCOL,"operation","STARTED",true,"AUTHORIZED_START"));
        when(guard.query("task",lease,"operation")).thenReturn(new ExecutionGuard.Receipt(PROTOCOL,"operation","STARTED",false,"QUERY_ONLY"));
    }
    ExecutionGuard.Receipt consume(ToolApprovals.Consume input) {return transaction.execute(status->approvals.consume("task",input));}
    String state() {return jdbc.queryForObject("SELECT state FROM execution_tool_approval",String.class);}
    @Test void duplicateConsumptionOnlyQueriesOriginalOutcome() {
        assertThat(consume(consume).execute()).isTrue();assertThat(consume(consume).execute()).isFalse();
        verify(guard,times(1)).begin("task",operation);verify(guard).requireApprovalScope("task",operation);
        assertThat(state()).isEqualTo("CONSUMED");
    }
    @Test void targetVersionChangesCannotStartAnOperation() {
        var changed=new ToolApprovals.Consume("approval",consume.bindingDigest(),operation,consume.action(),workspace,"d".repeat(64));
        assertThatThrownBy(()->consume(changed)).isInstanceOf(SecurityException.class);
        verify(guard,never()).begin(anyString(),any());assertThat(state()).isEqualTo("APPROVED");
    }
    @Test void failedStartRollsBackConsumption() {
        when(guard.begin("task",operation)).thenThrow(new IllegalStateException("changed"));
        assertThatThrownBy(()->consume(consume)).isInstanceOf(IllegalStateException.class);
        assertThat(state()).isEqualTo("APPROVED");
    }
    @Test void expiredConsentCannotStart() {
        jdbc.update("UPDATE execution_tool_approval SET expires_ms=1");
        assertThatThrownBy(()->consume(consume)).isInstanceOf(IllegalStateException.class);
        verify(guard,never()).begin(anyString(),any());
    }
}
