package com.apphub.administration;

import com.apphub.administration.adapters.out.persistence.JdbcStores;
import com.apphub.administration.adapters.out.runtime.FakeRuntime;
import com.apphub.administration.application.port.in.OperationUseCase;
import com.apphub.administration.application.port.in.ReleaseUseCase;
import com.apphub.administration.application.service.*;
import com.apphub.administration.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.*;

/** Casos de uso de aplicación sin Spring (servicios construidos a mano) sobre SQLite temporal y FakeRuntime. */
class ApplicationServicesTest {
    @TempDir Path directory;
    HikariDataSource dataSource;
    FakeRuntime runtime = new FakeRuntime(Duration.ofMillis(50));
    List<String> events = new ArrayList<>();
    JdbcStores.Operations operations;
    JdbcStores.Releases releases;
    OperationRunner runner;
    OperationService operationService;
    ReleaseService releaseService;
    AuditLog audit;
    final Actor operator = Actor.user("u1", "oscar", Role.OPERATOR, null, null, "127.0.0.1", "r");
    final Actor deployer = Actor.user("u2", "dario", Role.DEPLOYER, null, null, "127.0.0.1", "r");
    final Actor admin = Actor.user("u3", "admin", Role.ADMIN, null, null, "127.0.0.1", "r");

    @BeforeEach
    void setUp() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("admin.db") + "?journal_mode=WAL&busy_timeout=5000");
        config.setMaximumPoolSize(3);
        dataSource = new HikariDataSource(config);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient db = JdbcClient.create(dataSource);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        operations = new JdbcStores.Operations(db, mapper);
        releases = new JdbcStores.Releases(db);
        audit = new AuditLog(new JdbcStores.Audit(db, mapper), Clock.systemUTC());
        CatalogProvider catalog = new CatalogProvider(runtime, Clock.systemUTC(), Duration.ofSeconds(10));
        runner = new OperationRunner(operations, releases, runtime, (type, env, data) -> events.add(type), audit, Clock.systemUTC(),
            Executors.newVirtualThreadPerTaskExecutor(), Duration.ofMillis(20), Duration.ofSeconds(10));
        operationService = new OperationService(catalog, runtime, operations, runner, audit);
        releaseService = new ReleaseService(catalog, releases, runtime, runner, audit, Clock.systemUTC());
    }

    @AfterEach
    void tearDown() {
        runner.close();
        dataSource.close();
    }

    private Models.Operation await(String id) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Models.Operation op = operations.find(id).orElseThrow();
            if (!op.active()) return op;
            Thread.sleep(25);
        }
        throw new AssertionError("timeout");
    }

    @Test
    void lifecycleOperationRunsAsynchronouslyAndPublishesEvents() throws Exception {
        DeploymentId id = DeploymentId.parse("libreria-punto-aparte:pre");
        OperationUseCase.Accepted accepted = operationService.create(operator, id, "start", key());
        assertThat(accepted.operation().status()).isEqualTo("queued");
        assertThat(await(accepted.operation().id()).status()).isEqualTo("succeeded");
        assertThat(runtime.status(id.toString()).state()).isEqualTo("running");
        assertThat(events).contains("operation.updated");
    }

    @Test
    void sameKeyAndBodyReturnsTheSameOperationAndAnotherBodyConflicts() throws Exception {
        DeploymentId id = DeploymentId.parse("libreria-punto-aparte:pre");
        String key = key();
        Models.Operation first = operationService.create(operator, id, "start", key).operation();
        assertThat(operationService.create(operator, id, "start", key).operation().id()).isEqualTo(first.id());
        assertThatThrownBy(() -> operationService.create(operator, id, "stop", key)).isInstanceOf(AdministrationException.class)
            .extracting(e -> ((AdministrationException) e).reason()).isEqualTo(AdministrationException.Reason.CONFLICT);
        await(first.id());
    }

    @Test
    void onlyOneActiveOperationPerDeployment() throws Exception {
        DeploymentId id = DeploymentId.parse("libreria-punto-aparte:pre");
        Models.Operation first = operationService.create(operator, id, "start", key()).operation();
        assertThatThrownBy(() -> operationService.create(operator, id, "stop", key())).hasMessageContaining("en curso");
        await(first.id());
    }

    @Test
    void permissionsDependOnTheEnvironment() {
        DeploymentId pro = DeploymentId.parse("libreria-punto-aparte:pro");
        assertThatThrownBy(() -> operationService.create(operator, pro, "restart", key())).hasMessageContaining("Permisos");
        assertThatThrownBy(() -> operationService.create(deployer, pro, "restart", key())).hasMessageContaining("Permisos");
        assertThatThrownBy(() -> releaseService.release(operator, pro, key(), command('a'))).hasMessageContaining("Permisos");
    }

    @Test
    void restartRequiresARunningDeploymentAndStopWarnsAboutDependents() throws Exception {
        DeploymentId pre = DeploymentId.parse("libreria-punto-aparte:pre");
        assertThatThrownBy(() -> operationService.create(operator, pre, "restart", key())).hasMessageContaining("arrancado");
        DeploymentId postgres = DeploymentId.parse("shared-postgres:pro");
        OperationUseCase.Accepted stop = operationService.create(admin, postgres, "stop", key());
        assertThat(stop.warnings()).containsExactly("libreria-punto-aparte:pro");
        await(stop.operation().id());
    }

    private ReleaseUseCase.ReleaseCommand command(char c) {
        return new ReleaseUseCase.ReleaseCommand("ghcr.io/acme/libreria@sha256:" + String.valueOf(c).repeat(64), "1".repeat(40), "refs/heads/main", null);
    }

    @Test
    void rollbackWithoutPreviousReleaseConflictsAndFailedReleaseKeepsPreviousImage() throws Exception {
        DeploymentId pre = DeploymentId.parse("libreria-punto-aparte:pre");
        assertThatThrownBy(() -> releaseService.rollback(deployer, pre, key(), null, null)).hasMessageContaining("anterior");
        Models.Operation ok = releaseService.release(deployer, pre, key(), command('1')).operation();
        assertThat(await(ok.id()).status()).isEqualTo("succeeded");
        runtime.failRelease(command('2').image());
        Models.Operation bad = releaseService.release(deployer, pre, key(), command('2')).operation();
        assertThat(await(bad.id()).status()).isEqualTo("failed");
        assertThat(releases.find(bad.releaseId()).orElseThrow().status()).isEqualTo("rolled_back");
        assertThat(releases.current(pre.toString()).orElseThrow().image()).isEqualTo(command('1').image());
    }

    @Test
    void activeOperationsWithoutExecutorIdAreFailedOnRestart() throws Exception {
        operations.insert(new Models.StoredOperation(new Models.Operation("op-x", Models.Scope.DEPLOYMENT, "libreria-punto-aparte", "pro", "restart",
            null, "running", "admin", java.time.Instant.now(), null, null, null, null, null), "k", "restart"));
        runner.resume();
        Models.Operation op = operations.find("op-x").orElseThrow();
        assertThat(op.status()).isEqualTo("failed");
        assertThat(op.error().detail()).contains("reinició");
    }

    @Test
    void auditRecordsEveryMutatingAction() throws Exception {
        DeploymentId pre = DeploymentId.parse("libreria-punto-aparte:pre");
        Models.Operation op = operationService.create(operator, pre, "start", key()).operation();
        await(op.id());
        List<Models.AuditRecord> records = new JdbcStores.Audit(JdbcClient.create(dataSource), new ObjectMapper().findAndRegisterModules())
            .list(new Models.AuditFilter(null, null, null, null, null, null), 50, null).items();
        assertThat(records).extracting(Models.AuditRecord::action).contains("deployment.start", "operation.completed");
    }

    @Test
    void eventBusReplaysMissedEventsFromLastEventId() {
        EventBus bus = new EventBus(Clock.systemUTC());
        bus.publish("deployment.status", "pro", "a");
        bus.publish("deployment.status", "pro", "b");
        bus.publish("deployment.status", "pro", "c");
        List<String> received = new ArrayList<>();
        try (var subscription = bus.subscribe(admin, "1", event -> received.add((String) event.data()))) {
            bus.publish("deployment.status", "pro", "d");
        }
        bus.publish("deployment.status", "pro", "e");
        assertThat(received).containsExactly("b", "c", "d");
    }

    private static String key() { return java.util.UUID.randomUUID().toString(); }
}
