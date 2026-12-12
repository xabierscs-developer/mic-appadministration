package com.apphub.administration.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Modelos del dominio. Los valores de estado se mantienen como cadenas con el mismo vocabulario que el contrato. */
public final class Models {
    private Models() {}

    public record Problem(String type, String title, int status, String detail) {
        public static Problem of(int status, String title, String detail) { return new Problem("about:blank", title, status, detail); }
    }

    public record Page<T>(List<T> items, String nextCursor) {}

    public enum Scope { DEPLOYMENT, ENVIRONMENT, HOST }

    public record Operation(String id, Scope scope, String appId, String environment, String action, String releaseId,
                            String status, String requestedBy, Instant createdAt, Instant finishedAt, Problem error,
                            String output, String executorOperationId, String rolledBackTo) {
        public boolean active() { return "queued".equals(status) || "running".equals(status); }

        public Operation with(String newStatus, Instant finished, Problem problem, String newOutput) {
            return new Operation(id, scope, appId, environment, action, releaseId, newStatus, requestedBy, createdAt,
                finished, problem, newOutput == null ? output : newOutput, executorOperationId, rolledBackTo);
        }

        public Operation withExecutorId(String executorId) {
            return new Operation(id, scope, appId, environment, action, releaseId, status, requestedBy, createdAt,
                finishedAt, error, output, executorId, rolledBackTo);
        }

        public Operation withRolledBackTo(String image) {
            return new Operation(id, scope, appId, environment, action, releaseId, status, requestedBy, createdAt,
                finishedAt, error, output, executorOperationId, image);
        }

        public String deploymentId() { return appId + ":" + environment; }
    }

    /** Operación guardada junto a su clave de idempotencia. */
    public record StoredOperation(Operation operation, String idempotencyKey, String requestHash) {}

    public record Release(String id, String deploymentId, String image, String previousImage, String gitSha, String ref,
                          String runUrl, String kind, String status, String requestedBy, String operationId,
                          Instant createdAt, Instant finishedAt) {
        public Release withStatus(String newStatus, Instant finished) {
            return new Release(id, deploymentId, image, previousImage, gitSha, ref, runUrl, kind, newStatus, requestedBy,
                operationId, createdAt, finished);
        }
    }

    public record VersionInfo(String image, String version, String gitSha, Instant firstDeployedAt, Instant lastDeployedAt,
                              String releaseId, boolean current) {}

    public record User(String id, String username, String passwordHash, Role role, Role preRole, Role proRole,
                       boolean active, Instant createdAt, Instant lastLoginAt) {
        public Role effective(String environment) {
            Role specific = "pre".equals(environment) ? preRole : proRole;
            return specific == null ? role : Role.min(role, specific);
        }
    }

    public record CiToken(String id, String name, String prefix, String tokenHash, Set<String> scopes, Set<String> deploymentIds,
                          String createdBy, Instant createdAt, Instant expiresAt, Instant lastUsedAt, boolean revoked) {}

    public record Alert(String id, String name, String severity, String status, String summary, String deploymentId,
                        Map<String, String> labels, Instant startsAt, Instant endsAt) {
        public static int rank(String severity) {
            return switch (severity) { case "critical" -> 2; case "warning" -> 1; default -> 0; };
        }
    }

    public record NotificationChannel(String id, String name, String type, boolean enabled, String minSeverity,
                                      Map<String, Object> config, Instant createdAt, Instant lastTestAt, Boolean lastTestOk) {}

    public record NotificationMessage(String title, String body, String severity, String status) {}

    public record NotificationResult(boolean ok, String detail) {}

    public record AuditRecord(String id, Instant occurredAt, String actor, String actorType, String actorRole, String action,
                              String resource, String result, String sourceIp, String requestId, Map<String, Object> details) {}

    public record AuditFilter(String actor, String action, String resource, Instant from, Instant to, String result) {}

    public record PanelEvent(String id, String type, Instant occurredAt, Object data, String environment) {}

    public record LogEntry(Instant ts, String service, String level, String message) {}

    public record LogQuery(int tail, String since, String service, boolean follow, String level) {}

    public record MetricPoint(Instant t, Double v) {}

    public record MetricSeries(String metric, String unit, Instant from, Instant to, int step, boolean available,
                               List<MetricPoint> points) {}

    public record ServiceStatus(String name, String state, String health, String image, String imageDigest, Instant startedAt, int restarts) {}

    public record RuntimeStatus(String state, List<ServiceStatus> services) {}

    public record RuntimeOperation(String state, String message, Instant startedAt, Instant finishedAt, String rolledBackTo) {
        public boolean finished() { return "succeeded".equals(state) || "failed".equals(state); }
    }

    public record ServiceStats(String service, String container, double cpuPercent, long memoryBytes, Long memoryLimitBytes,
                               Double networkRxBytesPerSec, Double networkTxBytesPerSec) {}

    public record Sensor(String name, double celsius) {}

    public record HostInfo(long uptimeSeconds, List<Sensor> temperatures, Double powerWatts) {}

    public record DiskUsage(String mount, long totalBytes, long usedBytes) {}

    public record NetworkUsage(String iface, double rxBytesPerSec, double txBytesPerSec) {}

    public record HostMetrics(Instant collectedAt, long uptimeSeconds, List<Double> loadAverage, Cpu cpu, Memory memory,
                              List<DiskUsage> disks, List<NetworkUsage> network, Temperatures temperatures, Capacity power) {
        public record Cpu(double usagePercent, int cores) {}
        public record Memory(long totalBytes, long usedBytes, Long swapUsedBytes) {}
        public record Temperatures(boolean available, List<Sensor> sensors) {}
        public record Capacity(boolean available, Double value, String unit) {}
    }

    /** Muestra que devuelve el adaptador de métricas (Prometheus); el uptime, temperaturas y potencia vienen del executor. */
    public record HostSample(List<Double> loadAverage, double cpuPercent, int cores, long memoryTotal, long memoryUsed,
                             Long swapUsed, List<DiskUsage> disks, List<NetworkUsage> network) {}

    public record BackupStatus(boolean configured, String status, Instant lastBackupAt, Long ageSeconds, Long sizeBytes,
                               Instant lastRestoreTestAt, String lastOperationId) {}

    public record BackupMetrics(Instant lastSuccess, Long sizeBytes, Instant lastRestoreTest) {}
}
