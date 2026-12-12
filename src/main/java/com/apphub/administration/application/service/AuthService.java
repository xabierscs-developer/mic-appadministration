package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public class AuthService implements AuthUseCase {
    private final Repositories.Users users;
    private final Repositories.CiTokens tokens;
    private final PasswordHasherPort hasher;
    private final AuditLog audit;
    private final Clock clock;
    private final RateLimiter ipFailures;
    private final RateLimiter accountFailures;
    private final RateLimiter reauthAttempts;
    private final String dummyHash;

    public AuthService(Repositories.Users users, Repositories.CiTokens tokens, PasswordHasherPort hasher, AuditLog audit, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.hasher = hasher;
        this.audit = audit;
        this.clock = clock;
        this.ipFailures = new RateLimiter(5, Duration.ofMinutes(1), Duration.ofMinutes(1), clock);
        this.accountFailures = new RateLimiter(10, Duration.ofMinutes(15), Duration.ofMinutes(15), clock);
        this.reauthAttempts = new RateLimiter(5, Duration.ofMinutes(1), Duration.ofMinutes(1), clock);
        this.dummyHash = hasher.hash(UUID.randomUUID().toString());
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    @Override
    public Actor login(String username, String password, String ip, String requestId) {
        Actor anonymous = new Actor(Actor.Type.USER, "anonymous", username == null ? "?" : username, Role.VIEWER, Role.VIEWER,
            Role.VIEWER, Set.of(), Set.of(), ip, requestId);
        String ipKey = ip == null ? "unknown" : ip;
        String account = username == null ? "" : username.toLowerCase(Locale.ROOT);
        if (!ipFailures.allowed(ipKey) || !accountFailures.allowed(account)) {
            audit.record(anonymous, "session.login", "user:" + account, "denied", Map.of("reason", "rate-limited"));
            throw new AdministrationException(AdministrationException.Reason.TOO_MANY_REQUESTS, "Espera antes de volver a intentarlo.");
        }
        Optional<Models.User> found = account.isEmpty() ? Optional.empty() : users.findByUsername(account);
        boolean ok = hasher.matches(password == null ? "" : password, found.map(Models.User::passwordHash).orElse(dummyHash))
            && found.isPresent() && found.get().active();
        if (!ok) {
            ipFailures.record(ipKey);
            accountFailures.record(account);
            audit.record(anonymous, "session.login", "user:" + account, "failure", Map.of("reason", "invalid-credentials"));
            throw AdministrationException.unauthorized("Credenciales incorrectas.");
        }
        ipFailures.reset(ipKey);
        accountFailures.reset(account);
        Models.User user = found.get();
        users.touchLogin(user.id(), clock.instant());
        Actor actor = toActor(user, ip, requestId);
        audit.success(actor, "session.login", "user:" + user.username());
        return actor;
    }

    @Override
    public Actor authenticateUser(String userId, String ip, String requestId) {
        Models.User user = users.findById(userId).filter(Models.User::active)
            .orElseThrow(() -> AdministrationException.unauthorized("La sesión ya no es válida."));
        return toActor(user, ip, requestId);
    }

    @Override
    public Actor authenticateToken(String secret, String ip, String requestId) {
        Models.CiToken token = tokens.findByHash(sha256(secret == null ? "" : secret)).orElse(null);
        Instant now = clock.instant();
        if (token == null || token.revoked() || (token.expiresAt() != null && !token.expiresAt().isAfter(now))) {
            throw AdministrationException.unauthorized("Token inválido, revocado o caducado.");
        }
        tokens.touch(token.id(), now);
        return Actor.ciToken(token.id(), token.name(), token.scopes(), token.deploymentIds(), ip, requestId);
    }

    @Override
    public void reauthenticate(Actor actor, String password) {
        if (!actor.isUser()) throw AdministrationException.forbidden("Solo un usuario puede reautenticarse.");
        if (!reauthAttempts.allowed(actor.id())) {
            audit.record(actor, "session.reauth", "user:" + actor.name(), "denied", Map.of("reason", "rate-limited"));
            throw new AdministrationException(AdministrationException.Reason.TOO_MANY_REQUESTS, "Demasiados intentos de reautenticación.");
        }
        Models.User user = users.findById(actor.id()).orElseThrow(() -> AdministrationException.unauthorized("Sesión no válida."));
        if (password == null || !hasher.matches(password, user.passwordHash())) {
            reauthAttempts.record(actor.id());
            audit.failure(actor, "session.reauth", "user:" + actor.name(), "invalid-credentials");
            throw AdministrationException.unauthorized("Reautenticación incorrecta.");
        }
        reauthAttempts.reset(actor.id());
    }

    @Override
    public void logout(Actor actor) { audit.success(actor, "session.logout", "user:" + actor.name()); }

    @Override
    public void bootstrapAdmin(String password) {
        if (users.count() > 0) return;
        if (password == null || password.length() < 12) {
            throw new IllegalStateException("No hay usuarios: configura ADMIN_PASSWORD (o ADMIN_PASSWORD_FILE) con al menos 12 caracteres.");
        }
        users.insert(new Models.User(UUID.randomUUID().toString(), "admin", hasher.hash(password), Role.ADMIN, null, null,
            true, clock.instant(), null));
    }

    static Actor toActor(Models.User user, String ip, String requestId) {
        return Actor.user(user.id(), user.username(), user.role(), user.preRole(), user.proRole(), ip, requestId);
    }
}