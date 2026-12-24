package me.asu.aidev.work.history;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import me.asu.aidev.work.domain.WorkTask;
import org.springframework.stereotype.Component;

/** Keeps remaining legacy-only callers closed now that historical Plans have been retired. */
@Component
public class HistoricalPlans {
    public Optional<WorkflowPlan> find(String id) {
        return Optional.empty();
    }

    public WorkflowPlan get(String id) {
        throw new NoSuchElementException("Historical Plans have been retired");
    }

    public List<WorkflowPlan> list() {
        return List.of();
    }

    public List<WorkTask> steps(String id) {
        throw new NoSuchElementException("Historical Plans have been retired");
    }

    public List<WorkTask> effectiveSteps(String id) {
        return steps(id);
    }
}
