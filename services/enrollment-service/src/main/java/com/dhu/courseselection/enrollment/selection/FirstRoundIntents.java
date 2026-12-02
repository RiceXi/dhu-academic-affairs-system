package com.dhu.courseselection.enrollment.selection;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

public final class FirstRoundIntents {
    private final Clock clock;
    private final AcademicEligibility eligibility;
    private final IntentStore store;

    public FirstRoundIntents(Clock clock, AcademicEligibility eligibility, IntentStore store) {
        this.clock = Objects.requireNonNull(clock);
        this.eligibility = Objects.requireNonNull(eligibility);
        this.store = Objects.requireNonNull(store);
    }

    public SubmittedIntent submit(FirstRound round, long studentId, long teachingClassId) {
        var key = new IntentKey(round.id(), studentId, teachingClassId);
        return store.find(key).orElseGet(() -> submitNew(round, key));
    }

    private SubmittedIntent submitNew(FirstRound round, IntentKey key) {
        requireOpen(round);
        return switch (eligibility.assess(key, round)) {
            case INELIGIBLE -> throw new Rejected(Failure.INELIGIBLE);
            case UNAVAILABLE -> throw new Rejected(Failure.ACADEMIC_DATA_UNAVAILABLE);
            case CLASS_NOT_FOUND -> throw new Rejected(Failure.CLASS_NOT_FOUND);
            case ELIGIBLE -> {
                // Eligibility lookup can cross the deadline. Record the admission time after it returns.
                var receipt = new SubmittedIntent(key, round.ruleVersion(), requireOpen(round));
                yield store.insertIfAbsent(receipt);
            }
        };
    }

    private Instant requireOpen(FirstRound round) {
        Instant now = clock.instant();
        if (!round.isOpenAt(now)) {
            throw new Rejected(Failure.ROUND_CLOSED);
        }
        return now;
    }

    public enum Failure { ROUND_CLOSED, INELIGIBLE, CLASS_NOT_FOUND, ACADEMIC_DATA_UNAVAILABLE }

    public static final class Rejected extends RuntimeException {
        private final Failure reason;

        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() {
            return reason;
        }
    }
}
