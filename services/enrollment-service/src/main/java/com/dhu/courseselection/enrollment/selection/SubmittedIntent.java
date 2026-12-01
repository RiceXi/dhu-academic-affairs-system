package com.dhu.courseselection.enrollment.selection;

import java.time.Instant;
import java.util.Objects;

/** Immutable submission receipt. The timestamp is for audit only. */
public record SubmittedIntent(IntentKey key, long ruleVersion, Instant submittedAt) {
    public SubmittedIntent {
        Objects.requireNonNull(key);
        Objects.requireNonNull(submittedAt);
        if (ruleVersion <= 0) {
            throw new IllegalArgumentException("Rule version must be positive");
        }
    }
}
