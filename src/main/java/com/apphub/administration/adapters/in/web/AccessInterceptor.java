package com.apphub.administration.adapters.in.web;

import com.apphub.administration.application.port.in.AuthUseCase;
import com.apphub.administration.application.service.AuditLog;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Actor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.web.servlet.HandlerInterceptor;

/** Autentica la petición (sesión + CSRF u origen, o token CI bearer) y deja el {@link Actor} en la petición. */
public class AccessInterceptor implements HandlerInterceptor {
    public static final String ACTOR = AccessInterceptor.class.getName() + ".actor";
    public static final String USER_ID = "userId";
    public static final String CSRF = "csrf";
    public static final String EXPIRES_AT = "expiresAt";
    private static final String BASE = "/api/administration/v1";
    private static final Pattern RELEASES = Pattern.compile("^" + BASE + "/deployments/[^/]+/(releases|rollback)$");
    private static final Pattern OPERATION = Pattern.compile("^" + BASE + "/apps/[^/]+/environments/[^/]+/operations/[^/]+$");
    private final AuthUseCase auth;
    private final AuditLog audit;
    private final String origin;
    private final Clock clock;

    public AccessInterceptor(AuthUseCase auth, AuditLog audit, String origin, Clock clock) {
        this.auth = auth;
        this.audit = audit;
        this.origin = origin;
        this.clock = clock;
    }

    public static Actor actor(HttpServletRequest request) {
        Object actor = request.getAttribute(ACTOR);
        if (actor instanceof Actor value) return value;
        throw AdministrationException.unauthorized("Inicia sesión para administrar las aplicaciones.");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        boolean write = !method.equals("GET") && !method.equals("HEAD") && !method.equals("OPTIONS");
        String ip = request.getRemoteAddr();
        String requestId = String.valueOf(request.getAttribute(SecurityHeadersFilter.REQUEST_ID));
        if (path.equals(BASE + "/alerts/webhook/alertmanager")) return true;

        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            Actor token = auth.authenticateToken(authorization.substring(7).trim(), ip, requestId);
            boolean allowed = (method.equals("POST") && RELEASES.matcher(path).matches())
                || (method.equals("GET") && OPERATION.matcher(path).matches());
            if (!allowed) {
                audit.record(token, "access.denied", path, "denied", Map.of("reason", "ci-token-scope"));
                throw AdministrationException.forbidden("El token CI solo puede crear releases, revertir y consultar operaciones de su entorno.");
            }
            request.setAttribute(ACTOR, token);
            return true;
        }

        if (write && !origin.equals(request.getHeader("Origin"))) {
            throw AdministrationException.forbidden("Origen no autorizado.");
        }
        if (path.equals(BASE + "/session") && method.equals("POST")) return true;

        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(USER_ID) instanceof String userId)) {
            throw AdministrationException.unauthorized("Inicia sesión para administrar las aplicaciones.");
        }
        if (!(session.getAttribute(EXPIRES_AT) instanceof Instant expires) || !expires.isAfter(clock.instant())) {
            session.invalidate();
            throw AdministrationException.unauthorized("La sesión ha caducado. Vuelve a iniciar sesión.");
        }
        Actor actor;
        try {
            actor = auth.authenticateUser(userId, ip, requestId);
        } catch (AdministrationException error) {
            session.invalidate();
            throw error;
        }
        if (write) {
            String csrf = String.valueOf(session.getAttribute(CSRF));
            if (!MessageDigest.isEqual(csrf.getBytes(StandardCharsets.UTF_8), String.valueOf(request.getHeader("X-CSRF-Token")).getBytes(StandardCharsets.UTF_8))) {
                audit.record(actor, "access.denied", path, "denied", Map.of("reason", "csrf"));
                throw AdministrationException.forbidden("Token CSRF inválido.");
            }
        }
        request.setAttribute(ACTOR, actor);
        return true;
    }
}
