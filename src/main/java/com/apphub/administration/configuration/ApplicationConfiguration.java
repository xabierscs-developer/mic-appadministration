package com.apphub.administration.configuration;

import com.apphub.administration.adapters.out.crypto.AesGcmCipher;
import com.apphub.administration.adapters.out.crypto.BcryptPasswordHasher;
import com.apphub.administration.adapters.out.metrics.PrometheusMetrics;
import com.apphub.administration.adapters.out.notification.EmailNotifier;
import com.apphub.administration.adapters.out.notification.HttpNotifier;
import com.apphub.administration.adapters.out.persistence.JdbcStores;
import com.apphub.administration.adapters.out.persistence.LegacyOperationImporter;
import com.apphub.administration.adapters.out.runtime.ExecutorHttpRuntime;
import com.apphub.administration.adapters.out.runtime.FakeRuntime;
import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.application.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;

/** Raíz de composición: conecta puertos, servicios de aplicación y adaptadores. */
@Configuration
public class ApplicationConfiguration {
    static String secret(String value, String file, String name) throws IOException {
        if (file != null && !file.isBlank()) return Files.readString(Path.of(file), StandardCharsets.UTF_8).trim();
        return value == null || value.isBlank() ? null : value;
    }

    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService scheduler() { return Executors.newScheduledThreadPool(2, Thread.ofPlatform().name("admin-scheduler-", 0).daemon().factory()); }

    // ---- Puertos de salida: persistencia ----
    @Bean Repositories.Users users(JdbcClient db) { return new JdbcStores.Users(db); }
    @Bean Repositories.CiTokens ciTokens(JdbcClient db) { return new JdbcStores.CiTokens(db); }
    @Bean Repositories.Operations operationStore(JdbcClient db, ObjectMapper mapper) { return new JdbcStores.Operations(db, mapper); }
    @Bean Repositories.Releases releaseStore(JdbcClient db) { return new JdbcStores.Releases(db); }
    @Bean Repositories.Audit auditStore(JdbcClient db, ObjectMapper mapper) { return new JdbcStores.Audit(db, mapper); }
    @Bean Repositories.Alerts alertStore(JdbcClient db, ObjectMapper mapper) { return new JdbcStores.Alerts(db, mapper); }
    @Bean Repositories.Channels channelStore(JdbcClient db, ObjectMapper mapper) { return new JdbcStores.Channels(db, mapper); }
    @Bean Repositories.Settings settingsStore(JdbcClient db) { return new JdbcStores.Settings(db); }

    // ---- Puertos de salida: runtime ----
    @Bean
    @Profile({"dev", "test"})
    RuntimePort fakeRuntime(@Value("${admin.fake-runtime.latency:300ms}") Duration latency) { return new FakeRuntime(latency); }

    @Bean
    @Profile("!dev & !test")
    RuntimePort executorRuntime(@Value("${admin.executor.url:http://executor:8091}") String url,
                                @Value("${admin.executor.token-file:}") String tokenFile, ObjectMapper mapper) {
        if (tokenFile.isBlank()) throw new IllegalStateException("Configura EXECUTOR_TOKEN_FILE con el token del executor.");
        return new ExecutorHttpRuntime(URI.create(url), ExecutorHttpRuntime.tokenFile(Path.of(tokenFile)), mapper, Duration.ofSeconds(10));
    }

    @Bean
    MetricsPort metrics(@Value("${admin.prometheus.url:}") String url, ObjectMapper mapper) {
        return new PrometheusMetrics(url.isBlank() ? null : URI.create(url), mapper);
    }

    // ---- Puertos de salida: cifrado, hash, notificaciones ----
    @Bean
    SecretCipherPort cipher(@Value("${admin.secret-key-file:}") String keyFile, @Value("${admin.data-dir}") String dataDir,
                            Environment environment) throws IOException {
        if (!keyFile.isBlank()) return new AesGcmCipher(Files.readAllBytes(Path.of(keyFile)));
        if (!environment.acceptsProfiles(Profiles.of("dev", "test"))) {
            throw new IllegalStateException("Configura ADMIN_SECRET_KEY_FILE con la clave de cifrado de secretos.");
        }
        Path generated = Path.of(dataDir).toAbsolutePath().resolve("dev-secret.key");
        if (!Files.exists(generated)) {
            Files.createDirectories(generated.getParent());
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            Files.write(generated, bytes);
        }
        return new AesGcmCipher(Files.readAllBytes(generated));
    }

    @Bean
    PasswordHasherPort passwordHasher(@Value("${admin.bcrypt-strength:12}") int strength) { return new BcryptPasswordHasher(strength); }

    @Bean
    List<NotifierPort> notifiers(ObjectMapper mapper, ObjectProvider<JavaMailSender> mail, @Value("${admin.mail.from:appadmin@localhost}") String from,
                                 @Value("${admin.telegram.base-url:https://api.telegram.org}") String telegram) {
        List<NotifierPort> list = new ArrayList<>();
        list.add(new HttpNotifier(mapper, telegram));
        mail.ifAvailable(sender -> list.add(new EmailNotifier(sender, from)));
        return list;
    }

    // ---- Núcleo de aplicación ----
    @Bean AuditLog auditLog(Repositories.Audit audit, Clock clock) { return new AuditLog(audit, clock); }

    @Bean EventBus eventBus(Clock clock) { return new EventBus(clock); }

    @Bean
    CatalogProvider catalogProvider(RuntimePort runtime, Clock clock, @Value("${admin.catalog.ttl:30s}") Duration ttl) {
        return new CatalogProvider(runtime, clock, ttl);
    }

    @Bean
    AuthUseCase authUseCase(Repositories.Users users, Repositories.CiTokens tokens, PasswordHasherPort hasher, AuditLog audit, Clock clock) {
        return new AuthService(users, tokens, hasher, audit, clock);
    }

    @Bean
    UserUseCase userUseCase(Repositories.Users users, PasswordHasherPort hasher, AuditLog audit, Clock clock) {
        return new UserService(users, hasher, audit, clock);
    }

    @Bean
    CiTokenUseCase ciTokenUseCase(Repositories.CiTokens tokens, AuditLog audit, Clock clock) { return new CiTokenService(tokens, audit, clock); }

    @Bean
    CatalogUseCase catalogUseCase(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations, Repositories.Releases releases,
                                  AuditLog audit, Clock clock) {
        return new CatalogService(catalog, runtime, operations, releases, audit, clock);
    }

    @Bean(destroyMethod = "close")
    OperationRunner operationRunner(Repositories.Operations operations, Repositories.Releases releases, RuntimePort runtime, EventBus events,
            AuditLog audit, Clock clock, @Value("${admin.operations.poll-interval:1s}") Duration poll,
            @Value("${admin.operations.timeout:20m}") Duration timeout) {
        return new OperationRunner(operations, releases, runtime, events, audit, clock, Executors.newVirtualThreadPerTaskExecutor(), poll, timeout);
    }

    @Bean
    OperationUseCase operationUseCase(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations, OperationRunner runner,
                                      AuditLog audit) {
        return new OperationService(catalog, runtime, operations, runner, audit);
    }

    @Bean
    ReleaseUseCase releaseUseCase(CatalogProvider catalog, Repositories.Releases releases, RuntimePort runtime, OperationRunner runner,
                                  AuditLog audit, Clock clock) {
        return new ReleaseService(catalog, releases, runtime, runner, audit, clock);
    }

    @Bean
    EnvironmentUseCase environmentUseCase(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations,
            Repositories.Settings settings, OperationRunner runner, EventBus events, AuditLog audit, Clock clock) {
        return new EnvironmentService(catalog, runtime, operations, settings, runner, events, audit, clock);
    }

    @Bean
    ObservabilityUseCase observabilityUseCase(CatalogProvider catalog, RuntimePort runtime, MetricsPort metrics, AuditLog audit, Clock clock,
            @Value("${admin.logs.max-streams:20}") int max, @Value("${admin.logs.max-streams-per-user:3}") int perUser) {
        return new ObservabilityService(catalog, runtime, metrics, audit, clock, max, perUser);
    }

    @Bean(destroyMethod = "shutdownNow")
    ExecutorService notificationExecutor() { return Executors.newFixedThreadPool(2); }

    @Bean
    NotificationDispatcher notificationDispatcher(Repositories.Channels channels, SecretCipherPort cipher, List<NotifierPort> notifiers,
                                                  ExecutorService notificationExecutor) {
        return new NotificationDispatcher(channels, cipher, notifiers, notificationExecutor);
    }

    @Bean
    NotificationChannelUseCase notificationChannelUseCase(Repositories.Channels channels, NotificationDispatcher dispatcher, AuditLog audit, Clock clock) {
        return new NotificationChannelService(channels, dispatcher, audit, clock);
    }

    @Bean
    AlertUseCase alertUseCase(Repositories.Alerts alerts, EventBus events, NotificationDispatcher dispatcher, AuditLog audit, Clock clock) {
        return new AlertService(alerts, events, dispatcher, audit, clock);
    }

    @Bean
    AuditUseCase auditUseCase(Repositories.Audit repository, AuditLog audit) { return new AuditService(repository, audit); }

    @Bean
    HostUseCase hostUseCase(Repositories.Operations operations, RuntimePort runtime, MetricsPort metrics, AuthUseCase auth, OperationRunner runner,
                            AuditLog audit, Clock clock, @Value("${admin.backup.stale-after:36h}") Duration staleAfter) {
        return new HostService(operations, runtime, metrics, auth, runner, audit, clock, staleAfter);
    }

    @Bean
    DeploymentStatusMonitor deploymentStatusMonitor(CatalogProvider catalog, RuntimePort runtime, EventBus events) {
        return new DeploymentStatusMonitor(catalog, runtime, events);
    }

    /** Arranque: importa el JSON antiguo, crea el admin inicial y retoma o falla las operaciones activas. */
    @Bean
    ApplicationRunner bootstrap(AuthUseCase auth, Repositories.Operations operations, OperationRunner runner, ObjectMapper mapper,
            @Value("${admin.data-dir}") String dataDir, @Value("${admin.password:}") String password,
            @Value("${admin.password-file:}") String passwordFile) {
        return args -> {
            new LegacyOperationImporter(Path.of(dataDir).toAbsolutePath().normalize(), operations, mapper).importIfPresent();
            auth.bootstrapAdmin(secret(password, passwordFile, "ADMIN_PASSWORD"));
            runner.resume();
        };
    }
}
