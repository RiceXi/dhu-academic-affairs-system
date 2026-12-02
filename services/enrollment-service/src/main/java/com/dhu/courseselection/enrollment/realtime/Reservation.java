package com.dhu.courseselection.enrollment.realtime;

/** Immutable event facts; releaseAt is an epoch millisecond or null for immediate release. */
public record Reservation(String requestId, String student, String operation, long roundId, String target,
                          long teachingClassId, String enrollmentId, String status, Long releaseAt) { }
