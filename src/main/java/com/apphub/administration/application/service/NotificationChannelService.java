package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class NotificationChannelService implements NotificationChannelUseCase {
    private static final Map<String, Set<String>> ALLOWED = Map.of(
        "ntfy", Set.of("url", "topic", "token"), "telegram", Set.of("botToken", "chatId"),
        "email", Set.of("to", "from", "smtpHost", "smtpPassword"), "webhook", Set.of("url", "secret"));
    private final Repositories.Channels channels;
    private final NotificationDispatcher dispatcher;
    private final AuditLog audit;
    private final Clock clock;

    public NotificationChannelService(Repositories.Channels channels, NotificationDispatcher dispatcher, AuditLog audit, Clock clock) {
        this.channels = channels;
        this.dispatcher = dispatcher;
        this.audit = audit;
        this.clock = clock;
    }

    private Models.NotificationChannel masked(Models.NotificationChannel channel) {
        return new Models.NotificationChannel(channel.id(), channel.name(), channel.type(), channel.enabled(), channel.minSeverity(),
            dispatcher.mask(channel.type(), channel.config()), channel.createdAt(), channel.lastTestAt(), channel.lastTestOk());
    }

    @Override
    public List<Models.NotificationChannel> list(Actor actor) {
        audit.require(actor, Role.ADMIN, null, "channel.list", "notification-channels");
        return channels.list().stream().map(this::masked).toList();
    }

    @Override
    public Models.NotificationChannel get(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "channel.get", "channel:" + id);
        return masked(find(id));
    }

    private Models.NotificationChannel find(String id) {
        return channels.find(Validation.uuid(id)).orElseThrow(() -> AdministrationException.notFound("Canal inexistente."));
    }

    private void validateConfig(String type, Map<String, Object> config, boolean requireAll) {
        Set<String> allowed = ALLOWED.get(type);
        for (Map.Entry<String, Object> entry : config.entrySet()) {
            if (!allowed.contains(entry.getKey()) || !(entry.getValue() instanceof String text) || text.length() > 500) {
                throw AdministrationException.invalid("Configuración inválida para el canal " + type + ".");
            }
            if (entry.getKey().equals("url") && !text.matches("^https?://\\S+$")) throw AdministrationException.invalid("url inválida.");
        }
        if (requireAll) {
            for (String required : Validation.CHANNEL_REQUIRED.get(type)) {
                if (!(config.get(required) instanceof String text) || text.isBlank()) {
                    throw AdministrationException.invalid("Falta la clave de configuración " + required + ".");
                }
            }
        }
    }

    @Override
    public Models.NotificationChannel create(Actor actor, ChannelInput input) {
        audit.require(actor, Role.ADMIN, null, "channel.create", "notification-channels");
        if (input.name() == null || input.name().isBlank() || input.name().length() > 80) throw AdministrationException.invalid("Nombre inválido.");
        if (input.type() == null || !Validation.CHANNEL_TYPES.contains(input.type())) throw AdministrationException.invalid("Tipo de canal inválido.");
        String severity = input.minSeverity() == null ? "warning" : Validation.severity(input.minSeverity());
        Map<String, Object> config = input.config() == null ? Map.of() : input.config();
        validateConfig(input.type(), config, true);
        if (channels.nameExists(input.name(), null)) throw AdministrationException.conflict("Ya existe un canal con ese nombre.");
        Models.NotificationChannel channel = new Models.NotificationChannel(UUID.randomUUID().toString(), input.name(), input.type(),
            input.enabled() == null || input.enabled(), severity, dispatcher.encrypt(input.type(), config), clock.instant(), null, null);
        channels.insert(channel);
        audit.success(actor, "channel.create", "channel:" + channel.id(), Map.of("type", channel.type(), "name", channel.name()));
        return masked(channel);
    }

    @Override
    public Models.NotificationChannel update(Actor actor, String id, ChannelInput patch) {
        audit.require(actor, Role.ADMIN, null, "channel.update", "channel:" + id);
        Models.NotificationChannel current = find(id);
        String name = patch.name() == null ? current.name() : patch.name();
        if (name.isBlank() || name.length() > 80) throw AdministrationException.invalid("Nombre inválido.");
        if (channels.nameExists(name, current.id())) throw AdministrationException.conflict("Ya existe un canal con ese nombre.");
        Map<String, Object> config = new LinkedHashMap<>(current.config());
        if (patch.config() != null) {
            validateConfig(current.type(), patch.config(), false);
            Map<String, Object> incoming = new LinkedHashMap<>(patch.config());
            incoming.values().removeIf(NotificationDispatcher.MASK::equals);
            config.putAll(dispatcher.encrypt(current.type(), incoming));
        }
        Models.NotificationChannel next = new Models.NotificationChannel(current.id(), name, current.type(),
            patch.enabled() == null ? current.enabled() : patch.enabled(),
            patch.minSeverity() == null ? current.minSeverity() : Validation.severity(patch.minSeverity()),
            config, current.createdAt(), current.lastTestAt(), current.lastTestOk());
        channels.update(next);
        audit.success(actor, "channel.update", "channel:" + id, Map.of("name", name));
        return masked(next);
    }

    @Override
    public void delete(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "channel.delete", "channel:" + id);
        Models.NotificationChannel current = find(id);
        channels.delete(current.id());
        audit.success(actor, "channel.delete", "channel:" + id, Map.of("name", current.name()));
    }

    @Override
    public Models.NotificationResult test(Actor actor, String id) {
        audit.require(actor, Role.ADMIN, null, "channel.test", "channel:" + id);
        Models.NotificationChannel current = find(id);
        Models.NotificationResult result;
        try {
            result = dispatcher.sendNow(current, new Models.NotificationMessage("Prueba de notificación",
                "Mensaje de prueba de la administración de aplicaciones.", "info", "firing"));
        } catch (AdministrationException error) {
            audit.failure(actor, "channel.test", "channel:" + id, error.reason().name());
            throw error;
        }
        channels.update(new Models.NotificationChannel(current.id(), current.name(), current.type(), current.enabled(), current.minSeverity(),
            current.config(), current.createdAt(), clock.instant(), result.ok()));
        audit.record(actor, "channel.test", "channel:" + id, result.ok() ? "success" : "failure", Map.of());
        return result;
    }
}
