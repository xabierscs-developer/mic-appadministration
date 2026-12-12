package com.apphub.administration.adapters.in.web;

import com.apphub.administration.domain.AdministrationException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * Streams SSE abiertos. Al empezar a cerrarse el contexto (antes de la fase de apagado ordenado del servidor web)
 * se cierran todos, para que no retengan el apagado hasta el timeout.
 */
@Component
public class StreamRegistry implements ApplicationListener<ContextClosedEvent> {
    private static final Logger log = LoggerFactory.getLogger(StreamRegistry.class);
    private final Set<Runnable> closers = ConcurrentHashMap.newKeySet();
    private volatile boolean closing;

    /** Registra un cierre; devuelve la accion que lo da de baja. Falla si ya se esta apagando. */
    public Runnable register(Runnable closer) {
        if (closing) throw AdministrationException.unavailable("La API se esta apagando.");
        closers.add(closer);
        if (closing) {
            closers.remove(closer);
            throw AdministrationException.unavailable("La API se esta apagando.");
        }
        return () -> closers.remove(closer);
    }

    public int open() { return closers.size(); }

    public void closeAll() {
        closing = true;
        for (Runnable closer : closers) {
            try {
                closer.run();
            } catch (RuntimeException error) {
                log.debug("Error al cerrar un stream ({})", error.getClass().getSimpleName());
            }
        }
        closers.clear();
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) { closeAll(); }
}
