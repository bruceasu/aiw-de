package me.asu.aidev.goal.application;

import me.asu.aidev.execution.application.ExecutionLocations;
import org.springframework.stereotype.Service;

/** Location allocation only; Workers decide how to prepare it. */
@Service
public class GoalWorkspace {
    private final ExecutionLocations locations;
    public GoalWorkspace(ExecutionLocations locations) { this.locations=locations; }
    public String ensure(String version) { return locations.allocate("goal:"+version,null); }
}
