package com.apphub.administration.application.port.out;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Puertos de persistencia. */
public final class Repositories {
    private Repositories() {}

    public interface Users {
        long count();
        Optional<Models.User> findById(String id);
        Optional<Models.User> findByUsername(String username);
        Models.Page<Models.User> list(int limit, String cursor);
        void insert(Models.User user);
        void update(Models.User user);
        void touchLogin(String id, Instant at);
        long countActiveAdmins();
    }

    public interface CiTokens {
        void insert(Models.CiToken token);
        Optional<Models.CiToken> findByHash(String hash);
        Optional<Models.CiToken> findById(String id);
        List<Models.CiToken> list();
        void revoke(String id);
        void touch(String id, Instant at);
    }

    public interface Operations {
        void insert(Models.StoredOperation operation);
        void update(Models.Operation operation);
        Optional<Models.Operation> find(String id);
        Optional<Models.StoredOperation> findByIdempotency(String key, String requestedBy, String appId, String environment);
        List<Models.Operation> active();
        Optional<Models.Operation> activeFor(Models.Scope scope, String appId, String environment);
        Optional<Models.Operation> latestHost(String action);
        boolean hasImported(String id);
    }

    public interface Releases {
        void insert(Models.Release release);
        void update(Models.Release release);
        Optional<Models.Release> find(String id);
        Optional<Models.Release> findByOperation(String operationId);
        /** Última release con éxito (la vigente). */
        Optional<Models.Release> current(String deploymentId);
        Models.Page<Models.Release> list(String deploymentId, int limit, String cursor);
        List<Models.Release> succeeded(String deploymentId);
    }

    public interface Audit {
        /** Solo inserción: la aplicación nunca actualiza ni borra auditoría. */
        void append(Models.AuditRecord record);
        Models.Page<Models.AuditRecord> list(Models.AuditFilter filter, int limit, String cursor);
    }

    public interface Alerts {
        /** Devuelve el estado previo si existía. */
        Optional<Models.Alert> upsert(Models.Alert alert);
        Models.Page<Models.Alert> list(String status, String severity, int limit, String cursor);
    }

    public interface Channels {
        /** La configuración llega con los campos secretos ya cifrados. */
        void insert(Models.NotificationChannel channel);
        void update(Models.NotificationChannel channel);
        Optional<Models.NotificationChannel> find(String id);
        List<Models.NotificationChannel> list();
        boolean nameExists(String name, String exceptId);
        void delete(String id);
    }

    public interface Settings {
        Optional<String> get(String key);
        void put(String key, String value);
        void remove(String key);
    }
}