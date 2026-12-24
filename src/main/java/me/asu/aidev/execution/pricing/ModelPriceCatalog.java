package me.asu.aidev.execution.pricing;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Keeps recent price observations in memory and records estimates against actual usage. */
@Service
public class ModelPriceCatalog {
    public record Rule(String id, String model, String currency, String tier,
                       long fromMs, Long untilMs, String zone, Set<String> days,
                       String start, String end, Set<String> onlyDates, Set<String> excludedDates,
                       String calendarFrom, String calendarUntil, long input, long cached, long output, Boolean cacheWriteIncluded,
                       Long cacheWrite, Long minContext, Long maxContext) {}
    public record Snapshot(String id, String provider, String sourceUrl, String contentSha256,
                           String parserVersion, long observedMs, List<Rule> rules) {}
    public record Cursor(long startedMs, String attemptId, String requestId) {}
    public record BackfillResult(int calculated, Cursor next) {}
    private record Published(Snapshot snapshot, List<PriceSchedule.Rate> rates) {}

    private static final int MAX_RECENT_SNAPSHOTS = 8;
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final Map<String,List<Published>> snapshots = new ConcurrentHashMap<>();

    public ModelPriceCatalog(AuthorityRepository repo, AuthorityBoundary boundary) {
        this.repo = repo;
        this.boundary = boundary;
    }

    public synchronized void publish(Snapshot input) {
        validate(input);
        var rules = input.rules().stream().map(rule -> new Rule(rule.id(), rule.model(), rule.currency(), rule.tier(),
                rule.fromMs(), rule.untilMs(), rule.zone(), Set.copyOf(rule.days()), rule.start(), rule.end(),
                Set.copyOf(rule.onlyDates()), Set.copyOf(rule.excludedDates()), rule.calendarFrom(), rule.calendarUntil(),
                rule.input(), rule.cached(), rule.output(), rule.cacheWriteIncluded(), rule.cacheWrite(),
                rule.minContext(), rule.maxContext())).sorted(Comparator.comparing(Rule::id)).toList();
        var snapshot = new Snapshot(input.id(), input.provider(), input.sourceUrl(), input.contentSha256(),
                input.parserVersion(), input.observedMs(), rules);
        for (var published : snapshots.values()) {
            for (var item : published) {
                if (!item.snapshot().id().equals(snapshot.id())) continue;
                if (!item.snapshot().equals(snapshot)) throw new IllegalStateException("PRICE_SNAPSHOT_ID_CONFLICT");
                return;
            }
        }
        var updated = new java.util.ArrayList<>(snapshots.getOrDefault(snapshot.provider(), List.of()));
        updated.add(new Published(snapshot, rules.stream().map(rule -> rate(snapshot.provider(), rule)).toList()));
        updated.sort(Comparator.comparingLong((Published item) -> item.snapshot().observedMs())
                .thenComparing(item -> item.snapshot().id()));
        snapshots.put(snapshot.provider(), List.copyOf(updated.subList(Math.max(0, updated.size()-MAX_RECENT_SNAPSHOTS), updated.size())));
    }

    Snapshot latest(String provider) {
        var recent = snapshots.get(provider);
        return recent == null ? null : recent.getLast().snapshot();
    }

    Map<String,String> heads() {
        return snapshots.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey, entry -> entry.getValue().getLast().snapshot().id()));
    }

    /** Fills only unestimated completed API calls; never rewrites old estimates or budgets. */
    @Transactional
    public BackfillResult backfill(String provider, int limit, Cursor cursor) {
        text(provider, 64);
        if (limit < 1 || limit > 500) throw new IllegalArgumentException("PRICE_BACKFILL_LIMIT_INVALID");
        if (cursor != null) { text(cursor.attemptId(), 128); text(cursor.requestId(), 128); }
        var recent = snapshots.get(provider);
        if (recent == null) return new BackfillResult(0, null);
        boundary.lock();
        var calls = repo.jdbc().queryForList("""
            SELECT u.* FROM model_usage_request u WHERE u.provider=? AND u.started_ms>=? AND u.state='COMPLETED'
              AND u.connection_kind='API_KEY' AND u.price_scope='TEXT_ONLY' AND u.service_tier<>'unknown' AND NOT EXISTS
                (SELECT 1 FROM model_usage_estimate e WHERE e.attempt_id=u.attempt_id AND e.request_id=u.request_id)
              AND (u.started_ms>? OR (u.started_ms=? AND u.attempt_id>?)
                   OR (u.started_ms=? AND u.attempt_id=? AND u.request_id>?))
              ORDER BY u.started_ms,u.attempt_id,u.request_id LIMIT ?
            """, provider, recent.getFirst().snapshot().observedMs(), cursor == null ? -1L : cursor.startedMs(), cursor == null ? -1L : cursor.startedMs(),
                    cursor == null ? "" : cursor.attemptId(), cursor == null ? -1L : cursor.startedMs(),
                    cursor == null ? "" : cursor.attemptId(), cursor == null ? "" : cursor.requestId(), limit);
        int count = 0;
        for (var call : calls) {
            long started = number(call, "started_ms");
            var published = recent.reversed().stream().filter(item -> item.snapshot().observedMs() <= started)
                    .findFirst().orElseThrow();
            var rates = published.rates();
            String model = string(call, "model"), tier = string(call, "service_tier");
            var currencies = rates.stream().filter(r -> r.model().equals(model) && r.tier().equals(tier))
                    .map(PriceSchedule.Rate::currency).collect(Collectors.toSet());
            if (currencies.size() != 1) continue;
            String currency = currencies.iterator().next();
            Long inputTokens = number(call, "input_tokens");
            var usage = new PriceSchedule.Usage(inputTokens, number(call, "cached_tokens"),
                    number(call, "output_tokens"), number(call, "cache_write_tokens"));
            var request = new PriceSchedule.Request(provider, model, currency, tier,
                    Instant.ofEpochMilli(started), inputTokens, usage, false);
            PriceSchedule.Estimate estimate;
            try { estimate = PriceSchedule.estimate(request, rates); }
            catch (ArithmeticException | IllegalArgumentException unpriceable) { continue; }
            if (estimate.status() != PriceSchedule.Status.ESTIMATED) continue;
            repo.jdbc().update("INSERT INTO model_usage_estimate VALUES(?,?,?,?,?,?,?,?)",
                    call.get("attempt_id"), call.get("request_id"), 1L, published.snapshot().id(), estimate.priceVersion(),
                    currency, estimate.microUnits(), System.currentTimeMillis());
            count++;
        }
        Cursor next = null;
        if (calls.size() == limit) {
            var last = calls.getLast();
            next = new Cursor(number(last, "started_ms"), string(last, "attempt_id"), string(last, "request_id"));
        }
        return new BackfillResult(count, next);
    }

    void validate(Snapshot snapshot) {
        Objects.requireNonNull(snapshot); text(snapshot.id(), 128); text(snapshot.provider(), 64);
        text(snapshot.sourceUrl(), 2048); text(snapshot.parserVersion(), 128);
        if (snapshot.contentSha256() == null || !snapshot.contentSha256().matches("[0-9a-f]{64}")
                || snapshot.observedMs() < 1 || snapshot.rules() == null || snapshot.rules().isEmpty()
                || snapshot.rules().size() > 2000 || snapshot.rules().stream().anyMatch(Objects::isNull)
                || snapshot.rules().stream().map(Rule::id).distinct().count() != snapshot.rules().size())
            throw new IllegalArgumentException("PRICE_SNAPSHOT_INVALID");
        for (Rule rule : snapshot.rules()) {
            text(rule.id(), 128); text(rule.model(), 200); text(rule.currency(), 16); text(rule.tier(), 64);
            if (rule.fromMs() < 1 || rule.days() == null || rule.onlyDates() == null || rule.excludedDates() == null || rule.cacheWriteIncluded() == null)
                throw new IllegalArgumentException("PRICE_RULE_INVALID");
            rate(snapshot.provider(), rule);
        }
    }

    private static PriceSchedule.Rate rate(String provider, Rule rule) {
        return new PriceSchedule.Rate(rule.id(), provider, rule.model(), rule.currency(), rule.tier(),
                Instant.ofEpochMilli(rule.fromMs()), rule.untilMs() == null ? null : Instant.ofEpochMilli(rule.untilMs()),
                ZoneId.of(rule.zone()), rule.days().stream().map(DayOfWeek::valueOf).collect(Collectors.toSet()),
                time(rule.start()), time(rule.end()), dates(rule.onlyDates()), dates(rule.excludedDates()),
                date(rule.calendarFrom()), date(rule.calendarUntil()), rule.input(), rule.cached(), rule.output(),
                rule.cacheWriteIncluded(), rule.cacheWrite(), rule.minContext(), rule.maxContext());
    }

    private static LocalTime time(String value) { return value == null ? null : LocalTime.parse(value); }
    private static LocalDate date(String value) { return value == null ? null : LocalDate.parse(value); }
    private static Set<LocalDate> dates(java.util.Collection<String> values) {
        return values.stream().map(LocalDate::parse).collect(Collectors.toSet());
    }
    private static String string(Map<String,Object> row, String key) { return (String)row.get(key); }
    private static Long number(Map<String,Object> row, String key) {
        return row.get(key) == null ? null : ((Number)row.get(key)).longValue();
    }
    private static void text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max) throw new IllegalArgumentException("PRICE_IDENTITY_INVALID");
    }
}
