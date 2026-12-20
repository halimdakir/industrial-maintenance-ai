package io.github.halimdakir.maintenance.tools.oidc;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProviderTest {
    private static final String DOCUMENT = """
            {
              "issuer": "%1$s",
              "authorization_endpoint": "%1$s/protocol/openid-connect/auth",
              "token_endpoint": "%1$s/protocol/openid-connect/token",
              "end_session_endpoint": "%1$s/protocol/openid-connect/logout",
              "jwks_uri": "%1$s/protocol/openid-connect/certs",
              "response_types_supported": ["code"],
              "subject_types_supported": ["public"],
              "id_token_signing_alg_values_supported": ["RS256"],
              "code_challenge_methods_supported": ["S256"],
              "authorization_response_iss_parameter_supported": true
            }
            """.formatted(Provider.ISSUER);

    static Provider provider() throws Exception {
        return Provider.parse(DOCUMENT);
    }

    @Test void acceptsOnlyPinnedLocalMetadata() throws Exception {
        var provider = provider();
        assertEquals(Provider.ISSUER + "/protocol/openid-connect/auth", provider.authorization().toString());
        assertTrue(provider.token().toString().endsWith("/token"));
        assertTrue(provider.jwks().toString().endsWith("/certs"));
        assertThrows(IllegalArgumentException.class, () -> Provider.fetch(URI.create("http://localhost:18080/")));
        assertThrows(IllegalArgumentException.class, () -> Provider.fetch(URI.create("http://127.0.0.1:18080@other.invalid/")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "authorization_endpoint", "token_endpoint", "jwks_uri", "end_session_endpoint",
            "authorization_response_iss_parameter_supported", "code_challenge_methods_supported",
            "id_token_signing_alg_values_supported"})
    void rejectsMissingFields(String field) {
        assertThrows(Exception.class, () -> Provider.parse(DOCUMENT.replace("\"" + field + "\"", "\"missing\"")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth", "/token", "/certs", "/logout"})
    void rejectsAnUntrustedEndpointEvenWithTheRightIssuer(String suffix) {
        var bad = DOCUMENT.replace("/openid-connect" + suffix, "/openid-connect" + suffix + "?forward=1");
        assertThrows(IllegalArgumentException.class, () -> Provider.parse(bad));
    }

    @Test void rejectsIssuerMismatchDowngradeAndMalformedDiscovery() {
        for (String invalid : new String[]{DOCUMENT.replaceFirst("industrial-maintenance-dev", "master"),
                DOCUMENT.replace("true", "false"), DOCUMENT.replace("true", "\"true\""),
                DOCUMENT.replace("RS256", "RS512"), DOCUMENT.replace("S256", "plain"), DOCUMENT.replace("\"code\"", "\"token\""), "{"}) {
            assertThrows(Exception.class, () -> Provider.parse(invalid));
        }
    }

    @Test void deadlineIncludesStalledBodyAfterSuccessfulHeaders() throws Exception {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                started.countDown();
                release.await(4, TimeUnit.SECONDS);
                exchange.getResponseBody().write('}');
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var request = Provider.request(uri).timeout(Duration.ofMillis(750)).GET().build();
            assertThrows(HttpTimeoutException.class, () -> Provider.sendJson(request));
            assertEquals(0, started.getCount());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void retrievalChecksStatusTypeSizeAndDoesNotFollowRedirects() throws Exception {
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/valid")) hits.incrementAndGet();
                exchange.getResponseHeaders().set("Location", "/valid");
                exchange.getResponseHeaders().set("Content-Type",
                        path.equals("/html") ? "text/html" : "application/json; charset=utf-8");
                byte[] body = (path.equals("/large") ? DOCUMENT + " ".repeat(131072) : DOCUMENT).getBytes(UTF_8);
                exchange.sendResponseHeaders(path.equals("/redirect") ? 302 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            assertEquals(provider(), Provider.fetch(base.resolve("/valid")));
            for (String path : new String[]{"/redirect", "/html", "/large"}) {
                assertThrows(IOException.class, () -> Provider.fetch(base.resolve(path)));
            }
            assertEquals(1, hits.get());
        } finally {
            server.stop(0);
        }
    }
}
