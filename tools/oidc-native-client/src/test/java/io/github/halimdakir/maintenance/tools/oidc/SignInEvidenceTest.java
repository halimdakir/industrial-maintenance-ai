package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.Nonce;
import net.minidev.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Runs the check against a simulated Keycloak. It says nothing about how the real one behaves. */
class SignInEvidenceTest {
    private static RSAKey key;
    private static RSAKey untrusted;

    private final List<String> output = new ArrayList<>();

    enum Behaviour {
        OLD_TOKEN_REFUSED, OLD_TOKEN_KEEPS_TIME, OLD_TOKEN_GETS_NEW_TIME,
        NO_AUTH_TIME, NO_SID, REFRESH_CHANGES_TIME, SILENT_SIGN_IN_CHANGES_TIME, PASSWORD_KEEPS_TIME,
        TOKEN_SURVIVES_LOGOUT, SID_SURVIVES_LOGOUT,
        LOGOUT_NOT_CONFIRMED, ANOTHER_ACCOUNT, CLOCK_DIFFERS, NETWORK_FAILS_IN_STEP_5, BAD_SIGNATURE
    }

    @BeforeAll static void generateKeys() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("first").generate();
        untrusted = new RSAKeyGenerator(2048).keyID("first").generate();
    }

    @ParameterizedTest
    @CsvSource({
            "OLD_TOKEN_REFUSED, USABLE",
            "OLD_TOKEN_KEEPS_TIME, USABLE",
            "OLD_TOKEN_GETS_NEW_TIME, NEEDS_ENDED_SESSION",
            "NO_AUTH_TIME, NO_PROOF",
            "NO_SID, NO_PROOF",
            "REFRESH_CHANGES_TIME, NO_PROOF",
            "SILENT_SIGN_IN_CHANGES_TIME, NO_PROOF",
            "PASSWORD_KEEPS_TIME, NO_PROOF",
            "TOKEN_SURVIVES_LOGOUT, NO_PROOF",
            "SID_SURVIVES_LOGOUT, NO_PROOF"})
    void reachesTheVerdictForEachBehaviour(Behaviour behaviour, SignInEvidence.Verdict verdict) throws Exception {
        assertEquals(verdict, check(new FakeKeycloak(behaviour)));
        assertTrue(output.getLast().startsWith("Not tested: a session ended by an administrator."));
    }

    @ParameterizedTest
    @CsvSource({
            "LOGOUT_NOT_CONFIRMED, The browser is still signed in. Logout unconfirmed.",
            "ANOTHER_ACCOUNT, Another account signed in. Use the same one for every step.",
            "CLOCK_DIFFERS, The Keycloak clock and this computer's clock differ too much.",
            "BAD_SIGNATURE, The access token could not be verified."})
    void stopsWithoutAVerdictWhenTheCheckProvesNothing(Behaviour behaviour, String message) throws Exception {
        var keycloak = new FakeKeycloak(behaviour);
        var stopped = assertThrows(SignInEvidence.Inconclusive.class, () -> check(keycloak));
        assertEquals(message, stopped.getMessage());
        assertTrue(output.stream().noneMatch(line -> line.startsWith("RESULT")));
    }

    @Test void neverCountsANetworkFailureAsARefusal() throws Exception {
        var keycloak = new FakeKeycloak(Behaviour.NETWORK_FAILS_IN_STEP_5);
        assertThrows(IOException.class, () -> check(keycloak));
        assertTrue(output.stream().noneMatch(line -> line.contains("refused") || line.startsWith("RESULT")));
    }

    @ParameterizedTest
    @CsvSource({"OLD_TOKEN_GETS_NEW_TIME", "OLD_TOKEN_REFUSED"})
    void neverPrintsATokenASessionIdOrTheAccount(Behaviour behaviour) throws Exception {
        var keycloak = new FakeKeycloak(behaviour);
        check(keycloak);
        String printed = String.join("\n", output);
        assertTrue(printed.contains("sid: S1") && printed.contains("sid: S2 (new)"));
        assertTrue(keycloak.secrets.size() > 20);
        for (String secret : keycloak.secrets) {
            assertFalse(printed.contains(secret), "A secret value was printed");
        }
    }

    private SignInEvidence.Verdict check(FakeKeycloak keycloak) throws Exception {
        return new SignInEvidence(ProviderTest.provider(), keycloak, keycloak, () -> keycloak.now,
                seconds -> keycloak.now = keycloak.now.plusSeconds(seconds), output::add).run();
    }

    /** One browser and one account. Time moves only when the check pauses. */
    private static final class FakeKeycloak implements TokenExchange.Transport, SignInEvidence.Browser {
        private record Refresh(String sid, long authTime, int passwords) {}

        private final Behaviour behaviour;
        private final Map<String, Refresh> refreshTokens = new HashMap<>();
        private final List<String> secrets = new ArrayList<>(List.of("synthetic-subject"));
        // In the recent past, because the ID token check compares with the real clock.
        private Instant now = Instant.now().minusSeconds(60);
        private String browserSid;
        private String endedSid;
        private long authTime;
        private int passwords;
        private int counter;
        private Nonce nonce;

        private FakeKeycloak(Behaviour behaviour) { this.behaviour = behaviour; }

        @Override public LoginAttempt.Result signIn(Provider provider, String prompt) {
            if (prompt.equals("none")) {
                if (browserSid == null) return LoginAttempt.Rejection.LOGIN_REQUIRED;
                if (behaviour == Behaviour.SILENT_SIGN_IN_CHANGES_TIME) authTime = now.getEpochSecond();
            } else {
                passwords++;
                if (passwords == 1 || behaviour != Behaviour.PASSWORD_KEEPS_TIME) authTime = now.getEpochSecond();
                if (browserSid == null) {
                    browserSid = behaviour == Behaviour.SID_SURVIVES_LOGOUT && endedSid != null
                            ? endedSid : secret("session");
                }
            }
            nonce = new Nonce();
            var code = new AuthorizationCode(secret("code"));
            return new LoginAttempt.Grant(code, new CodeVerifier(), nonce, LoginAttemptTest.REDIRECT, provider);
        }

        @Override public void logout(URI destination) {
            assertTrue(destination.toString().endsWith("/logout?client_id=" + LoginAttempt.CLIENT.getValue()));
            if (behaviour == Behaviour.LOGOUT_NOT_CONFIRMED) return;
            endedSid = browserSid;
            browserSid = null;
        }

        @Override public String send(HttpRequest request) throws IOException {
            if (request.method().equals("GET")) {
                assertEquals(Provider.ISSUER + "/protocol/openid-connect/certs", request.uri().toString());
                return new JWKSet(key.toPublicJWK()).toString();
            }
            assertEquals(Provider.ISSUER + "/protocol/openid-connect/token", request.uri().toString());
            var form = LoginAttemptTest.parameters(URI.create("http://127.0.0.1/?" + body(request)));
            if (form.get("grant_type").equals("authorization_code")) return tokens(browserSid, authTime);

            // Single use, like the realm setting for refresh rotation.
            var used = refreshTokens.remove(form.get("refresh_token"));
            boolean ended = used != null && !used.sid().equals(browserSid);
            if (used == null || ended && behaviour != Behaviour.TOKEN_SURVIVES_LOGOUT) throw new Provider.InvalidGrant();
            if (behaviour == Behaviour.REFRESH_CHANGES_TIME) return tokens(used.sid(), now.getEpochSecond());
            if (used.passwords() == passwords) return tokens(used.sid(), used.authTime());
            return switch (behaviour) {
                case OLD_TOKEN_REFUSED -> throw new Provider.InvalidGrant();
                case NETWORK_FAILS_IN_STEP_5 -> throw new IOException("canary");
                case OLD_TOKEN_GETS_NEW_TIME -> tokens(used.sid(), authTime);
                default -> tokens(used.sid(), used.authTime());
            };
        }

        private String tokens(String sid, long authenticated) {
            var issued = behaviour == Behaviour.CLOCK_DIFFERS ? now.plusSeconds(10) : now;
            var account = behaviour == Behaviour.ANOTHER_ACCOUNT && passwords > 1 ? "another-subject" : "synthetic-subject";
            var access = claims(account, issued);
            if (behaviour != Behaviour.NO_AUTH_TIME) access.claim("auth_time", authenticated);
            if (behaviour != Behaviour.NO_SID) access.claim("sid", sid);
            var json = new JSONObject();
            json.put("access_token", sign(access, behaviour == Behaviour.BAD_SIGNATURE ? untrusted : key));
            json.put("id_token", sign(claims(account, issued).audience(LoginAttempt.CLIENT.getValue())
                    .claim("nonce", nonce.getValue()), key));
            json.put("refresh_token", secret("refresh"));
            json.put("token_type", "Bearer");
            json.put("expires_in", 300);
            json.put("scope", "openid");
            refreshTokens.put((String) json.get("refresh_token"), new Refresh(sid, authenticated, passwords));
            return json.toJSONString();
        }

        private static JWTClaimsSet.Builder claims(String account, Instant issued) {
            return new JWTClaimsSet.Builder().issuer(Provider.ISSUER).subject(account)
                    .issueTime(Date.from(issued)).expirationTime(Date.from(issued.plusSeconds(300)));
        }

        private String sign(JWTClaimsSet.Builder claims, RSAKey signingKey) {
            try {
                var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").build(), claims.build());
                jwt.sign(new RSASSASigner(signingKey));
                secrets.add(jwt.serialize());
                return jwt.serialize();
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        }

        private String secret(String kind) {
            String value = kind + "-canary-" + ++counter;
            secrets.add(value);
            return value;
        }

        private static String body(HttpRequest request) {
            var subscriber = HttpResponse.BodySubscribers.ofString(UTF_8);
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
                @Override public void onSubscribe(Flow.Subscription subscription) { subscriber.onSubscribe(subscription); }
                @Override public void onNext(ByteBuffer item) { subscriber.onNext(List.of(item)); }
                @Override public void onError(Throwable failure) { subscriber.onError(failure); }
                @Override public void onComplete() { subscriber.onComplete(); }
            });
            return subscriber.getBody().toCompletableFuture().join();
        }
    }
}
