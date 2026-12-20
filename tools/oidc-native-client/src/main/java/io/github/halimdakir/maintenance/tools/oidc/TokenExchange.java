package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.util.JSONObjectUtils;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse;
import com.nimbusds.openid.connect.sdk.token.OIDCTokens;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Instant;

final class TokenExchange {
    @FunctionalInterface
    interface Transport {
        String send(HttpRequest request) throws IOException, InterruptedException;
    }

    // Only fixed stage names cross the boundary. SDK errors can include raw protocol fields.
    static final class Failure extends Exception {
        private Failure(String message) {
            super(message, null, false, false);
        }
    }

    static AuthenticatedSession exchange(LoginAttempt.Grant grant) throws Failure, InterruptedException {
        return exchange(grant, Provider::sendJson);
    }

    static AuthenticatedSession exchange(LoginAttempt.Grant grant, Transport transport)
            throws Failure, InterruptedException {
        String stage = "Token request";
        try {
            var provider = grant.provider();
            var authorization = new AuthorizationCodeGrant(grant.code(), grant.redirect(), grant.verifier());
            var form = new TokenRequest(provider.token(), LoginAttempt.CLIENT, authorization)
                    .toHTTPRequest().getBody();
            var request = Provider.request(provider.token())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build();

            // Never retry a code: a timeout can follow a successful redemption.
            Instant requestedAt = Instant.now();
            String body = transport.send(request);
            stage = "Token response";
            OIDCTokens tokens = parse(body);
            stage = "Signing key retrieval";
            String keys = transport.send(Provider.request(provider.jwks()).GET().build());
            stage = "ID token validation";
            return AuthenticatedSession.validate(tokens, grant.nonce(), keys, requestedAt);
        } catch (InterruptedException interrupted) {
            throw new InterruptedException("Authorization interrupted");
        } catch (Provider.InvalidGrant rejected) {
            throw new Failure("Authorization grant rejected.");
        } catch (HttpTimeoutException timeout) {
            throw new Failure(stage + " timed out.");
        } catch (Exception invalid) {
            throw new Failure(stage + " failed.");
        }
    }

    private static OIDCTokens parse(String body) throws com.nimbusds.oauth2.sdk.ParseException {
        var json = JSONObjectUtils.parse(body);
        if (json.containsKey("error") || !(json.get("token_type") instanceof String type)
                || !"Bearer".equalsIgnoreCase(type)
                || !(json.get("expires_in") instanceof Number seconds)
                || seconds.longValue() <= 0 || seconds.doubleValue() != seconds.longValue()) {
            throw new IllegalArgumentException();
        }
        for (String field : new String[]{"id_token", "access_token", "refresh_token", "scope"}) {
            if (field.equals("refresh_token") && !json.containsKey(field)) continue;
            if (!(json.get(field) instanceof String value) || value.isBlank()
                    || value.chars().anyMatch(Character::isISOControl)
                    || !field.equals("scope") && value.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException();
            }
        }
        var tokens = OIDCTokenResponse.parse(json).getOIDCTokens();
        var scope = tokens.getAccessToken().getScope();
        if (scope == null || !scope.contains("openid")
                || scope.toStringList().stream().anyMatch(s -> !s.equals("openid") && !s.equals(LoginAttempt.READ_SCOPE))) {
            throw new IllegalArgumentException();
        }
        return tokens;
    }

    private TokenExchange() {}
}
