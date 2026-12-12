package com.apphub.administration;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

/** ADMIN_COOKIE_SECURE=true: la cookie es Secure aunque la peticion llegue sin cabecera de proxy. */
@TestPropertySource(properties = {"admin.cookie-secure=true", "admin.origin=https://admin.example.test"})
class CookieSecureEnabledTest extends CookieTestBase {
    @Test
    void cookieIsSecureWhenEnabled() throws Exception {
        List<String> cookies = loginCookies("https://admin.example.test");
        assertThat(cookies).hasSize(1);
        assertThat(cookies.get(0)).contains("HttpOnly").containsIgnoringCase("; Secure").containsIgnoringCase("SameSite=Strict");
    }
}
