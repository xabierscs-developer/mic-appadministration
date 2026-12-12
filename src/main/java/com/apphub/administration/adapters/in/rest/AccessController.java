package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.SecurityHeadersFilter;
import com.apphub.administration.adapters.in.web.Views;
import com.apphub.administration.application.port.in.AuthUseCase;
import com.apphub.administration.application.port.in.CiTokenUseCase;
import com.apphub.administration.application.port.in.UserUseCase;
import com.apphub.administration.domain.Actor;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Models;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/administration/v1")
public class AccessController {
    public record LoginBody(String password, String username) {}

    public record PermissionsBody(String pre, String pro) {}

    public record UserCreateBody(String username, String password, String role, PermissionsBody permissions) {}

    public record UserPatchBody(String role, PermissionsBody permissions, Boolean active, String password) {}

    public record CiTokenBody(String name, List<String> scopes, Instant expiresAt, List<String> deploymentIds) {}

    private static final Duration SESSION = Duration.ofHours(8);
    private final AuthUseCase auth;
    private final UserUseCase users;
    private final CiTokenUseCase tokens;
    private final Clock clock;
    private final boolean secureCookie;
    private final SecureRandom random = new SecureRandom();

    public AccessController(AuthUseCase auth, UserUseCase users, CiTokenUseCase tokens, Clock clock,
                            @Value("${admin.cookie-secure}") boolean secureCookie) {
        this.auth = auth;
        this.users = users;
        this.tokens = tokens;
        this.clock = clock;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/session")
    Views.SessionView login(@RequestBody LoginBody body, HttpServletRequest request) {
        String requestId = String.valueOf(request.getAttribute(SecurityHeadersFilter.REQUEST_ID));
        if (body == null || body.password() == null || body.password().isBlank()) throw AdministrationException.invalid("Falta la contraseña.");
        Actor actor = auth.login(body.username() == null ? "admin" : body.username(), body.password(), request.getRemoteAddr(), requestId);
        HttpSession old = request.getSession(false);
        if (old != null) old.invalidate();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String csrf = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        HttpSession session = request.getSession(true);
        session.setMaxInactiveInterval((int) SESSION.toSeconds());
        session.setAttribute(AccessInterceptor.USER_ID, actor.id());
        session.setAttribute(AccessInterceptor.CSRF, csrf);
        session.setAttribute(AccessInterceptor.EXPIRES_AT, clock.instant().plus(SESSION));
        return new Views.SessionView(actor.name(), csrf);
    }

    @GetMapping("/session")
    Views.SessionView session(HttpServletRequest request) {
        Actor actor = AccessInterceptor.actor(request);
        return new Views.SessionView(actor.name(), String.valueOf(request.getSession(false).getAttribute(AccessInterceptor.CSRF)));
    }

    @DeleteMapping("/session")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        auth.logout(AccessInterceptor.actor(request));
        request.getSession(false).invalidate();
        ResponseCookie cookie = ResponseCookie.from("admin_session", "").httpOnly(true).secure(secureCookie).sameSite("Strict")
            .path("/api/administration/v1").maxAge(0).build();
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build();
    }

    @GetMapping("/me")
    Views.UserView me(HttpServletRequest request) { return Views.user(users.me(AccessInterceptor.actor(request))); }

    @GetMapping("/users")
    Models.Page<Views.UserView> list(@RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor,
                                     HttpServletRequest request) {
        return Views.page(users.list(AccessInterceptor.actor(request), limit, cursor), Views::user);
    }

    @PostMapping("/users")
    ResponseEntity<Views.UserView> create(@RequestBody UserCreateBody body, HttpServletRequest request) {
        PermissionsBody p = body.permissions();
        Models.User user = users.create(AccessInterceptor.actor(request), new UserUseCase.NewUser(body.username(), body.password(), body.role(),
            p == null ? null : p.pre(), p == null ? null : p.pro()));
        return ResponseEntity.created(URI.create("/api/administration/v1/users/" + user.id())).body(Views.user(user));
    }

    @GetMapping("/users/{userId}")
    Views.UserView get(@PathVariable String userId, HttpServletRequest request) {
        return Views.user(users.get(AccessInterceptor.actor(request), userId));
    }

    @PatchMapping("/users/{userId}")
    Views.UserView update(@PathVariable String userId, @RequestBody UserPatchBody body, HttpServletRequest request) {
        PermissionsBody p = body.permissions();
        return Views.user(users.update(AccessInterceptor.actor(request), userId, new UserUseCase.UserChange(body.role(),
            p == null ? null : p.pre(), p == null ? null : p.pro(), body.active(), body.password())));
    }

    @GetMapping("/ci-tokens")
    List<Views.CiTokenView> tokens(HttpServletRequest request) {
        return tokens.list(AccessInterceptor.actor(request)).stream().map(Views::token).toList();
    }

    @PostMapping("/ci-tokens")
    ResponseEntity<Views.CiTokenCreatedView> createToken(@RequestBody CiTokenBody body, HttpServletRequest request) {
        CiTokenUseCase.Created created = tokens.create(AccessInterceptor.actor(request), body.name(),
            body.scopes() == null ? Set.of() : Set.copyOf(body.scopes()), body.expiresAt(),
            body.deploymentIds() == null ? Set.of() : Set.copyOf(body.deploymentIds()));
        return ResponseEntity.status(201).body(Views.created(created.token(), created.secret()));
    }

    @DeleteMapping("/ci-tokens/{tokenId}")
    ResponseEntity<Void> revoke(@PathVariable String tokenId, HttpServletRequest request) {
        tokens.revoke(AccessInterceptor.actor(request), tokenId);
        return ResponseEntity.noContent().build();
    }
}
