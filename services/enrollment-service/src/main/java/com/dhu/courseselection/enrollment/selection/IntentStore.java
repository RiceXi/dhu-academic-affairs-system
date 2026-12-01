package com.dhu.courseselection.enrollment.selection;

import java.util.Optional;

public interface IntentStore {
    Optional<SubmittedIntent> find(IntentKey key);

    /**
     * Returns the existing receipt or atomically admits a new intent under its rule version.
     * The persistent adapter must serialize new inserts against round freeze/publication.
     * If the round has frozen and the key is absent, reject with ROUND_CLOSED.
     */
    SubmittedIntent insertIfAbsent(SubmittedIntent intent);
}
