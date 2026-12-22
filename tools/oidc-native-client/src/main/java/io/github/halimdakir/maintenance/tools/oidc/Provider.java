package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.util.JSONObjectUtils;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// This development client trusts one local issuer. No endpoint comes from a callback.
record Provider(URI authorization, URI token, URI jwks, URI logout) {
    static final String ISSUER = "http://127.0.0.1:18080/realms/industrial-maintenance-dev";
    private static final String PREFIX = ISSUER + "/protocol/openid-connect/";

    Provider {
        checkEndpoint(authorization, "auth");
        checkEndpoint(token, "token");
        checkEndpoint(jwks, "certs");
        checkEndpoint(logout, "logout");
    }

    static Provider discover() throws IOException, InterruptedException, ParseException {
        return fetch(URI.create(ISSUER + "/.well-known/openid-configuration"));
    }

    static Provider fetch(URI discovery) throws IOException, InterruptedException, ParseException {
        if (!"http".equals(discovery.getScheme()) || !"127.0.0.1".equals(discovery.getHost())
                || discovery.getRawUserInfo() != null || discovery.getPort() <= 0) {
            throw new IllegalArgumentException("Expected local discovery");
        }
        return parse(sendJson(request(discovery).GET().build()));
    }

    static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).header("Accept", "application/json");
    }

    static HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()) {
            // On JDK 25 the request timeout alone can leave a partial response body waiting.
            var pending = http.sendAsync(request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), 128 * 1024));
            try {
                return pending.get(request.timeout().orElseThrow().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException deadline) {
                pending.cancel(true);
                throw new java.net.http.HttpTimeoutException("OIDC response timed out");
            } catch (InterruptedException interrupted) {
                pending.cancel(true);
                throw interrupted;
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof java.net.http.HttpTimeoutException timeout) throw timeout;
                throw new IOException("OIDC request failed");
            }
        }
    }

    static String sendJson(HttpRequest request) throws IOException, InterruptedException {
        var response = send(request);
        String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0];
        if (!type.trim().equalsIgnoreCase("application/json")) throw new IOException("Expected JSON");
        if (response.statusCode() == 400 && request.uri().toString().equals(PREFIX + "token")) {
            try {
                if ("invalid_grant".equals(JSONObjectUtils.parse(response.body()).get("error"))) {
                    throw new InvalidGrant();
                }
            } catch (ParseException malformed) {
                throw new IOException("Malformed token error");
            }
        }
        if (response.statusCode() != 200) {
            throw new IOException("Unexpected OIDC response");
        }
        return response.body();
    }

    static final class InvalidGrant extends IOException {}

    static Provider parse(String body) throws ParseException {
        var json = JSONObjectUtils.parse(body);
        var metadata = OIDCProviderMetadata.parse(json);
        if (!ISSUER.equals(metadata.getIssuer().getValue())
                || !Boolean.TRUE.equals(json.get("authorization_response_iss_parameter_supported"))
                || metadata.getIDTokenJWSAlgs() == null
                || !metadata.getIDTokenJWSAlgs().contains(JWSAlgorithm.RS256)
                || metadata.getCodeChallengeMethods() == null
                || !metadata.getCodeChallengeMethods().contains(CodeChallengeMethod.S256)
                || metadata.getResponseTypes().stream().noneMatch(type -> "code".equals(type.toString()))) {
            throw new IllegalArgumentException("Untrusted or incompatible issuer");
        }
        return new Provider(metadata.getAuthorizationEndpointURI(), metadata.getTokenEndpointURI(),
                metadata.getJWKSetURI(), metadata.getEndSessionEndpointURI());
    }

    private static void checkEndpoint(URI actual, String suffix) {
        if (actual == null || !(PREFIX + suffix).equals(actual.toString())) {
            throw new IllegalArgumentException("Unexpected discovery endpoint");
        }
    }
}
