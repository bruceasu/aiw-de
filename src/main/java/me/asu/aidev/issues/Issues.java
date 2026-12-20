package me.asu.aidev.issues;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.guard.TaskLineage;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.goal.application.DiscussionBoard;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Issues {
    public enum State { NEEDS_DECISION, OPEN, DONE }
    public record Create(UUID requestId, String title, String background, String nextStep) {}
    public record Change(long revision, State state, String nextStep, String decision) {}
    public record Item(String id, String title, State state, String nextStep, String decision, long revision, long updatedMs) {}
    public record Inbox(List<Item> items, boolean hasMore) {}
    public record LinkedTask(String id, String title, TaskState state, String summary, String verdict) {}
    public record Detail(Item issue, List<DiscussionBoard.Post> posts, List<LinkedTask> tasks) {}

    private static final String SELECT = """
            SELECT i.*, t.title, t.updated_ms FROM issue i
            JOIN discussion_thread t ON t.id=i.thread_id
            """;
    private static final int PAGE_SIZE = 40;

    private final JdbcTemplate jdbc;
    private final AuthorityBoundary authority;
    private final DiscussionBoard discussions;
    private final WorkTaskRepository tasks;
    private final ExecutionAttemptRepository attempts;

    public Issues(JdbcTemplate jdbc, AuthorityBoundary authority, DiscussionBoard discussions,
                  WorkTaskRepository tasks, ExecutionAttemptRepository attempts) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.discussions = discussions;
        this.tasks = tasks;
        this.attempts = attempts;
    }

    public Inbox list(String actor, State state, String query, int page) {
        if (page < 0 || page > 1000) throw new IllegalArgumentException("页码超出范围。");
        var search = optional(query, 160);
        var match = "%" + (search == null ? "" : search.replace("!", "!!").replace("%", "!%").replace("_", "!_")) + "%";
        var rows = jdbc.query(SELECT + """
             WHERE t.actor=? AND i.state=?
               AND (LOWER(t.title) LIKE LOWER(?) ESCAPE '!' OR LOWER(COALESCE(i.next_step,'')) LIKE LOWER(?) ESCAPE '!')
             ORDER BY t.updated_ms DESC, t.id LIMIT ? OFFSET ?
            """, Issues::item, actor, Objects.requireNonNull(state).name(), match, match, PAGE_SIZE + 1, PAGE_SIZE * page);
        return new Inbox(rows.subList(0, Math.min(PAGE_SIZE, rows.size())), rows.size() > PAGE_SIZE);
    }

    public Item find(String actor, String id) {
        return jdbc.query(SELECT + " WHERE t.actor=? AND t.id=?", Issues::item, actor, id)
                .stream().findFirst().orElseThrow(() -> new NoSuchElementException("找不到此 Issue。"));
    }

    public Detail detail(String actor, String id) {
        var issue = find(actor, id);
        var related = new ArrayList<LinkedTask>();
        for (var root : jdbc.queryForList("""
                SELECT l.task_id FROM issue_task l JOIN work_task w ON w.id=l.task_id
                 WHERE l.issue_id=? ORDER BY w.created_at_epoch_ms, w.id
                """, String.class, id)) {
            var task = TaskLineage.current(jdbc, new TaskId(root));
            if (!tasks.visible(task, actor)) continue;
            var current = tasks.find(task).orElseThrow();
            var result = current.state() == TaskState.COMPLETED ? attempts.findCompletionReport(task) : java.util.Optional.<CompletionReport>empty();
            var title = current.instruction().lines().findFirst().orElse(task.value());
            related.add(new LinkedTask(task.value(), title.substring(0, Math.min(title.length(), 160)), current.state(),
                    result.map(CompletionReport::summary).orElse(null), result.map(r -> r.verdict().name()).orElse(null)));
        }
        return new Detail(issue, discussions.detail(actor, id).posts(), List.copyOf(related));
    }

    @Transactional
    public Item create(String actor, Create input) {
        authority.lock();
        if (input.requestId() == null) throw new IllegalArgumentException("缺少请求编号。");
        String title = required(input.title(), 160);
        String background = required(input.background(), 8000);
        String nextStep = optional(input.nextStep(), 1000);
        String id = UUID.nameUUIDFromBytes(("issue\n" + actor + "\n" + input.requestId()).getBytes(StandardCharsets.UTF_8)).toString();
        String digest = AuthorityRepository.hash(title + "\0" + background + "\0" + Objects.toString(nextStep, ""));
        var previous = jdbc.queryForList("SELECT creation_digest FROM issue WHERE thread_id=?", String.class, id);
        if (!previous.isEmpty()) {
            if (!previous.getFirst().equals(digest)) throw new IllegalStateException("相同请求编号已用于另一项内容。");
            return find(actor, id);
        }
        discussions.createIssueThread(actor, id, title, background);
        jdbc.update("INSERT INTO issue(thread_id,state,next_step,creation_digest) VALUES (?,'OPEN',?,?)", id, nextStep, digest);
        return find(actor, id);
    }

    @Transactional
    public Detail change(String actor, String id, Change input) {
        authority.lock();
        find(actor, id);
        if (input.state() == null) throw new IllegalArgumentException("请选择状态。");
        if (jdbc.update("""
                UPDATE issue SET state=?, next_step=?, decision=?, revision=revision+1
                 WHERE thread_id=? AND revision=?
                """, input.state().name(), optional(input.nextStep(), 1000), optional(input.decision(), 4000),
                id, input.revision()) != 1) throw new IllegalStateException("Issue 已更新，请刷新后再保存。");
        touch(id);
        return detail(actor, id);
    }

    @Transactional
    public Detail comment(String actor, String id, String body) {
        authority.lock();
        find(actor, id);
        discussions.reply(actor, id, required(body, 8000));
        return detail(actor, id);
    }

    @Transactional
    public void secretaryUpdate(String actor, String id, String body, String next, boolean needsDecision) {
        authority.lock();
        var current = find(actor, id);
        var note = required(body, 8000);
        var nextStep = optional(next, 1000);
        discussions.issueAgentReply(actor, id, note);
        if (nextStep != null || needsDecision) {
            var state = current.state() == State.OPEN && needsDecision ? State.NEEDS_DECISION : current.state();
            jdbc.update("UPDATE issue SET next_step=COALESCE(?,next_step), state=?, revision=revision+1 WHERE thread_id=?",
                    nextStep, state.name(), id);
        }
    }

    @Transactional
    public void link(String actor, String issue, TaskId task) {
        authority.lock();
        find(actor, issue);
        if (!tasks.visible(task, actor)) throw new NoSuchElementException("找不到此任务。");
        var previous = jdbc.queryForList("SELECT issue_id FROM issue_task WHERE task_id=?", String.class, task.value());
        if (!previous.isEmpty()) {
            if (!previous.getFirst().equals(issue)) throw new IllegalStateException("任务已关联另一张 Issue。");
            return;
        }
        jdbc.update("INSERT INTO issue_task(issue_id, task_id) VALUES (?,?)", issue, task.value());
        touch(issue);
    }

    private void touch(String id) {
        jdbc.update("UPDATE discussion_thread SET updated_ms=? WHERE id=?", Instant.now().toEpochMilli(), id);
    }

    private static Item item(ResultSet row, int n) throws SQLException {
        return new Item(row.getString("thread_id"), row.getString("title"), State.valueOf(row.getString("state")),
                row.getString("next_step"), row.getString("decision"), row.getLong("revision"), row.getLong("updated_ms"));
    }

    private static String required(String value, int max) {
        var text = optional(value, max);
        if (text == null) throw new IllegalArgumentException("请填写必填内容。");
        return text;
    }

    private static String optional(String value, int max) {
        if (value == null) return null;
        if (value.length() > max || value.indexOf(0) >= 0) throw new IllegalArgumentException("内容过长或包含无效字符。");
        var text = value.strip();
        return text.isEmpty() ? null : text;
    }
}
