package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface HostUseCase {
    Models.Operation create(Actor actor, String idempotencyKey, String operation, String confirm, String reauthPassword);

    Models.Operation get(Actor actor, String id);

    Models.BackupStatus backupStatus(Actor actor);
}