package com.apphub.administration;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** ADMIN_COOKIE_SECURE=false (perfil dev/test): sobre HTTP plano la cookie NO es Secure; con X-Forwarded-Proto https si. */
class CookieSecureDisabledTest extends CookieTestBase {
    @Test
    void cookieIsNotSecureOverPlainHttpWhenDisabled() throws Exception {
        List<String> cookies = loginCookies("http://localhost:5173");
        assertThat(cookies).hasSize(1);
        assertThat(cookies.get(0)).contains("HttpOnly").containsIgnoringCase("SameSite=Strict").doesNotContainIgnoringCase("Secure");
    }

    @Test
    void cookieIsSecureBehindAnHttpsProxy() throws Exception {
        List<String> cookies = loginCookies("http://localhost:5173", "X-Forwarded-Proto", "https");
        assertThat(cookies).hasSize(1);
        assertThat(cookies.get(0)).containsIgnoringCase("; Secure");
    }

    @Test
    void forwardedProtoHttpDoesNotMakeItSecure() throws Exception {
        assertThat(loginCookies("http://localhost:5173", "X-Forwarded-Proto", "http").get(0)).doesNotContainIgnoringCase("Secure");
    }
}
