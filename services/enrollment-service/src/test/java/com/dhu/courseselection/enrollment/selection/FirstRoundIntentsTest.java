package com.dhu.courseselection.enrollment.selection;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FirstRoundIntentsTest {
    private static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
    private static final Instant END = START.plusSeconds(60);
    private static final FirstRound ROUND = new FirstRound(1, 2, 3, START, END);
    private final Map<IntentKey, SubmittedIntent> rows = new HashMap<>();
    private final IntentStore store = new IntentStore() {
        @Override
        public Optional<SubmittedIntent> find(IntentKey key) {
            return Optional.ofNullable(rows.get(key));
        }

        @Override
        public SubmittedIntent insertIfAbsent(SubmittedIntent intent) {
            return rows.computeIfAbsent(intent.key(), key -> intent);
        }
    };
    private final AcademicEligibility eligible = (key, round) -> AcademicEligibility.Result.ELIGIBLE;

    private FirstRoundIntents at(Instant time, AcademicEligibility eligibility) {
        return new FirstRoundIntents(Clock.fixed(time, ZoneOffset.UTC), eligibility, store);
    }

    @Test
    void openingIncludesStartAndDoesNotLimitTheNumberOfApplicants() {
        var service = at(START, eligible);
        var first = service.submit(ROUND, 10, 20);
        var second = service.submit(ROUND, 11, 20);
        assertEquals(new IntentKey(1, 10, 20), first.key());
        assertEquals(3, first.ruleVersion());
        assertEquals(START, first.submittedAt());
        assertEquals(20, second.key().teachingClassId());
        assertEquals(2, rows.size());
    }

    @Test
    void refusesNewIntentsBeforeOpeningAndAtClosing() {
        for (Instant time : new Instant[]{START.minusNanos(1), END}) {
            var service = at(time, (key, round) -> fail("closed window queried academic data"));
            var ex = assertThrows(FirstRoundIntents.Rejected.class, () -> service.submit(ROUND, 10, 20));
            assertEquals(FirstRoundIntents.Failure.ROUND_CLOSED, ex.reason());
        }
        assertTrue(rows.isEmpty());
    }

    @Test
    void replayAfterClosingReturnsOriginalReceiptWithoutAnotherAcademicLookup() {
        var submitted = at(START, eligible).submit(ROUND, 10, 20);
        var retry = at(END, (key, round) -> fail("replay queried academic data"));
        assertEquals(submitted, retry.submit(ROUND, 10, 20));
        assertEquals(1, rows.size());
    }

    @Test
    void distinguishesMissingAcademicDataFromAnIneligibleApplicant() {
        var unavailable = at(START, (key, round) -> AcademicEligibility.Result.UNAVAILABLE);
        var ineligible = at(START, (key, round) -> AcademicEligibility.Result.INELIGIBLE);
        assertEquals(FirstRoundIntents.Failure.ACADEMIC_DATA_UNAVAILABLE,
                assertThrows(FirstRoundIntents.Rejected.class, () -> unavailable.submit(ROUND, 10, 20)).reason());
        assertEquals(FirstRoundIntents.Failure.INELIGIBLE,
                assertThrows(FirstRoundIntents.Rejected.class, () -> ineligible.submit(ROUND, 10, 20)).reason());
        assertTrue(rows.isEmpty());
    }

    @Test
    void rechecksTheDeadlineAfterAcademicLookup() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(END.minusNanos(1), END);
        var service = new FirstRoundIntents(clock, eligible, store);
        var ex = assertThrows(FirstRoundIntents.Rejected.class, () -> service.submit(ROUND, 10, 20));
        assertEquals(FirstRoundIntents.Failure.ROUND_CLOSED, ex.reason());
        assertTrue(rows.isEmpty());
    }

    @Test
    void returnsTheWinningReceiptWhenAnotherSubmissionWinsTheInsert() {
        var key = new IntentKey(1, 10, 20);
        var winner = new SubmittedIntent(key, 3, START);
        var service = at(START.plusSeconds(1), (requestedKey, round) -> {
            assertEquals(key, requestedKey);
            assertEquals(ROUND, round);
            rows.put(key, winner);
            return AcademicEligibility.Result.ELIGIBLE;
        });
        assertEquals(winner, service.submit(ROUND, 10, 20));
        assertEquals(1, rows.size());
    }

    @Test
    void rejectsAnEmptyRoundWindow() {
        assertThrows(IllegalArgumentException.class, () -> new FirstRound(1, 2, 3, START, START));
    }
}
