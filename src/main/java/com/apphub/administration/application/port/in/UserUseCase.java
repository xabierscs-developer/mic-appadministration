package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface UserUseCase {
    record NewUser(String username, String password, String role, String pre, String pro) {}

    record UserChange(String role, String pre, String pro, Boolean active, String password) {}

    Models.User me(Actor actor);

    Models.Page<Models.User> list(Actor actor, Integer limit, String cursor);

    Models.User get(Actor actor, String id);

    Models.User create(Actor actor, NewUser input);

    Models.User update(Actor actor, String id, UserChange change);
}