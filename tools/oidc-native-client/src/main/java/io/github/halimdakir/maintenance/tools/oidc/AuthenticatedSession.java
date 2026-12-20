package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.token.OIDCTokens;
import com.nimbusds.openid.connect.sdk.validators.InvalidHashException;

import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

final class AuthenticatedSession {
    record Identity(String issuer, String subject) {
        @Override public String toString() { return "Identity[redacted]"; }
    }

    private static final Set<String> PROFILE_FIELDS = Set.of("name", "given_name", "family_name",
            "middle_name", "nickname", "preferred_username", "email", "address", "phone_number", "groups",
            "organization", "profile", "picture", "website", "gender", "birthdate", "locale", "zoneinfo");

    private final Identity identity;
    private final OIDCTokens tokens;
    private final Instant accessExpiresAt;

    private AuthenticatedSession(Identity identity, OIDCTokens tokens, Instant requestedAt) {
        this.identity = identity;
        this.tokens = tokens;
        this.accessExpiresAt = requestedAt.plusSeconds(tokens.getAccessToken().getLifetime());
    }

    static AuthenticatedSession validate(OIDCTokens tokens, Nonce nonce, String jwks, Instant requestedAt)
            throws ParseException, BadJOSEException, JOSEException, InvalidHashException {
        return new AuthenticatedSession(IdTokens.verify(tokens, nonce, jwks), tokens, requestedAt);
    }

    Identity identity() { return identity; }
    Instant accessExpiresAt() { return accessExpiresAt; }

    @Override public String toString() { return "AuthenticatedSession[redacted]"; }

    String summary() {
        var access = tokens.getAccessToken();
        boolean read = access.getScope().contains(LoginAttempt.READ_SCOPE);
        String observation;
        try {
            // Diagnostics only. The future resource server must independently validate this token.
            var payload = SignedJWT.parse(access.getValue()).getJWTClaimsSet();
            boolean audience = payload.getAudience().contains("enterprise-api");
            String scope = payload.getStringClaim("scope");
            boolean observedRead = scope != null && Arrays.asList(scope.split(" ")).contains(LoginAttempt.READ_SCOPE);
            boolean profile = !Collections.disjoint(payload.getClaims().keySet(), PROFILE_FIELDS)
                    || !Collections.disjoint(tokens.getIDToken().getJWTClaimsSet().getClaims().keySet(), PROFILE_FIELDS);
            observation = "API audience observed (unverified): " + audience
                    + ". Read scope observed (unverified): " + observedRead
                    + ". Selected profile claims present: " + profile + ".";
        } catch (Exception unreadable) {
            observation = "Access-token claims unavailable.";
        }
        return "ID token validated for the native client. Identity established (redacted).\n"
                + "Bearer lifetime: " + access.getLifetime() + " seconds. Refresh token present: "
                + (tokens.getRefreshToken() != null) + ". Read scope granted: " + read + ".\n" + observation;
    }
}
