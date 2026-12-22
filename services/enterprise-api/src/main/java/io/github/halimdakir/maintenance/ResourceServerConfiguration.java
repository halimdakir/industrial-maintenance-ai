package io.github.halimdakir.maintenance;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;

@Configuration(proxyBeanMethods = false)
@Profile("resource-server")
class ResourceServerConfiguration {
    @Bean
    SigningKeys signingKeys() {
        return new SigningKeys(URI.create(AccessTokens.ISSUER + "/protocol/openid-connect/certs"),
                Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofSeconds(5));
    }

    @Bean
    JwtDecoder accessTokenDecoder(SigningKeys keys) {
        return AccessTokens.decoder(keys, Clock.systemUTC());
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtDecoder decoder) throws Exception {
        var scopes = new JwtGrantedAuthoritiesConverter();
        scopes.setAuthoritiesClaimName("scope");
        AuthenticationEntryPoint challenge = (request, response, failure) -> {
            if (failure instanceof AuthenticationServiceException) {
                response.setStatus(503);
            } else {
                response.setHeader("WWW-Authenticate", "Bearer");
                response.setStatus(401);
            }
        };

        // This profile accepts only an explicit bearer header, never cookies or browser login.
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(StatusAccess::authorize)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(challenge)
                        .accessDeniedHandler((request, response, denied) -> response.setStatus(403)))
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint(challenge)
                        .accessDeniedHandler((request, response, denied) -> response.setStatus(403))
                        .withObjectPostProcessor(bearerFailures(challenge))
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(token ->
                                new JwtAuthenticationToken(token, StatusAccess.identityOf(token), scopes.convert(token)))))
                .build();
    }

    // Spring otherwise rethrows authentication service failures to the servlet container.
    private static ObjectPostProcessor<BearerTokenAuthenticationFilter> bearerFailures(AuthenticationEntryPoint entry) {
        var handler = new AuthenticationEntryPointFailureHandler(entry);
        handler.setRethrowAuthenticationServiceException(false);
        return new ObjectPostProcessor<>() {
            @Override
            public <T extends BearerTokenAuthenticationFilter> T postProcess(T filter) {
                filter.setAuthenticationFailureHandler(handler);
                return filter;
            }
        };
    }
}
