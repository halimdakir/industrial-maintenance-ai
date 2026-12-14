package io.github.halimdakir.maintenance.ticket;

import io.github.halimdakir.maintenance.api.TicketsApi;
import io.github.halimdakir.maintenance.api.model.TicketLookupResult;
import io.github.halimdakir.maintenance.api.model.TicketLookupResult.StatusEnum;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("synthetic")
final class TicketLookupController implements TicketsApi {
    private final SyntheticTicketLookup lookup;

    TicketLookupController(SyntheticTicketLookup lookup) {
        this.lookup = lookup;
    }

    @Override
    public ResponseEntity<TicketLookupResult> lookupTicket(String ticketId) {
        var status = lookup.lookup(ticketId).orElseThrow(TicketUnavailableException::new);
        return ResponseEntity.ok(new TicketLookupResult(ticketId, StatusEnum.fromValue(status.name())));
    }

    static final class TicketUnavailableException extends RuntimeException {}
}
