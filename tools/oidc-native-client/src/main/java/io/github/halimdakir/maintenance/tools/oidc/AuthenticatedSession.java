package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.RefreshTokenGrant;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.token.OIDCTokens;
import com.nimbusds.openid.connect.sdk.validators.InvalidHashException;

import java.net.URI;
import java.net.http.HttpRequest;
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

    private final IdTokens.Binding binding;
    private final OIDCTokens tokens;
    private final Instant accessExpiresAt;
    private final Instant refreshExpiresAt;

    private AuthenticatedSession(IdTokens.Binding binding, OIDCTokens tokens, Instant requestedAt, Long refreshSeconds) {
        this.binding = binding;
        this.tokens = tokens;
        this.accessExpiresAt = requestedAt.plusSeconds(tokens.getAccessToken().getLifetime());
        this.refreshExpiresAt = refreshSeconds == null ? null : requestedAt.plusSeconds(refreshSeconds);
    }

    static AuthenticatedSession validate(OIDCTokens tokens, Nonce nonce, String jwks, Instant requestedAt,
                                         Long refreshSeconds, AuthenticatedSession previous)
            throws ParseException, BadJOSEException, JOSEException, InvalidHashException {
        var original = previous == null ? null : previous.binding;
        if (previous != null) {
            var old = previous.tokens;
            if (tokens.getRefreshToken() == null || tokens.getRefreshToken().equals(old.getRefreshToken())
                    || !old.getAccessToken().getScope().containsAll(tokens.getAccessToken().getScope())) {
                throw new IllegalArgumentException();
            }
        }
        var binding = original != null && tokens.getIDToken() == null ? original
                : IdTokens.verify(tokens, nonce, jwks, original);
        return new AuthenticatedSession(binding, tokens, requestedAt, refreshSeconds);
    }

    Identity identity() { return binding.identity(); }
    Nonce nonce() { return binding.nonce(); }
    Instant accessExpiresAt() { return accessExpiresAt; }

    boolean readGranted() {
        return tokens.getAccessToken().getScope().contains(LoginAttempt.READ_SCOPE);
    }

    HttpRequest statusRequest(Instant now) {
        if (!now.isBefore(accessExpiresAt)) throw new IllegalStateException("Access token expired.");
        var target = URI.create("http://127.0.0.1:18081/internal/status-read-check");
        return Provider.request(target).header("Authorization", tokens.getAccessToken().toAuthorizationHeader())
                .GET().build();
    }

    RefreshTokenGrant renewalGrant(Instant now) {
        if (tokens.getRefreshToken() == null || refreshExpiresAt != null && !now.isBefore(refreshExpiresAt)) {
            throw new IllegalStateException("Sign-in required.");
        }
        return new RefreshTokenGrant(tokens.getRefreshToken());
    }

    @Override public String toString() { return "AuthenticatedSession[redacted]"; }

    String summary() {
        var access = tokens.getAccessToken();
        boolean read = readGranted();
        String observation;
        try {
            // Diagnostics only. The resource server validates this token independently.
            var payload = SignedJWT.parse(access.getValue()).getJWTClaimsSet();
            boolean audience = payload.getAudience().contains("enterprise-api");
            String scope = payload.getStringClaim("scope");
            boolean observedRead = scope != null && Arrays.asList(scope.split(" ")).contains(LoginAttempt.READ_SCOPE);
            boolean profile = !Collections.disjoint(payload.getClaims().keySet(), PROFILE_FIELDS)
                    || tokens.getIDToken() != null && !Collections.disjoint(tokens.getIDToken().getJWTClaimsSet().getClaims().keySet(), PROFILE_FIELDS);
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
