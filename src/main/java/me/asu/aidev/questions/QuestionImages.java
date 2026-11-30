package me.asu.aidev.questions;

import java.util.List;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.port.WorkerTaskClaimPolicy;
import me.asu.aidev.goal.application.GoalImages;
import me.asu.aidev.goal.application.GoalImages.Image;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.worker.domain.Worker;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Only an answer's assigned task (or its checkpoint continuation) can consume its images. */
@Component
public class QuestionImages implements WorkerTaskClaimPolicy {
    private final AuthorityRepository repo;
    private final ObjectProvider<WorkflowRuns> workflows;
    public QuestionImages(AuthorityRepository repo,ObjectProvider<WorkflowRuns> workflows) {this.repo=repo;this.workflows=workflows;}
    private static final String SOURCES="""
        WITH RECURSIVE lineage(id,depth) AS (
            SELECT CAST(? AS VARCHAR(256)),0
            UNION ALL SELECT c.resumes_task_id,l.depth+1 FROM execution_context c JOIN lineage l ON l.id=c.task_id
              WHERE c.resumes_task_id IS NOT NULL AND l.depth<1024
        )
        """;

    public void freeze(String task,List<Image> images) {
        var checked=GoalImages.checked(images.stream().distinct().toList());
        if(checked.isEmpty()) {
            repo.jdbc().update("DELETE FROM question_task_image WHERE task_id=?",task);
        } else {
            repo.jdbc().update("""
                INSERT INTO question_task_image(task_id,images_json) VALUES(?,?)
                ON CONFLICT(task_id) DO UPDATE SET images_json=excluded.images_json
                """,task,repo.encode(checked));
        }
    }

    public List<Image> forTask(WorkTask task) {
        var saved=repo.jdbc().queryForList(SOURCES+"SELECT i.images_json FROM question_task_image i JOIN lineage l ON i.task_id=l.id ORDER BY l.depth LIMIT 1",
                String.class,task.id().value());
        return saved.isEmpty()?List.of():List.of(repo.decode(saved.getFirst(),Image[].class));
    }
    public List<Image> withAnswer(WorkTask task,List<Image> answer) {
        var original=GoalImages.merge(workflows.getObject().images(task),forTask(task));
        return GoalImages.merge(original,answer);
    }
    @Override public boolean canClaim(WorkTask task){return true;}
    @Override public boolean canClaim(WorkTask task,Worker worker){
        return worker.capabilities().contains(GoalImages.CAPABILITY)||repo.jdbc().queryForList(
                SOURCES+"SELECT 1 FROM question_task_image i JOIN lineage l ON i.task_id=l.id LIMIT 1",
                Integer.class,task.id().value()).isEmpty();
    }
}
