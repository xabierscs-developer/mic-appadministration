package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface ReleaseUseCase {
    record ReleaseCommand(String image, String gitSha, String ref, String runUrl) {}

    OperationUseCase.Accepted release(Actor actor, DeploymentId id, String idempotencyKey, ReleaseCommand command);

    OperationUseCase.Accepted rollback(Actor actor, DeploymentId id, String idempotencyKey, String releaseId, String reason);

    Models.Page<Models.Release> list(Actor actor, DeploymentId id, Integer limit, String cursor);
}