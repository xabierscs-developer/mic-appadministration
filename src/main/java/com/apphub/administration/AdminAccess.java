package com.apphub.administration;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AdminAccess implements HandlerInterceptor {
    private static final String SESSION = "administrator";
    private final String origin;
    private final String passwordHash;
    private final Pbkdf2PasswordEncoder encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final Map<String, Attempt> attempts = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private record Attempt(int count, Instant until) {}

    public AdminAccess(@Value("${admin.password}") String password,
                       @Value("${admin.origin}") String origin,
                       @Value("${admin.cookie-secure}") boolean secure) {
        if (password.length() < 20 || password.equals("replace-with-a-long-random-password")) {
            throw new IllegalArgumentException("Configura ADMIN_PASSWORD con al menos 20 caracteres.");
        }
        URI uri = URI.create(origin);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null ||
            (uri.getPath() != null && !uri.getPath().isEmpty())) {
            throw new IllegalArgumentException("ADMIN_ORIGIN debe ser un origen sin ruta.");
        }
        if (secure && !"https".equals(uri.getScheme())) {
            throw new IllegalArgumentException("Configura ADMIN_ORIGIN con HTTPS.");
        }
        if (!secure && !(Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()) && "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("Las cookies HTTP se permiten únicamente en desarrollo local.");
        }
        this.origin = origin;
        this.passwordHash = encoder.encode(password);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        boolean write = !request.getMethod().equals("GET");
        if (write && !origin.equals(request.getHeader("Origin"))) {
            throw new ApiException(403, "Origen no autorizado.");
        }
        if (request.getRequestURI().equals("/api/administration/v1/session") && request.getMethod().equals("POST")) return true;
        Models.Session session = current(request);
        if (write && !MessageDigest.isEqual(session.csrfToken().getBytes(StandardCharsets.UTF_8),
                String.valueOf(request.getHeader("X-CSRF-Token")).getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(403, "Token CSRF inválido.");
        }
        return true;
    }

    public synchronized Models.Session login(HttpServletRequest request, String password) {
        Instant now = Instant.now();
        attempts.entrySet().removeIf(entry -> !entry.getValue().until().isAfter(now));
        String client = request.getRemoteAddr();
        Attempt attempt = attempts.getOrDefault(client, new Attempt(0, now.plusSeconds(60)));
        if (attempt.count() >= 5) throw new ApiException(429, "Espera un minuto antes de volver a intentarlo.");
        if (!encoder.matches(password, passwordHash)) {
            attempts.put(client, new Attempt(attempt.count() + 1, attempt.until()));
            throw new ApiException(401, "Contraseña incorrecta.");
        }
        attempts.remove(client);
        HttpSession old = request.getSession(false);
        if (old != null) old.invalidate();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        Models.Session session = new Models.Session("admin", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        HttpSession httpSession = request.getSession(true);
        httpSession.setMaxInactiveInterval(28800);
        httpSession.setAttribute(SESSION, session);
        httpSession.setAttribute("expiresAt", now.plusSeconds(28800));
        return session;
    }

    public Models.Session current(HttpServletRequest request) {
        HttpSession httpSession = request.getSession(false);
        if (httpSession == null || !(httpSession.getAttribute(SESSION) instanceof Models.Session session)) {
            throw new ApiException(401, "Inicia sesión para administrar las aplicaciones.");
        }
        if (!(httpSession.getAttribute("expiresAt") instanceof Instant expires) || !expires.isAfter(Instant.now())) {
            httpSession.invalidate();
            throw new ApiException(401, "La sesión ha caducado. Vuelve a iniciar sesión.");
        }
        return session;
    }
}
