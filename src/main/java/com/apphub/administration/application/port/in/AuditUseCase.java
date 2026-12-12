package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface AuditUseCase {
    Models.Page<Models.AuditRecord> list(Actor actor, Models.AuditFilter filter, Integer limit, String cursor);
}