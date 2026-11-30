package me.asu.aidev.goal.application;

import java.util.List;
import me.asu.aidev.execution.config.ManagerProfileSelection.Assessment;
import me.asu.aidev.goal.domain.GoalData.Draft;
import me.asu.aidev.goal.jdbc.GoalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GoalManagerAdvice {
    private static final int PAGE_SIZE=20;
    public record Entry(String id,Long sourceRevision,String kind,String advice,long createdMs) {}
    public record Page(List<Entry> items,boolean hasMore) {}

    private final GoalRepository repo;
    private final DiscussionBoard board;

    public GoalManagerAdvice(GoalRepository repo,DiscussionBoard board) {
        this.repo=repo;
        this.board=board;
    }

    @Transactional public void record(Draft draft,Assessment assessment,String answers) {
        if("NEEDS_CLARIFICATION".equals(assessment.kind()))
            board.managerClarification(repo,draft,assessment.advice(),answers);
        else {
            repo.lock(draft);
            if(!board.answers(draft.actor(),draft.id()).equals(answers))
                throw new IllegalStateException("A clarification was answered during review. Submit the wish again.");
        }
        repo.jdbc().update("""
            INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms) VALUES(?,?,?,?,?,?)
            """,assessment.requestId(),draft.id(),draft.revision(),assessment.kind(),assessment.advice(),System.currentTimeMillis());
    }

    public Entry latestSaved(String goal,long revision) {
        return repo.jdbc().query("""
            SELECT id,source_revision,kind,advice,created_ms FROM goal_manager_advice
             WHERE goal_id=? AND source_revision=? ORDER BY created_ms DESC,id DESC LIMIT 1
            """,(rs,n)->new Entry(rs.getString(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getLong(5)),
            goal,revision).stream().findFirst().orElse(null);
    }

    public void saveImageIds(String advice,List<String> ids) {
        if(!ids.isEmpty())repo.jdbc().update("UPDATE goal_manager_advice SET image_ids=? WHERE id=?",repo.encode(ids),advice);
    }

    public List<String> imageIds(Entry entry) {
        return List.of(repo.decode(repo.jdbc().queryForObject("SELECT image_ids FROM goal_manager_advice WHERE id=?",
                String.class,entry.id()),String[].class));
    }

    @Transactional public void recordWithImages(Draft draft,Assessment assessment,String answers,
            List<GoalImages.Image> images,GoalAttachments files) {
        record(draft,assessment,answers);
        saveImageIds(assessment.requestId(),files.storeImages(draft,images));
    }

    public Page history(String actor,String goal,int page) {
        if(page<0||page>Integer.MAX_VALUE/PAGE_SIZE)throw new IllegalArgumentException("Invalid history page.");
        repo.get(goal,actor);
        // Older versions stored the review classification in the audit and only saved some clarification bodies.
        // Match each backfilled body to at most the preceding clarification audit from the same review.
        var items=repo.jdbc().query("""
            WITH saved AS (
                SELECT id,source_revision,kind,advice,created_ms FROM goal_manager_advice WHERE goal_id=?
            ), recorded AS (
                SELECT id,request_id,detail,created_ms FROM authority_audit
                 WHERE target_key=? AND actor=? AND event='MANAGER_ADVICE_RECORDED'
                   AND request_id IS NOT NULL
                   AND detail IN ('wish WORKFLOW','wish SKILL','wish TASK','wish MIXED','wish NEEDS_CLARIFICATION')
            )
            SELECT id,source_revision,kind,advice,created_ms FROM saved
            UNION ALL
            SELECT r.request_id,CAST(NULL AS BIGINT),SUBSTR(r.detail,6),CAST(NULL AS TEXT),r.created_ms
              FROM recorded r
             WHERE NOT EXISTS (SELECT 1 FROM saved s WHERE s.id=r.request_id)
               AND NOT EXISTS (
                    SELECT 1 FROM saved s
                     WHERE s.id LIKE 'legacy-%' AND r.detail='wish NEEDS_CLARIFICATION' AND r.id=(
                        SELECT q.id FROM recorded q
                         WHERE q.detail='wish NEEDS_CLARIFICATION'
                           AND q.created_ms BETWEEN s.created_ms-1000 AND s.created_ms
                         ORDER BY q.created_ms DESC,q.id DESC LIMIT 1))
             ORDER BY created_ms DESC,id DESC LIMIT ? OFFSET ?
            """,(rs,n)->{
                long storedRevision=rs.getLong(2);
                Long revision=rs.wasNull()?null:storedRevision;
                return new Entry(rs.getString(1),revision,rs.getString(3),rs.getString(4),rs.getLong(5));
            },
                goal,"GOAL:"+goal,actor,PAGE_SIZE+1,page*PAGE_SIZE);
        return new Page(items.subList(0,Math.min(items.size(),PAGE_SIZE)),items.size()>PAGE_SIZE);
    }
}
