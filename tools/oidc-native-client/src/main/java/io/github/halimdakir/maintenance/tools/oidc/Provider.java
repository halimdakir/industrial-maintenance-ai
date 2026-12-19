package io.github.halimdakir.maintenance.tools.oidc;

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

// This development client trusts one local issuer. No endpoint comes from a callback.
record Provider(URI authorization, URI token, URI jwks) {
    static final String ISSUER = "http://127.0.0.1:18080/realms/industrial-maintenance-dev";
    private static final String PREFIX = ISSUER + "/protocol/openid-connect/";

    Provider {
        checkEndpoint(authorization, "auth");
        checkEndpoint(token, "token");
        checkEndpoint(jwks, "certs");
    }

    static Provider discover() throws IOException, InterruptedException, ParseException {
        return fetch(URI.create(ISSUER + "/.well-known/openid-configuration"));
    }

    static Provider fetch(URI discovery) throws IOException, InterruptedException, ParseException {
        if (!"http".equals(discovery.getScheme()) || !"127.0.0.1".equals(discovery.getHost())
                || discovery.getRawUserInfo() != null || discovery.getPort() <= 0) {
            throw new IllegalArgumentException("Expected local discovery");
        }
        try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()) {
            var request = HttpRequest.newBuilder(discovery).timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json").GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), 128 * 1024));
            String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0];
            if (response.statusCode() != 200 || !type.trim().equalsIgnoreCase("application/json")) {
                throw new IOException("Unexpected discovery response");
            }
            return parse(response.body());
        }
    }

    static Provider parse(String body) throws ParseException {
        var json = JSONObjectUtils.parse(body);
        var metadata = OIDCProviderMetadata.parse(json);
        if (!ISSUER.equals(metadata.getIssuer().getValue())
                || !Boolean.TRUE.equals(json.get("authorization_response_iss_parameter_supported"))
                || metadata.getCodeChallengeMethods() == null
                || !metadata.getCodeChallengeMethods().contains(CodeChallengeMethod.S256)
                || metadata.getResponseTypes().stream().noneMatch(type -> "code".equals(type.toString()))) {
            throw new IllegalArgumentException("Untrusted or incompatible issuer");
        }
        return new Provider(metadata.getAuthorizationEndpointURI(), metadata.getTokenEndpointURI(), metadata.getJWKSetURI());
    }

    private static void checkEndpoint(URI actual, String suffix) {
        if (actual == null || !(PREFIX + suffix).equals(actual.toString())) {
            throw new IllegalArgumentException("Unexpected discovery endpoint");
        }
    }
}
