package com.dhu.courseselection.enrollment.realtime;

import java.time.Instant;
import java.util.List;

public interface RealtimeLedger {
    Reservation reserve(String student, String operation, long roundId, String target, String key);
    Reservation find(String student, String requestId);
    List<Reservation> pending(int limit);
    List<RoundWindow> rounds(String termCode, Long teachingClassId);

    record RoundWindow(long id, String phase, Instant opensAt, Instant closesAt) {}
    void published(Reservation event);
    void confirmed(Reservation event);
    /** True only if every committed receipt is confirmed. False requests individual idempotent retries. */
    default boolean confirmBatch(List<Reservation> events) { return false; }
    /** Undo a reservation only after a durable rejection fences subsequent SQL processing of its ID. */
    void rejected(Reservation event);
    void releaseCommitted(Reservation withdrawal);
    boolean waiting(String student, long roundId, long teachingClassId);
    Integer idleAvailability(long roundId, long teachingClassId);
    boolean repairIdleAvailability(long roundId, long teachingClassId, int observed, int expected);
}
