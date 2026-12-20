package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyOperation;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.token.OIDCTokens;
import com.nimbusds.openid.connect.sdk.validators.AccessTokenValidator;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;
import com.nimbusds.openid.connect.sdk.validators.InvalidHashException;

import java.text.ParseException;
import java.time.Instant;
import java.util.Date;
import java.util.List;

final class IdTokens {
    private static final int CLOCK_SKEW_SECONDS = 30;
    private static final int MAX_AGE_SECONDS = 300;

    record Binding(AuthenticatedSession.Identity identity, Nonce nonce, Instant authenticationTime, String party) {
        @Override public String toString() { return "Binding[redacted]"; }
    }

    static Binding verify(OIDCTokens tokens, Nonce nonce, String jwks, Binding original)
            throws ParseException, BadJOSEException, JOSEException, InvalidHashException {
        if (nonce == null || !(tokens.getIDToken() instanceof SignedJWT signed)) {
            throw new IllegalArgumentException();
        }
        RSAKey key = selectKey(signed, jwks);
        var validator = new IDTokenValidator(new Issuer(Provider.ISSUER), LoginAttempt.CLIENT,
                JWSAlgorithm.RS256, new JWKSet(key));
        validator.setMaxClockSkew(CLOCK_SKEW_SECONDS);
        // A refresh ID token may omit nonce. Its presence still requires the original value.
        var claims = signed.getJWTClaimsSet();
        boolean requireNonce = original == null || claims.getClaims().containsKey("nonce");
        var validated = validator.validate(signed, requireNonce ? nonce : null);
        String client = LoginAttempt.CLIENT.getValue();
        String subject = claims.getSubject();
        // This client trusts no additional ID-token audiences.
        if (!List.of(client).equals(claims.getAudience()) || subject == null || subject.isBlank()
                || !subject.matches("[ -~]{1,255}") || requireNonce && !nonce.equals(validated.getNonce())
                || claims.getClaims().containsKey("azp") && !client.equals(claims.getClaim("azp"))
                || claims.getClaims().containsKey("typ") && !"ID".equals(claims.getClaim("typ"))) {
            throw new IllegalArgumentException();
        }
        checkTimes(claims, validated.getAuthenticationTime());
        if (claims.getClaims().containsKey("at_hash")) {
            AccessTokenValidator.validate(tokens.getAccessToken(), JWSAlgorithm.RS256, validated.getAccessTokenHash());
        }
        var identity = new AuthenticatedSession.Identity(Provider.ISSUER, subject);
        Instant authenticated = validated.getAuthenticationTime() == null
                ? null : validated.getAuthenticationTime().toInstant();
        String party = claims.getStringClaim("azp");
        if (original == null) return new Binding(identity, nonce, authenticated, party);
        if (!original.identity().equals(identity) || !java.util.Objects.equals(original.party(), party)
                || authenticated != null && !authenticated.equals(original.authenticationTime())) {
            throw new IllegalArgumentException();
        }
        return original;
    }

    private static RSAKey selectKey(SignedJWT signed, String jwks) throws ParseException {
        var header = signed.getHeader();
        if (!JWSAlgorithm.RS256.equals(header.getAlgorithm()) || header.getKeyID() == null
                || header.getKeyID().isBlank() || header.getJWKURL() != null || header.getJWK() != null
                || header.getX509CertURL() != null) {
            throw new IllegalArgumentException();
        }

        // The only key source is the snapshot from the pinned issuer for this sign-in.
        var matches = JWKSet.parse(jwks).getKeys().stream()
                .filter(key -> header.getKeyID().equals(key.getKeyID())).toList();
        if (matches.size() != 1 || !(matches.getFirst() instanceof RSAKey key)
                || key.isPrivate() || key.size() < 2048 || key.getKeyRevocation() != null
                || key.getKeyUse() != null && !KeyUse.SIGNATURE.equals(key.getKeyUse())
                || key.getAlgorithm() != null && !JWSAlgorithm.RS256.equals(key.getAlgorithm())
                || key.getKeyOperations() != null && !key.getKeyOperations().contains(KeyOperation.VERIFY)) {
            throw new IllegalArgumentException();
        }
        return key;
    }

    private static void checkTimes(JWTClaimsSet claims, Date authenticationTime) {
        Instant now = Instant.now();
        Instant latest = now.plusSeconds(CLOCK_SKEW_SECONDS);
        if (claims.getIssueTime() == null || claims.getExpirationTime() == null) {
            throw new IllegalArgumentException();
        }
        Instant issued = claims.getIssueTime().toInstant();
        Instant expiry = claims.getExpirationTime().toInstant();
        var notBefore = claims.getNotBeforeTime();
        if (authenticationTime != null) {
            Instant authenticated = authenticationTime.toInstant();
            if (authenticated.isAfter(latest) || authenticated.isAfter(issued.plusSeconds(CLOCK_SKEW_SECONDS))) {
                throw new IllegalArgumentException();
            }
        }
        if (!expiry.isAfter(issued) || !expiry.isAfter(now.minusSeconds(CLOCK_SKEW_SECONDS))
                || issued.isAfter(latest) || issued.isBefore(now.minusSeconds(MAX_AGE_SECONDS + CLOCK_SKEW_SECONDS))
                || notBefore != null && (notBefore.toInstant().isAfter(latest) || !notBefore.toInstant().isBefore(expiry))) {
            throw new IllegalArgumentException();
        }
    }

    private IdTokens() {}
}
