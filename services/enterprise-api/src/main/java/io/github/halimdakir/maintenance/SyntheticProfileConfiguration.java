package io.github.halimdakir.maintenance;

import io.github.halimdakir.maintenance.ticket.SyntheticTicketLookup;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("synthetic")
class SyntheticProfileConfiguration {
    @Bean
    SyntheticTicketLookup syntheticTicketLookup() {
        return SyntheticTicketLookup.forAtlasCo();
    }
}
