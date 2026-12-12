package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Registro de auditoría de solo inserción. Nunca incluir secretos en {@code details}. */
public class AuditLog {
    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);
    private final Repositories.Audit repository;
    private final Clock clock;

    public AuditLog(Repositories.Audit repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public void record(Actor actor, String action, String resource, String result, Map<String, Object> details) {
        try {
            repository.append(new Models.AuditRecord(UUID.randomUUID().toString(), clock.instant(), actor.name(),
                actor.type().wire(), actor.role().wire(), action, resource, result, actor.ip(), actor.requestId(),
                details == null ? Map.of() : details));
        } catch (RuntimeException error) {
            log.error("No se pudo escribir la auditoría de {} ({})", action, error.getClass().getSimpleName());
        }
    }

    public void success(Actor actor, String action, String resource) { record(actor, action, resource, "success", null); }

    public void success(Actor actor, String action, String resource, Map<String, Object> details) {
        record(actor, action, resource, "success", details);
    }

    public void failure(Actor actor, String action, String resource, String reason) {
        record(actor, action, resource, "failure", Map.of("reason", reason));
    }

    /** Exige un rol mínimo (en el entorno si se indica). Un token CI nunca pasa esta comprobación. */
    public void require(Actor actor, Role required, String environment, String action, String resource) {
        Role effective = actor.isCi() ? Role.VIEWER : environment == null ? actor.role() : actor.roleFor(environment);
        if (actor.isCi() || !effective.atLeast(required)) {
            record(actor, action, resource, "denied", Map.of("required", required.wire()));
            throw AdministrationException.forbidden("Permisos insuficientes.");
        }
    }

    /** Lectura: cualquier usuario autenticado; un token CI no puede leer. */
    public void requireViewer(Actor actor) {
        if (actor.isCi()) throw AdministrationException.forbidden("Un token CI solo puede crear releases, revertir y consultar operaciones de su entorno.");
    }
}