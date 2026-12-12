package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface CiTokenUseCase {
    record Created(Models.CiToken token, String secret) {}

    List<Models.CiToken> list(Actor actor);

    Created create(Actor actor, String name, Set<String> scopes, Instant expiresAt, Set<String> deploymentIds);

    void revoke(Actor actor, String id);
}