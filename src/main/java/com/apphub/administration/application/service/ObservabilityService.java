package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class ObservabilityService implements ObservabilityUseCase {
    private static final long MAX_POINTS = 11_000;
    private static final Set<String> HOST_METRICS = Set.of("cpu", "memory", "disk", "temperature", "network-rx", "network-tx", "power");
    private static final Set<String> DEPLOYMENT_METRICS = Set.of("cpu", "memory", "network-rx", "network-tx");
    private final CatalogProvider catalog;
    private final RuntimePort runtime;
    private final MetricsPort metrics;
    private final AuditLog audit;
    private final Clock clock;
    private final int maxStreams;
    private final int maxStreamsPerUser;
    private final AtomicInteger streams = new AtomicInteger();
    private final Map<String, Integer> perUser = new HashMap<>();

    public ObservabilityService(CatalogProvider catalog, RuntimePort runtime, MetricsPort metrics, AuditLog audit, Clock clock,
                                int maxStreams, int maxStreamsPerUser) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.metrics = metrics;
        this.audit = audit;
        this.clock = clock;
        this.maxStreams = maxStreams;
        this.maxStreamsPerUser = maxStreamsPerUser;
    }

    @Override
    public Models.HostMetrics hostMetrics(Actor actor) {
        audit.requireViewer(actor);
        Models.HostSample sample = metrics.hostSample();
        Models.HostInfo info = runtime.hostInfo();
        boolean temps = info.temperatures() != null && !info.temperatures().isEmpty();
        return new Models.HostMetrics(clock.instant(), info.uptimeSeconds(), sample.loadAverage(),
            new Models.HostMetrics.Cpu(sample.cpuPercent(), sample.cores()),
            new Models.HostMetrics.Memory(sample.memoryTotal(), sample.memoryUsed(), sample.swapUsed()),
            sample.disks(), sample.network(),
            new Models.HostMetrics.Temperatures(temps, temps ? info.temperatures() : null),
            new Models.HostMetrics.Capacity(info.powerWatts() != null, info.powerWatts(), info.powerWatts() == null ? null : "W"));
    }

    private void checkRange(Instant from, Instant to, int step) {
        if (from == null || to == null || !to.isAfter(from)) throw AdministrationException.invalid("Rango de tiempo inválido.");
        if (step < 5 || step > 86400) throw AdministrationException.invalid("step debe estar entre 5 y 86400.");
        if ((to.getEpochSecond() - from.getEpochSecond()) / step > MAX_POINTS) throw AdministrationException.invalid("La serie superaría 11000 puntos.");
    }

    @Override
    public Models.MetricSeries hostSeries(Actor actor, String metric, Instant from, Instant to, int step) {
        audit.requireViewer(actor);
        if (!HOST_METRICS.contains(metric)) throw AdministrationException.invalid("Métrica inválida.");
        checkRange(from, to, step);
        return safeSeries(() -> metrics.hostSeries(metric, from, to, step), metric, from, to, step);
    }

    @Override
    public Models.MetricSeries deploymentSeries(Actor actor, DeploymentId id, String metric, String service, Instant from, Instant to, int step) {
        audit.requireViewer(actor);
        if (!DEPLOYMENT_METRICS.contains(metric)) throw AdministrationException.invalid("Métrica inválida.");
        checkRange(from, to, step);
        String project = catalog.deployment(id).composeProject();
        return safeSeries(() -> metrics.deploymentSeries(id, project, metric, service, from, to, step), metric, from, to, step);
    }

    private Models.MetricSeries safeSeries(java.util.function.Supplier<Models.MetricSeries> query, String metric, Instant from, Instant to, int step) {
        try {
            return query.get();
        } catch (AdministrationException error) {
            if (error.reason() != AdministrationException.Reason.UNAVAILABLE) throw error;
            return new Models.MetricSeries(metric, null, from, to, step, false, List.of());
        }
    }

    @Override
    public Map<String, Object> deploymentMetrics(Actor actor, DeploymentId id) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deploymentId", id.toString());
        result.put("collectedAt", clock.instant());
        result.put("containers", runtime.stats(id.toString()));
        return result;
    }

    @Override
    public List<Models.LogEntry> logSnapshot(Actor actor, DeploymentId id, Models.LogQuery query) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        List<Models.LogEntry> lines = new ArrayList<>();
        runtime.streamLogs(id.toString(), new Models.LogQuery(query.tail(), query.since(), query.service(), false, query.level()),
            entry -> { if (levelAllows(query.level(), entry.level())) lines.add(entry); }, () -> lines.size() >= 5000);
        return lines;
    }

    @Override
    public LogSession openLogs(Actor actor, DeploymentId id, Models.LogQuery query) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        acquire(actor.id());
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        return new LogSession() {
            @Override
            public void run(Consumer<Models.LogEntry> sink, BooleanSupplier cancelled) {
                runtime.streamLogs(id.toString(), new Models.LogQuery(query.tail(), query.since(), query.service(), true, query.level()),
                    entry -> { if (levelAllows(query.level(), entry.level())) sink.accept(entry); }, cancelled);
            }

            @Override
            public void close() {
                if (released.compareAndSet(false, true)) release(actor.id());
            }
        };
    }

    private synchronized void acquire(String userId) {
        if (streams.get() >= maxStreams || perUser.getOrDefault(userId, 0) >= maxStreamsPerUser) {
            throw new AdministrationException(AdministrationException.Reason.TOO_MANY_REQUESTS, "Demasiados streams de logs abiertos.");
        }
        streams.incrementAndGet();
        perUser.merge(userId, 1, Integer::sum);
    }

    private synchronized void release(String userId) {
        streams.decrementAndGet();
        perUser.computeIfPresent(userId, (k, v) -> v <= 1 ? null : v - 1);
    }

    static boolean levelAllows(String minimum, String level) {
        if (minimum == null) return true;
        List<String> order = List.of("debug", "info", "warn", "error");
        return order.indexOf(level == null ? "info" : level) >= order.indexOf(minimum);
    }
}