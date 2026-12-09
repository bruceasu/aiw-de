package me.asu.aidev.execution.config;

import java.nio.file.*;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import me.asu.aidev.worker.domain.WorkerLiveness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Registration visibility is separate from immutable execution history. Only factory-owned IDs are retired. */
@Service
public class FactoryWorkerRegistry {
    public record ExitEvidence(String reference,String digest) {}
    private static final int MAX_ATTEMPT_LOG_BYTES=4*1024*1024;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    @org.springframework.beans.factory.annotation.Value("${aiwde.agent-factory.worker-root:workers/process-python}")
    private String workerRoot="workers/process-python";
    public FactoryWorkerRegistry(JdbcTemplate jdbc,PlatformTransactionManager transactions) {
        this.jdbc=jdbc;this.transaction=new TransactionTemplate(transactions);
    }
    public boolean busy(String id) {
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM worker WHERE id=? AND active_leases>0)
                     + (SELECT COUNT(*) FROM work_task WHERE current_worker_id=? AND state IN ('CLAIMED','RUNNING'))
                     + (SELECT COUNT(*) FROM execution_attempt WHERE worker_id=? AND state IN ('CLAIMED','RUNNING'))
                """,Long.class,id,id,id)>0;
    }
    public void remember(String id,String key) {
        jdbc.update("""
                INSERT INTO factory_worker_registration VALUES(?,?,NULL)
                ON CONFLICT(worker_id) DO UPDATE SET compatibility_key=excluded.compatibility_key,retired_at_epoch_ms=NULL
                """,id,key);
    }
    public void registered(String id) {
        jdbc.update("UPDATE factory_worker_registration SET retired_at_epoch_ms=NULL WHERE worker_id=?",id);
    }
    public void heartbeat(String id) {
        jdbc.update("""
                UPDATE factory_worker_registration SET retired_at_epoch_ms=NULL WHERE worker_id=?
                 AND EXISTS (SELECT 1 FROM worker w WHERE w.id=? AND w.status='ACTIVE')
                """,id,id);
    }
    public boolean online(String id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM worker WHERE id=? AND status='ACTIVE' AND last_heartbeat_at_epoch_ms>=?",
                Long.class,id,Instant.now().minus(WorkerLiveness.HEARTBEAT_WINDOW).toEpochMilli())>0;
    }
    public List<String> liveWorkers() {
        return jdbc.queryForList("""
                SELECT w.id FROM worker w JOIN factory_worker_registration f ON f.worker_id=w.id
                 WHERE f.retired_at_epoch_ms IS NULL AND w.status IN ('ACTIVE','DRAINING')
                   AND w.last_heartbeat_at_epoch_ms>=?
                """,String.class,Instant.now().minus(WorkerLiveness.HEARTBEAT_WINDOW).toEpochMilli());
    }
    /** Returns the local launcher's receipt for review, never a stop decision. */
    public ExitEvidence exitEvidence(String id,long claimedAt) {
        if(!id.matches("factory-[0-9a-f]{24}"))return null;
        Path directory=Path.of(System.getProperty("user.home"),".aiw","agent-factory","status");
        Path file=directory.resolve(id+".json");
        try {
            if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)
                    ||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)
                    ||Files.getLastModifiedTime(file,LinkOption.NOFOLLOW_LINKS).toMillis()<claimedAt)return null;
            byte[] raw;
            try(var stream=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {raw=stream.readNBytes(8193);}
            if(raw.length==0||raw.length>8192)return null;
            var status=new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
            if(status==null||!id.equals(status.path("workerId").asText()))return null;
            String state=status.path("state").asText();
            if(!"STOPPED".equals(state)) {
                if(!"FAILED".equals(state))return null;
                // These runtime codes are emitted after the Python worker has joined its slots.
                switch(status.path("code").asText()) {
                    case "WORKER_SLOT_FAILED", "WORKER_EVIDENCE_FAILED", "WORKER_EXECUTION_OUTCOME_UNCONFIRMED", "WORKER_HEARTBEAT_FAILED" -> { }
                    default -> { return null; }
                }
            }
            return new ExitEvidence(file.toString(),java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(raw)));
        } catch(java.io.IOException ignored) {return null;}
        catch(java.security.NoSuchAlgorithmException error) {throw new IllegalStateException(error);}
    }
    public String attemptEvidenceDigest(String reference,String task,String attempt) {
        Path workerDirectory=Path.of(workerRoot).toAbsolutePath();
        // Match the bundled Worker's evidence directory, including its inherited overrides.
        String override=System.getenv("AIW_WORKER_EVIDENCE_ROOT");
        try {
            if(override!=null)return attemptEvidenceDigest(workerDirectory.resolve(override),reference,task,attempt);
            Path workspace=workerDirectory.resolve(System.getenv().getOrDefault("AIW_WORKSPACE",".")).toRealPath();
            if(workspace.getParent()!=null)
                return attemptEvidenceDigest(workspace.resolveSibling(".aiw-attempt-evidence"),reference,task,attempt);
        } catch(java.io.IOException|InvalidPathException ignored) { /* File selection remains available. */ }
        return "";
    }

    static String attemptEvidenceDigest(Path evidenceRoot,String reference,String task,String attempt) {
        if(reference==null||!reference.matches("[0-9a-f]{32}/events\\.jsonl"))return "";
        try {
            Path root=evidenceRoot.toRealPath();
            Path log=root.resolve(reference);
            Path directory=log.getParent();
            if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)||!directory.toRealPath().equals(directory))return "";
            byte[] header=readEvidence(directory.resolve("owner.json"),8192);
            if(header==null)return "";
            var owner=new com.fasterxml.jackson.databind.ObjectMapper().readTree(header);
            if(owner==null||!"aiw.worker.attempt.v1".equals(owner.path("owner").asText())
                    ||!task.equals(owner.path("taskId").asText())||!attempt.equals(owner.path("attemptId").asText()))return "";
            byte[] raw=readEvidence(log,MAX_ATTEMPT_LOG_BYTES);
            return raw==null?"":java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(raw));
        } catch(java.io.IOException ignored) {return "";}
        catch(java.security.NoSuchAlgorithmException error) {throw new IllegalStateException(error);}
    }

    private static byte[] readEvidence(Path file,int limit) throws java.io.IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||!file.toRealPath().equals(file))return null;
        try(var stream=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=stream.readNBytes(limit+1);
            return bytes.length==0||bytes.length>limit?null:bytes;
        }
    }
    public boolean drainIdle(String id,String skill,String repository) {
        return drainIdle(id,skill,repository,false);
    }
    public boolean drainIdle(String id,String skill,String repository,boolean alsoWorkspace) {
        return drainIdle(id,skill,repository,alsoWorkspace,task -> true);
    }
    public boolean drainIdle(String id,String skill,String repository,boolean alsoWorkspace,Predicate<String> compatible) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var queued=jdbc.queryForList("""
                    SELECT t.id FROM work_task t WHERE t.state='READY'
                      AND (? OR t.skill_ref=? OR (? AND t.skill_ref='workspace-work'))
                      AND (? OR t.repository_ref=? OR t.repository_ref IS NULL)
                      AND NOT EXISTS (SELECT 1 FROM worker_team_task mt
                        JOIN worker_team_assignment ma ON ma.run_id=mt.run_id AND ma.node_key=mt.node_key
                        JOIN worker_team_member tm ON tm.id=ma.member_id WHERE mt.task_id=t.id AND tm.state<>'ACTIVE')
                    """,String.class,skill==null,skill,alsoWorkspace,skill==null,repository);
            if(queued.stream().anyMatch(compatible))return false;
            return jdbc.update("""
                UPDATE worker SET status='DRAINING' WHERE id=? AND status='ACTIVE' AND active_leases=0
                 AND EXISTS (SELECT 1 FROM factory_worker_registration f WHERE f.worker_id=worker.id)
                 AND NOT EXISTS (SELECT 1 FROM work_task t WHERE t.current_worker_id=worker.id AND t.state IN ('CLAIMED','RUNNING'))
                 AND NOT EXISTS (SELECT 1 FROM execution_attempt a WHERE a.worker_id=worker.id AND a.state IN ('CLAIMED','RUNNING'))
                """,id)==1;
        }));
    }
    public void stopped(String id) {
        jdbc.update("UPDATE worker SET status='OFFLINE' WHERE id=? AND status='DRAINING' AND active_leases=0",id);
        retireUnavailable();
    }
    /** Import prior factory status receipts; a name prefix alone does not prove ownership. */
    @jakarta.annotation.PostConstruct
    public void importLegacy() {
        Path directory=Path.of(System.getProperty("user.home"),".aiw","agent-factory","status");
        if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) return;
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        try(var files=Files.list(directory)) {
            for(var file:files.limit(2000).toList()) {
                String name=file.getFileName().toString();
                if(!name.matches("factory-[0-9a-f]{24}\\.json") || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    if(Files.size(file)>8192) continue;
                    String id=name.substring(0,name.length()-5);
                    if(!Objects.equals(id,json.readTree(Files.readString(file)).path("workerId").asText())) continue;
                    jdbc.update("""
                            INSERT INTO factory_worker_registration(worker_id,compatibility_key)
                            SELECT id,'legacy' FROM worker WHERE id=?
                            ON CONFLICT(worker_id) DO NOTHING
                            """,id);
                } catch(java.io.IOException ignored) { /* A partial receipt is not ownership evidence. */ }
            }
        } catch(java.io.IOException ignored) { /* Existing registrations remain visible without evidence. */ }
    }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString="${aiwde.agent-factory.registry-poll-ms:30000}")
    public void retireUnavailable() {
        long now=Instant.now().toEpochMilli();
        long since=Instant.now().minus(WorkerLiveness.HEARTBEAT_WINDOW).toEpochMilli();
        transaction.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE worker SET updated_at_epoch_ms=updated_at_epoch_ms
                     WHERE EXISTS (SELECT 1 FROM factory_worker_registration f WHERE f.worker_id=worker.id)
                       AND (status='OFFLINE' OR last_heartbeat_at_epoch_ms<?) AND active_leases=0
                       AND NOT EXISTS (SELECT 1 FROM work_task t WHERE t.current_worker_id=worker.id AND t.state IN ('CLAIMED','RUNNING'))
                       AND NOT EXISTS (SELECT 1 FROM execution_attempt a WHERE a.worker_id=worker.id AND a.state IN ('CLAIMED','RUNNING'))
                    """,since);
            jdbc.update("""
                    UPDATE factory_worker_registration SET retired_at_epoch_ms=?
                     WHERE retired_at_epoch_ms IS NULL AND EXISTS
                       (SELECT 1 FROM worker w WHERE w.id=worker_id AND (w.status='OFFLINE' OR w.last_heartbeat_at_epoch_ms<?) AND w.active_leases=0)
                       AND NOT EXISTS (SELECT 1 FROM work_task t WHERE t.current_worker_id=worker_id AND t.state IN ('CLAIMED','RUNNING'))
                       AND NOT EXISTS (SELECT 1 FROM execution_attempt a WHERE a.worker_id=factory_worker_registration.worker_id AND a.state IN ('CLAIMED','RUNNING'))
                    """,now,since);
        });
    }
}
