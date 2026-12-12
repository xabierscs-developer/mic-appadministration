package com.apphub.administration.application.port.out;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Métricas históricas y de host (Prometheus). Lanza UNAVAILABLE o devuelve available=false si no hay servidor. */
public interface MetricsPort {
    boolean configured();

    Models.HostSample hostSample();

    Models.MetricSeries hostSeries(String metric, Instant from, Instant to, int step);

    Models.MetricSeries deploymentSeries(DeploymentId deployment, String project, String metric, String service, Instant from, Instant to, int step);

    Optional<Models.BackupMetrics> backupMetrics();
}