package com.apphub.administration.domain;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** Limitador de ventana deslizante en memoria con bloqueo temporal opcional tras superar el máximo. */
public final class RateLimiter {
    private record State(Deque<Instant> hits, Instant blockedUntil) {}

    private final int max;
    private final Duration window;
    private final Duration block;
    private final Clock clock;
    private final Map<String, State> states = new HashMap<>();

    public RateLimiter(int max, Duration window, Duration block, Clock clock) {
        this.max = max;
        this.window = window;
        this.block = block;
        this.clock = clock;
    }

    /** Registra un intento (o un fallo). Devuelve false si ya se superó el límite. */
    public synchronized boolean tryAcquire(String key) {
        Instant now = clock.instant();
        State state = states.computeIfAbsent(key, k -> new State(new ArrayDeque<>(), null));
        if (isBlocked(state, now)) return false;
        evict(state, now);
        if (state.hits().size() >= max) {
            if (!block.isZero()) states.put(key, new State(state.hits(), now.plus(block)));
            return false;
        }
        state.hits().addLast(now);
        return true;
    }

    /** Comprueba sin consumir. */
    public synchronized boolean allowed(String key) {
        Instant now = clock.instant();
        State state = states.get(key);
        if (state == null) return true;
        if (isBlocked(state, now)) return false;
        evict(state, now);
        return state.hits().size() < max;
    }

    /** Registra un intento fallido sin comprobar. */
    public synchronized void record(String key) {
        Instant now = clock.instant();
        State state = states.computeIfAbsent(key, k -> new State(new ArrayDeque<>(), null));
        evict(state, now);
        state.hits().addLast(now);
        if (state.hits().size() >= max && !block.isZero()) states.put(key, new State(state.hits(), now.plus(block)));
    }

    public synchronized void reset(String key) { states.remove(key); }

    private boolean isBlocked(State state, Instant now) { return state.blockedUntil() != null && state.blockedUntil().isAfter(now); }

    private void evict(State state, Instant now) {
        Instant limit = now.minus(window);
        while (!state.hits().isEmpty() && state.hits().peekFirst().isBefore(limit)) state.hits().removeFirst();
        if (states.size() > 10_000) states.entrySet().removeIf(e -> e.getValue().hits().isEmpty() && !isBlocked(e.getValue(), now));
    }
}
