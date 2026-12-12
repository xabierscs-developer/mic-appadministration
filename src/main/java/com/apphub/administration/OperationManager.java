package com.apphub.administration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class OperationManager {
    public static final String APP_ID = "libreria-punto-aparte";
    private static final Logger log = LoggerFactory.getLogger(OperationManager.class);
    private final Path directory;
    private final Path file;
    private final ObjectMapper mapper;
    private final ComposeGateway compose;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final List<Entry> records = new ArrayList<>();
    private FileChannel lockChannel;
    private FileLock lock;
    private boolean closing;
    public record Entry(String key, Models.Operation operation) {}

    public OperationManager(@Value("${admin.data-dir}") String directory, ObjectMapper mapper, ComposeGateway compose) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.file = this.directory.resolve("operations.json");
        this.mapper = mapper;
        this.compose = compose;
    }

    @PostConstruct
    public synchronized void initialize() throws IOException {
        Files.createDirectories(directory);
        lockChannel = FileChannel.open(directory.resolve("service.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try { lock = lockChannel.tryLock(); }
        catch (RuntimeException | IOException error) { lockChannel.close(); throw error; }
        if (lock == null) {
            lockChannel.close();
            throw new IOException("Otro proceso administra este almacén.");
        }
        try {
            if (Files.exists(file)) records.addAll(mapper.readValue(file.toFile(), new TypeReference<List<Entry>>() {}));
            for (int index = 0; index < records.size(); index++) {
                Entry entry = records.get(index);
                if (entry.operation().active()) {
                    records.set(index, new Entry(entry.key(), entry.operation().withStatus("failed",
                        failure("El administrador se reinició. Consulta el estado del despliegue antes de reintentar."))));
                }
            }
            save();
        } catch (IOException | RuntimeException error) {
            lock.release();
            lockChannel.close();
            throw error;
        }
    }

    private void save() throws IOException {
        Path temporary = directory.resolve("operations.json.tmp");
        mapper.writeValue(temporary.toFile(), records);
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException error) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public void validate(String appId, String environment) {
        if (!APP_ID.equals(appId) || !List.of("pre", "pro").contains(environment)) {
            throw new ApiException(404, "Aplicación o entorno inexistente.");
        }
    }

    public Models.Deployment deployment(String appId, String environment) throws IOException, InterruptedException {
        validate(appId, environment);
        return withActive(compose.inspect(appId, environment));
    }

    private synchronized Models.Deployment withActive(Models.Deployment deployment) {
        String activeId = records.stream().map(Entry::operation)
            .filter(operation -> operation.appId().equals(deployment.appId()) && operation.environment().equals(deployment.environment()) && operation.active())
            .map(Models.Operation::id).findFirst().orElse(null);
        return deployment.withOperation(activeId);
    }

    public List<Models.Application> applications() {
        List<Models.Deployment> deployments = new ArrayList<>();
        for (String environment : List.of("pre", "pro")) {
            try {
                deployments.add(deployment(APP_ID, environment));
            } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                deployments.add(withActive(new Models.Deployment(APP_ID, environment, "unknown", List.of(), Instant.now(), null)));
            }
        }
        return List.of(new Models.Application(APP_ID, "Librería Punto Aparte", deployments));
    }

    public synchronized Models.Operation get(String appId, String environment, String id) {
        validate(appId, environment);
        return records.stream().map(Entry::operation).filter(operation -> operation.appId().equals(appId) &&
            operation.environment().equals(environment) && operation.id().equals(id)).findFirst()
            .orElseThrow(() -> new ApiException(404, "Operación inexistente en este despliegue."));
    }

    public synchronized Models.Operation create(String appId, String environment, String key, String action, String user)
            throws IOException, InterruptedException {
        validate(appId, environment);
        if (closing) throw new ApiException(503, "El administrador se está apagando.");
        if (key == null || !key.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new ApiException(400, "Idempotency-Key debe ser un UUID.");
        }
        for (Entry entry : records) {
            Models.Operation operation = entry.operation();
            if (operation.appId().equals(appId) && operation.environment().equals(environment) &&
                operation.requestedBy().equals(user) && entry.key().equalsIgnoreCase(key)) {
                if (!operation.action().equals(action)) throw new ApiException(409, "La clave ya identifica otra acción.");
                return operation;
            }
        }
        if (records.stream().map(Entry::operation).anyMatch(operation -> operation.appId().equals(appId) &&
                operation.environment().equals(environment) && operation.active())) {
            throw new ApiException(409, "Ya hay una operación en curso para este despliegue.");
        }
        if (action.equals("restart")) {
            Models.Deployment current = compose.inspect(appId, environment);
            String app = current.services().stream().filter(service -> service.name().equals("app")).map(Models.Service::state).findFirst().orElse("unknown");
            String mysql = current.services().stream().filter(service -> service.name().equals("mysql")).map(Models.Service::state).findFirst().orElse("unknown");
            if (!List.of("running", "unhealthy", "starting").contains(app) || !mysql.equals("running")) {
                throw new ApiException(409, "Para reiniciar, la aplicación debe estar arrancada y MySQL debe estar saludable.");
            }
        }
        Models.Operation operation = new Models.Operation(UUID.randomUUID().toString(), appId, environment, action,
            "queued", user, Instant.now(), null, null);
        Entry entry = new Entry(key, operation);
        records.add(entry);
        try { save(); }
        catch (IOException error) { records.remove(entry); throw error; }
        executor.submit(() -> execute(operation));
        return operation;
    }

    private void execute(Models.Operation operation) {
        try {
            update(operation.withStatus("running", null));
            compose.run(operation.appId(), operation.environment(), operation.action());
            update(operation.withStatus("succeeded", null));
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("Operation {} failed ({})", operation.id(), error.getClass().getSimpleName());
            try {
                update(operation.withStatus("failed", failure("No se pudo completar la acción. Consulta el estado del despliegue y el registro del servicio.")));
            } catch (IOException persistenceError) {
                log.error("Cannot persist operation {} result", operation.id());
            }
        }
    }

    private synchronized void update(Models.Operation operation) throws IOException {
        for (int index = 0; index < records.size(); index++) {
            Entry entry = records.get(index);
            if (entry.operation().id().equals(operation.id())) {
                records.set(index, new Entry(entry.key(), operation));
                save();
                return;
            }
        }
    }

    private Models.Problem failure(String detail) {
        return new Models.Problem("about:blank", "Acción fallida", 503, detail);
    }

    @PreDestroy
    public void close() throws IOException, InterruptedException {
        synchronized (this) { closing = true; }
        executor.shutdown();
        if (!executor.awaitTermination(8, TimeUnit.MINUTES)) {
            executor.shutdownNow();
            executor.awaitTermination(15, TimeUnit.SECONDS);
        }
        if (lock != null && lock.isValid()) lock.release();
        if (lockChannel != null && lockChannel.isOpen()) lockChannel.close();
    }
}
