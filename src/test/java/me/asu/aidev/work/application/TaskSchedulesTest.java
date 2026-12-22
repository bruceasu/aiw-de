package me.asu.aidev.work.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.jdbc.JdbcTaskDependencyRepository;
import me.asu.aidev.work.jdbc.JdbcWorkTaskRepository;
import me.asu.aidev.work.jdbc.SqliteWorkDatabaseDialect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

class TaskSchedulesTest {
    private static final String OWNER = "web:owner";
    @TempDir Path directory;
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactionManager;
    private TransactionTemplate transactions;
    private AuthorityBoundary boundary;
    private WorkTaskService work;
    private SkillFiles skills;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("schedules.db")
                + "?foreign_keys=on&busy_timeout=5000");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql"),
                new ClassPathResource("db/migration/V7__ordinary_task_schedule.sql"),
                new ClassPathResource("db/migration/V8__monthly_ordinary_task_schedule.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        transactions = new TransactionTemplate(transactionManager);
        var authority = new AuthorityRepository(jdbc);
        boundary = new AuthorityBoundary(authority);
        var tasks = new JdbcWorkTaskRepository(jdbc, dataSource, new SqliteWorkDatabaseDialect());
        var dependencies = new JdbcTaskDependencyRepository(jdbc);
        work = new WorkTaskService(tasks, dependencies, new DependencyResolver(tasks, dependencies));
        skills = new SkillFiles(authority);
        ReflectionTestUtils.setField(skills, "boundary", boundary);
        work.setSkillFiles(skills);
    }

    @Test
    void createsOneReadonlyTaskWithTheChosenSkillAndReplaysTheRegistration() {
        var now = at("2030-01-07T00:00:00Z");
        var chosen = skills.available().getFirst();
        var input = new TaskSchedules.Create(UUID.randomUUID().toString(), "Daily notes", "Summarize the notes.",
                chosen, TaskSchedules.Frequency.ONCE, null, null, "2030-01-07T09:00", "Asia/Hong_Kong");
        var registration = create(now, input);
        assertThat(registration.nextRunMs()).isEqualTo(Instant.parse("2030-01-07T01:00:00Z").toEpochMilli());
        now.dispatchDue();
        assertThat(taskCount()).isZero();

        // A new scheduler instance reads the durable definition, with a clock after the planned time.
        var restarted = at("2030-01-07T01:00:01Z");
        restarted.dispatchDue();
        at("2030-01-07T01:00:02Z").dispatchDue();
        assertThat(taskCount()).isEqualTo(1);
        var result = restarted.list(OWNER, 0).items().getFirst();
        assertThat(result.state()).isEqualTo("COMPLETED");
        assertThat(result.nextRunMs()).isNull();
        assertThat(create(restarted, input)).isEqualTo(result);
        assertThat(restarted.list("web:elsewhere", 0).items()).isEmpty();
        var original = work.get(new TaskId(result.lastTaskId()));
        assertThat(original.subjectType()).isEqualTo(WorkTaskService.USER_TASK);
        assertThat(original.subjectId()).isEqualTo(OWNER);
        assertThat(original.instruction()).isEqualTo("Summarize the notes.");
        assertThat(original.repositoryRef()).isNull();
        assertThat(original.requiredCapabilities()).containsExactlyInAnyOrder("general-work", SkillFileContract.CAPABILITY);
        assertThat(skills.payload(original.id().value(), null).packages()).anyMatch(bundle -> bundle.ref().equals(chosen));
        var changed = new TaskSchedules.Create(input.requestId(), "Different name", input.prompt(), chosen,
                input.frequency(), null, null, input.localTime(), input.timeZone());
        assertThatThrownBy(() -> create(restarted, changed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void catchesUpOnceAndKeepsTheWeeklyLocalTimeAcrossDaylightSaving() {
        var initial = at("2030-03-04T12:00:00Z");
        var input = new TaskSchedules.Create(UUID.randomUUID().toString(), "Weekly review", "Read the notes.",
                null, TaskSchedules.Frequency.WEEKLY, 1, null, "09:00", "America/New_York");
        var registration = create(initial, input);
        assertThat(registration.nextRunMs()).isEqualTo(Instant.parse("2030-03-04T14:00:00Z").toEpochMilli());

        var restarted = at("2030-03-18T14:00:00Z");
        restarted.dispatchDue();
        restarted.dispatchDue();
        var result = restarted.list(OWNER, 0).items().getFirst();
        assertThat(taskCount()).isEqualTo(1);
        assertThat(result.state()).isEqualTo("ACTIVE");
        assertThat(result.nextRunMs()).isEqualTo(Instant.parse("2030-03-25T13:00:00Z").toEpochMilli());
        var cancelled = transactions.execute(status -> restarted.cancel(OWNER, UUID.fromString(registration.id())));
        assertThat(cancelled.state()).isEqualTo("CANCELLED");
        assertThat(cancelled.lastTaskId()).isEqualTo(result.lastTaskId());
        at("2030-03-25T14:00:00Z").dispatchDue();
        assertThat(taskCount()).isEqualTo(1);
    }

    @Test
    void usesMonthEndForShortMonthsAndReturnsToTheSelectedDay() {
        var initial = at("2032-01-31T01:01:00Z");
        var input = new TaskSchedules.Create(UUID.randomUUID().toString(), "Monthly review", "Read the notes.",
                null, TaskSchedules.Frequency.MONTHLY, null, 31, "09:00", "Asia/Hong_Kong");
        var registration = create(initial, input);
        assertThat(registration.monthDay()).isEqualTo(31);
        assertThat(registration.nextRunMs()).isEqualTo(Instant.parse("2032-02-29T01:00:00Z").toEpochMilli());

        var leapDay = at("2032-02-29T01:00:00Z");
        leapDay.dispatchDue();
        leapDay.dispatchDue();
        var result = leapDay.list(OWNER, 0).items().getFirst();
        assertThat(taskCount()).isEqualTo(1);
        assertThat(result.monthDay()).isEqualTo(31);
        assertThat(result.nextRunMs()).isEqualTo(Instant.parse("2032-03-31T01:00:00Z").toEpochMilli());

        var followingYear = at("2033-01-31T01:01:00Z");
        followingYear.dispatchDue();
        assertThat(taskCount()).isEqualTo(2);
        assertThat(followingYear.list(OWNER, 0).items().getFirst().nextRunMs())
                .isEqualTo(Instant.parse("2033-02-28T01:00:00Z").toEpochMilli());
    }

    @Test
    void migrationPreservesExistingSchedules() {
        var source = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("v7-schedules.db"));
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V7__ordinary_task_schedule.sql")).execute(source);
        var existing = new JdbcTemplate(source);
        existing.update("""
                INSERT INTO ordinary_task_schedule (id,actor,owner_authority,name,prompt,skill_ref,frequency,weekday,
                  local_time,time_zone,state,next_run_ms,last_run_ms,last_task_id,created_ms)
                VALUES ('schedule-1','web:owner','authority','Review','Review the notes','custom-review@1',
                  'WEEKLY',5,'09:00','Asia/Hong_Kong','ACTIVE',400,300,'task-1',100)
                """);
        var before = existing.queryForMap("SELECT * FROM ordinary_task_schedule WHERE id='schedule-1'");

        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V8__monthly_ordinary_task_schedule.sql")).execute(source);
        var after = existing.queryForMap("SELECT * FROM ordinary_task_schedule WHERE id='schedule-1'");
        assertThat(after).containsEntry("month_day", null);
        after.remove("month_day");
        assertThat(after).containsExactlyInAnyOrderEntriesOf(before);
    }

    @Test
    void pausesIfTheSelectedSkillIsDisabledBeforeDispatch() {
        var initial = at("2030-01-07T00:00:00Z");
        editSkill(0, true);
        var input = new TaskSchedules.Create(UUID.randomUUID().toString(), "Daily review", "Read the notes.",
                "custom-review@1", TaskSchedules.Frequency.DAILY, null, null, "01:00", "UTC");
        create(initial, input);
        editSkill(1, false);

        var restarted = at("2030-01-07T02:00:00Z");
        restarted.dispatchDue();
        var result = restarted.list(OWNER, 0).items().getFirst();
        assertThat(result.state()).isEqualTo("BLOCKED");
        assertThat(result.blockedReason()).isEqualTo("SKILL_UNAVAILABLE");
        assertThat(taskCount()).isZero();
    }

    private void editSkill(int expectedVersion, boolean enabled) {
        transactions.executeWithoutResult(status -> skills.saveCatalogue(OWNER,
                new SkillFiles.CatalogueEdit("custom-review", expectedVersion, enabled, "Review", "Read and summarize.")));
    }

    private TaskSchedules at(String instant) {
        return new TaskSchedules(jdbc, transactionManager, new WebConsoleSecurityService("owner", "synthetic-password"),
                boundary, work, skills, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private TaskSchedules.View create(TaskSchedules schedules, TaskSchedules.Create input) {
        return transactions.execute(status -> schedules.create(OWNER, input));
    }

    private int taskCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Integer.class);
    }
}
