package me.asu.aidev.execution.pricing;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.GuardContract.Lease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class ModelUsageLedgerTest {
    @TempDir Path temp;
    private JdbcTemplate db;
    private ModelUsageLedger ledger;
    private AuthorityRepository repo;
    private AuthorityBoundary boundary;
    private final Lease lease = new Lease("worker", "attempt", "lease");

    @BeforeEach void setUp() {
        var datasource = new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("ledger.db"));
        db = new JdbcTemplate(datasource);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(datasource);
        db.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('worker','fixture',1,'ACTIVE',1,1,1)
                """);
        db.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('task','EXTERNAL_WORK','RUNNING','user-task','web:admin',1,1,1)
                """);
        db.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,started_at_epoch_ms)
                VALUES('attempt','task',1,'worker','lease','RUNNING',1,100)
                """);
        repo = new AuthorityRepository(db);
        boundary = new AuthorityBoundary(repo);
        ledger = new ModelUsageLedger(repo, boundary);
    }

    private ModelUsageLedger.Start start(String request, String tier) {
        return new ModelUsageLedger.Start(lease, request, "openai", "model", "responses", "task", "API_KEY", "TEXT_ONLY", tier, 100);
    }
    private ModelUsageLedger.Terminal terminal(String request, String tier) {
        return new ModelUsageLedger.Terminal(lease, request, "COMPLETED", 200, 10L, 0L, 2L, null, tier);
    }

    @Test void recordsOnlyProviderReportedEffectiveTier() {
        assertThrows(IllegalArgumentException.class, () -> ledger.start("task", start("bad", "default")));
        ledger.start("task", start("known", "unknown"));
        ledger.finish("task", terminal("known", "priority"));
        ledger.finish("task", terminal("known", "priority"));
        ledger.start("task", start("known", "unknown"));
        assertEquals("priority", db.queryForObject("SELECT service_tier FROM model_usage_request WHERE request_id='known'", String.class));
    }

    @Test void missingOrAutomaticEffectiveTierRemainsUnknown() {
        ledger.start("task", start("missing", "unknown"));
        assertThrows(IllegalArgumentException.class, () -> ledger.finish("task", terminal("missing", "auto")));
        ledger.finish("task", terminal("missing", null));
        assertEquals("unknown", db.queryForObject("SELECT service_tier FROM model_usage_request WHERE request_id='missing'", String.class));
    }

    @Test void priceCacheIsProcessLocalAndOnlyCalculatedCostsAreStored() {
        ledger.start("task", start("known", "unknown"));
        ledger.finish("task", terminal("known", "priority"));
        ledger.start("task", new ModelUsageLedger.Start(lease, "pre-observation", "openai", "model",
                "responses", "task", "API_KEY", "TEXT_ONLY", "unknown", 49));
        ledger.finish("task", terminal("pre-observation", "priority"));

        var catalog = new ModelPriceCatalog(repo, boundary);
        var rate = new ModelPriceCatalog.Rule("rate", "model", "USD", "priority", 50L, null,
                "UTC", Set.of(), null, null, Set.of(), Set.of(), null, null,
                1_000_000, 0, 2_000_000, true, null, null, null);
        catalog.publish(new ModelPriceCatalog.Snapshot("snapshot", "openai", "https://example.com/price",
                "a".repeat(64), "fixture", 50L, List.of(rate)));
        assertEquals(1, catalog.backfill("openai", 20, null).calculated());
        assertEquals("known", db.queryForObject("SELECT request_id FROM model_usage_estimate", String.class));
        assertEquals(14L, db.queryForObject("SELECT cost_micros FROM model_usage_estimate", Long.class));
        assertEquals(0, db.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name GLOB 'model_price_*'", Integer.class));

        var restarted = new ModelPriceCatalog(repo, boundary);
        assertTrue(restarted.heads().isEmpty());
        assertEquals(0, restarted.backfill("openai", 20, null).calculated());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM model_usage_estimate", Integer.class));
    }
}
