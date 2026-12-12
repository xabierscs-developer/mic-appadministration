package com.apphub.administration.application.port.out;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface PasswordHasherPort {
    String hash(String password);

    boolean matches(String password, String hash);
}