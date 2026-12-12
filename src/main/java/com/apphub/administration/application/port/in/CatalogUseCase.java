package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface CatalogUseCase {
    List<Catalog.ApplicationView> applications(Actor actor);

    Catalog.DeploymentView deployment(Actor actor, DeploymentId id);

    Models.Page<Catalog.CatalogApplication> catalog(Actor actor, String query, String environment, Integer limit, String cursor);

    Catalog.CatalogApplication application(Actor actor, String app);

    Catalog.DependencyGraph dependencies(Actor actor, String app, String environment);

    Catalog.HealthReport health(Actor actor, DeploymentId id);

    List<Models.VersionInfo> versions(Actor actor, DeploymentId id);
}