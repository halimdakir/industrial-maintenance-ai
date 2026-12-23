package io.github.halimdakir.maintenance;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

import io.github.halimdakir.maintenance.ticket.SyntheticTicketLookup;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceServerProfileTest {
    @Test
    void resourceServerStartsOnLoopbackWithoutFixtures() throws Exception {
        try (var context = start("--spring.profiles.active=resource-server", "--server.port=0")) {
            var webContext = assertInstanceOf(ServletWebServerApplicationContext.class, context);
            var server = assertInstanceOf(TomcatWebServer.class, webContext.getWebServer());
            var protocol = assertInstanceOf(
                AbstractProtocol.class, server.getTomcat().getConnector().getProtocolHandler()
            );

            var loopback = InetAddress.ofLiteral("127.0.0.1");
            assertEquals(loopback, protocol.getAddress());
            assertTrue(context.getBeansOfType(SyntheticTicketLookup.class).isEmpty());

            try (var socket = new Socket()) {
                socket.connect(new InetSocketAddress(loopback, server.getPort()), 2_000);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"synthetic,resource-server", "resource-server,synthetic"})
    void rejectsConflictingProfiles(String profiles) {
        var exception = assertThrows(RuntimeException.class, () -> {
            try (var ignored = start("--spring.profiles.active=" + profiles, "--server.port=0")) {
                // Close the context if a regression allows startup.
            }
        });
        var cause = assertInstanceOf(IllegalStateException.class, NestedExceptionUtils.getMostSpecificCause(exception));
        assertEquals("Web profiles cannot be combined with other profiles.", cause.getMessage());
    }

    @Test
    void resourceServerCannotBeEnabledAsDefault() {
        var exception = assertThrows(RuntimeException.class, () -> {
            try (var ignored = start("--spring.profiles.default=resource-server", "--server.port=0")) {
                // Close the context if a regression allows startup.
            }
        });
        var cause = assertInstanceOf(IllegalStateException.class, NestedExceptionUtils.getMostSpecificCause(exception));
        assertEquals("The resource-server profile must be explicitly active.", cause.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "::", "192.0.2.1", "127.0.0.2"})
    void rejectsUnsafeBindOverrides(String address) {
        var exception = assertThrows(RuntimeException.class, () -> {
            try (var ignored = start("--spring.profiles.active=resource-server", "--server.port=0",
                    "--server.address=" + address)) {
                // Close the context if a regression allows startup.
            }
        });
        var cause = assertInstanceOf(IllegalStateException.class, NestedExceptionUtils.getMostSpecificCause(exception));
        assertEquals("The resource-server profile requires server.address=127.0.0.1.", cause.getMessage());
    }

    @Test
    void rejectsForcedWebStartupWithoutActiveProfile() {
        var exception = assertThrows(RuntimeException.class, () -> {
            try (var ignored = start("--spring.main.web-application-type=servlet", "--server.port=0")) {
                // Close the context if a regression allows startup.
            }
        });
        var cause = assertInstanceOf(IllegalStateException.class, NestedExceptionUtils.getMostSpecificCause(exception));
        assertEquals("A web server requires an explicit synthetic or resource-server profile.", cause.getMessage());
    }

    @Test
    void rejectsForcedWebStartupWithUnknownProfile() {
        var exception = assertThrows(RuntimeException.class, () -> {
            try (var ignored = start("--spring.main.web-application-type=servlet", "--spring.profiles.active=development",
                    "--server.port=0")) {
                // Close the context if a regression allows startup.
            }
        });
        var cause = assertInstanceOf(IllegalStateException.class, NestedExceptionUtils.getMostSpecificCause(exception));
        assertEquals("A web server requires an explicit synthetic or resource-server profile.", cause.getMessage());
    }

    private static ConfigurableApplicationContext start(String... args) {
        return SpringApplication.run(EnterpriseApiApplication.class, args);
    }
}
