package io.github.halimdakir.maintenance;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

final class AccessTokens {
    static final String ISSUER = "http://127.0.0.1:18080/realms/industrial-maintenance-dev";
    private static final Duration SKEW = Duration.ofSeconds(30);

    private AccessTokens() {}

    static JwtDecoder decoder(JWKSource<SecurityContext> keys, Clock clock) {
        var decoder = NimbusJwtDecoder.withJwkSource(keys).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        var times = new JwtTimestampValidator(SKEW);
        times.setClock(clock);
        times.setAllowEmptyExpiryClaim(false);

        // Check presence before default claim conversion can infer iat from exp.
        var converter = MappedJwtClaimSetConverter.withDefaults(Map.of());
        decoder.setClaimSetConverter(claims -> {
            if (!ISSUER.equals(claims.get("iss")) || !(claims.get("sub") instanceof String sub)
                    || sub.isBlank() || claims.get("iat") == null || claims.get("exp") == null
                    || claims.containsKey("scope") && !(claims.get("scope") instanceof String)) {
                throw new BadJwtException("Invalid access token.");
            }
            return converter.convert(claims);
        });
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(times, new JwtIssuerValidator(ISSUER),
                jwt -> validateProfile(jwt, clock), StatusAccess::validateAudience));

        return token -> {
            try {
                return decoder.decode(token);
            } catch (JwtException failure) {
                // A failed key fetch must not tell the client its credentials were rejected.
                if (hasKeyFailure(failure)) {
                    throw new JwtException("Verification temporarily unavailable.");
                }
                throw new BadJwtException("Invalid access token.");
            }
        };
    }

    private static boolean hasKeyFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof KeySourceException) return true;
        }
        return false;
    }

    private static OAuth2TokenValidatorResult validateProfile(Jwt jwt, Clock clock) {
        var now = clock.instant();
        if (!"Bearer".equals(jwt.getClaims().get("typ"))
                || !"maintenance-native-client".equals(jwt.getClaims().get("azp"))
                || jwt.getIssuedAt().isAfter(now.plus(SKEW))
                || !jwt.getExpiresAt().isAfter(now.minus(SKEW))
                || jwt.getNotBefore() != null && !jwt.getNotBefore().isBefore(jwt.getExpiresAt())) {
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        }
        return OAuth2TokenValidatorResult.success();
    }
}
