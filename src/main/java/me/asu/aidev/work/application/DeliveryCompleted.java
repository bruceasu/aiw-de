package me.asu.aidev.work.application;

import java.util.List;
import java.util.Set;
import me.asu.aidev.execution.application.TaskCompletionContext;
import me.asu.aidev.execution.application.TaskCompletionHandler;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Ordinary and guarded deliveries both reach this point after the report is recorded. */
@Component
record DeliveryCompleted(ApplicationEventPublisher events) implements TaskCompletionHandler {
    record Delivery(TaskId task, long version, String owner) {}

    @Override public Set<TaskType> supportedTypes() {
        return Set.of(TaskType.EXTERNAL_WORK);
    }

    @Override public List<TaskId> onCompleted(TaskCompletionContext context) {
        var task = context.completedTask();
        if (WorkTaskService.direct(task) && context.completionReport() != null)
            events.publishEvent(new Delivery(task.id(), task.version(), task.subjectId()));
        return List.of();
    }
}
