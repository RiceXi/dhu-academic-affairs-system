package com.dhu.courseselection.enrollment.selection;

/** Reads a decision for this student and teaching class under the given term and rule snapshot. */
@FunctionalInterface
public interface AcademicEligibility {
    enum Result { ELIGIBLE, INELIGIBLE, CLASS_NOT_FOUND, UNAVAILABLE }

    Result assess(IntentKey key, FirstRound round);
}
