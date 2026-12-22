package io.github.halimdakir.maintenance.tools.oidc;

import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

public final class NativeClient {
    private final AtomicReference<CallbackServer> waiting = new AtomicReference<>();
    private final ArrayBlockingQueue<String> commands = new ArrayBlockingQueue<>(1);

    public static void main(String[] args) {
        if (!new NativeClient().run(args)) System.exit(1);
    }

    private boolean run(String[] args) {
        boolean forceLogin = args.length == 1 && args[0].equals("--reauthenticate");
        boolean interactive = forceLogin || args.length == 1 && args[0].equals("--session");
        boolean omitScope = args.length == 1 && args[0].equals("--check-api-without-scope");
        boolean checkApi = omitScope || args.length == 1 && args[0].equals("--check-api");
        if (args.length != 0 && !interactive && !checkApi) {
            IO.println("Usage: java -jar oidc-native-client.jar [--session|--reauthenticate|--check-api|--check-api-without-scope]");
            return false;
        }
        try {
            var provider = Provider.discover();
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                IO.println("A desktop with a system browser is required.");
                return false;
            }
            Thread.startVirtualThread(this::readCommands);
            if (checkApi) return checkStatusAccess(provider, omitScope);
            try (var session = signIn(provider, forceLogin)) {
                if (session == null) return false;
                IO.println(session.summary());
                return !interactive || interact(provider, session);
            }
        } catch (TokenExchange.Failure rejected) {
            IO.println(rejected.getMessage() + " Local credentials cleared. Restart with --reauthenticate.");
        } catch (CancellationException cancelled) {
            IO.println("Operation cancelled.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            IO.println("Operation interrupted.");
        } catch (TimeoutException timeout) {
            IO.println("Deadline reached. Local session closed.");
        } catch (Exception failure) {
            // HTTP and SDK exceptions can contain complete protocol messages.
            IO.println("OIDC operation failed. Check local Keycloak, browser and loopback access.");
        }
        return false;
    }

    private boolean checkStatusAccess(Provider provider, boolean omitScope) throws Exception {
        var result = authorize(provider, omitScope ? Prompt.LOGIN_WITHOUT_SCOPE : Prompt.LOGIN);
        if (!(result instanceof LoginAttempt.Grant grant)) {
            IO.println("Authorization unsuccessful. No API call made.");
            return false;
        }
        var credentials = TokenExchange.exchange(grant);
        IO.println(credentials.summary());
        if (omitScope && credentials.readGranted()) {
            IO.println("Unexpected read grant. No API call made.");
            return false;
        }
        var response = Provider.send(credentials.statusRequest(Instant.now()));
        IO.println("Status-read check returned HTTP " + response.statusCode() + ".");
        return response.statusCode() == (credentials.readGranted() ? 204 : 403) && response.body().isEmpty();
    }

    private SessionLifecycle signIn(Provider provider, boolean forceLogin) throws Exception {
        var result = authorize(provider, forceLogin ? Prompt.LOGIN : Prompt.DEFAULT);
        if (result instanceof LoginAttempt.Grant grant) {
            return new SessionLifecycle(provider, TokenExchange.exchange(grant));
        }
        IO.println(switch ((LoginAttempt.Rejection) result) {
            case DENIED -> "Authorization declined.";
            case LOGIN_REQUIRED -> "Sign-in required.";
            case OTHER -> "Authorization failed.";
        });
        return null;
    }

    private boolean interact(Provider provider, SessionLifecycle session) throws Exception {
        while (true) {
            IO.println("Choose status, renew, local or logout. Idle limit: 10 minutes.");
            switch (nextCommand()) {
                case "status" -> IO.println(session.accessExpired(Instant.now())
                        ? "Access expired. Renew or sign in again." : "Access lifetime remaining.");
                case "renew" -> {
                    session.renew(Provider::sendJson);
                    IO.println("Renewed. Refresh credential replaced.");
                }
                case "local" -> {
                    session.close();
                    IO.println("Local credentials cleared. Browser SSO may remain active.");
                    return true;
                }
                case "logout" -> {
                    URI destination = session.beginLogout();
                    IO.println("Local credentials cleared. Confirm Keycloak logout in the same browser.");
                    Desktop.getDesktop().browse(destination);
                    IO.println("After confirmation enter check to test browser SSO.");
                    if (nextCommand().equals("check")
                            && authorize(provider, Prompt.NONE) == LoginAttempt.Rejection.LOGIN_REQUIRED) {
                        IO.println("The browser now requires sign-in.");
                        return true;
                    }
                    IO.println("Browser logout unconfirmed. No code exchanged.");
                    return false;
                }
                default -> IO.println("Unknown command.");
            }
        }
    }

    private enum Prompt { DEFAULT, LOGIN, LOGIN_WITHOUT_SCOPE, NONE }

    private LoginAttempt.Result authorize(Provider provider, Prompt prompt) throws Exception {
        try (var callback = new CallbackServer(provider)) {
            waiting.set(callback);
            URI uri = callback.authorizationUri(prompt != Prompt.LOGIN_WITHOUT_SCOPE);
            Desktop.getDesktop().browse(switch (prompt) {
                case DEFAULT -> uri;
                case LOGIN, LOGIN_WITHOUT_SCOPE -> URI.create(uri + "&prompt=login");
                case NONE -> URI.create(uri + "&prompt=none");
            });
            IO.println("Continue in your browser. Press Enter to cancel. Timeout: 3 minutes.");
            return callback.await(Duration.ofMinutes(3));
        } finally {
            waiting.set(null);
        }
    }

    private String nextCommand() throws InterruptedException, TimeoutException {
        String command = commands.poll(10, TimeUnit.MINUTES);
        if (command == null) throw new TimeoutException();
        return command;
    }

    // One reader for the process. A blocked cancellation reader must never steal the next command.
    private void readCommands() {
        var input = new BufferedReader(new InputStreamReader(System.in));
        try {
            String line;
            while ((line = input.readLine()) != null) {
                var callback = waiting.get();
                if (callback != null) callback.cancel();
                else commands.put(line.strip());
            }
        } catch (IOException ignored) {
            // A detached terminal cannot control a session.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        commands.offer("local");
    }
}
