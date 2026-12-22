package io.github.halimdakir.maintenance;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.halimdakir.maintenance.TestIssuer.FIRST;
import static io.github.halimdakir.maintenance.TestIssuer.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(10)
class SigningKeysTest {
    private static SigningKeys keys(TestIssuer issuer) {
        return new SigningKeys(issuer.endpoint(), Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofSeconds(5));
    }

    private static JWKSelector select(String id) {
        return new JWKSelector(JWKMatcher.forJWSHeader(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(id).build()));
    }

    @Test
    void outageOnlyBlocksVerificationThatRequiresNewKeys() throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer)) {
            assertEquals(1, keys.get(select("first"), null).size());
            issuer.status = 503;
            assertThrows(KeySourceException.class, () -> keys.get(select("second"), null));
            assertEquals(1, keys.get(select("first"), null).size());
            assertEquals(2, issuer.calls.get());
            keys.invalidate();
            assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
            assertEquals(3, issuer.calls.get());
        }
    }

    @Test
    void rotationCoalescesConcurrentRefreshAndDropsRetiredKeys() throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertEquals(1, keys.get(select("first"), null).size());
            issuer.document = new JWKSet(SECOND.toPublicJWK()).toString();
            var start = new CountDownLatch(1);
            List<Future<Integer>> lookups = IntStream.range(0, 12).mapToObj(i -> executor.submit(() -> {
                start.await();
                return keys.get(select("second"), null).size();
            })).toList();
            start.countDown();
            for (var lookup : lookups) {
                assertEquals(1, lookup.get(4, TimeUnit.SECONDS));
            }
            assertEquals(2, issuer.calls.get());
            keys.invalidate();
            assertTrue(keys.get(select("first"), null).isEmpty());
        }
    }

    @Test
    void successfulMissIsEmptyAndFurtherNetworkRefreshesAreBounded() throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer)) {
            keys.get(select("first"), null);
            assertTrue(keys.get(select("second"), null).isEmpty());
            assertThrows(KeySourceException.class, () -> keys.get(select("other"), null));
            assertEquals(2, issuer.calls.get());
        }
    }

    @Test
    void expiredKeysCannotMaskAnOutage() throws Exception {
        try (var issuer = new TestIssuer(); var keys = new SigningKeys(issuer.endpoint(),
                Duration.ofSeconds(1), Duration.ofMillis(200), Duration.ofMillis(10))) {
            assertEquals(1, keys.get(select("first"), null).size());
            issuer.status = 503;
            Thread.sleep(Duration.ofMillis(250));
            assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
            assertEquals(2, issuer.calls.get());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 404, 500})
    void failsClosedWithoutFollowingRedirectsOrRetrying(int status) throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer)) {
            issuer.status = status;
            assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
            assertEquals(1, issuer.calls.get());
        }
    }

    @Test
    void deadlineIncludesStalledResponseBody() throws Exception {
        try (var issuer = new TestIssuer(); var keys = new SigningKeys(issuer.endpoint(),
                Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofSeconds(5))) {
            issuer.stallBody = true;
            long start = System.nanoTime();
            try {
                assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
                assertEquals(1, issuer.calls.get());
                assertTrue(System.nanoTime() - start < Duration.ofSeconds(4).toNanos());
            } finally {
                issuer.releaseBody.countDown();
            }
        }
    }

    @Test
    void rejectsMalformedAndOversizedDocuments() throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer)) {
            issuer.document = "{";
            assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
            issuer.document = " ".repeat(65_537) + new JWKSet(FIRST.toPublicJWK());
            assertThrows(KeySourceException.class, () -> keys.get(select("first"), null));
        }
    }

    @Test
    void requiresAnUnambiguousKeyIdentifier() throws Exception {
        try (var issuer = new TestIssuer(); var keys = keys(issuer)) {
            assertTrue(keys.get(select(null), null).isEmpty());
            assertTrue(keys.get(select(" "), null).isEmpty());
            assertEquals(0, issuer.calls.get());
            issuer.document = new JWKSet(List.of(FIRST.toPublicJWK(), FIRST.toPublicJWK())).toString();
            assertTrue(keys.get(select("first"), null).isEmpty());
        }
    }
}
