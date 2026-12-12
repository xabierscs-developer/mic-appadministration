package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface AlertUseCase {
    record IncomingAlert(String status, Map<String, String> labels, Map<String, String> annotations, Instant startsAt,
                         Instant endsAt, String fingerprint) {}

    record AlertmanagerPayload(String status, List<IncomingAlert> alerts) {}

    void receive(Actor actor, AlertmanagerPayload payload);

    Models.Page<Models.Alert> list(Actor actor, String status, String severity, Integer limit, String cursor);
}