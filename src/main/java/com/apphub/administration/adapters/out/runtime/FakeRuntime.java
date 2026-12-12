package com.apphub.administration.adapters.out.runtime;

import com.apphub.administration.application.port.out.RuntimePort;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Catalog;
import com.apphub.administration.domain.Models;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Executor simulado en memoria para desarrollo (perfil dev) y tests. No toca ningún contenedor. */
public class FakeRuntime implements RuntimePort {
    private record Op(String state, Instant finishAt, String message, String rolledBackTo, boolean fails) {}

    private final Duration latency;
    private final Map<String, String> states = new HashMap<>();
    private final Map<String, String> images = new HashMap<>();
    private final Map<String, Op> operations = new HashMap<>();
    private final Map<String, String> byRequest = new HashMap<>();
    private final List<String> failImages = new ArrayList<>();

    public FakeRuntime(Duration latency) {
        this.latency = latency;
        for (String env : List.of("pre", "pro")) {
            states.put("shared-postgres:" + env, env.equals("pro") ? "running" : "stopped");
            states.put("libreria-punto-aparte:" + env, env.equals("pro") ? "running" : "stopped");
            images.put("shared-postgres:" + env, "ghcr.io/acme/postgres@sha256:" + "a".repeat(64));
            images.put("libreria-punto-aparte:" + env, "ghcr.io/acme/libreria@sha256:" + "b".repeat(64));
        }
    }

    /** Hace que un release de esa imagen falle y se haga rollback (para tests). */
    public synchronized void failRelease(String image) { failImages.add(image); }

    public synchronized void setState(String deploymentId, String state) { states.put(deploymentId, state); }

    @Override
    public List<Catalog.AppDef> catalog() {
        List<Catalog.DeploymentDef> postgres = List.of(
            new Catalog.DeploymentDef("shared-postgres", "pre", true, new Catalog.Capabilities(true, true, true, false, true)),
            new Catalog.DeploymentDef("shared-postgres", "pro", false, new Catalog.Capabilities(true, true, true, false, true)));
        List<Catalog.DeploymentDef> libreria = List.of(
            new Catalog.DeploymentDef("libreria-punto-aparte", "pre", true, new Catalog.Capabilities(true, true, true, true, true)),
            new Catalog.DeploymentDef("libreria-punto-aparte", "pro", false, new Catalog.Capabilities(true, true, true, true, true)));
        return List.of(
            new Catalog.AppDef("shared-postgres", "PostgreSQL compartido", null, List.of(), postgres),
            new Catalog.AppDef("libreria-punto-aparte", "Librería Punto Aparte", "https://github.com/acme/libreria",
                List.of(new Catalog.DependencyRef("shared-postgres", "pre", true), new Catalog.DependencyRef("shared-postgres", "pro", true)), libreria));
    }

    private synchronized String require(String id) {
        String state = states.get(id);
        if (state == null) throw AdministrationException.notFound("Despliegue inexistente.");
        return state;
    }

    @Override
    public synchronized Models.RuntimeStatus status(String deploymentId) {
        String state = require(deploymentId);
        String serviceState = state.equals("paused") ? "paused" : state.equals("running") || state.equals("degraded") ? "running" : "exited";
        String image = images.get(deploymentId);
        return new Models.RuntimeStatus(state, List.of(new Models.ServiceStatus("app", serviceState, serviceState.equals("running") ? "healthy" : null,
            image.substring(0, image.indexOf('@')) + ":1.0.0", image.substring(image.indexOf('@') + 1), Instant.now().minusSeconds(3600), 0)));
    }

    private synchronized String submit(String requestId, boolean fails, String message, String rolledBackTo, Runnable effect) {
        String existing = byRequest.get(requestId);
        if (existing != null) return existing;
        String id = UUID.randomUUID().toString();
        byRequest.put(requestId, id);
        operations.put(id, new Op("running", Instant.now().plus(latency), message, rolledBackTo, fails));
        if (!fails) effect.run();
        return id;
    }

    @Override
    public synchronized String submitAction(String deploymentId, String action, String requestId) {
        require(deploymentId);
        return submit(requestId, false, "ok", null, () -> states.put(deploymentId, switch (action) {
            case "start", "restart", "unpause" -> "running";
            case "pause" -> "paused";
            default -> "stopped";
        }));
    }

    @Override
    public synchronized String submitRelease(String deploymentId, String image, String requestId) {
        require(deploymentId);
        boolean fails = failImages.contains(image);
        String previous = images.get(deploymentId);
        return submit(requestId, fails, fails ? "health check failed" : "released", fails ? previous : null, () -> {
            images.put(deploymentId, image);
            states.put(deploymentId, "running");
        });
    }

    @Override
    public synchronized String submitRollback(String deploymentId, String image, String requestId) {
        require(deploymentId);
        return submit(requestId, false, "rolled back", null, () -> images.put(deploymentId, image));
    }

    @Override
    public synchronized String submitHostOperation(String operation, String requestId) {
        return submit(requestId, false, operation + " simulado", null, () -> { });
    }

    @Override
    public synchronized Models.RuntimeOperation operation(String operationId) {
        Op op = operations.get(operationId);
        if (op == null) throw AdministrationException.notFound("Operación inexistente.");
        boolean done = !Instant.now().isBefore(op.finishAt());
        String state = !done ? "running" : op.fails() ? "failed" : "succeeded";
        return new Models.RuntimeOperation(state, op.message(), null, done ? op.finishAt() : null, done ? op.rolledBackTo() : null);
    }

    @Override
    public void streamLogs(String deploymentId, Models.LogQuery query, Consumer<Models.LogEntry> sink, BooleanSupplier cancelled) {
        require(deploymentId);
        int initial = Math.min(query.tail(), 5);
        for (int i = 0; i < initial; i++) sink.accept(new Models.LogEntry(Instant.now(), "app", i == 2 ? "warn" : "info", "línea simulada " + i));
        int counter = initial;
        while (query.follow() && !cancelled.getAsBoolean()) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            }
            sink.accept(new Models.LogEntry(Instant.now(), "app", "info", "línea simulada " + counter++));
        }
    }

    @Override
    public List<Models.ServiceStats> stats(String deploymentId) {
        String state = require(deploymentId);
        boolean up = state.equals("running");
        return List.of(new Models.ServiceStats("app", deploymentId.replace(':', '-') + "-app-1", up ? 12.5 : 0, up ? 256L * 1024 * 1024 : 0,
            1024L * 1024 * 1024, up ? 1200.0 : 0.0, up ? 800.0 : 0.0));
    }

    @Override
    public Models.HostInfo hostInfo() { return new Models.HostInfo(864000, List.of(new Models.Sensor("cpu-package", 48.5)), null); }
}
