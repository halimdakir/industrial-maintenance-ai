package io.github.halimdakir.maintenance;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.jwk.JWKSet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import static io.github.halimdakir.maintenance.TestIssuer.*;
import static org.junit.jupiter.api.Assertions.*;

@ActiveProfiles("resource-server")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ResourceServerHttpTest {
    private static final String PATH = "/internal/status-read-check";
    private static final HttpClient HTTP = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final AtomicInteger INVOCATIONS = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalKeys implements WebMvcConfigurer {
        @Bean
        TestIssuer issuer() throws Exception {
            return new TestIssuer();
        }

        @Primary
        @Bean
        SigningKeys localKeys(TestIssuer issuer) {
            return new SigningKeys(issuer.endpoint(), Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofSeconds(5));
        }

        @Override public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new HandlerInterceptor() {
                @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    INVOCATIONS.incrementAndGet();
                    return true;
                }
            });
        }
    }

    @Autowired ServletWebServerApplicationContext context;
    @Autowired TestIssuer issuer;
    @Autowired SigningKeys keys;

    @BeforeEach
    void reset() {
        keys.invalidate();
        issuer.document = new JWKSet(FIRST.toPublicJWK()).toString();
        issuer.status = 200;
        issuer.calls.set(0);
        INVOCATIONS.set(0);
    }

    @AfterAll static void closeClient() {
        HTTP.close();
    }

    @Test
    void acceptsOnlyScopedAccessAndNeverCreatesAnAuthenticatedSession() throws Exception {
        check("GET", PATH, "Bearer " + sign(claims(Instant.now())), 204);
        check("GET", PATH, null, 401);
        assertEquals(1, INVOCATIONS.get());
    }

    @Test
    void missingOrMalformedCredentialsNeverReachMvc() throws Exception {
        check("GET", PATH, null, 401);
        check("GET", PATH, "Basic ignored", 401);
        check("GET", PATH, "Bearer invalid", 401);
        check("GET", PATH + "?access_token=ignored", null, 401);
        assertEquals(0, issuer.calls.get());
    }

    @Test
    void signedButInvalidCredentialsAreChallengedBeforeMvc() throws Exception {
        var now = Instant.now();
        check("GET", PATH, "Bearer " + sign(claims(now).issuer(AccessTokens.ISSUER + "/")), 401);
        check("GET", PATH, "Bearer " + sign(claims(now).claim("typ", "ID")), 401);
        check("GET", PATH, "Bearer " + sign(claims(now.minusSeconds(360))), 401);
        check("GET", PATH, "Bearer " + sign(claims(now.plusSeconds(90))), 401);
        var wrongKey = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").build();
        check("GET", PATH, "Bearer " + sign(claims(now), SECOND, wrongKey), 401);
        assertEquals(1, issuer.calls.get());
    }

    @Test
    void rotationUsesOnlyConfiguredKeysAndBindsTheSignatureToTheKeyId() throws Exception {
        check("GET", PATH, "Bearer " + sign(claims(Instant.now())), 204);
        issuer.document = new JWKSet(SECOND.toPublicJWK()).toString();
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("second")
                .jwkURL(URI.create("http://127.0.0.1:1/ignored")).build();
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()), SECOND, header), 204);
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()), FIRST, header), 401);
        assertEquals(2, issuer.calls.get());
    }

    @Test
    void missingKeyIdCannotTriggerAKeySearch() throws Exception {
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256).build();
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()), FIRST, header), 401);
        assertEquals(0, issuer.calls.get());
    }

    @Test
    void invalidTokenTakesPrecedenceOverMissingScope() throws Exception {
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()).audience("other").claim("scope", "openid")), 401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"openid", "maintenance.status.read.more", "MAINTENANCE.STATUS.READ"})
    void wrongScopeIsForbiddenEvenWithAnIdentityHeader(String scope) throws Exception {
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()).claim("scope", scope)), 403);
    }

    @Test
    void alternateClaimCannotSupplyMissingScope() throws Exception {
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()).claim("scope", null).claim("scp", READ)), 403);
    }

    @Test
    void authenticatedCallerCannotReachOtherMethodsOrRoutes() throws Exception {
        String bearer = "Bearer " + sign(claims(Instant.now()));
        check("POST", PATH, bearer, 403);
        check("HEAD", PATH, bearer, 403);
        check("GET", PATH + "/more", bearer, 403);
        check("GET", "/api/v1/tickets/T-1042", bearer, 403);
        check("GET", "/login", bearer, 403);
    }

    @Test
    void authoritativeAbsenceAndUnavailableKeysHaveDifferentOutcomes() throws Exception {
        var unknown = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("second").build();
        var bearer = "Bearer " + sign(claims(Instant.now()), SECOND, unknown);
        check("GET", PATH, bearer, 401);
        keys.invalidate();
        issuer.status = 503;
        check("GET", PATH, bearer, 503);
    }

    @Test
    void cachedSigningKeySurvivesTemporaryOutage() throws Exception {
        String bearer = "Bearer " + sign(claims(Instant.now()));
        check("GET", PATH, bearer, 204);
        issuer.status = 503;
        var unknown = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("second").build();
        check("GET", PATH, "Bearer " + sign(claims(Instant.now()), SECOND, unknown), 503);
        check("GET", PATH, bearer, 204);
        assertEquals(2, issuer.calls.get());
        keys.invalidate();
        check("GET", PATH, bearer, 503);
    }

    private void check(String method, String path, String authorization, int expected) throws Exception {
        int before = INVOCATIONS.get();
        var target = URI.create("http://127.0.0.1:" + context.getWebServer().getPort() + path);
        var request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(5))
                .header("X-User", "reader").header("Accept", "text/html")
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (authorization != null) request.header("Authorization", authorization);
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode());
        assertTrue(response.body().isEmpty());
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        assertTrue(response.headers().firstValue("Location").isEmpty());
        assertEquals(expected == 401 ? "Bearer" : "", response.headers().firstValue("WWW-Authenticate").orElse(""));
        assertEquals(before + (expected == 204 ? 1 : 0), INVOCATIONS.get());
    }
}
