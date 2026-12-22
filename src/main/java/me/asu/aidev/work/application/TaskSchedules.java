package me.asu.aidev.work.application;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TaskSchedules {
    private static final Logger log = LoggerFactory.getLogger(TaskSchedules.class);
    private static final int PAGE_SIZE = 25;

    public enum Frequency { ONCE, DAILY, WEEKLY, MONTHLY }
    public record Create(String requestId, String name, String prompt, String skillRef,
                         Frequency frequency, Integer weekday, Integer monthDay, String localTime, String timeZone) {}
    public record SkillChoice(String ref, String label) {}
    public record View(String id, String name, String skillRef, Frequency frequency, Integer weekday, Integer monthDay,
                       String localTime, String timeZone, String state, Long nextRunMs, Long lastRunMs,
                       String lastTaskId, String blockedReason) {}
    public record Page(List<View> items, List<SkillChoice> skills, boolean hasMore) {}

    private record Timing(Frequency frequency, Integer weekday, Integer monthDay, String localTime, ZoneId zone) {
        static Timing from(Create input) {
            if (input.frequency() == null || input.localTime() == null || input.timeZone() == null
                    || input.timeZone().length() > 100 || input.localTime().length() > 32)
                throw new IllegalArgumentException("请选择排程频率、时间和时区。");
            Integer weekday = input.weekday();
            if (input.frequency() == Frequency.WEEKLY ? weekday == null || weekday < 1 || weekday > 7 : weekday != null)
                throw new IllegalArgumentException("每周排程需要指定星期几。");
            Integer monthDay = input.monthDay();
            if (input.frequency() == Frequency.MONTHLY ? monthDay == null || monthDay < 1 || monthDay > 31 : monthDay != null)
                throw new IllegalArgumentException("每月排程需要指定 1 至 31 日。");
            try {
                var zone = ZoneId.of(input.timeZone());
                String time;
                if (input.frequency() == Frequency.ONCE) {
                    var date = LocalDateTime.parse(input.localTime());
                    if (date.getYear() < 1 || date.getYear() > 9999)
                        throw new IllegalArgumentException("请选择四位数年份。");
                    time = date.toString();
                } else {
                    time = LocalTime.parse(input.localTime()).toString();
                }
                return new Timing(input.frequency(), weekday, monthDay, time, zone);
            } catch (java.time.DateTimeException error) {
                throw new IllegalArgumentException("请核对排程的日期、时间和时区。");
            }
        }

        Instant firstAfter(Instant now) {
            if (frequency == Frequency.ONCE) {
                var once = LocalDateTime.parse(localTime).atZone(zone).toInstant();
                if (!once.isAfter(now)) throw new IllegalArgumentException("一次性排程必须选择未来时间。");
                return once;
            }
            var date = now.atZone(zone).toLocalDate();
            var time = LocalTime.parse(localTime);
            if (frequency == Frequency.MONTHLY) {
                var month = YearMonth.from(date);
                var candidate = monthlyOccurrence(month, time);
                return candidate.isAfter(now) ? candidate : monthlyOccurrence(month.plusMonths(1), time);
            }
            int interval = 1;
            if (frequency == Frequency.WEEKLY) {
                date = date.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday)));
                interval = 7;
            }
            var candidate = date.atTime(time).atZone(zone).toInstant();
            return candidate.isAfter(now) ? candidate : date.plusDays(interval).atTime(time).atZone(zone).toInstant();
        }

        private Instant monthlyOccurrence(YearMonth month, LocalTime time) {
            return month.atDay(Math.min(monthDay, month.lengthOfMonth())).atTime(time).atZone(zone).toInstant();
        }
    }

    private record Spec(String name, String prompt, String skill, Timing timing) {}
    private record Schedule(String id, String actor, String authority, Spec spec, String state,
                            Long nextRun, Long lastRun, String lastTask, String blockedReason) {
        View view() {
            var timing = spec.timing();
            return new View(id, spec.name(), spec.skill(), timing.frequency(), timing.weekday(), timing.monthDay(), timing.localTime(),
                    timing.zone().getId(), state, nextRun, lastRun, lastTask, blockedReason);
        }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final WebConsoleSecurityService security;
    private final AuthorityBoundary boundary;
    private final WorkTaskService work;
    private final SkillFiles skills;
    private final Clock clock;

    @Autowired
    public TaskSchedules(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, WebConsoleSecurityService security,
                         AuthorityBoundary boundary, WorkTaskService work, SkillFiles skills) {
        this(jdbc, transactionManager, security, boundary, work, skills, Clock.systemUTC());
    }

    TaskSchedules(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, WebConsoleSecurityService security,
                  AuthorityBoundary boundary, WorkTaskService work, SkillFiles skills, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.security = security;
        this.boundary = boundary;
        this.work = work;
        this.skills = skills;
        this.clock = clock;
    }

    public Page list(String actor, int page) {
        if (page < 0 || page > Integer.MAX_VALUE / PAGE_SIZE) throw new IllegalArgumentException("分页超出范围。");
        var rows = jdbc.query("""
                SELECT * FROM ordinary_task_schedule WHERE actor=?
                 ORDER BY CASE state WHEN 'ACTIVE' THEN 0 WHEN 'BLOCKED' THEN 1 ELSE 2 END, created_ms DESC,id
                 LIMIT ? OFFSET ?
                """, TaskSchedules::read, actor, PAGE_SIZE + 1, (long) page * PAGE_SIZE);
        return new Page(rows.stream().limit(PAGE_SIZE).map(Schedule::view).toList(), choices(actor),
                rows.size() > PAGE_SIZE);
    }

    @Transactional
    public View create(String actor, Create input) {
        String authority = security.currentOperatorAuthority(actor);
        if (authority.isBlank()) throw new SecurityException("当前账号无权登记普通任务排程。");
        if (input == null || input.requestId() == null) throw new IllegalArgumentException("缺少排程请求编号。");
        var request = UUID.fromString(input.requestId());
        if (!request.toString().equals(input.requestId())) throw new IllegalArgumentException("排程请求编号无效。");
        String id = stableId("ordinary-task-schedule\n" + actor + "\n" + request);
        String name = input.name() == null ? "" : input.name().strip();
        if (name.isEmpty() || name.length() > 160 || name.indexOf(0) >= 0)
            throw new IllegalArgumentException("请输入最多 160 字的排程名称。");
        String skill = input.skillRef() == null || input.skillRef().isBlank() ? null : input.skillRef().strip();
        var spec = new Spec(name, TaskController.taskContent(input.prompt(), null), skill, Timing.from(input));
        boundary.lock();
        var prior = jdbc.query("SELECT * FROM ordinary_task_schedule WHERE id=? AND actor=?", TaskSchedules::read, id, actor);
        if (!prior.isEmpty()) return replay(prior.getFirst(), spec);
        if (skill != null && choices(actor).stream().noneMatch(choice -> choice.ref().equals(skill)))
            throw new IllegalArgumentException("所选 Skill 或版本不可用。");
        Instant now = clock.instant();
        var timing = spec.timing();
        long nextRun = timing.firstAfter(now).toEpochMilli();
        jdbc.update("""
                INSERT INTO ordinary_task_schedule(id,actor,owner_authority,name,prompt,skill_ref,frequency,weekday,
                  month_day,local_time,time_zone,state,next_run_ms,created_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,'ACTIVE',?,?)
                ON CONFLICT(id) DO NOTHING
                """, id, actor, authority, name, spec.prompt(), skill, timing.frequency().name(), timing.weekday(),
                timing.monthDay(), timing.localTime(), timing.zone().getId(), nextRun, now.toEpochMilli());
        return replay(find(id, actor), spec);
    }

    private static View replay(Schedule schedule, Spec spec) {
        if (!schedule.spec().equals(spec)) throw new IllegalStateException("此请求编号已对应另一份排程。");
        return schedule.view();
    }

    @Transactional
    public View cancel(String actor, UUID id) {
        jdbc.update("""
                UPDATE ordinary_task_schedule SET state='CANCELLED',next_run_ms=NULL,blocked_reason=NULL
                 WHERE id=? AND actor=? AND state IN ('ACTIVE','BLOCKED')
                """, id.toString(), actor);
        return find(id.toString(), actor).view();
    }

    private Schedule find(String id, String actor) {
        return jdbc.query("SELECT * FROM ordinary_task_schedule WHERE id=? AND actor=?", TaskSchedules::read, id, actor)
                .stream().findFirst().orElseThrow(() -> new NoSuchElementException("找不到该定时任务。"));
    }

    private List<SkillChoice> choices(String actor) {
        var result = new ArrayList<>(skills.available().stream().map(ref -> new SkillChoice(ref, ref)).toList());
        skills.catalogue(actor).stream().filter(SkillFiles.CatalogueVersion::enabled).forEach(skill ->
                result.add(new SkillChoice(skill.ref() + "@" + skill.version(), skill.title() + " · v" + skill.version())));
        return List.copyOf(result);
    }

    @Scheduled(fixedDelayString = "${aiwde.task-schedule.interval-ms:5000}")
    void dispatchDue() {
        Instant now = clock.instant();
        var due = jdbc.query("""
                SELECT * FROM ordinary_task_schedule WHERE state='ACTIVE' AND next_run_ms<=?
                 ORDER BY next_run_ms,id LIMIT 32
                """, TaskSchedules::read, now.toEpochMilli());
        for (var schedule : due) {
            try {
                transactions.executeWithoutResult(ignored -> dispatch(schedule, clock.instant()));
            } catch (RuntimeException error) {
                log.warn("Could not dispatch scheduled task {}. The occurrence remains pending.", schedule.id(), error);
            }
        }
    }

    private void dispatch(Schedule schedule, Instant now) {
        // Lock only the still-due occurrence. Task creation, Skill binding and advancing the schedule commit together.
        if (jdbc.update("""
                UPDATE ordinary_task_schedule SET next_run_ms=next_run_ms
                 WHERE id=? AND state='ACTIVE' AND next_run_ms=?
                """, schedule.id(), schedule.nextRun()) == 0) return;
        String skill = schedule.spec().skill();
        if (!schedule.authority().equals(security.currentOperatorAuthority(schedule.actor()))) {
            block(schedule.id(), "OWNER_AUTHORITY_CHANGED");
            return;
        }
        if (skill != null && !skills.available(schedule.actor()).contains(skill)) {
            block(schedule.id(), "SKILL_UNAVAILABLE");
            return;
        }
        var id = new TaskId("task-" + stableId("ordinary-task-occurrence\n" + schedule.id() + "\n" + schedule.nextRun()));
        Set<String> capabilities = skill == null ? Set.of("general-work")
                : Set.of("general-work", SkillFileContract.CAPABILITY);
        work.createIfAbsent(new CreateWorkTaskCommand(id, TaskType.EXTERNAL_WORK, WorkTaskService.USER_TASK,
                schedule.actor(), capabilities, "general-work", schedule.spec().prompt(), TaskPriority.NORMAL, Set.of()));
        if (skill != null) skills.member(id.value(), List.of(skill), schedule.actor(), null, Map.of());

        var timing = schedule.spec().timing();
        Long nextRun = timing.frequency() == Frequency.ONCE ? null : timing.firstAfter(now).toEpochMilli();
        jdbc.update("""
                UPDATE ordinary_task_schedule SET state=?,next_run_ms=?,last_run_ms=?,last_task_id=? WHERE id=?
                """, nextRun == null ? "COMPLETED" : "ACTIVE", nextRun, now.toEpochMilli(), id.value(), schedule.id());
    }

    private void block(String id, String reason) {
        jdbc.update("UPDATE ordinary_task_schedule SET state='BLOCKED',next_run_ms=NULL,blocked_reason=? WHERE id=?", reason, id);
    }

    private static Schedule read(ResultSet row, int index) throws SQLException {
        int weekday = row.getInt("weekday");
        int monthDay = row.getInt("month_day");
        var timing = new Timing(Frequency.valueOf(row.getString("frequency")), weekday == 0 ? null : weekday,
                monthDay == 0 ? null : monthDay,
                row.getString("local_time"), ZoneId.of(row.getString("time_zone")));
        return new Schedule(row.getString("id"), row.getString("actor"), row.getString("owner_authority"),
                new Spec(row.getString("name"), row.getString("prompt"), row.getString("skill_ref"), timing),
                row.getString("state"), longOrNull(row, "next_run_ms"), longOrNull(row, "last_run_ms"),
                row.getString("last_task_id"), row.getString("blocked_reason"));
    }

    private static Long longOrNull(ResultSet row, String field) throws SQLException {
        long value = row.getLong(field);
        return row.wasNull() ? null : value;
    }

    private static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
