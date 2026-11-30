package me.asu.aidev.workflow.jdbc;

import java.time.Instant;
import java.util.List;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.goal.application.GoalImages.Image;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWorkflowQuestionRepository {
    public record Answer(String id, String planId, String questionKey, String sourceTaskId,
            String sourceFileId, String sourceHash, String questionId, String questionText,
            String answer, String actor, long planVersion, Instant decidedAt,List<Image> images) {}
    private final JdbcTemplate jdbc;
    private final AuthorityRepository repo;
    public JdbcWorkflowQuestionRepository(JdbcTemplate jdbc,AuthorityRepository repo) { this.jdbc=jdbc;this.repo=repo; }

    public List<Answer> history(String planId) {
        return jdbc.query("""
                SELECT d.*,i.images_json FROM workflow_question_decision d LEFT JOIN workflow_question_decision_image i ON i.decision_id=d.id
                 WHERE d.plan_id=? ORDER BY d.plan_version DESC
                """, (rs, row) ->
                new Answer(rs.getString("id"), rs.getString("plan_id"), rs.getString("question_key"),
                    rs.getString("source_task_id"), rs.getString("source_file_id"), rs.getString("source_hash"),
                    rs.getString("question_id"), rs.getString("question_text"), rs.getString("answer"),
                    rs.getString("actor"), rs.getLong("plan_version"), Instant.ofEpochMilli(rs.getLong("decided_at_epoch_ms")),
                    rs.getString("images_json")==null?List.of():List.of(repo.decode(rs.getString("images_json"),Image[].class))), planId);
    }

    public void insert(Answer answer) {
        jdbc.update("""
                INSERT INTO workflow_question_decision
                (id,plan_id,question_key,source_task_id,source_file_id,source_hash,question_id,question_text,
                 answer,actor,plan_version,decided_at_epoch_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """, answer.id(), answer.planId(), answer.questionKey(), answer.sourceTaskId(), answer.sourceFileId(),
                answer.sourceHash(), answer.questionId(), answer.questionText(), answer.answer(), answer.actor(),
                answer.planVersion(), answer.decidedAt().toEpochMilli());
        if(!answer.images().isEmpty())jdbc.update("INSERT INTO workflow_question_decision_image(decision_id,images_json) VALUES(?,?)",
                answer.id(),repo.encode(answer.images()));
    }
}
