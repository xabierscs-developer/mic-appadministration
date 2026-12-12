package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface EventUseCase {
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /** Reproduce los eventos posteriores a {@code lastEventId} y se suscribe a los nuevos. */
    Subscription subscribe(Actor actor, String lastEventId, Consumer<Models.PanelEvent> listener);
}