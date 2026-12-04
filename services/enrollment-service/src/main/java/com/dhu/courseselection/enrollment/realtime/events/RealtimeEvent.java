package com.dhu.courseselection.enrollment.realtime.events;

import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.realtime.Reservation;
import java.time.Instant;
import java.util.Objects;

/** The stable request ID is also the event ID, including on redispatch after an ambiguous ACK. */
record RealtimeEvent(String eventId, String eventType, int eventVersion, String occurredAt,
                     String traceId, String aggregateId, Reservation payload) {

    RealtimeEvent {
        Objects.requireNonNull(payload);
        if (eventVersion != 1 || !Objects.equals(eventId, payload.requestId())
                || !typeOf(payload.operation()).equals(eventType)
                || !Long.toString(payload.teachingClassId()).equals(aggregateId)
                || traceId == null || traceId.isBlank() || traceId.length() > 64
                || eventId == null || eventId.isBlank() || eventId.length() > 128
                || payload.student() == null || payload.student().isBlank() || payload.student().length() > 128
                || payload.enrollmentId() == null || payload.enrollmentId().isBlank() || payload.enrollmentId().length() > 128
                || !"PENDING".equals(payload.status())
                || payload.roundId() <= 0 || payload.teachingClassId() <= 0) {
            throw new IllegalArgumentException("Invalid enrollment event envelope");
        }
        boolean withdraw = "WITHDRAW".equals(payload.operation());
        boolean createsRelation = "REGISTER".equals(payload.operation()) || "WAITLIST".equals(payload.operation());
        if (!(withdraw ? payload.enrollmentId() : aggregateId).equals(payload.target())
                || (createsRelation && !eventId.equals(payload.enrollmentId()))
                || (payload.releaseAt() != null && (!withdraw || payload.releaseAt() <= 0))) {
            throw new IllegalArgumentException("Inconsistent enrollment event identifiers");
        }
        Instant.parse(occurredAt);
    }

    static RealtimeEvent from(Reservation reservation) {
        String trace = TraceIdFilter.currentTraceId();
        return new RealtimeEvent(reservation.requestId(), typeOf(reservation.operation()), 1,
                Instant.now().toString(), trace == null ? reservation.requestId() : trace,
                Long.toString(reservation.teachingClassId()), reservation);
    }

    private static String typeOf(String operation) {
        return switch (operation) {
            case "REGISTER" -> "EnrollmentAccepted";
            case "WITHDRAW" -> "WithdrawalAccepted";
            case "WAITLIST" -> "WaitlistAccepted";
            case "CANCEL_WAITLIST" -> "WaitlistCancellationAccepted";
            default -> throw new IllegalArgumentException("Unknown operation");
        };
    }

    Reservation status(String status) {
        return new Reservation(eventId,payload.student(),payload.operation(),payload.roundId(),payload.target(),
                payload.teachingClassId(),payload.enrollmentId(),status,payload.releaseAt());
    }
}
