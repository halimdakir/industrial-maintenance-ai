package io.github.halimdakir.maintenance;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("resource-server")
final class StatusReadCheckController {
    // Keep the probe unavailable until bearer authentication and scope checks are wired.
    @GetMapping("/internal/status-read-check")
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void checkStatusRead() {}
}
