package me.asu.aidev.execution.pricing;

import jakarta.annotation.PreDestroy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Runs a bounded public-source observation after startup and every 24 hours. */
@Component
public class ModelPriceCollectionScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(ModelPriceCollectionScheduler.class);
    private final ModelPriceCollectorProcess collector;
    private static final List<String> PROVIDERS = List.of("openai", "deepseek");
    private record Result(String status, String failure, long time) {}

    private final Map<String,Result> results = new ConcurrentHashMap<>();
    private final Set<String> collecting = ConcurrentHashMap.newKeySet();
    private final ModelPriceCatalog prices;
    private final ModelPriceObservationPublisher publisher;
    private final boolean enabled;
    private final AtomicBoolean started = new AtomicBoolean();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "model-price-collection"); thread.setDaemon(true); return thread;
    });

    public ModelPriceCollectionScheduler(ModelPriceCollectorProcess collector, ModelPriceCatalog prices,
            ModelPriceObservationPublisher publisher,
            @Value("${aiwde.model-pricing.enabled:true}") boolean enabled) {
        this.collector = collector; this.prices = prices; this.publisher = publisher; this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (enabled && started.compareAndSet(false, true))
            executor.scheduleWithFixedDelay(this::run, 5, TimeUnit.DAYS.toSeconds(1), TimeUnit.SECONDS);
    }

    private void run() {
        for (String provider : PROVIDERS) {
            if (collecting.add(provider)) collect(provider);
        }
    }

    public String retry(String provider) {
        if (!PROVIDERS.contains(provider)) throw new IllegalArgumentException("PRICE_PROVIDER_INVALID");
        if (!enabled) return "DISABLED";
        if (!collecting.add(provider)) return "RUNNING";
        try {
            executor.execute(() -> collect(provider));
            return "QUEUED";
        } catch (RejectedExecutionException stopped) {
            collecting.remove(provider);
            return "UNAVAILABLE";
        }
    }

    public List<Map<String,Object>> status() {
        return PROVIDERS.stream().map(provider -> {
            Map<String,Object> status = new LinkedHashMap<>();
            var result = results.get(provider);
            var latest = prices.latest(provider);
            status.put("provider", provider);
            status.put("status", collecting.contains(provider) ? "RUNNING"
                    : !enabled ? "DISABLED" : result == null ? "PENDING" : result.status());
            if (result != null) {
                status.put("last_attempt_ms", result.time());
                if (result.failure() != null) status.put("failure_code", result.failure());
            }
            if (latest != null) {
                status.put("last_success_ms", latest.observedMs());
                status.put("source_url", latest.sourceUrl());
                status.put("published_rule_count", latest.rules().size());
                status.put("published_snapshot_id", latest.id());
            }
            return status;
        }).toList();
    }

    private void collect(String provider) {
        long started = System.currentTimeMillis();
        try {
            var observation = collector.collect(provider);
            boolean published = publisher.publish(observation);
            results.put(provider, new Result(published ? "OBSERVED" : "OBSERVED_INCOMPLETE", null, started));
        } catch (ModelPriceCollectorProcess.StructureChange failure) {
            results.put(provider, new Result("FAILED", "STRUCTURE_CHANGED", started));
            LOG.warn("Public price source structure changed for {}", provider);
        } catch (RuntimeException failure) {
            String code = switch (String.valueOf(failure.getMessage())) {
                case "PRICE_SOURCE_UNAVAILABLE" -> "SOURCE_UNAVAILABLE";
                case "PRICE_COLLECTOR_UNAVAILABLE", "PRICE_COLLECTOR_TIMEOUT", "PRICE_COLLECTOR_INTERRUPTED" -> "COLLECTOR_UNAVAILABLE";
                default -> "COLLECTOR_REJECTED";
            };
            results.put(provider, new Result("FAILED", code, started));
            LOG.warn("Public price observation for {} failed: {}", provider, code);
        } finally {
            collecting.remove(provider);
        }
    }

    @PreDestroy public void close() { executor.shutdownNow(); }
}
