package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class HostService implements HostUseCase {
    private final Repositories.Operations operations;
    private final RuntimePort runtime;
    private final MetricsPort metrics;
    private final AuthUseCase auth;
    private final OperationRunner runner;
    private final AuditLog audit;
    private final Clock clock;
    private final Duration staleAfter;

    public HostService(Repositories.Operations operations, RuntimePort runtime, MetricsPort metrics, AuthUseCase auth,
                       OperationRunner runner, AuditLog audit, Clock clock, Duration staleAfter) {
        this.operations = operations;
        this.runtime = runtime;
        this.metrics = metrics;
        this.auth = auth;
        this.runner = runner;
        this.audit = audit;
        this.clock = clock;
        this.staleAfter = staleAfter;
    }

    @Override
    public Models.Operation create(Actor actor, String idempotencyKey, String operation, String confirm, String reauthPassword) {
        String resource = "host:" + operation;
        String action = "host.operation." + operation;
        audit.require(actor, Role.ADMIN, null, action, resource);
        String key = Validation.idempotencyKey(idempotencyKey);
        if (operation == null || !Validation.HOST_OPERATIONS.contains(operation)) throw AdministrationException.invalid("Operación de host inválida.");
        if (!operation.equals(confirm)) throw AdministrationException.invalid("confirm debe coincidir con la operación.");
        auth.reauthenticate(actor, reauthPassword);
        try {
            Models.Operation result = runner.submit(actor, Models.Scope.HOST, "host", "", operation, key, operation, () ->
                new OperationRunner.Prepared(null, runner.direct(requestId -> runtime.submitHostOperation(operation, requestId)), null));
            audit.success(actor, action, resource, Map.of("operationId", result.id()));
            return result;
        } catch (AdministrationException error) {
            audit.failure(actor, action, resource, error.reason().name());
            throw error;
        }
    }

    @Override
    public Models.Operation get(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "host.operation.get", "host-operation:" + id);
        return operations.find(Validation.uuid(id)).filter(op -> op.scope() == Models.Scope.HOST)
            .orElseThrow(() -> AdministrationException.notFound("Operación inexistente."));
    }

    @Override
    public Models.BackupStatus backupStatus(Actor actor) {
        audit.requireViewer(actor);
        Models.Operation last = operations.latestHost("run-backup").orElse(null);
        String lastOperation = last == null ? null : last.id();
        if (!metrics.configured()) return new Models.BackupStatus(false, "unknown", null, null, null, null, lastOperation);
        Optional<Models.BackupMetrics> found;
        try {
            found = metrics.backupMetrics();
        } catch (AdministrationException error) {
            return new Models.BackupStatus(true, "unknown", null, null, null, null, lastOperation);
        }
        if (found.isEmpty() || found.get().lastSuccess() == null) {
            return new Models.BackupStatus(true, "never", null, null, null, null, lastOperation);
        }
        Models.BackupMetrics data = found.get();
        long age = Math.max(0, Duration.between(data.lastSuccess(), clock.instant()).getSeconds());
        String status = last != null && "failed".equals(last.status()) && last.createdAt().isAfter(data.lastSuccess()) ? "failed"
            : age > staleAfter.getSeconds() ? "stale" : "ok";
        return new Models.BackupStatus(true, status, data.lastSuccess(), age, data.sizeBytes(), data.lastRestoreTest(), lastOperation);
    }
}
