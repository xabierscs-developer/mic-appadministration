package com.apphub.administration.adapters.in.web;

import com.apphub.administration.domain.Models;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Vistas JSON del contrato OpenAPI cuando difieren del modelo de dominio. */
public final class Views {
    private Views() {}

    public record OperationView(String id, String appId, String environment, String action, String releaseId, String status,
                                String requestedBy, Instant createdAt, Instant finishedAt, Models.Problem error, String rolledBackTo) {}

    public record HostOperationView(String id, String operation, String status, String requestedBy, Instant createdAt,
                                    Instant finishedAt, String output, Models.Problem error) {}

    public record Permissions(String pre, String pro) {}

    public record UserView(String id, String username, String role, Permissions permissions, boolean active, Instant createdAt,
                           Instant lastLoginAt) {}

    public record CiTokenView(String id, String name, String prefix, List<String> scopes, List<String> deploymentIds, String createdBy,
                              Instant createdAt, Instant expiresAt, Instant lastUsedAt, boolean revoked) {}

    public record CiTokenCreatedView(String id, String name, String prefix, List<String> scopes, List<String> deploymentIds,
                                     String createdBy, Instant createdAt, Instant expiresAt, Instant lastUsedAt, boolean revoked,
                                     String secret) {}

    public record AuditView(String id, Instant occurredAt, String actor, String actorType, String action, String resource,
                            String result, String sourceIp, String requestId, Map<String, Object> details) {}

    public record TestResultView(boolean ok, Instant testedAt, String detail) {}

    public record EventView(String type, Instant occurredAt, Object data) {}

    public record SessionView(String user, String csrfToken) {}

    public static OperationView operation(Models.Operation o) {
        return new OperationView(o.id(), o.appId(), o.environment(), o.action(), o.releaseId(), o.status(), o.requestedBy(),
            o.createdAt(), o.finishedAt(), o.error(), o.rolledBackTo());
    }

    public static HostOperationView host(Models.Operation o) {
        return new HostOperationView(o.id(), o.action(), o.status(), o.requestedBy(), o.createdAt(), o.finishedAt(), o.output(), o.error());
    }

    public static Object anyOperation(Models.Operation o) { return o.scope() == Models.Scope.HOST ? host(o) : operation(o); }

    public static UserView user(Models.User u) {
        return new UserView(u.id(), u.username(), u.role().wire(),
            new Permissions(u.effective("pre").wire(), u.effective("pro").wire()), u.active(), u.createdAt(), u.lastLoginAt());
    }

    public static CiTokenView token(Models.CiToken t) {
        return new CiTokenView(t.id(), t.name(), t.prefix(), List.copyOf(t.scopes()), List.copyOf(t.deploymentIds()), t.createdBy(),
            t.createdAt(), t.expiresAt(), t.lastUsedAt(), t.revoked());
    }

    public static CiTokenCreatedView created(Models.CiToken t, String secret) {
        return new CiTokenCreatedView(t.id(), t.name(), t.prefix(), List.copyOf(t.scopes()), List.copyOf(t.deploymentIds()), t.createdBy(),
            t.createdAt(), t.expiresAt(), t.lastUsedAt(), t.revoked(), secret);
    }

    public static AuditView audit(Models.AuditRecord r) {
        return new AuditView(r.id(), r.occurredAt(), r.actor(), r.actorType(), r.action(), r.resource(), r.result(), r.sourceIp(),
            r.requestId(), r.details());
    }

    /** Convierte el dato de un evento interno a su representación del contrato. */
    public static Object eventData(Object data) {
        if (data instanceof Models.Operation operation) return anyOperation(operation);
        return data;
    }

    public static <T, R> Models.Page<R> page(Models.Page<T> page, java.util.function.Function<T, R> mapper) {
        return new Models.Page<>(page.items().stream().map(mapper).toList(), page.nextCursor());
    }

}
