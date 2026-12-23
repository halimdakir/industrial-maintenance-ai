package io.github.halimdakir.maintenance;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyOperation;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Resource;

import static java.nio.charset.StandardCharsets.UTF_8;

final class SigningKeys implements JWKSource<SecurityContext>, AutoCloseable {
    private final HttpClient client;
    private final HttpRequest request;
    private final Duration timeout;
    private final Duration lifetime;
    private final Duration refreshInterval;
    private volatile JWKSource<SecurityContext> source;

    SigningKeys(URI endpoint, Duration timeout, Duration lifetime, Duration refreshInterval) {
        this.timeout = timeout;
        this.lifetime = lifetime;
        this.refreshInterval = refreshInterval;
        request = HttpRequest.newBuilder(endpoint).timeout(timeout).GET().build();
        client = HttpClient.newBuilder().connectTimeout(timeout).proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        invalidate();
    }

    // Replace the entire cache so an earlier in-flight fetch cannot repopulate it.
    void invalidate() {
        try {
            source = JWKSourceBuilder.<SecurityContext>create(request.uri().toURL(), ignored -> download())
                    .cache(lifetime.toMillis(), timeout.toMillis())
                    .rateLimited(refreshInterval.toMillis())
                    .refreshAheadCache(false).retrying(false).outageTolerant(false).build();
        } catch (IOException invalidEndpoint) {
            throw new IllegalArgumentException("Invalid signing key endpoint.");
        }
    }

    @Override
    public List<JWK> get(JWKSelector selector, SecurityContext context) throws KeySourceException {
        var ids = selector.getMatcher().getKeyIDs();
        if (ids == null || ids.size() != 1 || ids.iterator().next().isBlank()) {
            return List.of();
        }
        var snapshot = source;
        var matches = snapshot.get(selector, context);
        if (source != snapshot) {
            throw new KeySourceException("Signing keys invalidated.");
        }
        if (matches.size() != 1 || !(matches.getFirst() instanceof RSAKey key)
                || key.isPrivate() || key.size() < 2048
                || key.getKeyOperations() != null && !key.getKeyOperations().contains(KeyOperation.VERIFY)) {
            return List.of();
        }
        return matches;
    }

    private Resource download() throws IOException {
        var pending = client.sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofString(UTF_8), 65_536));
        try {
            var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            var type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
            if (response.statusCode() != 200 || !("application/json".equalsIgnoreCase(type)
                    || "application/jwk-set+json".equalsIgnoreCase(type))) {
                throw new IOException("Unexpected key set response.");
            }
            return new Resource(response.body(), type);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Key retrieval interrupted.");
        } catch (ExecutionException | TimeoutException unavailable) {
            throw new IOException("Signing keys unavailable.");
        } finally {
            pending.cancel(true);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
