package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Registra operaciones con idempotencia y las sigue de forma asíncrona contra el executor. */
public class OperationRunner {
    private static final Logger log = LoggerFactory.getLogger(OperationRunner.class);

    /** Trabajo asíncrono; devuelve el resultado final observado o lanza una excepción si falla. */
    public interface Job {
        Models.RuntimeOperation run(Models.Operation operation);
    }

    public record Prepared(String releaseId, Job job, java.util.function.Consumer<Models.Operation> afterInsert) {}

    private final Repositories.Operations operations;
    private final Repositories.Releases releases;
    private final RuntimePort runtime;
    private final EventPublisherPort events;
    private final AuditLog audit;
    private final Clock clock;
    private final ExecutorService executor;
    private final Duration pollInterval;
    private final Duration timeout;
    private volatile boolean closing;

    public OperationRunner(Repositories.Operations operations, Repositories.Releases releases, RuntimePort runtime,
                           EventPublisherPort events, AuditLog audit, Clock clock, ExecutorService executor,
                           Duration pollInterval, Duration timeout) {
        this.operations = operations;
        this.releases = releases;
        this.runtime = runtime;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
        this.executor = executor;
        this.pollInterval = pollInterval;
        this.timeout = timeout;
    }

    /** Trabajo estándar: envía al executor con el id de operación como requestId y espera el resultado. */
    public Job direct(Function<String, String> submit) {
        return operation -> {
            String executorId = submit.apply(operation.id());
            operations.update(operation.withExecutorId(executorId));
            return await(executorId);
        };
    }

    public Models.RuntimeOperation await(String executorId) {
        Instant deadline = clock.instant().plus(timeout);
        while (true) {
            if (closing) throw AdministrationException.unavailable("La API se está apagando.");
            try {
                Models.RuntimeOperation result = runtime.operation(executorId);
                if (result.finished()) return result;
            } catch (AdministrationException error) {
                if (error.reason() == AdministrationException.Reason.NOT_FOUND) throw error;
            }
            if (clock.instant().isAfter(deadline)) throw AdministrationException.unavailable("Tiempo agotado esperando al executor.");
            try {
                Thread.sleep(pollInterval.toMillis());
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw AdministrationException.unavailable("Interrumpido.");
            }
        }
    }

    public synchronized Models.Operation submit(Actor actor, Models.Scope scope, String app, String environment, String action,
                                                String key, String hash, Supplier<Prepared> prepare) {
        if (closing) throw AdministrationException.unavailable("La API se está apagando.");
        Optional<Models.StoredOperation> replay = operations.findByIdempotency(key, actor.name(), app, environment);
        if (replay.isPresent()) {
            if (!replay.get().requestHash().equals(hash)) {
                throw AdministrationException.conflict("La Idempotency-Key ya identifica otra petición distinta.");
            }
            return replay.get().operation();
        }
        if (operations.activeFor(scope, app, environment).isPresent()) {
            throw AdministrationException.conflict("Ya hay una operación en curso para este recurso.");
        }
        Prepared prepared = prepare.get();
        Models.Operation operation = new Models.Operation(UUID.randomUUID().toString(), scope, app, environment, action,
            prepared.releaseId(), "queued", actor.name(), clock.instant(), null, null, null, null, null);
        operations.insert(new Models.StoredOperation(operation, key, hash));
        if (prepared.afterInsert() != null) prepared.afterInsert().accept(operation);
        events.publish("operation.updated", scope == Models.Scope.HOST ? null : environment, operation);
        executor.submit(() -> execute(operation, prepared.job()));
        return operation;
    }

    private void execute(Models.Operation queued, Job job) {
        Models.Operation running = queued.with("running", null, null, null);
        try {
            operations.update(running);
            events.publish("operation.updated", environmentOf(running), running);
            finish(operations.find(running.id()).orElse(running), job.run(running));
        } catch (RuntimeException error) {
            fail(operations.find(queued.id()).orElse(running), error);
        }
    }

    private void finish(Models.Operation operation, Models.RuntimeOperation result) {
        boolean ok = "succeeded".equals(result.state());
        String message = truncate(result.message());
        Models.Operation done = operation.with(ok ? "succeeded" : "failed", clock.instant(),
            ok ? null : Models.Problem.of(503, "Acción fallida", message == null ? "La operación falló en el executor." : message), message)
            .withRolledBackTo(ok ? null : result.rolledBackTo());
        operations.update(done);
        updateRelease(done, ok, result.rolledBackTo());
        events.publish("operation.updated", environmentOf(done), done);
        audit.record(Actor.system(), "operation.completed", "operation:" + done.id(), ok ? "success" : "failure",
            Map.of("action", done.action(), "resource", done.scope() == Models.Scope.HOST ? "host" : done.deploymentId(),
                "requestedBy", done.requestedBy()));
    }

    private void fail(Models.Operation operation, RuntimeException error) {
        log.error("Operación {} fallida ({})", operation.id(), error.getClass().getSimpleName());
        String detail = error instanceof AdministrationException ? error.getMessage()
            : "No se pudo completar la acción. Consulta el estado del despliegue.";
        try {
            Models.Operation failed = operation.with("failed", clock.instant(), Models.Problem.of(503, "Acción fallida", detail), null);
            operations.update(failed);
            updateRelease(failed, false, null);
            events.publish("operation.updated", environmentOf(failed), failed);
            audit.record(Actor.system(), "operation.completed", "operation:" + failed.id(), "failure",
                Map.of("action", failed.action(), "requestedBy", failed.requestedBy()));
        } catch (RuntimeException persistence) {
            log.error("No se pudo guardar el fallo de la operación {}", operation.id());
        }
    }

    private void updateRelease(Models.Operation operation, boolean ok, String rolledBackTo) {
        if (operation.releaseId() == null) return;
        releases.find(operation.releaseId()).ifPresent(release ->
            releases.update(release.withStatus(ok ? "succeeded" : rolledBackTo != null ? "rolled_back" : "failed", operation.finishedAt())));
    }

    private static String environmentOf(Models.Operation operation) { return operation.scope() == Models.Scope.HOST ? null : operation.environment(); }

    private static String truncate(String text) {
        if (text == null) return null;
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    /** Al arrancar: retoma las operaciones con id de executor y falla las que se interrumpieron. */
    public void resume() {
        for (Models.Operation operation : operations.active()) {
            if (operation.executorOperationId() != null && operation.scope() != Models.Scope.ENVIRONMENT) {
                executor.submit(() -> {
                    try {
                        finish(operation, await(operation.executorOperationId()));
                    } catch (RuntimeException error) {
                        fail(operation, error);
                    }
                });
            } else {
                Models.Operation failed = operation.with("failed", clock.instant(), Models.Problem.of(503, "Acción fallida",
                    "La API se reinició durante la operación. Consulta el estado antes de reintentar."), null);
                operations.update(failed);
                updateRelease(failed, false, null);
            }
        }
    }

    public void close() {
        closing = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException error) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}