package com.apphub.administration;

import com.apphub.administration.adapters.out.runtime.ExecutorHttpRuntime;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Catalog;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Prueba contra el executor REAL (imagen de exec-appadministration con testdata/hub y docker.sock). No se ejecuta en CI:
 * solo con EXECUTOR_ITEST_URL y EXECUTOR_ITEST_TOKEN definidas. El despliegue demo:pro debe estar arrancado
 * (por ejemplo con POST /v1/deployments/demo:pro/actions {"action":"start"}).
 */
@EnabledIfEnvironmentVariable(named = "EXECUTOR_ITEST_URL", matches = ".+")
class ExecutorRealIntegrationTest {
    private final ExecutorHttpRuntime client = new ExecutorHttpRuntime(URI.create(System.getenv("EXECUTOR_ITEST_URL")),
        () -> System.getenv("EXECUTOR_ITEST_TOKEN"), new ObjectMapper().findAndRegisterModules(), Duration.ofSeconds(30));

    @Test
    void catalogStatusStatsHostLogsAndOperationsWorkAgainstTheRealExecutor() throws Exception {
        List<Catalog.AppDef> apps = client.catalog();
        Catalog.DeploymentDef demo = apps.stream().filter(a -> a.id().equals("demo")).flatMap(a -> a.deployments().stream()).findFirst().orElseThrow();
        assertThat(demo.id()).isEqualTo("demo:pro");
        assertThat(demo.project()).isEqualTo("demo-pro");

        Models.RuntimeStatus status = client.status("demo:pro");
        assertThat(status.state()).isIn("running", "degraded", "stopped", "missing", "paused");
        if (status.state().equals("running")) {
            assertThat(status.services()).extracting(Models.ServiceStatus::name).contains("web");
            assertThat(client.stats("demo:pro")).extracting(Models.ServiceStats::service).contains("web");
        }
        assertThat(client.hostInfo().uptimeSeconds()).isPositive();
        assertThatThrownBy(() -> client.status("nada:pro")).isInstanceOf(AdministrationException.class);

        String operationId = client.submitAction("demo:pro", "start", "itest-" + UUID.randomUUID());
        Models.RuntimeOperation operation = null;
        for (int i = 0; i < 120; i++) {
            operation = client.operation(operationId);
            if (operation.finished()) break;
            Thread.sleep(1000);
        }
        assertThat(operation).isNotNull();
        assertThat(operation.state()).isEqualTo("succeeded");

        List<Models.LogEntry> lines = new ArrayList<>();
        client.streamLogs("demo:pro", new Models.LogQuery(3, null, "web", false, null), lines::add, () -> false);
        assertThat(lines).isNotEmpty();
        assertThat(lines.get(0).service()).isEqualTo("web");
    }
}
