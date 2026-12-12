package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class ReleaseService implements ReleaseUseCase {
    private final CatalogProvider catalog;
    private final Repositories.Releases releases;
    private final RuntimePort runtime;
    private final OperationRunner runner;
    private final AuditLog audit;
    private final Clock clock;
    private final RateLimiter rateLimiter;

    public ReleaseService(CatalogProvider catalog, Repositories.Releases releases, RuntimePort runtime, OperationRunner runner,
                          AuditLog audit, Clock clock) {
        this.catalog = catalog;
        this.releases = releases;
        this.runtime = runtime;
        this.runner = runner;
        this.audit = audit;
        this.clock = clock;
        this.rateLimiter = new RateLimiter(30, Duration.ofMinutes(1), Duration.ZERO, clock);
    }

    private void authorizeRelease(Actor actor, DeploymentId id, String action) {
        String resource = "deployment:" + id;
        if (actor.isCi()) {
            if (!actor.canReleaseTo(id)) {
                audit.record(actor, action, resource, "denied", Map.of("reason", "scope"));
                throw AdministrationException.forbidden("El token no cubre este despliegue.");
            }
        } else {
            audit.require(actor, Role.releaseRole(), id.environment(), action, resource);
        }
        if (!rateLimiter.tryAcquire(actor.id())) {
            throw new AdministrationException(AdministrationException.Reason.TOO_MANY_REQUESTS, "Demasiadas peticiones de release.");
        }
    }

    @Override
    public OperationUseCase.Accepted release(Actor actor, DeploymentId id, String idempotencyKey, ReleaseCommand command) {
        String resource = "deployment:" + id;
        authorizeRelease(actor, id, "deployment.release");
        String key = Validation.idempotencyKey(idempotencyKey);
        Validation.image(command.image());
        Validation.gitSha(command.gitSha());
        if (command.ref() == null || command.ref().isBlank() || command.ref().length() > 255) throw AdministrationException.invalid("ref inválido.");
        if (command.runUrl() != null && (command.runUrl().length() > 500 || !command.runUrl().matches("^https?://\\S+$"))) {
            throw AdministrationException.invalid("runUrl inválida.");
        }
        catalog.deployment(id);
        String hash = String.join("|", command.image(), command.gitSha(), command.ref(), String.valueOf(command.runUrl()));
        try {
            Models.Operation operation = runner.submit(actor, Models.Scope.DEPLOYMENT, id.app(), id.environment(), "release", key, hash, () -> {
                String releaseId = UUID.randomUUID().toString();
                String previous = releases.current(id.toString()).map(Models.Release::image).orElse(null);
                return new OperationRunner.Prepared(releaseId,
                    runner.direct(requestId -> runtime.submitRelease(id.toString(), command.image(), requestId)),
                    op -> releases.insert(new Models.Release(releaseId, id.toString(), command.image(), previous, command.gitSha(),
                        command.ref(), command.runUrl(), "release", "queued", actor.name(), op.id(), clock.instant(), null)));
            });
            audit.success(actor, "deployment.release", resource, Map.of("operationId", operation.id(), "image", command.image(),
                "gitSha", command.gitSha()));
            return new OperationUseCase.Accepted(operation, List.of());
        } catch (AdministrationException error) {
            audit.failure(actor, "deployment.release", resource, error.reason().name());
            throw error;
        }
    }

    @Override
    public OperationUseCase.Accepted rollback(Actor actor, DeploymentId id, String idempotencyKey, String releaseId, String reason) {
        String resource = "deployment:" + id;
        authorizeRelease(actor, id, "deployment.rollback");
        String key = Validation.idempotencyKey(idempotencyKey);
        if (releaseId != null) Validation.uuid(releaseId);
        if (reason != null && reason.length() > 500) throw AdministrationException.invalid("reason demasiado largo.");
        Catalog.DeploymentDef def = catalog.deployment(id);
        try {
            Models.Operation operation = runner.submit(actor, Models.Scope.DEPLOYMENT, id.app(), id.environment(), "rollback", key,
                "rollback|" + releaseId, () -> {
                    if (!def.capabilities().rollback()) throw AdministrationException.conflict("El despliegue no admite rollback.");
                    Models.Release current = releases.current(id.toString()).orElse(null);
                    String target;
                    if (releaseId != null) {
                        Models.Release chosen = releases.find(releaseId.toLowerCase(Locale.ROOT)).filter(r -> r.deploymentId().equals(id.toString()))
                            .orElseThrow(() -> AdministrationException.notFound("Release inexistente en este despliegue."));
                        if (!"succeeded".equals(chosen.status()) && !"rolled_back".equals(chosen.status())) {
                            throw AdministrationException.conflict("Solo se puede volver a una release desplegada con éxito.");
                        }
                        target = chosen.image();
                    } else {
                        if (current == null || current.previousImage() == null) throw AdministrationException.conflict("No hay release anterior.");
                        target = current.previousImage();
                    }
                    if (current != null && target.equals(current.image())) throw AdministrationException.conflict("Esa imagen ya es la vigente.");
                    String newId = UUID.randomUUID().toString();
                    String previous = current == null ? null : current.image();
                    return new OperationRunner.Prepared(newId,
                        runner.direct(requestId -> runtime.submitRollback(id.toString(), target, requestId)),
                        op -> releases.insert(new Models.Release(newId, id.toString(), target, previous, null,
                            reason == null ? null : "rollback: " + reason, null, "rollback", "queued", actor.name(), op.id(), clock.instant(), null)));
                });
            audit.success(actor, "deployment.rollback", resource, Map.of("operationId", operation.id()));
            return new OperationUseCase.Accepted(operation, List.of());
        } catch (AdministrationException error) {
            audit.failure(actor, "deployment.rollback", resource, error.reason().name());
            throw error;
        }
    }

    @Override
    public Models.Page<Models.Release> list(Actor actor, DeploymentId id, Integer limit, String cursor) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        return releases.list(id.toString(), Validation.limit(limit), cursor);
    }
}