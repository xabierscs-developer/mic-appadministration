package com.apphub.administration.domain;

import java.util.List;

/** Catálogo de aplicaciones (propiedad del executor) y vistas derivadas. */
public final class Catalog {
    private Catalog() {}

    public record Capabilities(boolean start, boolean stop, boolean restart, boolean pause, boolean rollback) {
        public static Capabilities all() { return new Capabilities(true, true, true, false, true); }

        public boolean allows(String action) {
            return switch (action) {
                case "start" -> start;
                case "stop", "shutdown" -> stop;
                case "restart" -> restart;
                case "pause", "unpause" -> pause;
                case "rollback" -> rollback;
                default -> true;
            };
        }
    }

    public record DependencyRef(String app, String environment, boolean required) {}

    /** {@code project} es el proyecto compose que declara el executor (etiqueta de metricas); puede ser null. */
    public record DeploymentDef(String app, String environment, boolean autostart, Capabilities capabilities, String project) {
        public DeploymentDef(String app, String environment, boolean autostart, Capabilities capabilities) {
            this(app, environment, autostart, capabilities, null);
        }

        public String composeProject() { return project == null || project.isBlank() ? app + "-" + environment : project; }

        public String id() { return app + ":" + environment; }
    }

    public record AppDef(String id, String name, String repository, List<DependencyRef> dependsOn, List<DeploymentDef> deployments) {}

    public record CatalogDeployment(String id, String environment, String state, String health, String version, String imageDigest,
                                    java.time.Instant deployedAt, Capabilities capabilities, String activeOperationId,
                                    java.time.Instant observedAt) {}

    public record CatalogApplication(String id, String name, String repository, List<DependencyRef> dependsOn,
                                     List<CatalogDeployment> deployments) {}

    public record ServiceView(String name, String state) {}

    public record DeploymentView(String appId, String environment, String state, List<ServiceView> services,
                                 java.time.Instant observedAt, Capabilities capabilities, String image, String activeOperationId) {}

    public record ApplicationView(String id, String name, List<DeploymentView> deployments) {}

    public record DependencyGraph(String app, String environment, List<DependencyRef> dependsOn, List<DependencyRef> dependents,
                                  List<List<String>> startOrder, List<List<String>> stopOrder) {}

    public record HealthCheck(String name, String service, String status, String detail, Integer latencyMs, java.time.Instant checkedAt) {}

    public record HealthReport(String deploymentId, String status, List<HealthCheck> checks, java.time.Instant observedAt) {}

    public record EnvironmentStatus(String environment, String state, int activeServices, Double cpuPercent, Long memoryBytes,
                                    java.time.Instant activatedAt, java.time.Instant expiresAt, String activeOperationId) {}
}
