package io.github.halimdakir.maintenance.tools.oidc;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

import static io.github.halimdakir.maintenance.tools.oidc.LoginAttemptTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CallbackServerTest {
    private static final Duration WAIT = Duration.ofSeconds(3);

    private static URI redirect(CallbackServer server) {
        return URI.create(parameters(server.authorizationUri()).get("redirect_uri"));
    }

    private static String query(CallbackServer server) {
        return "?code=synthetic&state=" + parameters(server.authorizationUri()).get("state") + ISS;
    }

    static HttpResponse<String> send(URI uri, String method) throws IOException, InterruptedException {
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(WAIT).build()) {
            var request = HttpRequest.newBuilder(uri).timeout(WAIT)
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test void onlyOneValidatedCallbackWins() throws Exception {
        URI destination;
        try (var server = new CallbackServer(ProviderTest.provider())) {
            destination = redirect(server);
            assertEquals("127.0.0.1", destination.getHost());
            assertTrue(destination.getPort() > 0);
            assertEquals("/oauth2/callback", destination.getRawPath());
            var target = URI.create(destination + query(server));
            assertEquals(400, send(target, "POST").statusCode());
            assertEquals(400, send(URI.create(destination + "/extra" + query(server)), "GET").statusCode());
            assertEquals(400, send(URI.create(destination + "?state=wrong&code=test" + ISS), "GET").statusCode());
            var response = send(target, "GET");
            assertEquals(200, response.statusCode());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElseThrow());
            assertFalse(response.body().contains("synthetic"));
            assertEquals(409, send(target, "GET").statusCode());
            assertInstanceOf(LoginAttempt.Grant.class, server.await(WAIT));
        }
        assertClosed(destination);
    }

    @Test void forgedErrorDoesNotConsumeTheAttemptButAValidatedDenialDoes() throws Exception {
        try (var server = new CallbackServer(ProviderTest.provider())) {
            String target = redirect(server) + "?error=access_denied&error_description=private";
            String state = "&state=" + parameters(server.authorizationUri()).get("state");
            for (String invalid : new String[]{state, state + "&iss=wrong", state + ISS + ISS, "&state=wrong" + ISS}) {
                assertEquals(400, send(URI.create(target + invalid), "GET").statusCode());
            }
            var denial = send(URI.create(target + state + ISS), "GET");
            assertEquals(200, denial.statusCode());
            assertFalse(denial.body().contains("private"));
            assertEquals(409, send(URI.create(redirect(server) + query(server)), "GET").statusCode());
            assertEquals(LoginAttempt.Rejection.DENIED, server.await(WAIT));
        }
    }

    @Test void rejectsHostSubstitution() throws Exception {
        try (var server = new CallbackServer(ProviderTest.provider());
             var socket = new Socket("127.0.0.1", redirect(server).getPort())) {
            socket.setSoTimeout(3000);
            var request = "GET /oauth2/callback" + query(server) + " HTTP/1.1\r\n"
                    + "Host: other.invalid\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertTrue(new String(socket.getInputStream().readNBytes(12),
                    java.nio.charset.StandardCharsets.US_ASCII).startsWith("HTTP/1.1 400"));
        }
    }

    @Test void timeoutAndCancellationReleaseThePort() throws Exception {
        URI first;
        try (var server = new CallbackServer(ProviderTest.provider())) {
            first = redirect(server);
            assertThrows(TimeoutException.class, () -> server.await(Duration.ofMillis(50)));
            assertEquals(409, send(URI.create(first + query(server)), "GET").statusCode());
        }
        assertClosed(first);
        URI second;
        try (var server = new CallbackServer(ProviderTest.provider())) {
            second = redirect(server);
            server.cancel();
            assertThrows(CancellationException.class, () -> server.await(WAIT));
        }
        assertClosed(second);
    }

    @Test void interruptionCleansUp() throws Exception {
        URI destination;
        try (var server = new CallbackServer(ProviderTest.provider())) {
            destination = redirect(server);
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> server.await(WAIT));
        }
        assertClosed(destination);
    }

    private static void assertClosed(URI destination) {
        assertThrows(IOException.class, () -> {
            try (var socket = new Socket()) {
                socket.connect(new InetSocketAddress(destination.getHost(), destination.getPort()), 1000);
            }
        });
    }
}
