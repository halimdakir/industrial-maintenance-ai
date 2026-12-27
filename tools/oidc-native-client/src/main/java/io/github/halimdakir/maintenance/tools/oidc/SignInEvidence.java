package io.github.halimdakir.maintenance.tools.oidc;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.RefreshTokenGrant;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.token.RefreshToken;
import com.nimbusds.oauth2.sdk.util.JSONObjectUtils;
import com.nimbusds.openid.connect.sdk.LogoutRequest;

import java.awt.Desktop;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Checks whether an access token from local Keycloak can prove a new sign-in. Use a synthetic account.
 * Prints fixed text only: no token, session ID, account or exception message. Writes no files.
 */
public final class SignInEvidence {
    private static final int CLOCK_TOLERANCE_SECONDS = 2;
    // Longer than the tolerance, so whole-second times from different steps can be told apart.
    private static final int PAUSE_SECONDS = 4;

    enum Verdict {
        USABLE("auth_time after the suspension looks usable as proof of a new sign-in."),
        NEEDS_ENDED_SESSION("auth_time alone is not enough. The old session must be ended first, and sid must differ."),
        NO_PROOF("No reliable proof of a new sign-in. Reactivation stays out.");

        private final String text;

        Verdict(String text) { this.text = text; }
    }

    interface Browser {
        LoginAttempt.Result signIn(Provider provider, String prompt) throws Exception;

        /** Returns when the user says that the logout is confirmed in the browser. */
        void logout(URI destination) throws Exception;
    }

    interface Pause {
        void seconds(int seconds) throws InterruptedException;
    }

    /** The check could not answer the question. This is not evidence in either direction. */
    static final class Inconclusive extends Exception {
        Inconclusive(String fixedText) { super(fixedText, null, false, false); }
    }

    private record Token(Long authTime, long issuedAt, String sid, String subject, String refresh) {
        @Override public String toString() { return "Token[redacted]"; }
    }

    private final Provider provider;
    private final TokenExchange.Transport http;
    private final Browser browser;
    private final InstantSource clock;
    private final Pause pause;
    private final Consumer<String> out;
    private final List<String> sessions = new ArrayList<>();
    private String subject;

    SignInEvidence(Provider provider, TokenExchange.Transport http, Browser browser, InstantSource clock,
                   Pause pause, Consumer<String> out) {
        this.provider = provider;
        this.http = http;
        this.browser = browser;
        this.clock = clock;
        this.pause = pause;
        this.out = out;
    }

    Verdict run() throws Exception {
        out.accept("Step 1. Sign in with the password.");
        var first = signIn("login");
        if (first.authTime() == null || first.sid() == null) {
            out.accept("  auth_time present: " + (first.authTime() != null) + ", sid present: " + (first.sid() != null));
            return finish(Verdict.NO_PROOF);
        }
        out.accept("  auth_time: present, sid: " + label(first));
        boolean reliable = true;

        pause.seconds(PAUSE_SECONDS);
        out.accept("Step 2. Refresh. Nothing to do.");
        var refreshed = refresh(first).orElseThrow(() -> new Inconclusive("The first refresh was refused."));
        out.accept("  iat: " + (refreshed.issuedAt() > first.issuedAt() ? "later" : "NOT LATER"));
        reliable &= sameSignIn(first, refreshed);

        pause.seconds(PAUSE_SECONDS);
        out.accept("Step 3. Browser sign-in without a password. The browser opens and returns by itself.");
        var silent = signIn("none");
        reliable &= sameSignIn(first, silent);

        pause.seconds(PAUSE_SECONDS);
        long suspension = clock.instant().getEpochSecond();
        pause.seconds(PAUSE_SECONDS);
        out.accept("Step 4. Suspension time noted. Enter the password again.");
        var again = signIn("login");
        reliable &= laterThan(suspension, again, "suspension");
        out.accept("  sid: " + label(again));

        pause.seconds(PAUSE_SECONDS);
        out.accept("Step 5. Use the refresh tokens from before step 4. Nothing to do.");
        boolean oldTokenLooksNew = false;
        // A refusal can end the client session, so a second refusal is not independent evidence.
        for (var old : List.of(silent, refreshed)) {
            var result = refresh(old);
            out.accept("  refresh token from step " + (old == silent ? 3 : 2) + ": " + (result.isEmpty() ? "refused"
                    : "accepted, " + authTime(first, result.get(), suspension)));
            oldTokenLooksNew |= result.isPresent() && isAfter(suspension, result.get());
            reliable &= result.isEmpty() || result.get().authTime() != null;
        }

        out.accept("Step 6. Log out in the browser.");
        // Step 5 may have ended earlier tokens. Only a token that works before the logout can show its effect.
        var beforeLogout = refresh(signIn("none"))
                .orElseThrow(() -> new Inconclusive("Refresh failed before the logout."));
        long logout = clock.instant().getEpochSecond();
        browser.logout(new LogoutRequest(provider.logout(), null, null, LoginAttempt.CLIENT, null, null, null).toURI());
        if (browser.signIn(provider, "none") != LoginAttempt.Rejection.LOGIN_REQUIRED) {
            throw new Inconclusive("The browser is still signed in. Logout unconfirmed.");
        }
        boolean refusedAfterLogout = refresh(beforeLogout).isEmpty();
        out.accept("  latest refresh token after logout: " + (refusedAfterLogout ? "refused" : "STILL ACCEPTED"));
        reliable &= refusedAfterLogout;

        pause.seconds(PAUSE_SECONDS);
        out.accept("Step 7. Sign in with the password.");
        var fresh = signIn("login");
        reliable &= laterThan(logout, fresh, "logout");
        boolean newSession = fresh.sid() != null && !fresh.sid().equals(beforeLogout.sid())
                && !fresh.sid().equals(first.sid()) && !fresh.sid().equals(again.sid());
        out.accept("  sid: " + label(fresh) + (newSession ? " (new)" : " (NOT NEW)"));
        reliable &= newSession;

        return finish(!reliable ? Verdict.NO_PROOF
                : oldTokenLooksNew ? Verdict.NEEDS_ENDED_SESSION : Verdict.USABLE);
    }

    private Verdict finish(Verdict verdict) {
        out.accept("RESULT: " + verdict.text);
        out.accept("Not tested: a session ended by an administrator. Step 6 is a logout by the user.");
        return verdict;
    }

    private boolean sameSignIn(Token first, Token next) {
        boolean sameTime = first.authTime().equals(next.authTime());
        out.accept("  auth_time: " + (sameTime ? "unchanged" : "CHANGED") + ", sid: " + label(next));
        return sameTime && first.sid().equals(next.sid());
    }

    private boolean laterThan(long limit, Token token, String event) {
        out.accept("  auth_time: " + (isAfter(limit, token) ? "after the " : "NOT AFTER THE ") + event);
        return isAfter(limit, token);
    }

    private static boolean isAfter(long limit, Token token) {
        return token.authTime() != null && token.authTime() > limit;
    }

    private static String authTime(Token first, Token result, long suspension) {
        if (result.authTime() == null) return "auth_time MISSING";
        if (isAfter(suspension, result)) return "auth_time is NEW";
        return result.authTime().equals(first.authTime()) ? "auth_time is still the old one" : "auth_time CHANGED";
    }

    private String label(Token token) {
        if (token.sid() == null) return "MISSING";
        if (!sessions.contains(token.sid())) sessions.add(token.sid());
        return "S" + (sessions.indexOf(token.sid()) + 1);
    }

    private Token signIn(String prompt) throws Exception {
        if (!(browser.signIn(provider, prompt) instanceof LoginAttempt.Grant grant)) {
            throw new Inconclusive("The browser sign-in did not succeed.");
        }
        var body = new String[1];
        var started = clock.instant();
        // The existing exchange validates the ID token. Keep the response to read the access token too.
        TokenExchange.exchange(grant, request -> {
            String reply = http.send(request);
            if (request.method().equals("POST")) body[0] = reply;
            return reply;
        });
        return read(body[0], started);
    }

    /**
     * Empty means that Keycloak answered invalid_grant. Any other failure stops the check. SessionLifecycle is
     * unsuitable here: it rejects a changed auth_time, which would look like a refusal by Keycloak.
     */
    private Optional<Token> refresh(Token token) throws Exception {
        if (token.refresh() == null) throw new Inconclusive("No refresh token received.");
        String form = new TokenRequest.Builder(provider.token(), LoginAttempt.CLIENT,
                new RefreshTokenGrant(new RefreshToken(token.refresh()))).build().toHTTPRequest().getBody();
        var started = clock.instant();
        String body;
        try {
            body = http.send(Provider.request(provider.token())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build());
        } catch (Provider.InvalidGrant refused) {
            return Optional.empty();
        }
        return Optional.of(read(body, started));
    }

    /** Reads the access token, because that is the token the API receives. */
    private Token read(String body, Instant started) throws Exception {
        var received = clock.instant();
        var json = JSONObjectUtils.parse(body);
        var access = SignedJWT.parse(JSONObjectUtils.getString(json, "access_token"));
        var keys = JWKSet.parse(http.send(Provider.request(provider.jwks()).GET().build()));
        var key = keys.getKeyByKeyId(access.getHeader().getKeyID());
        var claims = access.getJWTClaimsSet();
        if (key == null || !JWSAlgorithm.RS256.equals(access.getHeader().getAlgorithm())
                || !access.verify(new RSASSAVerifier(key.toRSAKey()))
                || !Provider.ISSUER.equals(claims.getIssuer())
                || claims.getSubject() == null || claims.getIssueTime() == null) {
            throw new Inconclusive("The access token could not be verified.");
        }
        if (subject == null) subject = claims.getSubject();
        if (!subject.equals(claims.getSubject())) {
            throw new Inconclusive("Another account signed in. Use the same one for every step.");
        }
        long issued = claims.getIssueTime().toInstant().getEpochSecond();
        if (issued < started.getEpochSecond() - CLOCK_TOLERANCE_SECONDS
                || issued > received.getEpochSecond() + CLOCK_TOLERANCE_SECONDS) {
            throw new Inconclusive("The Keycloak clock and this computer's clock differ too much.");
        }
        return new Token(claims.getLongClaim("auth_time"), issued, claims.getStringClaim("sid"), subject,
                JSONObjectUtils.getString(json, "refresh_token", null));
    }

    private static final class DesktopBrowser implements Browser {
        @Override public LoginAttempt.Result signIn(Provider provider, String prompt) throws Exception {
            try (var callback = new CallbackServer(provider)) {
                Desktop.getDesktop().browse(URI.create(callback.authorizationUri() + "&prompt=" + prompt));
                return callback.await(Duration.ofMinutes(3));
            }
        }

        @Override public void logout(URI destination) throws Exception {
            Desktop.getDesktop().browse(destination);
            IO.readln("  Confirm the logout in the browser, then press Enter here.");
        }
    }

    public static void main(String[] args) {
        try {
            new SignInEvidence(Provider.discover(), Provider::sendJson, new DesktopBrowser(), InstantSource.system(),
                    seconds -> Thread.sleep(Duration.ofSeconds(seconds)), IO::println).run();
            return;
        } catch (Inconclusive | TokenExchange.Failure stopped) {
            IO.println("INCONCLUSIVE: " + stopped.getMessage());
        } catch (Exception failure) {
            // HTTP and SDK exceptions can contain complete protocol messages.
            IO.println("INCONCLUSIVE: the check failed. Check local Keycloak, the browser and loopback access.");
        }
        System.exit(1);
    }
}
