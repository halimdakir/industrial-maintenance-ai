package io.github.halimdakir.maintenance.customerstatus;

import java.time.OffsetDateTime;

/** What one reader may learn about one request. */
sealed interface CustomerStatus {

    /** The request is missing or not readable. The reader must not learn which. */
    record NoAccess() implements CustomerStatus {
    }

    /** The reader may see the request, but no current update is addressed to them. */
    record NoUpdate() implements CustomerStatus {
    }

    /** nextCustomerAction is null when no action is known. */
    record Update(String publicStatus, OffsetDateTime publishedAt, String nextCustomerAction)
            implements CustomerStatus {
    }
}
