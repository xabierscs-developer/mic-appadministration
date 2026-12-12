package com.apphub.administration;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base de los tests de la cookie de sesion sobre HTTP real (Tomcat decide el atributo Secure, no MockMvc). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class CookieTestBase {
    private static final Path DATA = temporaryDirectory();
    @LocalServerPort int port;

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("appadministration-cookie-");
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    @DynamicPropertySource
    static void data(DynamicPropertyRegistry registry) { registry.add("admin.data-dir", DATA::toString); }

    /** Set-Cookie de admin_session al iniciar sesion, con las cabeceras extra indicadas. */
    List<String> loginCookies(String origin, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/administration/v1/session"))
            .header("Origin", origin).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"administration-test-password\"}"));
        for (int i = 0; i < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
        HttpResponse<String> response = HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new AssertionError("login " + response.statusCode() + " " + response.body());
        return response.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("admin_session=")).toList();
    }
}
