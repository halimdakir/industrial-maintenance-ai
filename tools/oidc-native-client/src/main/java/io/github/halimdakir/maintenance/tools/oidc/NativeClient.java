package io.github.halimdakir.maintenance.tools.oidc;

import java.awt.Desktop;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

public final class NativeClient {
    public static void main(String[] args) {
        try {
            var provider = Provider.discover();
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                IO.println("A desktop with a system browser is required.");
                return;
            }
            try (var callback = new CallbackServer(provider)) {
                Desktop.getDesktop().browse(callback.authorizationUri());
                IO.println("Continue in your browser. Press Enter to cancel. Timeout: 3 minutes.");
                Thread.startVirtualThread(() -> {
                    try {
                        if (System.in.read() != -1) callback.cancel();
                    } catch (IOException ignored) {
                        // A detached terminal still has the callback deadline.
                    }
                });
                IO.println(switch (callback.await(Duration.ofMinutes(3))) {
                    case LoginAttempt.Grant ignored -> "Authorization code received. Stopped before token exchange.";
                    case LoginAttempt.Rejection.DENIED -> "Authorization declined.";
                    case LoginAttempt.Rejection.LOGIN_REQUIRED -> "Sign-in required.";
                    case LoginAttempt.Rejection.OTHER -> "Authorization failed.";
                });
            }
        } catch (CancellationException cancelled) {
            IO.println("Authorization cancelled.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            IO.println("Authorization interrupted.");
        } catch (TimeoutException timeout) {
            IO.println("No valid callback received before the deadline.");
        } catch (Exception failure) {
            // HTTP and SDK exceptions can contain the complete authorization URI.
            IO.println("Unable to start authorization. Check local discovery, browser and loopback access.");
            System.exit(1);
        }
    }
}
