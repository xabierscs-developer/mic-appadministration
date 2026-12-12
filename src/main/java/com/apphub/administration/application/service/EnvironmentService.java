package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class EnvironmentService implements EnvironmentUseCase {
    private static final String PLATFORM = "platform";
    private static final String ACTIVATED = "env.pre.activatedAt";
    private static final String EXPIRES = "env.pre.expiresAt";
    private static final String STATE = "env.pre.state";
    private final CatalogProvider catalog;
    private final RuntimePort runtime;
    private final Repositories.Operations operations;
    private final Repositories.Settings settings;
    private final OperationRunner runner;
    private final EventPublisherPort events;
    private final AuditLog audit;
    private final Clock clock;

    public EnvironmentService(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations,
                              Repositories.Settings settings, OperationRunner runner, EventPublisherPort events,
                              AuditLog audit, Clock clock) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.operations = operations;
        this.settings = settings;
        this.runner = runner;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public List<Catalog.EnvironmentStatus> list(Actor actor) {
        audit.requireViewer(actor);
        return List.of(status("pre"), status("pro"));
    }

    private Catalog.EnvironmentStatus status(String environment) {
        int active = 0;
        double cpu = 0;
        long memory = 0;
        boolean observed = false;
        boolean statsOk = true;
        for (Catalog.DeploymentDef def : catalog.deployments(environment)) {
            try {
                Models.RuntimeStatus status = runtime.status(def.id());
                observed = true;
                active += (int) status.services().stream().filter(s -> "running".equals(s.state())).count();
                try {
                    for (Models.ServiceStats stats : runtime.stats(def.id())) {
                        cpu += stats.cpuPercent();
                        memory += stats.memoryBytes();
                    }
                } catch (AdministrationException error) {
                    statsOk = false;
                }
            } catch (AdministrationException error) {
                statsOk = false;
            }
        }
        Optional<Models.Operation> running = operations.activeFor(Models.Scope.ENVIRONMENT, PLATFORM, environment);
        String state = running.map(op -> op.action().equals("activate") ? "activating" : "deactivating")
            .orElse(!observed ? "unknown" : active > 0 ? "active" : "inactive");
        boolean pre = environment.equals("pre");
        return new Catalog.EnvironmentStatus(environment, state, active, statsOk && observed ? cpu : null, statsOk && observed ? memory : null,
            pre ? instant(ACTIVATED) : null, pre ? instant(EXPIRES) : null, running.map(Models.Operation::id).orElse(null));
    }

    private Instant instant(String key) { return settings.get(key).map(v -> Instant.ofEpochMilli(Long.parseLong(v))).orElse(null); }

    @Override
    public Models.Operation activatePre(Actor actor, String idempotencyKey, Integer ttlMinutes) {
        audit.require(actor, Role.OPERATOR, "pre", "environment.pre.activate", "environment:pre");
        String key = Validation.idempotencyKey(idempotencyKey);
        if (ttlMinutes != null && (ttlMinutes < 5 || ttlMinutes > 10080)) throw AdministrationException.invalid("ttlMinutes debe estar entre 5 y 10080.");
        try {
            Models.Operation operation = runner.submit(actor, Models.Scope.ENVIRONMENT, PLATFORM, "pre", "activate", key,
                "activate|" + ttlMinutes, () -> new OperationRunner.Prepared(null, op -> orchestrate(op, true, ttlMinutes), null));
            audit.success(actor, "environment.pre.activate", "environment:pre", Map.of("operationId", operation.id(),
                "ttlMinutes", ttlMinutes == null ? "none" : ttlMinutes));
            return operation;
        } catch (AdministrationException error) {
            audit.failure(actor, "environment.pre.activate", "environment:pre", error.reason().name());
            throw error;
        }
    }

    @Override
    public Models.Operation deactivatePre(Actor actor, String idempotencyKey) {
        audit.require(actor, Role.OPERATOR, "pre", "environment.pre.deactivate", "environment:pre");
        String key = Validation.idempotencyKey(idempotencyKey);
        try {
            Models.Operation operation = runner.submit(actor, Models.Scope.ENVIRONMENT, PLATFORM, "pre", "deactivate", key,
                "deactivate", () -> new OperationRunner.Prepared(null, op -> orchestrate(op, false, null), null));
            audit.success(actor, "environment.pre.deactivate", "environment:pre", Map.of("operationId", operation.id()));
            return operation;
        } catch (AdministrationException error) {
            audit.failure(actor, "environment.pre.deactivate", "environment:pre", error.reason().name());
            throw error;
        }
    }

    /** Activa o desactiva los despliegues {@code autostart} de PRE respetando el orden topológico de dependsOn. */
    private Models.RuntimeOperation orchestrate(Models.Operation operation, boolean activate, Integer ttlMinutes) {
        catalog.invalidate();
        List<String> ids = catalog.deployments("pre").stream().filter(Catalog.DeploymentDef::autostart).map(Catalog.DeploymentDef::id).toList();
        DependencyResolver resolver = catalog.resolver();
        List<List<String>> levels = activate ? resolver.startOrder(ids) : resolver.stopOrder(ids);
        settings.put(STATE, activate ? "activating" : "deactivating");
        for (List<String> level : levels) {
            List<String> submitted = new ArrayList<>();
            for (String id : level) {
                String target = activate ? "running" : "stopped";
                Models.RuntimeStatus status = runtime.status(id);
                if (target.equals(status.state())) continue;
                String requestId = UUID.nameUUIDFromBytes((operation.id() + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                submitted.add(runtime.submitAction(id, activate ? "start" : "stop", requestId));
            }
            for (String executorId : submitted) {
                Models.RuntimeOperation result = runner.await(executorId);
                if (!"succeeded".equals(result.state())) return result;
            }
        }
        Instant now = clock.instant();
        if (activate) {
            settings.put(STATE, "active");
            settings.put(ACTIVATED, Long.toString(now.toEpochMilli()));
            if (ttlMinutes != null) settings.put(EXPIRES, Long.toString(now.plus(Duration.ofMinutes(ttlMinutes)).toEpochMilli()));
            else settings.remove(EXPIRES);
        } else {
            settings.put(STATE, "inactive");
            settings.remove(ACTIVATED);
            settings.remove(EXPIRES);
        }
        events.publish("environment.changed", "pre", status("pre"));
        return new Models.RuntimeOperation("succeeded", activate ? "PRE activado" : "PRE desactivado", null, now, null);
    }

    @Override
    public void expireDue() {
        Instant expires = instant(EXPIRES);
        if (expires == null || expires.isAfter(clock.instant())) return;
        if (operations.activeFor(Models.Scope.ENVIRONMENT, PLATFORM, "pre").isPresent()) return;
        Actor system = Actor.system();
        try {
            deactivatePre(system, UUID.randomUUID().toString());
            audit.success(system, "environment.pre.expire", "environment:pre");
        } catch (AdministrationException error) {
            audit.failure(system, "environment.pre.expire", "environment:pre", error.getMessage());
        }
    }
}