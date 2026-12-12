package com.apphub.administration.application.port.out;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Único camino hacia los contenedores: cliente del servicio executor. La API nunca habla con Docker. */
public interface RuntimePort {
    List<Catalog.AppDef> catalog();

    Models.RuntimeStatus status(String deploymentId);

    /** Devuelve el id de operación del executor (asíncrona). */
    String submitAction(String deploymentId, String action, String requestId);

    String submitRelease(String deploymentId, String image, String requestId);

    String submitRollback(String deploymentId, String image, String requestId);

    Models.RuntimeOperation operation(String operationId);

    String submitHostOperation(String operation, String requestId);

    /** Bloquea mientras haya líneas (o hasta cancelación); con follow=false termina al agotar las líneas. */
    void streamLogs(String deploymentId, Models.LogQuery query, Consumer<Models.LogEntry> sink, BooleanSupplier cancelled);

    List<Models.ServiceStats> stats(String deploymentId);

    Models.HostInfo hostInfo();
}