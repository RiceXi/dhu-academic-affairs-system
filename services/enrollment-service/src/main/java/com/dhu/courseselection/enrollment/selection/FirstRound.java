package com.dhu.courseselection.enrollment.selection;

import java.time.Instant;
import java.util.Objects;

/** The first-round window and rule version selected by the server. */
public record FirstRound(long id, long termId, long ruleVersion, Instant opensAt, Instant closesAt) {
    public FirstRound {
        if (id <= 0 || termId <= 0 || ruleVersion <= 0) {
            throw new IllegalArgumentException("Round, term and rule version must be positive");
        }
        Objects.requireNonNull(opensAt);
        Objects.requireNonNull(closesAt);
        if (!opensAt.isBefore(closesAt)) {
            throw new IllegalArgumentException("The round must open before it closes");
        }
    }

    public boolean isOpenAt(Instant instant) {
        return !instant.isBefore(opensAt) && instant.isBefore(closesAt);
    }
}
