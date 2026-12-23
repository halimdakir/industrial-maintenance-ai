package io.github.halimdakir.maintenance;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import static java.nio.charset.StandardCharsets.UTF_8;

final class TestIssuer implements AutoCloseable {
    static final RSAKey FIRST = key("first");
    static final RSAKey SECOND = key("second");
    static final String READ = "maintenance.status.read";

    private final HttpServer server;
    final AtomicInteger calls = new AtomicInteger();
    final CountDownLatch releaseBody = new CountDownLatch(1);
    volatile boolean stallBody;
    volatile String document = new JWKSet(FIRST.toPublicJWK()).toString();
    volatile int status = 200;

    TestIssuer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/keys", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                var body = document.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (status == 302) exchange.getResponseHeaders().set("Location", "/keys");
                exchange.sendResponseHeaders(status, body.length);
                if (stallBody) {
                    try {
                        releaseBody.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/keys");
    }

    private static RSAKey key(String id) {
        try {
            return new RSAKeyGenerator(2048).keyID(id).generate();
        } catch (JOSEException failure) {
            throw new IllegalStateException("Cannot create isolated test keys.");
        }
    }

    static JWTClaimsSet.Builder claims(Instant now) {
        return new JWTClaimsSet.Builder().issuer("http://127.0.0.1:18080/realms/industrial-maintenance-dev")
                .subject("reader")
                .audience("enterprise-api").claim("azp", "maintenance-native-client")
                .claim("typ", "Bearer").claim("scope", "openid " + READ)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)));
    }

    static String sign(JWTClaimsSet.Builder claims) throws JOSEException {
        return sign(claims, FIRST, new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT).keyID(FIRST.getKeyID()).build());
    }

    static String sign(JWTClaimsSet.Builder claims, RSAKey key, JWSHeader header) throws JOSEException {
        var jwt = new SignedJWT(header, claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Override public void close() {
        releaseBody.countDown();
        server.stop(0);
    }
}
