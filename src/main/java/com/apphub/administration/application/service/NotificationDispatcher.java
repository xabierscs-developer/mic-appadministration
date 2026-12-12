package com.apphub.administration.application.service;

import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Envía mensajes a los canales activos cuya severidad mínima se alcanza. Los secretos se descifran solo aquí. */
public class NotificationDispatcher {
    public static final String MASK = "********";
    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);
    private final Repositories.Channels channels;
    private final SecretCipherPort cipher;
    private final List<NotifierPort> notifiers;
    private final ExecutorService executor;

    public NotificationDispatcher(Repositories.Channels channels, SecretCipherPort cipher, List<NotifierPort> notifiers, ExecutorService executor) {
        this.channels = channels;
        this.cipher = cipher;
        this.notifiers = notifiers;
        this.executor = executor;
    }

    public void dispatch(Models.NotificationMessage message) {
        for (Models.NotificationChannel channel : channels.list()) {
            if (!channel.enabled() || Models.Alert.rank(message.severity()) < Models.Alert.rank(channel.minSeverity())) continue;
            executor.submit(() -> {
                try {
                    sendNow(channel, message);
                } catch (RuntimeException error) {
                    log.warn("Fallo al notificar por el canal {} ({})", channel.id(), error.getClass().getSimpleName());
                }
            });
        }
    }

    public Models.NotificationResult sendNow(Models.NotificationChannel channel, Models.NotificationMessage message) {
        Models.NotificationChannel plain = new Models.NotificationChannel(channel.id(), channel.name(), channel.type(), channel.enabled(),
            channel.minSeverity(), decrypt(channel), channel.createdAt(), channel.lastTestAt(), channel.lastTestOk());
        NotifierPort notifier = notifiers.stream().filter(n -> n.supports(channel.type())).findFirst()
            .orElseThrow(() -> AdministrationException.unavailable("No hay notificador para " + channel.type() + "."));
        return notifier.send(plain, message);
    }

    public Map<String, Object> encrypt(String type, Map<String, Object> config) {
        Map<String, Object> result = new LinkedHashMap<>(config);
        for (String secret : Validation.CHANNEL_SECRETS.getOrDefault(type, Set.of())) {
            if (result.get(secret) instanceof String value && !value.isEmpty()) result.put(secret, cipher.encrypt(value));
        }
        return result;
    }

    private Map<String, Object> decrypt(Models.NotificationChannel channel) {
        Map<String, Object> result = new LinkedHashMap<>(channel.config());
        for (String secret : Validation.CHANNEL_SECRETS.getOrDefault(channel.type(), Set.of())) {
            if (result.get(secret) instanceof String value && !value.isEmpty()) result.put(secret, cipher.decrypt(value));
        }
        return result;
    }

    public Map<String, Object> mask(String type, Map<String, Object> config) {
        Map<String, Object> result = new LinkedHashMap<>(config);
        for (String secret : Validation.CHANNEL_SECRETS.getOrDefault(type, Set.of())) {
            if (result.get(secret) instanceof String value && !value.isEmpty()) result.put(secret, MASK);
        }
        return result;
    }
}
