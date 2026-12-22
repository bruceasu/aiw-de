package me.asu.aidev.work.history;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.TaskLineage;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.springframework.stereotype.Repository;

/** Reads old Plan records for history, ownership checks and settling existing attempts. */
@Repository
public class HistoricalPlans {
    private final AuthorityRepository repo;
    private final WorkTaskRepository tasks;
    private final TaskLineage lineage;

    public HistoricalPlans(AuthorityRepository repo, WorkTaskRepository tasks, TaskLineage lineage) {
        this.repo = repo;
        this.tasks = tasks;
        this.lineage = lineage;
    }

    public Optional<WorkflowPlan> find(String id) {
        return repo.jdbc().query("SELECT * FROM flexible_workflow_plan WHERE id=?", this::read, id).stream().findFirst();
    }

    public WorkflowPlan get(String id) { return find(id).orElseThrow(NoSuchElementException::new); }

    public List<WorkflowPlan> list() {
        return repo.jdbc().query("""
                SELECT * FROM flexible_workflow_plan p
                 WHERE NOT EXISTS (SELECT 1 FROM web_console_plan_archive a WHERE a.plan_id=p.id)
                 ORDER BY p.created_at_epoch_ms DESC,p.id LIMIT 100
                """, this::read);
    }

    public List<WorkTask> steps(String id) {
        get(id);
        return tasks.findBySubject("flexible-plan", id);
    }

    public List<WorkTask> effectiveSteps(String id) { return lineage.effective(steps(id)); }

    private WorkflowPlan read(ResultSet row, int index) throws SQLException {
        return new WorkflowPlan(row.getString("id"), WorkflowPlan.State.valueOf(row.getString("state")),
                row.getLong("version"), repo.decode(row.getString("spec_json"), WorkflowPlanSpec.class),
                row.getString("created_by"), row.getString("updated_by"), row.getString("reason"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_ms")), Instant.ofEpochMilli(row.getLong("updated_at_epoch_ms")));
    }
}
