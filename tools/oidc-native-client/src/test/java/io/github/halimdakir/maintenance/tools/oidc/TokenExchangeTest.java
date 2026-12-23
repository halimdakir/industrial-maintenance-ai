package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.oauth2.sdk.token.BearerAccessToken;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.claims.AccessTokenHash;
import com.sun.net.httpserver.HttpServer;
import net.minidev.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class TokenExchangeTest {
    private static final String CLIENT = LoginAttempt.CLIENT.getValue();
    private static final String ACCESS = "opaque-test-canary";
    private static RSAKey key;
    private static RSAKey replacement;
    private static String keys;

    private LoginAttempt.Grant grant;
    private JWTClaimsSet.Builder claims;
    private Instant now;

    @BeforeAll static void generateKeys() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("first").generate();
        replacement = new RSAKeyGenerator(2048).keyID("second").generate();
        keys = new JWKSet(key.toPublicJWK()).toString();
    }

    @BeforeEach void attempt() throws Exception {
        grant = new LoginAttempt.Grant(new AuthorizationCode("code+&="), new CodeVerifier(), new Nonce(),
                LoginAttemptTest.REDIRECT, ProviderTest.provider());
        now = Instant.now();
        claims = new JWTClaimsSet.Builder().issuer(Provider.ISSUER).audience(CLIENT).subject("synthetic")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                .claim("azp", CLIENT).claim("nonce", grant.nonce().getValue());
    }

    private JSONObject response(RSAKey signingKey, JWSHeader header) throws Exception {
        var jwt = new SignedJWT(header, claims.build());
        jwt.sign(new RSASSASigner(signingKey));
        var json = new JSONObject();
        json.put("access_token", ACCESS);
        json.put("id_token", jwt.serialize());
        json.put("token_type", "Bearer");
        json.put("expires_in", 300);
        json.put("scope", "openid " + LoginAttempt.READ_SCOPE);
        return json;
    }

    private JSONObject response() throws Exception {
        return response(key, new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").build());
    }

    private AuthenticatedSession exchange(String body, String jwks) throws Exception {
        return TokenExchange.exchange(grant, request -> request.method().equals("POST") ? body : jwks);
    }

    private void reject(String body, String jwks, String failure) {
        var error = assertThrows(TokenExchange.Failure.class, () -> exchange(body, jwks));
        assertEquals(failure, error.getMessage());
        assertNull(error.getCause());
    }

    @Test void statusProbeUsesOnlyTheAccessTokenAtTheFixedDestination() throws Exception {
        var session = exchange(response().toJSONString(), keys);
        var request = session.statusRequest(now);
        assertEquals("GET", request.method());
        assertEquals(URI.create("http://127.0.0.1:18081/internal/status-read-check"), request.uri());
        assertTrue(request.bodyPublisher().isEmpty());
        assertTrue(request.headers().allValues("Authorization").equals(List.of("Bearer " + ACCESS)));
        assertFalse(request.toString().contains(ACCESS));
        assertTrue(session.readGranted());
        assertThrows(IllegalStateException.class, () -> session.statusRequest(session.accessExpiresAt()));
    }

    @Test void sendsExactlyOnePublicClientFormThenFetchesOnlyPinnedKeys() throws Exception {
        var received = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                received.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                exchange.sendResponseHeaders(204, -1);
            }
        });
        String body = response().toJSONString();
        var calls = new AtomicInteger();
        server.start();
        try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var local = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            TokenExchange.exchange(grant, request -> {
                assertTrue(request.headers().allValues("Authorization").isEmpty());
                if (calls.incrementAndGet() == 1) {
                    assertEquals(grant.provider().token(), request.uri());
                    assertEquals("POST", request.method());
                    assertEquals(List.of("application/x-www-form-urlencoded"), request.headers().allValues("Content-Type"));
                    // Read the actual JDK form publisher through a synthetic local receiver.
                    http.send(HttpRequest.newBuilder(local).timeout(Duration.ofSeconds(3))
                            .POST(request.bodyPublisher().orElseThrow()).build(), HttpResponse.BodyHandlers.discarding());
                    return body;
                }
                assertEquals(grant.provider().jwks(), request.uri());
                assertEquals("GET", request.method());
                assertTrue(request.bodyPublisher().isEmpty());
                return keys;
            });
            assertEquals(2, calls.get());
            var form = LoginAttemptTest.parameters(URI.create(local + "?" + received.get()));
            assertEquals(Set.of("grant_type", "client_id", "redirect_uri", "code", "code_verifier"), form.keySet());
            assertEquals("authorization_code", form.get("grant_type"));
            assertEquals(CLIENT, form.get("client_id"));
            assertEquals(grant.redirect().toString(), form.get("redirect_uri"));
            assertTrue(grant.code().getValue().equals(form.get("code")));
            assertTrue(grant.verifier().getValue().equals(form.get("code_verifier")));
        } finally {
            server.stop(0);
        }
    }

    @Test void establishesRedactedIdentityWithOptionalRefreshAndBoundAccessToken() throws Exception {
        claims.claim("at_hash", AccessTokenHash.compute(new BearerAccessToken(ACCESS), JWSAlgorithm.RS256).getValue());
        var json = response();
        json.put("refresh_token", "refresh-test-canary");
        var session = exchange(json.toJSONString(), keys);
        assertEquals(Provider.ISSUER, session.identity().issuer());
        assertEquals("synthetic", session.identity().subject());
        assertFalse(session.accessExpiresAt().isBefore(now.plusSeconds(300)));
        assertTrue(session.summary().contains("Refresh token present: true. Read scope granted: true"));
        assertTrue(session.summary().contains("claims unavailable"));
        String display = session.summary() + session + session.identity() + grant;
        for (String value : new String[]{ACCESS, "refresh-test-canary", "synthetic", grant.code().getValue(),
                grant.verifier().getValue(), grant.nonce().getValue(), (String) json.get("id_token")}) {
            assertFalse(display.contains(value));
        }
        json.put("access_token", "different");
        reject(json.toJSONString(), keys, "ID token validation failed.");
    }

    @Test void allowsReducedScopeWithoutRefreshOrAuthorizedPartyAndSmallClockSkew() throws Exception {
        claims.claim("azp", null).issueTime(Date.from(now.plusSeconds(10)));
        var json = response();
        json.put("scope", "openid");
        assertTrue(exchange(json.toJSONString(), keys).summary()
                .contains("Refresh token present: false. Read scope granted: false"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "aud", "sub", "exp", "iat", "nonce"})
    void requiresClaims(String name) throws Exception {
        claims.claim(name, null);
        reject(response().toJSONString(), keys, "ID token validation failed.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "additional", "azp", "subject", "long subject", "nonce",
            "expired", "future", "old", "premature", "auth_time", "inverted", "wrong type", "nonce type"})
    void rejectsSignedButIncompatibleClaims(String problem) throws Exception {
        switch (problem) {
            case "issuer" -> claims.issuer(Provider.ISSUER + "/");
            case "audience" -> claims.audience("enterprise-api");
            case "additional" -> claims.audience(List.of(CLIENT, "enterprise-api"));
            case "azp" -> claims.claim("azp", "another-client");
            case "subject" -> claims.subject("  ");
            case "long subject" -> claims.subject("x".repeat(256));
            case "nonce" -> claims.claim("nonce", new Nonce().getValue());
            case "expired" -> claims.issueTime(Date.from(now.minusSeconds(120)))
                    .expirationTime(Date.from(now.minusSeconds(60)));
            case "future" -> claims.issueTime(Date.from(now.plusSeconds(90)));
            case "old" -> claims.issueTime(Date.from(now.minusSeconds(600)));
            case "premature" -> claims.notBeforeTime(Date.from(now.plusSeconds(90)));
            case "auth_time" -> claims.claim("auth_time", now.plusSeconds(90).getEpochSecond());
            case "inverted" -> claims.expirationTime(Date.from(now.minusSeconds(1)));
            case "wrong type" -> claims.claim("typ", "Bearer");
            case "nonce type" -> claims.claim("nonce", List.of(grant.nonce().getValue()));
            default -> fail();
        }
        reject(response().toJSONString(), keys, "ID token validation failed.");
    }

    @Test void neverTrustsAccessTokenClaimsForTheAuthenticatedIdentity() throws Exception {
        var json = response();
        var unverified = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256),
                new JWTClaimsSet.Builder().subject("different").audience("enterprise-api")
                        .claim("scope", "openid").claim("email", "canary").build());
        unverified.sign(new RSASSASigner(replacement));
        json.put("access_token", unverified.serialize());
        var session = exchange(json.toJSONString(), keys);
        assertEquals("synthetic", session.identity().subject());
        assertTrue(session.summary().contains("API audience observed (unverified): true"));
        assertTrue(session.summary().contains("Read scope observed (unverified): false"));
        assertTrue(session.summary().contains("Selected profile claims present: true"));
        assertFalse(session.summary().contains("canary"));
    }

    @Test void rejectsUnsignedTokenEvenWithExpectedClaims() throws Exception {
        var json = response();
        json.put("id_token", new com.nimbusds.jwt.PlainJWT(claims.build()).serialize());
        assertThrows(TokenExchange.Failure.class, () -> exchange(json.toJSONString(), keys));
    }

    @Test void rejectsBadSignatureEvenWhenKeyIdMatches() throws Exception {
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").build();
        reject(response(replacement, header).toJSONString(), keys, "ID token validation failed.");
    }

    @Test void rejectsUnapprovedAlgorithmMissingKeyIdAndTokenSuppliedKeySources() throws Exception {
        for (var header : List.of(new JWSHeader.Builder(JWSAlgorithm.RS512).keyID("first"),
                new JWSHeader.Builder(JWSAlgorithm.RS256),
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").jwk(key.toPublicJWK()),
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").jwkURL(URI.create("https://invalid.invalid/")))) {
            reject(response(key, header.build()).toJSONString(), keys, "ID token validation failed.");
        }
    }

    @Test void rejectsMalformedMissingAmbiguousAndIncompatibleKeys() throws Exception {
        var pub = key.toPublicJWK();
        for (String jwks : List.of("{", "{\"keys\":[]}", new JWKSet(List.of(pub, pub)).toString(),
                new JWKSet(new RSAKey.Builder(pub).keyUse(KeyUse.ENCRYPTION).build()).toString(),
                new JWKSet(new RSAKey.Builder(pub).algorithm(JWSAlgorithm.RS512).build()).toString())) {
            reject(response().toJSONString(), jwks, "ID token validation failed.");
        }
    }

    @Test void rotationRequiresTheNewPublicKeyOnTheNextAttempt() throws Exception {
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("second").build();
        reject(response(replacement, header).toJSONString(), keys, "ID token validation failed.");
        attempt();
        var rotated = new JWKSet(List.of(key.toPublicJWK(), replacement.toPublicJWK()));
        assertEquals("synthetic", exchange(response(replacement, header).toJSONString(), rotated.toString())
                .identity().subject());
    }

    @ParameterizedTest
    @ValueSource(strings = {"access_token", "token_type", "expires_in", "id_token", "scope"})
    void rejectsIncompleteTokenResponse(String field) throws Exception {
        var json = response();
        json.remove(field);
        reject(json.toJSONString(), keys, "Token response failed.");
    }

    @Test void malformedAndErrorResponsesNeverReachJwks() throws Exception {
        var json = response();
        for (String malformed : List.of("{", "{}", "{\"error\":\"invalid_grant\",\"error_description\":\"canary\"}",
                json.appendField("error", "invalid_grant").toJSONString(),
                response().appendField("scope", "openid other").toJSONString(),
                response().appendField("scope", LoginAttempt.READ_SCOPE).toJSONString(),
                response().appendField("expires_in", -1).toJSONString(),
                response().appendField("expires_in", 1.5).toJSONString(),
                response().appendField("token_type", "DPoP").toJSONString(),
                response().appendField("access_token", " ").toJSONString(),
                response().appendField("access_token", "invalid value").toJSONString(),
                response().appendField("refresh_token", "").toJSONString(),
                response().appendField("id_token", "broken").toJSONString())) {
            var failure = assertThrows(TokenExchange.Failure.class, () -> TokenExchange.exchange(grant, request -> {
                assertEquals(grant.provider().token(), request.uri());
                return malformed;
            }));
            assertEquals("Token response failed.", failure.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "GET"})
    void transportFailuresAreRedactedAndNeverRetried(String method) throws Exception {
        String body = response().toJSONString();
        String phase = method.equals("POST") ? "Token request" : "Signing key retrieval";
        for (IOException failure : List.of(new IOException("canary"), new HttpTimeoutException("canary"))) {
            var calls = new AtomicInteger();
            var error = assertThrows(TokenExchange.Failure.class, () -> TokenExchange.exchange(grant, request -> {
                calls.incrementAndGet();
                if (method.equals(request.method())) throw failure;
                return body;
            }));
            assertEquals(method.equals("POST") ? 1 : 2, calls.get());
            assertEquals(phase + (failure instanceof HttpTimeoutException ? " timed out." : " failed."), error.getMessage());
            assertNull(error.getCause());
        }
    }

    @Test void interruptionIsPropagatedWithoutTransportDetails() {
        var error = assertThrows(InterruptedException.class, () -> TokenExchange.exchange(grant, request -> {
            throw new InterruptedException("canary");
        }));
        assertEquals("Authorization interrupted", error.getMessage());
    }

    @Nested
    class Lifecycle {
        private AuthenticatedSession initial;

        @BeforeEach void signIn() throws Exception {
            claims.claim("auth_time", now.minusSeconds(30).getEpochSecond());
            var json = response().appendField("refresh_token", "first-fixture");
            initial = exchange(json.toJSONString(), keys);
        }

        private SessionLifecycle open() {
            return new SessionLifecycle(grant.provider(), initial);
        }

        private TokenExchange.Transport reply(JSONObject json) {
            return request -> {
                if (request.method().equals("GET")) {
                    assertEquals(grant.provider().jwks(), request.uri());
                    return keys;
                }
                assertEquals(grant.provider().token(), request.uri());
                assertEquals("POST", request.method());
                assertTrue(request.headers().allValues("Authorization").isEmpty());
                return json.toJSONString();
            };
        }

        @Test void accessDeadlineIsExclusiveAndLocalLogoutIsFinal() {
            var session = open();
            assertFalse(session.accessExpired(initial.accessExpiresAt().minusNanos(1)));
            assertTrue(session.accessExpired(initial.accessExpiresAt()));
            session.close();
            session.close();
            assertThrows(IllegalStateException.class, session::summary);
            assertThrows(IllegalStateException.class, () -> session.renew(r -> fail()));
        }

        @Test void browserLogoutClearsBeforeNavigationAndHasNoTokenOrReturnUrl() {
            var session = open();
            assertEquals(grant.provider().logout() + "?client_id=" + CLIENT, session.beginLogout().toString());
            assertThrows(IllegalStateException.class, session::summary);
            assertThrows(IllegalStateException.class, session::beginLogout);
        }

        @Test void expiresRefreshLocallyAndHandlesAbsentRefresh() throws Exception {
            var noRefresh = exchange(response().toJSONString(), keys);
            assertThrows(IllegalStateException.class, () -> noRefresh.renewalGrant(now));
            var json = response().appendField("refresh_token", "first-fixture").appendField("refresh_expires_in", 60);
            var limited = exchange(json.toJSONString(), keys);
            assertThrows(IllegalStateException.class, () -> limited.renewalGrant(now.plusSeconds(90)));
        }

        @Test void acceptsOmittedNonceThenNoIdTokenAndNeverRestoresScope() throws Exception {
            claims.claim("nonce", null);
            var json = response().appendField("refresh_token", "second-fixture").appendField("scope", "openid");
            try (var session = open()) {
                session.renew(reply(json));
                assertTrue(session.summary().contains("Read scope granted: false"));
                json.remove("id_token");
                json.put("refresh_token", "third-fixture");
                session.renew(reply(json));
                json.put("scope", "openid " + LoginAttempt.READ_SCOPE);
                json.put("refresh_token", "fourth-fixture");
                assertThrows(TokenExchange.Failure.class, () -> session.renew(reply(json)));
                assertThrows(IllegalStateException.class, session::summary);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"identity", "nonce", "authentication", "party", "missing", "same", "expired",
                "invalid grant", "timeout", "interrupt"})
        void failedRenewalClearsAndRequiresFreshSignIn(String problem) throws Exception {
            switch (problem) {
                case "identity" -> claims.subject("another");
                case "nonce" -> claims.claim("nonce", "different");
                case "authentication" -> claims.claim("auth_time", now.minusSeconds(20).getEpochSecond());
                case "party" -> claims.claim("azp", null);
            }
            var json = response().appendField("refresh_token", "second-fixture");
            switch (problem) {
                case "missing" -> json.remove("refresh_token");
                case "same" -> json.put("refresh_token", "first-fixture");
                case "expired" -> json.put("refresh_expires_in", 0);
            }
            TokenExchange.Transport transport = switch (problem) {
                case "invalid grant" -> request -> { throw new Provider.InvalidGrant(); };
                case "timeout" -> request -> { throw new HttpTimeoutException("canary"); };
                case "interrupt" -> request -> { throw new InterruptedException("canary"); };
                default -> reply(json);
            };
            var session = open();
            if (problem.equals("interrupt")) {
                assertThrows(InterruptedException.class, () -> session.renew(transport));
            } else {
                var failure = assertThrows(TokenExchange.Failure.class, () -> session.renew(transport));
                assertFalse(failure.getMessage().contains("canary"));
            }
            assertThrows(IllegalStateException.class, session::summary);
            assertThrows(IllegalStateException.class, () -> session.renew(r -> fail()));
        }

        @Test void concurrentRenewalRejectedAndClosePreventsLateInstallation() throws Exception {
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var json = response().appendField("refresh_token", "second-fixture");
            var session = open();
            var task = new FutureTask<>(() -> assertThrows(java.util.concurrent.CancellationException.class,
                    () -> session.renew(request -> {
                        started.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            // Even a transport that returns a result after cancellation cannot restore the session.
                        }
                        return reply(json).send(request);
                    })));
            Thread.startVirtualThread(task);
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, () -> session.renew(r -> fail()));
                session.close();
            } finally {
                release.countDown();
            }
            task.get(5, TimeUnit.SECONDS);
            assertThrows(IllegalStateException.class, session::summary);
        }
    }
}
