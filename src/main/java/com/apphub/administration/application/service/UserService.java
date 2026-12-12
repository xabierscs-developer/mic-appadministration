package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class UserService implements UserUseCase {
    private final Repositories.Users users;
    private final PasswordHasherPort hasher;
    private final AuditLog audit;
    private final Clock clock;

    public UserService(Repositories.Users users, PasswordHasherPort hasher, AuditLog audit, Clock clock) {
        this.users = users;
        this.hasher = hasher;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public Models.User me(Actor actor) {
        audit.requireViewer(actor);
        return users.findById(actor.id()).orElseThrow(() -> AdministrationException.unauthorized("Sesión no válida."));
    }

    @Override
    public Models.Page<Models.User> list(Actor actor, Integer limit, String cursor) {
        audit.require(actor, Role.ADMIN, null, "user.list", "users");
        return users.list(Validation.limit(limit), cursor);
    }

    @Override
    public Models.User get(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "user.get", "user:" + id);
        return users.findById(Validation.uuid(id)).orElseThrow(() -> AdministrationException.notFound("Usuario inexistente."));
    }

    @Override
    public synchronized Models.User create(Actor actor, NewUser input) {
        audit.require(actor, Role.ADMIN, null, "user.create", "users");
        Validation.username(input.username());
        Validation.password(input.password());
        Role role = Role.parse(input.role());
        Role pre = input.pre() == null ? null : Role.parse(input.pre());
        Role pro = input.pro() == null ? null : Role.parse(input.pro());
        if (users.findByUsername(input.username()).isPresent()) throw AdministrationException.conflict("El usuario ya existe.");
        Models.User user = new Models.User(UUID.randomUUID().toString(), input.username(), hasher.hash(input.password()), role, pre, pro,
            true, clock.instant(), null);
        users.insert(user);
        audit.success(actor, "user.create", "user:" + user.username(), Map.of("role", role.wire()));
        return user;
    }

    @Override
    public synchronized Models.User update(Actor actor, String id, UserChange change) {
        audit.require(actor, Role.ADMIN, null, "user.update", "user:" + id);
        Models.User current = users.findById(Validation.uuid(id)).orElseThrow(() -> AdministrationException.notFound("Usuario inexistente."));
        Role role = change.role() == null ? current.role() : Role.parse(change.role());
        Role pre = change.pre() == null ? current.preRole() : Role.parse(change.pre());
        Role pro = change.pro() == null ? current.proRole() : Role.parse(change.pro());
        boolean active = change.active() == null ? current.active() : change.active();
        String hash = current.passwordHash();
        if (change.password() != null) {
            Validation.password(change.password());
            hash = hasher.hash(change.password());
        }
        boolean wasAdmin = current.active() && current.role() == Role.ADMIN;
        if (wasAdmin && (role != Role.ADMIN || !active) && users.countActiveAdmins() <= 1) {
            audit.failure(actor, "user.update", "user:" + current.username(), "last-admin");
            throw AdministrationException.conflict("No se puede degradar ni desactivar al último administrador.");
        }
        Models.User next = new Models.User(current.id(), current.username(), hash, role, pre, pro, active, current.createdAt(), current.lastLoginAt());
        users.update(next);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("role", role.wire());
        details.put("active", active);
        details.put("passwordChanged", change.password() != null);
        audit.success(actor, "user.update", "user:" + current.username(), details);
        return next;
    }
}