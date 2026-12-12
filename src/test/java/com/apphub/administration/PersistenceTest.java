package com.apphub.administration;

import com.apphub.administration.adapters.out.crypto.AesGcmCipher;
import com.apphub.administration.adapters.out.persistence.JdbcStores;
import com.apphub.administration.adapters.out.persistence.LegacyOperationImporter;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.*;

/** Persistencia contra un SQLite temporal real, con el esquema versionado de Flyway. */
class PersistenceTest {
    @TempDir Path directory;
    HikariDataSource dataSource;
    JdbcClient db;
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void open() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("admin.db") + "?journal_mode=WAL&busy_timeout=5000&foreign_keys=true");
        config.setMaximumPoolSize(2);
        dataSource = new HikariDataSource(config);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        db = JdbcClient.create(dataSource);
    }

    @AfterEach
    void close() { dataSource.close(); }

    private Models.Operation operation(String id, String status) {
        return new Models.Operation(id, Models.Scope.DEPLOYMENT, "libreria", "pro", "restart", null, status, "admin",
            Instant.parse("2026-12-12T10:00:00Z"), null, null, null, null, null);
    }

    @Test
    void databaseUsesWalAndTheExpectedTables() {
        assertThat(db.sql("PRAGMA journal_mode").query(String.class).single()).isEqualToIgnoringCase("wal");
        assertThat(db.sql("SELECT name FROM sqlite_master WHERE type = 'table'").query(String.class).list())
            .contains("users", "ci_tokens", "releases", "operations", "audit_log", "alerts", "notification_channels");
    }

    @Test
    void auditLogIsAppendOnly() {
        JdbcStores.Audit audit = new JdbcStores.Audit(db, mapper);
        audit.append(new Models.AuditRecord("a1", Instant.now(), "admin", "user", "admin", "deployment.stop", "deployment:libreria:pro",
            "success", "127.0.0.1", "r1", Map.of("k", "v")));
        assertThat(audit.list(new Models.AuditFilter(null, null, null, null, null, null), 10, null).items()).hasSize(1);
        assertThatThrownBy(() -> db.sql("UPDATE audit_log SET result = 'failure'").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> db.sql("DELETE FROM audit_log").update()).hasMessageContaining("append-only");
    }

    @Test
    void auditPaginationUsesCursorsAndFilters() {
        JdbcStores.Audit audit = new JdbcStores.Audit(db, mapper);
        for (int i = 0; i < 5; i++) {
            audit.append(new Models.AuditRecord("id" + i, Instant.now(), i % 2 == 0 ? "ana" : "bea", "user", "admin", "a", "r", "success", null, null, Map.of()));
        }
        Models.Page<Models.AuditRecord> first = audit.list(new Models.AuditFilter(null, null, null, null, null, null), 2, null);
        assertThat(first.items()).extracting(Models.AuditRecord::id).containsExactly("id4", "id3");
        Models.Page<Models.AuditRecord> second = audit.list(new Models.AuditFilter(null, null, null, null, null, null), 2,
            first.nextCursor());
        assertThat(second.items()).extracting(Models.AuditRecord::id).containsExactly("id2", "id1");
        assertThat(audit.list(new Models.AuditFilter("ana", null, null, null, null, null), 10, null).items()).hasSize(3);
    }

    @Test
    void idempotencyKeyIsUniquePerActorAndDeployment() {
        JdbcStores.Operations operations = new JdbcStores.Operations(db, mapper);
        operations.insert(new Models.StoredOperation(operation("op1", "queued"), "key-1", "restart"));
        assertThat(operations.findByIdempotency("key-1", "admin", "libreria", "pro")).isPresent();
        assertThat(operations.findByIdempotency("key-1", "otro", "libreria", "pro")).isEmpty();
        assertThat(operations.activeFor(Models.Scope.DEPLOYMENT, "libreria", "pro")).isPresent();
        assertThatThrownBy(() -> operations.insert(new Models.StoredOperation(operation("op2", "queued"), "key-1", "restart")))
            .isInstanceOf(Exception.class);
        operations.update(operation("op1", "succeeded").with("succeeded", Instant.now(), null, "ok"));
        assertThat(operations.activeFor(Models.Scope.DEPLOYMENT, "libreria", "pro")).isEmpty();
        assertThat(operations.find("op1").orElseThrow().output()).isEqualTo("ok");
    }

    @Test
    void releasesKeepThePreviousImageAndTheCurrentIsTheLastSuccessful() {
        JdbcStores.Releases releases = new JdbcStores.Releases(db);
        Instant t = Instant.parse("2026-12-12T10:00:00Z");
        releases.insert(new Models.Release("r1", "a:pro", "repo@sha256:1", null, "g", "ref", null, "release", "succeeded", "admin", null, t, t));
        releases.insert(new Models.Release("r2", "a:pro", "repo@sha256:2", "repo@sha256:1", "g", "ref", null, "release", "succeeded", "admin", null,
            t.plusSeconds(60), t.plusSeconds(61)));
        releases.insert(new Models.Release("r3", "a:pro", "repo@sha256:3", "repo@sha256:2", "g", "ref", null, "release", "failed", "admin", null,
            t.plusSeconds(120), t.plusSeconds(121)));
        assertThat(releases.current("a:pro").orElseThrow().id()).isEqualTo("r2");
        assertThat(releases.current("a:pro").orElseThrow().previousImage()).isEqualTo("repo@sha256:1");
        Models.Page<Models.Release> page = releases.list("a:pro", 2, null);
        assertThat(page.items()).extracting(Models.Release::id).containsExactly("r3", "r2");
        assertThat(releases.list("a:pro", 2, page.nextCursor()).items()).extracting(Models.Release::id).containsExactly("r1");
    }

    @Test
    void legacyJsonOperationsAreImportedOnceAndTheFileIsRetired() throws Exception {
        Files.writeString(directory.resolve("operations.json"), """
            [{"key":"11111111-1111-4111-8111-111111111111","operation":{"id":"22222222-2222-4222-8222-222222222222",
            "appId":"libreria-punto-aparte","environment":"pro","action":"start","status":"succeeded","requestedBy":"admin",
            "createdAt":"2026-12-10T09:00:00Z","finishedAt":"2026-12-10T09:01:00Z","error":null}}]
            """);
        JdbcStores.Operations operations = new JdbcStores.Operations(db, mapper);
        LegacyOperationImporter importer = new LegacyOperationImporter(directory, operations, mapper);
        assertThat(importer.importIfPresent()).isEqualTo(1);
        assertThat(Files.exists(directory.resolve("operations.json"))).isFalse();
        assertThat(Files.exists(directory.resolve("operations.json.imported"))).isTrue();
        assertThat(operations.find("22222222-2222-4222-8222-222222222222").orElseThrow().status()).isEqualTo("succeeded");
        assertThat(operations.findByIdempotency("11111111-1111-4111-8111-111111111111", "admin", "libreria-punto-aparte", "pro")).isPresent();
        assertThat(importer.importIfPresent()).isZero();
    }

    @Test
    void usersAndSettingsRoundTrip() {
        JdbcStores.Users users = new JdbcStores.Users(db);
        users.insert(new Models.User("u1", "ana", "hash", com.apphub.administration.domain.Role.OPERATOR, null,
            com.apphub.administration.domain.Role.VIEWER, true, Instant.now(), null));
        Models.User found = users.findByUsername("ana").orElseThrow();
        assertThat(found.effective("pro")).isEqualTo(com.apphub.administration.domain.Role.VIEWER);
        assertThat(found.effective("pre")).isEqualTo(com.apphub.administration.domain.Role.OPERATOR);
        assertThat(users.countActiveAdmins()).isZero();
        JdbcStores.Settings settings = new JdbcStores.Settings(db);
        settings.put("k", "1");
        settings.put("k", "2");
        assertThat(settings.get("k")).contains("2");
        settings.remove("k");
        assertThat(settings.get("k")).isEmpty();
    }

    @Test
    void secretsAreEncryptedWithAesGcmAndTamperingIsDetected() {
        AesGcmCipher cipher = new AesGcmCipher("una-clave-de-prueba-suficientemente-larga".getBytes());
        String encrypted = cipher.encrypt("token-secreto");
        assertThat(encrypted).startsWith("v1:").doesNotContain("token-secreto");
        assertThat(cipher.encrypt("token-secreto")).isNotEqualTo(encrypted);
        assertThat(cipher.decrypt(encrypted)).isEqualTo("token-secreto");
        assertThatThrownBy(() -> cipher.decrypt(encrypted.substring(0, encrypted.length() - 4) + "AAAA")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AesGcmCipher("otra-clave-distinta-para-probar".getBytes()).decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
        assertThat(List.of(encrypted)).hasSize(1);
    }
}
