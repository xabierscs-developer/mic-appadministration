package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface OperationUseCase {
    record Accepted(Models.Operation operation, List<String> warnings) {}

    Accepted create(Actor actor, DeploymentId id, String action, String idempotencyKey);

    Models.Operation get(Actor actor, DeploymentId id, String operationId);
}