package com.apphub.administration;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

/** Un stream SSE abierto (eventos o logs) no debe retener el apagado ordenado (timeout de 30 s). */
class ShutdownTest {
    private static final String BASE = "/api/administration/v1";

    @Test
    void openSseStreamsAreClosedWhenShutdownStarts() throws Exception {
        String data = Files.createTempDirectory("appadministration-shutdown-").toString();
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(AdministrationApplication.class)
            .profiles("test").properties("server.port=0", "admin.data-dir=" + data).run()) {
            String root = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + BASE;
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpResponse<String> login = client.send(HttpRequest.newBuilder(URI.create(root + "/session")).header("Origin", "http://localhost:5173")
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"administration-test-password\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(login.statusCode()).isEqualTo(200);
            String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];

            // El stream de eventos no emite cabeceras hasta el primer evento/heartbeat; se lanzan de forma asincrona.
            List<CompletableFuture<HttpResponse<InputStream>>> streams = new ArrayList<>();
            for (String path : new String[] {"/events", "/deployments/libreria-punto-aparte:pro/logs?tail=2"}) {
                streams.add(client.sendAsync(HttpRequest.newBuilder(URI.create(root + path)).header("Cookie", cookie)
                    .header("Accept", "text/event-stream").build(), HttpResponse.BodyHandlers.ofInputStream()));
            }
            Thread.sleep(2000);
            assertThat(streams.get(1).isDone()).as("el stream de logs esta abierto").isTrue();
            assertThat(streams.get(1).get().statusCode()).isEqualTo(200);
            AtomicInteger drained = new AtomicInteger();
            new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(streams.get(1).join().body()))) {
                    while (reader.readLine() != null) { /* hasta que el servidor cierre */ }
                } catch (Exception error) {
                    // El corte tambien cuenta como fin.
                } finally {
                    drained.incrementAndGet();
                }
            }).start();
            long begin = System.nanoTime();
            context.close();
            long seconds = Duration.ofNanos(System.nanoTime() - begin).toSeconds();
            assertThat(seconds).as("el apagado no espera al timeout de 30 s").isLessThan(10);
            for (int i = 0; i < 50 && drained.get() < 1; i++) Thread.sleep(100);
            assertThat(drained.get()).as("el stream de logs termino").isEqualTo(1);
        }
    }
}
