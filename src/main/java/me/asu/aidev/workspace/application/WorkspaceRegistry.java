package me.asu.aidev.workspace.application;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Resolves configured repository references for local execution and deliveries. */
@Component
@ConfigurationProperties(prefix = "aiwde")
public class WorkspaceRegistry {
    private Map<String, Workspace> workspaces = new LinkedHashMap<>();
    public Map<String, Workspace> getWorkspaces() { return workspaces; }
    public void setWorkspaces(Map<String, Workspace> workspaces) {
        this.workspaces = workspaces == null ? new LinkedHashMap<>() : new LinkedHashMap<>(workspaces);
    }

    public Path repositoryPath(String repositoryRef) {
        return location(repositoryRef).repositoryPath();
    }

    public record Location(String workspaceId, String workspaceName, Path workspaceRoot,
                           Path repositoryPath) {}

    public Location location(String repositoryRef) {
        Path match = null;
        String workspaceId = null;
        for (var entry : workspaces.entrySet()) {
            var workspace = entry.getValue();
            Path candidate = workspace.getRepositories().get(repositoryRef);
            if (candidate == null) continue;
            candidate = candidate.toAbsolutePath().normalize();
            if (match != null && !match.equals(candidate)) {
                throw new IllegalArgumentException("repositoryRef is defined by more than one Workspace: " + repositoryRef);
            }
            match = candidate;
            workspaceId = entry.getKey();
        }
        if (match == null) throw new IllegalArgumentException("Unknown configured repository reference: " + repositoryRef);
        return new Location(workspaceId, workspaceId, match, match);
    }

    public static class Workspace {
        private Map<String, Path> repositories = new LinkedHashMap<>();
        public Map<String, Path> getRepositories() { return repositories; }
        public void setRepositories(Map<String, Path> repositories) {
            this.repositories = repositories == null ? new LinkedHashMap<>() : new LinkedHashMap<>(repositories);
        }
    }
}
