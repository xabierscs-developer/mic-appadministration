package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.StreamRegistry;
import com.apphub.administration.adapters.in.web.Views;
import com.apphub.administration.application.port.in.EventUseCase;
import com.apphub.administration.domain.Actor;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Models;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/administration/v1")
public class EventsController {
    private static final Set<String> TYPES = Set.of("operation.updated", "deployment.status", "alert.fired", "alert.resolved", "environment.changed");
    private final EventUseCase events;
    private final int maxConnections;
    private final AtomicInteger connections = new AtomicInteger();

    private final StreamRegistry streams;

    public EventsController(EventUseCase events, StreamRegistry streams, @Value("${admin.events.max-connections:50}") int maxConnections) {
        this.events = events;
        this.streams = streams;
        this.maxConnections = maxConnections;
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream(@RequestParam(required = false) String types, @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                      HttpServletRequest request) {
        Actor actor = AccessInterceptor.actor(request);
        Set<String> filter = types == null || types.isBlank() ? TYPES : Set.of(types.split(","));
        if (!TYPES.containsAll(filter)) throw AdministrationException.invalid("Tipo de evento inválido.");
        if (connections.incrementAndGet() > maxConnections) {
            connections.decrementAndGet();
            throw new AdministrationException(AdministrationException.Reason.TOO_MANY_REQUESTS, "Demasiadas conexiones de eventos.");
        }
        BlockingQueue<Models.PanelEvent> queue = new ArrayBlockingQueue<>(256);
        EventUseCase.Subscription subscription;
        try {
            subscription = events.subscribe(actor, lastEventId, event -> {
                if (filter.contains(event.type()) && !queue.offer(event)) throw new IllegalStateException("Suscriptor lento");
            });
        } catch (RuntimeException error) {
            connections.decrementAndGet();
            throw error;
        }
        SseEmitter emitter = new SseEmitter(0L);
        AtomicBoolean closed = new AtomicBoolean();
        Runnable[] unregister = {() -> { }};
        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                unregister[0].run();
                subscription.close();
                connections.decrementAndGet();
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
        Thread worker = Thread.ofVirtual().name("event-stream").unstarted(() -> {
            try {
                while (!closed.get()) {
                    Models.PanelEvent event = queue.poll(15, TimeUnit.SECONDS);
                    if (closed.get()) break;
                    if (event == null) {
                        ObservabilityController.send(emitter, closed, SseEmitter.event().name("heartbeat").data(""));
                    } else {
                        ObservabilityController.send(emitter, closed, SseEmitter.event().id(event.id()).name(event.type())
                            .data(new Views.EventView(event.type(), event.occurredAt(), Views.eventData(event.data())), MediaType.APPLICATION_JSON));
                    }
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } finally {
                cleanup.run();
                emitter.complete();
            }
        });
        try {
            unregister[0] = streams.register(() -> {
                worker.interrupt();
                emitter.complete();
            });
        } catch (RuntimeException error) {
            cleanup.run();
            throw error;
        }
        worker.start();
        return emitter;
    }
}
