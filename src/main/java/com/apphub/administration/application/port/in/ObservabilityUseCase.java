package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface ObservabilityUseCase {
    Models.HostMetrics hostMetrics(Actor actor);

    Models.MetricSeries hostSeries(Actor actor, String metric, Instant from, Instant to, int step);

    Map<String, Object> deploymentMetrics(Actor actor, DeploymentId id);

    Models.MetricSeries deploymentSeries(Actor actor, DeploymentId id, String metric, String service, Instant from, Instant to, int step);

    List<Models.LogEntry> logSnapshot(Actor actor, DeploymentId id, Models.LogQuery query);

    interface LogSession extends AutoCloseable {
        /** Bloquea hasta que {@code cancelled} sea true o termine el flujo. */
        void run(Consumer<Models.LogEntry> sink, BooleanSupplier cancelled);

        @Override
        void close();
    }

    /** Valida el acceso y reserva un cupo de conexión (429 si se supera el límite). Hay que cerrar la sesión. */
    LogSession openLogs(Actor actor, DeploymentId id, Models.LogQuery query);
}