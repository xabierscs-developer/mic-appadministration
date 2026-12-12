package com.apphub.administration.application.port.out;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface NotifierPort {
    boolean supports(String channelType);

    /** El canal llega con los secretos ya descifrados. */
    Models.NotificationResult send(Models.NotificationChannel channel, Models.NotificationMessage message);
}