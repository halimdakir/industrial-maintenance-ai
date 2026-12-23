package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.oauth2.sdk.ResponseType;
import com.nimbusds.oauth2.sdk.Scope;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.AuthenticationResponseParser;
import com.nimbusds.openid.connect.sdk.Nonce;

import java.net.URI;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

final class LoginAttempt {
    static final String READ_SCOPE = "maintenance.status.read";
    static final ClientID CLIENT = new ClientID("maintenance-native-client");
    private final Provider provider;
    private final URI redirect;
    private final State state = new State(32);
    private final Nonce nonce = new Nonce(32);
    private final CodeVerifier verifier = new CodeVerifier();

    LoginAttempt(Provider provider, URI redirect) {
        if (redirect.getPort() <= 0 || redirect.getPort() > 65535
                || !redirect.toString().equals("http://127.0.0.1:" + redirect.getPort() + "/oauth2/callback")) {
            throw new IllegalArgumentException("Invalid loopback callback");
        }
        this.provider = provider;
        this.redirect = redirect;
    }

    URI authorizationUri() {
        return authorizationUri(true);
    }

    URI authorizationUri(boolean requestRead) {
        return new AuthenticationRequest.Builder(new ResponseType("code"),
                requestRead ? new Scope("openid", READ_SCOPE) : new Scope("openid"), CLIENT, redirect)
                .endpointURI(provider.authorization()).state(state).nonce(nonce)
                .codeChallenge(verifier, CodeChallengeMethod.S256).build().toURI();
    }

    // Only the browser callback has been checked. No token or authenticated user exists here.
    sealed interface Result permits Grant, Rejection {}

    record Grant(AuthorizationCode code, CodeVerifier verifier, Nonce nonce, URI redirect, Provider provider)
            implements Result {
        @Override public String toString() { return "Grant[redacted]"; }
    }

    enum Rejection implements Result { DENIED, LOGIN_REQUIRED, OTHER }

    Result validate(URI callback) throws ParseException {
        String query = callback.getRawQuery();
        if (query == null || !callback.toString().equals(redirect + "?" + query)) {
            throw new IllegalArgumentException("Invalid redirect");
        }
        var parameters = parameters(query);
        if (!List.of(state.getValue()).equals(parameters.get("state"))
                || !List.of(Provider.ISSUER).equals(parameters.get("iss"))) {
            throw new IllegalArgumentException("Invalid response binding");
        }
        var response = AuthenticationResponseParser.parse(redirect, parameters);
        if (!response.indicatesSuccess()) {
            return switch (response.toErrorResponse().getErrorObject().getCode()) {
                case "access_denied" -> Rejection.DENIED;
                case "login_required" -> Rejection.LOGIN_REQUIRED;
                default -> Rejection.OTHER;
            };
        }
        var code = response.toSuccessResponse().getAuthorizationCode();
        if (code == null || code.getValue().isBlank()) {
            throw new IllegalArgumentException("Missing code");
        }
        return new Grant(code, verifier, nonce, redirect, provider);
    }

    // Detect ambiguous responses before a protocol parser can pick one of several values.
    private static Map<String, List<String>> parameters(String query) {
        if (query.length() > 8192) throw new IllegalArgumentException("Oversized response");
        Map<String, List<String>> fields = new HashMap<>();
        for (String pair : query.split("&", -1)) {
            int separator = pair.indexOf('=');
            if (separator <= 0) throw new IllegalArgumentException("Malformed field");
            String name = URLDecoder.decode(pair.substring(0, separator), UTF_8);
            String value = URLDecoder.decode(pair.substring(separator + 1), UTF_8);
            if (fields.putIfAbsent(name, List.of(value)) != null || !name.matches("[a-zA-Z0-9._-]+")
                    || value.isBlank()
                    || value.indexOf('\uFFFD') >= 0 || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid or duplicate field");
            }
        }
        Set<String> names = fields.keySet();
        if (names.contains("code") == names.contains("error")
                || names.contains("access_token") || names.contains("id_token") || names.contains("response")
                || names.contains("refresh_token") || names.contains("token_type")
                || names.contains("code") && (names.contains("error_description") || names.contains("error_uri"))) {
            throw new IllegalArgumentException("Unexpected response type");
        }
        return fields;
    }
}
