package me.asu.aidev.execution.application;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.work.domain.WorkTask;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores execution locations and allocates temporary directories when needed. */
@Service
public class ExecutionLocations {
    private final JdbcTemplate jdbc;
    private final AuthorityRepository records;
    private final Path temporaryRoot;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.authority.AuthorityBoundary authority;
    @Value("${aiwde.plans.execution-store-id:}")
    private String executionStoreId="";

    public ExecutionLocations(JdbcTemplate jdbc, AuthorityRepository records,
            @Value("${aiwde.plans.temporary-root:data/plan-locations}") String root) {
        this.jdbc=jdbc; this.records=records; this.temporaryRoot=Path.of(root).toAbsolutePath().normalize();
    }
    public String executionStoreId() {
        return executionStoreId.isBlank()?"plane-"+authority.instance():executionStoreId.strip();
    }
    public String executionStoreCapability() {
        return "handoff-store:"+me.asu.aidev.authority.AuthorityRepository.hash(executionStoreId());
    }
    public Path localWorkerEvidenceRoot() {
        return temporaryRoot.resolveSibling(".aiw-attempt-evidence");
    }
    public String directScope(WorkTask task) {
        if (!task.requiredCapabilities().contains(me.asu.aidev.execution.guard.GuardContract.CAPABILITY))
            return task.id().value();
        var scope = jdbc.queryForList("SELECT plan_id FROM execution_context WHERE task_id=?",String.class,task.id().value());
        return scope.isEmpty() ? task.id().value() : scope.getFirst();
    }
    public View taskLocation(WorkTask task) {
        return stored("task:" + directScope(task));
    }

    public String localDirectory(String value) {
        try {
            Path path = Path.of(value.strip());
            if (path.isAbsolute() && path.getParent() != null && !path.toString().startsWith("\\\\")) {
                Path real = path.toRealPath();
                if (real.getParent() != null && !real.toString().startsWith("\\\\") && Files.isDirectory(real))
                    return real.toString();
            }
        } catch (IOException | InvalidPathException error) {
            throw new IllegalArgumentException("工作目录不存在或无法访问", error);
        }
        throw new IllegalArgumentException("请输入本机已有文件夹的完整路径");
    }
    @Transactional
    public String forTask(WorkTask task) {
        if (me.asu.aidev.work.application.WorkTaskService.direct(task))
            return allocate("task:" + directScope(task), null);
        var specification = savedSpecification(task.subjectId());
        if (specification.isEmpty()) return allocate(task.subjectType()+":"+task.subjectId(), null);
        return allocate(task.subjectId(), declaredLocation(specification.getFirst()));
    }
    public List<String> stoppedAttempts(WorkTask task) {
        if (me.asu.aidev.work.application.WorkTaskService.direct(task)) {
            var current = taskLocation(task);
            if (current == null || current.cleaned()) return List.of();
            return jdbc.queryForList("""
                    SELECT a.id FROM execution_stop_evidence e JOIN execution_attempt a ON a.id=e.attempt_id
                      JOIN execution_context x ON x.task_id=a.task_id
                      JOIN plan_execution_location l ON l.scope_id='task:' || x.plan_id
                     WHERE l.location=? AND l.cleaned_at_epoch_ms IS NULL AND a.stop_acknowledged_at_epoch_ms IS NOT NULL
                     ORDER BY a.finished_at_epoch_ms DESC,a.id LIMIT 100
                    """,String.class,current.location());
        }
        if(!"flexible-plan".equals(task.subjectType()))return List.of();
        return jdbc.queryForList("""
                SELECT a.id FROM execution_stop_evidence e JOIN execution_attempt a ON a.id=e.attempt_id
                  JOIN work_task t ON t.id=a.task_id
                 WHERE t.subject_type='flexible-plan' AND t.subject_id=?
                   AND a.state IN ('FAILED','EXPIRED','CANCELLED')
                   AND (t.lease_token IS NULL OR t.lease_token<>a.lease_token)
                 ORDER BY a.finished_at_epoch_ms DESC,a.id LIMIT 100
                """,String.class,task.subjectId());
    }
    public record View(String location,boolean temporary,boolean cleaned) {}
    public View view(String planId) {
        var found = stored(planId);
        if (found != null) return found;
        var specification = savedSpecification(planId);
        if (specification.isEmpty()) throw new NoSuchElementException("Execution scope not found");
        return new View(declaredLocation(specification.getFirst()), false, false);
    }
    private List<String> savedSpecification(String id) {
        return jdbc.queryForList("SELECT spec_json FROM flexible_workflow_plan WHERE id=?", String.class, id);
    }
    private String declaredLocation(String specification) {
        return records.decode(specification, com.fasterxml.jackson.databind.JsonNode.class).path("location").textValue();
    }
    private View stored(String scope) {
        var found=jdbc.query("SELECT location,temporary,cleaned_at_epoch_ms FROM plan_execution_location WHERE scope_id=?",
                (rs,row)->new View(rs.getString(1),rs.getInt(2)==1,rs.getObject(3)!=null),scope);
        return found.isEmpty() ? null : found.getFirst();
    }
    @Transactional
    public String allocate(String scope,String declared) {
        var existing=jdbc.queryForList("SELECT location FROM plan_execution_location WHERE scope_id=?",String.class,scope);
        if(!existing.isEmpty()) {
            if(jdbc.queryForObject("SELECT COUNT(*) FROM plan_execution_location WHERE scope_id=? AND cleaned_at_epoch_ms IS NOT NULL",Long.class,scope)!=0)
                throw new IllegalStateException("Plan location has been released");
            return existing.getFirst();
        }
        boolean temporary=declared==null || declared.isBlank();
        String location=declared;
        try {
            if(temporary) {
                Files.createDirectories(temporaryRoot);
                location=Files.createTempDirectory(temporaryRoot,"plan-").toAbsolutePath().toString();
            }
            jdbc.update("INSERT INTO plan_execution_location(scope_id,location,temporary,created_at_epoch_ms) VALUES(?,?,?,?) ON CONFLICT(scope_id) DO NOTHING",
                    scope,location,temporary?1:0,Instant.now().toEpochMilli());
            String selected=jdbc.queryForObject("SELECT location FROM plan_execution_location WHERE scope_id=?",String.class,scope);
            if(temporary && !location.equals(selected)) Files.delete(Path.of(location));
            return selected;
        } catch(IOException error) { throw new IllegalStateException("Cannot allocate Plan location",error); }
    }
}
