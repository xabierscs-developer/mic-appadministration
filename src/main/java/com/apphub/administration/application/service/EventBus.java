package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Bus de eventos interno con búfer circular para reanudar con Last-Event-ID. */
public class EventBus implements EventPublisherPort, EventUseCase {
    private static final int BUFFER = 500;
    private final Clock clock;
    private final Deque<Models.PanelEvent> recent = new ArrayDeque<>();
    private final List<Consumer<Models.PanelEvent>> listeners = new CopyOnWriteArrayList<>();
    private long sequence;

    public EventBus(Clock clock) { this.clock = clock; }

    @Override
    public void publish(String type, String environment, Object data) {
        Models.PanelEvent event;
        synchronized (this) {
            event = new Models.PanelEvent(Long.toString(++sequence), type, clock.instant(), data, environment);
            recent.addLast(event);
            while (recent.size() > BUFFER) recent.removeFirst();
        }
        for (Consumer<Models.PanelEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException error) {
                listeners.remove(listener);
            }
        }
    }

    @Override
    public Subscription subscribe(Actor actor, String lastEventId, Consumer<Models.PanelEvent> listener) {
        if (actor.isCi()) throw AdministrationException.forbidden("Un token CI solo puede crear releases.");
        long after = -1;
        try {
            if (lastEventId != null && !lastEventId.isBlank()) after = Long.parseLong(lastEventId.trim());
        } catch (NumberFormatException error) {
            after = -1;
        }
        List<Models.PanelEvent> replay;
        synchronized (this) {
            long from = after;
            replay = from < 0 ? List.of() : recent.stream().filter(e -> Long.parseLong(e.id()) > from).toList();
            listeners.add(listener);
        }
        replay.forEach(listener);
        return () -> listeners.remove(listener);
    }
}