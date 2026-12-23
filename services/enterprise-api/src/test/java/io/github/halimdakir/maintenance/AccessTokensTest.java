package io.github.halimdakir.maintenance;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.jwk.JWKSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import static io.github.halimdakir.maintenance.TestIssuer.*;
import static org.junit.jupiter.api.Assertions.*;

class AccessTokensTest {
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private final JwtDecoder decoder = AccessTokens.decoder(
            (selector, context) -> selector.select(new JWKSet(FIRST.toPublicJWK())),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void mapsOnlyVerifiedIssuerAndSubjectWithMultipleAudiences() throws Exception {
        var token = sign(claims(NOW).audience(List.of("other", "enterprise-api"))
                .subject("Reader-A").claim("preferred_username", "ignored"));
        var identity = StatusAccess.identityOf(decoder.decode(token));
        assertEquals(AccessTokens.ISSUER, identity.issuer());
        assertEquals("Reader-A", identity.subject());
        assertFalse(identity.toString().contains("Reader-A"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "aud", "sub", "exp", "iat", "typ", "azp"})
    void rejectsMissingClaims(String claim) throws Exception {
        reject(sign(claims(NOW).claim(claim, null)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"maintenance-native-client", "enterprise-api-test", "ENTERPRISE-API"})
    void rejectsOtherAudiences(String audience) throws Exception {
        reject(sign(claims(NOW).audience(audience)));
    }

    @Test
    void rejectsWrongTokenProfileEvenWithApiAudience() throws Exception {
        reject(sign(claims(NOW).claim("typ", "ID")));
        reject(sign(claims(NOW).claim("typ", "Refresh")));
        reject(sign(claims(NOW).claim("azp", "other-client")));
        reject(sign(claims(NOW).subject("  ")));
        reject(sign(claims(NOW).issuer(AccessTokens.ISSUER + "/")));
        reject(sign(claims(NOW).claim("scope", List.of(READ))));
    }

    @Test
    void identityCannotBeConstructedWithMissingOrBlankComponents() {
        assertThrows(IllegalArgumentException.class, () -> new TrustedIdentity(null, "reader"));
        assertThrows(IllegalArgumentException.class, () -> new TrustedIdentity(" ", "reader"));
        assertThrows(IllegalArgumentException.class, () -> new TrustedIdentity(AccessTokens.ISSUER, null));
        assertThrows(IllegalArgumentException.class, () -> new TrustedIdentity(AccessTokens.ISSUER, " "));
    }

    @Test
    void verifiesSignatureAndRestrictsAlgorithm() throws Exception {
        reject(sign(claims(NOW), SECOND, new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("first").build()));
        reject(sign(claims(NOW), FIRST, new JWSHeader.Builder(JWSAlgorithm.RS512).keyID("first").build()));
    }

    @Test
    void enforcesBoundedSkewAndConsistentTimes() throws Exception {
        var issued = NOW.minusSeconds(300);
        reject(sign(claims(issued).expirationTime(Date.from(NOW.minusSeconds(30)))));
        reject(sign(claims(NOW.plusSeconds(31))));
        reject(sign(claims(NOW).notBeforeTime(Date.from(NOW.plusSeconds(31)))));
        reject(sign(claims(NOW).notBeforeTime(Date.from(NOW.plusSeconds(5)))
                .expirationTime(Date.from(NOW.plusSeconds(4)))));
        assertDoesNotThrow(() -> decoder.decode(sign(claims(issued).expirationTime(Date.from(NOW.minusSeconds(29))))));
        assertDoesNotThrow(() -> decoder.decode(sign(claims(NOW.plusSeconds(30)))));
        assertDoesNotThrow(() -> decoder.decode(sign(claims(NOW).notBeforeTime(Date.from(NOW.plusSeconds(30))))));
    }

    private void reject(String value) {
        var failure = assertThrows(BadJwtException.class, () -> decoder.decode(value));
        assertEquals("Invalid access token.", failure.getMessage());
        assertNull(failure.getCause());
    }
}
