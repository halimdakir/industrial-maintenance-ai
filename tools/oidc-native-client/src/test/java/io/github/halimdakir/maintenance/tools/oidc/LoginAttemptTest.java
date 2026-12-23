package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.oauth2.sdk.pkce.CodeChallenge;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LoginAttemptTest {
    static final URI REDIRECT = URI.create("http://127.0.0.1:45678/oauth2/callback");
    static final String ISS = "&iss=" + URLEncoder.encode(Provider.ISSUER, UTF_8);

    static Map<String, String> parameters(URI uri) {
        var result = new HashMap<String, String>();
        for (String pair : uri.getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            assertTrue(result.put(parts[0], URLDecoder.decode(parts[1], UTF_8)) == null);
        }
        return result;
    }

    private LoginAttempt attempt() throws Exception {
        return new LoginAttempt(ProviderTest.provider(), REDIRECT);
    }

    @Test void apiCheckCanOmitOnlyTheReadScope() throws Exception {
        var parameters = parameters(attempt().authorizationUri(false));
        assertEquals("openid", parameters.get("scope"));
        assertEquals("S256", parameters.get("code_challenge_method"));
        assertTrue(parameters.keySet().containsAll(Set.of("state", "nonce", "code_challenge")));
    }

    @Test void nimbusMatchesRfc7636AppendixB() {
        var verifier = new CodeVerifier("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                CodeChallenge.compute(CodeChallengeMethod.S256, verifier).getValue());
    }

    @Test void createsBoundRequestAndKeepsSecretsOutOfTheUrlAndDiagnostics() throws Exception {
        var attempt = attempt();
        var uri = attempt.authorizationUri();
        assertTrue(uri.toString().startsWith(ProviderTest.provider().authorization() + "?"));
        var p = parameters(uri);
        assertEquals("maintenance-native-client", p.get("client_id"));
        assertEquals("code", p.get("response_type"));
        assertEquals(Set.of("openid", "maintenance.status.read"), Set.of(p.get("scope").split(" ")));
        assertEquals("S256", p.get("code_challenge_method"));
        assertEquals(REDIRECT.toString(), p.get("redirect_uri"));
        assertFalse(p.containsKey("code_verifier") || p.containsKey("client_secret"));

        var grant = (LoginAttempt.Grant) attempt.validate(
                URI.create(REDIRECT + "?state=" + p.get("state") + ISS + "&code=synthetic"));
        assertEquals("Grant[redacted]", grant.toString());
        assertTrue(p.get("nonce").equals(grant.nonce().getValue()));
        String verifier = grant.verifier().getValue();
        assertTrue(verifier.matches("[A-Za-z0-9._~-]{43,128}"));
        assertFalse(uri.toString().contains(verifier));
        var digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(UTF_8));
        assertTrue(Base64.getUrlEncoder().withoutPadding().encodeToString(digest).equals(p.get("code_challenge")));
    }

    @Test void attemptsUseIndependentRandomValues() throws Exception {
        var a = parameters(attempt().authorizationUri());
        var b = parameters(attempt().authorizationUri());
        for (String field : Set.of("state", "nonce", "code_challenge")) {
            assertTrue(a.get(field).length() >= 43);
            assertFalse(a.get(field).equals(b.get(field)));
        }
        assertFalse(a.get("state").equals(a.get("nonce")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"code=sample", "error=access_denied"})
    void requiresExactStateAndIssuerForBothOutcomes(String outcome) throws Exception {
        var attempt = attempt();
        String state = "&state=" + parameters(attempt.authorizationUri()).get("state");
        String base = REDIRECT + "?" + outcome;
        for (String invalid : new String[]{state, ISS, "&state=wrong" + ISS, state + state + ISS,
                state + "&iss=wrong", state + ISS + ISS, state + ISS + "%2F", state + ISS + "&%69ss=fake",
                state + ISS.replace("%", "%25"), state + ISS + "&state=", state + "&iss="}) {
            assertThrows(IllegalArgumentException.class, () -> attempt.validate(URI.create(base + invalid)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"code=", "code=+", "code=x&code=y", "code=x&error=access_denied", "error=",
            "error=x&error=y", "code=x&access_token=y", "code=x&id_token=y", "code=x&response=y",
            "code=x&error_description=extra", "session_state=only", "code=%00", "code=%FF", "code=x&bad"})
    void rejectsMalformedAndMixedResponses(String fields) throws Exception {
        var attempt = attempt();
        String state = parameters(attempt.authorizationUri()).get("state");
        URI callback = URI.create(REDIRECT + "?" + fields + "&state=" + state + ISS);
        assertThrows(IllegalArgumentException.class, () -> attempt.validate(callback));
    }

    @Test void rejectsOversizedResponsesAndDecodesFieldsOnlyOnce() throws Exception {
        var attempt = attempt();
        String base = REDIRECT + "?state=" + parameters(attempt.authorizationUri()).get("state") + ISS;
        URI large = URI.create(base + "&code=" + "a".repeat(8192));
        assertThrows(IllegalArgumentException.class, () -> attempt.validate(large));
        var grant = (LoginAttempt.Grant) attempt.validate(URI.create(base + "&code=value%252B"));
        assertTrue("value%2B".equals(grant.code().getValue()));
    }

    @Test void matchesDestinationExactlyAndNeverEchoesOAuthErrorDetails() throws Exception {
        var attempt = attempt();
        String query = "?error=access_denied&error_description=untrusted&state="
                + parameters(attempt.authorizationUri()).get("state") + ISS;
        assertEquals(LoginAttempt.Rejection.DENIED, attempt.validate(URI.create(REDIRECT + query)));
        for (String invalid : new String[]{REDIRECT + "/", REDIRECT.toString().replace("45678", "45679"),
                REDIRECT.toString().replace("127.0.0.1", "localhost")}) {
            assertThrows(IllegalArgumentException.class, () -> attempt.validate(URI.create(invalid + query)));
        }
    }
}
