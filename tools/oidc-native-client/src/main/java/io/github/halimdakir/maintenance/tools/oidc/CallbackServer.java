package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.oauth2.sdk.ParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

final class CallbackServer implements AutoCloseable {
    private static final String PATH = "/oauth2/callback";
    private final HttpServer server;
    private final URI redirect;
    private final LoginAttempt attempt;
    private final AtomicBoolean consumed = new AtomicBoolean();
    private final CompletableFuture<LoginAttempt.Result> result = new CompletableFuture<>();

    CallbackServer(Provider provider) throws IOException {
        var address = new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0);
        server = HttpServer.create(address, 4);
        redirect = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + PATH);
        attempt = new LoginAttempt(provider, redirect);
        server.createContext("/", this::handle);
        server.start();
    }

    URI authorizationUri() {
        return attempt.authorizationUri();
    }

    URI authorizationUri(boolean requestRead) {
        return attempt.authorizationUri(requestRead);
    }

    LoginAttempt.Result await(Duration timeout) throws InterruptedException, TimeoutException {
        try {
            return result.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException impossible) {
            throw new IllegalStateException("Callback failed");
        } finally {
            cancel();
        }
    }

    void cancel() {
        consumed.set(true);
        result.cancel(false);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            URI target = exchange.getRequestURI();
            if (!"GET".equals(exchange.getRequestMethod()) || target.isAbsolute()
                    || target.getRawAuthority() != null || !PATH.equals(target.getRawPath())
                    || !List.of(redirect.getRawAuthority()).equals(exchange.getRequestHeaders().get("Host"))) {
                reply(exchange, 400);
                return;
            }
            if (consumed.get()) {
                reply(exchange, 409);
                return;
            }
            LoginAttempt.Result checked;
            try {
                checked = attempt.validate(URI.create("http://" + redirect.getRawAuthority() + target));
            } catch (ParseException | RuntimeException invalid) {
                // A stray request must not consume the real browser's pending callback.
                reply(exchange, 400);
                return;
            }
            if (!consumed.compareAndSet(false, true)) {
                reply(exchange, 409);
                return;
            }
            try {
                reply(exchange, 200);
            } finally {
                result.complete(checked);
            }
        }
    }

    private static void reply(HttpExchange exchange, int status) throws IOException {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        String nonce = Base64.getEncoder().encodeToString(random);
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "text/html; charset=UTF-8");
        headers.set("Cache-Control", "no-store");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; script-src 'nonce-" + nonce + "'");
        // Remove the query from the current browser history entry without reflecting it.
        String message = status == 200 ? "Response received. Return to the terminal." : "Callback rejected.";
        byte[] page = ("<!doctype html><title>Local sign-in</title><script nonce=\"" + nonce
                + "\">history.replaceState(null,'','" + PATH + "')</script><p>" + message + "</p>").getBytes(UTF_8);
        exchange.sendResponseHeaders(status, page.length);
        // Finish the browser response before waking main, which immediately stops the listener.
        try (var body = exchange.getResponseBody()) {
            body.write(page);
        }
    }

    @Override public void close() {
        cancel();
        server.stop(0);
    }
}
