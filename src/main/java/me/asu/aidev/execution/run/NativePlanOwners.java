package me.asu.aidev.execution.run;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import me.asu.aidev.work.domain.WorkTask;
import org.springframework.stereotype.Component;

/** Retired native Plan scope. Ordinary Task runs use their Guard policy. */
@Component
public class NativePlanOwners {
    public static final String CAPABILITY = "worker-loop-turn-v1";

    public record Basis(String ownerId, String planId, long sourceVersion, String sourceDigest, WorkTask task) {}

    public boolean bound(String plan) { return false; }

    public Basis task(String taskId, boolean active) {
        throw new SecurityException("Native Plan runs have been retired");
    }

    public String owner(String plan) {
        throw new SecurityException("Native Plan runs have been retired");
    }

    public List<Map<String,Object>> visiblePlans() { return List.of(); }

    public Map<String,Object> visiblePlan(String id) {
        throw new NoSuchElementException("Native Plan runs have been retired");
    }
}
