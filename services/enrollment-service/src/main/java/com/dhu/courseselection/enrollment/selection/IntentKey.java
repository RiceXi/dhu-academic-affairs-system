package com.dhu.courseselection.enrollment.selection;

/** Business key for the initial submission. Student identity comes from the authenticated principal. */
public record IntentKey(long roundId, long studentId, long teachingClassId) {
    public IntentKey {
        if (roundId <= 0 || studentId <= 0 || teachingClassId <= 0) {
            throw new IllegalArgumentException("Round, student and teaching class must be positive");
        }
    }
}
