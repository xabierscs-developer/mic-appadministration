package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface EnvironmentUseCase {
    List<Catalog.EnvironmentStatus> list(Actor actor);

    Models.Operation activatePre(Actor actor, String idempotencyKey, Integer ttlMinutes);

    Models.Operation deactivatePre(Actor actor, String idempotencyKey);

    /** Lo invoca el scheduler: apaga PRE si su TTL ha caducado. */
    void expireDue();
}