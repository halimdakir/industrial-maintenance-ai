package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.openid.connect.sdk.LogoutRequest;

import java.net.URI;
import java.time.Instant;
import java.util.concurrent.CancellationException;

// Own one replaceable credential set. Never hold the monitor across network I/O.
final class SessionLifecycle implements AutoCloseable {
    private final Provider provider;
    private AuthenticatedSession current;
    private Thread renewing;

    SessionLifecycle(Provider provider, AuthenticatedSession initial) {
        this.provider = provider;
        current = initial;
    }

    synchronized String summary() {
        return requireSession().summary();
    }

    synchronized boolean accessExpired(Instant now) {
        return !now.isBefore(requireSession().accessExpiresAt());
    }

    private AuthenticatedSession requireSession() {
        if (current == null) throw new IllegalStateException("Sign-in required.");
        return current;
    }

    void renew(TokenExchange.Transport transport) throws TokenExchange.Failure, InterruptedException {
        AuthenticatedSession snapshot;
        synchronized (this) {
            snapshot = requireSession();
            if (renewing != null) throw new IllegalStateException("Renewal in progress.");
            renewing = Thread.currentThread();
        }
        try {
            var next = TokenExchange.renew(provider, snapshot, transport);
            synchronized (this) {
                if (current == null || Thread.currentThread().isInterrupted()) throw new CancellationException();
                current = next;
            }
        } finally {
            synchronized (this) {
                if (current == snapshot) current = null;
                renewing = null;
            }
        }
    }

    // Public loopback client: no token in the URL or HTTP post-logout redirect.
    synchronized URI beginLogout() {
        requireSession();
        close();
        return new LogoutRequest(provider.logout(), null, null, LoginAttempt.CLIENT, null, null, null).toURI();
    }

    @Override public synchronized void close() {
        current = null;
        if (renewing != null) renewing.interrupt();
    }
}
