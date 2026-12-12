package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.application.port.in.ObservabilityUseCase;
import com.apphub.administration.domain.Actor;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.DeploymentId;
import com.apphub.administration.domain.Models;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/administration/v1")
public class ObservabilityController {
    private static final Pattern SINCE = Pattern.compile("^[0-9A-Za-z:.+-]{1,64}$");
    private static final Pattern SERVICE = Pattern.compile("^[a-zA-Z0-9_.-]{1,64}$");
    private final ObservabilityUseCase observability;
    private final ScheduledExecutorService scheduler;
    private final com.apphub.administration.adapters.in.web.StreamRegistry streams;

    public ObservabilityController(ObservabilityUseCase observability, ScheduledExecutorService scheduler,
                                   com.apphub.administration.adapters.in.web.StreamRegistry streams) {
        this.streams = streams;
        this.observability = observability;
        this.scheduler = scheduler;
    }

    private static Actor actor(HttpServletRequest request) { return AccessInterceptor.actor(request); }

    static Instant instant(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException | NullPointerException error) {
            throw AdministrationException.invalid("Fecha-hora RFC 3339 inválida.");
        }
    }

    private static Models.LogQuery query(Integer tail, String since, String service, String level) {
        int lines = tail == null ? 200 : tail;
        if (lines < 0 || lines > 5000) throw AdministrationException.invalid("tail debe estar entre 0 y 5000.");
        if (since != null && !SINCE.matcher(since).matches()) throw AdministrationException.invalid("since inválido.");
        if (service != null && !SERVICE.matcher(service).matches()) throw AdministrationException.invalid("service inválido.");
        if (level != null && !List.of("debug", "info", "warn", "error").contains(level)) throw AdministrationException.invalid("level inválido.");
        return new Models.LogQuery(lines, since, service, true, level);
    }

    @GetMapping("/metrics/host")
    Models.HostMetrics host(HttpServletRequest request) { return observability.hostMetrics(actor(request)); }

    @GetMapping("/metrics/host/series")
    Models.MetricSeries hostSeries(@RequestParam String metric, @RequestParam String from, @RequestParam String to, @RequestParam int step,
                                   HttpServletRequest request) {
        return observability.hostSeries(actor(request), metric, instant(from), instant(to), step);
    }

    @GetMapping("/metrics/deployments/{id}")
    Map<String, Object> deploymentMetrics(@PathVariable String id, HttpServletRequest request) {
        return observability.deploymentMetrics(actor(request), DeploymentId.parse(id));
    }

    @GetMapping("/metrics/deployments/{id}/series")
    Models.MetricSeries deploymentSeries(@PathVariable String id, @RequestParam String metric, @RequestParam(required = false) String service,
            @RequestParam String from, @RequestParam String to, @RequestParam int step, HttpServletRequest request) {
        return observability.deploymentSeries(actor(request), DeploymentId.parse(id), metric, service, instant(from), instant(to), step);
    }

    @GetMapping("/deployments/{id}/logs/snapshot")
    List<Models.LogEntry> snapshot(@PathVariable String id, @RequestParam(required = false) Integer tail, @RequestParam(required = false) String since,
            @RequestParam(required = false) String service, @RequestParam(required = false) String level, HttpServletRequest request) {
        return observability.logSnapshot(actor(request), DeploymentId.parse(id), query(tail, since, service, level));
    }

    @GetMapping(value = "/deployments/{id}/logs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter logs(@PathVariable String id, @RequestParam(required = false) Integer tail, @RequestParam(required = false) String since,
            @RequestParam(required = false) String service, @RequestParam(required = false) String level,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId, HttpServletRequest request) {
        Models.LogQuery base = query(tail, since, service, level);
        String resumeFrom = since;
        if (since == null && lastEventId != null && lastEventId.matches("^\\d{1,12}-\\d{1,9}$")) {
            resumeFrom = Instant.ofEpochSecond(Long.parseLong(lastEventId.substring(0, lastEventId.indexOf('-')))).toString();
        }
        ObservabilityUseCase.LogSession session = observability.openLogs(actor(request), DeploymentId.parse(id),
            new Models.LogQuery(base.tail(), resumeFrom, base.service(), true, base.level()));
        SseEmitter emitter = new SseEmitter(0L);
        AtomicBoolean closed = new AtomicBoolean();
        AtomicLong sequence = new AtomicLong();
        ScheduledFuture<?> heartbeat = scheduler.scheduleAtFixedRate(() -> send(emitter, closed, SseEmitter.event().name("heartbeat").data("")),
            15, 15, TimeUnit.SECONDS);
        Runnable[] unregister = {() -> { }};
        Runnable cleanup = () -> {
            closed.set(true);
            unregister[0].run();
            heartbeat.cancel(false);
            session.close();
        };
        try {
            unregister[0] = streams.register(() -> {
                closed.set(true);
                emitter.complete();
            });
        } catch (RuntimeException error) {
            cleanup.run();
            throw error;
        }
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
        Thread.ofVirtual().name("log-stream").start(() -> {
            try {
                session.run(entry -> send(emitter, closed, SseEmitter.event().id(entry.ts().getEpochSecond() + "-" + sequence.incrementAndGet())
                    .name("log").data(entry, MediaType.APPLICATION_JSON)), closed::get);
                if (!closed.get()) emitter.complete();
            } catch (RuntimeException error) {
                if (!closed.get()) emitter.complete();
            } finally {
                cleanup.run();
            }
        });
        return emitter;
    }

    static void send(SseEmitter emitter, AtomicBoolean closed, SseEmitter.SseEventBuilder event) {
        if (closed.get()) return;
        synchronized (emitter) {
            try {
                emitter.send(event);
            } catch (IOException | IllegalStateException error) {
                closed.set(true);
            }
        }
    }
}
