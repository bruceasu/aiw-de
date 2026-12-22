package me.asu.aidev.goal.application;

import java.util.*;
import me.asu.aidev.goal.domain.GoalData.*;
import me.asu.aidev.goal.jdbc.GoalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GoalPlans {
    private final GoalRepository repo;
    private final GoalDiscussionService discussion;
    public GoalPlans(GoalRepository repo, GoalDiscussionService discussion) {
        this.repo = repo; this.discussion = discussion;
    }
    @Transactional public Version formalize(String goal, String actor, long revision, boolean acceptMissing) {
        Draft draft = discussion.expected(goal, actor, revision);
        repo.lock(draft);
        if (draft.content().body().isBlank()) throw new IllegalArgumentException("Write a goal before formalizing it");
        if (!draft.content().missing().isBlank() && !acceptMissing) throw new IllegalArgumentException("Explicitly accept missing information to continue with a not-ready goal");
        var existing = repo.jdbc().query("SELECT id FROM goal_version WHERE goal_id=? AND source_revision=?", (rs,n) -> rs.getString(1), goal, revision);
        if (!existing.isEmpty()) return repo.version(existing.getFirst(), actor);
        String id = UUID.randomUUID().toString();
        String text = draft.content().body() + (draft.content().missing().isBlank() ? "" : "\n\nNOT READY — missing information accepted by the user:\n" + draft.content().missing());
        if (text.length() > 16384) throw new IllegalArgumentException("Formal goal with missing information exceeds 16384 characters");
        var snapshot = Map.of("title", draft.title(), "goal", text, "missing", draft.content().missing(), "ready", draft.content().missing().isBlank(),
            "backend", draft.content().backend(), "knowledgeIds", draft.content().knowledgeIds(),
            "attachments", repo.attachments(goal, actor).stream().map(a -> Map.of("id", a.id(), "name", a.filename(), "sha256", a.sha256())).toList());
        repo.jdbc().update("INSERT INTO goal_version VALUES (?,?,?,?,?,0,NULL,NULL)", id, goal, revision, repo.encode(snapshot),
            repo.encode(Map.of("goal", text, "source", "MANAGER", "steps", List.of())));
        return repo.version(id, actor);
    }
}
