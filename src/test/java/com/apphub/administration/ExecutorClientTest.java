package com.apphub.administration;

import com.apphub.administration.adapters.out.runtime.ExecutorHttpRuntime;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Catalog;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/**
 * Contrato del cliente con el executor REAL (exec-appadministration). Las respuestas de src/test/resources/executor
 * son capturas del executor (catalog-demo, status, stats, hostinfo, logs, operation-succeeded) o reproducen las
 * estructuras de sus tipos Go (catalog-multi, operation-failed-rolledback, operation-pending, hostinfo-temps, logs-error).
 */
class ExecutorClientTest {
    HttpServer server;
    ExecutorHttpRuntime client;
    final List<String> seen = new CopyOnWriteArrayList<>();
    final Map<String, String> routes = new ConcurrentHashMap<>();
    volatile int forcedStatus;
    volatile String forcedBody = "{}";

    static String resource(String name) {
        try (InputStream stream = ExecutorClientTest.class.getResourceAsStream("/executor/" + name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    @BeforeEach
    void start() throws IOException {
        routes.put("GET /v1/catalog", resource("catalog-demo.json"));
        routes.put("GET /v1/deployments/demo:pro/status", resource("status.json"));
        routes.put("GET /v1/deployments/demo:pro/stats", resource("stats.json"));
        routes.put("GET /v1/host/info", resource("hostinfo.json"));
        routes.put("GET /v1/operations/8461d9e2e856d72322da2bdd", resource("operation-succeeded.json"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body);
            String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
            int status = 200;
            String type = "application/json";
            String response;
            if (!"Bearer secreto".equals(auth)) {
                status = 401;
                response = "{\"error\":\"no autorizado\"}";
            } else if (forcedStatus != 0) {
                status = forcedStatus;
                response = forcedBody;
            } else if (exchange.getRequestMethod().equals("POST") && (route.endsWith("/actions") || route.endsWith("/release")
                || route.endsWith("/rollback") || route.endsWith("/v1/host/operations"))) {
                status = 202;
                response = "{\"operationId\":\"8461d9e2e856d72322da2bdd\"}";
            } else if (route.endsWith("/logs")) {
                type = "text/event-stream";
                response = routes.getOrDefault("GET /logs", resource("logs.sse"));
            } else if (routes.containsKey(route)) {
                response = routes.get(route);
            } else {
                status = 404;
                response = "{\"error\":\"despliegue desconocido\"}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new ExecutorHttpRuntime(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), () -> "secreto",
            new ObjectMapper().findAndRegisterModules(), Duration.ofSeconds(3));
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void readsTheCatalogOfTheRealExecutor() {
        List<Catalog.AppDef> apps = client.catalog();
        assertThat(apps).hasSize(1);
        Catalog.AppDef demo = apps.get(0);
        assertThat(demo.id()).isEqualTo("demo");
        assertThat(demo.name()).isEqualTo("Demo nginx");
        assertThat(demo.repository()).isEqualTo("example/demo");
        assertThat(demo.dependsOn()).isEmpty();
        assertThat(demo.deployments()).hasSize(1);
        Catalog.DeploymentDef pro = demo.deployments().get(0);
        assertThat(pro.id()).isEqualTo("demo:pro");
        assertThat(pro.autostart()).isFalse();
        assertThat(pro.project()).isEqualTo("demo-pro");
        assertThat(pro.capabilities().pause()).isTrue();
        assertThat(pro.capabilities().start()).isTrue();
    }

    @Test
    void mapsDependenciesSelfManagedAndProjectsFromTheCatalog() {
        routes.put("GET /v1/catalog", resource("catalog-multi.json"));
        List<Catalog.AppDef> apps = client.catalog();
        Catalog.AppDef libreria = apps.stream().filter(a -> a.id().equals("libreria-punto-aparte")).findFirst().orElseThrow();
        // dependsOn del executor son ids de app: se resuelven en el mismo entorno y se ignoran los desconocidos o sin ese entorno.
        assertThat(libreria.dependsOn()).extracting(d -> d.app() + ":" + d.environment()).containsExactly("shared-postgres:pro");
        assertThat(libreria.deployments()).extracting(Catalog.DeploymentDef::environment).containsExactly("pre", "pro");
        assertThat(libreria.deployments().get(0).capabilities().pause()).isTrue();
        assertThat(libreria.deployments().get(1).capabilities().pause()).isFalse();
        assertThat(libreria.deployments().get(1).composeProject()).isEqualTo("libreria-pro");
        Catalog.DeploymentDef self = apps.get(0).deployments().get(0);
        assertThat(self.id()).isEqualTo("appadministration:pro");
        assertThat(self.composeProject()).isEqualTo("appadministration");
        assertThat(self.capabilities().allows("stop")).isFalse();
        assertThat(self.capabilities().allows("restart")).isFalse();
        assertThat(self.capabilities().allows("rollback")).isTrue();
    }

    @Test
    void readsStatusStatsAndHostInfoOfTheRealExecutor() {
        Models.RuntimeStatus status = client.status("demo:pro");
        assertThat(status.state()).isEqualTo("running");
        Models.ServiceStatus web = status.services().get(0);
        assertThat(web.name()).isEqualTo("web");
        assertThat(web.state()).isEqualTo("running");
        assertThat(web.health()).isEqualTo("healthy");
        assertThat(web.image()).isEqualTo("nginx:alpine");
        assertThat(web.imageDigest()).isEqualTo("sha256:15306c4d74667b1bc983f3683fd35331b2eceb1325c860df6905b568b3a0ebbb");
        assertThat(web.startedAt()).isEqualTo(java.time.Instant.parse("2026-12-12T20:39:31.119938378Z"));
        assertThat(web.restarts()).isZero();

        Models.ServiceStats stats = client.stats("demo:pro").get(0);
        assertThat(stats.service()).isEqualTo("web");
        assertThat(stats.cpuPercent()).isEqualTo(1.88);
        assertThat(stats.memoryBytes()).isEqualTo((long) (13.65 * 1024 * 1024));
        assertThat(stats.memoryLimitBytes()).isEqualTo((long) (7.708 * 1024 * 1024 * 1024));

        Models.HostInfo host = client.hostInfo();
        assertThat(host.uptimeSeconds()).isEqualTo(11759);
        assertThat(host.temperatures()).isEmpty();
        assertThat(host.powerWatts()).isNull();
    }

    @Test
    void readsHostTemperaturesWithChipAndLabel() {
        routes.put("GET /v1/host/info", resource("hostinfo-temps.json"));
        Models.HostInfo host = client.hostInfo();
        assertThat(host.temperatures()).extracting(Models.Sensor::name).containsExactly("coretemp Package id 0", "nvme temp1");
        assertThat(host.temperatures().get(0).celsius()).isEqualTo(50.5);
        assertThat(host.powerWatts()).isNull();
    }

    @Test
    void healthNoneIsReportedAsNoHealthcheck() {
        routes.put("GET /v1/deployments/demo:pro/status",
            "{\"state\":\"missing\",\"services\":[{\"name\":\"web\",\"state\":\"exited\",\"health\":\"none\",\"image\":\"nginx\",\"imageDigest\":\"\",\"startedAt\":\"0001-01-01T00:00:00Z\",\"restarts\":2}],\"selfManaged\":false,\"components\":{}}");
        Models.ServiceStatus service = client.status("demo:pro").services().get(0);
        assertThat(service.health()).isNull();
        assertThat(service.restarts()).isEqualTo(2);
    }

    @Test
    void parsesDockerQuantities() {
        assertThat(ExecutorHttpRuntime.bytes("126B")).isEqualTo(126d);
        assertThat(ExecutorHttpRuntime.bytes("1.75kB")).isEqualTo(1750d);
        assertThat(ExecutorHttpRuntime.bytes("10.3MB")).isEqualTo(10_300_000d);
        assertThat(ExecutorHttpRuntime.bytes("2GiB")).isEqualTo(2d * 1024 * 1024 * 1024);
        assertThat(ExecutorHttpRuntime.bytes("--")).isNull();
        assertThat(ExecutorHttpRuntime.percent("1.88%")).isEqualTo(1.88);
        assertThat(ExecutorHttpRuntime.percent("--")).isNull();
    }

    @Test
    void submitsAsynchronousOperationsWithRequestId() {
        assertThat(client.submitAction("demo:pro", "restart", "req-1")).isEqualTo("8461d9e2e856d72322da2bdd");
        assertThat(client.submitRelease("demo:pro", "repo@sha256:" + "c".repeat(64), "req-2")).isEqualTo("8461d9e2e856d72322da2bdd");
        assertThat(client.submitRollback("demo:pro", "repo@sha256:" + "d".repeat(64), "req-4")).isEqualTo("8461d9e2e856d72322da2bdd");
        assertThat(client.submitHostOperation("docker-prune", "req-3")).isEqualTo("8461d9e2e856d72322da2bdd");
        assertThat(seen).anyMatch(s -> s.startsWith("POST /v1/deployments/demo:pro/actions") && s.contains("\"action\":\"restart\"") && s.contains("\"requestId\":\"req-1\""));
        assertThat(seen).anyMatch(s -> s.contains("/release ") && s.contains("\"image\":\"repo@sha256:") && s.contains("\"requestId\":\"req-2\""));
        assertThat(seen).anyMatch(s -> s.contains("/rollback ") && s.contains("\"requestId\":\"req-4\""));
        assertThat(seen).anyMatch(s -> s.contains("/v1/host/operations") && s.contains("\"op\":\"docker-prune\"") && s.contains("\"requestId\":\"req-3\""));
    }

    @Test
    void readsOperationResults() {
        Models.RuntimeOperation done = client.operation("8461d9e2e856d72322da2bdd");
        assertThat(done.state()).isEqualTo("succeeded");
        assertThat(done.finished()).isTrue();
        assertThat(done.message()).isEqualTo("start completado");
        assertThat(done.rolledBackTo()).isNull();
        assertThat(done.startedAt()).isEqualTo(java.time.Instant.parse("2026-12-12T20:39:30.512622521Z"));

        routes.put("GET /v1/operations/failed", resource("operation-failed-rolledback.json"));
        Models.RuntimeOperation failed = client.operation("failed");
        assertThat(failed.state()).isEqualTo("failed");
        assertThat(failed.rolledBackTo()).isEqualTo("ghcr.io/xabierscs-developer/libreria-punto-aparte@sha256:" + "b".repeat(64));
        assertThat(failed.finishedAt()).isNotNull();

        routes.put("GET /v1/operations/pending", resource("operation-pending.json"));
        Models.RuntimeOperation pending = client.operation("pending");
        assertThat(pending.state()).isEqualTo("pending");
        assertThat(pending.finished()).isFalse();
        assertThat(pending.startedAt()).isNull();
    }

    @Test
    void streamsLogLinesOfTheRealExecutor() {
        List<Models.LogEntry> lines = new ArrayList<>();
        client.streamLogs("demo:pro", new Models.LogQuery(3, "15m", "web", false, null), lines::add, () -> false);
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0).service()).isEqualTo("web");
        assertThat(lines.get(0).ts()).isEqualTo(java.time.Instant.parse("2026-12-12T20:40:00.030628561Z"));
        assertThat(lines.get(0).message()).contains("GET / HTTP/1.1");
        assertThat(seen).anyMatch(s -> s.contains("tail=3") && s.contains("since=15m") && s.contains("service=web") && s.contains("follow=false"));
    }

    @Test
    void anErrorEventEndsTheLogStreamAsUnavailable() {
        routes.put("GET /logs", resource("logs-error.sse"));
        List<Models.LogEntry> lines = new ArrayList<>();
        assertThatThrownBy(() -> client.streamLogs("demo:pro", new Models.LogQuery(3, null, null, false, null), lines::add, () -> false))
            .isInstanceOf(AdministrationException.class).extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.UNAVAILABLE);
        assertThat(lines).extracting(Models.LogEntry::message).containsExactly("arrancando");
    }

    @Test
    void mapsExecutorErrorsToDomainErrors() {
        assertThatThrownBy(() -> client.status("inexistente:pro")).isInstanceOf(AdministrationException.class)
            .extracting(e -> ((AdministrationException) e).reason()).isEqualTo(AdministrationException.Reason.NOT_FOUND);
        forcedStatus = 409;
        forcedBody = "{\"error\":\"despliegue selfManaged: solo release/rollback\",\"code\":\"SELF_MANAGED\"}";
        assertThatThrownBy(() -> client.submitAction("demo:pro", "stop", "req-9")).isInstanceOf(AdministrationException.class)
            .hasMessageContaining("selfManaged").extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.CONFLICT);
        forcedStatus = 422;
        forcedBody = "{\"error\":\"repositorio de imagen no permitido para demo:pro\"}";
        assertThatThrownBy(() -> client.submitRelease("demo:pro", "x@sha256:" + "a".repeat(64), "req-8")).extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.INVALID_REQUEST);
        forcedStatus = 502;
        forcedBody = "{\"error\":\"no se pudo consultar docker\"}";
        assertThatThrownBy(() -> client.status("demo:pro")).extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.UNAVAILABLE);
        ExecutorHttpRuntime badToken = new ExecutorHttpRuntime(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), () -> "malo",
            new ObjectMapper(), Duration.ofSeconds(3));
        assertThatThrownBy(() -> badToken.status("demo:pro")).extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.UNAVAILABLE);
        ExecutorHttpRuntime down = new ExecutorHttpRuntime(URI.create("http://127.0.0.1:1"), () -> "x", new ObjectMapper(), Duration.ofSeconds(1));
        assertThatThrownBy(() -> down.status("demo:pro")).extracting(e -> ((AdministrationException) e).reason())
            .isEqualTo(AdministrationException.Reason.UNAVAILABLE);
    }
}
