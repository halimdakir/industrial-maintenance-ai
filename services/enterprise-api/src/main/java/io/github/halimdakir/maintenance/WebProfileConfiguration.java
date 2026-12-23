package io.github.halimdakir.maintenance;

import java.net.InetAddress;

import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class WebProfileConfiguration {
    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> requireExplicitLoopbackProfile(Environment environment) {
        String[] active = environment.getActiveProfiles();
        if (active.length == 0) {
            for (String profile : environment.getDefaultProfiles()) {
                if (isWebProfile(profile)) {
                    throw new IllegalStateException("The " + profile + " profile must be explicitly active.");
                }
            }
        }
        if (active.length > 1) {
            throw new IllegalStateException("Web profiles cannot be combined with other profiles.");
        }

        return factory -> {
            // Check the effective connector address after Boot applies server properties.
            if (active.length != 1 || !isWebProfile(active[0])) {
                throw new IllegalStateException("A web server requires an explicit synthetic or resource-server profile.");
            }
            if (!LOOPBACK.equals(factory.getAddress())) {
                throw new IllegalStateException("The " + active[0] + " profile requires server.address=127.0.0.1.");
            }
        };
    }

    private static boolean isWebProfile(String profile) {
        return profile.equals("synthetic") || profile.equals("resource-server");
    }
}
