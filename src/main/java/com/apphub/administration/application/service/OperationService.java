package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class OperationService implements OperationUseCase {
    private final CatalogProvider catalog;
    private final RuntimePort runtime;
    private final Repositories.Operations operations;
    private final OperationRunner runner;
    private final AuditLog audit;

    public OperationService(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations,
                            OperationRunner runner, AuditLog audit) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.operations = operations;
        this.runner = runner;
        this.audit = audit;
    }

    @Override
    public Accepted create(Actor actor, DeploymentId id, String action, String idempotencyKey) {
        String resource = "deployment:" + id;
        if (action == null || !Validation.DEPLOYMENT_ACTIONS.contains(action)) throw AdministrationException.invalid("Acción inválida.");
        audit.require(actor, Role.lifecycleRole(id.environment()), id.environment(), "deployment." + action, resource);
        String key = Validation.idempotencyKey(idempotencyKey);
        Catalog.DeploymentDef def = catalog.deployment(id);
        List<String> warnings = new ArrayList<>();
        try {
            Models.Operation operation = runner.submit(actor, Models.Scope.DEPLOYMENT, id.app(), id.environment(), action, key, action, () -> {
                if (!def.capabilities().allows(action)) throw AdministrationException.conflict("El despliegue no admite la acción " + action + ".");
                Models.RuntimeStatus status = runtime.status(id.toString());
                switch (action) {
                    case "restart" -> {
                        if (!List.of("running", "degraded").contains(status.state())) {
                            throw AdministrationException.conflict("Para reiniciar, el despliegue debe estar arrancado.");
                        }
                    }
                    case "pause" -> {
                        if (!"running".equals(status.state()) && !"degraded".equals(status.state())) {
                            throw AdministrationException.conflict("Solo se puede pausar un despliegue arrancado.");
                        }
                    }
                    case "unpause" -> {
                        if (!"paused".equals(status.state())) throw AdministrationException.conflict("El despliegue no está pausado.");
                    }
                    default -> { }
                }
                if (action.equals("stop") || action.equals("shutdown")) {
                    catalog.resolver().dependents(id.toString()).forEach(ref -> warnings.add(ref.app() + ":" + ref.environment()));
                }
                return new OperationRunner.Prepared(null, runner.direct(requestId -> runtime.submitAction(id.toString(), action, requestId)), null);
            });
            audit.success(actor, "deployment." + action, resource, warnings.isEmpty() ? Map.of("operationId", operation.id())
                : Map.of("operationId", operation.id(), "dependents", warnings));
            return new Accepted(operation, warnings);
        } catch (AdministrationException error) {
            audit.failure(actor, "deployment." + action, resource, error.reason().name());
            throw error;
        }
    }

    @Override
    public Models.Operation get(Actor actor, DeploymentId id, String operationId) {
        if (actor.isCi()) {
            if (!actor.canReleaseTo(id)) {
                audit.record(actor, "deployment.operation.read", "deployment:" + id, "denied", Map.of("reason", "scope"));
                throw AdministrationException.forbidden("El token no cubre este despliegue.");
            }
        }
        return operations.find(Validation.uuid(operationId))
            .filter(op -> op.scope() != Models.Scope.HOST && op.appId().equals(id.app()) && op.environment().equals(id.environment()))
            .orElseThrow(() -> AdministrationException.notFound("Operación inexistente en este despliegue."));
    }
}
