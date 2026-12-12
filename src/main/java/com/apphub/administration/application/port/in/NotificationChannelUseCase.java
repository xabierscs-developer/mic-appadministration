package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface NotificationChannelUseCase {
    record ChannelInput(String name, String type, Boolean enabled, String minSeverity, Map<String, Object> config) {}

    List<Models.NotificationChannel> list(Actor actor);

    Models.NotificationChannel get(Actor actor, String id);

    Models.NotificationChannel create(Actor actor, ChannelInput input);

    Models.NotificationChannel update(Actor actor, String id, ChannelInput patch);

    void delete(Actor actor, String id);

    Models.NotificationResult test(Actor actor, String id);
}