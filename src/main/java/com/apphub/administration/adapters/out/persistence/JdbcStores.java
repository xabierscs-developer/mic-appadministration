package com.apphub.administration.adapters.out.persistence;

import com.apphub.administration.application.port.out.Repositories;
import com.apphub.administration.domain.Models;
import com.apphub.administration.domain.Role;
import com.apphub.administration.domain.Validation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Implementaciones SQLite (JDBC) de los puertos de persistencia. */
public final class JdbcStores {
    private JdbcStores() {}

    static Long ts(Instant instant) { return instant == null ? null : instant.toEpochMilli(); }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    static Role role(String value) { return value == null ? null : Role.parse(value); }

    static Set<String> csv(String value) {
        return value == null || value.isBlank() ? new TreeSet<>() : new TreeSet<>(Arrays.asList(value.split(",")));
    }

    static String json(ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    static <T> T parse(ObjectMapper mapper, String text, TypeReference<T> type) {
        try {
            return mapper.readValue(text, type);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    public static class Users implements Repositories.Users {
        private final JdbcClient db;

        public Users(JdbcClient db) { this.db = db; }

        private static Models.User map(ResultSet rs, int row) throws SQLException {
            return new Models.User(rs.getString("id"), rs.getString("username"), rs.getString("password_hash"), Role.parse(rs.getString("role")),
                role(rs.getString("perm_pre")), role(rs.getString("perm_pro")), rs.getInt("active") == 1, instant(rs, "created_at"),
                instant(rs, "last_login_at"));
        }

        @Override public long count() { return db.sql("SELECT COUNT(*) FROM users").query(Long.class).single(); }

        @Override public Optional<Models.User> findById(String id) {
            return db.sql("SELECT * FROM users WHERE id = ?").param(id).query(Users::map).optional();
        }

        @Override public Optional<Models.User> findByUsername(String username) {
            return db.sql("SELECT * FROM users WHERE username = ?").param(username).query(Users::map).optional();
        }

        @Override public Models.Page<Models.User> list(int limit, String cursor) {
            String raw = Validation.decodeCursor(cursor);
            List<Models.User> rows;
            if (raw == null) {
                rows = db.sql("SELECT * FROM users ORDER BY created_at, id LIMIT ?").param(limit + 1).query(Users::map).list();
            } else {
                String[] parts = raw.split("\\|", 2);
                rows = db.sql("SELECT * FROM users WHERE (created_at, id) > (?, ?) ORDER BY created_at, id LIMIT ?")
                    .param(parseLong(parts[0])).param(parts.length > 1 ? parts[1] : "").param(limit + 1).query(Users::map).list();
            }
            boolean more = rows.size() > limit;
            List<Models.User> page = more ? rows.subList(0, limit) : rows;
            Models.User last = page.isEmpty() ? null : page.get(page.size() - 1);
            return new Models.Page<>(new ArrayList<>(page), more ? Validation.encodeCursor(last.createdAt().toEpochMilli() + "|" + last.id()) : null);
        }

        @Override public void insert(Models.User u) {
            db.sql("INSERT INTO users (id, username, password_hash, role, perm_pre, perm_pro, active, created_at, last_login_at) VALUES (?,?,?,?,?,?,?,?,?)")
                .params(u.id(), u.username(), u.passwordHash(), u.role().wire(), u.preRole() == null ? null : u.preRole().wire(),
                    u.proRole() == null ? null : u.proRole().wire(), u.active() ? 1 : 0, ts(u.createdAt()), ts(u.lastLoginAt())).update();
        }

        @Override public void update(Models.User u) {
            db.sql("UPDATE users SET password_hash = ?, role = ?, perm_pre = ?, perm_pro = ?, active = ? WHERE id = ?")
                .params(u.passwordHash(), u.role().wire(), u.preRole() == null ? null : u.preRole().wire(),
                    u.proRole() == null ? null : u.proRole().wire(), u.active() ? 1 : 0, u.id()).update();
        }

        @Override public void touchLogin(String id, Instant at) {
            db.sql("UPDATE users SET last_login_at = ? WHERE id = ?").params(ts(at), id).update();
        }

        @Override public long countActiveAdmins() {
            return db.sql("SELECT COUNT(*) FROM users WHERE role = 'admin' AND active = 1").query(Long.class).single();
        }
    }

    static long parseLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException error) {
            throw com.apphub.administration.domain.AdministrationException.invalid("Cursor inválido.");
        }
    }

    public static class CiTokens implements Repositories.CiTokens {
        private final JdbcClient db;

        public CiTokens(JdbcClient db) { this.db = db; }

        private static Models.CiToken map(ResultSet rs, int row) throws SQLException {
            return new Models.CiToken(rs.getString("id"), rs.getString("name"), rs.getString("prefix"), rs.getString("token_hash"),
                csv(rs.getString("scopes")), csv(rs.getString("deployment_ids")), rs.getString("created_by"), instant(rs, "created_at"),
                instant(rs, "expires_at"), instant(rs, "last_used_at"), rs.getInt("revoked") == 1);
        }

        @Override public void insert(Models.CiToken t) {
            db.sql("INSERT INTO ci_tokens (id, name, prefix, token_hash, scopes, deployment_ids, created_by, created_at, expires_at, last_used_at, revoked) VALUES (?,?,?,?,?,?,?,?,?,?,0)")
                .params(t.id(), t.name(), t.prefix(), t.tokenHash(), String.join(",", t.scopes()), String.join(",", t.deploymentIds()),
                    t.createdBy(), ts(t.createdAt()), ts(t.expiresAt()), ts(t.lastUsedAt())).update();
        }

        @Override public Optional<Models.CiToken> findByHash(String hash) {
            return db.sql("SELECT * FROM ci_tokens WHERE token_hash = ?").param(hash).query(CiTokens::map).optional();
        }

        @Override public Optional<Models.CiToken> findById(String id) {
            return db.sql("SELECT * FROM ci_tokens WHERE id = ?").param(id).query(CiTokens::map).optional();
        }

        @Override public List<Models.CiToken> list() {
            return db.sql("SELECT * FROM ci_tokens ORDER BY created_at DESC").query(CiTokens::map).list();
        }

        @Override public void revoke(String id) { db.sql("UPDATE ci_tokens SET revoked = 1 WHERE id = ?").param(id).update(); }

        @Override public void touch(String id, Instant at) { db.sql("UPDATE ci_tokens SET last_used_at = ? WHERE id = ?").params(ts(at), id).update(); }
    }

    public static class Operations implements Repositories.Operations {
        private final JdbcClient db;
        private final ObjectMapper mapper;

        public Operations(JdbcClient db, ObjectMapper mapper) {
            this.db = db;
            this.mapper = mapper;
        }

        private Models.Operation map(ResultSet rs, int row) throws SQLException {
            String error = rs.getString("error_json");
            return new Models.Operation(rs.getString("id"), Models.Scope.valueOf(rs.getString("scope")), rs.getString("app_id"),
                rs.getString("environment"), rs.getString("action"), rs.getString("release_id"), rs.getString("status"),
                rs.getString("requested_by"), instant(rs, "created_at"), instant(rs, "finished_at"),
                error == null ? null : parse(mapper, error, new TypeReference<Models.Problem>() {}), rs.getString("output"),
                rs.getString("executor_operation_id"), rs.getString("rolled_back_to"));
        }

        @Override public void insert(Models.StoredOperation s) {
            Models.Operation o = s.operation();
            db.sql("INSERT INTO operations (id, scope, app_id, environment, action, release_id, status, requested_by, created_at, finished_at, error_json, output, executor_operation_id, rolled_back_to, idempotency_key, request_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
                .params(o.id(), o.scope().name(), o.appId(), o.environment(), o.action(), o.releaseId(), o.status(), o.requestedBy(),
                    ts(o.createdAt()), ts(o.finishedAt()), o.error() == null ? null : json(mapper, o.error()), o.output(),
                    o.executorOperationId(), o.rolledBackTo(), s.idempotencyKey(), s.requestHash()).update();
        }

        @Override public void update(Models.Operation o) {
            db.sql("UPDATE operations SET status = ?, finished_at = ?, error_json = ?, output = ?, executor_operation_id = ?, rolled_back_to = ? WHERE id = ?")
                .params(o.status(), ts(o.finishedAt()), o.error() == null ? null : json(mapper, o.error()), o.output(),
                    o.executorOperationId(), o.rolledBackTo(), o.id()).update();
        }

        @Override public Optional<Models.Operation> find(String id) {
            return db.sql("SELECT * FROM operations WHERE id = ?").param(id).query(this::map).optional();
        }

        @Override public Optional<Models.StoredOperation> findByIdempotency(String key, String requestedBy, String appId, String environment) {
            return db.sql("SELECT * FROM operations WHERE idempotency_key = ? AND requested_by = ? AND app_id = ? AND environment = ?")
                .params(key, requestedBy, appId, environment)
                .query((rs, row) -> new Models.StoredOperation(map(rs, row), rs.getString("idempotency_key"), rs.getString("request_hash")))
                .optional();
        }

        @Override public List<Models.Operation> active() {
            return db.sql("SELECT * FROM operations WHERE status IN ('queued','running')").query(this::map).list();
        }

        @Override public Optional<Models.Operation> activeFor(Models.Scope scope, String appId, String environment) {
            return db.sql("SELECT * FROM operations WHERE scope = ? AND app_id = ? AND environment = ? AND status IN ('queued','running') LIMIT 1")
                .params(scope.name(), appId, environment).query(this::map).optional();
        }

        @Override public Optional<Models.Operation> latestHost(String action) {
            return db.sql("SELECT * FROM operations WHERE scope = 'HOST' AND action = ? ORDER BY created_at DESC LIMIT 1")
                .param(action).query(this::map).optional();
        }

        @Override public boolean hasImported(String id) {
            return db.sql("SELECT COUNT(*) FROM operations WHERE id = ?").param(id).query(Long.class).single() > 0;
        }
    }

    public static class Releases implements Repositories.Releases {
        private final JdbcClient db;

        public Releases(JdbcClient db) { this.db = db; }

        private static Models.Release map(ResultSet rs, int row) throws SQLException {
            return new Models.Release(rs.getString("id"), rs.getString("deployment_id"), rs.getString("image"), rs.getString("previous_image"),
                rs.getString("git_sha"), rs.getString("ref"), rs.getString("run_url"), rs.getString("kind"), rs.getString("status"),
                rs.getString("requested_by"), rs.getString("operation_id"), instant(rs, "created_at"), instant(rs, "finished_at"));
        }

        @Override public void insert(Models.Release r) {
            db.sql("INSERT INTO releases (id, deployment_id, image, previous_image, git_sha, ref, run_url, kind, status, requested_by, operation_id, created_at, finished_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)")
                .params(r.id(), r.deploymentId(), r.image(), r.previousImage(), r.gitSha(), r.ref(), r.runUrl(), r.kind(), r.status(),
                    r.requestedBy(), r.operationId(), ts(r.createdAt()), ts(r.finishedAt())).update();
        }

        @Override public void update(Models.Release r) {
            db.sql("UPDATE releases SET status = ?, finished_at = ? WHERE id = ?").params(r.status(), ts(r.finishedAt()), r.id()).update();
        }

        @Override public Optional<Models.Release> find(String id) {
            return db.sql("SELECT * FROM releases WHERE id = ?").param(id).query(Releases::map).optional();
        }

        @Override public Optional<Models.Release> findByOperation(String operationId) {
            return db.sql("SELECT * FROM releases WHERE operation_id = ?").param(operationId).query(Releases::map).optional();
        }

        @Override public Optional<Models.Release> current(String deploymentId) {
            return db.sql("SELECT * FROM releases WHERE deployment_id = ? AND status = 'succeeded' ORDER BY finished_at DESC, created_at DESC LIMIT 1")
                .param(deploymentId).query(Releases::map).optional();
        }

        @Override public Models.Page<Models.Release> list(String deploymentId, int limit, String cursor) {
            String raw = Validation.decodeCursor(cursor);
            List<Models.Release> rows;
            if (raw == null) {
                rows = db.sql("SELECT * FROM releases WHERE deployment_id = ? ORDER BY created_at DESC, id DESC LIMIT ?")
                    .params(deploymentId, limit + 1).query(Releases::map).list();
            } else {
                String[] parts = raw.split("\\|", 2);
                rows = db.sql("SELECT * FROM releases WHERE deployment_id = ? AND (created_at, id) < (?, ?) ORDER BY created_at DESC, id DESC LIMIT ?")
                    .params(deploymentId, parseLong(parts[0]), parts.length > 1 ? parts[1] : "", limit + 1).query(Releases::map).list();
            }
            boolean more = rows.size() > limit;
            List<Models.Release> page = more ? rows.subList(0, limit) : rows;
            Models.Release last = page.isEmpty() ? null : page.get(page.size() - 1);
            return new Models.Page<>(new ArrayList<>(page), more ? Validation.encodeCursor(last.createdAt().toEpochMilli() + "|" + last.id()) : null);
        }

        @Override public List<Models.Release> succeeded(String deploymentId) {
            return db.sql("SELECT * FROM releases WHERE deployment_id = ? AND status = 'succeeded' ORDER BY created_at DESC")
                .param(deploymentId).query(Releases::map).list();
        }
    }

    public static class Audit implements Repositories.Audit {
        private final JdbcClient db;
        private final ObjectMapper mapper;

        public Audit(JdbcClient db, ObjectMapper mapper) {
            this.db = db;
            this.mapper = mapper;
        }

        @Override public void append(Models.AuditRecord r) {
            db.sql("INSERT INTO audit_log (id, occurred_at, actor, actor_type, actor_role, source_ip, action, resource, result, request_id, details_json) VALUES (?,?,?,?,?,?,?,?,?,?,?)")
                .params(r.id(), ts(r.occurredAt()), r.actor(), r.actorType(), r.actorRole(), r.sourceIp(), r.action(), r.resource(),
                    r.result(), r.requestId(), json(mapper, r.details())).update();
        }

        @Override public Models.Page<Models.AuditRecord> list(Models.AuditFilter f, int limit, String cursor) {
            StringBuilder sql = new StringBuilder("SELECT * FROM audit_log WHERE 1=1");
            List<Object> args = new ArrayList<>();
            if (f.actor() != null) { sql.append(" AND actor = ?"); args.add(f.actor()); }
            if (f.action() != null) { sql.append(" AND action = ?"); args.add(f.action()); }
            if (f.resource() != null) { sql.append(" AND resource = ?"); args.add(f.resource()); }
            if (f.result() != null) { sql.append(" AND result = ?"); args.add(f.result()); }
            if (f.from() != null) { sql.append(" AND occurred_at >= ?"); args.add(ts(f.from())); }
            if (f.to() != null) { sql.append(" AND occurred_at <= ?"); args.add(ts(f.to())); }
            String raw = Validation.decodeCursor(cursor);
            if (raw != null) { sql.append(" AND seq < ?"); args.add(parseLong(raw)); }
            sql.append(" ORDER BY seq DESC LIMIT ?");
            args.add(limit + 1);
            List<long[]> seqs = new ArrayList<>();
            List<Models.AuditRecord> rows = db.sql(sql.toString()).params(args).query((rs, row) -> {
                seqs.add(new long[] {rs.getLong("seq")});
                return new Models.AuditRecord(rs.getString("id"), instant(rs, "occurred_at"), rs.getString("actor"), rs.getString("actor_type"),
                    rs.getString("actor_role"), rs.getString("action"), rs.getString("resource"), rs.getString("result"),
                    rs.getString("source_ip"), rs.getString("request_id"),
                    parse(mapper, rs.getString("details_json") == null ? "{}" : rs.getString("details_json"), new TypeReference<Map<String, Object>>() {}));
            }).list();
            boolean more = rows.size() > limit;
            List<Models.AuditRecord> page = more ? new ArrayList<>(rows.subList(0, limit)) : rows;
            return new Models.Page<>(page, more ? Validation.encodeCursor(Long.toString(seqs.get(limit - 1)[0])) : null);
        }
    }

    public static class Alerts implements Repositories.Alerts {
        private final JdbcClient db;
        private final ObjectMapper mapper;

        public Alerts(JdbcClient db, ObjectMapper mapper) {
            this.db = db;
            this.mapper = mapper;
        }

        private Models.Alert map(ResultSet rs, int row) throws SQLException {
            return new Models.Alert(rs.getString("id"), rs.getString("name"), rs.getString("severity"), rs.getString("status"),
                rs.getString("summary"), rs.getString("deployment_id"),
                parse(mapper, rs.getString("labels_json"), new TypeReference<Map<String, String>>() {}), instant(rs, "starts_at"), instant(rs, "ends_at"));
        }

        @Override public Optional<Models.Alert> upsert(Models.Alert a) {
            Optional<Models.Alert> previous = db.sql("SELECT * FROM alerts WHERE id = ?").param(a.id()).query(this::map).optional();
            if (previous.isEmpty()) {
                db.sql("INSERT INTO alerts (id, name, severity, status, summary, deployment_id, labels_json, starts_at, ends_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)")
                    .params(a.id(), a.name(), a.severity(), a.status(), a.summary(), a.deploymentId(), json(mapper, a.labels()),
                        ts(a.startsAt()), ts(a.endsAt()), System.currentTimeMillis()).update();
            } else {
                db.sql("UPDATE alerts SET severity = ?, status = ?, summary = ?, deployment_id = ?, labels_json = ?, ends_at = ?, updated_at = ? WHERE id = ?")
                    .params(a.severity(), a.status(), a.summary(), a.deploymentId(), json(mapper, a.labels()), ts(a.endsAt()),
                        System.currentTimeMillis(), a.id()).update();
            }
            return previous;
        }

        @Override public Models.Page<Models.Alert> list(String status, String severity, int limit, String cursor) {
            StringBuilder sql = new StringBuilder("SELECT * FROM alerts WHERE 1=1");
            List<Object> args = new ArrayList<>();
            if (!status.equals("all")) { sql.append(" AND status = ?"); args.add(status); }
            if (severity != null) { sql.append(" AND severity = ?"); args.add(severity); }
            String raw = Validation.decodeCursor(cursor);
            if (raw != null) {
                String[] parts = raw.split("\\|", 2);
                sql.append(" AND (starts_at, id) < (?, ?)");
                args.add(parseLong(parts[0]));
                args.add(parts.length > 1 ? parts[1] : "");
            }
            sql.append(" ORDER BY starts_at DESC, id DESC LIMIT ?");
            args.add(limit + 1);
            List<Models.Alert> rows = db.sql(sql.toString()).params(args).query(this::map).list();
            boolean more = rows.size() > limit;
            List<Models.Alert> page = more ? new ArrayList<>(rows.subList(0, limit)) : rows;
            Models.Alert last = page.isEmpty() ? null : page.get(page.size() - 1);
            return new Models.Page<>(page, more ? Validation.encodeCursor(last.startsAt().toEpochMilli() + "|" + last.id()) : null);
        }
    }

    public static class Channels implements Repositories.Channels {
        private final JdbcClient db;
        private final ObjectMapper mapper;

        public Channels(JdbcClient db, ObjectMapper mapper) {
            this.db = db;
            this.mapper = mapper;
        }

        private Models.NotificationChannel map(ResultSet rs, int row) throws SQLException {
            int ok = rs.getInt("last_test_ok");
            Boolean lastOk = rs.wasNull() ? null : ok == 1;
            return new Models.NotificationChannel(rs.getString("id"), rs.getString("name"), rs.getString("type"), rs.getInt("enabled") == 1,
                rs.getString("min_severity"), new LinkedHashMap<>(parse(mapper, rs.getString("config_json"), new TypeReference<Map<String, Object>>() {})),
                instant(rs, "created_at"), instant(rs, "last_test_at"), lastOk);
        }

        @Override public void insert(Models.NotificationChannel c) {
            db.sql("INSERT INTO notification_channels (id, name, type, enabled, min_severity, config_json, created_at, last_test_at, last_test_ok) VALUES (?,?,?,?,?,?,?,?,?)")
                .params(c.id(), c.name(), c.type(), c.enabled() ? 1 : 0, c.minSeverity(), json(mapper, c.config()), ts(c.createdAt()),
                    ts(c.lastTestAt()), c.lastTestOk() == null ? null : c.lastTestOk() ? 1 : 0).update();
        }

        @Override public void update(Models.NotificationChannel c) {
            db.sql("UPDATE notification_channels SET name = ?, enabled = ?, min_severity = ?, config_json = ?, last_test_at = ?, last_test_ok = ? WHERE id = ?")
                .params(c.name(), c.enabled() ? 1 : 0, c.minSeverity(), json(mapper, c.config()), ts(c.lastTestAt()),
                    c.lastTestOk() == null ? null : c.lastTestOk() ? 1 : 0, c.id()).update();
        }

        @Override public Optional<Models.NotificationChannel> find(String id) {
            return db.sql("SELECT * FROM notification_channels WHERE id = ?").param(id).query(this::map).optional();
        }

        @Override public List<Models.NotificationChannel> list() {
            return db.sql("SELECT * FROM notification_channels ORDER BY created_at").query(this::map).list();
        }

        @Override public boolean nameExists(String name, String exceptId) {
            return db.sql("SELECT COUNT(*) FROM notification_channels WHERE name = ? AND id <> ?").params(name, exceptId == null ? "" : exceptId)
                .query(Long.class).single() > 0;
        }

        @Override public void delete(String id) { db.sql("DELETE FROM notification_channels WHERE id = ?").param(id).update(); }
    }

    public static class Settings implements Repositories.Settings {
        private final JdbcClient db;

        public Settings(JdbcClient db) { this.db = db; }

        @Override public Optional<String> get(String key) {
            return db.sql("SELECT value FROM settings WHERE key = ?").param(key).query(String.class).optional();
        }

        @Override public void put(String key, String value) {
            db.sql("INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value").params(key, value).update();
        }

        @Override public void remove(String key) { db.sql("DELETE FROM settings WHERE key = ?").param(key).update(); }
    }
}
