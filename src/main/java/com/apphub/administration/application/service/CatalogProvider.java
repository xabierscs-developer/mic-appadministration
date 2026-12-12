package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

/** Caché del catálogo que posee el executor. Si el executor falla se sirve la última copia. */
public class CatalogProvider {
    private final RuntimePort runtime;
    private final Clock clock;
    private final Duration ttl;
    private List<Catalog.AppDef> cached;
    private Instant loadedAt = Instant.EPOCH;

    public CatalogProvider(RuntimePort runtime, Clock clock, Duration ttl) {
        this.runtime = runtime;
        this.clock = clock;
        this.ttl = ttl;
    }

    public synchronized List<Catalog.AppDef> apps() {
        if (cached == null || loadedAt.plus(ttl).isBefore(clock.instant())) {
            try {
                cached = List.copyOf(runtime.catalog());
                loadedAt = clock.instant();
            } catch (AdministrationException error) {
                if (cached == null) throw error;
            }
        }
        return cached;
    }

    public synchronized void invalidate() { loadedAt = Instant.EPOCH; }

    public Catalog.AppDef app(String id) {
        return apps().stream().filter(app -> app.id().equals(id)).findFirst()
            .orElseThrow(() -> AdministrationException.notFound("Aplicación inexistente."));
    }

    public Catalog.DeploymentDef deployment(DeploymentId id) {
        return apps().stream().filter(app -> app.id().equals(id.app())).flatMap(app -> app.deployments().stream())
            .filter(d -> d.environment().equals(id.environment())).findFirst()
            .orElseThrow(() -> AdministrationException.notFound("Aplicación o entorno inexistente."));
    }

    public DependencyResolver resolver() { return new DependencyResolver(apps()); }

    public List<Catalog.DeploymentDef> deployments(String environment) {
        return apps().stream().flatMap(app -> app.deployments().stream()).filter(d -> d.environment().equals(environment)).toList();
    }
}