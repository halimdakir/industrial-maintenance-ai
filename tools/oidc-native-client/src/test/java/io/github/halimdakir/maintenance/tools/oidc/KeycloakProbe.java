package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.Nonce;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLEncoder;
import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

// Opt in explicitly with -Dtest=KeycloakProbe. No browser cookies or credentials.
class KeycloakProbe {
    @Test void rejectsInvalidCodeAtPinnedEndpoint() throws Exception {
        var grant = new LoginAttempt.Grant(new AuthorizationCode("synthetic-invalid-code"),
                new CodeVerifier(), new Nonce(), LoginAttemptTest.REDIRECT, Provider.discover());
        var failure = assertThrows(TokenExchange.Failure.class, () -> TokenExchange.exchange(grant));
        assertEquals("Authorization grant rejected.", failure.getMessage());
    }

    @Test void logoutCannotRedirectEvenToTheRegisteredLoginCallback() throws Exception {
        var endpoint = Provider.discover().logout();
        for (String target : new String[]{LoginAttemptTest.REDIRECT.toString(), "https://other.invalid/"}) {
            var uri = URI.create(endpoint + "?client_id=" + LoginAttempt.CLIENT.getValue()
                    + "&post_logout_redirect_uri=" + URLEncoder.encode(target, UTF_8));
            var response = CallbackServerTest.send(uri, "GET");
            assertEquals(400, response.statusCode());
            assertTrue(response.headers().allValues("Location").isEmpty());
        }
    }

    @Test void liveDiscoveryLoginPageAndNoSessionError() throws Exception {
        try (var callback = new CallbackServer(Provider.discover())) {
            URI auth = callback.authorizationUri();
            var login = CallbackServerTest.send(auth, "GET");
            assertEquals(200, login.statusCode());
            assertTrue(login.body().contains("id=\"kc-form-login\""));

            var error = CallbackServerTest.send(URI.create(auth + "&prompt=none"), "GET");
            assertEquals(302, error.statusCode());
            String destination = LoginAttemptTest.parameters(auth).get("redirect_uri");
            String location = error.headers().firstValue("Location").orElseThrow();
            // Never follow a server-supplied redirect to an arbitrary host.
            assertTrue(location.startsWith(destination + "?"));
            assertEquals(200, CallbackServerTest.send(URI.create(location), "GET").statusCode());
            assertEquals(LoginAttempt.Rejection.LOGIN_REQUIRED, callback.await(Duration.ofSeconds(3)));
        }
    }
}
