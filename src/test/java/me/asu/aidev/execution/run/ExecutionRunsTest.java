package me.asu.aidev.execution.run;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.config.*;
import me.asu.aidev.execution.guard.*;
import me.asu.aidev.work.domain.TaskId;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static me.asu.aidev.execution.run.RunContract.*;

class ExecutionRunsTest {
    @TempDir Path temp;
    JdbcTemplate jdbc;AuthorityRepository repo;AuthorityBoundary boundary;
    ExecutionGuard guard;ExecutionWorkbench workbench;TaskExecutionService tasks;ExecutionRuns runs;
    GuardContract.Lease lease=new GuardContract.Lease("worker","attempt","lease");

    @BeforeEach void setup() throws java.io.IOException {
        var datasource=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("runs.db"));
        jdbc=new JdbcTemplate(datasource);
        jdbc.execute("CREATE TABLE authority_metadata(id INTEGER,human_auth_required BOOLEAN)");jdbc.update("INSERT INTO authority_metadata VALUES(1,FALSE)");
        jdbc.execute("CREATE TABLE authority_owner(id TEXT PRIMARY KEY,actor TEXT)");jdbc.update("INSERT INTO authority_owner VALUES('owner','human')");
        jdbc.execute("CREATE TABLE work_task(id TEXT PRIMARY KEY,state TEXT,lease_token TEXT,lease_expires_at_epoch_ms BIGINT,instruction_revision INTEGER)");
        jdbc.update("INSERT INTO work_task VALUES('task','RUNNING','lease',?,1)",System.currentTimeMillis()+60000);
        jdbc.execute("CREATE TABLE execution_attempt(id TEXT PRIMARY KEY,task_id TEXT,state TEXT,lease_token TEXT,stop_requested_at_epoch_ms BIGINT,stop_acknowledged_at_epoch_ms BIGINT,instruction_revision INTEGER,finished_at_epoch_ms BIGINT)");
        jdbc.update("INSERT INTO execution_attempt VALUES('attempt','task','RUNNING','lease',NULL,NULL,1,NULL)");
        jdbc.execute("CREATE TABLE execution_operation(attempt_id TEXT,state TEXT)");
        jdbc.execute("CREATE TABLE execution_workbench_session(attempt_id TEXT)");
        String schema=new ClassPathResource("db/migration/V1__initial_schema.sql").getContentAsString(StandardCharsets.UTF_8);
        String runTables=schema.substring(schema.indexOf("CREATE TABLE execution_run_session"),schema.indexOf("CREATE INDEX execution_run_owner"));
        for(String statement:runTables.split(";"))if(!statement.isBlank())jdbc.execute(statement);
        repo=new AuthorityRepository(jdbc);boundary=new AuthorityBoundary(repo);boundary.human("human");
        guard=mock(ExecutionGuard.class);workbench=mock(ExecutionWorkbench.class);tasks=mock(TaskExecutionService.class);
        when(guard.managed("task")).thenReturn(true);
        when(guard.context("task")).thenReturn(new ExecutionGuard.Context("guard","instance","task","plan","owner",1,"config","input",null,null,null));
        @SuppressWarnings("unchecked") ObjectProvider<TaskExecutionService> provider=mock(ObjectProvider.class);when(provider.getObject()).thenReturn(tasks);
        runs=new ExecutionRuns(repo,boundary,guard,workbench,provider);
        jdbc.update("""
                INSERT INTO execution_run_session(attempt_id,task_id,owner_id,instruction_revision,capabilities_json,open_digest,phase,revision,last_contact_ms)
                VALUES('attempt','task','owner',1,?,'digest','RUNNING',1,?)
                """,repo.encode(caps()),System.currentTimeMillis());
    }
    Map<String,String> caps() {
        return Map.of("requestLoopOwner","HOST","toolExecutor","HOST","contextVisibility","WORKER_PROJECTION","dispatchBoundary","TOOL",
            "supplementBoundary","NONE","sessionReuse","NONE","pauseBoundary","TOOL","cancelEvidence","BEST_EFFORT","usageScope","UNKNOWN","requestAccountingScope","BACKEND_TURN");
    }
    Event event(long sequence,int bytes) {
        Map<String,Object> payload=Map.of("inputBytes",bytes,"usageKnown",false);
        return new Event(sequence,"context-projected",1000,payload,AuthorityRepository.hash(repo.encode(payload)));
    }
    String phase() { return jdbc.queryForObject("SELECT phase FROM execution_run_session",String.class); }
    @Test void contiguousAcknowledgementsNeverSkipGapsAndReplaysDoNotAppend() {
        runs.events("task",new Events(lease,List.of(event(1,10),event(3,30))));
        assertThat(jdbc.queryForObject("SELECT ack_sequence FROM execution_run_session",Long.class)).isEqualTo(1);
        runs.events("task",new Events(lease,List.of(event(1,10),event(2,20),event(3,30))));
        assertThat(jdbc.queryForObject("SELECT ack_sequence FROM execution_run_session",Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_run_event",Long.class)).isEqualTo(3);
        verify(guard,times(2)).verifyLease("task",lease,false,true);
    }
    @Test void sameSequenceDifferentContentClosesTheSessionWithoutOverwritingEvidence() {
        runs.events("task",new Events(lease,List.of(event(1,10))));
        runs.events("task",new Events(lease,List.of(event(1,11))));
        assertThat(phase()).isEqualTo("BROKEN");
        assertThat(jdbc.queryForObject("SELECT payload_json FROM execution_run_event",String.class)).contains("10");
        assertThatThrownBy(()->runs.events("task",new Events(lease,List.of(event(2,20))))).isInstanceOf(IllegalStateException.class);
    }
    @Test void foreignOwnerCannotReadOrControlAnAttempt() {
        jdbc.update("UPDATE execution_run_session SET owner_id='foreign'");
        assertThatThrownBy(()->runs.read(new Query("task","attempt",0))).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->runs.command(new Command("pause","task","attempt",1,1,"PAUSE"))).isInstanceOf(SecurityException.class);
        verifyNoInteractions(tasks);
    }
    @Test void taskTimelineReturnsOnlyOwnedAndDisplayableAttemptEvents() {
        var started=Map.<String,Object>of("status","running","model","configured-model");
        var failed=Map.<String,Object>of("status","failed","code","HOST_ACTION_ARGUMENTS_INVALID");
        runs.events("task",new Events(lease,List.of(
                new Event(1,"model-request",1000,started,AuthorityRepository.hash(repo.encode(started))),
                event(2,20),
                new Event(3,"validation-failed",1002,failed,AuthorityRepository.hash(repo.encode(failed))))));

        var timeline=runs.taskTimeline("task","attempt","human");
        assertThat(timeline).extracting(item->item.get("event_type")).containsExactly("validation-failed","model-request");
        assertThat(timeline.getFirst()).containsEntry("occurred_ms",1002L).containsEntry("code","HOST_ACTION_ARGUMENTS_INVALID");
        assertThat(timeline.getLast()).doesNotContainKeys("payload_json","model");
        assertThat(runs.taskDiagnosticEvents("task","attempt","human")).hasSize(1);
        assertThat(runs.taskTimeline("different-task","attempt","human")).isEmpty();
        assertThatThrownBy(()->runs.taskTimeline("task","attempt","stranger")).isInstanceOf(SecurityException.class);
    }
    @Test void taskProgressUsesOnlyTheExactOwnedAttemptAndKeepsStopState() {
        var lock=Map.<String,Object>of("status","pending","code","WORKSPACE_LOCK_BUSY");
        runs.events("task",new Events(lease,List.of(new Event(1,"workspace-lock",1000,lock,AuthorityRepository.hash(repo.encode(lock))))));
        var waiting=runs.taskProgress("task","attempt","human");
        assertThat(waiting.stage()).isEqualTo("Waiting for the workspace to become available");
        assertThat(waiting.recentResult()).isNull();
        assertThat(runs.taskProgress("task","missing","human")).isNull();
        assertThat(runs.taskProgress("task","attempt","stranger")).isNull();

        var result=Map.<String,Object>of("status","failed");
        runs.events("task",new Events(lease,List.of(new Event(2,"guard-finished",1001,result,AuthorityRepository.hash(repo.encode(result))))));
        assertThat(runs.taskProgress("task","attempt","human").recentResult()).isEqualTo("Operation failed");
        jdbc.update("UPDATE execution_run_session SET last_contact_ms=0");
        assertThat(runs.taskProgress("task","attempt","human").stage()).isEqualTo("Connection delayed; execution state is not confirmed");
        jdbc.update("UPDATE execution_run_session SET phase='FINALIZING'");
        var delivery=runs.taskProgress("task","attempt","human");
        assertThat(delivery.stage()).isEqualTo("Delivering task result");
        assertThat(delivery.connectionDelayed()).isTrue();
        jdbc.update("UPDATE execution_attempt SET stop_requested_at_epoch_ms=1");
        assertThat(runs.taskProgress("task","attempt","human").stage()).isEqualTo("Waiting for Worker stop confirmation");
    }
    @Test void unknownOrActiveOperationsPreventAppliedPauseReceipts() {
        runs.command(new Command("pause","task","attempt",1,1,"PAUSE"));
        runs.poll("task",new Poll(lease,List.of(new Receipt(1,"RECEIVED"))));
        jdbc.update("INSERT INTO execution_operation VALUES('attempt','UNKNOWN')");
        assertThatThrownBy(()->runs.poll("task",new Poll(lease,List.of(new Receipt(1,"APPLIED"))))).isInstanceOf(IllegalStateException.class);
        assertThat(phase()).isEqualTo("PAUSING");
        jdbc.update("DELETE FROM execution_operation");
        runs.poll("task",new Poll(lease,List.of(new Receipt(1,"APPLIED"))));
        assertThat(phase()).isEqualTo("PAUSED");
    }
    @Test void cancellationUsesAuthoritativeStopBeforeRecordingAcceptanceAndReplaysOnlyOnce() {
        doAnswer(call->{
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_run_command",Long.class)).isZero();
            jdbc.update("UPDATE execution_attempt SET stop_requested_at_epoch_ms=1");return null;
        }).when(tasks).requestStop(eq(new TaskId("task")),eq("human"),anyString());
        var input=new Command("cancel","task","attempt",1,1,"CANCEL");
        runs.command(input);runs.command(input);
        verify(tasks).requestStop(eq(new TaskId("task")),eq("human"),anyString());assertThat(phase()).isEqualTo("STOPPING");
        assertThatThrownBy(()->runs.command(new Command("cancel","task","attempt",1,1,"PAUSE"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->runs.completing("task",lease)).isInstanceOf(IllegalStateException.class);
    }
    @Test void pendingPauseOrNewInputPreventsFinalization() {
        runs.command(new Command("pause","task","attempt",1,1,"PAUSE"));
        runs.seal("task",new Seal(lease,2,0,"boundary"));assertThat(phase()).isEqualTo("PAUSING");
        jdbc.update("UPDATE execution_run_session SET phase='RUNNING'");
        jdbc.update("INSERT INTO execution_workbench_session VALUES('attempt')");
        var inputBatch=new WorkbenchContract.Batch(WorkbenchContract.PROTOCOL,"RUNNING","boundary","digest","RESERVED",List.of());
        when(workbench.machine(eq("task"),any())).thenReturn(inputBatch);
        @SuppressWarnings("unchecked") var response=(Map<String,Object>)runs.seal("task",new Seal(lease,2,0,"boundary"));
        assertThat(response.get("batch")).isEqualTo(inputBatch);assertThat(phase()).isEqualTo("RUNNING");
        verify(workbench).machine("task",new WorkbenchContract.MachineCommand(lease,"DRAIN","boundary",null,null,null));
    }
    @Test void progressWarningsAndStopsAreAcceptedWithoutWideningMetadata() {
        nativeEvent(1,"progress-stalled",Map.of("status","possible","count",3,"toolName","read","code","REPEATED_READ_RESULT"));
        nativeEvent(2,"progress-stalled",Map.of("status","failed","count",6,"toolName","read","code","MODEL_NO_PROGRESS"));
        assertThat(jdbc.queryForObject("SELECT ack_sequence FROM execution_run_session",Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_run_event",Long.class)).isEqualTo(2);
        assertThat(phase()).isEqualTo("RUNNING");
    }
    @Test void rawContentAndUnorderedEventsAreRejected() {
        assertThatThrownBy(()->metadata(Map.of("prompt","private"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->metadata(Map.of("inputBytes",1.2))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->runs.events("task",new Events(lease,List.of(event(2,20),event(1,10))))).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_run_event",Long.class)).isZero();
    }
    void nativeRun() {
        when(guard.managed("task")).thenReturn(false);
        var owners=mock(NativePlanOwners.class);
        when(owners.task(eq("task"),anyBoolean())).thenReturn(new NativePlanOwners.Basis("owner","plan",1,"a".repeat(64),null));
        var lifecycle=new NativeRunLifecycle(repo,boundary,guard,mock(me.asu.aidev.work.port.WorkTaskRepository.class),mock(me.asu.aidev.worker.port.WorkerRepository.class),List.of());
        org.springframework.test.util.ReflectionTestUtils.setField(runs,"nativeOwners",owners);
        org.springframework.test.util.ReflectionTestUtils.setField(runs,"nativeLifecycle",lifecycle);
        jdbc.execute("CREATE TABLE execution_stop_evidence(attempt_id TEXT)");
    }
    void nativeEvent(long sequence,String event,Map<String,Object> payload) {
        runs.events("task",new Events(lease,List.of(new Event(sequence,event,1000,payload,AuthorityRepository.hash(repo.encode(payload))))));
    }
    @Test void nativePauseNeedsRecordedQuiescenceAndANewTurnInvalidatesIt() {
        nativeRun();runs.command(new Command("pause","task","attempt",1,1,"PAUSE"));
        runs.poll("task",new Poll(lease,List.of(new Receipt(1,"RECEIVED"))));
        assertThatThrownBy(()->runs.poll("task",new Poll(lease,List.of(new Receipt(1,"APPLIED"))))).isInstanceOf(IllegalStateException.class);
        nativeEvent(1,"execution-quiescent",Map.of("count",0,"complete",true));
        runs.poll("task",new Poll(lease,List.of(new Receipt(1,"APPLIED"))));assertThat(phase()).isEqualTo("PAUSED");
        runs.command(new Command("resume","task","attempt",1,3,"RESUME"));
        runs.poll("task",new Poll(lease,List.of(new Receipt(2,"RECEIVED"))));
        nativeEvent(2,"native-turn-started",Map.of("status","running"));
        assertThatThrownBy(()->runs.poll("task",new Poll(lease,List.of(new Receipt(2,"APPLIED"))))).isInstanceOf(IllegalStateException.class);
    }
    @Test void nativeFinalizationRequiresActualRecordedQuiescence() {
        nativeRun();assertThatThrownBy(()->runs.seal("task",new Seal(lease,1,0,"boundary"))).isInstanceOf(IllegalStateException.class);
        nativeEvent(1,"execution-quiescent",Map.of("count",0,"complete",true));
        runs.seal("task",new Seal(lease,1,1,"boundary"));assertThat(phase()).isEqualTo("FINALIZING");
    }
    @Test void nativeContinuationIdentityComesFromTheSourceSlotNotWorkerCapabilities() {
        nativeRun();
        jdbc.execute("ALTER TABLE work_task ADD COLUMN subject_type TEXT");jdbc.execute("ALTER TABLE work_task ADD COLUMN subject_id TEXT");
        jdbc.update("UPDATE work_task SET subject_type='flexible-plan',subject_id='plan'");
        jdbc.execute("CREATE TABLE formal_question_slot(question_id TEXT,successor_task_id TEXT)");
        jdbc.execute("CREATE TABLE worker(id TEXT PRIMARY KEY,runtime_type TEXT,capabilities TEXT)");
        jdbc.update("INSERT INTO worker VALUES(?,?,?)",lease.workerId(),"codex-app-server:task","[]");
        var owners=(NativePlanOwners)org.springframework.test.util.ReflectionTestUtils.getField(runs,"nativeOwners");
        when(owners.bound("plan")).thenReturn(true);
        @SuppressWarnings("unchecked") var fresh=(Map<String,Object>)runs.availability("task",lease);
        assertThat(fresh.get("checkpointRequired")).isEqualTo(false);
        jdbc.update("INSERT INTO formal_question_slot VALUES('question','task')");
        @SuppressWarnings("unchecked") var continuation=(Map<String,Object>)runs.availability("task",lease);
        assertThat(continuation.get("checkpointRequired")).isEqualTo(true);
    }
}
