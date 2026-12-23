package io.github.halimdakir.maintenance;

import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.authorization.OAuth2AuthorizationManagers;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

final class StatusAccess {
    private static final String STATUS_READ_SCOPE = "maintenance.status.read";

    private StatusAccess() {}

    static void authorize(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry rules) {
        rules.requestMatchers(HttpMethod.GET, "/internal/status-read-check").access(statusRead())
                .anyRequest().denyAll();
    }

    static AuthorizationManager<RequestAuthorizationContext> statusRead() {
        return OAuth2AuthorizationManagers.hasScope(STATUS_READ_SCOPE);
    }

    static OAuth2TokenValidatorResult validateAudience(Jwt jwt) {
        var audiences = jwt.getAudience();

        if (audiences != null && audiences.contains("enterprise-api")) {
            return OAuth2TokenValidatorResult.success();
        }

        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    static TrustedIdentity identityOf(Jwt verified) {
        var issuer = verified.getClaimAsString("iss");
        var subject = verified.getClaimAsString("sub");
        return new TrustedIdentity(issuer, subject);
    }
}
