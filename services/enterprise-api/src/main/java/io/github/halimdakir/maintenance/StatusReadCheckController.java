package io.github.halimdakir.maintenance;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("resource-server")
final class StatusReadCheckController {
    @GetMapping("/internal/status-read-check")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void checkStatusRead(@AuthenticationPrincipal(errorOnInvalidType = true) TrustedIdentity identity) {
        if (identity == null) throw new IllegalStateException("Missing authenticated identity.");
    }
}
