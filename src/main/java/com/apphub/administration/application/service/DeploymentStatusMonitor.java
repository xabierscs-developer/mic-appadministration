package com.apphub.administration.application.service;

import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.util.*;

/** Observa periódicamente el estado de los despliegues y publica deployment.status solo si cambia. */
public class DeploymentStatusMonitor {
    private final CatalogProvider catalog;
    private final RuntimePort runtime;
    private final EventPublisherPort events;
    private final Map<String, String> last = new HashMap<>();

    public DeploymentStatusMonitor(CatalogProvider catalog, RuntimePort runtime, EventPublisherPort events) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.events = events;
    }

    public void refresh() {
        List<Catalog.AppDef> apps;
        try {
            apps = catalog.apps();
        } catch (AdministrationException error) {
            return;
        }
        for (Catalog.AppDef app : apps) {
            for (Catalog.DeploymentDef def : app.deployments()) {
                String state;
                String health;
                try {
                    Models.RuntimeStatus status = runtime.status(def.id());
                    state = StatusMapper.catalogState(status.state());
                    health = StatusMapper.health(status);
                } catch (AdministrationException error) {
                    state = "unknown";
                    health = "unknown";
                }
                String signature = state + "/" + health;
                if (!signature.equals(last.put(def.id(), signature))) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("deploymentId", def.id());
                    data.put("state", state);
                    data.put("health", health);
                    events.publish("deployment.status", def.environment(), data);
                }
            }
        }
    }
}
