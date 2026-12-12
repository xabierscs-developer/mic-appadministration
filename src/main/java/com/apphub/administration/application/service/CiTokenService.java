package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.security.SecureRandom;
import java.util.Base64;

public class CiTokenService implements CiTokenUseCase {
    private static final Set<String> SCOPES = Set.of("release:pre", "release:pro");
    private static final Duration MAX_LIFETIME = Duration.ofDays(365);
    private static final Duration DEFAULT_LIFETIME = Duration.ofDays(90);
    private final Repositories.CiTokens tokens;
    private final AuditLog audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CiTokenService(Repositories.CiTokens tokens, AuditLog audit, Clock clock) {
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public List<Models.CiToken> list(Actor actor) {
        audit.require(actor, Role.ADMIN, null, "ci-token.list", "ci-tokens");
        return tokens.list();
    }

    @Override
    public Created create(Actor actor, String name, Set<String> scopes, Instant expiresAt, Set<String> deploymentIds) {
        audit.require(actor, Role.ADMIN, null, "ci-token.create", "ci-tokens");
        if (name == null || name.isBlank() || name.length() > 80) throw AdministrationException.invalid("Nombre inválido.");
        if (scopes == null || scopes.isEmpty() || !SCOPES.containsAll(scopes)) throw AdministrationException.invalid("Scopes inválidos.");
        Instant now = clock.instant();
        Instant expiry = expiresAt == null ? now.plus(DEFAULT_LIFETIME) : expiresAt;
        if (!expiry.isAfter(now) || expiry.isAfter(now.plus(MAX_LIFETIME))) {
            throw AdministrationException.invalid("La caducidad debe ser futura y no superar un año.");
        }
        Set<String> deployments = new TreeSet<>();
        if (deploymentIds != null) deploymentIds.forEach(id -> deployments.add(DeploymentId.parse(id).toString()));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        byte[] prefixBytes = new byte[6];
        random.nextBytes(prefixBytes);
        String prefix = "ci_" + Base64.getUrlEncoder().withoutPadding().encodeToString(prefixBytes);
        String secret = prefix + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Models.CiToken token = new Models.CiToken(UUID.randomUUID().toString(), name, prefix, AuthService.sha256(secret),
            new TreeSet<>(scopes), deployments, actor.name(), now, expiry, null, false);
        tokens.insert(token);
        audit.success(actor, "ci-token.create", "ci-token:" + token.id(), Map.of("name", name, "scopes", List.copyOf(token.scopes())));
        return new Created(token, secret);
    }

    @Override
    public void revoke(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "ci-token.revoke", "ci-token:" + id);
        Models.CiToken token = tokens.findById(Validation.uuid(id)).orElseThrow(() -> AdministrationException.notFound("Token inexistente."));
        tokens.revoke(token.id());
        audit.success(actor, "ci-token.revoke", "ci-token:" + token.id(), Map.of("name", token.name()));
    }
}